package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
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
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Refunds that wait for an admin (migration 9010). A consultant's cancel refunds nothing and leaves one pending request; an admin other than the requester approves it with a password step-up (the refund then
 * runs as the console cancel's would) or rejects it, also with a step-up. Java only: the Rust reference has no such routes.
 *
 * <p>Manual refunds (M2.4, switch {@code feature.office_money}): a booking paid offline has no Toss payment to cancel,
 * so an admin types the customer's bank account (the holder must be the name on the deposit) and the amount; a second
 * admin approves it, and the office then transfers the money by hand to the account the approver reveals. Requester and
 * approver are always two people.
 */
@RestController
public class RefundRequestRoutes {
    private static final int LIST_LIMIT = 100;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Bookings bookings;
    private final Notify notify;
    private final Owner owner;

    public RefundRequestRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Bookings bookings, Notify notify, Owner owner) {
        this.owner = owner;
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.bookings = bookings;
        this.notify = notify;
    }

    /**
     * One pending request for what is still paid on the booking (all of it when {@code amount} is null, else at most
     * {@code amount}). Null when nothing is left to refund or 0 was asked. Call inside the cancel's transaction.
     */
    static UUID queue(JdbcClient db, UUID booking, Long amount, UUID by) {
        long owed = Sql.on(db, """
                SELECT COALESCE(SUM(amount - refunded_amount), 0)::bigint FROM payments
                 WHERE booking_id = $1 AND status IN ('paid', 'partially_refunded') AND kind <> 'tip'""", booking).query(Long.class).single();
        if (owed <= 0 || (amount != null && amount == 0)) return null;
        return Sql.on(db, """
                INSERT INTO refund_requests (booking_id, amount, requested_by) VALUES ($1, $2, $3)
                ON CONFLICT (booking_id) WHERE state = 'pending' DO NOTHING RETURNING id""", booking, amount, by)
                .query(UUID.class).optional().orElse(null);
    }

    private static final String COLS = """
            r.id, r.booking_id, b.number, r.amount, r.state, r.requested_by, s.name, r.approved_by, r.refunded, r.created_at, r.decided_at,
                   (r.bank_enc IS NOT NULL) AS manual, r.transferred_at
              FROM refund_requests r JOIN bookings b ON b.id = r.booking_id LEFT JOIN staff s ON s.id = r.requested_by""";

    private static Map<String, Object> row(java.sql.ResultSet rs) throws java.sql.SQLException {
        OffsetDateTime decided = rs.getObject(11, OffsetDateTime.class);
        OffsetDateTime transferred = rs.getObject(13, OffsetDateTime.class);
        return Json.obj("id", rs.getObject(1, UUID.class).toString(), "booking_id", rs.getObject(2, UUID.class).toString(),
                "booking_number", rs.getString(3), "amount", rs.getObject(4) == null ? null : rs.getLong(4), "state", rs.getString(5),
                "requested_by", rs.getObject(6, UUID.class).toString(), "requested_by_name", rs.getString(7),
                "approved_by", rs.getObject(8) == null ? null : rs.getObject(8, UUID.class).toString(),
                "refunded", rs.getObject(9) == null ? null : rs.getLong(9),
                "created_at", rs.getObject(10, OffsetDateTime.class).toInstant().toString(),
                "decided_at", decided == null ? null : decided.toInstant().toString(), "manual", rs.getBoolean(12),
                "transferred_at", transferred == null ? null : transferred.toInstant().toString());
    }

    private Map<String, Object> load(UUID id) {
        return Sql.on(db, "SELECT " + COLS + " WHERE r.id = $1", id).query((rs, n) -> row(rs)).optional().orElseThrow(ApiError::notFound);
    }

    /** {@code ?booking_id=} narrows to one booking; {@code ?state=} to one state. Pending first, newest first. */
    @GetMapping("/v1/admin/refund-requests")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        Query q = Query.parse(req.getQueryString());
        UUID booking = q.opt("booking_id").map(AuthRoutes::pathUuid).orElse(null);
        String state = q.opt("state").orElse(null);
        if (state != null && !List.of("pending", "approved", "rejected").contains(state)) throw ApiError.badRequest("invalid_state");
        List<Object> rows = Sql.on(db, "SELECT " + COLS + " " + """
                 WHERE ($1::uuid IS NULL OR r.booking_id = $1) AND ($2::text IS NULL OR r.state = $2)
                 ORDER BY (r.state = 'pending') DESC, r.created_at DESC LIMIT $3""", booking, state, LIST_LIMIT)
                .query((rs, n) -> (Object) row(rs)).list();
        return Http.json(200, Json.obj("items", rows));
    }

    private record Claim(UUID booking, Long amount) {}

    /** The pending request, for an admin who did not ask for it (403), else 409 refund_request_closed. */
    private void requireOpen(UUID id, Auth.Caller a) {
        Map<String, Object> r = load(id);
        if (!"pending".equals(r.get("state"))) throw ApiError.conflict("refund_request_closed");
        if (a.id().toString().equals(r.get("requested_by"))) throw ApiError.forbidden();
    }

    /**
     * Refunds through the gateway. The row is claimed (approved) before money moves, so a second approval stops at 409.
     * Only a settlement already at Toss (refused before any money moved) puts it back to pending; any other failure
     * leaves it approved with {@code refunded} NULL and a {@code refund_request.failed} row, so nobody retries the money blindly.
     */
    @PostMapping("/v1/admin/refund-requests/{id}/approve")
    public ResponseEntity<byte[]> approve(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        // Money moves on the role stored now, not the token claim, and only after the password again.
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        requireOpen(id, a);
        if (Boolean.TRUE.equals(load(id).get("manual"))) return approveManual(id, a);
        Claim c = Sql.on(db, """
                UPDATE refund_requests SET state = 'approved', approved_by = $2, decided_at = now()
                 WHERE id = $1 AND state = 'pending' RETURNING booking_id, amount""", id, a.id())
                .query((rs, n) -> new Claim(rs.getObject(1, UUID.class), rs.getObject(2) == null ? null : rs.getLong(2)))
                .optional().orElseThrow(() -> ApiError.conflict("refund_request_closed"));
        long refunded;
        try {
            refunded = bookings.refundAll(c.booking(), c.amount(), new BookingMoney.Actor("staff", a.id()));
        } catch (RuntimeException e) {
            boolean beforeMoney = e instanceof ApiError ae && ae.status() == 409 && "settlement_in_transfer".equals(ae.code());
            if (beforeMoney) {
                Sql.on(db, "UPDATE refund_requests SET state = 'pending', approved_by = NULL, decided_at = NULL WHERE id = $1 AND refunded IS NULL", id).update();
            }
            Ops.audit(db, "staff", a.id(), "refund_request.failed", id.toString(),
                    Json.obj("booking", c.booking().toString(), "released", beforeMoney, "error", e instanceof ApiError ae ? ae.code() : "internal"));
            throw e;
        }
        settle(id, c, refunded, a);
        BookingRow b = BookingRow.load(db, c.booking());
        notify.notify(Recipient.user(b.userId()), "booking.refunded", "환불됐어요", b.number(),
                Json.obj("booking_id", c.booking().toString(), "refunded", refunded));
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", c.booking().toString()));
        return Http.json(200, load(id));
    }

    /** {@code #[serde(deny_unknown_fields)]}: what to give back and where to. */
    @JsonNaming(SnakeCaseStrategy.class)
    record ManualRefund(@Req long amount, @Req String bank, @Req String accountNumber, @Req String holder) {}

    /** Names compare without spaces, so "홍 길동" on the form matches "홍길동" on the transfer. */
    static boolean sameHolder(String depositor, String holder) {
        return depositor != null && !depositor.isBlank() && depositor.replaceAll("\\s+", "").equals(holder.replaceAll("\\s+", ""));
    }

    /**
     * An admin asks for a manual refund on an offline-paid booking. The amount is at most what was paid less what
     * earlier manual refunds gave back; one open request per booking (409 refund_request_open).
     */
    @PostMapping("/v1/admin/bookings/{id}/manual-refund")
    public ResponseEntity<byte[]> requestManual(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID booking = AuthRoutes.pathUuid(idText);
        ManualRefund m = BookingRoutes.strictBody(req, ManualRefund.class);
        if (!Features.on(db, Features.OFFICE_MONEY)) throw ApiError.notFound();
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        PartnerRoutes.TypedAccount acct = PartnerRoutes.typedAccount(m.bank(), m.accountNumber(), m.holder());
        if (m.amount() <= 0) throw ApiError.badRequest("invalid_amount");
        UUID id = tx.execute(s -> {
            Object[] b = Sql.on(db, "SELECT payment_mode, depositor_name, paid_amount FROM bookings WHERE id = $1 FOR UPDATE", booking)
                    .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getLong(3)}).optional().orElseThrow(ApiError::notFound);
            if (!"offline".equals(b[0])) throw ApiError.conflict("not_offline_booking");
            if (!sameHolder((String) b[1], acct.holder())) throw ApiError.conflict("holder_mismatch");
            long given = Sql.on(db, "SELECT COALESCE(SUM(refunded), 0)::bigint FROM refund_requests WHERE booking_id = $1 AND bank_enc IS NOT NULL AND state = 'approved'",
                    booking).query(Long.class).single();
            if (m.amount() > (Long) b[2] - given) throw ApiError.conflict("refund_exceeds_paid");
            String sealed = Crypto.encrypt(cfg.dataKey(), Crypto.Aad.REFUND_ACCOUNT, SerdeJson.write(Json.obj("bank", acct.bank(), "account", acct.digits())));
            UUID made = Sql.on(db, """
                    INSERT INTO refund_requests (booking_id, amount, bank_enc, holder, requested_by) VALUES ($1, $2, $3, $4, $5)
                    ON CONFLICT (booking_id) WHERE state = 'pending' DO NOTHING RETURNING id""", booking, m.amount(), sealed, acct.holder(), a.id())
                    .query(UUID.class).optional().orElseThrow(() -> ApiError.conflict("refund_request_open"));
            Ops.audit(db, "staff", a.id(), "refund_request.manual", made.toString(), Json.obj("booking", booking.toString(), "amount", m.amount()));
            return made;
        });
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", booking.toString()));
        return Http.json(200, load(id));
    }

    /** The second admin's approval of a manual refund: no gateway call; the office transfers to the revealed account. */
    private ResponseEntity<byte[]> approveManual(UUID id, Auth.Caller a) {
        if (!Features.on(db, Features.OFFICE_MONEY)) throw ApiError.notFound();
        Object[] done = tx.execute(s -> {
            Object[] r = Sql.on(db, """
                    UPDATE refund_requests SET state = 'approved', approved_by = $2, decided_at = now(), refunded = amount
                     WHERE id = $1 AND state = 'pending' AND bank_enc IS NOT NULL AND requested_by <> $2 RETURNING booking_id, amount""", id, a.id())
                    .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2)}).optional()
                    .orElseThrow(() -> ApiError.conflict("refund_request_closed"));
            UUID booking = (UUID) r[0];
            BookingEvents.append(db, booking, "money", null, "manual_refund", "staff", a.id(), null, Json.obj("amount", r[1], "request", id.toString()));
            Ops.audit(db, "staff", a.id(), "refund_request.approve", id.toString(), Json.obj("booking", booking.toString(), "refunded", r[1], "manual", true));
            return r;
        });
        String number = Sql.on(db, "SELECT number FROM bookings WHERE id = $1", done[0]).query(String.class).single();
        owner.notifyAdmins(a.id(), "refund_request.manual", "예약 " + number + " 수동 환불 " + DepositRoutes.won((Long) done[1]) + "원이 승인됐어요");
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", done[0].toString()));
        return Http.json(200, load(id));
    }

    /**
     * The account to transfer an approved manual refund to. Admin with a step-up; every reveal is audited with the reveal
     * itself, and the answer is never cached.
     */
    @GetMapping("/v1/admin/refund-requests/{id}/account")
    public ResponseEntity<byte[]> revealAccount(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        if (!Features.on(db, Features.OFFICE_MONEY)) throw ApiError.notFound();
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        Map<String, Object> body = tx.execute(s -> {
            String[] r = Sql.on(db, "SELECT bank_enc, holder, state, (transferred_at IS NOT NULL)::text FROM refund_requests WHERE id = $1", id)
                    .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)}).optional().orElseThrow(ApiError::notFound);
            if (r[0] == null || r[0].equals(malkkeum.api.jobs.Retention.ERASED_ACCOUNT)) throw ApiError.notFound();
            if (!"approved".equals(r[2])) throw ApiError.conflict("refund_request_not_approved");
            if ("true".equals(r[3])) throw ApiError.conflict("refund_transferred");
            Object acct = SerdeJson.parse(Crypto.decrypt(cfg.dataKey(), Crypto.Aad.REFUND_ACCOUNT, r[0])
                    .orElseThrow(() -> ApiError.internal("cannot decrypt refund account", null)));
            Ops.audit(db, "staff", a.id(), "refund_request.reveal", id.toString(), Json.obj());
            Ops.piiReveal(db, "staff", a.id(), id.toString(), "refund_account", "manual_refund");
            return Json.obj("bank", Json.at(acct, "bank"), "account", Json.at(acct, "account"), "holder", r[1]);
        });
        return ResponseEntity.ok().header("cache-control", "no-store").contentType(MediaType.APPLICATION_JSON).body(SerdeJson.bytes(body));
    }

    /**
     * The office records that it sent an approved manual refund: admin with a step-up, once (409 refund_request_not_transferable
     * otherwise). The request then leaves the to-transfer list and its account is never revealed again.
     */
    @PostMapping("/v1/admin/refund-requests/{id}/transferred")
    public ResponseEntity<byte[]> transferred(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        if (!Features.on(db, Features.OFFICE_MONEY)) throw ApiError.notFound();
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        tx.executeWithoutResult(s -> {
            UUID booking = Sql.on(db, """
                    UPDATE refund_requests SET transferred_at = now(), transferred_by = $2
                     WHERE id = $1 AND state = 'approved' AND bank_enc IS NOT NULL AND transferred_at IS NULL RETURNING booking_id""", id, a.id())
                    .query(UUID.class).optional().orElseThrow(() -> ApiError.conflict("refund_request_not_transferable"));
            Ops.audit(db, "staff", a.id(), "refund_request.transferred", id.toString(), Json.obj("booking", booking.toString()));
        });
        return Http.json(200, load(id));
    }

    private static final int SETTLE_TRIES = 2;

    /**
     * The bookkeeping after the money moved: {@code refunded}, points and coupon back, the approve audit row. Tried twice;
     * a second failure raises the payment_stuck alert (the row stays approved with {@code refunded} NULL) and answers 500.
     */
    private void settle(UUID id, Claim c, long done, Auth.Caller a) {
        for (int attempt = 1; ; attempt++) {
            try {
                settleOnce(id, c, done, a);
                return;
            } catch (RuntimeException e) {
                if (attempt < SETTLE_TRIES) continue;
                Ops.record(db, "payment_stuck", "refund_request_bookkeeping");
                throw ApiError.internal("refund request " + id + " refunded " + done + " but its bookkeeping failed", e);
            }
        }
    }

    private void settleOnce(UUID id, Claim c, long done, Auth.Caller a) {
        tx.executeWithoutResult(s -> {
            Sql.on(db, "UPDATE refund_requests SET refunded = $2 WHERE id = $1", id, done).update();
            // As a cancel with this refund would have done: points back in proportion, the coupon back on a full refund.
            long[] pr = Sql.on(db, """
                    SELECT COALESCE(SUM(amount), 0)::bigint, COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1 AND kind <> 'tip'""",
                    c.booking()).query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
            PointsRoutes.reverseSpend(db, c.booking(), pr[1], pr[0]);
            if (c.amount() == null) Sql.on(db, "UPDATE coupons SET used_booking_id = NULL WHERE used_booking_id = $1", c.booking()).update();
            Ops.audit(db, "staff", a.id(), "refund_request.approve", id.toString(),
                    Json.obj("booking", c.booking().toString(), "requested", c.amount(), "refunded", done));
        });
    }

    /** The customer then gets no refund, so this too takes the password again. */
    @PostMapping("/v1/admin/refund-requests/{id}/reject")
    public ResponseEntity<byte[]> reject(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        requireOpen(id, a);
        Optional<UUID> booking = Sql.on(db, """
                UPDATE refund_requests SET state = 'rejected', approved_by = $2, decided_at = now() WHERE id = $1 AND state = 'pending' RETURNING booking_id""",
                id, a.id()).query(UUID.class).optional();
        if (booking.isEmpty()) throw ApiError.conflict("refund_request_closed");
        Ops.audit(db, "staff", a.id(), "refund_request.reject", id.toString(), Json.obj("booking", booking.get().toString()));
        return Http.json(200, load(id));
    }
}
