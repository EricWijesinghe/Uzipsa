package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.Won;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.tip.Tip;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Customer tip after a completed job, charged to a saved card like the job payment; the whole amount is added to the
 * partner's settlement so it pays out with it. rust: routes/tips.rs (+ bookings.rs::{saved_card, charge} for the
 * dev-mode charge).
 */
@RestController
public class TipsRoutes {
    /** Gateway code of Toss Payments (payment_methods.gateway). rust: providers.rs::TOSS. */
    static final String TOSS = "tosspayments";
    /** payments.provider of a saved-card charge through Toss. rust: providers.rs::TOSS_BILLING. */
    static final String TOSS_BILLING = "tosspayments_billing";
    /** A dev-mode saved card whose charge is declined. rust: providers.rs::FAKE_DECLINE_KEY. */
    static final String FAKE_DECLINE_KEY = "fake_decline";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;

    public TipsRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record TipBody(@Req long amount, @Req String paymentMethodId) {
        UUID method() { return RustTime.parseUuid(paymentMethodId).orElseThrow(Body::invalid); }
    }

    @PostMapping("/v1/bookings/{id}/tip")
    public ResponseEntity<byte[]> tip(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = AuthRoutes.pathUuid(idText);
        TipBody t = GrowthRoutes.body(req, TipBody.class);
        UUID method = t.method();
        BookingRow b = BookingRow.owned(db, a.id(), id);
        boolean completed = b.statusEnum() == BookingStatus.COMPLETED;
        Won amount = Tip.validateTip(new Won(t.amount()));
        UUID pro = Optional.ofNullable(b.proId()).orElseThrow(() -> ApiError.conflict("tip_unavailable"));
        tx.executeWithoutResult(s -> {
            // Locking the settlement serializes concurrent tips and refuses once the partner has been paid out.
            Optional<Object[]> settlement = Sql.on(db, "SELECT state, payout_id FROM settlements WHERE booking_id = $1 FOR UPDATE", id)
                    .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class)}).optional();
            // A settlement already in a payout batch may be at the provider: a tip added now would not be in the money moved.
            if (settlement.isEmpty() || "paid".equals(settlement.get()[0]) || settlement.get()[1] != null) throw ApiError.conflict("tip_unavailable");
            Optional<Long> existing = Sql.on(db, "SELECT amount FROM booking_tips WHERE booking_id = $1", id).query(Long.class).optional();
            Tip.checkTipAllowed(completed, existing.map(Won::new).orElse(null));
            Tip.TipSplit split = Tip.splitTip(amount);
            String txId = charge(a.id(), method, id, amount, "tip");
            Sql.on(db, "INSERT INTO booking_tips (booking_id, user_id, pro_id, amount, payment_key) VALUES ($1, $2, $3, $4, $5)",
                    id, a.id(), pro, split.partner().value(), txId).update();
            Sql.on(db, "UPDATE settlements SET tip = tip + $2, net = net + $2 WHERE booking_id = $1", id, split.partner().value()).update();
        });
        return Http.json(200, Json.obj("ok", true, "amount", amount.value()));
    }

    /**
     * Charges a saved card and records the payment, inside the caller's transaction. Returns our payment id (the Toss
     * orderId). rust: bookings.rs::{saved_card, charge} + providers.rs::charge_billing.
     */
    // shortcut: dev mode's fake charge only; a live Toss billing charge (and its lookup and refund on an unclear answer)
    // comes with the saved-card billing slice, so a live server answers 503 here until then.
    String charge(UUID user, UUID method, UUID booking, Won amount, String kind) {
        record Card(String sealedKey, String gateway) {}
        Card card = Sql.on(db, "SELECT billing_key, gateway, customer_key FROM payment_methods WHERE id = $1 AND user_id = $2 AND deleted_at IS NULL", method, user)
                .query((rs, n) -> new Card(rs.getString(1), rs.getString(2))).optional()
                .orElseThrow(() -> ApiError.badRequest("payment_method_required"));
        // A card saved on a gateway this edition no longer runs (PortOne) cannot be charged: declined, so the customer adds it again.
        if (!TOSS.equals(card.gateway())) throw ApiError.paymentFailed("saved_card_gateway_retired");
        String idem = booking + ":" + kind;
        String pid = kind + "-" + RequestId.uuidV7().toString().replace("-", "");
        Optional<String> billingKey = Crypto.openBillingKey(cfg.dataKey(), card.sealedKey());
        if (billingKey.isEmpty()) throw ApiError.paymentFailed("billing_key_unreadable");
        if (!cfg.devMode()) throw ApiError.unavailable("provider_not_configured");
        if (billingKey.get().equals(FAKE_DECLINE_KEY)) throw ApiError.paymentFailed("card_declined");
        BookingCore.recordPayment(db, booking, amount.value(), kind, TOSS_BILLING, pid, idem);
        return pid;
    }
}
