package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Crew stats (M3.5, feature.team_app, off by default: 404) over visit dates {@code ?from=&to=} (at most 62 days): a
 * team leader sees their own jobs, revenue, ratings and on-time arrivals; a pool worker their own days and pay; the
 * office the same per leader plus totals. Counted in Java from one row per job so the rules are unit tested. Java only.
 */
@RestController
public class TeamStatsRoutes {
    /** A check-in up to this long after the booked start still counts as on time. */
    static final Duration ON_TIME_GRACE = Duration.ofMinutes(10);
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final short CANCELLED = -1;
    private static final short PAID = 1;
    private static final short COMPLETED = 3;
    private static final String JOB_COLS = """
            b.pro_id, b.status, COALESCE(b.final_price, 0) + b.extra_amount, b.visit_date, b.start_hour, b.checked_in_at,
                   (SELECT r.rating FROM reviews r WHERE r.booking_id = b.id AND NOT r.hidden)""";

    private final JdbcClient db;
    private final Guard guard;

    public TeamStatsRoutes(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    /** One job as counted: status, money (final price plus 추가금), booked start, check-in and the visible rating. */
    record Job(short status, long amount, LocalDate visit, int startHour, Instant checkedIn, Integer rating) {}

    /** Whether the crew checked in by the booked start (KST) plus the grace. */
    static boolean onTime(LocalDate visit, int startHour, Instant checkedIn) {
        Instant start = visit.atTime(startHour, 0).toInstant(KST);
        return !checkedIn.isAfter(start.plus(ON_TIME_GRACE));
    }

    /** Running totals for one leader (or all). Cancelled jobs count only as cancelled. */
    static final class Tally {
        long assigned;
        long done;
        long cancelled;
        long revenue;
        long ratingSum;
        long ratingCount;
        long checkedIn;
        long onTime;

        Tally add(Job j) {
            if (j.status() == CANCELLED) {
                cancelled++;
                return this;
            }
            if (j.status() < PAID) return this;
            assigned++;
            if (j.status() == COMPLETED) {
                done++;
                revenue += j.amount();
            }
            if (j.rating() != null) {
                ratingSum += j.rating();
                ratingCount++;
            }
            if (j.checkedIn() != null) {
                checkedIn++;
                if (onTime(j.visit(), j.startHour(), j.checkedIn())) onTime++;
            }
            return this;
        }

        Map<String, Object> json() {
            Map<String, Object> m = Json.obj("jobs_assigned", assigned, "jobs_done", done, "jobs_cancelled", cancelled, "revenue", revenue,
                    "rating_count", ratingCount, "checked_in", checkedIn, "on_time", onTime);
            // One decimal for the rating, a 0..1 rate for arrivals; null while nothing to measure.
            m.put("rating_avg", ratingCount == 0 ? null : Math.round(ratingSum * 10.0 / ratingCount) / 10.0);
            m.put("on_time_rate", checkedIn == 0 ? null : Math.round(onTime * 1000.0 / checkedIn) / 1000.0);
            return m;
        }
    }

    private void enabled() {
        if (!Features.on(db, Features.TEAM_APP)) throw ApiError.notFound();
    }

    private static LocalDate[] range(HttpServletRequest req) {
        LocalDate[] r = PartnerJobsRoutes.range(Query.parse(req.getQueryString()));
        long days = ChronoUnit.DAYS.between(r[0], r[1]);
        if (days < 0 || days > TeamRoutes.MAX_RANGE_DAYS) throw ApiError.badRequest("range_too_large");
        return r;
    }

    private static Job job(ResultSet rs) throws SQLException {
        OffsetDateTime in = rs.getObject(6, OffsetDateTime.class);
        Object rating = rs.getObject(7);
        return new Job(rs.getShort(2), rs.getLong(3), rs.getObject(4, LocalDate.class), rs.getShort(5), in == null ? null : in.toInstant(),
                rating == null ? null : ((Number) rating).intValue());
    }

    private static Map<String, Object> withRange(LocalDate[] r, Map<String, Object> body) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", r[0].toString());
        out.put("to", r[1].toString());
        out.putAll(body);
        return out;
    }

