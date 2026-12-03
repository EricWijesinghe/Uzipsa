package malkkeum.api.routes;

import malkkeum.api.core.SerdeJson;
import java.util.List;
import java.util.ArrayList;
import java.time.OffsetDateTime;
import java.time.Instant;
import java.sql.SQLException;
import java.sql.ResultSet;
import java.sql.Array;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Features;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.BookingMoney.Actor;
import malkkeum.domain.DomainError;
import malkkeum.domain.booking.Booking;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.cancelpolicy.CancelPolicy;
import malkkeum.domain.points.Points;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** The cancel path shared by customers, staff and the system. rust: routes/bookings.rs (lock_status, refund_all, apply_cancel(_as), cancel_owned, days_before). */
@Component
public class Bookings {
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final TransactionTemplate own;
    private final Config cfg;
    private final Notify notify;
    private final ChatRoutes chat;
    private final BookingMoney money;
    private final WaitlistOffers waitlist;

    public Bookings(JdbcClient db, TransactionTemplate tx, Config cfg, Notify notify, BookingMoney money, WaitlistOffers waitlist, ChatRoutes chat) {
        this.chat = chat;
        this.db = db;
        this.tx = tx;
        this.own = new TransactionTemplate(tx.getTransactionManager());
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.cfg = cfg;
        this.notify = notify;
        this.money = money;
        this.waitlist = waitlist;
    }

    /**
     * Why the system cancels a booking: the chat line (code, params) the customer sees instead of booking_cancelled, and
     * {@code still}, an SQL condition on the booking row that must still hold under its lock.
     */
    public record SystemCancel(String code, Object params, String still) {}

    /** Locks the booking row until the transaction ends and returns its status as of now. */
    static short lockStatus(JdbcClient tx, UUID id) {
        return Sql.on(tx, "SELECT status FROM bookings WHERE id = $1 FOR UPDATE", id).query(Short.class).optional().orElseThrow(ApiError::notFound);
    }

    /** Whole KST calendar days from today to the visit; the policy's unit. */
    static long daysBefore(BookingRow b) { return ChronoUnit.DAYS.between(RustTime.todayKst(), b.visitDate()); }

    /** Refunds every paid payment on a booking (full or capped) under the booking lock. */
    public long refundAll(UUID booking, Long maxAmount, Actor actor) {
        return tx.execute(s -> {
            lockStatus(db, booking);
            PayoutRoutes.detachBooking(db, booking);
            return money.refundLocked(db, booking, maxAmount, actor);
        });
    }

    public void applyCancel(BookingRow b, Long refundCap, Actor actor) { applyCancelAs(b, refundCap, actor, null); }

    /**
     * One transaction holds the booking row lock from the status check through the refund to the status change. With
     * {@code why}, its condition is re-checked under the lock, so a request re-sent or paid since it was picked is left alone.
     */
    public void applyCancelAs(BookingRow b, Long refundCap, Actor actor, SystemCancel why) { applyCancelAs(b, refundCap, actor, why, () -> null); }

    /**
     * {@link #applyCancelAs(BookingRow, Long, Actor, SystemCancel)} that runs {@code inTx} last inside the cancel's
     * transaction and returns its answer, so a row the cancel owes (a refund request) commits with it or not at all.
     */
    public <T> T applyCancelAs(BookingRow b, Long refundCap, Actor actor, SystemCancel why, Supplier<T> inTx) {
        List<T> extra = new ArrayList<>(1);
        long refunded = tx.execute(s -> {
            if (lockStatus(db, b.id()) != b.status()) throw ApiError.conflict("booking_changed");
            if (why != null) {
                boolean still = Sql.on(db, "SELECT " + why.still() + " FROM bookings WHERE id = $1", b.id()).query(Boolean.class).single();
                if (!still) throw ApiError.conflict("booking_changed");
            }
            // Before any money moves: a settlement already at the provider cannot be pulled back.
            PayoutRoutes.detachBooking(db, b.id());
            // The intent commits on its own before the provider call, so a refund that lands just before a crash leaves a trace.
            own.executeWithoutResult(o -> Ops.audit(db, actor.role(), actor.id(), "booking.cancel_intent", b.id().toString(),
                    Json.obj("status", (long) b.status(), "refund_cap", refundCap)));
            money.refundLocked(db, b.id(), refundCap, actor);
            Sql.on(db, "UPDATE bookings SET status = " + BookingStatus.CANCELLED.asI16() + ", cancelled_at = now(), updated_at = now() WHERE id = $1", b.id()).update();
            if (refundCap == null || b.status() == BookingStatus.CONSULTATION.asI16()) {
                // Full refund, or nothing was paid yet: the coupon goes back to the customer.
                Sql.on(db, "UPDATE coupons SET used_booking_id = NULL WHERE used_booking_id = $1", b.id()).update();
            }
            // Points spent come back in proportion to the cash refunded so far (all of it on a full cancel).
            long[] pr = Sql.on(db, """
                    SELECT COALESCE(SUM(amount), 0)::bigint, COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1 AND kind <> 'tip'""",
                    b.id()).query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
            PointsRoutes.reverseSpend(db, b.id(), pr[1], pr[0]);
            Sql.on(db, "UPDATE quotes SET state = 'closed', updated_at = now() WHERE booking_id = $1 AND state = 'waiting'", b.id()).update();
            Sql.on(db, "UPDATE settlements SET state = 'held' WHERE booking_id = $1 AND state IN ('pending','waiting_balance')", b.id()).update();
            extra.add(inTx.get());
            return pr[1];
        });
        if (b.threadId() != null) {
            String code = why != null ? why.code() : "booking_cancelled";
            Object params = why != null ? why.params() : Json.obj("by", actor.role(), "refunded", refunded);
            Util.bestEffort("chat", () -> chat.postSystem(b.threadId(), code, params));
        }
        if (b.proId() != null) {
            notify.notify(Recipient.pro(b.proId()), "job.cancelled", "예약 취소", b.number(), Json.obj("booking_id", b.id().toString()));
        }
        notify.notify(Recipient.user(b.userId()), "booking.cancelled", "예약이 취소됐어요", b.number(),
                Json.obj("booking_id", b.id().toString(), "refunded", refunded));
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", b.id().toString()));
        return extra.get(0);
    }

