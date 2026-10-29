package com.nexoxyz;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/insights")
public class InsightsController {
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private final OperationRepository repository;
    public InsightsController(OperationRepository repository) { this.repository = repository; }

    @GetMapping("/metrics")
    public Map<String,Object> metrics(@RequestParam(required = false) String from,
        @RequestParam(required = false) String to, @RequestParam(required = false) String vehicleId) {
        LocalDate start = parseDate(from), end = parseDate(to);
        if (start != null && end != null && start.isAfter(end))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Período inválido.");
        JsonNode data = repository.read().data();
        double km = 0, consumed = 0, fuelCost = 0, maintenanceCost = 0, tolls = 0;
        int completed = 0, trips = 0, late = 0;
        for (JsonNode t : data.path("trips")) {
            if (!matches(t, vehicleId) || !inPeriod(t.path("status").asText().equals("Concluída") ? t.path("arrival").asText() : t.path("departure").asText(), start, end)) continue;
            trips++;
            String status = t.path("status").asText();
            if (status.equals("Concluída")) {
                completed++;
                km += num(t,"endKm") - num(t,"startKm");
                consumed += num(t,"consumedLiters");
                tolls += num(t,"tolls");
            }
            if (!status.equals("Planejada") && !status.equals("Cancelada") && late(t)) late++;
        }
        for (JsonNode f : data.path("fuels"))
            if (matches(f,vehicleId) && inPeriod(f.path("date").asText(),start,end)) fuelCost += num(f,"cost");
        for (JsonNode m : data.path("maintenances"))
            if (matches(m,vehicleId) && m.path("status").asText().equals("Concluída") && inPeriod(m.path("date").asText(),start,end)) maintenanceCost += num(m,"cost");
        double cost = fuelCost + maintenanceCost;
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("trips", trips); result.put("completed", completed); result.put("late", late);
        result.put("km", km); result.put("consumedLiters", consumed);
        result.put("fuelCost", fuelCost); result.put("maintenanceCost", maintenanceCost);
        result.put("estimatedTolls", tolls); result.put("tolls", tolls); result.put("cost", cost);
        result.put("costKm", km > 0 ? cost / km : 0);
        result.put("costTrip", completed > 0 ? cost / completed : 0);
        result.put("consumption", consumed > 0 ? km / consumed : 0);
        return result;
    }

    @GetMapping("/alerts")
    public List<Map<String,String>> alerts() {
        JsonNode data = repository.read().data();
        List<Map<String,String>> result = new ArrayList<>();
        JsonNode settings = data.path("settings");
        for (JsonNode trip : data.path("trips")) {
            JsonNode vehicle = find(data.path("vehicles"), trip.path("vehicleId").asText());
            if (vehicle == null) continue;
            String status = trip.path("status").asText();
            if (late(trip) && !status.equals("Concluída") && !status.equals("Planejada") && !status.equals("Cancelada"))
                add(result,data,"late-"+text(trip,"id")+"-"+text(trip,"expected"),vehicle,trip,
                    "Viagem atrasada","Alto",text(trip,"id")+": entrega para "+text(trip,"destination")+" fora do prazo.",
                    "Risco ao nível de serviço.","Operação","Confirmar nova previsão e avisar o cliente.");
            if (status.equals("Parada") && stoppedHours(trip) > num(settings,"stopHours"))
                add(result,data,"stop-"+text(trip,"id")+"-"+text(trip,"stoppedAt"),vehicle,trip,
                    "Parada excessiva","Crítico",text(vehicle,"plate")+": parada acima do limite.",
                    "Possível interrupção de entrega; causa não confirmada.","Operação","Verificar motorista e motivo da parada.");
        }
        for (JsonNode v : data.path("vehicles")) {
            if (text(v,"status").equals("Inativo")) continue;
            double next = num(v,"lastServiceKm") + num(v,"interval");
            double remaining = next - num(v,"km");
            if (remaining <= 0)
                add(result,data,"service-"+text(v,"id")+"-"+formatId(next),v,null,"Manutenção vencida","Crítico",
                    text(v,"plate")+": revisão vencida.","Risco de falha mecânica.","Manutenção","Priorizar inspeção e ordem de serviço.");
            else if (remaining <= num(settings,"nearKm"))
                add(result,data,"near-"+text(v,"id")+"-"+formatId(next),v,null,"Revisão próxima","Baixo",
                    text(v,"plate")+": "+Math.round(remaining)+" km para revisão.","Planejamento antecipado evita parada.","Manutenção","Agendar revisão preventiva.");
            double consumed = 0, km = 0;
            for (JsonNode t : data.path("trips"))
                if (text(t,"vehicleId").equals(text(v,"id")) && text(t,"status").equals("Concluída")) {
                    consumed += num(t,"consumedLiters"); km += num(t,"endKm") - num(t,"startKm");
                }
            double rate = consumed > 0 ? km / consumed : 0;
            if (rate > 0 && rate < num(v,"reference") * (1 - num(settings,"consumptionTolerance") / 100))
                add(result,data,"consumption-"+text(v,"id"),v,null,"Consumo elevado","Médio",
                    text(v,"plate")+": consumo abaixo da referência.","Pode elevar custo; causa não confirmada.","Financeiro e Manutenção","Verificar carga, rota, pneus e registros.");
        }
        for (JsonNode f : data.path("fuels")) {
            double price = num(f,"cost") / num(f,"liters");
            if (price >= 4 && price <= 8.5) continue;
            JsonNode vehicle = find(data.path("vehicles"),text(f,"vehicleId"));
            if (vehicle != null)
                add(result,data,"fuel-"+text(f,"id"),vehicle,null,"Divergência de abastecimento","Médio",
                    text(f,"id")+": preço por litro fora da faixa configurada.","Possível erro de lançamento.","Financeiro","Conferir comprovante, litros e valor.");
        }
        result.sort(Comparator.comparingInt(a -> switch (a.get("severity")) {
            case "Crítico" -> 0; case "Alto" -> 1; case "Médio" -> 2; default -> 3;
        }));
        return result;
    }

