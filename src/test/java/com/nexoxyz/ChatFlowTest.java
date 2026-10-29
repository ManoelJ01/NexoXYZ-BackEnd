package com.nexoxyz;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.datasource.url=jdbc:h2:mem:nexo_chat;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
    "nexo.jwt.secret=abcdefghijklmnopqrstuvwxyz123456", "nexo.bootstrap.email=chat-admin@example.test",
    "nexo.bootstrap.password=strong-test-password", "server.error.include-message=always"
})
class ChatFlowTest {
    @Value("${local.server.port}") int port;
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @Test void persistsAndDeliversDirectMessagesAndEnforcesMembership() throws Exception {
        String admin = login("chat-admin@example.test", "strong-test-password");
        assertEquals(401, call("GET", "/api/chat/conversations", null, null).statusCode());
        createUser(admin, "finance-chat@example.test", "Financeiro", "finance-password-123");
        createUser(admin, "operation-chat@example.test", "Operação", "operation-password-123");
        String finance = login("finance-chat@example.test", "finance-password-123");
        String operation = login("operation-chat@example.test", "operation-password-123");

        JsonNode directory = json.readTree(call("GET", "/api/chat/users", admin, null).body());
        long financeId = findUserId(directory, "finance-chat@example.test");
        long operationId = findUserId(directory, "operation-chat@example.test");
        JsonNode started = json.readTree(call("POST", "/api/chat/direct", admin, "{\"userId\":" + financeId + "}").body());
        long directId = started.path("id").asLong();
        JsonNode duplicate = json.readTree(call("POST", "/api/chat/direct", finance, "{\"userId\":" + findUserId(json.readTree(call("GET", "/api/chat/users", finance, null).body()), "chat-admin@example.test") + "}").body());
        assertEquals(directId, duplicate.path("id").asLong());
        assertEquals(403, call("GET", "/api/chat/conversations/" + directId + "/messages", operation, null).statusCode());

        JsonNode financeConversations = json.readTree(call("GET", "/api/chat/conversations", finance, null).body());
        assertTrue(hasChannel(financeConversations, "general"));
        assertTrue(hasChannel(financeConversations, "finance"));
        assertFalse(hasChannel(financeConversations, "operations"), "O grupo de Operações deve ficar restrito ao perfil Operação.");
        assertFalse(hasChannel(financeConversations, "admin"));
        assertFalse(hasChannel(financeConversations, "maintenance"));
        assertFalse(hasChannel(financeConversations, "management"));
        long financeChannelId = channelId(financeConversations, "finance");

        WebSocketStompClient stomp = new WebSocketStompClient(new StandardWebSocketClient());
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("chat-test-");
        scheduler.initialize();
        stomp.setTaskScheduler(scheduler);
        StringMessageConverter stringConverter = new StringMessageConverter() {{
            addSupportedMimeTypes(MimeTypeUtils.APPLICATION_JSON, MimeTypeUtils.TEXT_PLAIN);
        }};
        stomp.setMessageConverter(stringConverter);
        stomp.start();
        StompSession adminSession = connect(stomp, admin);
        StompSession financeSession = connect(stomp, finance);
        StompSession operationSession = connect(stomp, operation);
        var adminReceived = new ArrayBlockingQueue<String>(4);
        subscribe(adminSession, adminReceived);
        var financeReceived = new ArrayBlockingQueue<String>(4);
        subscribe(financeSession, financeReceived);
        var operationReceived = new ArrayBlockingQueue<String>(4);
        subscribe(operationSession, operationReceived);

        String clientMessageId = java.util.UUID.randomUUID().toString();
        send(adminSession, "/app/chat/send", "{\"conversationId\":" + directId + ",\"content\":\"Olá, equipe\",\"clientMessageId\":\"" + clientMessageId + "\"}");
        String delivered = financeReceived.poll(5, TimeUnit.SECONDS);
        assertNotNull(delivered, "Mensagem direta não chegou via STOMP. Remetente recebeu: " + adminReceived.peek());
        assertEquals("Olá, equipe", json.readTree(delivered).path("message").path("content").asText());
        assertEquals(1, json.readTree(call("GET", "/api/chat/unread", finance, null).body()).path("unreadCount").asInt());
        assertEquals(200, call("POST", "/api/chat/conversations/" + directId + "/read", finance, null).statusCode());
        assertEquals(0, json.readTree(call("GET", "/api/chat/unread", finance, null).body()).path("unreadCount").asInt());
        JsonNode history = json.readTree(call("GET", "/api/chat/conversations/" + directId + "/messages", finance, null).body());
        assertEquals("Olá, equipe", history.path("messages").get(0).path("content").asText());

        adminReceived.clear();
        send(adminSession, "/app/chat/send", "{\"conversationId\":" + directId + ",\"content\":\"   \",\"clientMessageId\":\"" + java.util.UUID.randomUUID() + "\"}");
        String invalid = adminReceived.poll(5, TimeUnit.SECONDS);
        assertNotNull(invalid, "Mensagem em branco deveria ser rejeitada.");
        assertEquals("ERROR", json.readTree(invalid).path("type").asText());

        String deniedId = java.util.UUID.randomUUID().toString();
        send(operationSession, "/app/chat/send", "{\"conversationId\":" + financeChannelId + ",\"content\":\"restrita\",\"clientMessageId\":\"" + deniedId + "\"}");
        String denied = operationReceived.poll(5, TimeUnit.SECONDS);
        assertNotNull(denied, "A tentativa de envio ao canal restrito deveria retornar erro.");
        assertEquals("ERROR", json.readTree(denied).path("type").asText());
        assertNull(financeReceived.poll(300, TimeUnit.MILLISECONDS), "Usuário alheio ao canal recebeu mensagem.");

        adminSession.disconnect();
        financeSession.disconnect();
        operationSession.disconnect();
        stomp.stop();
        scheduler.shutdown();
    }

