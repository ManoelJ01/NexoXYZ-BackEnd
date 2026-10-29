package com.nexoxyz;

import java.security.Principal;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.Valid;

@Controller
@Validated
public class ChatMessagingController {
    private final ChatService chat;
    private final SimpMessagingTemplate messaging;

    public ChatMessagingController(ChatService chat, SimpMessagingTemplate messaging) {
        this.chat = chat;
        this.messaging = messaging;
    }

    public record MessageEvent(String type, long conversationId, ChatService.ChatMessage message,
            long unreadCount, String error) {}

    @MessageMapping("/chat/send")
    public void send(@Valid @Payload ChatService.MessageInput input, Principal principal) {
        ChatService.Dispatch dispatch = chat.send(principal.getName(), input);
        for (ChatService.Recipient recipient : dispatch.recipients())
            messaging.convertAndSendToUser(recipient.email(), "/queue/chat",
                new MessageEvent("MESSAGE", dispatch.message().conversationId(), dispatch.message(), recipient.unreadCount(), null));
    }

    @MessageExceptionHandler
    public void onMessageError(Exception exception, Principal principal) {
        if (principal == null) return;
        String message = exception instanceof org.springframework.web.server.ResponseStatusException status && status.getReason() != null
            ? status.getReason() : "Não foi possível enviar a mensagem.";
        messaging.convertAndSendToUser(principal.getName(), "/queue/chat",
            new MessageEvent("ERROR", 0, null, 0, message));
    }
}
