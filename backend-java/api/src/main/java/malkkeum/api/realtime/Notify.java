package malkkeum.api.realtime;

import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.core.RequestId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Notifications and live events as the booking routes send them. rust: realtime.rs (Recipient, Hub::send, publish,
 * notify, enqueue, store). An event goes to the other nodes through {@code pg_notify('malkkeum_events', ...)} in the
 * same Wire form Rust writes, so a Rust node's sockets get it.
 */
// shortcut: no in-process socket hub, i18n or notify templates, and no push from the request: the inbox row is written in
// Korean and the outbox row is left for the notify_outbox job to push. Replace with the realtime slice's hub when it lands.
@Component
public class Notify {
    private static final Logger LOG = LoggerFactory.getLogger(Notify.class);
    static final String CHANNEL = "malkkeum_events";
    static final int NOTIFY_INLINE_MAX = 7000;
    static final double OUTBOX_GRACE_SECS = 60.0;
    /** This process's node id, as Hub::new picks one. */
    static final UUID NODE = RequestId.uuidV7();

    private final JdbcClient db;

    public Notify(JdbcClient db) { this.db = db; }

    /** {@code #[serde(tag = "kind", content = "id")]}: {"kind":"user","id":...}; staff has no id. */
    public record Recipient(String kind, UUID id) {
        public static final Recipient STAFF = new Recipient("staff", null);
        public static Recipient user(UUID id) { return new Recipient("user", id); }
        public static Recipient pro(UUID id) { return new Recipient("pro", id); }
        public static Recipient member(UUID id) { return new Recipient("member", id); }

        Object wire() { return id == null ? Json.obj("kind", kind) : Json.obj("kind", kind, "id", id.toString()); }

        /** Inbox owner role as stored in notifications and push_tokens; null for staff (live events only). */
        String ownerRole() {
            return switch (kind) {
                case "user" -> "customer";
                case "pro" -> "pro";
                case "member" -> "member";
                default -> null;
            };
        }
    }

    /** Hub::send: a live event for the recipient. Never fails the caller. */
    public void send(Recipient to, String kind, Object data) {
        try {
            String text = SerdeJson.write(Json.obj("origin", NODE.toString(), "to", to.wire(), "kind", kind, "data", data));
            if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > NOTIFY_INLINE_MAX) {
                UUID stored = RequestId.uuidV7();
                Sql.on(db, "INSERT INTO realtime_events (id, payload) VALUES ($1, $2)", stored, Sql.jsonb(SerdeJson.parse(text))).update();
                text = SerdeJson.write(Json.obj("origin", NODE.toString(), "stored", stored.toString()));
            }
            Sql.on(db, "SELECT pg_notify($1, $2)", CHANNEL, text).query(String.class).optional();
        } catch (RuntimeException e) {
            LOG.warn("realtime publish failed kind={} error={}", kind, e.toString());
        }
    }

    /**
     * notify: outbox row, inbox row and the live event once the business change is committed. Never fails the caller;
     * a step that fails stays in the outbox for the notify_outbox job.
     */
    public void notify(Recipient to, String kind, String title, String body, Object data) {
        String role = to.ownerRole();
        if (role == null) {
            send(to, kind, data);
            return;
        }
        Long id = null;
        try {
            id = Sql.on(db, """
                    INSERT INTO notification_outbox (owner_role, owner_id, kind, title, body, data, next_attempt_at)
                             VALUES ($1, $2, $3, $4, $5, $6, now() + make_interval(secs => $7)) RETURNING id""",
                    role, to.id(), kind, title, body, Sql.jsonb(data), OUTBOX_GRACE_SECS).query(Long.class).single();
        } catch (RuntimeException e) {
            LOG.warn("notification not queued: one delivery attempt, no retry kind={} error={}", kind, e.toString());
        }
        try {
            Map<String, Object> inbox = Json.obj("title", title, "body", body, "data", data);
            Sql.on(db, """
                    WITH flagged AS (UPDATE notification_outbox SET stored = true WHERE id = $5)
                             INSERT INTO notifications (owner_role, owner_id, kind, data) VALUES ($1, $2, $3, $4)""",
                    role, to.id(), kind, Sql.jsonb(inbox), id).update();
            send(to, kind, data);
        } catch (RuntimeException e) {
            LOG.warn("notification not stored kind={} error={}", kind, e.toString());
        }
    }
}
