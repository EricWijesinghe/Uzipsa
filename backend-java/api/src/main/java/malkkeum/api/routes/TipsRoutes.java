package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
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

    private final BookingMoney money;
    private final Refunds refunds;

    public TipsRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, BookingMoney money, Refunds refunds) {
        this.money = money;
        this.refunds = refunds;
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
        // The card is charged inside the transaction: if a later statement or the commit fails, the charge is refunded
        // (as payDeposit does), so a customer is never charged for a tip with no record.
        BookingMoney.Charged[] charged = new BookingMoney.Charged[1];
        try {
            tx.executeWithoutResult(s -> {
                // Locking the settlement serializes concurrent tips and refuses once the partner has been paid out.
                Optional<Object[]> settlement = Sql.on(db, "SELECT state, payout_id FROM settlements WHERE booking_id = $1 FOR UPDATE", id)
                        .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class)}).optional();
                // A settlement already in a payout batch may be at the provider: a tip added now would not be in the money moved.
                if (settlement.isEmpty() || "paid".equals(settlement.get()[0]) || settlement.get()[1] != null) throw ApiError.conflict("tip_unavailable");
                Optional<Long> existing = Sql.on(db, "SELECT amount FROM booking_tips WHERE booking_id = $1", id).query(Long.class).optional();
                Tip.checkTipAllowed(completed, existing.map(Won::new).orElse(null));
                Tip.TipSplit split = Tip.splitTip(amount);
                charged[0] = money.charge(db, a.id(), method, id, amount.value(), "tip");
                String txId = charged[0].paymentId();
                Sql.on(db, "INSERT INTO booking_tips (booking_id, user_id, pro_id, amount, payment_key) VALUES ($1, $2, $3, $4, $5)",
                        id, a.id(), pro, split.partner().value(), txId).update();
                Sql.on(db, "UPDATE settlements SET tip = tip + $2, net = net + $2 WHERE booking_id = $1", id, split.partner().value()).update();
            });
        } catch (RuntimeException e) {
            if (charged[0] != null) refunds.refundOrAlert(charged[0].provider(), charged[0].paymentId(), amount.value());
            throw e;
        }
        return Http.json(200, Json.obj("ok", true, "amount", amount.value()));
    }
}
