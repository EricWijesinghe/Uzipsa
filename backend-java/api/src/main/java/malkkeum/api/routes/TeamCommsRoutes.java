package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.uploads.Uploads;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Crew comms (M3.5, feature.team_app, off by default: 404). Each team leader and each pool worker has one chat thread
 * with the office (audience crew); the office answers it through the staff thread routes and lists it here. Office
 * notices for crews (all, leaders or workers) live in crew_notices, which no public content route reads. Java only.
 */
@RestController
public class TeamCommsRoutes {
    static final String TOPIC = "crew";
    static final int TITLE_MAX = 100;
    static final int BODY_MAX = 4000;
    static final int NOTICE_LIMIT = 50;
    static final List<String> AUDIENCES = List.of("all", "leaders", "workers");
    private static final String NOTICE_COLS = "id, audience, title, body, pinned, active, created_at, updated_at";

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Notify notify;
    private final ChatRoutes chat;

    public TeamCommsRoutes(JdbcClient db, Config cfg, Guard guard, Notify notify, ChatRoutes chat) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.notify = notify;
        this.chat = chat;
    }

    /** A crew caller: the thread owner column and id, and whether a leader (else a pool worker). */
    record Crew(String col, UUID id, boolean leader) {}

    private void enabled() {
        if (!Features.on(db, Features.TEAM_APP)) throw ApiError.notFound();
    }

    /** A live team leader or pool worker; anyone else is 403 (customers, partners, staff, lapsed crew). */
    private Crew crew(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        Crew c = switch (a.role()) {
            case PRO -> new Crew("pro_id", guard.teamLeader(req).id(), true);
            case MEMBER -> new Crew("member_id", guard.worker(req).id(), false);
            default -> throw ApiError.forbidden();
        };
        enabled();
        return c;
    }

    /** The caller's crew thread, made on first use (one per leader or worker; the partial unique index settles races). */
    private UUID thread(Crew c) {
        // Read first: the app polls, and the upsert below writes a row version on every call.
        Optional<UUID> found = Sql.on(db, "SELECT id FROM chat_threads WHERE audience = 'crew' AND " + c.col() + " = $1", c.id()).query(UUID.class).optional();
        if (found.isPresent()) return found.get();
        return Sql.on(db, "INSERT INTO chat_threads (audience, " + c.col() + ", topic) VALUES ('crew', $1, $2) ON CONFLICT (" + c.col()
                + ") WHERE audience = 'crew' AND " + c.col() + " IS NOT NULL DO UPDATE SET topic = chat_threads.topic RETURNING id", c.id(), TOPIC)
                .query(UUID.class).single();
    }

    @GetMapping("/v1/team/chat")
    public ResponseEntity<byte[]> myThread(HttpServletRequest req) {
        UUID id = thread(crew(req));
        ChatRoutes.ThreadRow row = Sql.on(db, "SELECT " + ChatRoutes.THREAD_COLS + " FROM chat_threads t WHERE t.id = $1", id).query(ChatRoutes.ThreadRow::read).single();
        return Http.json(200, row.json());
    }

    /** Newest page, oldest first; {@code ?before=} pages back, as the other chat routes do. */
    @GetMapping("/v1/team/chat/messages")
    public ResponseEntity<byte[]> messages(HttpServletRequest req) {
        UUID id = thread(crew(req));
        Query q = Query.parse(req.getQueryString());
        Optional<Instant> before = q.opt("before").map(s -> RustTime.parseUtc(s).orElseThrow(Query::bad));
        long limit = Paging.pageLimit(q);
        List<ChatRoutes.MessageRow> rows = new ArrayList<>(Sql.on(db, """
                SELECT id, thread_id, sender, kind, body, created_at FROM chat_messages WHERE thread_id = $1 AND ($2::timestamptz IS NULL OR created_at < $2) ORDER BY created_at DESC LIMIT $3""",
                id, before.map(t -> OffsetDateTime.ofInstant(t, ZoneOffset.UTC)).orElse(null), limit).query(ChatRoutes.MessageRow::read).list());
        Collections.reverse(rows);
        return Http.json(200, rows.stream().map(ChatRoutes.MessageRow::json).toList());
    }

    /** {@code {"kind":"text","text":…}} or {@code {"kind":"photo","url":…}} with the caller's own upload. */
    @PostMapping("/v1/team/chat/messages")
    public ResponseEntity<byte[]> send(HttpServletRequest req) {
        Crew c = crew(req);
        Body.Parsed p = Body.struct(req, ChatRoutes.Outgoing.class);
        ChatRoutes.Outgoing o = Body.bind(p.node(), ChatRoutes.Outgoing.class);
        p.end();
        Object value = "text".equals(o.kind()) ? o.text() : "photo".equals(o.kind()) ? o.url() : null;
        if (!(value instanceof String v)) throw Body.invalid();
        Object[] out = ChatRoutes.validateOutgoing((String) o.kind(), v, cfg.publicBaseUrl(), Domains.formerBases);
        if (out[0].equals("photo") && !Uploads.owned(db, c.id(), List.of(Json.str(out[1], "url")))) throw ApiError.badRequest("invalid_message");
        ChatRoutes.MessageRow msg = ChatRoutes.insertMessage(db, thread(c), "crew", c.id(), (String) out[0], out[1]);
        chat.broadcastMessage(msg);
        return Http.json(200, msg.json());
    }

    @PostMapping("/v1/team/chat/read")
    public ResponseEntity<byte[]> markRead(HttpServletRequest req) {
        UUID id = thread(crew(req));
        // Only a real change tells the consoles: every console event refetches its admin queries.
        long n = Sql.on(db, "UPDATE chat_threads SET unread_member = 0 WHERE id = $1 AND unread_member > 0", id).update();
        if (n > 0) notify.send(Recipient.STAFF, "chat.read", Json.obj("thread_id", id.toString()));
        return Http.json(200, Json.obj("ok", true));
    }

    /** Office side: every crew thread, unread first, with who it is (leader or worker, name, team). */
    @GetMapping("/v1/admin/crew-threads")
    public ResponseEntity<byte[]> crewThreads(HttpServletRequest req) {
        guard.staff(req);
        enabled();
        List<Object> rows = Sql.on(db, "SELECT " + ChatRoutes.THREAD_COLS + """
                , t.member_id, COALESCE(p.name, m.name) AS person_name, p.team_name FROM chat_threads t
                           LEFT JOIN pros p ON p.id = t.pro_id
                           LEFT JOIN team_members m ON m.id = t.member_id
                          WHERE t.audience = 'crew' ORDER BY (t.unread_staff > 0) DESC, t.last_message_at DESC LIMIT $1""", AdminRoutes.LIST_LIMIT)
                .query((rs, n) -> {
                    Map<String, Object> m = ChatRoutes.ThreadRow.read(rs, n).json();
                    UUID member = rs.getObject("member_id", UUID.class);
                    m.put("member_id", member == null ? null : member.toString());
                    m.put("role", member == null ? "team_leader" : "worker");
                    m.put("person_name", rs.getString("person_name"));
                    m.put("team_name", rs.getString("team_name"));
                    return (Object) m;
                }).list();
        return Http.json(200, rows);
    }

    // ------------------------------------------------------------------ notices

    /** Which notice audiences a crew caller reads. */
    static List<String> audiencesFor(boolean leader) { return List.of("all", leader ? "leaders" : "workers"); }

    private static Map<String, Object> notice(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = Json.obj("id", rs.getLong("id"), "audience", rs.getString("audience"), "title", rs.getString("title"), "body", rs.getString("body"));
        m.put("pinned", rs.getBoolean("pinned"));
        m.put("active", rs.getBoolean("active"));
        m.put("created_at", rs.getObject("created_at", OffsetDateTime.class).toInstant().toString());
        m.put("updated_at", rs.getObject("updated_at", OffsetDateTime.class).toInstant().toString());
        return m;
    }

    /** The caller's active notices: pinned first, newest first. */
    @GetMapping("/v1/team/notices")
    public ResponseEntity<byte[]> myNotices(HttpServletRequest req) {
        Crew c = crew(req);
        // The store-review demo crew sees no company notice (demo scope, M3.1).
        if (c.leader() && Sql.on(db, "SELECT demo FROM pros WHERE id = $1", c.id()).query(Boolean.class).single()) return Http.json(200, List.of());
        // Workers have no demo scope: the store review gets a demo leader only (docs/store/team-app.md).
        List<String> aud = audiencesFor(c.leader());
        List<Object> rows = Sql.on(db, "SELECT " + NOTICE_COLS + " FROM crew_notices WHERE active AND audience IN ($1, $2) ORDER BY pinned DESC, created_at DESC LIMIT $3",
                aud.get(0), aud.get(1), (long) NOTICE_LIMIT).query((rs, n) -> (Object) notice(rs)).list();
        return Http.json(200, rows);
    }

    @GetMapping("/v1/admin/crew-notices")
    public ResponseEntity<byte[]> notices(HttpServletRequest req) {
        guard.staff(req);
        enabled();
        List<Object> rows = Sql.on(db, "SELECT " + NOTICE_COLS + " FROM crew_notices ORDER BY active DESC, pinned DESC, created_at DESC LIMIT $1", AdminRoutes.LIST_LIMIT)
                .query((rs, n) -> (Object) notice(rs)).list();
        return Http.json(200, rows);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record NoticeInput(@Req String audience, @Req String title, @Req String body, @Body.Default boolean pinned, @Body.Default Boolean active) {}

    /** [audience, title, body] trimmed, or 400 invalid_notice. */
    static String[] validNotice(NoticeInput in) {
        String title = RustStr.trim(in.title());
        String body = RustStr.trim(in.body());
        boolean ok = AUDIENCES.contains(in.audience()) && !title.isEmpty() && title.codePointCount(0, title.length()) <= TITLE_MAX
                && !body.isEmpty() && body.codePointCount(0, body.length()) <= BODY_MAX;
        if (!ok) throw ApiError.badRequest("invalid_notice");
        return new String[] {in.audience(), title, body};
    }

    private static NoticeInput noticeBody(HttpServletRequest req) {
        Body.Parsed p = Body.struct(req, NoticeInput.class);
        NoticeInput in = Body.bind(p.node(), NoticeInput.class);
        p.end();
        return in;
    }

    /** Admins post; the crews in the audience get a push (the notice itself is read in the app). */
    @PostMapping("/v1/admin/crew-notices")
    public ResponseEntity<byte[]> createNotice(HttpServletRequest req) {
        Auth.Caller st = guard.admin(req);
        enabled();
        NoticeInput in = noticeBody(req);
        String[] v = validNotice(in);
        boolean active = in.active() == null || in.active();
        long id = Sql.on(db, "INSERT INTO crew_notices (audience, title, body, pinned, active, created_by) VALUES ($1,$2,$3,$4,$5,$6) RETURNING id",
                v[0], v[1], v[2], in.pinned(), active, st.id()).query(Long.class).single();
        Ops.audit(db, "staff", st.id(), "crew_notice.create", Long.toString(id), Json.obj("audience", v[0]));
        if (active) announce(id, v[0], v[1]);
        return Http.json(200, Json.obj("id", id));
    }

    @PutMapping("/v1/admin/crew-notices/{id}")
    public ResponseEntity<byte[]> updateNotice(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        enabled();
        long id = noticeId(idText);
        NoticeInput in = noticeBody(req);
        String[] v = validNotice(in);
        // The self-join reads the row as it was before the update: a hidden notice turned back on is announced.
        Optional<Boolean> wasActive = Sql.on(db, """
                UPDATE crew_notices n SET audience = $2, title = $3, body = $4, pinned = $5, active = COALESCE($6, n.active), updated_at = now()
                  FROM crew_notices o WHERE n.id = $1 AND o.id = n.id RETURNING o.active""",
                id, v[0], v[1], v[2], in.pinned(), in.active()).query(Boolean.class).optional();
        if (wasActive.isEmpty()) throw ApiError.notFound();
        Ops.audit(db, "staff", st.id(), "crew_notice.update", Long.toString(id), Json.obj("audience", v[0]));
        if (Boolean.TRUE.equals(in.active()) && !wasActive.get()) announce(id, v[0], v[1]);
        return Http.json(200, Json.obj("ok", true));
    }

    @DeleteMapping("/v1/admin/crew-notices/{id}")
    public ResponseEntity<byte[]> deleteNotice(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        enabled();
        long id = noticeId(idText);
        if (Sql.on(db, "DELETE FROM crew_notices WHERE id = $1", id).update() == 0) throw ApiError.notFound();
        Ops.audit(db, "staff", st.id(), "crew_notice.delete", Long.toString(id), Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    private static long noticeId(String text) {
        try {
            long id = Long.parseLong(text);
            if (id > 0) return id;
        } catch (NumberFormatException e) {
            // falls through to 404, as an unknown id
        }
        throw ApiError.notFound();
    }

    /**
     * One push per live leader and/or pool worker in the audience (the workers Guard.isWorker admits, pending invites too).
     * shortcut: one notify call per person, fine for DODA's tens of crew; batch through the outbox if crews reach thousands.
     */
    private void announce(long id, String audience, String title) {
        Map<String, Object> data = Json.obj("notice_id", id);
        if (!audience.equals("workers")) {
            for (UUID pro : Sql.on(db, "SELECT id FROM pros WHERE kind = 'crew' AND status = 'verified' AND deleted_at IS NULL AND NOT demo").query(UUID.class).list()) {
                notify.notify(Recipient.pro(pro), "crew.notice", "사무실 공지", title, data);
            }
        }
        if (!audience.equals("leaders")) {
            for (UUID m : Sql.on(db, """
                    SELECT m.id FROM team_members m JOIN pros p ON p.id = m.pro_id WHERE p.kind = 'pool' AND m.invite_status <> 'removed'""").query(UUID.class).list()) {
                notify.notify(Recipient.member(m), "crew.notice", "사무실 공지", title, data);
            }
        }
    }
}
