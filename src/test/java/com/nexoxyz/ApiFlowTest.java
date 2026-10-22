package com.nexoxyz;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.datasource.url=jdbc:h2:mem:nexo_api;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "nexo.jwt.secret=abcdefghijklmnopqrstuvwxyz123456",
    "nexo.bootstrap.email=admin@example.test", "nexo.bootstrap.password=strong-test-password",
    "nexo.ai.key=test-provider-key", "server.error.include-message=always"
})
class ApiFlowTest {
    private static final HttpServer provider;
    static {
        try {
            provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            provider.createContext("/chat", exchange -> {
                byte[] body = "{\"choices\":[{\"message\":{\"content\":\"Resposta baseada nos dados\"}}]}".getBytes(StandardCharsets.UTF_8);
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (var out = exchange.getResponseBody()) { out.write(body); }
            });
            provider.start();
        } catch (Exception ex) { throw new ExceptionInInitializerError(ex); }
    }
    @DynamicPropertySource static void providerUrl(DynamicPropertyRegistry props) {
        props.add("nexo.ai.url", () -> "http://127.0.0.1:" + provider.getAddress().getPort() + "/chat");
    }
    @AfterAll static void stopProvider() { provider.stop(0); }

    @Value("${local.server.port}") int port;
    @Autowired OperationRepository repository;
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @Test void loginReadWriteAndAskConfiguredProvider() throws Exception {
        var login = call("POST", "/api/auth/login", null,
            "{\"email\":\"admin@example.test\",\"password\":\"strong-test-password\"}");
        assertEquals(200, login.statusCode());
        String token = json.readTree(login.body()).path("token").asText();
        assertFalse(token.isBlank());
        var stateResponse = call("GET", "/api/state", token, null);
        assertEquals(200, stateResponse.statusCode());
        var state = json.readTree(stateResponse.body());
        assertEquals(0, state.path("data").path("vehicles").size());
        ObjectNode data = (ObjectNode) state.path("data");
        ((ObjectNode) data.path("settings")).put("nearKm", 1200);
        StateController.validate(data);
        StateController.validateTransition(repository.read().data(), data);
        String update = json.writeValueAsString(java.util.Map.of("revision", state.path("revision").asLong(), "data", data));
        var saved = call("PUT", "/api/state", token, update);
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals(1200, json.readTree(call("GET", "/api/state", token, null).body()).path("data").path("settings").path("nearKm").asInt());
        var metrics = call("GET", "/api/insights/metrics", token, null);
        assertEquals(200, metrics.statusCode());
        var totals = json.readTree(metrics.body());
        assertEquals(0, totals.path("cost").asDouble(), 0.01);
        assertEquals(0, totals.path("km").asDouble(), 0.01);
        assertEquals(0, totals.path("completed").asInt());
        assertEquals(200, call("GET", "/api/insights/alerts", token, null).statusCode());
        var created = call("POST", "/api/users", token,
            "{\"email\":\"finance@example.test\",\"password\":\"finance-password-123\",\"role\":\"Financeiro\"}");
        assertEquals(201, created.statusCode());
        String financeToken = json.readTree(call("POST", "/api/auth/login", null,
            "{\"email\":\"finance@example.test\",\"password\":\"finance-password-123\"}").body()).path("token").asText();
        var financeState = json.readTree(call("GET", "/api/state", financeToken, null).body());
        ((ObjectNode) financeState.path("data").path("settings")).put("nearKm", 1300);
        String forbidden = json.writeValueAsString(java.util.Map.of("revision", financeState.path("revision").asLong(), "data", financeState.path("data")));
        assertEquals(403, call("PUT", "/api/state", financeToken, forbidden).statusCode());
        var answer = call("POST", "/api/assistant/ask", token, "{\"question\":\"Como está a operação?\"}");
        assertEquals(200, answer.statusCode());
        assertEquals("Resposta baseada nos dados", json.readTree(answer.body()).path("answer").asText());
    }

    private HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
