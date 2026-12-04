package malkkeum.api.routes;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.DevPg.PaymentInfo;
import malkkeum.api.integrations.ProviderError;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.TossPayments;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The money steps of the booking routes: charging a saved card and refunding a booking's payments. rust:
 * routes/bookings.rs::{saved_card, charge, order_name, confirm_charge, refund_locked}, util.rs::refund_or_alert.
 */
@Component
public class BookingMoney {
    private static final Logger LOG = LoggerFactory.getLogger(BookingMoney.class);

    private final JdbcClient db;
    private final Providers providers;
    private final Refunds refunds;

    public BookingMoney(JdbcClient db, Providers providers, Refunds refunds) {
        this.db = db;
        this.providers = providers;
        this.refunds = refunds;
    }

    /** Who moved the money: the audit role and the person's id, when there is one. rust: bookings::Actor. */
    public record Actor(String role, UUID id) {
        public static final Actor SYSTEM = new Actor("system", null);
    }

    /** The provider a charge was recorded under, and our payment id (the Toss orderId). */
    public record Charged(String provider, String paymentId) {}

    /** The user's live saved card, or none. A card on a gateway this edition no longer runs (PortOne) is declined. */
    static Optional<Providers.SavedCard> savedCard(JdbcClient tx, UUID user, UUID method) {
        Optional<String[]> row = Sql.on(tx, "SELECT billing_key, gateway, customer_key FROM payment_methods WHERE id = $1 AND user_id = $2 AND deleted_at IS NULL",
                method, user).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).optional();
        return row.map(r -> {
            String gw = Providers.parseGateway(r[1]).orElseThrow(() -> ApiError.paymentFailed("saved_card_gateway_retired"));
            return new Providers.SavedCard(gw, r[0], r[2]);
        });
    }

    /**
     * Charges a saved card at its gateway and records the payment, inside the caller's transaction. Our payment id is the
     * transaction id (the Toss orderId): cancel and lookup are keyed by it.
     */
    public Charged charge(JdbcClient tx, UUID user, UUID method, UUID booking, long amount, String kind) {
        Providers.SavedCard card = savedCard(tx, user, method).orElseThrow(() -> ApiError.badRequest("payment_method_required"));
        String provider = card.billingProvider();
        String idem = booking + ":" + kind;
        // A fresh id per attempt, so a declined id is never sent again; idem keeps one payment per booking and kind.
        String pid = kind + "-" + RequestId.uuidV7().toString().replace("-", "");
        String order = orderName(Brand.shortBrand(db), kind);
        try {
            providers.chargeBilling(card, amount, pid, order, user);
        } catch (ProviderError e) {
            switch (e.kind()) {
                case UPSTREAM -> confirmCharge(provider, pid, amount, e.detail());
                case DECLINED -> throw ApiError.paymentFailed(e.getMessage());
                default -> throw e.api();
            }
        }
        try {
            BookingCore.recordPayment(tx, booking, amount, kind, provider, pid, idem);
        } catch (RuntimeException e) {
            refunds.refundOrAlert(provider, pid, amount);
            throw e;
        }
        return new Charged(provider, pid);
    }

    /** What the PG shows on the receipt and card statement. */
    static String orderName(String shortName, String kind) {
        String what = switch (kind) {
            case "deposit" -> "예약금";
            case "balance" -> "잔금";
            case "tip" -> "팁";
            default -> "청소";
        };
        return shortName + " " + what;
    }

    /** The charge answer was lost or unclear: ask the gateway. An unknown outcome is cancelled so nobody pays for nothing. */
    private void confirmCharge(String provider, String pid, long amount, String cause) {
        PaymentInfo info = null;
        ProviderError err = null;
        try {
            info = providers.payment(provider, pid, amount);
        } catch (ProviderError e) {
            err = e;
        }
        if (info != null && info.status().equals("PAID") && info.total() == amount) return;
        if (info != null && info.status().equals("FAILED")) throw ApiError.paymentFailed("charge_failed");
        // A Toss billing charge can still land after our timeout: Toss not knowing the order yet is unknown, not failed.
        if (err != null && err.is(ProviderError.Kind.NOT_FOUND) && !provider.equals(Providers.TOSS_BILLING)) throw ApiError.paymentFailed("charge_failed");
        String status = info == null ? "lookup_failed" : info.status();
        LOG.warn("charge outcome unknown; cancelling it payment={} cause={} status={}", pid, cause, status);
        refunds.refundOrAlert(provider, pid, amount);
        throw ApiError.unavailable("provider_unreachable");
    }

    /**
     * Refunds inside the caller's transaction, which holds the booking row lock. Each cancel tells the provider the balance
     * our books expect, so a duplicate or a retry after a lost commit never refunds twice. Returns the amount refunded.
     */
    public long refundLocked(JdbcClient tx, UUID booking, Long maxAmount, Actor actor) {
        record Pay(UUID id, long amount, long refunded, String txId, String provider) {}
        List<Pay> pays = Sql.on(tx, """
                SELECT id, amount, refunded_amount, provider_tx_id, provider FROM payments WHERE booking_id = $1 AND status IN ('paid','partially_refunded') AND kind <> 'tip' ORDER BY created_at DESC FOR UPDATE""",
                booking).query((rs, n) -> new Pay(rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5))).list();
        long left = maxAmount == null ? Long.MAX_VALUE : maxAmount;
        long total = 0;
        for (Pay p : pays) {
            long amt = Math.min(p.amount() - p.refunded(), left);
            if (amt <= 0) continue;
            if (p.txId() == null) throw ApiError.internal("payment " + p.id() + " has no provider transaction id", null);
            if (Providers.retiredGateway(p.provider())) {
                // Paid through PortOne before Toss-only: no call can refund it. The cancel goes on, the payment stays paid
                // here, and staff get a case to refund it in the PortOne console. It counts against the cap: it is owed.
                String summary = "PortOne(이전 결제대행사)로 결제된 예약이 취소되었습니다. 이 서버는 PortOne에 연결되지 않으므로 PortOne 관리자 콘솔에서 거래 "
                        + p.txId() + "의 " + amt + "원을 직접 환불해 주세요. Booking paid through PortOne was cancelled: refund " + amt
                        + " KRW for transaction " + p.txId() + " in the PortOne console.";
                Refunds.flagRetiredGateway(tx, booking, summary);
                left -= amt;
                continue;
            }
            try {
                providers.refundChecked(p.provider(), p.txId(), amt, p.amount() - p.refunded());
            } catch (ProviderError e) {
                if (e.is(ProviderError.Kind.DECLINED) && e.detail().equals(TossPayments.TEST_MODE_PAYMENT)) throw ApiError.conflict(TossPayments.TEST_MODE_PAYMENT);
                throw ApiError.paymentFailed(e.getMessage());
            }
            String status = p.refunded() + amt == p.amount() ? "refunded" : "partially_refunded";
            Sql.on(tx, "UPDATE payments SET refunded_amount = refunded_amount + $2, status = $3 WHERE id = $1", p.id(), amt, status).update();
            Ops.audit(tx, actor.role(), actor.id(), "payment.refund", p.id().toString(), Json.obj("booking", booking.toString(), "amount", amt, "status", status));
            if (status.equals("refunded")) TaxInvoiceRoutes.cancelForRefundedPayment(tx, p.id(), actor);
            left -= amt;
            total += amt;
        }
        return total;
    }

    /** A compensating refund after a charge whose booking was not saved. rust: util.rs::refund_or_alert. */
    public void refundOrAlert(String provider, String paymentId, long amount) { refunds.refundOrAlert(provider, paymentId, amount); }
}