    private StompSession connect(WebSocketStompClient stomp, String token) throws Exception {
        WebSocketHttpHeaders handshake = new WebSocketHttpHeaders();
        handshake.setOrigin("http://localhost:5173");
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + token);
        return stomp.connectAsync("ws://127.0.0.1:" + port + "/ws", handshake, headers,
            new StompSessionHandlerAdapter() {}).get(6, TimeUnit.SECONDS);
    }

    private void subscribe(StompSession session, ArrayBlockingQueue<String> received) throws Exception {
        StompHeaders headers = new StompHeaders();
        headers.setDestination("/user/queue/chat");
        headers.setId("chat-" + java.util.UUID.randomUUID());
        session.subscribe(headers, new StompFrameHandler() {
            @Override public java.lang.reflect.Type getPayloadType(StompHeaders frameHeaders) { return String.class; }
            @Override public void handleFrame(StompHeaders frameHeaders, Object payload) { received.offer((String) payload); }
        });
        Thread.sleep(200);
    }

    private void send(StompSession session, String destination, String body) throws Exception {
        StompHeaders headers = new StompHeaders();
        headers.setDestination(destination);
        headers.setContentType(MimeTypeUtils.APPLICATION_JSON);
        session.send(headers, body);
    }

    private String login(String email, String password) throws Exception {
        var response = call("POST", "/api/auth/login", null,
            "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body()).path("token").asText();
    }

    private void createUser(String admin, String email, String role, String password) throws Exception {
        var response = call("POST", "/api/users", admin,
            "{\"email\":\"" + email + "\",\"password\":\"" + password + "\",\"role\":\"" + role + "\"}");
        assertEquals(201, response.statusCode(), response.body());
    }

    private long findUserId(JsonNode users, String email) {
        for (JsonNode user : users) if (email.equals(user.path("email").asText())) return user.path("id").asLong();
        fail("Usuário não listado: " + email);
        return -1;
    }

    private boolean hasChannel(JsonNode conversations, String channelKey) {
        for (JsonNode conversation : conversations)
            if (channelKey.equals(conversation.path("channelKey").asText())) return true;
        return false;
    }

    private long channelId(JsonNode conversations, String channelKey) {
        for (JsonNode conversation : conversations)
            if (channelKey.equals(conversation.path("channelKey").asText())) return conversation.path("id").asLong();
        fail("Canal não disponível: " + channelKey);
        return -1;
    }

    private HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
