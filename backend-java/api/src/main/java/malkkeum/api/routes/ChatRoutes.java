package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Push;
import malkkeum.api.realtime.Hub;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.RateLimit;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.api.uploads.Uploads;
import malkkeum.domain.Req;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** Consultation chat. Customers and pros each talk only to staff (never each other). rust: routes/chat.rs. */
@RestController
public class ChatRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(ChatRoutes.class);
    static final int MAX_TEXT = 2000;
    static final int MAX_TOPIC = 60;
    static final int PREVIEW_CHARS = 80;
    /** Minimum gap between two pushes to staff for the same thread. */
    static final long STAFF_PUSH_GAP_NANOS = 60_000_000_000L;
    public static final String THREAD_COLS = """
            t.id, t.audience, t.user_id, t.pro_id, t.booking_id, t.topic, t.unread_member, t.unread_staff, t.closed, t.last_message_at,
                (SELECT jsonb_build_object('kind', m.kind, 'body', m.body, 'sender', m.sender) FROM chat_messages m WHERE m.thread_id = t.id ORDER BY m.created_at DESC LIMIT 1) AS last_message""";
    /** shortcut: per-process, so a multi-node deploy may push once per node per minute; upgrade to a shared timestamp when running more than one node. */
    private static final Map<UUID, Long> LAST_STAFF_PUSH = new HashMap<>();

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Hub hub;
    private final Notify notify;
    private final Push push;

    public ChatRoutes(JdbcClient db, Config cfg, Guard guard, Hub hub, Notify notify, Push push) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.hub = hub;
        this.notify = notify;
        this.push = push;
    }

    /** One thread as listed (serde field names; `last_message` is the newest message's kind, body and sender). */
    public record ThreadRow(UUID id, String audience, UUID userId, UUID proId, UUID bookingId, String topic, int unreadMember, int unreadStaff,
            boolean closed, Instant lastMessageAt, Object lastMessage) {
        public Map<String, Object> json() {
            Map<String, Object> m = Json.obj("id", id.toString(), "audience", audience, "user_id", str(userId), "pro_id", str(proId),
                    "booking_id", str(bookingId), "topic", topic, "unread_member", (long) unreadMember, "unread_staff", (long) unreadStaff);
            m.put("closed", closed);
            m.put("last_message_at", lastMessageAt.toString());
            m.put("last_message", lastMessage);
            return m;
        }

        public static ThreadRow read(ResultSet rs, int n) throws SQLException {
            String last = rs.getString("last_message");
            return new ThreadRow(rs.getObject("id", UUID.class), rs.getString("audience"), rs.getObject("user_id", UUID.class), rs.getObject("pro_id", UUID.class),
                    rs.getObject("booking_id", UUID.class), rs.getString("topic"), rs.getInt("unread_member"), rs.getInt("unread_staff"), rs.getBoolean("closed"),
                    rs.getObject("last_message_at", OffsetDateTime.class).toInstant(), last == null ? null : SerdeJson.parse(last));
        }
    }

    /** One message as returned and broadcast. */
    public record MessageRow(UUID id, UUID threadId, String sender, String kind, Object body, Instant createdAt) {
        public Map<String, Object> json() {
            return Json.obj("id", id.toString(), "thread_id", threadId.toString(), "sender", sender, "kind", kind, "body", body, "created_at", createdAt.toString());
        }

        static MessageRow read(ResultSet rs, int n) throws SQLException {
            return new MessageRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), SerdeJson.parse(rs.getString(5)),
                    rs.getObject(6, OffsetDateTime.class).toInstant());
        }
    }

    private static String str(UUID u) { return u == null ? null : u.toString(); }

    /** Finds or creates the thread for a booking (one per booking per audience). */
    public static UUID bookingThread(JdbcClient db, String audience, UUID owner, UUID booking, String topic) {
        boolean customer = audience.equals("customer");
        return Sql.on(db, """
                INSERT INTO chat_threads (audience, user_id, pro_id, booking_id, topic) VALUES ($1,$2,$3,$4,$5)
                         ON CONFLICT (audience, booking_id) WHERE booking_id IS NOT NULL DO UPDATE SET topic = chat_threads.topic RETURNING id""",
                audience, customer ? owner : null, customer ? null : owner, booking, topic).query(UUID.class).single();
    }

    /** Inserts a message and bumps unread counters for the other side. */
    public static MessageRow insertMessage(JdbcClient db, UUID thread, String sender, UUID senderId, String kind, Object body) {
        MessageRow msg = Sql.on(db, "INSERT INTO chat_messages (thread_id, sender, sender_id, kind, body) VALUES ($1,$2,$3,$4,$5) RETURNING id, thread_id, sender, kind, body, created_at",
                thread, sender, senderId, kind, Sql.jsonb(body)).query(MessageRow::read).single();
        int memberInc = sender.equals("staff") || sender.equals("system") ? 1 : 0;
        int staffInc = sender.equals("staff") ? 0 : 1;
        Sql.on(db, "UPDATE chat_threads SET last_message_at = now(), unread_member = unread_member + $2, unread_staff = unread_staff + $3 WHERE id = $1",
                thread, memberInc, staffInc).update();
        return msg;
    }

    /** Fan-out after commit: live event to both sides, push to the member when staff/system wrote. */
    public void broadcastMessage(MessageRow msg) {
        // owners[3] is non-null for a crew thread: the office talking to one of its own leaders or workers.
        UUID[] owners = Sql.on(db, "SELECT user_id, pro_id, member_id, CASE WHEN audience = 'crew' THEN id END FROM chat_threads WHERE id = $1", msg.threadId())
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class)})
                .single();
        UUID userId = owners[0];
        UUID proId = owners[1];
        Recipient member = userId != null ? Recipient.user(userId) : proId != null ? Recipient.pro(proId)
                : owners[2] != null ? Recipient.member(owners[2]) : null;
        if (member == null) throw ApiError.notFound();
        Map<String, Object> data = Json.obj("message", msg.json());
        // Live sockets get signed photo URLs; the stored notification keeps the plain path.
        Object live = Uploads.signUrls(data, cfg.dataKey(), cfg.publicBaseUrl(), cfg.publicBaseUrl(), Instant.now().getEpochSecond());
        hub.send(Recipient.STAFF, "chat.message", live);
        String text = Json.str(msg.body(), "text");
        String preview = text == null ? "" : RustStr.takeChars(text, PREVIEW_CHARS);
        if (msg.sender().equals("staff") || msg.sender().equals("system")) {
            notify.notify(member, "chat.message", owners[3] != null ? "사무실" : "상담팀", preview, data);
            return;
        }
        hub.send(member, "chat.message", live);
        // The preview is the customer's own text, and FCM carries it abroad: none once overseas transfer is withdrawn.
        boolean mayCarryText = userId == null || !msg.sender().equals("customer") || Consents.overseasAllowed(db, userId);
        if (mayCarryText) spawnStaffPush(msg.threadId(), preview);
    }

    /** True when no staff push went out for {@code thread} within the gap. Records the push when true. */
    static boolean claimStaffPush(Map<UUID, Long> map, UUID thread, long now) {
        map.values().removeIf(sent -> now - sent >= STAFF_PUSH_GAP_NANOS);
        if (map.containsKey(thread)) return false;
        map.put(thread, now);
        return true;
    }

    /** Pushes a member's message to staff devices off the request, so the sender never waits on the push service. */
    private void spawnStaffPush(UUID thread, String preview) {
        synchronized (LAST_STAFF_PUSH) {
            if (!claimStaffPush(LAST_STAFF_PUSH, thread, System.nanoTime())) return;
        }
        Thread.ofVirtual().start(() -> {
            if (!pushStaff(preview, thread)) {
                // A failed push reopens the window, so the next message in the thread pushes again.
                synchronized (LAST_STAFF_PUSH) {
                    LAST_STAFF_PUSH.remove(thread);
                }
            }
        });
    }

    /** Staff devices only. Waits for a free push slot like the notify path does. False when the push did not go out. */
    private boolean pushStaff(String preview, UUID thread) {
        try {
            Notify.PUSH_SLOTS.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            List<String> tokens;
            try {
                tokens = db.sql("SELECT token FROM push_tokens WHERE owner_role = 'staff'").query(String.class).list();
            } catch (RuntimeException e) {
                LOG.warn("staff chat push: token lookup failed error={}", e.toString());
                return false;
            }
            try {
                List<String> dead = push.pushCollect(tokens, "상담팀", preview, Json.obj("kind", "chat.message", "thread_id", thread.toString()));
                pruneStaffTokens(dead);
                return true;
            } catch (Push.PushError e) {
                LOG.warn("staff chat push failed error={}", e.getMessage());
                return false;
            }
        } finally {
            Notify.PUSH_SLOTS.release();
        }
    }

    /** Drops staff device tokens the push service reports as dead. */
    private void pruneStaffTokens(List<String> dead) {
        if (dead.isEmpty()) return;
        try {
            Sql.on(db, "DELETE FROM push_tokens WHERE token = ANY($1) AND owner_role = 'staff'",
                    new org.springframework.jdbc.support.SqlArrayValue("text", dead.toArray())).update();
        } catch (RuntimeException e) {
            LOG.warn("failed to prune dead staff push tokens error={}", e.toString());
        }
    }

    /** Convenience used by bookings/admin: posts a system line outside a transaction. */
    public void postSystem(UUID thread, String code, Object params) {
        MessageRow msg = insertMessage(db, thread, "system", null, "system", Json.obj("code", code, "params", params));
        broadcastMessage(msg);
    }

    /** [audience, owner column] of a member; staff and team members are 403. */
    static String[] memberFilter(Auth.Caller a) {
        return switch (a.role()) {
            case CUSTOMER -> new String[] {"customer", "user_id"};
            case PRO -> new String[] {"partner", "pro_id"};
            default -> throw ApiError.forbidden();
        };
    }

    /** Most recently active first; keyset cursor over (last_message_at, id). */
    public static ResponseEntity<byte[]> listThreadsFor(JdbcClient db, String audience, String col, UUID owner, Query q) {
        long limit = Paging.pageLimit(q);
        Paging.TsId c = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        List<ThreadRow> rows = Sql.on(db, "SELECT " + THREAD_COLS + " FROM chat_threads t WHERE t.audience = $1 AND t." + col + """
                 = $2
                           AND ($3::timestamptz IS NULL OR (t.last_message_at, t.id) < ($3, $4)) ORDER BY t.last_message_at DESC, t.id DESC LIMIT $5""",
                audience, owner, c.ts() == null ? null : OffsetDateTime.ofInstant(c.ts(), ZoneOffset.UTC), c.id(), limit).query(ThreadRow::read).list();
        return Paging.paged(rows, limit, ThreadRow::json, r -> Paging.encodeCursor(RustTime.tsKey(r.lastMessageAt()), r.id().toString()));
    }

    @GetMapping("/v1/chat/threads")
    public ResponseEntity<byte[]> myThreads(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        Query q = Query.parse(req.getQueryString());
        String[] f = memberFilter(a);
        return listThreadsFor(db, f[0], f[1], a.id(), q);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record OpenThread(@Req String topic, Object bookingId) {}

    @PostMapping("/v1/chat/threads")
    public ResponseEntity<byte[]> openThread(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        Body.Parsed p = Body.struct(req, OpenThread.class);
        OpenThread o = Body.bind(p.node(), OpenThread.class);
        UUID booking = o.bookingId() == null ? null
                : o.bookingId() instanceof String s ? RustTime.parseUuid(s).orElseThrow(Body::invalid) : null;
        if (o.bookingId() != null && booking == null) throw Body.invalid();
        p.end();
        String[] f = memberFilter(a);
        String topic = RustStr.trim(o.topic());
        if (topic.isEmpty() || o.topic().codePointCount(0, o.topic().length()) > MAX_TOPIC) throw ApiError.badRequest("invalid_topic");
        UUID id;
        if (booking != null) {
            String ownerCol = f[0].equals("customer") ? "user_id" : "pro_id";
            boolean owns = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM bookings WHERE id = $1 AND " + ownerCol + " = $2)", booking, a.id()).query(Boolean.class).single();
            if (!owns) throw ApiError.notFound();
            id = bookingThread(db, f[0], a.id(), booking, topic);
        } else {
            // Customers may open a limited number of free-standing threads per day (spam guard).
            if (f[0].equals("customer")) {
                long opened = Sql.on(db, "SELECT count(*) FROM chat_threads WHERE audience = 'customer' AND user_id = $1 AND created_at > now() - interval '24 hours'", a.id())
                        .query(Long.class).single();
                long limit = SettingsRegistry.getInt(db, cfg, "max_threads_per_day");
                if (!RateLimit.withinQuota(opened, limit)) throw ApiError.quota("thread_quota");
            }
            id = Sql.on(db, "INSERT INTO chat_threads (audience, " + f[1] + ", topic) VALUES ($1, $2, $3) RETURNING id", f[0], a.id(), topic).query(UUID.class).single();
        }
        return Http.json(200, Json.obj("id", id.toString()));
    }

    /** The console's path ({@code /v1/admin/threads/...}) is staff and up; the apps use {@code /v1/chat/threads/...}. */
    private Auth.Caller threadCaller(HttpServletRequest req) {
        return req.getRequestURI().startsWith("/v1/admin/") ? guard.staff(req) : guard.auth(req);
    }

    /** Members may only touch their own threads; staff may touch any. */
    public static void authorizeThread(JdbcClient db, Auth.Caller a, UUID thread) {
        if (a.role().isStaff()) {
            // Crew threads follow feature.team_app on the office side too (404, as /v1/admin/crew-threads).
            if (!Features.on(db, Features.TEAM_APP)
                    && Sql.on(db, "SELECT EXISTS (SELECT 1 FROM chat_threads WHERE id = $1 AND audience = 'crew')", thread).query(Boolean.class).single()) {
                throw ApiError.notFound();
            }
            return;
        }
        String[] f = memberFilter(a);
        // Audience too: a team leader's crew thread goes through /v1/team/chat, never the partner chat routes.
        boolean ok = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM chat_threads WHERE id = $1 AND " + f[1] + " = $2 AND audience = $3)", thread, a.id(), f[0])
                .query(Boolean.class).single();
        if (!ok) throw ApiError.notFound();
    }

    @GetMapping({"/v1/chat/threads/{id}/messages", "/v1/admin/threads/{id}/messages"})
    public ResponseEntity<byte[]> messages(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = threadCaller(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Query q = Query.parse(req.getQueryString());
        Optional<Instant> before = q.opt("before").map(s -> RustTime.parseUtc(s).orElseThrow(Query::bad));
        long limit = Paging.pageLimit(q);
        authorizeThread(db, a, id);
        List<MessageRow> rows = new java.util.ArrayList<>(Sql.on(db, """
                SELECT id, thread_id, sender, kind, body, created_at FROM chat_messages WHERE thread_id = $1 AND ($2::timestamptz IS NULL OR created_at < $2) ORDER BY created_at DESC LIMIT $3""",
                id, before.map(t -> OffsetDateTime.ofInstant(t, ZoneOffset.UTC)).orElse(null), limit).query(MessageRow::read).list());
        java.util.Collections.reverse(rows);
        return Http.json(200, rows.stream().map(MessageRow::json).toList());
    }

    /** `{"kind":"text","text":…}` or `{"kind":"photo","url":…}` (serde internally tagged); fields untyped so a field of the other variant is ignored. */
    record Outgoing(Object kind, Object text, Object url) {}

    /** [kind, body] to store. Only our own upload URLs, so chats cannot carry arbitrary links as images. */
    static Object[] validateOutgoing(String kind, String value, String publicBase, List<String> former) {
        if (kind.equals("text")) {
            String t = RustStr.trim(value);
            if (!t.isEmpty() && value.codePointCount(0, value.length()) <= MAX_TEXT) return new Object[] {"text", Json.obj("text", t)};
            throw ApiError.badRequest("invalid_message");
        }
        return Uploads.ownUpload(publicBase, former, value).map(path -> new Object[] {"photo", Json.obj("url", path)})
                .orElseThrow(() -> ApiError.badRequest("invalid_message"));
    }

    @PostMapping({"/v1/chat/threads/{id}/messages", "/v1/admin/threads/{id}/messages"})
    public ResponseEntity<byte[]> send(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = threadCaller(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Body.Parsed p = Body.struct(req, Outgoing.class);
        Outgoing o = Body.bind(p.node(), Outgoing.class);
        p.end();
        String field = "text".equals(o.kind()) ? "text" : "photo".equals(o.kind()) ? "url" : null;
        Object value = field == null ? null : field.equals("text") ? o.text() : o.url();
        // serde: a missing or unknown tag, or the variant's field missing or not a string, is 422.
        if (!(value instanceof String v)) throw Body.invalid();
        authorizeThread(db, a, id);
        Object[] out = validateOutgoing((String) o.kind(), v, cfg.publicBaseUrl(), Domains.formerBases);
        if (out[0].equals("photo") && !Uploads.owned(db, a.id(), List.of(Json.str(out[1], "url")))) throw ApiError.badRequest("invalid_message");
        String sender = switch (a.role()) {
            case CUSTOMER -> "customer";
            case PRO -> "partner";
            default -> "staff";
        };
        MessageRow msg = insertMessage(db, id, sender, a.id(), (String) out[0], out[1]);
        broadcastMessage(msg);
        return Http.json(200, msg.json());
    }

    @PostMapping({"/v1/chat/threads/{id}/read", "/v1/admin/threads/{id}/read"})
    public ResponseEntity<byte[]> markRead(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = threadCaller(req);
        UUID id = AuthRoutes.pathUuid(idText);
        authorizeThread(db, a, id);
        String col = a.role().isStaff() ? "unread_staff" : "unread_member";
        Sql.on(db, "UPDATE chat_threads SET " + col + " = 0 WHERE id = $1", id).update();
        if (!a.role().isStaff()) hub.send(Recipient.STAFF, "chat.read", Json.obj("thread_id", id.toString()));
        return Http.json(200, Json.obj("ok", true));
    }
}
