package com.nexoxyz;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/state")
public class StateController {
    private final OperationRepository repository;
    public StateController(OperationRepository repository) { this.repository = repository; }
    public record State(long revision, JsonNode data) {}
    public record Update(long revision, JsonNode data) {}

    @GetMapping public State get(@AuthenticationPrincipal Jwt user) {
        State state = repository.read();
        String role = user.getClaimAsString("scope");
        ObjectNode visible = (ObjectNode) state.data().deepCopy();
        for (String section : Set.of("vehicles", "drivers", "trips", "fuels", "maintenances", "resolved", "history")) {
            String module = switch (section) {
                case "vehicles" -> "vehicles";
                case "drivers" -> "drivers";
                case "trips" -> "trips";
                case "fuels" -> "finance";
                case "maintenances" -> "maintenance";
                default -> "alerts";
            };
            if (!viewAllowed(role, module, state.data())) visible.set(section, visible.path(section).isArray()
                ? tools.jackson.databind.node.JsonNodeFactory.instance.arrayNode()
                : tools.jackson.databind.node.JsonNodeFactory.instance.objectNode());
        }
        return new State(state.revision(), visible);
    }

    @PutMapping
    @Transactional
    public State update(@RequestBody Update update, @AuthenticationPrincipal Jwt user) {
        if (update.data() == null || update.data().toString().length() > 2_000_000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Estado excede o limite.");
        State previous = repository.read();
        String role = user.getClaimAsString("scope");
        ObjectNode effective = (ObjectNode) update.data().deepCopy();
        for (String section : Set.of("vehicles", "drivers", "trips", "fuels", "maintenances", "resolved", "history")) {
            String module = switch (section) {
                case "vehicles" -> "vehicles";
                case "drivers" -> "drivers";
                case "trips" -> "trips";
                case "fuels" -> "finance";
                case "maintenances" -> "maintenance";
                default -> "alerts";
            };
            if (!viewAllowed(role, module, previous.data())) effective.set(section, previous.data().path(section).deepCopy());
        }
        validate(effective);
        validateTransition(previous.data(), effective);
        validatePermissions(role, previous.data(), effective);
        return repository.save(update.revision(), effective);
    }

    static boolean viewAllowed(String role, String module, JsonNode data) {
        if ("Administrador".equals(role)) return true;
        JsonNode configured = data.path("settings").path("permissions").path(role);
        if (!configured.isMissingNode() && !configured.isEmpty() && configured.has(module)) return configured.path(module).path("view").asBoolean(false);
        if ("esg".equals(module)) return "Administrador".equals(role) || "Financeiro".equals(role) || "Diretoria".equals(role) || role.startsWith("Opera");
        return switch (role) {
            case "Operação" -> Set.of("vehicles", "drivers", "trips", "alerts").contains(module);
            case "Manutenção" -> Set.of("vehicles", "maintenance", "alerts").contains(module);
            case "Financeiro" -> Set.of("vehicles", "trips", "finance", "maintenance", "alerts").contains(module);
            default -> false;
        };
    }

    static boolean writeAllowed(String role, String module, JsonNode data) {
        if ("Administrador".equals(role)) return true;
        JsonNode configured = data.path("settings").path("permissions").path(role);
        if (!configured.isMissingNode() && !configured.isEmpty()) return configured.path(module).path("write").asBoolean(false);
        return switch (role) {
            case "Operação" -> Set.of("vehicles", "drivers", "trips", "alerts").contains(module);
            case "Manutenção" -> Set.of("vehicles", "maintenance", "alerts").contains(module);
            case "Financeiro" -> Set.of("finance", "alerts").contains(module);
            default -> false;
        };
    }

    static void validate(JsonNode d) {
        if (d.path("version").asInt() != 1) bad("Versão de dados inválida.");
        Set<String> vehicleIds = ids(d, "vehicles");
        Set<String> driverIds = ids(d, "drivers");
        ids(d, "trips"); ids(d, "fuels"); ids(d, "maintenances");
        if (!d.path("resolved").isObject() || !d.path("history").isArray() || !d.path("settings").isObject()) bad("Estrutura incompleta.");
        Set<String> plates = new HashSet<>();
        for (JsonNode v : d.path("vehicles")) {
            String plate = v.path("plate").asText("").replace("-", "").toUpperCase();
            JsonNode axles = v.path("axleCount");
            if (!plate.matches("[A-Z]{3}[0-9][A-Z0-9][0-9]{2}") || !plates.add(plate) ||
                !validNumber(v,"km",0,false) || !validNumber(v,"interval",0,true) ||
                !validNumber(v,"reference",0,true) || !validNumber(v,"lastServiceKm",0,false) ||
                v.path("lastServiceKm").asDouble() > v.path("km").asDouble() ||
                (!axles.isMissingNode() && !axles.isNull() && (!axles.isIntegralNumber() || axles.asInt() < 2 || axles.asInt() > 10)) ||
                !Set.of("Disponível","Em viagem","Parado","Em manutenção","Inativo").contains(v.path("status").asText())) bad("Veículo inválido.");
        }
        Set<String> documents = new HashSet<>();
        Map<String,JsonNode> drivers = new HashMap<>();
        for (JsonNode driver : d.path("drivers")) {
            if (!driver.path("vehicleId").asText("").isBlank() && !vehicleIds.contains(driver.path("vehicleId").asText())) bad("Veículo do motorista não existe.");
            if (driver.path("name").asText("").isBlank() || driver.path("document").asText("").isBlank() ||
                !documents.add(driver.path("document").asText())) bad("Motorista inválido.");
            drivers.put(driver.path("id").asText(), driver);
        }
        for (JsonNode t : d.path("trips")) {
            if (!vehicleIds.contains(t.path("vehicleId").asText()) || !driverIds.contains(t.path("driverId").asText()) ||
                !Set.of("Planejada", "Em andamento", "Parada", "Concluída", "Cancelada").contains(t.path("status").asText())) bad("Viagem inválida.");
            if (t.path("origin").asText("").isBlank() || t.path("destination").asText("").isBlank() ||
                !validNumber(t,"tolls",0,false) || !validNumber(t,"startKm",0,false) ||
                !validNumber(t,"endKm",0,false) || !validNumber(t,"consumedLiters",0,false) ||
                !validInstant(t.path("departure").asText()) || !validInstant(t.path("expected").asText())) bad("Dados de viagem inválidos.");
            if ("Planejada".equals(t.path("status").asText()) &&
                !Instant.parse(t.path("expected").asText()).isAfter(Instant.parse(t.path("departure").asText()))) bad("Prazo deve ser posterior à saída planejada.");
            if ("Concluída".equals(t.path("status").asText()) &&
                (t.path("endKm").asDouble() <= t.path("startKm").asDouble() || t.path("consumedLiters").asDouble() <= 0 ||
                    !validInstant(t.path("arrival").asText()))) bad("Conclusão de viagem inválida.");
            if (!t.path("stops").isArray()) bad("Histórico de paradas inválido.");
            for (JsonNode stop : t.path("stops"))
                if (!validInstant(stop.path("start").asText()) ||
                    (!stop.path("end").asText().isBlank() &&
                        (!validInstant(stop.path("end").asText()) || Instant.parse(stop.path("end").asText()).isBefore(Instant.parse(stop.path("start").asText())))))
                    bad("Intervalo de parada inválido.");
        }
        Set<String> busyVehicles = new HashSet<>();
        Set<String> busyDrivers = new HashSet<>();
        for (JsonNode t : d.path("trips")) {
            String status = t.path("status").asText();
            if (!status.equals("Em andamento") && !status.equals("Parada")) continue;
            if (!busyVehicles.add(t.path("vehicleId").asText()) || !busyDrivers.add(t.path("driverId").asText()))
                bad("Veículo ou motorista em mais de uma viagem ativa.");
            if (!drivers.get(t.path("driverId").asText()).path("active").asBoolean()) bad("Motorista inativo em viagem.");
            String expectedStatus = status.equals("Parada") ? "Parado" : "Em viagem";
            boolean matching = false;
            for (JsonNode v : d.path("vehicles"))
                if (v.path("id").asText().equals(t.path("vehicleId").asText()))
                    matching = expectedStatus.equals(v.path("status").asText());
            if (!matching) bad("Status do veículo inconsistente com a viagem.");
        }
        for (JsonNode f : d.path("fuels"))
            if (!vehicleIds.contains(f.path("vehicleId").asText()) || !validInstant(f.path("date").asText()) ||
                !validNumber(f,"cost",0,true) || !validNumber(f,"liters",0,true) || !validNumber(f,"km",0,false)) bad("Abastecimento inválido.");
        for (JsonNode a : d.path("fuels")) for (JsonNode b : d.path("fuels")) {
            if (a == b || !a.path("vehicleId").asText().equals(b.path("vehicleId").asText())) continue;
            Instant atA = Instant.parse(a.path("date").asText());
            Instant atB = Instant.parse(b.path("date").asText());
            if (atA.isBefore(atB) && a.path("km").asDouble() > b.path("km").asDouble()) bad("Quilometragem de abastecimentos fora de ordem.");
        }
        Set<String> pendingVehicles = new HashSet<>();
        for (JsonNode m : d.path("maintenances")) {
            if (!vehicleIds.contains(m.path("vehicleId").asText()) ||
                !Set.of("Aberta","Em andamento","Concluída").contains(m.path("status").asText()) ||
                !Set.of("Preventiva","Corretiva").contains(m.path("type").asText()) ||
                !validNumber(m,"cost",0,false) || !validNumber(m,"km",0,false) ||
                !validNumber(m,"interval",0,true) || !validInstant(m.path("date").asText())) bad("Ordem de serviço inválida.");
            if (!"Concluída".equals(m.path("status").asText())) pendingVehicles.add(m.path("vehicleId").asText());
        }
        for (JsonNode v : d.path("vehicles")) {
            String id = v.path("id").asText();
            if (pendingVehicles.contains(id) && (!"Em manutenção".equals(v.path("status").asText()) || busyVehicles.contains(id)))
                bad("Veículo com ordem pendente precisa permanecer em manutenção.");
        }
        Set<String> historyIds = new HashSet<>();
        for (JsonNode alert : d.path("history")) {
            String id = alert.path("id").asText("");
            if (id.isBlank() || !historyIds.add(id) || !vehicleIds.contains(alert.path("vehicleId").asText()) ||
                !validInstant(alert.path("resolvedAt").asText()) ||
                !alert.path("resolvedAt").asText().equals(d.path("resolved").path(id).asText())) bad("Histórico de alertas inválido.");
        }
        var resolvedFields = d.path("resolved").properties();
        for (var entry : resolvedFields)
            if (!historyIds.contains(entry.getKey())) bad("Resolução sem histórico.");
        JsonNode s = d.path("settings");
        if (!validNumber(s,"stopHours",0,true) || s.path("stopHours").asDouble() > 72 ||
            !validNumber(s,"consumptionTolerance",0,true) || s.path("consumptionTolerance").asDouble() > 90 ||
            !validNumber(s,"nearKm",0,true) || s.path("nearKm").asDouble() > 20000) bad("Regras inválidas.");
    }

    static void validatePermissions(String role, JsonNode before, JsonNode after) {
        if ("Administrador".equals(role)) return;
        JsonNode configured = before.path("settings").path("permissions").path(role);
        Set<String> allowed = new java.util.HashSet<>();
        if (configured.isMissingNode() || configured.isEmpty()) {
            allowed.addAll(switch (role) {
                case "Operação" -> Set.of("vehicles", "drivers", "trips", "resolved", "history");
                case "Manutenção" -> Set.of("vehicles", "maintenances", "resolved", "history");
                case "Financeiro" -> Set.of("fuels", "resolved", "history");
                default -> Set.of();
            });
        } else {
            if (configured.path("vehicles").path("write").asBoolean()) allowed.add("vehicles");
            if (configured.path("drivers").path("write").asBoolean()) allowed.add("drivers");
            if (configured.path("trips").path("write").asBoolean()) allowed.add("trips");
            if (configured.path("finance").path("write").asBoolean()) allowed.add("fuels");
            if (configured.path("maintenance").path("write").asBoolean()) allowed.add("maintenances");
            if (configured.path("alerts").path("write").asBoolean()) allowed.addAll(Set.of("resolved", "history"));
        }
        for (String group : Set.of("vehicles", "drivers", "trips", "fuels", "maintenances", "resolved", "history", "settings"))
            if (!allowed.contains(group) && !equivalent(before.path(group), after.path(group)))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Perfil sem permissão para alterar " + group + ".");
    }

    static void validateTransition(JsonNode oldData, JsonNode newData) {
        Map<String, Set<String>> allowed = Map.of(
            "Planejada", Set.of("Planejada", "Em andamento", "Cancelada"),
            "Em andamento", Set.of("Em andamento", "Parada", "Concluída"),
            "Parada", Set.of("Parada", "Em andamento", "Concluída"),
            "Concluída", Set.of("Concluída"), "Cancelada", Set.of("Cancelada"));
        for (JsonNode oldTrip : oldData.path("trips")) {
            JsonNode next = null;
            for (JsonNode candidate : newData.path("trips"))
                if (candidate.path("id").asText().equals(oldTrip.path("id").asText())) { next = candidate; break; }
            if (next == null) { if (Set.of("Em andamento", "Parada").contains(oldTrip.path("status").asText())) bad("Encerre a viagem ativa antes de excluí-la."); continue; } if (!allowed.getOrDefault(oldTrip.path("status").asText(), Set.of()).contains(next.path("status").asText())) bad("Transição de viagem inválida.");
            String oldStatus = oldTrip.path("status").asText();
            String nextStatus = next.path("status").asText();
            if ((oldStatus.equals("Concluída") || oldStatus.equals("Cancelada")) && !equivalent(oldTrip,next))
                bad("Viagem encerrada não pode ser alterada.");
            if (oldStatus.equals("Planejada") && nextStatus.equals("Em andamento")) {
                JsonNode vehicle = find(oldData.path("vehicles"), oldTrip.path("vehicleId").asText());
                JsonNode driver = find(oldData.path("drivers"), oldTrip.path("driverId").asText());
                if (vehicle == null || driver == null || !"Disponível".equals(vehicle.path("status").asText()) ||
                    !driver.path("active").asBoolean() ||
                    next.path("startKm").asDouble() != vehicle.path("km").asDouble())
                    bad("Veículo ou motorista indisponível para iniciar viagem.");
            }
            if (!oldStatus.equals(nextStatus) && nextStatus.equals("Concluída")) {
                JsonNode vehicle = find(newData.path("vehicles"), oldTrip.path("vehicleId").asText());
                if (vehicle == null || vehicle.path("km").asDouble() < next.path("endKm").asDouble() ||
                    !"Disponível".equals(vehicle.path("status").asText())) bad("Conclusão não atualizou o veículo.");
            }
        }
        for (JsonNode newTrip : newData.path("trips")) {
            if (find(oldData.path("trips"), newTrip.path("id").asText()) != null) continue;
            JsonNode vehicle = find(oldData.path("vehicles"), newTrip.path("vehicleId").asText());
            JsonNode driver = find(oldData.path("drivers"), newTrip.path("driverId").asText());
            if (!"Planejada".equals(newTrip.path("status").asText()) || vehicle == null ||
                !"Disponível".equals(vehicle.path("status").asText()) || driver == null || !driver.path("active").asBoolean())
                bad("Nova viagem exige recursos disponíveis.");
        }
        Map<String, Set<String>> orderTransitions = Map.of(
            "Aberta", Set.of("Aberta", "Em andamento", "Concluída"),
            "Em andamento", Set.of("Em andamento", "Concluída"),
            "Concluída", Set.of("Concluída"));
        for (JsonNode oldOrder : oldData.path("maintenances")) {
            JsonNode next = find(newData.path("maintenances"), oldOrder.path("id").asText());
            if (next != null && (!orderTransitions.getOrDefault(oldOrder.path("status").asText(), Set.of()).contains(next.path("status").asText()) ||
                (oldOrder.path("status").asText().equals("Concluída") && !equivalent(oldOrder,next))))
                bad("Transição de manutenção inválida.");
        }
        for (JsonNode order : newData.path("maintenances")) {
            if (find(oldData.path("maintenances"), order.path("id").asText()) != null) continue;
            JsonNode vehicle = find(oldData.path("vehicles"), order.path("vehicleId").asText());
            if (!"Aberta".equals(order.path("status").asText()) || vehicle == null ||
                Set.of("Inativo","Em viagem","Parado").contains(vehicle.path("status").asText()))
                bad("Veículo indisponível para manutenção.");
        }
        for (JsonNode oldVehicle : oldData.path("vehicles"))
            for (JsonNode next : newData.path("vehicles"))
                if (next.path("id").asText().equals(oldVehicle.path("id").asText()) &&
                    next.path("km").asDouble() < oldVehicle.path("km").asDouble()) bad("A quilometragem não pode retroceder.");
    }

    private static Set<String> ids(JsonNode d, String group) {
        JsonNode values = d.path(group);
        if (!values.isArray()) bad("Coleção ausente: " + group);
        Set<String> ids = new HashSet<>();
        for (JsonNode value : values) {
            String id = value.path("id").asText("");
            if (id.isBlank() || !ids.add(id)) bad("Identificador inválido em " + group);
        }
        return ids;
    }
    private static boolean validNumber(JsonNode node, String field, double min, boolean strict) {
        JsonNode value = node.path(field);
        double n = value.asDouble();
        return value.isNumber() && Double.isFinite(n) && (strict ? n > min : n >= min);
    }
    private static boolean validInstant(String value) {
        try { Instant.parse(value); return true; }
        catch (Exception ex) { return false; }
    }
    private static JsonNode find(JsonNode array, String id) {
        for (JsonNode value : array)
            if (id.equals(value.path("id").asText())) return value;
        return null;
    }
    private static boolean equivalent(JsonNode a, JsonNode b) {
        if (a.isNumber() && b.isNumber()) return Double.compare(a.asDouble(), b.asDouble()) == 0;
        if (a.isArray() && b.isArray()) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) if (!equivalent(a.get(i), b.get(i))) return false;
            return true;
        }
        if (a.isObject() && b.isObject()) {
            if (a.size() != b.size()) return false;
            for (var entry : a.properties())
                if (!equivalent(entry.getValue(), b.path(entry.getKey()))) return false;
            return true;
        }
        return a.equals(b);
    }
    private static void bad(String message) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
