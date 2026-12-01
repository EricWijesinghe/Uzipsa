package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * First-party product analytics: anonymous, allowlisted events the apps send after the user opts in, and the funnel
 * and cohort views computed from the business tables. rust: analytics.rs.
 */
@RestController
public class Analytics {
    public static final int MAX_BATCH = 50;
    /** Event names the apps may send. Anything else is rejected, so no new data shape gets in unreviewed. */
    public static final List<String> EVENT_NAMES = List.of("app_open", "signup_start", "signup_done", "quote_view", "booking_start", "booking_done",
            "payment_done", "review_done");
    private static final List<String> PLATFORMS = List.of("android", "ios", "web", "windows", "macos");
    private static final int MAX_SCREEN = 40;
    private static final int DEFAULT_DAYS = 30;
    private static final int DEFAULT_WEEKS = 8;

    private final JdbcClient db;
    private final Guard guard;

    public Analytics(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    record Event(@Req String name, String screen, String platform) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record Batch(@Req UUID anonId, @Req List<Event> events) {}

    /** Checks the batch against the allowlists. */
    static void validate(Batch b) {
        if (b.events().isEmpty() || b.events().size() > MAX_BATCH) throw ApiError.badRequest("batch_size");
        for (Event e : b.events()) {
            if (!EVENT_NAMES.contains(e.name())) throw ApiError.badRequest("event_name");
            if (e.screen() != null) {
                String s = e.screen();
                // len() is bytes; the allowed characters are ASCII, so it is also the char count when it passes.
                boolean ok = !s.isEmpty() && s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_SCREEN
                        && s.chars().allMatch(c -> (c >= 'a' && c <= 'z') || c == '_');
                if (!ok) throw ApiError.badRequest("screen");
            }
            if (e.platform() != null && !PLATFORMS.contains(e.platform())) throw ApiError.badRequest("platform");
        }
    }

    // rust: analytics.rs::ingest
    @PostMapping("/v1/events")
    public ResponseEntity<byte[]> ingest(HttpServletRequest req) {
        Body.Parsed p = Body.struct(req, ClientErrors.INGEST_BODY_LIMIT, Batch.class);
        Batch b = Body.bind(p.node(), Batch.class);
        p.end();
        validate(b);
        int n = Sql.on(db, """
                INSERT INTO analytics_events (anon_id, name, screen, platform)
                         SELECT $1, * FROM UNNEST($2::text[], $3::text[], $4::text[])""",
                b.anonId(), b.events().stream().map(Event::name).toArray(String[]::new), b.events().stream().map(Event::screen).toArray(String[]::new),
                b.events().stream().map(Event::platform).toArray(String[]::new)).update();
        return Http.json(200, Json.obj("accepted", (long) n));
    }

    /** {@code days} / {@code weeks} as i32 query values with their serde defaults. */
    private static int window(HttpServletRequest req, String key, int dflt) {
        return Query.parse(req.getQueryString()).optI64(key).map(v -> {
            if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) throw Query.bad();
            return v.intValue();
        }).orElse(dflt);
    }

    /** Funnel for customers who signed up in the window: each stage counts those who reached it at any point. */
    @GetMapping("/v1/admin/analytics/funnel")
    public ResponseEntity<byte[]> funnel(HttpServletRequest req) {
        guard.staff(req);
        int days = Math.clamp(window(req, "days", DEFAULT_DAYS), 1, 365);
        window(req, "weeks", DEFAULT_WEEKS);
        Map<String, Object> row = Sql.on(db, """
                WITH cohort AS (
                           SELECT id FROM users WHERE deleted_at IS NULL AND NOT guest AND created_at >= now() - make_interval(days => $1)
                         )
                         SELECT
                           (SELECT count(DISTINCT anon_id) FROM analytics_events WHERE name = 'app_open' AND created_at >= now() - make_interval(days => $1)) AS installs,
                           (SELECT count(*) FROM cohort) AS signed_up,
                           (SELECT count(*) FROM cohort c WHERE EXISTS (SELECT 1 FROM bookings b WHERE b.user_id = c.id)) AS quoted,
                           (SELECT count(*) FROM cohort c WHERE EXISTS (SELECT 1 FROM bookings b WHERE b.user_id = c.id AND b.status BETWEEN 1 AND 3)) AS booked,
                           (SELECT count(*) FROM cohort c WHERE EXISTS (SELECT 1 FROM payments p JOIN bookings b ON b.id = p.booking_id WHERE b.user_id = c.id AND p.kind <> 'tip' AND p.status IN ('paid','partially_refunded','refunded'))) AS paid,
                           (SELECT count(*) FROM cohort c WHERE (SELECT count(*) FROM bookings b WHERE b.user_id = c.id AND b.status = 3) >= 2) AS repeat_buyers""", days)
                .query((rs, n) -> Json.obj("installs", rs.getLong(1), "signed_up", rs.getLong(2), "quoted", rs.getLong(3), "booked", rs.getLong(4),
                        "paid", rs.getLong(5), "repeat_buyers", rs.getLong(6))).single();
        return Http.json(200, row);
    }

    /** Weekly signup cohorts (phone-order guests have not signed up yet). Raw counts; the console divides by size. */
    @GetMapping("/v1/admin/analytics/cohorts")
    public ResponseEntity<byte[]> cohorts(HttpServletRequest req) {
        guard.staff(req);
        window(req, "days", DEFAULT_DAYS);
        int weeks = Math.clamp(window(req, "weeks", DEFAULT_WEEKS), 1, 52);
        List<Map<String, Object>> rows = Sql.on(db, """
                WITH c AS (
                           SELECT id, date_trunc('week', created_at) AS cw FROM users
                           WHERE deleted_at IS NULL AND NOT guest AND created_at >= date_trunc('week', now()) - make_interval(weeks => $1)
                         )
                         SELECT cw AS week, count(*) AS size,
                           count(*) FILTER (WHERE EXISTS (SELECT 1 FROM bookings b WHERE b.user_id = c.id AND b.status BETWEEN 1 AND 3
                             AND b.created_at >= c.cw + make_interval(weeks => 1) AND b.created_at < c.cw + make_interval(weeks => 2))) AS w1,
                           count(*) FILTER (WHERE EXISTS (SELECT 1 FROM bookings b WHERE b.user_id = c.id AND b.status BETWEEN 1 AND 3
                             AND b.created_at >= c.cw + make_interval(weeks => 2) AND b.created_at < c.cw + make_interval(weeks => 3))) AS w2,
                           count(*) FILTER (WHERE EXISTS (SELECT 1 FROM bookings b WHERE b.user_id = c.id AND b.status BETWEEN 1 AND 3
                             AND b.created_at >= c.cw + make_interval(weeks => 3) AND b.created_at < c.cw + make_interval(weeks => 4))) AS w3,
                           count(*) FILTER (WHERE EXISTS (SELECT 1 FROM bookings b WHERE b.user_id = c.id AND b.status BETWEEN 1 AND 3
                             AND b.created_at >= c.cw + make_interval(weeks => 4) AND b.created_at < c.cw + make_interval(weeks => 5))) AS w4
                         FROM c GROUP BY cw ORDER BY cw""", weeks)
                .query((rs, n) -> Json.obj("week", rs.getObject(1, OffsetDateTime.class).toInstant().toString(), "size", rs.getLong(2),
                        "w1", rs.getLong(3), "w2", rs.getLong(4), "w3", rs.getLong(5), "w4", rs.getLong(6))).list();
        return Http.json(200, rows);
    }
}
