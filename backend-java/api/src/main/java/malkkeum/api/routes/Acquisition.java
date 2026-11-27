package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.RustStr;
import tools.jackson.databind.JsonNode;

/**
 * First-touch UTM / referral attribution kept on a new customer, and the console's summary by source, medium and
 * campaign. rust: acquisition.rs.
 */
@RestController
public class Acquisition {
    static final List<String> KEYS = List.of("utm_source", "utm_medium", "utm_campaign", "utm_content", "utm_term", "ref");
    static final int MAX_CHARS = 80;
    private static final long DEFAULT_WINDOW_DAYS = 30;
    private static final long MAX_WINDOW_DAYS = 366;
    private static final long MAX_ROWS = 200;

    private final JdbcClient db;
    private final Guard guard;

    public Acquisition(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    private static Optional<LocalDate> date(Query q, String key) {
        return q.opt(key).map(v -> RustTime.parseNaiveDate(v).orElseThrow(Query::bad));
    }

    /**
     * Signups created in [from, to] (Seoul days, both inclusive) grouped by first-touch source. Bookings count only when
     * not cancelled. Direct traffic (no UTM, no ref) is grouped as `direct`.
     */
    @GetMapping("/v1/admin/acquisition")
    public ResponseEntity<byte[]> table(HttpServletRequest req) {
        guard.admin(req);
        Query q = Query.parse(req.getQueryString());
        Optional<LocalDate> fromQ = date(q, "from");
        Optional<LocalDate> toQ = date(q, "to");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate to = toQ.orElse(today);
        LocalDate fromRaw = fromQ.orElse(to.minusDays(DEFAULT_WINDOW_DAYS - 1));
        long span = Math.clamp(ChronoUnit.DAYS.between(fromRaw, to), 0, MAX_WINDOW_DAYS);
        LocalDate from = to.minusDays(span);
        List<Map<String, Object>> rows = Sql.on(db, """
                WITH signups AS (
                           SELECT u.id,
                                  COALESCE(u.acquisition->>'utm_source', u.acquisition->>'ref', 'direct') AS source,
                                  COALESCE(u.acquisition->>'utm_medium', '') AS medium,
                                  COALESCE(u.acquisition->>'utm_campaign', '') AS campaign
                           FROM users u
                           WHERE u.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul')
                             AND u.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
                         )
                         SELECT s.source, s.medium, s.campaign,
                                count(DISTINCT s.id) AS signups,
                                count(DISTINCT b.user_id) AS booked_customers,
                                count(b.id) AS bookings
                         FROM signups s
                         LEFT JOIN bookings b ON b.user_id = s.id AND b.status <> -1
                         GROUP BY s.source, s.medium, s.campaign
                         ORDER BY signups DESC, s.source
                         LIMIT $3""", from, to, MAX_ROWS)
                .query((rs, n) -> Json.obj("source", rs.getString(1), "medium", rs.getString(2), "campaign", rs.getString(3),
                        "signups", rs.getLong(4), "booked_customers", rs.getLong(5), "bookings", rs.getLong(6))).list();
        return Http.json(200, Json.obj("from", from.toString(), "to", to.toString(), "rows", rows));
    }

    /** Known keys only, trimmed, control characters removed, at most 80 characters each. Null when nothing is left. */
    static Map<String, Object> clean(JsonNode input) {
        if (input == null || !input.isObject()) return null;
        Map<String, Object> out = new TreeMap<>();
        for (String k : KEYS) {
            JsonNode v = input.get(k);
            if (v == null || !v.isString()) continue;
            StringBuilder b = new StringBuilder();
            RustStr.trim(v.stringValue()).codePoints().filter(c -> Character.getType(c) != Character.CONTROL).limit(MAX_CHARS).forEach(b::appendCodePoint);
            if (!b.isEmpty()) out.put(k, b.toString());
        }
        return out.isEmpty() ? null : out;
    }
}
