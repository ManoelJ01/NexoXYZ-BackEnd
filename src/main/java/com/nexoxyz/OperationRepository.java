package com.nexoxyz;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Repository
public class OperationRepository {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    public OperationRepository(JdbcTemplate db, ObjectMapper json) { this.db = db; this.json = json; }

    @Bean CommandLineRunner initializeEmptyState(OperationRepository repository) {
        return args -> repository.initialize();
    }

    @Transactional
    public void initialize() {
        Integer count = db.queryForObject("SELECT COUNT(*) FROM operation_meta", Integer.class);
        if (count != null && count > 0) return;
        ObjectNode initial = json.createObjectNode();
        initial.put("version", 1);
        initial.set("vehicles", json.createArrayNode());
        initial.set("drivers", json.createArrayNode());
        initial.set("trips", json.createArrayNode());
        initial.set("fuels", json.createArrayNode());
        initial.set("maintenances", json.createArrayNode());
        initial.set("history", json.createArrayNode());
        initial.set("resolved", json.createObjectNode());
        ObjectNode settings = json.createObjectNode();
        settings.put("stopHours", 2);
        settings.put("consumptionTolerance", 15);
        settings.put("nearKm", 2000);
        initial.set("settings", settings);
        StateController.validate(initial);
        db.update("INSERT INTO operation_meta(id,revision) VALUES(1,0)");
        replace(initial);
    }

    @Transactional(readOnly = true)
    public StateController.State read() {
        Long revision = db.queryForObject("SELECT revision FROM operation_meta WHERE id=1", Long.class);
        if (revision == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Estado não inicializado.");
        ObjectNode state = json.createObjectNode();
        state.put("version", 1);
        state.set("vehicles", rows("SELECT id,plate,model,model_year AS `year`,km,fuel,reference_kml AS `reference`,status,last_service_km AS `lastServiceKm`,interval_km AS `interval`,city,lat,lng,axle_count AS axleCount FROM vehicle ORDER BY position_index"));
        state.set("drivers", rows("SELECT id,name,document,contact,active,COALESCE(vehicle_id,'') AS `vehicleId` FROM driver ORDER BY position_index"));
        ArrayNode trips = rows("SELECT id,origin,destination,vehicle_id AS `vehicleId`,fuel_type AS `fuelType`,driver_id AS `driverId`,departure,expected,arrival,start_km AS `startKm`,end_km AS `endKm`,status,stopped_at AS `stoppedAt`,consumed_liters AS `consumedLiters`,tolls FROM trip ORDER BY position_index");
        for (JsonNode trip : trips) {
            String id = trip.path("id").asText();
            ((ObjectNode) trip).set("stops", rows("SELECT started_at AS `start`,ended_at AS `end`,reason FROM trip_stop WHERE trip_id=? ORDER BY position_index", id));
        }
        state.set("trips", trips);
        state.set("fuels", rows("SELECT id,vehicle_id AS `vehicleId`,recorded_at AS date,liters,cost,km,fuel,full_tank AS `full` FROM fuel_record ORDER BY position_index"));
        state.set("maintenances", rows("SELECT id,vehicle_id AS `vehicleId`,service_type AS `type`,description,service_date AS date,km,cost,status,interval_km AS `interval` FROM maintenance_order ORDER BY position_index"));
        ArrayNode history = rows("SELECT id,vehicle_id AS `vehicleId`,trip_id AS `tripId`,kind,severity,problem,impact,owner_name AS owner,recommended_action AS action,resolved_at AS `resolvedAt` FROM alert_history ORDER BY position_index");
        ObjectNode resolved = json.createObjectNode();
        for (JsonNode alert : history) {
            if (alert.path("tripId").isNull()) ((ObjectNode) alert).remove("tripId");
            resolved.put(alert.path("id").asText(), alert.path("resolvedAt").asText());
        }
        state.set("history", history);
        state.set("resolved", resolved);
        ObjectNode settings = (ObjectNode) rows("SELECT stop_hours AS `stopHours`,consumption_tolerance AS `consumptionTolerance`,near_km AS `nearKm` FROM operation_settings WHERE id=1").get(0);
        try {
            String permissions = db.queryForObject("SELECT permissions_json FROM role_permissions WHERE id=1", String.class);
            settings.set("permissions", json.readTree(permissions));
        } catch (Exception ex) {
            throw new IllegalStateException("Não foi possível carregar as permissões dos perfis.", ex);
        }
        state.set("settings", settings);
        return new StateController.State(revision, state);
    }

    private ArrayNode rows(String sql, Object... args) {
        ArrayNode array = json.createArrayNode();
        db.query(sql, (org.springframework.jdbc.core.RowCallbackHandler) rs -> array.add(row(rs)), args);
        return array;
    }

    private JsonNode row(ResultSet rs) throws SQLException {
        Map<String,Object> values = new LinkedHashMap<>();
        var columns = rs.getMetaData();
        for (int i = 1; i <= columns.getColumnCount(); i++) {
            String name = canonical(columns.getColumnLabel(i));
            Object value = rs.getObject(i);
            if ((name.equals("active") || name.equals("full")) && value != null)
                value = rs.getBoolean(i);
            values.put(name, value);
        }
        return json.valueToTree(values);
    }

    private static String canonical(String name) {
        return switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "vehicleid" -> "vehicleId";
            case "fueltype" -> "fuelType";
            case "axlecount" -> "axleCount";
            case "driverid" -> "driverId";
            case "startkm" -> "startKm";
            case "endkm" -> "endKm";
            case "stoppedat" -> "stoppedAt";
            case "consumedliters" -> "consumedLiters";
            case "lastservicekm" -> "lastServiceKm";
            case "tripid" -> "tripId";
            case "resolvedat" -> "resolvedAt";
            case "stophours" -> "stopHours";
            case "consumptiontolerance" -> "consumptionTolerance";
            case "nearkm" -> "nearKm";
            default -> name.toLowerCase(java.util.Locale.ROOT);
        };
    }

