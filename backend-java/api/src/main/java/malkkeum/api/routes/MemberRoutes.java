package malkkeum.api.routes;

import malkkeum.api.realtime.Notify;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Team member (partner app login): assigned jobs only, with the full address once the owner approved them, completion
 * and on-site steps. Members never see payouts. rust: routes/member.rs.
 */
@RestController
public class MemberRoutes {
    static final long MAX_RANGE_DAYS = 62;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Notify notify;
    private final ChatRoutes chat;

    public MemberRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Notify notify, ChatRoutes chat) {
        this.chat = chat;
        this.notify = notify;
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
    }

    @PostMapping("/v1/member/jobs/{id}/check-in")
    public ResponseEntity<byte[]> checkIn(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.member(req);
        return SiteRoutes.checkInJob(db, notify, assigned(a.id(), AuthRoutes.pathUuid(idText)).booking());
    }

    @PostMapping("/v1/member/jobs/{id}/check-out")
    public ResponseEntity<byte[]> checkOut(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.member(req);
        return SiteRoutes.checkOutJob(db, notify, assigned(a.id(), AuthRoutes.pathUuid(idText)).booking());
    }

    @GetMapping("/v1/member/me")
    public ResponseEntity<byte[]> me(HttpServletRequest req) {
        Auth.Caller a = guard.member(req);
        String v = Sql.on(db, """
                SELECT jsonb_build_object('id', m.id, 'name', m.name, 'team_id', p.id, 'team_name', p.team_name, 'approved', m.invite_status = 'active')
                         FROM team_members m JOIN pros p ON p.id = m.pro_id WHERE m.id = $1 AND m.invite_status <> 'removed'""", a.id()).query(String.class).single();
        return Http.json(200, SerdeJson.parse(v));
    }

    /** Jobs assigned to this member in the date range. Same row shape as the owner's schedule. */
    @GetMapping("/v1/member/jobs")
    public ResponseEntity<byte[]> jobs(HttpServletRequest req) {
        Auth.Caller a = guard.member(req);
        LocalDate[] r = PartnerJobsRoutes.range(Query.parse(req.getQueryString()));
        if (ChronoUnit.DAYS.between(r[0], r[1]) > MAX_RANGE_DAYS) throw ApiError.badRequest("range_too_large");
        if (!approved(a.id())) return Http.json(200, List.of());
        return Http.json(200, Bookings.rows(Sql.on(db, "SELECT " + BookingRow.BOOKING_COLS
                + " FROM bookings b WHERE b.assignee_id = $1 AND b.visit_date BETWEEN $2 AND $3 ORDER BY b.visit_date, b.start_hour", a.id(), r[0], r[1])));
    }

    /** Only a member the platform owner approved sees addresses and works jobs; a removed or deleted member is not approved. */
    boolean approved(UUID member) {
        return Sql.on(db, "SELECT invite_status = 'active' FROM team_members WHERE id = $1", member).query(Boolean.class).optional().orElse(false);
    }

    record Assigned(BookingRow booking, String memo) {}

    /** The member's own job with its team memo, or 404: other jobs are invisible, not forbidden. */
    Assigned assigned(UUID member, UUID booking) {
        if (!approved(member)) throw ApiError.forbidden();
        BookingRow b = BookingRow.load(db, booking);
        Object[] row = Sql.on(db, "SELECT assignee_id, team_memo FROM bookings WHERE id = $1", booking)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).single();
        if (!member.equals(row[0])) throw ApiError.notFound();
        return new Assigned(b, (String) row[1]);
    }

    /** Committed view: address, notes and masked customer name. No payout fields. */
    @GetMapping("/v1/member/jobs/{id}")
    public ResponseEntity<byte[]> job(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.member(req);
        Assigned x = assigned(a.id(), AuthRoutes.pathUuid(idText));
        String raw = Sql.on(db, "SELECT name FROM users WHERE id = $1", x.booking().userId()).query(String.class).single();
        return Http.json(200, Json.obj("booking", x.booking().json(), "customer_name", Auth.maskName(raw), "team_memo", x.memo()));
    }

    /** The member's completion: the settlement goes to the owner and the response carries no payout. */
    @PostMapping("/v1/member/jobs/{id}/complete")
    public ResponseEntity<byte[]> complete(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.member(req);
        UUID id = AuthRoutes.pathUuid(idText);
        BookingCore.CompletionBody c = GrowthRoutes.body(req, BookingCore.CompletionBody.class);
        Assigned x = assigned(a.id(), id);
        if (x.booking().proId() == null) throw ApiError.notFound();
        BookingCore.completeJob(db, tx, cfg, x.booking(), x.booking().proId(), a.id(), c, notify, chat);
        return Http.json(200, Json.obj("ok", true));
    }
}
