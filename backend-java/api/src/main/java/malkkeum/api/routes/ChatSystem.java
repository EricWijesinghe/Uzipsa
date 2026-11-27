package malkkeum.api.routes;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * System lines in a booking's chat. rust: routes/chat.rs::{post_system, insert_message, broadcast_message}.
 */
// shortcut: the staff live event and the member socket event wait for the realtime hub (chat slice of the port); the
// member notification goes through Notify.
public final class ChatSystem {
    private ChatSystem() {}

    /** Posts a system line ({code, params}) outside any transaction and tells the thread's member. */
    public static void postSystem(JdbcClient db, UUID thread, String code, Object params) {
        Map<String, Object> msg = insertMessage(db, thread, "system", null, "system", Json.obj("code", code, "params", params));
        broadcast(db, msg);
    }

    static Map<String, Object> insertMessage(JdbcClient db, UUID thread, String sender, UUID senderId, String kind, Object body) {
        Map<String, Object> msg = Sql.on(db,
                "INSERT INTO chat_messages (thread_id, sender, sender_id, kind, body) VALUES ($1,$2,$3,$4,$5) RETURNING id, thread_id, sender, kind, body, created_at",
                thread, sender, senderId, kind, Sql.jsonb(body))
                .query((rs, n) -> Json.obj("id", rs.getObject(1, UUID.class).toString(), "thread_id", rs.getObject(2, UUID.class).toString(),
                        "sender", rs.getString(3), "kind", rs.getString(4), "body", SerdeJson.parse(rs.getString(5)),
                        "created_at", rs.getObject(6, OffsetDateTime.class).toInstant().toString()))
                .single();
        int member = switch (sender) {
            case "staff", "system" -> 1;
            default -> 0;
        };
        int staff = sender.equals("staff") ? 0 : 1;
        Sql.on(db, "UPDATE chat_threads SET last_message_at = now(), unread_member = unread_member + $2, unread_staff = unread_staff + $3 WHERE id = $1",
                thread, member, staff).update();
        return msg;
    }

    private static void broadcast(JdbcClient db, Map<String, Object> msg) {
        UUID thread = UUID.fromString((String) msg.get("thread_id"));
        Object[] owners = Sql.on(db, "SELECT user_id, pro_id FROM chat_threads WHERE id = $1", thread)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).single();
        Notify.Recipient member = Optional.ofNullable((UUID) owners[0]).<Notify.Recipient>map(Notify.Recipient.User::new)
                .or(() -> Optional.ofNullable((UUID) owners[1]).map(Notify.Recipient.Pro::new))
                .orElseThrow(ApiError::notFound);
        String text = Json.str(msg.get("body"), "text");
        String preview = text == null ? "" : text.codePoints().limit(80).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        String sender = (String) msg.get("sender");
        if (sender.equals("staff") || sender.equals("system")) Notify.notify(db, member, "chat.message", "상담팀", preview, Json.obj("message", msg));
    }
}