    @GetMapping("/executive")
    public Map<String,Object> executive() {
        JsonNode data = repository.read().data();
        List<Map<String,String>> critical = alerts().stream()
            .filter(alert -> "Crítico".equals(alert.get("severity"))).limit(5).toList();
        long available = 0, live = 0;
        for (JsonNode vehicle : data.path("vehicles"))
            if ("Disponível".equals(vehicle.path("status").asText())) available++;
        for (JsonNode trip : data.path("trips"))
            if ("Em andamento".equals(trip.path("status").asText()) || "Parada".equals(trip.path("status").asText())) live++;
        Map<String,Object> totals = metrics(null, null, null);
        return Map.of("vehicles", data.path("vehicles").size(), "availableVehicles", available,
            "liveTrips", live, "trips", totals.get("trips"), "lateTrips", totals.get("late"),
            "cost", totals.get("cost"), "costKm", totals.get("costKm"), "criticalAlerts", critical);
    }

    private static boolean matches(JsonNode item, String vehicleId) {
        return vehicleId == null || vehicleId.isBlank() || vehicleId.equals(text(item,"vehicleId"));
    }
    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) return null;
        try { return LocalDate.parse(value); }
        catch (Exception ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Data inválida."); }
    }
    private static boolean inPeriod(String iso, LocalDate from, LocalDate to) {
        LocalDate date = Instant.parse(iso).atZone(ZONE).toLocalDate();
        return (from == null || !date.isBefore(from)) && (to == null || !date.isAfter(to));
    }
    private static boolean late(JsonNode t) {
        String arrival = text(t,"arrival");
        return Instant.parse(arrival.isBlank() ? Instant.now().toString() : arrival).isAfter(Instant.parse(text(t,"expected")));
    }
    private static double stoppedHours(JsonNode t) {
        double hours = 0;
        for (JsonNode stop : t.path("stops")) {
            String end = text(stop,"end");
            hours += (Instant.parse(end.isBlank() ? Instant.now().toString() : end).toEpochMilli() -
                Instant.parse(text(stop,"start")).toEpochMilli()) / 3_600_000.0;
        }
        return hours;
    }
    private static JsonNode find(JsonNode array, String id) {
        for (JsonNode item : array) if (text(item,"id").equals(id)) return item;
        return null;
    }
    private static String formatId(double value) { return value == Math.rint(value) ? Long.toString((long)value) : Double.toString(value); }
    private static String text(JsonNode node, String key) { return node.path(key).asText(""); }
    private static double num(JsonNode node, String key) { return node.path(key).asDouble(); }
    private static void add(List<Map<String,String>> result, JsonNode data, String id, JsonNode vehicle, JsonNode trip,
        String kind, String severity, String problem, String impact, String owner, String action) {
        Map<String,String> a = new LinkedHashMap<>();
        a.put("id",id); a.put("vehicleId",text(vehicle,"id"));
        if (trip != null) a.put("tripId",text(trip,"id"));
        a.put("kind",kind); a.put("severity",severity); a.put("problem",problem);
        a.put("impact",impact); a.put("owner",owner); a.put("action",action);
        String resolvedAt = data.path("resolved").path(id).asText("");
        if (!resolvedAt.isBlank()) a.put("resolvedAt",resolvedAt);
        result.add(a);
    }
}