    /** The leader's own crew: jobs, revenue of done jobs, visible ratings, on-time check-ins. */
    @GetMapping("/v1/team/stats")
    public ResponseEntity<byte[]> leader(HttpServletRequest req) {
        Auth.Caller a = guard.teamLeader(req);
        enabled();
        LocalDate[] r = range(req);
        Tally t = new Tally();
        // Demo scope (M3.1): the store-review demo crew counts demo bookings only, a real crew never one.
        Sql.on(db, "SELECT " + JOB_COLS + " FROM bookings b WHERE b.pro_id = $1 AND b.visit_date BETWEEN $2 AND $3 AND b.demo = (SELECT demo FROM pros WHERE id = $1)",
                        a.id(), r[0], r[1])
                .query((rs, n) -> t.add(job(rs))).list();
        return Http.json(200, withRange(r, t.json()));
    }

    /** The worker's own days (offered, accepted, rejected, still open) and the pay of accepted days up to today. */
    @GetMapping("/v1/team/worker/stats")
    public ResponseEntity<byte[]> worker(HttpServletRequest req) {
        Auth.Caller a = guard.worker(req);
        enabled();
        LocalDate[] r = range(req);
        Map<String, Object> m = Sql.on(db, """
                SELECT count(*),
                       count(*) FILTER (WHERE status IN ('accepted', 'auto_accepted')),
                       count(*) FILTER (WHERE status = 'rejected'),
                       count(*) FILTER (WHERE status = 'pending'),
                       count(*) FILTER (WHERE status IN ('accepted', 'auto_accepted') AND work_date <= $4),
                       COALESCE(sum(wage) FILTER (WHERE status IN ('accepted', 'auto_accepted') AND work_date <= $4), 0),
                       count(*) FILTER (WHERE status IN ('accepted', 'auto_accepted') AND work_date <= $4 AND wage IS NULL)
                  FROM crew_days WHERE member_id = $1 AND work_date BETWEEN $2 AND $3""", a.id(), r[0], r[1], RustTime.todayKst())
                .query((rs, n) -> Json.obj("days_offered", rs.getLong(1), "days_accepted", rs.getLong(2), "days_rejected", rs.getLong(3),
                        "days_pending", rs.getLong(4), "days_worked", rs.getLong(5), "pay", rs.getLong(6), "days_wage_unset", rs.getLong(7)))
                .single();
        return Http.json(200, withRange(r, m));
    }

    /** Office board: every live leader (and any leader with jobs in the range) with their numbers, and the totals; never the demo crew. */
    @GetMapping("/v1/admin/team-stats")
    public ResponseEntity<byte[]> office(HttpServletRequest req) {
        guard.staff(req);
        enabled();
        LocalDate[] r = range(req);
        Map<UUID, Tally> by = new LinkedHashMap<>();
        List<Object[]> leaders = Sql.on(db, """
                SELECT id, name, team_name FROM pros WHERE kind = 'crew' AND NOT demo
                   AND ((status = 'verified' AND deleted_at IS NULL) OR id IN (SELECT pro_id FROM bookings WHERE visit_date BETWEEN $1 AND $2 AND pro_id IS NOT NULL))
                 ORDER BY team_name NULLS LAST, name, id""", r[0], r[1])
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)}).list();
        for (Object[] l : leaders) by.put((UUID) l[0], new Tally());
        Tally total = new Tally();
        Sql.on(db, "SELECT " + JOB_COLS + " FROM bookings b JOIN pros p ON p.id = b.pro_id AND p.kind = 'crew' AND NOT p.demo"
                + " WHERE b.visit_date BETWEEN $1 AND $2 AND NOT b.demo", r[0], r[1])
                .query((rs, n) -> {
                    Job j = job(rs);
                    total.add(j);
                    // The leaders query includes every leader with a job in the range; a job assigned in between counts in the totals only.
                    Tally t = by.get(rs.getObject(1, UUID.class));
                    if (t != null) t.add(j);
                    return j;
                }).list();
        List<Object> rows = new ArrayList<>();
        for (Object[] l : leaders) {
            Map<String, Object> m = Json.obj("id", l[0].toString(), "name", l[1], "team_name", l[2]);
            m.putAll(by.get((UUID) l[0]).json());
            rows.add(m);
        }
        return Http.json(200, withRange(r, Json.obj("totals", total.json(), "leaders", rows)));
    }
}
