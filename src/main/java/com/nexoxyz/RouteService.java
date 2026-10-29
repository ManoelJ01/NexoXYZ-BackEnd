package com.nexoxyz;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

@Service
public class RouteService {
    public record Point(double lat, double lng) {}
    public record TollHistoryView(String id, BigDecimal amount, String currency, String source,
            String vehicleType, String billingType, int axleCount, Instant observedAt) {}
    public record TollView(String id, String externalId, String name, Double latitude, Double longitude,
            BigDecimal amount, String priceStatus, String currency, String source, String direction,
            String tollType, String vehicleType, String billingType, int axleCount, boolean isCurrent,
            Instant firstSeenAt, Instant lastSeenAt, List<TollHistoryView> history) {}
    public record RouteView(String id, String linkedTripId, String origin, String destination,
            Point originCoordinates, Point destinationCoordinates, List<List<Double>> geometry,
            String routeProvider, String providerRouteId, BigDecimal distanceMeters,
            BigDecimal durationSeconds, String vehicleType, String billingType, int axleCount,
            String tollStatus, BigDecimal tollTotal, Instant createdAt, Instant updatedAt,
            Instant lastTollQueryAt, boolean stale, String estimateMessage, List<TollView> tolls) {}
    public record RouteSummary(long routeCount, long estimatedRouteCount, BigDecimal estimatedTollTotal,
            Instant lastTollQueryAt, List<RouteView> recentRoutes) {}

    private record Geocoded(Point point) {}
    private record RoadRoute(String providerId, BigDecimal distanceMeters, BigDecimal durationSeconds,
            List<List<Double>> geometry) {}
    private record TripInput(String origin, String destination, Integer axleCount) {}
    private record RouteRow(String id, String linkedTripId, String origin, String destination,
            double originLat, double originLng, double destinationLat, double destinationLng,
            String geometryJson, String routeProvider, String providerRouteId, BigDecimal distanceMeters,
            BigDecimal durationSeconds, String vehicleType, String billingType, int axleCount,
            String tollStatus, BigDecimal tollTotal, Instant createdAt, Instant updatedAt,
            Instant lastTollQueryAt) {}

    public static final String DISPLAY_WARNING = "Valor fictício para demonstração — não representa uma tarifa real.";
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String nominatimUrl;
    private final String osrmUrl;
    private final String contactEmail;
    private final Map<String, Geocoded> geocodeCache = new ConcurrentHashMap<>();
    private Instant previousGeocodeRequest = Instant.EPOCH;

    public RouteService(JdbcTemplate db, ObjectMapper json,
            @Value("${nexo.routes.nominatim-url}") String nominatimUrl,
            @Value("${nexo.routes.osrm-url}") String osrmUrl,
            @Value("${nexo.routes.contact-email:}") String contactEmail) {
        this.db = db;
        this.json = json;
        this.nominatimUrl = nominatimUrl;
        this.osrmUrl = osrmUrl;
        this.contactEmail = contactEmail;
    }

