package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.CrewJobs;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.dao.DuplicateKeyException;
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
 * The worker pool in the team app (M3.3, feature.team_app). A team leader sees and manages their own crew: the workers
 * given to them per day (with the worker's answer and day wage; the leader pays the crew), asks the office for workers
 * or proposes a named worker for a day, cancels an open ask and releases a worker from a coming day. A worker sees
 * their own days with the leader's contact, accepts or rejects a pending offer and marks days off.
 */
@RestController
public class CrewRoutes {
    static final int MAX_NOTE = 300;
    static final int MAX_REASON = 200;
    static final int MAX_HEADCOUNT = 20;

    private final JdbcClient db;
    private final Guard guard;
    private final Notify notify;
    private final CrewJobs jobs;

    public CrewRoutes(JdbcClient db, Guard guard, Notify notify, CrewJobs jobs) {
        this.db = db;
        this.guard = guard;
        this.notify = notify;
        this.jobs = jobs;
    }

    /** No {@code member_id}: any worker ({@code headcount} of them); with one, a proposal of that worker (headcount 1). */
    @JsonNaming(SnakeCaseStrategy.class)
    record Ask(@Req String date, UUID memberId, Integer headcount, String note) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record Reject(String reason) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record DayOff(@Req String date, @Req boolean off) {}

    private void enabled() {
        if (!Features.on(db, Features.TEAM_APP)) throw ApiError.notFound();
    }

    private static LocalDate date(String text) { return RustTime.parseNaiveDate(text).orElseThrow(Body::invalid); }

    private static LocalDate[] range(HttpServletRequest req) {
        LocalDate[] r = PartnerJobsRoutes.range(Query.parse(req.getQueryString()));
        if (r[1].isBefore(r[0]) || ChronoUnit.DAYS.between(r[0], r[1]) > TeamRoutes.MAX_RANGE_DAYS) throw ApiError.badRequest("range_too_large");
        return r;
    }

    /** Trimmed text, null when blank; 400 {@code code} past {@code max} characters. */
    static String text(String raw, int max, String code) {
        if (raw == null || raw.isBlank()) return null;
        String t = raw.strip();
        if (t.codePointCount(0, t.length()) > max) throw ApiError.badRequest(code);
        return t;
    }

    /** Workers asked for: 1 by default, exactly 1 for a proposal, at most {@link #MAX_HEADCOUNT}. */
    static int headcount(Integer asked, boolean proposal) {
        int n = asked == null ? 1 : asked;
        if (n < 1 || n > MAX_HEADCOUNT || (proposal && n != 1)) throw ApiError.badRequest("headcount");
        return n;
    }

    private static String str(Object o) { return o == null ? null : o.toString(); }

    /** The store-review demo crew (pros.demo, M3.1) never sees the real pool or asks the office for workers. */
    private boolean demo(UUID leader) {
        return Sql.on(db, "SELECT demo FROM pros WHERE id = $1", leader).query(Boolean.class).optional().orElse(false);
    }

    // ---- team leader ----

    /**
     * {@code ?from&to}: the leader's crew days and asks to the office. A worker's phone shows only from yesterday on, and
     * not for a worker who rejected the day or was taken out of the pool.
     */
    @GetMapping("/v1/team/crew")
    public ResponseEntity<byte[]> crew(HttpServletRequest req) {
        Auth.Caller a = guard.teamLeader(req);
        enabled();
        LocalDate[] r = range(req);
        List<Object> days = Sql.on(db, """
                SELECT c.id, c.work_date, c.member_id, m.name,
                       CASE WHEN c.status <> 'rejected' AND m.invite_status <> 'removed' AND c.work_date >= $4 THEN m.phone END,
                       c.status, c.reject_reason, c.wage
                  FROM crew_days c JOIN team_members m ON m.id = c.member_id
                 WHERE c.pro_id = $1 AND c.work_date BETWEEN $2 AND $3 ORDER BY c.work_date, m.name, c.id""", a.id(), r[0], r[1], RustTime.todayKst().minusDays(1))
                .query((rs, n) -> {
                    String status = rs.getString(6);
                    return (Object) Json.obj("id", rs.getLong(1), "date", rs.getObject(2, LocalDate.class).toString(), "member_id", str(rs.getObject(3)),
                            "name", rs.getString(4), "phone", rs.getString(5), "status", status,
                            "reject_reason", rs.getString(7), "wage", rs.getObject(8) == null ? null : rs.getLong(8));
                }).list();
        List<Object> asks = Sql.on(db, """
                SELECT q.id, q.work_date, q.member_id, m.name, q.headcount, q.note, q.status
                  FROM crew_requests q LEFT JOIN team_members m ON m.id = q.member_id
                 WHERE q.pro_id = $1 AND q.work_date BETWEEN $2 AND $3 ORDER BY q.work_date, q.id""", a.id(), r[0], r[1])
                .query((rs, n) -> (Object) Json.obj("id", rs.getLong(1), "date", rs.getObject(2, LocalDate.class).toString(), "member_id", str(rs.getObject(3)),
                        "name", rs.getString(4), "headcount", (long) rs.getShort(5), "note", rs.getString(6), "status", rs.getString(7))).list();
        return Http.json(200, Json.obj("days", days, "requests", asks));
    }

    /** {@code ?date}: pool workers free that day (no day off, not given to a leader), names only, to propose one. */
    @GetMapping("/v1/team/crew/available")
    public ResponseEntity<byte[]> available(HttpServletRequest req) {
        Auth.Caller a = guard.teamLeader(req);
        enabled();
        LocalDate day = RustTime.parseNaiveDate(Query.parse(req.getQueryString()).req("date")).orElseThrow(Query::bad);
        if (demo(a.id())) return Http.json(200, Json.obj("date", day.toString(), "workers", List.of()));
        List<Object> out = Sql.on(db, """
                SELECT m.id, m.name FROM team_members m JOIN pros p ON p.id = m.pro_id AND p.kind = 'pool'
                 WHERE m.invite_status = 'active'
                   AND NOT EXISTS (SELECT 1 FROM crew_days_off o WHERE o.member_id = m.id AND o.day = $1)
                   AND NOT EXISTS (SELECT 1 FROM crew_days c WHERE c.member_id = m.id AND c.work_date = $1 AND c.status <> 'rejected')
                 ORDER BY m.name, m.id""", day)
                .query((rs, n) -> (Object) Json.obj("id", str(rs.getObject(1)), "name", rs.getString(2))).list();
        return Http.json(200, Json.obj("date", day.toString(), "workers", out));
    }

    /** Asks the office for workers on a day from today on, or proposes one worker; the office approves or declines. */
    @PostMapping("/v1/team/crew/requests")
    public ResponseEntity<byte[]> ask(HttpServletRequest req) {
        Auth.Caller a = guard.teamLeader(req);
        enabled();
        Ask body = StaffRoutes.strict(req, Ask.class);
        if (demo(a.id())) throw ApiError.forbidden();
        LocalDate day = date(body.date());
        if (day.isBefore(RustTime.todayKst())) throw ApiError.conflict("day_past");
        UUID member = body.memberId();
        int count = headcount(body.headcount(), member != null);
        String note = text(body.note(), MAX_NOTE, "note_too_long");
        if (member != null) {
            if (!CrewDays.activeWorker(db, member)) throw ApiError.badRequest("worker_unknown");
            if (CrewDays.dayOff(db, member, day)) throw ApiError.conflict("worker_day_off");
            if (CrewDays.takenBy(db, member, day) != null) throw ApiError.conflict("worker_taken");
        }
        long id;
        try {
            id = Sql.on(db, "INSERT INTO crew_requests (pro_id, work_date, member_id, headcount, note) VALUES ($1, $2, $3, $4, $5) RETURNING id",
                    a.id(), day, member, (short) count, note).query(Long.class).single();
        } catch (DuplicateKeyException e) {
            throw ApiError.conflict("request_exists");
        }
        Ops.audit(db, "pro", a.id(), "crew_request.create", Long.toString(id), Json.obj("date", day.toString(), "member", str(member), "headcount", (long) count));
        notify.send(Recipient.STAFF, "crew.request.changed", Json.obj("id", id, "date", day.toString()));
        return Http.json(201, Json.obj("id", id, "status", "open"));
    }

    /** Withdraws the leader's own open ask: 404 for another leader's, 409 request_closed once the office answered. */
    @PostMapping("/v1/team/crew/requests/{id}/cancel")
    public ResponseEntity<byte[]> cancel(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.teamLeader(req);
        enabled();
        long id = WorkerRoutes.pathLong(idText);
        String status = Sql.on(db, "SELECT status FROM crew_requests WHERE id = $1 AND pro_id = $2", id, a.id()).query(String.class).optional()
                .orElseThrow(ApiError::notFound);
        int n = Sql.on(db, "UPDATE crew_requests SET status = 'cancelled', decided_at = now() WHERE id = $1 AND status = 'open'", id).update();
        if (n == 0 || !"open".equals(status)) throw ApiError.conflict("request_closed");
        Ops.audit(db, "pro", a.id(), "crew_request.cancel", Long.toString(id), Json.obj());
        notify.send(Recipient.STAFF, "crew.request.changed", Json.obj("id", id));
        return Http.json(200, Json.obj("id", id, "status", "cancelled"));
    }

    /** Releases a worker from one of the leader's days from today on; the worker and the office hear about it. */
    @DeleteMapping("/v1/team/crew/days/{id}")
    public ResponseEntity<byte[]> release(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.teamLeader(req);
        enabled();
        long id = WorkerRoutes.pathLong(idText);
        Object[] row = Sql.on(db, "SELECT member_id, work_date FROM crew_days WHERE id = $1 AND pro_id = $2", id, a.id())
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class)}).optional().orElseThrow(ApiError::notFound);
        LocalDate day = (LocalDate) row[1];
        if (day.isBefore(RustTime.todayKst())) throw ApiError.conflict("day_past");
        if (Sql.on(db, "DELETE FROM crew_days WHERE id = $1 AND pro_id = $2", id, a.id()).update() == 0) throw ApiError.notFound();
        Ops.audit(db, "pro", a.id(), "crew_day.release", row[0].toString(), Json.obj("date", day.toString()));
        notify.send(Recipient.member((UUID) row[0]), "crew.day.cancelled", Json.obj("date", day.toString()));
        notify.send(Recipient.STAFF, "assign.changed", Json.obj("date", day.toString()));
        return Http.json(200, Json.obj("id", id, "released", true));
    }

    // ---- worker ----

    /** {@code ?from&to}: the worker's days with the leader's name and phone, and the days marked off. */
    @GetMapping("/v1/team/worker/days")
    public ResponseEntity<byte[]> days(HttpServletRequest req) {
        Auth.Caller a = guard.worker(req);
        enabled();
        LocalDate[] r = range(req);
        List<Object> days = Sql.on(db, """
                SELECT c.id, c.work_date, p.name, p.team_name, p.phone, c.status, c.reject_reason, c.wage
                  FROM crew_days c JOIN pros p ON p.id = c.pro_id
                 WHERE c.member_id = $1 AND c.work_date BETWEEN $2 AND $3 ORDER BY c.work_date""", a.id(), r[0], r[1])
                .query((rs, n) -> (Object) Json.obj("id", rs.getLong(1), "date", rs.getObject(2, LocalDate.class).toString(), "leader_name", rs.getString(3),
                        "team_name", rs.getString(4), "leader_phone", rs.getString(5), "status", rs.getString(6), "reject_reason", rs.getString(7),
                        "wage", rs.getObject(8) == null ? null : rs.getLong(8))).list();
        List<String> off = Sql.on(db, "SELECT day FROM crew_days_off WHERE member_id = $1 AND day BETWEEN $2 AND $3 ORDER BY day", a.id(), r[0], r[1])
                .query((rs, n) -> rs.getObject(1, LocalDate.class).toString()).list();
        return Http.json(200, Json.obj("days", days, "days_off", off));
    }

    @PostMapping("/v1/team/worker/days/{id}/accept")
    public ResponseEntity<byte[]> accept(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.worker(req);
        enabled();
        return decide(a, WorkerRoutes.pathLong(idText), "accepted", null);
    }

    @PostMapping("/v1/team/worker/days/{id}/reject")
    public ResponseEntity<byte[]> reject(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.worker(req);
        enabled();
        long id = WorkerRoutes.pathLong(idText);
        Reject body = req.getContentLengthLong() > 0 ? StaffRoutes.strict(req, Reject.class) : new Reject(null);
        return decide(a, id, "rejected", text(body.reason(), MAX_REASON, "reason_too_long"));
    }

    /**
     * Answers a pending offer of the worker's own, for today or later: 404 for another worker's day, 409 day_past for an
     * earlier one, 409 day_decided once answered (or auto-accepted: past 23:00 the auto-accept runs first, whether or not
     * the 5-minute job got there). The leader gets a push for a rejection.
     */
    private ResponseEntity<byte[]> decide(Auth.Caller a, long id, String status, String reason) {
        jobs.autoAccept(Instant.now());
        Object[] row = Sql.on(db, "UPDATE crew_days SET status = $3, reject_reason = $4, decided_at = now(), updated_at = now()"
                        + " WHERE id = $1 AND member_id = $2 AND status = 'pending' AND work_date >= $5"
                        + " AND NOT (now() >= " + CrewDays.deadlineSql("work_date") + " AND offered_at < " + CrewDays.deadlineSql("work_date") + ")"
                        + " RETURNING pro_id, work_date",
                id, a.id(), status, reason, RustTime.todayKst())
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class)}).optional().orElse(null);
        if (row == null) {
            Object[] cur = Sql.on(db, "SELECT status, work_date FROM crew_days WHERE id = $1 AND member_id = $2", id, a.id())
                    .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, LocalDate.class)}).optional().orElseThrow(ApiError::notFound);
            // A pending day of today or later missed only the 23:00 cut, in the instant before the auto-accept ran.
            throw ApiError.conflict("pending".equals(cur[0]) && ((LocalDate) cur[1]).isBefore(RustTime.todayKst()) ? "day_past" : "day_decided");
        }
        UUID leader = (UUID) row[0];
        LocalDate day = (LocalDate) row[1];
        Ops.audit(db, "member", a.id(), "crew_day." + (status.equals("accepted") ? "accept" : "reject"), Long.toString(id), Json.obj("date", day.toString()));
        Map<String, Object> data = Json.obj("id", id, "date", day.toString(), "member_id", a.id().toString(), "status", status);
        if (status.equals("rejected")) {
            String name = Sql.on(db, "SELECT name FROM team_members WHERE id = $1", a.id()).query(String.class).single();
            notify.notify(Recipient.pro(leader), "crew.day.decided", "근무 거절", name + "님이 " + day + " 근무를 거절했어요.", data);
        } else {
            notify.send(Recipient.pro(leader), "crew.day.decided", data);
        }
        notify.send(Recipient.STAFF, "assign.changed", Json.obj("date", day.toString()));
        return Http.json(200, Json.obj("id", id, "status", status));
    }

    /**
     * Marks a day from tomorrow on off (or back on), at most {@link TeamRoutes#MAX_RANGE_DAYS} ahead (400 day_too_far);
     * 409 day_offered while a day with a leader stands that date.
     */
    @PutMapping("/v1/team/worker/days-off")
    public ResponseEntity<byte[]> dayOff(HttpServletRequest req) {
        Auth.Caller a = guard.worker(req);
        enabled();
        DayOff body = StaffRoutes.strict(req, DayOff.class);
        LocalDate day = date(body.date());
        if (!day.isAfter(RustTime.todayKst())) throw ApiError.conflict("day_too_soon");
        if (day.isAfter(RustTime.todayKst().plusDays(TeamRoutes.MAX_RANGE_DAYS))) throw ApiError.badRequest("day_too_far");
        if (body.off()) {
            if (CrewDays.takenBy(db, a.id(), day) != null) throw ApiError.conflict("day_offered");
            Sql.on(db, "INSERT INTO crew_days_off (member_id, day) VALUES ($1, $2) ON CONFLICT DO NOTHING", a.id(), day).update();
        } else {
            Sql.on(db, "DELETE FROM crew_days_off WHERE member_id = $1 AND day = $2", a.id(), day).update();
        }
        notify.send(Recipient.STAFF, "assign.changed", Json.obj("date", day.toString()));
        return Http.json(200, Json.obj("date", day.toString(), "off", body.off()));
    }
}
