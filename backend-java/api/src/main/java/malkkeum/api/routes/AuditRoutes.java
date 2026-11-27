package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Console audit log: filters, keyset paging, data cut at 4000 characters. rust: routes/audit.rs. */
@RestController
public class AuditRoutes {
    /** Actor roles the server writes into audit_log.actor_role. */
    static final List<String> ACTOR_ROLES = List.of("staff", "customer", "pro", "member", "system");
    static final int MAX_ACTION_CHARS = 64;
    static final int MAX_DATA_CHARS = 4000;
    static final int MAX_TEXT_CHARS = 200;

    private final JdbcClient db;
    private final Guard guard;

    public AuditRoutes(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    /** The query as serde reads it: every field parsed (else a bare 400) before any rule runs. */
    record AuditQuery(Optional<Long> limit, Optional<String> cursor, Optional<String> actorRole, Optional<UUID> actorId,
                      Optional<String> action, Optional<String> target, Optional<LocalDate> from, Optional<LocalDate> to) {
        static AuditQuery parse(String raw) {
            Query q = Query.parse(raw);
            return new AuditQuery(q.optI64("limit"), q.opt("cursor"), q.opt("actor_role"),
                    q.opt("actor_id").map(v -> RustTime.parseUuid(v).orElseThrow(Query::bad)), q.opt("action"), q.opt("target"),
                    q.opt("from").map(v -> RustTime.parseNaiveDate(v).orElseThrow(Query::bad)),
                    q.opt("to").map(v -> RustTime.parseNaiveDate(v).orElseThrow(Query::bad)));
        }
    }

    record Filter(String actorRole, UUID actorId, String action, String target, LocalDate from, LocalDate to) {}

    /** Empty strings from {@code ?action=} mean "no filter". */
    static String nonEmpty(Optional<String> v) {
        return v.map(RustStr::trim).filter(s -> !s.isEmpty()).orElse(null);
    }

    static void checkAction(String action) {
        boolean ok = action.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_ACTION_CHARS
                && action.chars().allMatch(c -> (c >= 'a' && c <= 'z') || c == '.' || c == '_');
        if (!ok) throw ApiError.badRequest("invalid_action");
    }

    static Filter filter(AuditQuery q) {
        String role = nonEmpty(q.actorRole());
        if (role != null && !ACTOR_ROLES.contains(role)) throw ApiError.badRequest("invalid_actor_role");
        String action = nonEmpty(q.action());
        if (action != null) checkAction(action);
        String target = nonEmpty(q.target());
        if (target != null && target.codePointCount(0, target.length()) > MAX_TEXT_CHARS) throw ApiError.badRequest("invalid_target");
        if (q.from().isPresent() && q.to().isPresent() && q.from().get().isAfter(q.to().get())) throw ApiError.badRequest("invalid_range");
        return new Filter(role, q.actorId().orElse(null), action, target, q.from().orElse(null), q.to().orElse(null));
    }

    /** {@code (created_at, id)} from the cursor; a malformed cursor is a 400, never the first page. */
    record Key(Instant at, long id) {}

    static Key cursorKey(String cursor) {
        String[] parts = Paging.decodeCursor(cursor, 2);
        if (parts == null) return null;
        Instant at = RustTime.parseUtc(parts[0]).orElseThrow(() -> ApiError.badRequest("invalid_cursor"));
        long id;
        try {
            id = RustStr.parseI64(parts[1]);
        } catch (NumberFormatException e) {
            throw ApiError.badRequest("invalid_cursor");
        }
        return new Key(at, id);
    }

    record Row(long id, String actorRole, UUID actorId, String actorName, String action, String target, String dataText, Instant createdAt) {
        Map<String, Object> json() {
            return Json.obj("id", id, "actor_role", actorRole, "actor_id", actorId == null ? null : actorId.toString(), "actor_name", actorName,
                    "action", action, "target", target, "data_text", dataText, "created_at", createdAt.toString());
        }
    }

    @GetMapping("/v1/admin/audit")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        AuditQuery q = AuditQuery.parse(req.getQueryString());
        long limit = q.limit().orElse(Paging.DEFAULT_PAGE);
        if (limit < 1 || limit > Paging.MAX_PAGE) throw ApiError.badRequest("invalid_limit");
        Key key = cursorKey(q.cursor().orElse(null));
        Filter f = filter(q);
        List<Row> rows = Sql.on(db, """
                SELECT a.id, a.actor_role, a.actor_id, st.name AS actor_name, a.action, a.target,
                        left(a.data::text, $10::int) AS data_text, a.created_at
                 FROM audit_log a
                 LEFT JOIN staff st ON st.id = a.actor_id
                 WHERE ($1::text IS NULL OR a.actor_role = $1)
                   AND ($2::uuid IS NULL OR a.actor_id = $2)
                   AND ($3::text IS NULL OR left(a.action, char_length($3::text)) = $3::text)
                   AND ($4::text IS NULL OR a.target = $4)
                   AND ($5::date IS NULL OR a.created_at >= ($5::date::timestamp AT TIME ZONE 'Asia/Seoul'))
                   AND ($6::date IS NULL OR a.created_at < (($6::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul'))
                   AND ($7::timestamptz IS NULL OR (a.created_at, a.id) < ($7::timestamptz, $8::bigint))
                 ORDER BY a.created_at DESC, a.id DESC
                 LIMIT $9""", f.actorRole(), f.actorId(), f.action(), f.target(), f.from(), f.to(),
                key == null ? null : Timestamp.from(key.at()), key == null ? null : key.id(), limit, MAX_DATA_CHARS)
                .query((rs, n) -> new Row(rs.getLong(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant()))
                .list();
        return Paging.paged(rows, limit, Row::json, r -> Paging.encodeCursor(RustTime.tsKey(r.createdAt()), Long.toString(r.id())));
    }
}
