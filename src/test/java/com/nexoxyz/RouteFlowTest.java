package com.nexoxyz;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.datasource.url=jdbc:h2:mem:nexo_routes;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
    "nexo.jwt.secret=abcdefghijklmnopqrstuvwxyz123456", "nexo.bootstrap.email=routes@example.test",
    "nexo.bootstrap.password=strong-test-password"
})
class RouteFlowTest {
    private static final AtomicInteger roadCalls = new AtomicInteger();
    private static final HttpServer providers;
    static {
        try {
            providers = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            providers.createContext("/search", exchange -> {
                String query = exchange.getRequestURI().getRawQuery();
                boolean origin = query != null && query.contains("Jo%C3%A3o+Pessoa");
                String lat = origin ? "-7.1195" : "-8.0476";
                String lon = origin ? "-34.8450" : "-34.8770";
                respond(exchange, 200, "[{\"lat\":\"" + lat + "\",\"lon\":\"" + lon + "\"}]");
            });
            providers.createContext("/route/v1/driving", exchange -> {
                roadCalls.incrementAndGet();
                respond(exchange, 200, "{\"code\":\"Ok\",\"routes\":[{\"distance\":123400,\"duration\":7200,\"geometry\":{\"type\":\"LineString\",\"coordinates\":[[-34.845,-7.1195],[-34.87,-7.5],[-34.877,-8.0476]]}}]}");
            });
            providers.start();
        } catch (Exception ex) { throw new ExceptionInInitializerError(ex); }
    }
    @DynamicPropertySource static void routeProviders(DynamicPropertyRegistry props) {
        String base = "http://127.0.0.1:" + providers.getAddress().getPort();
        props.add("nexo.routes.nominatim-url", () -> base + "/search");
        props.add("nexo.routes.osrm-url", () -> base);
    }
    @AfterAll static void stopProviders() { providers.stop(0); }

    @Value("${local.server.port}") int port;
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @Test void persistsTripRouteAndAxleBasedEstimateIdempotentlyAndUsesRealRouteGeometry() throws Exception {
        String token = login();
        JsonNode empty = json.readTree(call("GET", "/api/state", token, null).body());
        ObjectNode data = (ObjectNode) empty.path("data").deepCopy();
        data.withArray("vehicles").add(vehicle(3));
        data.withArray("drivers").add(driver());
        var resourcesSaved = saveState(token, empty.path("revision").asLong(), data);
        assertEquals(200, resourcesSaved.statusCode(), resourcesSaved.body());
        JsonNode resourcesState = json.readTree(call("GET", "/api/state", token, null).body());
        assertTrue(resourcesState.path("data").path("vehicles").get(0).path("lat").isNull(), "Veículo sem GPS não recebe coordenada artificial.");
        ObjectNode withTrip = (ObjectNode) resourcesState.path("data").deepCopy();
        withTrip.withArray("trips").add(trip("TRIP-ROUTE-1"));
        var tripSaved = saveState(token, resourcesState.path("revision").asLong(), withTrip);
        assertEquals(200, tripSaved.statusCode(), tripSaved.body());

        var firstResponse = call("POST", "/api/routes/trips/TRIP-ROUTE-1/estimate", token, null);
        assertEquals(200, firstResponse.statusCode(), firstResponse.body());
        JsonNode first = json.readTree(firstResponse.body());
        assertEquals("TRIP-ROUTE-1", first.path("linkedTripId").asText());
        assertEquals("ESTIMATED", first.path("tollStatus").asText());
        assertEquals(123400, first.path("distanceMeters").asInt());
        assertEquals(69.10, first.path("tollTotal").asDouble(), 0.001);
        assertEquals(3, first.path("geometry").size());
        assertEquals("DEMO_ESTIMATE", first.path("tolls").get(0).path("source").asText());
        assertTrue(first.path("tolls").get(0).path("latitude").isNull(), "Não simula coordenadas de praças.");
        assertEquals("ESTIMATED", first.path("tolls").get(0).path("priceStatus").asText());
        assertEquals(1, first.path("tolls").get(0).path("history").size());
        assertTrue(first.path("estimateMessage").asText().contains("fictício"));

        JsonNode saved = json.readTree(call("GET", "/api/state", token, null).body());
        assertEquals(69.10, saved.path("data").path("trips").get(0).path("tolls").asDouble(), 0.001);
        JsonNode summary = json.readTree(call("GET", "/api/routes/summary", token, null).body());
        assertEquals(1, summary.path("estimatedRouteCount").asInt());
        assertEquals(69.10, summary.path("estimatedTollTotal").asDouble(), 0.001);

        var repeated = call("POST", "/api/routes/trips/TRIP-ROUTE-1/estimate", token, null);
        JsonNode same = json.readTree(repeated.body());
        assertEquals(first.path("id").asText(), same.path("id").asText());
        assertEquals(1, same.path("tolls").get(0).path("history").size());
        assertEquals(1, roadCalls.get(), "Resultado idempotente não repete o roteamento quando nada mudou.");

        ObjectNode updated = (ObjectNode) saved.path("data").deepCopy();
        ((ObjectNode) updated.withArray("vehicles").get(0)).put("axleCount", 2);
        assertEquals(200, saveState(token, saved.path("revision").asLong(), updated).statusCode());
        JsonNode invalidated = json.readTree(call("GET", "/api/state", token, null).body());
        assertEquals(0, invalidated.path("data").path("trips").get(0).path("tolls").asDouble(), 0.001);
        JsonNode changed = json.readTree(call("POST", "/api/routes/trips/TRIP-ROUTE-1/estimate", token, null).body());
        assertEquals(first.path("id").asText(), changed.path("id").asText());
        assertEquals(54.30, changed.path("tollTotal").asDouble(), 0.001);
        assertEquals(2, roadCalls.get());

        ObjectNode noAxles = (ObjectNode) json.readTree(call("GET", "/api/state", token, null).body()).path("data").deepCopy();
        ((ObjectNode) noAxles.withArray("vehicles").get(0)).putNull("axleCount");
        JsonNode currentState = json.readTree(call("GET", "/api/state", token, null).body());
        assertEquals(200, saveState(token, currentState.path("revision").asLong(), noAxles).statusCode());
        JsonNode pending = json.readTree(call("POST", "/api/routes/trips/TRIP-ROUTE-1/estimate", token, null).body());
        assertEquals("INSUFFICIENT_DATA", pending.path("tollStatus").asText());
        assertTrue(pending.path("tollTotal").isNull());
        assertTrue(pending.path("estimateMessage").asText().contains("eixos"));
    }