    @Transactional
    public synchronized RouteView calculateForTrip(String ownerEmail, String tripId) {
        TripInput trip = loadTrip(tripId);
        String origin = normalize(trip.origin());
        String destination = normalize(trip.destination());
        int axles = trip.axleCount() == null ? 0 : trip.axleCount();
        if (axles != 0 && (axles < 2 || axles > 10)) bad("A configuração do caminhão deve ter de 2 a 10 eixos.");
        String vehicleType = axles == 0 ? "UNSPECIFIED" : "TRUCK_AXLES_" + axles;
        String routeKey = hash(ownerEmail + "|trip|" + tripId);
        RouteRow existing = findByTrip(tripId);
        String requestedStatus = axles == 0 ? "INSUFFICIENT_DATA" : "ESTIMATED";
        if (existing != null && existing.origin().equals(origin) && existing.destination().equals(destination)
                && existing.axleCount() == axles && existing.tollStatus().equals(requestedStatus)
                && (axles == 0 || existing.distanceMeters().signum() > 0))
            return getRoute(existing.id());

        Geocoded from = geocode(origin);
        Geocoded to = geocode(destination);
        RoadRoute road = roadRoute(from.point(), to.point());
        Instant now = Instant.now();
        boolean estimateAvailable = axles > 0 && road.distanceMeters().signum() > 0;
        String status = estimateAvailable ? "ESTIMATED" : "INSUFFICIENT_DATA";
        BigDecimal total = estimateAvailable ? estimatedTotal(road.distanceMeters(), axles) : null;
        String id = existing == null ? UUID.randomUUID().toString() : existing.id();
        if (existing == null) {
            db.update("""
                INSERT INTO route_plan(id,route_key,owner_email,linked_trip_id,origin,destination,origin_lat,origin_lng,
                  destination_lat,destination_lng,geometry_json,route_provider,provider_route_id,distance_m,duration_seconds,
                  vehicle_type,toll_billing_type,axle_count,toll_status,toll_total,created_at,updated_at,last_toll_query_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, id, routeKey, ownerEmail, tripId, origin, destination, from.point().lat(), from.point().lng(),
                to.point().lat(), to.point().lng(), writeGeometry(road.geometry()), "OSRM", road.providerId(),
                road.distanceMeters(), road.durationSeconds(), vehicleType, "NORMAL", axles, status, total,
                Timestamp.from(now), Timestamp.from(now), Timestamp.from(now));
        } else {
            db.update("""
                UPDATE route_plan SET route_key=?,origin=?,destination=?,origin_lat=?,origin_lng=?,destination_lat=?,destination_lng=?,
                  geometry_json=?,route_provider='OSRM',provider_route_id=?,distance_m=?,duration_seconds=?,vehicle_type=?,
                  toll_billing_type='NORMAL',axle_count=?,toll_status=?,toll_total=?,updated_at=?,last_toll_query_at=? WHERE id=?
                """, routeKey, origin, destination, from.point().lat(), from.point().lng(), to.point().lat(), to.point().lng(),
                writeGeometry(road.geometry()), road.providerId(), road.distanceMeters(), road.durationSeconds(), vehicleType,
                axles, status, total, Timestamp.from(now), Timestamp.from(now), id);
        }
        db.update("UPDATE route_toll SET is_current=FALSE WHERE route_id=?", id);
        if (estimateAvailable) persistEstimate(id, tripId, road.distanceMeters(), vehicleType, axles, now);
        db.update("UPDATE trip SET tolls=? WHERE id=?", total == null ? BigDecimal.ZERO : total, tripId);
        return getRoute(id);
    }

    @Transactional(readOnly = true)
    public List<RouteView> list(String ownerEmail) {
        return db.query("SELECT * FROM route_plan WHERE linked_trip_id IS NOT NULL ORDER BY updated_at DESC LIMIT 500",
                (rs, row) -> view(routeRow(rs)));
    }

    @Transactional(readOnly = true)
    public RouteView getRoute(String id) {
        try {
            RouteRow row = db.queryForObject("SELECT * FROM route_plan WHERE id=?",
                    (rs, index) -> routeRow(rs), id);
            return view(row);
        } catch (EmptyResultDataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rota não encontrada.");
        }
    }

    @Transactional(readOnly = true)
    public RouteSummary summary(String ownerEmail) {
        List<RouteView> recent = db.query("SELECT * FROM route_plan WHERE linked_trip_id IS NOT NULL ORDER BY updated_at DESC LIMIT 5",
                (rs, row) -> view(routeRow(rs)));
        Integer count = db.queryForObject("SELECT COUNT(*) FROM route_plan WHERE linked_trip_id IS NOT NULL", Integer.class);
        Integer estimated = db.queryForObject("SELECT COUNT(*) FROM route_plan WHERE linked_trip_id IS NOT NULL AND toll_status='ESTIMATED'", Integer.class);
        BigDecimal total = db.queryForObject("SELECT COALESCE(SUM(toll_total),0) FROM route_plan WHERE linked_trip_id IS NOT NULL AND toll_status='ESTIMATED'", BigDecimal.class);
        Instant last = db.query("SELECT MAX(last_toll_query_at) FROM route_plan WHERE linked_trip_id IS NOT NULL", rs -> {
            if (!rs.next() || rs.getTimestamp(1) == null) return null;
            return rs.getTimestamp(1).toInstant();
        });
        return new RouteSummary(count == null ? 0 : count, estimated == null ? 0 : estimated,
                total == null ? BigDecimal.ZERO : total, last, recent);
    }

    private TripInput loadTrip(String tripId) {
        try {
            return db.queryForObject("SELECT t.origin,t.destination,v.axle_count FROM trip t JOIN vehicle v ON v.id=t.vehicle_id WHERE t.id=?",
                    (rs, row) -> new TripInput(rs.getString(1), rs.getString(2), (Integer) rs.getObject(3)), tripId);
        } catch (EmptyResultDataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Viagem ou caminhão não encontrado.");
        }
    }

    private Geocoded geocode(String address) {
        String key = address.toLowerCase().replaceAll("\\s+", " ").trim();
        Geocoded cached = geocodeCache.get(key);
        if (cached != null) return cached;
        synchronized (geocodeCache) {
            cached = geocodeCache.get(key);
            if (cached != null) return cached;
            long elapsed = Duration.between(previousGeocodeRequest, Instant.now()).toMillis();
            if (elapsed < 1100) try { Thread.sleep(1100 - elapsed); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw unavailable("Geocodificação interrompida."); }
            previousGeocodeRequest = Instant.now();
        }
        try {
            String query = "?q=" + enc(address) + "&countrycodes=br&format=jsonv2&limit=1&accept-language=pt-BR";
            if (!contactEmail.isBlank()) query += "&email=" + enc(contactEmail);
            JsonNode response = get(nominatimUrl + query, Map.of("User-Agent", "NEXO logistics route planning/1.0"));
            if (!response.isArray() || response.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Não foi possível localizar: " + address);
            JsonNode first = response.get(0);
            Geocoded value = new Geocoded(new Point(Double.parseDouble(first.path("lat").asText()), Double.parseDouble(first.path("lon").asText())));
            geocodeCache.put(key, value);
            return value;
        } catch (ResponseStatusException ex) { throw ex; }
        catch (Exception ex) { throw unavailable("Serviço de geocodificação indisponível."); }
    }

    private RoadRoute roadRoute(Point from, Point to) {
        String url = osrmUrl.replaceAll("/$", "") + "/route/v1/driving/" + from.lng() + "," + from.lat() + ";" + to.lng() + "," + to.lat() + "?overview=full&geometries=geojson&steps=false";
        try {
            JsonNode response = get(url, Map.of());
            JsonNode route = response.path("routes").path(0);
            if (!"Ok".equals(response.path("code").asText()) || route.isMissingNode()) throw unavailable("Não foi possível calcular uma rota rodoviária.");
            List<List<Double>> points = new ArrayList<>();
            for (JsonNode pair : route.path("geometry").path("coordinates"))
                if (pair.size() >= 2) points.add(List.of(pair.get(0).asDouble(), pair.get(1).asDouble()));
            if (points.size() < 2) throw unavailable("O roteador não retornou uma geometria válida.");
            return new RoadRoute(null, BigDecimal.valueOf(route.path("distance").asDouble()).setScale(2, RoundingMode.HALF_UP),
                    BigDecimal.valueOf(route.path("duration").asDouble()).setScale(2, RoundingMode.HALF_UP), points);
        } catch (ResponseStatusException ex) { throw ex; }
        catch (Exception ex) { throw unavailable("Serviço de roteamento indisponível."); }
    }

    private BigDecimal estimatedTotal(BigDecimal distanceMeters, int axles) {
        BigDecimal km = distanceMeters.divide(new BigDecimal("1000"), 4, RoundingMode.HALF_UP);
        BigDecimal perKm = new BigDecimal("0.20").add(new BigDecimal("0.12").multiply(BigDecimal.valueOf(axles)));
        return km.multiply(perKm).setScale(2, RoundingMode.HALF_UP);
    }

    private void persistEstimate(String routeId, String tripId, BigDecimal distanceMeters, String vehicleType, int axles, Instant observed) {
        BigDecimal amount = estimatedTotal(distanceMeters, axles);
        String externalId = "DEMO-ROUTE-" + tripId;
        List<String> ids = db.query("SELECT id FROM route_toll WHERE route_id=? AND external_id=? AND vehicle_type=?",
                (rs, row) -> rs.getString(1), routeId, externalId, vehicleType);
        String id = ids.isEmpty() ? UUID.randomUUID().toString() : ids.getFirst();
        BigDecimal previous = ids.isEmpty() ? null : db.queryForObject("SELECT amount FROM route_toll WHERE id=?", BigDecimal.class, id);
        if (ids.isEmpty()) {
            db.update("""
                INSERT INTO route_toll(id,route_id,external_id,name,latitude,longitude,amount,price_status,currency,source,direction,toll_type,
                  vehicle_type,billing_type,axle_count,is_current,first_seen_at,last_seen_at)
                VALUES(?,?,?,?,NULL,NULL,?,'ESTIMATED','BRL','DEMO_ESTIMATE',NULL,'ROUTE_TOTAL',?,'NORMAL',?,TRUE,?,?)
                """, id, routeId, externalId, "Estimativa demonstrativa total (sem praças oficiais)", amount,
                vehicleType, axles, Timestamp.from(observed), Timestamp.from(observed));
        } else {
            db.update("UPDATE route_toll SET name=?,amount=?,price_status='ESTIMATED',currency='BRL',source='DEMO_ESTIMATE',toll_type='ROUTE_TOTAL',axle_count=?,is_current=TRUE,last_seen_at=? WHERE id=?",
                    "Estimativa demonstrativa total (sem praças oficiais)", amount, axles, Timestamp.from(observed), id);
        }
        if (previous == null || previous.compareTo(amount) != 0) {
            db.update("INSERT INTO toll_price_history(id,route_toll_id,amount,currency,source,vehicle_type,billing_type,axle_count,observed_at) VALUES(?,?,?,'BRL','DEMO_ESTIMATE',?,'NORMAL',?,?)",
                    UUID.randomUUID().toString(), id, amount, vehicleType, axles, Timestamp.from(observed));
        }
    }

    private RouteRow findByTrip(String tripId) {
        List<RouteRow> rows = db.query("SELECT * FROM route_plan WHERE linked_trip_id=? ORDER BY updated_at DESC", (rs, row) -> routeRow(rs), tripId);
        return rows.isEmpty() ? null : rows.getFirst();
    }
    private RouteRow routeRow(ResultSet rs) throws SQLException {
        Timestamp created = rs.getTimestamp("created_at"), updated = rs.getTimestamp("updated_at"), queried = rs.getTimestamp("last_toll_query_at");
        return new RouteRow(rs.getString("id"), rs.getString("linked_trip_id"), rs.getString("origin"), rs.getString("destination"),
                rs.getDouble("origin_lat"), rs.getDouble("origin_lng"), rs.getDouble("destination_lat"), rs.getDouble("destination_lng"),
                rs.getString("geometry_json"), rs.getString("route_provider"), rs.getString("provider_route_id"), rs.getBigDecimal("distance_m"),
                rs.getBigDecimal("duration_seconds"), rs.getString("vehicle_type"), rs.getString("toll_billing_type"), rs.getInt("axle_count"),
                rs.getString("toll_status"), rs.getBigDecimal("toll_total"), created.toInstant(), updated.toInstant(), queried == null ? null : queried.toInstant());
    }
    private RouteView view(RouteRow route) {
        try {
            List<List<Double>> geometry = new ArrayList<>();
            for (JsonNode point : json.readTree(route.geometryJson())) geometry.add(List.of(point.get(0).asDouble(), point.get(1).asDouble()));
            List<TollView> tolls = db.query("SELECT * FROM route_toll WHERE route_id=? ORDER BY first_seen_at", (rs, row) -> tollView(rs), route.id());
            String message = switch (route.tollStatus()) {
                case "INSUFFICIENT_DATA" -> route.axleCount() == 0
                        ? "Informe a quantidade de eixos no cadastro do caminhão para gerar a estimativa."
                        : "O serviço de roteamento não informou distância suficiente para estimar o pedágio.";
                case "PENDING" -> "Rota ou configuração alterada; aguardando atualização da geometria e estimativa.";
                case "UNAVAILABLE" -> "A geometria da rota não está disponível no momento.";
                case "LEGACY_UNVERIFIED" -> "Dados de pedágio antigos foram preservados, mas não são considerados atuais. Atualize a rota da viagem.";
                default -> DISPLAY_WARNING;
            };
            return new RouteView(route.id(), route.linkedTripId(), route.origin(), route.destination(), new Point(route.originLat(), route.originLng()),
                    new Point(route.destinationLat(), route.destinationLng()), geometry, route.routeProvider(), route.providerRouteId(),
                    route.distanceMeters(), route.durationSeconds(), route.vehicleType(), route.billingType(), route.axleCount(), route.tollStatus(),
                    route.tollTotal(), route.createdAt(), route.updatedAt(), route.lastTollQueryAt(), false, message, tolls);
        } catch (Exception ex) { throw new IllegalStateException("Geometria de rota inválida no banco.", ex); }
    }
    private TollView tollView(ResultSet rs) throws SQLException {
        String id = rs.getString("id");
        List<TollHistoryView> history = db.query("SELECT * FROM toll_price_history WHERE route_toll_id=? ORDER BY observed_at DESC",
                (h, row) -> new TollHistoryView(h.getString("id"), h.getBigDecimal("amount"), h.getString("currency"), h.getString("source"),
                        h.getString("vehicle_type"), h.getString("billing_type"), h.getInt("axle_count"), h.getTimestamp("observed_at").toInstant()), id);
        return new TollView(id, rs.getString("external_id"), rs.getString("name"), nullableDouble(rs,"latitude"), nullableDouble(rs,"longitude"),
                rs.getBigDecimal("amount"), rs.getString("price_status"), rs.getString("currency"), rs.getString("source"), rs.getString("direction"),
                rs.getString("toll_type"), rs.getString("vehicle_type"), rs.getString("billing_type"), rs.getInt("axle_count"), rs.getBoolean("is_current"),
                rs.getTimestamp("first_seen_at").toInstant(), rs.getTimestamp("last_seen_at").toInstant(), history);
    }
    private JsonNode get(String url, Map<String,String> headers) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(12)).GET();
        headers.forEach(request::header);
        request.header("Accept", "application/json");
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) throw new IOException("HTTP " + response.statusCode());
        return json.readTree(response.body());
    }
    private String writeGeometry(List<List<Double>> geometry) { ArrayNode array = json.createArrayNode(); geometry.forEach(p -> array.add(json.valueToTree(p))); return array.toString(); }
    private static String normalize(String text) {
        if (text == null || text.isBlank() || text.length() > 180) bad("Origem e destino são obrigatórios (máximo 180 caracteres).");
        return text.trim().replaceAll("\\s+", " ");
    }
    private static String enc(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }
    private static Double nullableDouble(ResultSet rs, String name) throws SQLException { double value = rs.getDouble(name); return rs.wasNull() ? null : value; }
    private static ResponseStatusException unavailable(String message) { return new ResponseStatusException(HttpStatus.BAD_GATEWAY, message); }
    private static void bad(String message) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