    @Transactional
    public StateController.State save(long expected, JsonNode data) {
        Long revision = db.queryForObject("SELECT revision FROM operation_meta WHERE id=1 FOR UPDATE", Long.class);
        if (revision == null || revision != expected)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Os dados foram alterados em outra sessão. Recarregue a página.");
        replace(data);
        db.update("UPDATE operation_meta SET revision=revision+1 WHERE id=1");
        return new StateController.State(revision + 1, data);
    }

    private void replace(JsonNode d) {
        invalidateChangedTripRoutes(d);
        for (String table : List.of("alert_history", "trip_stop", "fuel_record", "maintenance_order", "trip", "driver", "vehicle", "operation_settings"))
            db.update("DELETE FROM " + table);
        int i = 0;
        for (JsonNode v : d.path("vehicles"))
            db.update("INSERT INTO vehicle(id,position_index,plate,model,model_year,km,fuel,reference_kml,status,last_service_km,interval_km,city,lat,lng,axle_count) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                s(v,"id"), i++, s(v,"plate"), s(v,"model"), n(v,"year"), n(v,"km"), s(v,"fuel"), n(v,"reference"), s(v,"status"), n(v,"lastServiceKm"), n(v,"interval"), s(v,"city"), nullableDecimal(v,"lat"), nullableDecimal(v,"lng"), nullableInt(v,"axleCount"));
        i = 0;
        for (JsonNode driver : d.path("drivers"))
            db.update("INSERT INTO driver(id,position_index,name,document,contact,active,vehicle_id) VALUES(?,?,?,?,?,?,?)",
                s(driver,"id"), i++, s(driver,"name"), s(driver,"document"), s(driver,"contact"), b(driver,"active"), nullable(driver,"vehicleId"));
        i = 0;
        for (JsonNode trip : d.path("trips")) {
            db.update("INSERT INTO trip(id,position_index,origin,destination,vehicle_id,fuel_type,driver_id,departure,expected,arrival,start_km,end_km,status,stopped_at,consumed_liters,tolls) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                s(trip,"id"), i++, s(trip,"origin"), s(trip,"destination"), s(trip,"vehicleId"), s(trip,"fuelType"), s(trip,"driverId"), s(trip,"departure"), s(trip,"expected"), s(trip,"arrival"), n(trip,"startKm"), n(trip,"endKm"), s(trip,"status"), s(trip,"stoppedAt"), n(trip,"consumedLiters"), persistedTripTolls(s(trip,"id"), n(trip,"tolls")));
            int j = 0;
            for (JsonNode stop : trip.path("stops"))
                db.update("INSERT INTO trip_stop(trip_id,position_index,started_at,ended_at,reason) VALUES(?,?,?,?,?)",
                    s(trip,"id"), j++, s(stop,"start"), s(stop,"end"), s(stop,"reason"));
        }
        i = 0;
        for (JsonNode f : d.path("fuels"))
            db.update("INSERT INTO fuel_record(id,position_index,vehicle_id,recorded_at,liters,cost,km,fuel,full_tank) VALUES(?,?,?,?,?,?,?,?,?)",
                s(f,"id"), i++, s(f,"vehicleId"), s(f,"date"), n(f,"liters"), n(f,"cost"), n(f,"km"), s(f,"fuel"), b(f,"full"));
        i = 0;
        for (JsonNode m : d.path("maintenances"))
            db.update("INSERT INTO maintenance_order(id,position_index,vehicle_id,service_type,description,service_date,km,cost,status,interval_km) VALUES(?,?,?,?,?,?,?,?,?,?)",
                s(m,"id"), i++, s(m,"vehicleId"), s(m,"type"), s(m,"description"), s(m,"date"), n(m,"km"), n(m,"cost"), s(m,"status"), n(m,"interval"));
        i = 0;
        for (JsonNode a : d.path("history"))
            db.update("INSERT INTO alert_history(id,position_index,vehicle_id,trip_id,kind,severity,problem,impact,owner_name,recommended_action,resolved_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                s(a,"id"), i++, s(a,"vehicleId"), nullable(a,"tripId"), s(a,"kind"), s(a,"severity"), s(a,"problem"), s(a,"impact"), s(a,"owner"), s(a,"action"), s(a,"resolvedAt"));
        db.update("DELETE FROM route_plan WHERE linked_trip_id IS NOT NULL AND linked_trip_id NOT IN (SELECT id FROM trip)");
        JsonNode s = d.path("settings");
        db.update("INSERT INTO operation_settings(id,stop_hours,consumption_tolerance,near_km) VALUES(1,?,?,?)",
            n(s,"stopHours"), n(s,"consumptionTolerance"), n(s,"nearKm"));
        db.update("UPDATE role_permissions SET permissions_json=? WHERE id=1",
            s.path("permissions").isObject() ? s.path("permissions").toString() : "{}");
    }
    private static String s(JsonNode v, String field) { return v.path(field).asText(""); }
    private static String nullable(JsonNode v, String field) { String x = s(v,field); return x.isBlank() ? null : x; }
    private static Integer nullableInt(JsonNode v, String field) { return v.path(field).isNumber() && v.path(field).asInt() >= 2 ? v.path(field).asInt() : null; }
    private static BigDecimal nullableDecimal(JsonNode v, String field) { return v.path(field).isNumber() ? v.path(field).decimalValue() : null; }
    private BigDecimal persistedTripTolls(String id, double fallback) {
        var values = db.query("SELECT CASE WHEN toll_status='ESTIMATED' THEN COALESCE(toll_total,0) ELSE 0 END FROM route_plan WHERE linked_trip_id=? ORDER BY updated_at DESC LIMIT 1",
                (rs, row) -> rs.getBigDecimal(1), id);
        return values.isEmpty() ? BigDecimal.valueOf(fallback) : values.getFirst();
    }
    private void invalidateChangedTripRoutes(JsonNode state) {
        for (JsonNode trip : state.path("trips")) {
            String tripId = s(trip, "id");
            int axleCount = 0;
            for (JsonNode vehicle : state.path("vehicles"))
                if (s(vehicle, "id").equals(s(trip, "vehicleId")) && vehicle.path("axleCount").isIntegralNumber()) axleCount = vehicle.path("axleCount").asInt();
            List<String> routeIds = db.query("""
                SELECT id FROM route_plan WHERE linked_trip_id=? AND (origin<>? OR destination<>? OR axle_count<>?)
                """, (rs, row) -> rs.getString(1), tripId, s(trip,"origin"), s(trip,"destination"), axleCount);
            if (!routeIds.isEmpty()) {
                db.update("UPDATE route_plan SET toll_status='PENDING',toll_total=NULL,last_toll_query_at=NULL,updated_at=CURRENT_TIMESTAMP WHERE linked_trip_id=?", tripId);
                db.update("UPDATE route_toll SET is_current=FALSE WHERE route_id IN (SELECT id FROM route_plan WHERE linked_trip_id=?)", tripId);
            }
        }
    }
    private static double n(JsonNode v, String field) { return v.path(field).asDouble(); }
    private static boolean b(JsonNode v, String field) { return v.path(field).asBoolean(); }
}
