package malkkeum.api.routes;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Crypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The money steps of the booking routes: charging a saved card and refunding a booking's payments. rust:
 * routes/bookings.rs::{saved_card, charge, refund_locked}, providers.rs::{charge_billing, refund_checked} (dev fakes),
 * tax_invoices.rs::cancel_for_refunded_payment.
 */
// shortcut: only the dev-mode gateway (DEV_MODE=1 charges and refunds without keys, as Rust's fakes do); a live install
// gets provider_not_configured until the money slice replaces the gateway calls here (Toss billing charge and cancel,
// the charge lookup, refund_or_alert's refund queue and the PortOne case).
@Component
public class BookingMoney {
    private static final Logger LOG = LoggerFactory.getLogger(BookingMoney.class);
    static final String TOSS = "tosspayments";
    static final String TOSS_BILLING = "tosspayments_billing";
    static final String PORTONE = "portone";
    static final String FAKE_DECLINE_KEY = "fake_decline";

    private final Config cfg;

    public BookingMoney(Config cfg) { this.cfg = cfg; }

    /** Who moved the money: the audit role and the person's id, when there is one. */
    public record Actor(String role, UUID id) {
        public static final Actor SYSTEM = new Actor("system", null);
    }

    /** The provider a charge was recorded under, and our payment id (the Toss orderId). */
    public record Charged(String provider, String paymentId) {}

    /** Refunds inside the caller's transaction, which holds the booking row lock. Returns the amount refunded. */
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
            if (p.provider().equals(PORTONE) || !cfg.devMode()) throw ApiError.unavailable("provider_not_configured");
            LOG.info("fake refund provider={} amount={}", p.provider(), amt);
            String status = p.refunded() + amt == p.amount() ? "refunded" : "partially_refunded";
            Sql.on(tx, "UPDATE payments SET refunded_amount = refunded_amount + $2, status = $3 WHERE id = $1", p.id(), amt, status).update();
            Ops.audit(tx, actor.role(), actor.id(), "payment.refund", p.id().toString(), Json.obj("booking", booking.toString(), "amount", amt, "status", status));
            if (status.equals("refunded")) cancelForRefundedPayment(tx, p.id(), actor);
            left -= amt;
            total += amt;
        }
        return total;
    }

    /** A tax invoice request not yet sent to the tax office is cancelled with its payment's full refund. */
    static void cancelForRefundedPayment(JdbcClient tx, UUID payment, Actor actor) {
        Sql.on(tx, """
                UPDATE tax_invoice_requests SET state = 'cancelled', updated_at = now()
                         WHERE state IN ('pending', 'requested') AND exported_at IS NULL AND (payment_id = $1 OR (payment_id IS NULL AND checkout_id IN (
                           SELECT id FROM checkouts WHERE provider_payment_id = (SELECT provider_tx_id FROM payments WHERE id = $1))))""", payment).update();
        List<String> kept = Sql.on(tx, """
                SELECT id FROM tax_invoice_requests WHERE payment_id = $1 AND (state = 'issued' OR (state = 'requested' AND exported_at IS NOT NULL))""", payment)
                .query((rs, n) -> rs.getObject(1, UUID.class).toString()).list();
        if (!kept.isEmpty()) {
            Ops.audit(tx, actor.role(), actor.id(), "tax_invoice.refund_needs_cancel", "tax_invoices", Json.obj("payment", payment.toString(), "requests", kept));
        }
    }

    /** Charges a saved card and records the payment, inside the caller's transaction. */
    public Charged charge(JdbcClient tx, UUID user, UUID method, UUID booking, long amount, String kind) {
        record Card(String sealed, String gateway, String customerKey) {}
        Optional<Card> card = Sql.on(tx, "SELECT billing_key, gateway, customer_key FROM payment_methods WHERE id = $1 AND user_id = $2 AND deleted_at IS NULL", method, user)
                .query((rs, n) -> new Card(rs.getString(1), rs.getString(2), rs.getString(3))).optional();
        if (card.isEmpty()) throw ApiError.badRequest("payment_method_required");
        // A card saved on a gateway this edition no longer runs (PortOne) cannot be charged.
        if (!card.get().gateway().equals(TOSS)) throw ApiError.paymentFailed("saved_card_gateway_retired");
        String pid = kind + "-" + RequestId.uuidV7().toString().replace("-", "");
        Optional<String> key = Crypto.openBillingKey(cfg.dataKey(), card.get().sealed());
        if (key.isEmpty()) throw ApiError.paymentFailed("billing_key_unreadable");
        if (!cfg.devMode()) throw ApiError.unavailable("provider_not_configured");
        if (key.get().equals(FAKE_DECLINE_KEY)) throw ApiError.paymentFailed("card_declined");
        LOG.info("fake billing charge amount={} payment={}", amount, pid);
        BookingCore.recordPayment(tx, booking, amount, kind, TOSS_BILLING, pid, booking + ":" + kind);
        return new Charged(TOSS_BILLING, pid);
    }

    /** A compensating refund after a charge whose booking was not saved. rust: util.rs::refund_or_alert. */
    public void refundOrAlert(String provider, String paymentId, long amount) {
        if (!cfg.devMode()) throw ApiError.unavailable("provider_not_configured");
        LOG.info("fake compensating refund provider={} payment={} amount={}", provider, paymentId, amount);
    }
}
