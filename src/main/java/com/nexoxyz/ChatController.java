package com.nexoxyz;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/chat")
@Validated
public class ChatController {
    private final ChatService chat;
    public ChatController(ChatService chat) { this.chat = chat; }

    public record DirectRequest(@Positive long userId) {}

    @GetMapping("/users")
    public List<ChatService.ChatUser> users(@AuthenticationPrincipal Jwt user) {
        return chat.users(user.getSubject());
    }

    @GetMapping("/conversations")
    public List<ChatService.ConversationSummary> conversations(@AuthenticationPrincipal Jwt user) {
        return chat.conversations(user.getSubject());
    }

    @PostMapping("/direct")
    @ResponseStatus(HttpStatus.CREATED)
    public ChatService.ConversationSummary direct(@Valid @RequestBody DirectRequest request,
            @AuthenticationPrincipal Jwt user) {
        return chat.startDirect(user.getSubject(), request.userId());
    }

    @GetMapping("/conversations/{id}/messages")
    public ChatService.MessagePage messages(@PathVariable @Positive long id,
            @RequestParam(required = false) Long beforeId, @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal Jwt user) {
        return chat.messages(user.getSubject(), id, beforeId, limit);
    }

    @PostMapping("/conversations/{id}/read")
    public ChatService.UnreadCount read(@PathVariable @Positive long id, @AuthenticationPrincipal Jwt user) {
        return chat.markRead(user.getSubject(), id);
    }

    @GetMapping("/unread")
    public ChatService.UnreadCount unread(@AuthenticationPrincipal Jwt user) {
        return new ChatService.UnreadCount(chat.unreadCount(user.getSubject()));
    }
}
