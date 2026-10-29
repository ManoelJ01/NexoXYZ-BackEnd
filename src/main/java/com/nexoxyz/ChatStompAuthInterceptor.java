package com.nexoxyz;

import java.util.List;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.stereotype.Component;

@Component
public class ChatStompAuthInterceptor implements ChannelInterceptor {
    private final JwtDecoder jwtDecoder;
    private final ChatService chat;

    public ChatStompAuthInterceptor(JwtDecoder jwtDecoder, ChatService chat) {
        this.jwtDecoder = jwtDecoder;
        this.chat = chat;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) return message;
        StompCommand command = accessor.getCommand();
        if (command == StompCommand.CONNECT || command == StompCommand.STOMP) {
            String authorization = accessor.getFirstNativeHeader("Authorization");
            if (authorization == null || !authorization.startsWith("Bearer "))
                throw new MessagingException("Autenticação necessária para o chat.");
            try {
                var jwt = jwtDecoder.decode(authorization.substring(7).trim());
                ChatService.ChatUser user = chat.connectedUser(jwt.getSubject());
                accessor.setUser(new UsernamePasswordAuthenticationToken(user.email(), null,
                    List.of(new SimpleGrantedAuthority("SCOPE_" + user.role()))));
            } catch (Exception exception) {
                throw new MessagingException("Token inválido ou conta inativa.", exception);
            }
            return message;
        }

        String destination = accessor.getDestination();
        if (command == StompCommand.SUBSCRIBE) {
            if (accessor.getUser() == null || !"/user/queue/chat".equals(destination))
                throw new MessagingException("Destino de assinatura não autorizado.");
            chat.connectedUser(accessor.getUser().getName());
            return message;
        }
        if (command == StompCommand.SEND) {
            if (accessor.getUser() == null || !"/app/chat/send".equals(destination))
                throw new MessagingException("Destino de envio não autorizado.");
            chat.connectedUser(accessor.getUser().getName());
            return message;
        }
        if (command == StompCommand.DISCONNECT || command == StompCommand.UNSUBSCRIBE) return message;
        throw new MessagingException("Comando STOMP não autorizado.");
    }
}