    private String login() throws Exception {
        return json.readTree(call("POST", "/api/auth/login", null,
                "{\"email\":\"routes@example.test\",\"password\":\"strong-test-password\"}").body()).path("token").asText();
    }
    private ObjectNode vehicle(int axles) {
        ObjectNode v = json.createObjectNode(); v.put("id", "VEH-ROUTE"); v.put("plate", "TST1A23"); v.put("model", "Caminhão teste");
        v.put("year", 2024); v.put("km", 1000); v.put("fuel", "Diesel S10"); v.put("reference", 3.2); v.put("status", "Disponível");
        v.put("lastServiceKm", 0); v.put("interval", 20000); v.put("city", ""); v.putNull("lat"); v.putNull("lng"); v.put("axleCount", axles); return v;
    }
    private ObjectNode driver() {
        ObjectNode d = json.createObjectNode(); d.put("id", "DRIVER-ROUTE"); d.put("name", "Motorista teste"); d.put("document", "TESTE-ROTA");
        d.put("contact", ""); d.put("active", true); d.put("vehicleId", "VEH-ROUTE"); return d;
    }
    private ObjectNode trip(String id) {
        ObjectNode t = json.createObjectNode(); t.put("id", id); t.put("origin", "João Pessoa, Paraíba"); t.put("destination", "Recife, Pernambuco");
        t.put("vehicleId", "VEH-ROUTE"); t.put("driverId", "DRIVER-ROUTE"); t.put("departure", Instant.now().plusSeconds(60).toString());
        t.put("expected", Instant.now().plusSeconds(3600).toString()); t.put("arrival", ""); t.put("startKm", 1000); t.put("endKm", 0);
        t.put("status", "Planejada"); t.put("stoppedAt", ""); t.put("consumedLiters", 0); t.put("tolls", 0); t.set("stops", json.createArrayNode()); return t;
    }
    private HttpResponse<String> saveState(String token, long revision, JsonNode data) throws Exception {
        ObjectNode body = json.createObjectNode(); body.put("revision", revision); body.set("data", data);
        return call("PUT", "/api/state", token, body.toString());
    }
    private HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String content) throws java.io.IOException {
        byte[] body = content.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.sendResponseHeaders(status, body.length);
        try (var out = exchange.getResponseBody()) { out.write(body); }
    }
}
