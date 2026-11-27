package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.DevPg.PaymentInfo;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.ProviderError;
import malkkeum.api.integrations.Providers;
import malkkeum.api.routes.BookingCore.BookingRow;
import malkkeum.api.routes.BookingCore.SeenBody;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Replayable;
import malkkeum.domain.Req;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Paying a payment request (or a quote's balance) with a saved card, and confirming a request a coupon fully covers
 * without any charge. rust: routes/bookings.rs::{pay_deposit, pay_balance, charge, order_name, confirm_charge, saved_card}.
 */
@RestController
public class BookingPayRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(BookingPayRoutes.class);

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Providers providers;
    private final Refunds refunds;

    public BookingPayRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Providers providers, Refunds refunds) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.providers = providers;
        this.refunds = refunds;
    }

    /** Outer struct of the deposit body: the saved method (needed unless a coupon covers everything) beside the flattened card. */
    @JsonNaming(SnakeCaseStrategy.class)
    record DepositHead(UUID paymentMethodId) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record PayRequest(@Req UUID paymentMethodId) {}

    /** A charge that went through: the payments.provider it is recorded under and our payment id. */
    record Charged(String provider, String txId) {}

    /**
     * Pays an open payment request with a saved card -> confirmed (or team assigned). Consult-first: the whole price less
     * the chosen coupon, recorded as a `full` payment; a coupon covering everything confirms without a charge. A quote paid
     * in two parts takes its deposit here (kind `deposit`) and the balance after the visit.
     */
    @Replayable(nest = "/v1")
    @PostMapping("/v1/bookings/{id}/deposit")
    public ResponseEntity<byte[]> payDeposit(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Body.Parsed p = Body.struct(req, DepositHead.class, "expected_deposit", "expected_final_price", "expected_quote_message_id");
        DepositHead head = Body.bind(p.node(), DepositHead.class);
        SeenBody seenBody = Body.bind(p.node(), SeenBody.class);
        p.end();
        BookingRow b = BookingCore.owned(db, a.id(), id);
        long deposit = BookingCore.depositDue(b);
        BookingCore.SeenQuote seen = new BookingCore.SeenQuote(seenBody.expectedDeposit(), seenBody.expectedFinalPrice(), seenBody.expectedQuoteMessageId());
        seen.validate();
        if (deposit > 0 && head.paymentMethodId() == null) throw ApiError.badRequest("payment_method_required");
        Charged[] charged = new Charged[1];
        try {
            tx.executeWithoutResult(s -> {
                boolean full = BookingCore.takeDeposit(db, cfg, id, deposit, seen);
                // Charge last: after this only the commit can fail, and that path refunds.
                if (head.paymentMethodId() != null && deposit > 0) charged[0] = charge(a.id(), head.paymentMethodId(), id, deposit, full ? "full" : "deposit");
            });
        } catch (RuntimeException e) {
            if (charged[0] != null) refunds.refundOrAlert(charged[0].provider(), charged[0].txId(), deposit);
            throw e;
        }
        // Reload: the pro attached by the deposit is needed for the notifications.
        BookingRow after = BookingCore.loadBooking(db, id);
        BookingCore.afterDeposit(db, after, deposit);
        return Http.json(200, after.json());
    }

    /** Quote booking balance after completion; releases the pro's settlement. */
    @Replayable(nest = "/v1")
    @PostMapping("/v1/bookings/{id}/balance")
    public ResponseEntity<byte[]> payBalance(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Body.Parsed p = Body.struct(req, PayRequest.class);
        PayRequest r = Body.bind(p.node(), PayRequest.class);
        p.end();
        BookingRow b = BookingCore.owned(db, a.id(), id);
        long balance = BookingCore.balanceDue(b);
        Charged[] charged = new Charged[1];
        try {
            tx.executeWithoutResult(s -> {
                BookingCore.takeBalance(db, b, balance);
                charged[0] = charge(a.id(), r.paymentMethodId(), id, balance, "balance");
            });
        } catch (RuntimeException e) {
            if (charged[0] != null) refunds.refundOrAlert(charged[0].provider(), charged[0].txId(), balance);
            throw e;
        }
        return Http.json(200, BookingCore.loadBooking(db, id).json());
    }

    /** The user's live saved card, or none. A card on a gateway this edition no longer runs is declined. */
    Optional<Providers.SavedCard> savedCard(UUID user, UUID method) {
        Optional<String[]> row = Sql.on(db, "SELECT billing_key, gateway, customer_key FROM payment_methods WHERE id = $1 AND user_id = $2 AND deleted_at IS NULL",
                method, user).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).optional();
        return row.map(r -> {
            if (!Integrations.TOSS.equals(r[1])) throw ApiError.paymentFailed("saved_card_gateway_retired");
            return new Providers.SavedCard(r[1], r[0], r[2]);
        });
    }

    /**
     * Charges a saved card at its gateway and records the payment, inside the caller's transaction. Our payment id is the
     * transaction id (the Toss orderId): cancel and lookup are keyed by it.
     */
    Charged charge(UUID user, UUID method, UUID booking, long amount, String kind) {
        Providers.SavedCard card = savedCard(user, method).orElseThrow(() -> ApiError.badRequest("payment_method_required"));
        String provider = Providers.TOSS_BILLING;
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
            BookingCore.recordPayment(db, booking, amount, kind, provider, pid, idem);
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
        if (err != null && err.is(ProviderError.Kind.NOT_FOUND) && !provider.equals(Providers.TOSS_BILLING)) throw ApiError.paymentFailed("charge_failed");
        String status = info == null ? "lookup_failed" : info.status();
        LOG.warn("charge outcome unknown; cancelling it payment={} cause={} status={}", pid, cause, status);
        refunds.refundOrAlert(provider, pid, amount);
        throw ApiError.unavailable("provider_unreachable");
    }
}
