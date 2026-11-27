package malkkeum.api.routes;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Notify.Recipient;
import malkkeum.api.uploads.Uploads;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The chat writes the booking flow makes: the booking thread, a message with its unread counters, and the fan-out
 * after commit. rust: routes/chat.rs (MessageRow, booking_thread, insert_message, broadcast_message, post_system).
 */
// shortcut: only the staff/system side of broadcast_message (the booking flow writes no customer messages here); the
// chat slice owns the rest of chat.rs and the staff push.
public final class ChatCore {
    private ChatCore() {}

    /** One chat message as the routes return it. */
    public record MessageRow(UUID id, UUID threadId, String sender, String kind, Object body, Instant createdAt) {
        public Map<String, Object> json() {
            return Json.obj("id", id.toString(), "thread_id", threadId.toString(), "sender", sender, "kind", kind, "body", body,
                    "created_at", createdAt.toString());
        }
    }

    /** Finds or creates the thread for a booking (one per booking per audience). */
    public static UUID bookingThread(JdbcClient tx, String audience, UUID owner, UUID booking, String topic) {
        UUID user = audience.equals("customer") ? owner : null;
        UUID pro = audience.equals("customer") ? null : owner;
        return Sql.on(tx, """
                INSERT INTO chat_threads (audience, user_id, pro_id, booking_id, topic) VALUES ($1,$2,$3,$4,$5)
                         ON CONFLICT (audience, booking_id) WHERE booking_id IS NOT NULL DO UPDATE SET topic = chat_threads.topic RETURNING id""",
                audience, user, pro, booking, topic).query(UUID.class).single();
    }

    /** Inserts a message and bumps unread counters for the other side. */
    public static MessageRow insertMessage(JdbcClient tx, UUID thread, String sender, UUID senderId, String kind, Object body) {
        MessageRow msg = Sql.on(tx, """
                INSERT INTO chat_messages (thread_id, sender, sender_id, kind, body) VALUES ($1,$2,$3,$4,$5) RETURNING id, thread_id, sender, kind, body, created_at""",
                thread, sender, senderId, kind, Sql.jsonb(body))
                .query((rs, n) -> new MessageRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                        SerdeJson.parse(rs.getString(5)), rs.getObject(6, OffsetDateTime.class).toInstant()))
                .single();
        int memberInc = sender.equals("staff") || sender.equals("system") ? 1 : 0;
        int staffInc = sender.equals("staff") ? 0 : 1;
        Sql.on(tx, "UPDATE chat_threads SET last_message_at = now(), unread_member = unread_member + $2, unread_staff = unread_staff + $3 WHERE id = $1",
                thread, memberInc, staffInc).update();
        return msg;
    }

    /** Fan-out after commit: live event to both sides, the member notified when staff or the system wrote. */
    public static void broadcastMessage(JdbcClient db, Config cfg, Notify notify, MessageRow msg) {
        UUID[] owners = Sql.on(db, "SELECT user_id, pro_id FROM chat_threads WHERE id = $1", msg.threadId())
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).single();
        Recipient member = owners[0] != null ? Recipient.user(owners[0]) : owners[1] != null ? Recipient.pro(owners[1]) : null;
        if (member == null) throw ApiError.notFound();
        Map<String, Object> data = Json.obj("message", msg.json());
        // Live sockets get signed photo URLs; the stored notification keeps the plain path.
        Object live = Uploads.signUrls(SerdeJson.parse(SerdeJson.write(data)), cfg.dataKey(), cfg.publicBaseUrl(), cfg.publicBaseUrl(),
                Instant.now().getEpochSecond());
        notify.send(Recipient.STAFF, "chat.message", live);
        String text = Json.str(msg.body(), "text");
        String preview = text == null ? "" : text.codePoints().limit(80).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        if (msg.sender().equals("staff") || msg.sender().equals("system")) {
            notify.notify(member, "chat.message", "상담팀", preview, data);
        } else {
            notify.send(member, "chat.message", live);
        }
    }

    /** A system line outside a transaction, then its fan-out. */
    public static void postSystem(JdbcClient db, Config cfg, Notify notify, UUID thread, String code, Object params) {
        MessageRow msg = insertMessage(db, thread, "system", null, "system", Json.obj("code", code, "params", params));
        broadcastMessage(db, cfg, notify, msg);
    }
}