    /** The customer's cancel with the cancel-fee policy. {@code acceptedFee} must match the fee shown in the preview. */
    public void cancelOwned(UUID user, UUID id, Long acceptedFee, String reason) {
        BookingRow b = BookingRow.owned(db, user, id);
        BookingStatus status = b.statusEnum();
        CancelPolicy policy = PolicyRoutes.loadCancelPolicy(db).policy();
        CancelPolicy.Quote quote = Booking.cancelQuote(policy, status, daysBefore(b), b.paidAmount())
                .orElseThrow(DomainError::cancellationWindowClosed);
        status.transition(BookingStatus.CANCELLED);
        if (quote.fee() > 0 && (acceptedFee == null || acceptedFee != quote.fee())) throw ApiError.conflict("fee_changed");
        // A fee keeps the coupon used and refunds only what remains; no fee is a full refund.
        long spent = PointsRoutes.netSpent(db, b.id());
        Long cap = quote.fee() > 0 ? Points.cashShare(quote.refund(), b.paidAmount(), spent) : null;
        Map<String, Object> data = Json.obj("fee", quote.fee(), "refund", quote.refund(), "reason", reason);
        if (Features.on(db, Features.AUTO_REFUND)) {
            applyCancel(b, cap, new Actor("customer", user));
        } else {
            UUID queued = cancelQueuingRefund(b, cap, user);
            data.put("refund_request", queued == null ? null : queued.toString());
        }
        Ops.audit(db, "customer", user, "booking.cancel", id.toString(), data);
        Util.bestEffort("waitlist offer on cancel", () -> waitlist.offerForSlot(b.visitDate(), b.startHour()));
    }

    /**
     * k08d with 정책대로 자동 환불 off: the booking is cancelled with nothing refunded, and the policy refund ({@code cap},
     * null for all of it) waits as one refund request for an admin, as a consultant's cancel does (AdminRoutes). The
     * request commits with the cancel. Null when nothing was paid.
     */
    private UUID cancelQueuingRefund(BookingRow b, Long cap, UUID user) {
        UUID queued = applyCancelAs(b, 0L, new Actor("customer", user), null, () -> {
            UUID q = RefundRequestRoutes.queue(db, b.id(), cap, user);
            // Nothing left to refund (a coupon paid it all): no approval will return the coupon, so a free cancel does it now.
            if (q == null && cap == null) Sql.on(db, "UPDATE coupons SET used_booking_id = NULL WHERE used_booking_id = $1", b.id()).update();
            return q;
        });
        if (queued != null) notify.send(Recipient.STAFF, "refund_request.created", Json.obj("booking_id", b.id().toString(), "id", queued.toString()));
        return queued;
    }

    /** Rows of {@code SELECT BOOKING_COLS ...} as serde writes Vec&lt;BookingRow&gt;. */
    public static List<Object> rows(JdbcClient.StatementSpec spec) { return spec.query((rs, n) -> (Object) BookingRow.map(rs, n).json()).list(); }

    // ------------------------------------------------------------------ column readers (sqlx decode + serde encode)

    /** An Instant bound as timestamptz (null stays SQL NULL). */
    public static OffsetDateTime odt(Instant t) { return t == null ? null : OffsetDateTime.ofInstant(t, java.time.ZoneOffset.UTC); }

    static String text(Object v) { return v == null ? null : v.toString(); }

    /** timestamptz as chrono's DateTime&lt;Utc&gt; (Instant.toString writes the 0/3/6/9 fraction digits chrono's AutoSi writes). */
    public static Instant ts(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    public static Object jsonb(ResultSet rs, String col) throws SQLException {
        String raw = rs.getString(col);
        return raw == null ? null : SerdeJson.parse(raw);
    }

    public static Long i64(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    static Long i16(ResultSet rs, String col) throws SQLException { return i64(rs, col); }

    public static List<Object> shorts(ResultSet rs, String col) throws SQLException {
        Array a = rs.getArray(col);
        if (a == null) return null;
        List<Object> out = new ArrayList<>();
        for (Object o : (Object[]) a.getArray()) out.add(o == null ? null : ((Number) o).longValue());
        return out;
    }
}
