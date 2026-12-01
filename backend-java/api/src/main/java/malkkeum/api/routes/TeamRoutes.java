package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Capabilities;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Team app reads for DODA crews (feature.team_app, off by default): a team leader sees the jobs assigned to the crew,
 * with the customer's name, phone and full address only from 18:00 KST the day before the visit until two hours after
 * the job is done, and the door code only on the visit day (audited, never in a list). A worker sees their own record.
 * The store-review demo crew (pros.demo) sees demo bookings only.
 */
@RestController
public class TeamRoutes {
    static final long MAX_RANGE_DAYS = 62;
    /** The customer's details open at 18:00 KST the evening before the visit. */
    static final int OPEN_HOUR_KST = 18;
    /** ... and close this long after the job is done. */
    static final Duration CLOSE_AFTER_DONE = Duration.ofHours(2);
    /** A job nobody marked done still closes at the end of the day after the visit, so the details never stay open. */
    static final int CLOSE_DAYS_UNDONE = 2;
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final List<String> ALWAYS = List.of("id", "number", "service_code", "unit_index", "unit_counts", "district_code", "visit_date",
            "start_hour", "minutes", "status", "balance_paid", "checked_in_at", "checked_out_at", "completed_at");

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;

    public TeamRoutes(JdbcClient db, Config cfg, Guard guard) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
    }

    /** Whether a leader sees the customer's details now: not cancelled, from D-1 18:00 KST until done + 2 h (or D+1 ends). */
    static boolean customerOpen(LocalDate visit, short status, Instant completedAt, Instant now) {
        if (status < 0) return false;
        if (now.isBefore(visit.minusDays(1).atTime(OPEN_HOUR_KST, 0).toInstant(KST))) return false;
        if (completedAt != null) return now.isBefore(completedAt.plus(CLOSE_AFTER_DONE));
        if (!now.isBefore(visit.plusDays(CLOSE_DAYS_UNDONE).atStartOfDay().toInstant(KST))) return false;
        return status != BookingStatus.COMPLETED.asI16(); // completed without a time: long done
    }

    /** The leader's view of one job: the job always, the customer only while open, the payment as status only. */
    Map<String, Object> leaderView(BookingRow b, String[] customer, Instant now) {
        Map<String, Object> j = b.json();
        Map<String, Object> view = Json.obj();
        for (String k : ALWAYS) view.put(k, j.get(k));
        view.put("entry_code_set", b.entryCodeSet());
        boolean open = customerOpen(b.visitDate(), b.status(), b.completedAt(), now);
        view.put("customer_open", open);
        String name = customer[0] == null ? "" : customer[0];
        view.put("customer_name", open ? name : Auth.maskName(name));
        view.put("customer_phone", open ? customer[1] : null);
        view.put("address", open ? b.address() : null);
        view.put("visit_notes", open ? b.visitNotes() : null);
        view.put("household", open ? b.household() : null);
        return view;
    }

    /** The team columns of a job: field progress, the edit version a memo change must name, and the crew's memo. */
    static final String TEAM_COLS = "b.progress, b.version, b.team_memo";

    static Map<String, Object> teamState(java.sql.ResultSet rs) throws java.sql.SQLException {
        return Json.obj("progress", rs.getString("progress"), "version", (long) rs.getInt("version"), "team_memo", rs.getString("team_memo"));
    }

    /** The leader's view with the team columns; one query, used by the job detail and the sync. */
    Optional<Map<String, Object>> view(UUID id, Instant now) {
        return Sql.on(db, "SELECT " + BookingRow.BOOKING_COLS + ", u.name AS customer_name, u.phone AS customer_phone, " + TEAM_COLS
                        + " FROM bookings b LEFT JOIN users u ON u.id = b.user_id WHERE b.id = $1", id)
                .query((rs, n) -> row(rs, n, now)).optional();
    }

    Map<String, Object> row(java.sql.ResultSet rs, int n, Instant now) throws java.sql.SQLException {
        Map<String, Object> v = leaderView(BookingRow.map(rs, n), new String[] {rs.getString("customer_name"), rs.getString("customer_phone")}, now);
        v.putAll(teamState(rs));
        v.put("pro_id", rs.getObject("pro_id", UUID.class));
        return v;
    }

    /** The team app is off until the developer switches feature.team_app on. */
    private void enabled() {
        if (!Features.on(db, Features.TEAM_APP)) throw ApiError.notFound();
    }

    /** The view as the leader gets it: the owner id was only for the ownership check. */
    static Map<String, Object> withoutPro(Map<String, Object> v) {
        v.remove("pro_id");
        return v;
    }

    /** The leader's own job, or 404: other crews' jobs are invisible, not forbidden. */
    private BookingRow ownJob(UUID leader, UUID id) {
        BookingRow b = BookingRow.find(db, id).orElseThrow(ApiError::notFound);
        if (!leader.equals(b.proId()) || !sameScope(db, id, leader)) throw ApiError.notFound();
        return b;
    }

    /** Demo scope (M3.1): the store-review demo crew sees only demo bookings, a real crew never sees one. */
    static boolean sameScope(JdbcClient db, UUID booking, UUID leader) {
        return Sql.on(db, "SELECT b.demo = p.demo FROM bookings b, pros p WHERE b.id = $1 AND p.id = $2", booking, leader).query(Boolean.class).optional().orElse(false);
    }

    @GetMapping("/v1/team/jobs")
    public ResponseEntity<byte[]> jobs(HttpServletRequest req) {
        Auth.Caller a = guard.teamLeader(req);
        enabled();
        LocalDate[] r = PartnerJobsRoutes.range(Query.parse(req.getQueryString()));
        if (ChronoUnit.DAYS.between(r[0], r[1]) > MAX_RANGE_DAYS) throw ApiError.badRequest("range_too_large");
        Instant now = Instant.now();
        List<Map<String, Object>> out = Sql.on(db, "SELECT " + BookingRow.BOOKING_COLS + ", u.name AS customer_name, u.phone AS customer_phone, " + TEAM_COLS
                        + " FROM bookings b LEFT JOIN users u ON u.id = b.user_id WHERE b.pro_id = $1 AND b.visit_date BETWEEN $2 AND $3"
                        + " AND b.demo = (SELECT demo FROM pros WHERE id = $1) ORDER BY b.visit_date, b.start_hour",
                        a.id(), r[0], r[1])
                .query((rs, n) -> withoutPro(row(rs, n, now))).list();
        return Http.json(200, out);
    }

    @GetMapping("/v1/team/jobs/{id}")
    public ResponseEntity<byte[]> job(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.teamLeader(req);
        enabled();
        UUID id = AuthRoutes.pathUuid(idText);
        Map<String, Object> v = view(id, Instant.now()).orElseThrow(ApiError::notFound);
        if (!a.id().equals(v.get("pro_id")) || !sameScope(db, id, a.id())) throw ApiError.notFound();
        return Http.json(200, withoutPro(v));
    }

    /** The door code on the visit day only, audited; never part of a job view, so the app never caches it. */
    @GetMapping("/v1/team/jobs/{id}/entry-code")
    public ResponseEntity<byte[]> entryCode(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.teamLeader(req);
        enabled();
        UUID id = AuthRoutes.pathUuid(idText);
        BookingRow b = ownJob(a.id(), id);
        if (b.status() < 0) throw ApiError.conflict("booking_closed");
        if (!Safety.revealAllowed(b.visitDate(), RustTime.todayKst())) throw ApiError.conflict("entry_code_not_today");
        Ops.piiReveal(db, "pro", a.id(), id.toString(), "entry_code", "visit_day");
        String enc = Sql.on(db, "SELECT access_code_enc FROM bookings WHERE id = $1", id).query((rs, n) -> Optional.ofNullable(rs.getString(1))).single().orElse(null);
        String code = enc == null ? null : Crypto.decrypt(cfg.dataKey(), Crypto.Aad.ACCESS_CODE, enc).orElse(null);
        return Http.json(200, Json.obj("entry_code", code));
    }

    /** The worker's own record: name, phone and status; the pool's other workers stay hidden. */
    @GetMapping("/v1/team/worker/me")
    public ResponseEntity<byte[]> worker(HttpServletRequest req) {
        Auth.Caller a = guard.worker(req);
        enabled();
        Map<String, Object> me = Sql.on(db, "SELECT name, phone, invite_status FROM team_members WHERE id = $1", a.id())
                .query((rs, n) -> Json.obj("id", a.id().toString(), "name", rs.getString(1), "phone", rs.getString(2), "approved", "active".equals(rs.getString(3))))
                .single();
        return Http.json(200, me);
    }

    /** What the caller may do, for clients to hide the rest; the server still checks every request. */
    @GetMapping("/v1/me/capabilities")
    public ResponseEntity<byte[]> capabilities(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        return Http.json(200, Capabilities.view(db, a));
    }
}
