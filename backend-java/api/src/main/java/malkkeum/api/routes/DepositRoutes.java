package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.jobs.Automation;
import malkkeum.api.realtime.Notify;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.peak.Peak;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * 예약금 for phone orders (M2.4, switch {@code feature.office_money}). The office texts the customer a Toss payment
 * link ({@code /pay/deposit.html#<token>}); the public page opens a normal deposit checkout for exactly the linked amount
 * and Toss Payments takes it through the existing toss-confirm, so only this server ever calls the Toss API. A transfer
 * to the office account is confirmed by an admin only, with a step-up, and marks the booking {@code payment_mode = offline}
 * (the other admins are texted). Off, every route here answers 404.
 */
@RestController
public class DepositRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(DepositRoutes.class);
    static final Duration LINK_TTL = Duration.ofHours(72);
    /** A second text for the same booking within this window is refused, so a double click sends one. */
    static final Duration RESEND_GAP = Duration.ofMinutes(1);
    private static final int TOKEN_BYTES = 24;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{16,64}");
    static final int DEPOSITOR_MAX = 50;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;
    private final CheckoutRoutes checkouts;
    private final SmsOutbox texts;
    private final Notify notify;
    private final ChatRoutes chat;

    public DepositRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Owner owner, CheckoutRoutes checkouts, SmsOutbox texts,
            Notify notify, ChatRoutes chat) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
        this.checkouts = checkouts;
        this.texts = texts;
        this.notify = notify;
        this.chat = chat;
    }

    private void requireOn() {
        if (!Features.on(db, Features.OFFICE_MONEY)) throw ApiError.notFound();
    }

    static String tokenHash(String token) { return Codec.sha256Hex(Codec.utf8(token)); }

    /** The link text. Consult-first asks for the whole price, so it says 결제 금액; only a two-part quote has a 예약금. */
    static String linkText(String brand, String number, long amount, boolean full, String url) {
        return "[" + brand + "] 예약 " + number + (full ? " 결제 금액 " : " 예약금 ") + won(amount) + "원 결제 링크예요.\n" + url;
    }

    static String won(long amount) { return String.format(java.util.Locale.ROOT, "%,d", amount); }

    /** When a link sent now stops working: 72 h, the payment deadline or the visit start, whichever is first. */
    static Instant linkExpiry(Instant now, Instant payDue, Instant visitStart) {
        Instant end = now.plus(LINK_TTL);
        if (payDue != null && payDue.isBefore(end)) end = payDue;
        if (visitStart != null && visitStart.isBefore(end)) end = visitStart;
        return end;
    }

    /**
     * Texts the customer a link for the open deposit. Replaces the booking's earlier link (one live link per booking). A
     * failed text still answers 200 with {@code sent: false} and the link, so the desk can pass it on another way.
     */
    @PostMapping("/v1/admin/bookings/{id}/deposit-link")
    public ResponseEntity<byte[]> sendLink(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        Auth.liveStaffRole(db, st.id());
        requireOn();
        BookingRow b = BookingRow.load(db, id);
        BookingCore.requireTossPayable(db, id);
        long amount = BookingCore.depositDue(b);
        if (amount <= 0) throw ApiError.badRequest("amount_required");
        String phone = Sql.on(db, "SELECT phone FROM users WHERE id = $1", b.userId()).query(String.class).optional()
                .filter(p -> !p.isBlank()).orElseThrow(() -> ApiError.conflict("customer_phone_missing"));
        String token = Codec.b64url(Codec.random(TOKEN_BYTES));
        Instant expires = linkExpiry(Instant.now(), b.payDueAt(), Peak.kstToUtc(b.visitDate(), b.startHour()).orElse(null));
        tx.executeWithoutResult(s -> {
            // The booking row, not the link row, is the lock: a first send has no link row yet to lock.
            Sql.on(db, "SELECT 1 FROM bookings WHERE id = $1 FOR UPDATE", id).query(Integer.class).single();
            boolean recent = Sql.on(db, "SELECT created_at > now() - make_interval(secs => $2) FROM deposit_links WHERE booking_id = $1 FOR UPDATE",
                    id, (double) RESEND_GAP.toSeconds()).query(Boolean.class).optional().orElse(false);
            if (recent) throw ApiError.conflict("deposit_link_recent");
            Sql.on(db, """
                    INSERT INTO deposit_links (token_hash, booking_id, amount, created_by, expires_at) VALUES ($1, $2, $3, $4, $5)
                    ON CONFLICT (booking_id) DO UPDATE SET token_hash = EXCLUDED.token_hash, amount = EXCLUDED.amount, created_by = EXCLUDED.created_by,
                               created_at = now(), expires_at = EXCLUDED.expires_at""",
                    tokenHash(token), id, amount, st.id(), expires.atOffset(ZoneOffset.UTC)).update();
            Sql.on(db, "UPDATE bookings SET stage = 'deposit_guided' WHERE id = $1 AND stage = 'received'", id).update();
            BookingEvents.append(db, id, "message", null, "deposit_link", "staff", st.id(), null, Json.obj("amount", amount));
            Ops.audit(db, "staff", st.id(), "deposit.link", id.toString(), Json.obj("amount", amount));
        });
        String url = cfg.publicBaseUrl().replaceAll("/+$", "") + "/pay/deposit.html#" + token;
        String text = linkText(Brand.shortBrand(db), b.number(), amount, BookingCore.paysInFull(b), url);
        boolean sent = true;
        try {
            texts.send(Optional.of(b.userId()), phone, "deposit_link", new SmsOutbox.Message.Text(text));
        } catch (RuntimeException e) {
            LOG.warn("deposit link text not queued booking_id={} error={}", id, e.toString());
            sent = false;
        }
        return Http.json(200, Json.obj("url", url, "amount", amount, "expires_at", expires.toString(), "sent", sent));
    }

    private record Link(UUID booking, long amount, Instant expires) {}

    /** The live link for a token; 404 for a malformed, unknown, replaced or expired one (all look the same). */
    private Link link(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) throw ApiError.notFound();
        return Sql.on(db, "SELECT booking_id, amount, expires_at FROM deposit_links WHERE token_hash = $1 AND expires_at > now()", tokenHash(token))
                .query((rs, n) -> new Link(rs.getObject(1, UUID.class), rs.getLong(2), rs.getObject(3, OffsetDateTime.class).toInstant()))
                .optional().orElseThrow(ApiError::notFound);
    }

    /** Public: what the link pays. No name, phone or address: the page only needs the number and the amount. */
    @GetMapping("/v1/pay-links/{token}")
    public ResponseEntity<byte[]> show(@PathVariable("token") String token) {
        requireOn();
        Link l = link(token);
        BookingRow b = BookingRow.load(db, l.booking());
        boolean open = b.statusEnum() == BookingStatus.CONSULTATION;
        boolean paid = !open && b.status() > 0 && b.paidAmount() > 0;
        return Http.json(200, Json.obj("brand", Brand.shortBrand(db), "number", b.number(), "amount", l.amount(), "open", open, "paid", paid,
                "expires_at", l.expires().toString(), "full", BookingCore.paysInFull(b)));
    }

    /** {@code #[serde(deny_unknown_fields)]}: the Toss method the customer picked (card, transfer, kakaopay...). */
    record Start(@Req String method) {}

    /** Public: opens a deposit checkout for the link's booking and amount; the page then hands it to the Toss window. */
    @PostMapping("/v1/pay-links/{token}/checkout")
    public ResponseEntity<byte[]> start(HttpServletRequest req, @PathVariable("token") String token) {
        requireOn();
        Start s = BookingRoutes.strictBody(req, Start.class);
        Link l = link(token);
        BookingRow b = BookingRow.load(db, l.booking());
        Map<String, Object> ck = checkouts.openLinkDeposit(b, l.amount(), s.method());
        // Only what the Toss window needs; the customer id and booking id stay on the server.
        return Http.json(200, Json.obj("id", ck.get("id"), "amount", ck.get("amount"), "order_name", ck.get("order_name"), "method", ck.get("method"),
                "channel_key", ck.get("channel_key")));
    }

    /** {@code #[serde(deny_unknown_fields)]}: the name on the transfer the office received. */
    @JsonNaming(SnakeCaseStrategy.class)
    record ManualConfirm(@Req String depositorName) {}

    /**
     * An admin confirms a bank transfer to the office account as the deposit (never a consultant, always with a fresh
     * step-up): the booking is confirmed as a Toss deposit would be, marked offline (no Toss refund or reconcile ever
     * runs for it), and the other admins get a text.
     */
    @PostMapping("/v1/admin/bookings/{id}/deposit-confirm")
    public ResponseEntity<byte[]> confirm(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = BookingRoutes.path(idText);
        ManualConfirm m = BookingRoutes.strictBody(req, ManualConfirm.class);
        requireOn();
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        String depositor = RustStr.trim(m.depositorName());
        if (depositor.isEmpty() || depositor.codePointCount(0, depositor.length()) > DEPOSITOR_MAX) throw ApiError.badRequest("invalid_depositor");
        BookingRow b = BookingRow.load(db, id);
        if (!Automation.allowed(db, id)) throw ApiError.conflict("offline_booking");
        // An app booking pays its balance in the app; offline would lock that checkout for the whole booking.
        if ("app".equals(Sql.on(db, "SELECT channel FROM bookings WHERE id = $1", id).query(String.class).single())) throw ApiError.conflict("app_booking");
        long deposit = BookingCore.depositDue(b);
        if (deposit <= 0) throw ApiError.badRequest("amount_required");
        tx.executeWithoutResult(s -> {
            BookingCore.takeDeposit(db, cfg, id, deposit, BookingCore.currentQuote(db, id));
            Sql.on(db, "UPDATE bookings SET payment_mode = 'offline', depositor_name = $2 WHERE id = $1", id, depositor).update();
            Sql.on(db, "DELETE FROM deposit_links WHERE booking_id = $1", id).update();
            BookingEvents.append(db, id, "money", null, "deposit_confirmed", "staff", a.id(), null, Json.obj("amount", deposit, "manual", true));
            Ops.audit(db, "staff", a.id(), "deposit.manual_confirm", id.toString(), Json.obj("amount", deposit));
        });
        owner.notifyAdmins(a.id(), "deposit.manual_confirm", "예약 " + b.number() + " 예약금 " + won(deposit) + "원을 계좌 입금으로 확인했어요");
        BookingRow after = BookingRow.load(db, id);
        BookingCore.afterDeposit(notify, chat, after, deposit);
        return Http.json(200, after.json());
    }
}
