package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The payment request staff send in the chat: the final price, the visit slot and the deadline, holding the slot's seat
 * until paid or expired; and its byte-for-byte re-send. rust: routes/admin.rs::{send_quote, resend_quote, check_quote_price}.
 */
// shortcut: lives here rather than in the console slice's admin routes so the consult-first rules stay in one slice; merge
// into the admin controller at integration.
@RestController
public class AdminPaymentRequests {
    static final long MIN_QUOTE_PRICE = 10_000;
    static final long MAX_QUOTE_PRICE = 50_000_000;
    /** A final price below 30% or above 300% of the estimate is almost always a typo. */
    static final long QUOTE_RATIO_MIN_PCT = 30;
    static final long QUOTE_RATIO_MAX_PCT = 300;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Notify notify;
    private final ChatRoutes chat;
    private final Consult consult;

    public AdminPaymentRequests(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Notify notify, Consult consult, ChatRoutes chat) {
        this.chat = chat;
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.notify = notify;
        this.consult = consult;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record SendQuote(@Req long finalPrice, UUID quoteId, String note, @Body.Default LocalDate visitDate, @Body.Default Integer startHour,
            @Body.Default @JsonProperty("override") Boolean overrideRatio) {
        SendQuote {
            if (startHour != null) Text.u8("start_hour", startHour);
        }

        boolean override() { return Boolean.TRUE.equals(overrideRatio); }
    }

    /** Checks the rounded price and its deposit. {@code overrideOk} lifts only the estimate-ratio guard. */
    static void checkQuotePrice(Won price, Won deposit, Long estimate, boolean overrideOk) {
        if (price.value() < MIN_QUOTE_PRICE || price.value() > MAX_QUOTE_PRICE || deposit.value() <= 0) throw ApiError.badRequest("invalid_amount");
        boolean outOfRatio = estimate != null && estimate > 0
                && (price.value() * 100 < estimate * QUOTE_RATIO_MIN_PCT || price.value() * 100 > estimate * QUOTE_RATIO_MAX_PCT);
        if (outOfRatio && !overrideOk) throw ApiError.conflict("quote_override_required");
    }

    @PostMapping("/v1/admin/bookings/{id}/send-quote")
    public ResponseEntity<byte[]> sendQuote(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        SendQuote q = BookingRoutes.strictBody(req, SendQuote.class);
        // Role and active flag from the staff row, not the token: a demoted or deactivated account's token lives on.
        Auth.Role role = Auth.liveStaffRole(db, st.id());
        if (q.override() && role != Auth.Role.STAFF_ADMIN) throw ApiError.forbidden();
        if (q.note() != null && Text.charCount(q.note()) > BookingRoutes.MAX_NOTE) throw ApiError.badRequest("note_too_long");
        boolean consultFirst = consult.enabled();
        BookingRow b = BookingRow.load(db, id);
        if (b.statusEnum() != BookingStatus.CONSULTATION || (!consultFirst && b.answers() == null)) throw ApiError.conflict("not_open_quote");
        // Bounded before rounding so the arithmetic below cannot overflow.
        if (q.finalPrice() < 1 || q.finalPrice() > MAX_QUOTE_PRICE) throw ApiError.badRequest("invalid_amount");
        Won price = new Won(q.finalPrice()).round100();
        // Consult-first: the customer pays the whole price at once, so the amount due is the price (less a coupon later).
        Won deposit = consultFirst ? price : CatalogRoutes.loadFormula(db).deposit(price);
        checkQuotePrice(price, deposit, b.estimate(), q.override());
        Consult.Slot slot = consult.requestSlot(b, q.visitDate(), q.startHour(), consultFirst);
        long hours = consult.requestHours();
        if (hours > Integer.MAX_VALUE) throw ApiError.internal("payment_request_hours out of range", null);
        ChatRoutes.MessageRow msg = tx.execute(s -> {
            // Slot lock first, then the row: the request holds its seat from now until paid or expired. Its own earlier send does not count.
            BookingCore.lockSlot(db, slot.date(), slot.hour(), id);
            // A new price voids the coupon put on the old one, and restarts the payment window (never past the visit start).
            Instant payDueAt = Sql.on(db, """
                    UPDATE bookings SET final_price = $2, deposit = $3, visit_date = $4, start_hour = $5, coupon_id = NULL, discount = 0,
                               pay_due_at = LEAST(now() + make_interval(hours => $6), ($4::date + make_interval(hours => $5::int)) AT TIME ZONE 'Asia/Seoul'),
                               updated_at = now()
                             WHERE id = $1 AND status = 0 RETURNING pay_due_at""",
                    id, price.value(), deposit.value(), slot.date(), (short) slot.hour(), (int) hours)
                    .query((rs, n) -> BookingRow.ts(rs, 1)).optional().orElse(null);
            // Paid or cancelled since the read above: no quote changes and no card.
            if (payDueAt == null) throw ApiError.conflict("not_open_quote");
            Sql.on(db, "UPDATE coupons SET used_booking_id = NULL WHERE used_booking_id = $1", id).update();
            Sql.on(db, "UPDATE quotes SET state = 'waiting', updated_at = now() WHERE booking_id = $1 AND state = 'selected'", id).update();
            if (q.quoteId() != null) {
                int r = Sql.on(db, "UPDATE quotes SET state = 'selected', updated_at = now() WHERE id = $1 AND booking_id = $2 AND state = 'waiting'",
                        q.quoteId(), id).update();
                if (r == 0) throw ApiError.conflict("quote_unavailable");
            }
            UUID thread = ChatRoutes.bookingThread(db, "customer", b.userId(), id, b.serviceCode());
            // Card rows come from the booking row, never from the request: what the customer sees is what is booked.
            return ChatRoutes.insertMessage(db, thread, "staff", st.id(), "quote", Json.obj(
                    "booking_id", id.toString(), "final_price", price.value(), "deposit", deposit.value(), "balance", price.value() - deposit.value(),
                    "note", q.note(), "service_code", b.serviceCode(), "visit_date", slot.date().toString(), "start_hour", (long) slot.hour(),
                    "estimate", b.estimate(), "answers", b.answers(), "pay_due_at", payDueAt.toString(), "full", deposit.equals(price)));
        });
        chat.broadcastMessage(msg);
        Ops.audit(db, "staff", st.id(), "quote.send", id.toString(), Json.obj("final_price", price.value(),
                "quote_id", q.quoteId() == null ? null : q.quoteId().toString(), "override", q.override(), "visit_date", slot.date().toString(),
                "start_hour", (long) slot.hour()));
        return Http.json(200, msg.json());
    }

    /** Re-sends the booking's last quote card byte for byte: the desk cannot change the amount through this action. */
    @PostMapping("/v1/admin/bookings/{id}/resend-quote")
    public ResponseEntity<byte[]> resendQuote(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        BookingRow b = BookingRow.load(db, id);
        if (b.statusEnum() != BookingStatus.CONSULTATION || (b.answers() == null && !consult.enabled())) throw ApiError.conflict("not_open_quote");
        // The same card keeps its deadline: once past, a new price must be sent.
        if (b.payDueAt() != null && !b.payDueAt().isAfter(Instant.now())) throw ApiError.conflict("payment_request_expired");
        Object[] out = tx.execute(s -> {
            UUID thread = ChatRoutes.bookingThread(db, "customer", b.userId(), id, b.serviceCode());
            Object last = Sql.on(db, "SELECT body FROM chat_messages WHERE thread_id = $1 AND kind = 'quote' ORDER BY created_at DESC, id DESC LIMIT 1", thread)
                    .query((rs, n) -> BookingRow.json(rs, 1)).optional().orElseThrow(() -> ApiError.conflict("no_quote_sent"));
            return new Object[] {ChatRoutes.insertMessage(db, thread, "staff", st.id(), "quote", last), last};
        });
        ChatRoutes.MessageRow msg = (ChatRoutes.MessageRow) out[0];
        chat.broadcastMessage(msg);
        Ops.audit(db, "staff", st.id(), "quote.resend", id.toString(), Json.obj("message_id", msg.id().toString(), "final_price", Json.at(out[1], "final_price")));
        return Http.json(200, msg.json());
    }
}
