package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Guard;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * On-site steps for a partner: check-in and check-out (times are staff-visible), and the door/entry code, revealed on the
 * visit day only. Every reveal is audited. rust: routes/site.rs.
 */
@RestController
public class SiteRoutes {
    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Notify notify;

    public SiteRoutes(JdbcClient db, Config cfg, Guard guard, Notify notify) {
        this.notify = notify;
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
    }

    /** The partner's own job that is still open (assigned, or completed), or 404 for anyone else's. */
    BookingRow ownActiveJob(UUID pro, UUID id) {
        BookingRow b = BookingRow.load(db, id);
        if (!pro.equals(b.proId())) throw ApiError.notFound();
        BookingStatus st = b.statusEnum();
        if (st != BookingStatus.TEAM_ASSIGNED && st != BookingStatus.COMPLETED) throw ApiError.conflict("booking_closed");
        return b;
    }

    /** Arrival and departure only on an assigned job, on its visit day (KST). */
    static void ensureOnSiteToday(BookingRow b) {
        if (b.statusEnum() != BookingStatus.TEAM_ASSIGNED) throw ApiError.conflict("booking_closed");
        if (!b.visitDate().equals(RustTime.todayKst())) throw ApiError.conflict("not_visit_day");
    }

    /** Stamps the arrival or departure of booking {@code id}, only while it is still {@code pro}'s and assigned. */
    static void stampVisit(JdbcClient db, UUID id, UUID pro, boolean arrival) {
        String column = arrival ? "checked_in_at" : "checked_out_at";
        String sql = "UPDATE bookings SET " + column + " = COALESCE(" + column + ", now()), updated_at = now() WHERE id = $1 AND pro_id = $2 AND status = $3";
        if (Sql.on(db, sql, id, pro, BookingStatus.TEAM_ASSIGNED.asI16()).update() == 0) throw ApiError.conflict("booking_changed");
    }

    /** Records the arrival. Shared by the owner and the team member; the caller has checked ownership. */
    static ResponseEntity<byte[]> checkInJob(JdbcClient db, Notify notify, BookingRow b) {
        ensureOnSiteToday(b);
        stampVisit(db, b.id(), Optional.ofNullable(b.proId()).orElseThrow(ApiError::notFound), true);
        Util.bestEffort("check-in: customer", () -> notify.notify(Recipient.user(b.userId()), "booking.arrival", "청소팀이 도착했어요", b.number(),
                Json.obj("booking_id", b.id().toString())));
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", b.id().toString()));
        notify.send(Recipient.user(b.userId()), "booking.updated", Json.obj("booking_id", b.id().toString()));
        return Http.json(200, Json.obj("ok", true, "booking_id", b.id().toString()));
    }

    /** Records the departure. Shared by the owner and the team member; the caller has checked ownership. */
    static ResponseEntity<byte[]> checkOutJob(JdbcClient db, Notify notify, BookingRow b) {
        ensureOnSiteToday(b);
        if (b.checkedInAt() == null) throw ApiError.conflict("not_checked_in");
        stampVisit(db, b.id(), Optional.ofNullable(b.proId()).orElseThrow(ApiError::notFound), false);
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", b.id().toString()));
        notify.send(Recipient.user(b.userId()), "booking.updated", Json.obj("booking_id", b.id().toString()));
        return Http.json(200, Json.obj("ok", true, "booking_id", b.id().toString()));
    }

    @PostMapping("/v1/partner/jobs/{id}/check-in")
    public ResponseEntity<byte[]> checkIn(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        return checkInJob(db, notify, ownActiveJob(a.id(), AuthRoutes.pathUuid(idText)));
    }

    @PostMapping("/v1/partner/jobs/{id}/check-out")
    public ResponseEntity<byte[]> checkOut(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        return checkOutJob(db, notify, ownActiveJob(a.id(), AuthRoutes.pathUuid(idText)));
    }

    /** Assigned partner only, and only on the visit day (KST) while the job is active. */
    @GetMapping("/v1/partner/jobs/{id}/entry-code")
    public ResponseEntity<byte[]> partnerEntryCode(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        BookingRow b = ownActiveJob(a.id(), id);
        if (!Safety.revealAllowed(b.visitDate(), RustTime.todayKst())) throw ApiError.conflict("entry_code_not_today");
        Ops.audit(db, "pro", a.id(), "entry_code.reveal", id.toString(), Json.obj());
        Ops.piiReveal(db, "pro", a.id(), id.toString(), "entry_code", "visit_day");
        String enc = Sql.on(db, "SELECT access_code_enc FROM bookings WHERE id = $1", id).query((rs, n) -> Optional.ofNullable(rs.getString(1))).single().orElse(null);
        String code = enc == null ? null : Crypto.decrypt(cfg.dataKey(), Crypto.Aad.ACCESS_CODE, enc).orElse(null);
        return Http.json(200, Json.obj("entry_code", code));
    }
}
