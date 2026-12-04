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
import malkkeum.api.routes.BookingRow;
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
    private final BookingMoney money;
    private final malkkeum.api.realtime.Notify notify;
    private final ChatRoutes chat;

    public BookingPayRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Providers providers, Refunds refunds, BookingMoney money,
            malkkeum.api.realtime.Notify notify, ChatRoutes chat) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.providers = providers;
        this.refunds = refunds;
        this.money = money;
        this.notify = notify;
        this.chat = chat;
    }

    /** Outer struct of the deposit body: the saved method (needed unless a coupon covers everything) beside the flattened card. */
    @JsonNaming(SnakeCaseStrategy.class)
    record DepositHead(UUID paymentMethodId) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record PayRequest(@Req UUID paymentMethodId) {}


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
        BookingRow b = BookingRow.owned(db, a.id(), id);
        BookingCore.requireTossPayable(db, id);
        long deposit = BookingCore.depositDue(b);
        BookingCore.SeenQuote seen = new BookingCore.SeenQuote(seenBody.expectedDeposit(), seenBody.expectedFinalPrice(), seenBody.expectedQuoteMessageId());
        seen.validate();
        if (deposit > 0 && head.paymentMethodId() == null) throw ApiError.badRequest("payment_method_required");
        BookingMoney.Charged[] charged = new BookingMoney.Charged[1];
        try {
            tx.executeWithoutResult(s -> {
                boolean full = BookingCore.takeDeposit(db, cfg, id, deposit, seen);
                // Charge last: after this only the commit can fail, and that path refunds.
                if (head.paymentMethodId() != null && deposit > 0) charged[0] = money.charge(db, a.id(), head.paymentMethodId(), id, deposit, full ? "full" : "deposit");
            });
        } catch (RuntimeException e) {
            if (charged[0] != null) refunds.refundOrAlert(charged[0].provider(), charged[0].paymentId(), deposit);
            throw e;
        }
        // Reload: the pro attached by the deposit is needed for the notifications.
        BookingRow after = BookingRow.load(db, id);
        BookingCore.afterDeposit(notify, chat, after, deposit);
        // A Toss window payment tells the customer from the checkout (payment.receipt); a saved card or a coupon covering
        // the whole price must tell them too, or the request just turns confirmed in silence.
        Refunds.bestEffort("notify", () -> {
            if (deposit > 0) {
                notify.notify(malkkeum.api.realtime.Recipient.user(after.userId()), "payment.receipt", "결제가 완료됐어요", "결제 내역은 예약 상세에서 확인할 수 있어요",
                        malkkeum.api.core.Json.obj("booking_id", id.toString()));
            } else {
                notify.notify(malkkeum.api.realtime.Recipient.user(after.userId()), "booking.status", "예약이 확정됐어요", after.number(),
                        malkkeum.api.core.Json.obj("booking_id", id.toString(), "status", (long) after.status()));
            }
        });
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
        BookingRow b = BookingRow.owned(db, a.id(), id);
        BookingCore.requireTossPayable(db, id);
        long balance = BookingCore.balanceDue(b);
        BookingMoney.Charged[] charged = new BookingMoney.Charged[1];
        try {
            tx.executeWithoutResult(s -> {
                BookingCore.takeBalance(db, b, balance);
                charged[0] = money.charge(db, a.id(), r.paymentMethodId(), id, balance, "balance");
            });
        } catch (RuntimeException e) {
            if (charged[0] != null) refunds.refundOrAlert(charged[0].provider(), charged[0].paymentId(), balance);
            throw e;
        }
        BookingRow after = BookingRow.load(db, id);
        BookingCore.afterBalance(notify, chat, after, balance);
        return Http.json(200, after.json());
    }
}
