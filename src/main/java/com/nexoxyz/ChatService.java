package com.nexoxyz;

import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ChatService {
    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final int MAX_PAGE_SIZE = 100;
    private static final List<Channel> CHANNELS = List.of(
        new Channel("general", "Geral", null),
        new Channel("admin", "Administradores", "Administrador"),
        new Channel("operations", "Operações", "Operação"),
        new Channel("maintenance", "Manutenção", "Manutenção"),
        new Channel("finance", "Financeiro", "Financeiro"),
        new Channel("management", "Diretoria", "Diretoria")
    );

    private final JdbcTemplate db;

    public ChatService(JdbcTemplate db) {
        this.db = db;
    }

    public record ChatUser(long id, String email, String role) {}
    public record ConversationSummary(long id, String type, String channelKey, String title,
            String subtitle, String lastMessage, Instant lastMessageAt, long unreadCount,
            Long otherUserId, String otherEmail, String otherRole) {}
    public record ChatMessage(long id, long conversationId, Long senderId, String senderEmail,
            String senderRole, String content, Instant sentAt, boolean mine) {}
    public record MessagePage(List<ChatMessage> messages, boolean hasMore, Long beforeId) {}
    public record UnreadCount(long unreadCount) {}
    public record MessageInput(@Positive long conversationId, @NotBlank @Size(max = 4000) String content,
            @NotNull UUID clientMessageId) {}
    public record DirectInput(long userId) {}
    public record Recipient(String email, long unreadCount) {}
    public record Dispatch(ChatMessage message, List<Recipient> recipients, boolean duplicate) {}

    private record Identity(long id, String email, String role) {}
    private record Channel(String key, String label, String allowedRole) {}
    private record Conversation(long id, String type, String channelKey, Long lowUserId, Long highUserId) {}

    @Transactional(readOnly = true)
    public List<ChatUser> users(String email) {
        Identity current = requireIdentity(email);
        return db.query("SELECT id,email,role FROM app_user WHERE active=TRUE AND id<>? ORDER BY email",
            (rs, row) -> new ChatUser(rs.getLong("id"), rs.getString("email"), rs.getString("role")), current.id());
    }

    @Transactional
    public List<ConversationSummary> conversations(String email) {
        Identity current = requireIdentity(email);
        for (Channel channel : CHANNELS) {
            if (!canAccess(channel, current.role())) continue;
            long id = ensureChannel(channel, current.id());
            ensureChannelParticipant(id, current.id());
        }
        List<Long> ids = db.query("SELECT c.id FROM chat_conversation c JOIN chat_participant p ON p.conversation_id=c.id WHERE p.user_id=?",
            (rs, row) -> rs.getLong(1), current.id());
        List<ConversationSummary> result = new ArrayList<>();
        for (long id : ids) {
            Conversation conversation = findConversation(id);
            if (conversation == null || !canAccessConversation(conversation, current)) continue;
            result.add(summary(conversation, current));
        }
        result.sort(Comparator.comparing(ConversationSummary::lastMessageAt,
            Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(ConversationSummary::title));
        return result;
    }

    @Transactional
    public ConversationSummary startDirect(String email, long recipientId) {
        Identity current = requireIdentity(email);
        if (recipientId == current.id()) throw bad("Escolha outro usuário para iniciar uma conversa.");
        ChatUser recipient = db.query("SELECT id,email,role FROM app_user WHERE id=? AND active=TRUE",
            (rs, row) -> new ChatUser(rs.getLong("id"), rs.getString("email"), rs.getString("role")), recipientId)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Usuário não encontrado."));
        long low = Math.min(current.id(), recipient.id());
        long high = Math.max(current.id(), recipient.id());
        List<Long> existing = db.query("SELECT id FROM chat_conversation WHERE conversation_type='DIRECT' AND direct_user_low_id=? AND direct_user_high_id=?",
            (rs, row) -> rs.getLong(1), low, high);
        long conversationId;
        if (!existing.isEmpty()) conversationId = existing.getFirst();
        else {
            KeyHolder key = new GeneratedKeyHolder();
            try {
                db.update(connection -> {
                    var statement = connection.prepareStatement(
                        "INSERT INTO chat_conversation(conversation_type,direct_user_low_id,direct_user_high_id,created_by) VALUES('DIRECT',?,?,?)",
                        Statement.RETURN_GENERATED_KEYS);
                    statement.setLong(1, low);
                    statement.setLong(2, high);
                    statement.setLong(3, current.id());
                    return statement;
                }, key);
                conversationId = generatedId(key);
            } catch (org.springframework.dao.DuplicateKeyException race) {
                conversationId = db.queryForObject("SELECT id FROM chat_conversation WHERE conversation_type='DIRECT' AND direct_user_low_id=? AND direct_user_high_id=?",
                    Long.class, low, high);
            }
        }
        ensureDirectParticipant(conversationId, low);
        ensureDirectParticipant(conversationId, high);
        return summary(findConversation(conversationId), current);
    }

    @Transactional
    public MessagePage messages(String email, long conversationId, Long beforeId, int requestedLimit) {
        Identity current = requireIdentity(email);
        Conversation conversation = requireConversationAccess(current, conversationId);
        int limit = Math.max(1, Math.min(requestedLimit <= 0 ? DEFAULT_PAGE_SIZE : requestedLimit, MAX_PAGE_SIZE));
        String sql = "SELECT id,conversation_id,sender_id,sender_email,sender_role,content,created_at FROM chat_message WHERE conversation_id=? " +
            (beforeId == null ? "" : "AND id<? ") + "ORDER BY id DESC LIMIT ?";
        List<Object> args = new ArrayList<>();
        args.add(conversationId);
        if (beforeId != null) args.add(beforeId);
        args.add(limit + 1);
        List<ChatMessage> newestFirst = db.query(sql, (rs, row) -> mapMessage(rs.getLong("id"),
            rs.getLong("conversation_id"), (Long) rs.getObject("sender_id"), rs.getString("sender_email"),
            rs.getString("sender_role"), rs.getString("content"), rs.getTimestamp("created_at"), current.id()), args.toArray());
        boolean more = newestFirst.size() > limit;
        if (more) newestFirst.removeLast();
        Long next = more && !newestFirst.isEmpty() ? newestFirst.getLast().id() : null;
        java.util.Collections.reverse(newestFirst);
        return new MessagePage(newestFirst, more, next);
    }

    @Transactional
    public UnreadCount markRead(String email, long conversationId) {
        Identity current = requireIdentity(email);
        requireConversationAccess(current, conversationId);
        Long latest = db.queryForObject("SELECT COALESCE(MAX(id),0) FROM chat_message WHERE conversation_id=?", Long.class, conversationId);
        db.update("UPDATE chat_participant SET last_read_message_id=GREATEST(last_read_message_id,?) WHERE conversation_id=? AND user_id=?",
            latest == null ? 0 : latest, conversationId, current.id());
        return new UnreadCount(unreadCount(email));
    }

    @Transactional
    public long unreadCount(String email) {
        return conversations(email).stream().mapToLong(ConversationSummary::unreadCount).sum();
    }

    @Transactional
    public Dispatch send(String email, MessageInput input) {
        Identity current = requireIdentity(email);
        if (input == null || input.conversationId() <= 0 || input.clientMessageId() == null ||
            input.content() == null || input.content().isBlank() || input.content().trim().length() > 4000)
            throw bad("Mensagem inválida. Use até 4.000 caracteres.");
        String content = input.content().trim();
        Conversation conversation = requireConversationAccess(current, input.conversationId());
        List<ChatMessage> previous = db.query("SELECT id,conversation_id,sender_id,sender_email,sender_role,content,created_at FROM chat_message WHERE sender_id=? AND client_message_id=?",
            (rs, row) -> mapMessage(rs.getLong("id"), rs.getLong("conversation_id"), rs.getLong("sender_id"),
                rs.getString("sender_email"), rs.getString("sender_role"), rs.getString("content"), rs.getTimestamp("created_at"), current.id()),
            current.id(), input.clientMessageId().toString());
        if (!previous.isEmpty()) {
            ChatMessage saved = previous.getFirst();
            if (saved.conversationId() != input.conversationId() || !saved.content().equals(content))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Identificador de mensagem já utilizado.");
            return new Dispatch(saved, List.of(new Recipient(current.email(), unreadCount(email))), true);
        }
        KeyHolder key = new GeneratedKeyHolder();
        Timestamp sentAt = Timestamp.from(Instant.now());
        try {
            db.update(connection -> {
                var statement = connection.prepareStatement(
                    "INSERT INTO chat_message(conversation_id,sender_id,sender_email,sender_role,content,client_message_id,created_at) VALUES(?,?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
                statement.setLong(1, conversation.id());
                statement.setLong(2, current.id());
                statement.setString(3, current.email());
                statement.setString(4, current.role());
                statement.setString(5, content);
                statement.setString(6, input.clientMessageId().toString());
                statement.setTimestamp(7, sentAt);
                return statement;
            }, key);
        } catch (org.springframework.dao.DuplicateKeyException race) {
            List<ChatMessage> duplicate = db.query("SELECT id,conversation_id,sender_id,sender_email,sender_role,content,created_at FROM chat_message WHERE sender_id=? AND client_message_id=?",
                (rs, row) -> mapMessage(rs.getLong("id"), rs.getLong("conversation_id"), rs.getLong("sender_id"), rs.getString("sender_email"),
                    rs.getString("sender_role"), rs.getString("content"), rs.getTimestamp("created_at"), current.id()), current.id(), input.clientMessageId().toString());
            if (duplicate.isEmpty()) throw race;
            return new Dispatch(duplicate.getFirst(), List.of(new Recipient(current.email(), unreadCount(email))), true);
        }
        long messageId = generatedId(key);
        ChatMessage message = new ChatMessage(messageId, conversation.id(), current.id(), current.email(), current.role(), content, sentAt.toInstant(), true);
        List<Recipient> recipients = new ArrayList<>();
        List<Identity> participants = db.query("SELECT u.id,u.email,u.role FROM chat_participant p JOIN app_user u ON u.id=p.user_id WHERE p.conversation_id=? AND u.active=TRUE",
            (rs, row) -> new Identity(rs.getLong("id"), rs.getString("email"), rs.getString("role")), conversation.id());
        for (Identity participant : participants) {
            if (!canAccessConversation(conversation, participant)) continue;
            recipients.add(new Recipient(participant.email(), unreadFor(participant.id(), conversation.id())));
        }
        return new Dispatch(message, recipients, false);
    }

    public ChatUser connectedUser(String email) {
        Identity user = requireIdentity(email);
        return new ChatUser(user.id(), user.email(), user.role());
    }

    private ConversationSummary summary(Conversation conversation, Identity current) {
        var last = db.query("SELECT content,created_at FROM chat_message WHERE conversation_id=? ORDER BY id DESC LIMIT 1",
            (rs, row) -> new Object[] { rs.getString("content"), rs.getTimestamp("created_at") }, conversation.id())
            .stream().findFirst().orElse(null);
        Timestamp lastAt = last == null ? null : (Timestamp) last[1];
        String preview = last == null ? "" : (String) last[0];
        long unread = unreadFor(current.id(), conversation.id());
        if ("CHANNEL".equals(conversation.type())) {
            Channel channel = CHANNELS.stream().filter(item -> item.key().equals(conversation.channelKey())).findFirst().orElse(null);
            if (channel == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Canal indisponível.");
            return new ConversationSummary(conversation.id(), "CHANNEL", channel.key(), channel.label(), "Canal", preview,
                lastAt == null ? null : lastAt.toInstant(), unread, null, null, null);
        }
        Long otherId = conversation.lowUserId() != null && conversation.lowUserId() == current.id()
            ? conversation.highUserId() : conversation.lowUserId();
        ChatUser other = otherId == null ? null : db.query("SELECT id,email,role FROM app_user WHERE id=?",
            (rs, row) -> new ChatUser(rs.getLong("id"), rs.getString("email"), rs.getString("role")), otherId)
            .stream().findFirst().orElse(null);
        String otherEmail = other == null ? "Conta removida" : other.email();
        String otherRole = other == null ? "" : other.role();
        return new ConversationSummary(conversation.id(), "DIRECT", null, otherEmail, otherRole, preview,
            lastAt == null ? null : lastAt.toInstant(), unread, otherId, otherEmail, otherRole);
    }

    private Conversation requireConversationAccess(Identity current, long conversationId) {
        Conversation conversation = findConversation(conversationId);
        if (conversation == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conversa não encontrada.");
        if (!canAccessConversation(conversation, current))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Você não participa desta conversa.");
        return conversation;
    }

    private boolean canAccessConversation(Conversation conversation, Identity user) {
        if ("CHANNEL".equals(conversation.type())) {
            Channel channel = CHANNELS.stream().filter(item -> item.key().equals(conversation.channelKey())).findFirst().orElse(null);
            if (channel == null || !canAccess(channel, user.role())) return false;
            ensureChannelParticipant(conversation.id(), user.id());
        }
        return db.queryForObject("SELECT COUNT(*) FROM chat_participant WHERE conversation_id=? AND user_id=?",
            Integer.class, conversation.id(), user.id()) == 1;
    }

    private boolean canAccess(Channel channel, String role) {
        return channel.allowedRole() == null || channel.allowedRole().equals(role);
    }

    private long ensureChannel(Channel channel, long creatorId) {
        List<Long> existing = db.query("SELECT id FROM chat_conversation WHERE conversation_type='CHANNEL' AND channel_key=?",
            (rs, row) -> rs.getLong(1), channel.key());
        if (!existing.isEmpty()) return existing.getFirst();
        try {
            KeyHolder key = new GeneratedKeyHolder();
            db.update(connection -> {
                var statement = connection.prepareStatement(
                    "INSERT INTO chat_conversation(conversation_type,channel_key,created_by) VALUES('CHANNEL',?,?)",
                    Statement.RETURN_GENERATED_KEYS);
                statement.setString(1, channel.key());
                statement.setLong(2, creatorId);
                return statement;
            }, key);
            return generatedId(key);
        } catch (org.springframework.dao.DuplicateKeyException race) {
            return db.queryForObject("SELECT id FROM chat_conversation WHERE conversation_type='CHANNEL' AND channel_key=?", Long.class, channel.key());
        }
    }

    private void ensureChannelParticipant(long conversationId, long userId) {
        if (db.queryForObject("SELECT COUNT(*) FROM chat_participant WHERE conversation_id=? AND user_id=?", Integer.class, conversationId, userId) > 0) return;
        Long latest = db.queryForObject("SELECT COALESCE(MAX(id),0) FROM chat_message WHERE conversation_id=?", Long.class, conversationId);
        try {
            db.update("INSERT INTO chat_participant(conversation_id,user_id,last_read_message_id) VALUES(?,?,?)",
                conversationId, userId, latest == null ? 0 : latest);
        } catch (org.springframework.dao.DuplicateKeyException ignored) {}
    }

    private void ensureDirectParticipant(long conversationId, long userId) {
        try { db.update("INSERT INTO chat_participant(conversation_id,user_id) VALUES(?,?)", conversationId, userId); }
        catch (org.springframework.dao.DuplicateKeyException ignored) {}
    }

    private Conversation findConversation(long id) {
        return db.query("SELECT id,conversation_type,channel_key,direct_user_low_id,direct_user_high_id FROM chat_conversation WHERE id=?",
            (rs, row) -> new Conversation(rs.getLong("id"), rs.getString("conversation_type"), rs.getString("channel_key"),
                (Long) rs.getObject("direct_user_low_id"), (Long) rs.getObject("direct_user_high_id")), id)
            .stream().findFirst().orElse(null);
    }

    private Identity requireIdentity(String email) {
        if (email == null || email.isBlank()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida.");
        return db.query("SELECT id,email,role FROM app_user WHERE email=? AND active=TRUE",
            (rs, row) -> new Identity(rs.getLong("id"), rs.getString("email"), rs.getString("role")), email.toLowerCase().trim())
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Conta inativa ou inexistente."));
    }

    private long unreadFor(long userId, long conversationId) {
        Long count = db.queryForObject("SELECT COUNT(*) FROM chat_message m JOIN chat_participant p ON p.conversation_id=m.conversation_id " +
            "WHERE m.conversation_id=? AND p.user_id=? AND m.id>p.last_read_message_id AND COALESCE(m.sender_id,0)<>?",
            Long.class, conversationId, userId, userId);
        return count == null ? 0 : count;
    }

    private ChatMessage mapMessage(long id, long conversationId, Long senderId, String senderEmail,
            String senderRole, String content, Timestamp sentAt, long currentUserId) {
        return new ChatMessage(id, conversationId, senderId, senderEmail, senderRole, content,
            sentAt.toInstant(), senderId != null && senderId == currentUserId);
    }

    private static long generatedId(KeyHolder key) {
        Object value = key.getKeyList().stream().flatMap(row -> row.values().stream())
            .filter(Number.class::isInstance).findFirst()
            .orElseThrow(() -> new IllegalStateException("O banco não retornou o identificador gerado."));
        return ((Number) value).longValue();
    }

    private static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
