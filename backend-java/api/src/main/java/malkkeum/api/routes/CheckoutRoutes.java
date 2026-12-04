package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.Refunds.Refund;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.DevPg;
import malkkeum.api.integrations.DevPg.PaymentInfo;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.ProviderError;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.TossPayments;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.BookingRow;
import malkkeum.api.routes.BookingCore.SeenQuote;
import malkkeum.api.routes.CheckoutPolicy.Action;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Replayable;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.Req;
import malkkeum.domain.Won;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.schedule.Schedule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.node.ObjectNode;

/**
 * One-off payments through Toss Payments: checkout intents, confirm, virtual-account deposits, expiry. Each checkout keeps
 * the gateway it was created on. Money moves only through {@link #settle}: a PAID payment is checked against the checkout,
 * then fulfilled in one transaction. Any failure after PAID refunds the payment durably (refund_queue). Recovery and the
 * checkout lists live in {@link CheckoutRecon}. rust: routes/checkouts.rs.
 */
@RestController
public class CheckoutRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(CheckoutRoutes.class);
    static final long CHECKOUT_TTL_MIN = 30;
    /** A Toss paymentKey is opaque, at most 200 characters. */
    static final int TOSS_KEY_MAX = 200;
    public static final String CHECKOUT_COLS =
            "id, user_id, kind, booking_id, draft, amount, points, status, provider_payment_id, result_booking_id, expires_at, gateway";
    private static final List<String> VARIANT_FIELDS = List.of("kind", "booking", "method", "expected_total", "booking_id", "expected_deposit",
            "expected_final_price", "expected_quote_message_id");

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Providers providers;
    private final Refunds refunds;
    private final Notify notify;
    private final ChatRoutes chat;

    public CheckoutRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Providers providers, Refunds refunds, Notify notify,
            ChatRoutes chat) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.providers = providers;
        this.refunds = refunds;
        this.notify = notify;
        this.chat = chat;
    }

    // ------------------------------------------------------------------ rows

    /** A checkouts row as CHECKOUT_COLS reads it. {@code gateway}: tosspayments (portone on rows from an older release). */
    public record CheckoutRow(UUID id, UUID userId, String kind, UUID bookingId, Object draft, long amount, long points, String status,
            String providerPaymentId, UUID resultBookingId, Instant expiresAt, String gateway) {
        /** What the PG charges: the total less the points applied. Always > 0 (checked at create). */
        public long charge() { return amount - points; }
    }

    public static CheckoutRow row(ResultSet rs) throws SQLException {
        String draft = rs.getString("draft");
        return new CheckoutRow(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("kind"),
                rs.getObject("booking_id", UUID.class), draft == null ? null : SerdeJson.parse(draft), rs.getLong("amount"), rs.getLong("points"),
                rs.getString("status"), rs.getString("provider_payment_id"), rs.getObject("result_booking_id", UUID.class),
                rs.getObject("expires_at", OffsetDateTime.class).toInstant(), rs.getString("gateway"));
    }

    /** The answer of confirm and settle: status, the booking it paid, and the virtual account to deposit into. */
    public record ConfirmResult(String status, UUID bookingId, Object virtualAccount) {
        static ConfirmResult paid(UUID bookingId) { return new ConfirmResult("paid", bookingId, null); }

        Map<String, Object> json() {
            return Json.obj("status", status, "booking_id", bookingId == null ? null : bookingId.toString(), "virtual_account", virtualAccount);
        }
    }

    // ------------------------------------------------------------------ bodies

    /** The outer struct of POST /checkouts: {@code points} (serde default 0) beside the flattened tagged request. */
    @JsonNaming(SnakeCaseStrategy.class)
    record CreateHead(long points) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record BookingVariant(@Req BookingCore.BookingBody booking, @Req String method, Long expectedTotal) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record DepositVariant(@Req UUID bookingId, @Req String method, Long expectedDeposit, Long expectedFinalPrice, UUID expectedQuoteMessageId) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record BalanceVariant(@Req UUID bookingId, @Req String method) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record ConfirmRequest(@Req String paymentId) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record TossConfirm(@Req String paymentKey, @Req long amount) {}

    private record Intent(String kind, String orderName, UUID bookingId, Object draft, long amount) {}

    /** What the PG shows for the payment. A payment request paid in full is the cleaning itself, not a deposit. */
    static String orderName(String kind, boolean full) {
        return switch (kind) {
            case "booking" -> "청소 예약";
            case "deposit" -> full ? "청소 예약" : "예약금";
            default -> "잔금";
        };
    }

    /** The virtual account as the apps show it, with {@code amount}, the exact sum the deposit must be. */
    static Map<String, Object> virtualAccountView(Object method, long amount) {
        return Json.obj("bank", Json.at(method, "bank"), "account_number", Json.at(method, "accountNumber"), "holder", Json.at(method, "remitteeName"),
                "due", Json.at(method, "expiredAt"), "amount", amount);
    }

    /** Pure gate: PAID, in KRW, for exactly the checkout amount. */
    public static boolean amountMatches(long expected, PaymentInfo info) {
        return info.status().equals("PAID") && info.currency().equals("KRW") && info.total() == expected;
    }

    /** Checkouts that may still be fulfilled. A late payment on an expired intent is honoured if the slot still exists. */
    public static boolean canSettle(String status) {
        return status.equals("pending") || status.equals("awaiting_deposit") || status.equals("expired");
    }

    /** The quote card stored with a deposit checkout at create (none for checkouts made before v1.4). */
    static SeenQuote seenOn(CheckoutRow ck) {
        if (ck.draft() instanceof Map<?, ?> m && m.containsKey("seen")) return SeenQuote.of(m.get("seen"));
        return SeenQuote.NONE;
    }

    static boolean maintenanceOn(JdbcClient db, Config cfg) {
        return Boolean.TRUE.equals(Json.at(ConfigRoutes.currentDocument(db, cfg), "maintenance", "on"));
    }

    // ------------------------------------------------------------------ routes

    @GetMapping("/v1/checkouts")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        return CheckoutRecon.list(db, a.id(), malkkeum.api.core.Query.parse(req.getQueryString()));
    }

    @GetMapping("/v1/admin/checkouts")
    public ResponseEntity<byte[]> adminList(HttpServletRequest req) {
        guard.staff(req);
        return CheckoutRecon.adminList(db, malkkeum.api.core.Query.parse(req.getQueryString()));
    }

    @Replayable(nest = "/v1")
    @PostMapping("/v1/checkouts")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        Body.Parsed p = Body.struct(req, CreateHead.class, VARIANT_FIELDS.toArray(String[]::new));
        ObjectNode n = p.node();
        JsonNode pointsNode = n.get("points");
        if (pointsNode != null && pointsNode.isNull()) throw Body.invalid(); // serde: null is not an i64
        long points = Body.bind(n, CreateHead.class).points();
        JsonNode tag = n.get("kind");
        if (tag == null || !tag.isString()) throw Body.invalid();
        Object variant = switch (tag.asString()) {
            case "booking" -> Body.bind(n, BookingVariant.class);
            case "deposit" -> Body.bind(n, DepositVariant.class);
            case "balance" -> Body.bind(n, BalanceVariant.class);
            default -> throw Body.invalid();
        };
        p.end();
        String method = switch (variant) {
            case BookingVariant v -> v.method();
            case DepositVariant v -> v.method();
            case BalanceVariant v -> v.method();
            default -> throw new IllegalStateException();
        };
        String gw = PaymentRoutes.ensureEnabled(db, providers, method);
        if (variant instanceof BookingVariant && maintenanceOn(db, cfg)) throw ApiError.unavailable("maintenance");
        Intent intent = switch (variant) {
            case BookingVariant v -> bookingIntent(a.id(), v);
            case DepositVariant v -> depositIntent(a.id(), v, method);
            case BalanceVariant v -> {
                BookingRow b = BookingRow.owned(db, a.id(), v.bookingId());
                BookingCore.requireTossPayable(db, b.id());
                yield new Intent("balance", orderName("balance", false), b.id(), null, BookingCore.balanceDue(b));
            }
            default -> throw new IllegalStateException();
        };
        // Nothing is debited yet; the same rules run again under lock when the checkout settles.
        long applied = 0;
        // deposit_mode percent: points pay the 잔금 only, as a coupon comes off the 잔금 first.
        if (points != 0 && intent.kind().equals("deposit") && BookingRow.load(db, intent.bookingId()).splitPay()) throw ApiError.badRequest("points_balance_only");
        if (points != 0) {
            var split = PointsRoutes.quote(db, a.id(), intent.bookingId(), new Won(intent.amount()), points);
            if (split.pg().value() <= 0) throw ApiError.badRequest("points_cover_total"); // the PG cannot charge zero won
            applied = split.points();
        }
        return Http.json(200, open(a.id(), intent, method, gw, applied));
    }

    /**
     * A deposit checkout for a booking the office texted a deposit link for ({@link DepositRoutes}): the booking's own
     * customer pays exactly the link's amount, bound to the quote as it stands now (the settle re-checks it under lock).
     */
    Map<String, Object> openLinkDeposit(BookingRow b, long amount, String method) {
        String gw = PaymentRoutes.ensureEnabled(db, providers, method);
        BookingCore.requireTossPayable(db, b.id());
        if (BookingCore.depositDue(b) != amount) throw ApiError.conflict("price_changed");
        BookingCore.checkDepositPro(db, cfg, b.id());
        BookingCore.checkVirtualAccountWindow(method, b);
        SeenQuote card = BookingCore.currentQuote(db, b.id());
        return open(b.userId(), new Intent("deposit", orderName("deposit", BookingCore.paysInFull(b)), b.id(), Json.obj("seen", card.json()), amount),
                method, gw, 0);
    }

    private Map<String, Object> open(UUID user, Intent intent, String method, String gw, long applied) {
        // Checked before the row exists: a gateway that lost its key since ensureEnabled must not leave a pending checkout.
        Optional<Integrations.TossPayments> toss = providers.integ().tossPayments();
        String key;
        if (toss.isPresent()) key = toss.get().clientKey();
        else if (providers.dev()) key = "";
        else throw ApiError.unavailable("provider_not_configured");
        UUID id = RequestId.uuidV7();
        OffsetDateTime expires = OffsetDateTime.ofInstant(Instant.now().plus(Duration.ofMinutes(CHECKOUT_TTL_MIN)), ZoneOffset.UTC);
        Sql.on(db, "INSERT INTO checkouts (id, user_id, kind, booking_id, draft, method, amount, points, status, expires_at, gateway) VALUES ($1,$2,$3,$4,$5,$6,$7,$9,'pending',$8,$10)",
                id, user, intent.kind(), intent.bookingId(), Sql.jsonb(intent.draft()), method, intent.amount(), expires, applied, gw).update();
        return Json.obj("id", id.toString(), "amount", intent.amount() - applied, "total", intent.amount(), "points", applied,
                "order_name", intent.orderName(), "method", method, "gateway", gw, "channel_key", key);
    }

    private Intent depositIntent(UUID user, DepositVariant v, String method) {
        SeenQuote seen = new SeenQuote(v.expectedDeposit(), v.expectedFinalPrice(), v.expectedQuoteMessageId());
        seen.validate();
        BookingRow b = BookingRow.owned(db, user, v.bookingId());
        BookingCore.requireTossPayable(db, b.id());
        BookingCore.depositDue(b);
        // Early answer for the app. The card stored is the server's locked read, so settlement binds create->settle.
        SeenQuote card = BookingCore.checkSeenQuote(db, b.id(), seen);
        if (card.expectedDeposit() == null) throw ApiError.conflict("quote_not_sent");
        long amount = card.expectedDeposit();
        // A coupon covering everything leaves nothing for the PG: POST /bookings/{id}/deposit confirms it.
        if (amount <= 0) throw ApiError.badRequest("amount_required");
        BookingCore.checkDepositPro(db, cfg, b.id());
        BookingCore.checkVirtualAccountWindow(method, b);
        return new Intent("deposit", orderName("deposit", BookingCore.paysInFull(b)), b.id(), Json.obj("seen", card.json()), amount);
    }

    /** Validates a new booking exactly like pay-now, then freezes it as a draft. */
    private Intent bookingIntent(UUID user, BookingVariant v) {
        // Consult-first: a booking is asked for (POST /bookings) and paid from staff's payment request, never paid up front.
        if (SettingsRegistry.getFlag(db, cfg, "consult_first")) throw ApiError.badRequest("consultation_required");
        BookingCore.BookingBody body = v.booking();
        BookingCore.Prepared prep = BookingCore.prepare(db, user, body);
        if (prep.service().isQuote()) throw ApiError.badRequest("quote_not_payable");
        // Read-only: the transaction only holds the slot lock while the price is read.
        malkkeum.domain.pricing.Pricing.PriceBreakdown price = tx.execute(s -> {
            BookingCore.lockSlot(db, body.visitDate(), body.startHour(), null);
            return BookingCore.priceFor(db, user, prep, body, false);
        });
        BookingCore.checkExpectedTotal(v.expectedTotal(), price);
        if (price.total().value() <= 0) throw ApiError.badRequest("amount_required");
        Map<String, Object> draft = Json.obj("body", body.json(), "district_code", prep.districtCode(), "snapshot", prep.snapshot(), "notes",
                prep.notes(), "household", prep.household());
        return new Intent("booking", orderName("booking", true), null, draft, price.total().value());
    }

    @Replayable(nest = "/v1")
    @PostMapping("/v1/checkouts/{id}/confirm")
    public ResponseEntity<byte[]> confirm(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Body.Parsed p = Body.struct(req, ConfirmRequest.class);
        ConfirmRequest r = Body.bind(p.node(), ConfirmRequest.class);
        p.end();
        CheckoutRow ck = loadOwned(a.id(), id);
        // A booking checkout with no booking yet would create one here, so it waits for maintenance to end.
        if (ck.kind().equals("booking") && ck.resultBookingId() == null && maintenanceOn(db, cfg)) throw ApiError.unavailable("maintenance");
        return Http.json(200, settle(ck, r.paymentId()).json());
    }

    /**
     * The Toss success page hands over the paymentKey, and the server captures the payment with the amount it stored
     * (never the client's). Public: the page's browser holds no session.
     */
    @PostMapping("/v1/checkouts/{id}/toss-confirm")
    public ResponseEntity<byte[]> tossConfirm(HttpServletRequest req, @PathVariable("id") String idText) {
        UUID id = AuthRoutes.pathUuid(idText);
        Body.Parsed p = Body.struct(req, TossConfirm.class);
        TossConfirm r = Body.bind(p.node(), TossConfirm.class);
        p.end();
        if (!TossPayments.validKey(r.paymentKey(), TOSS_KEY_MAX)) throw ApiError.badRequest("invalid_input");
        CheckoutRow ck = findById(id).orElseThrow(ApiError::notFound);
        if (!ck.gateway().equals(Integrations.TOSS)) throw ApiError.badRequest("payment_not_for_checkout");
        // Before any Toss call: a tampered amount is never confirmed.
        if (r.amount() != ck.charge()) throw ApiError.badRequest("amount_mismatch");
        if (ck.kind().equals("booking") && ck.resultBookingId() == null && maintenanceOn(db, cfg)) throw ApiError.unavailable("maintenance");
        String orderId = ck.id().toString();
        if (ck.status().equals("paid") && orderId.equals(ck.providerPaymentId())) return Http.json(200, Json.obj("status", "paid"));
        PaymentInfo info;
        try {
            info = providers.confirmToss(r.paymentKey(), orderId, ck.charge());
        } catch (ProviderError e) {
            throw e.api();
        }
        // Only the status: the caller is not authenticated, so no booking id or account goes back.
        return Http.json(200, Json.obj("status", apply(ck, orderId, info).status()));
    }

    // ------------------------------------------------------------------ settlement

    /**
     * Verifies a provider payment against a checkout and moves the checkout forward. Shared by confirm, the Toss webhook
     * and the reconciler. The provider is always asked; the webhook body and the client are never trusted for money.
     */
    public ConfirmResult settle(CheckoutRow ck, String presented) {
        CheckoutPolicy.Binding binding = CheckoutPolicy.bind(ck.id(), presented);
        if (binding.foreign()) throw ApiError.badRequest("payment_not_for_checkout");
        String paymentId = binding.id();
        if (ck.status().equals("paid") && paymentId.equals(ck.providerPaymentId())) return ConfirmResult.paid(ck.resultBookingId());
        String lookup = CheckoutPolicy.devLookup(paymentId);
        // An open Toss checkout may still be capturing on the success page: not yet, not a decline. The app keeps asking.
        boolean capturing = ck.gateway().equals(Integrations.TOSS) && ck.status().equals("pending") && ck.expiresAt().isAfter(Instant.now());
        PaymentInfo info;
        try {
            info = providers.payment(ck.gateway(), lookup, ck.charge());
        } catch (ProviderError e) {
            if (e.is(ProviderError.Kind.NOT_FOUND)) throw capturing ? ApiError.conflict("payment_pending") : ApiError.badRequest("payment_not_found");
            throw e.api();
        }
        if (capturing && info.status().equals("READY")) throw ApiError.conflict("payment_pending");
        // Dev window: the method the customer picked is the one the payment is stored under.
        Optional<String> code = DevPg.devMethod(lookup);
        if (code.isPresent() && ck.status().equals("pending")) {
            Sql.on(db, "UPDATE checkouts SET method = $2 WHERE id = $1 AND status = 'pending'", ck.id(), code.get()).update();
        }
        return apply(ck, paymentId, info);
    }

    /** Carries out {@link CheckoutPolicy#decide} for one checkout. {@code info} is null when the provider has no such payment. */
    public ConfirmResult apply(CheckoutRow ck, String paymentId, PaymentInfo info) {
        Action action = CheckoutPolicy.decide(new CheckoutPolicy.Recovery(ck.status(), ck.expiresAt().isBefore(Instant.now()),
                info == null ? null : info.status(), info != null && amountMatches(ck.charge(), info), paymentId.equals(ck.providerPaymentId())));
        String providerStatus = info == null ? "NOT_FOUND" : info.status();
        switch (action) {
            case NOTHING -> throw refused(ck, providerStatus);
            case FULFIL, FULFIL_LATE -> {
                UUID booking;
                try {
                    booking = fulfil(ck, paymentId);
                } catch (RuntimeException e) {
                    return unfulfilled(ck, paymentId, action, e);
                }
                return ConfirmResult.paid(booking);
            }
            case REFUND_MISMATCH -> {
                // This checkout's payment, for another amount: give it back.
                Refund refund = giveBack(ck, paymentId, info);
                failedOrPending(ck, "amount_mismatch", refund);
                throw ApiError.badRequest("amount_mismatch");
            }
            case REFUND_CLOSED -> {
                Refund refund = giveBack(ck, paymentId, info);
                if (!ck.status().equals("paid")) refundLate(ck, "closed_checkout", refund);
                throw ApiError.conflict("checkout_closed");
            }
            case MARK_AWAITING_DEPOSIT -> {
                if (info == null) throw ApiError.internal("virtual account without provider payment", null);
                Map<String, Object> method = info.method() instanceof Map<?, ?> m ? new TreeMap<>(castMap(m)) : null;
                // Toss reports no account holder; the account is the business's, and the app always shows a holder row.
                Object stored = method != null ? method : info.method();
                if (method != null && method.get("remitteeName") == null) method.put("remitteeName", Brand.brandName(db));
                Sql.on(db, "UPDATE checkouts SET status = 'awaiting_deposit', provider_payment_id = $2, virtual_account = $3 WHERE id = $1 AND status IN ('pending','awaiting_deposit')",
                        ck.id(), paymentId, Sql.jsonb(stored)).update();
                return new ConfirmResult("awaiting_deposit", null, virtualAccountView(stored, ck.charge()));
            }
            case MARK_EXPIRED -> {
                Sql.on(db, "UPDATE checkouts SET status = 'expired' WHERE id = $1 AND status = 'pending'", ck.id()).update();
                throw ApiError.conflict("checkout_expired");
            }
        }
        throw new IllegalStateException();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> m) { return (Map<String, Object>) m; }

    /** A PAID payment that could not be fulfilled is given back, unless a racing settle fulfilled this very payment. */
    private ConfirmResult unfulfilled(CheckoutRow ck, String paymentId, Action action, RuntimeException e) {
        try {
            Optional<CheckoutRow> now = findById(ck.id());
            if (now.isPresent() && now.get().status().equals("paid") && paymentId.equals(now.get().providerPaymentId())) {
                return ConfirmResult.paid(now.get().resultBookingId());
            }
        } catch (RuntimeException re) {
            // Unknown state: refunding an unfulfilled charge is the safe default.
            LOG.error("re-reading checkout before refund failed checkout={}: {}", ck.id(), re.toString());
        }
        Refund refund = refundOwn(ck, paymentId, ck.charge());
        String reason = CheckoutPolicy.refundReason(e);
        if (ck.kind().equals("deposit") && depositChanged(e)) {
            // Re-quoted or changed after the customer paid: the money goes back, say so, and keep the reason.
            refundLate(ck, reason, refund);
            throw e;
        }
        if (action == Action.FULFIL_LATE) {
            // Paid after expiry and the slot or coupon is gone: the money goes back, say so.
            refundLate(ck, reason, refund);
            throw ApiError.conflict(refund == Refund.DONE ? "checkout_refunded" : "checkout_refund_pending");
        }
        failedOrPending(ck, reason, refund);
        throw e;
    }

    /** Refunds this checkout's PAID payment in full, as the provider reports it. Nothing paid: nothing owed. */
    private Refund giveBack(CheckoutRow ck, String paymentId, PaymentInfo info) {
        return info == null ? Refund.DONE : refundOwn(ck, paymentId, info.total());
    }

    /**
     * Refunds {@code paymentId} unless it already backs a recorded payment or another checkout: that money paid for
     * something else. Staff get one case per payment and nothing moves.
     */
    private Refund refundOwn(CheckoutRow ck, String paymentId, long amount) {
        boolean held = Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM payments WHERE provider = $1 AND provider_tx_id = $2)
                             OR EXISTS (SELECT 1 FROM checkouts WHERE gateway = $1 AND provider_payment_id = $2 AND id <> $3)""",
                ck.gateway(), paymentId, ck.id()).query(Boolean.class).single();
        if (!held) return refunds.refundDurably(ck.gateway(), paymentId, amount, ck.id());
        String summary = "Payment " + paymentId + " was presented for checkout " + ck.id()
                + " but already backs another booking or checkout, so it was not refunded. Check the payment in the payment gateway's console.";
        if (!Cases.disputeOpen(db, summary)) {
            Cases.insert(db, Cases.NewCase.provider(null, summary));
            LOG.error("payment held by another checkout presented for a refund checkout={} payment_id={}", ck.id(), paymentId);
            Ops.record(db, "payment_stuck", "payment_held_elsewhere");
        }
        throw ApiError.badRequest("payment_not_for_checkout");
    }

    /** 'failed' once the money is back; 'refund_pending' (with notice) while it is not. */
    private void failedOrPending(CheckoutRow ck, String reason, Refund refund) {
        if (refund == Refund.DONE) markFailed(ck.id());
        else refundLate(ck, reason, refund);
    }

    /** The booking moved between the customer's tap and settlement: the charge was refunded and the customer must hear of it. */
    static boolean depositChanged(RuntimeException e) {
        return e instanceof ApiError a && a.status() == 409
                && List.of("price_changed", "booking_changed", "already_confirmed", "payment_request_expired").contains(a.code());
    }

    /** The refusal for a checkout that stays as it is: closed checkouts say so, open ones report the provider state. */
    static ApiError refused(CheckoutRow ck, String providerStatus) {
        return List.of("failed", "cancelled", "refund_pending", "refunded").contains(ck.status()) ? ApiError.conflict("checkout_closed")
                : ApiError.paymentFailed(providerStatus);
    }

    /**
     * Marks a checkout whose payment is given back: 'refunded' once the provider confirmed it, 'refund_pending' until then
     * (the reconciler retries it). The customer hears of each state once. {@code reason} null keeps the stored one.
     */
    public void refundLate(CheckoutRow ck, String reason, Refund refund) {
        boolean done = refund == Refund.DONE;
        String status = done ? "refunded" : "refund_pending";
        int moved = Sql.on(db, """
                UPDATE checkouts SET status = $3, refund_reason = COALESCE($2, refund_reason) WHERE id = $1 AND status <> $3
                           AND status IN ('pending','awaiting_deposit','expired','failed','cancelled','refund_pending')""", ck.id(), reason, status).update();
        // Already in this state (retry or webhook replay): the customer was told the first time.
        if (moved == 0) return;
        Refunds.bestEffort("notify", () -> notify.notify(Recipient.user(ck.userId()), done ? "payment.refunded" : "payment.refund_pending",
                done ? "결제가 자동으로 취소됐어요" : "결제 취소를 진행하고 있어요",
                done ? "예약 조건이 바뀌어 결제 금액을 환불했어요" : "예약 조건이 바뀌어 결제 금액을 환불하고 있어요. 환불이 끝나면 알려드릴게요",
                Json.obj("checkout_id", ck.id().toString())));
    }

    /** What a settled checkout changes. Loaded before the transaction; re-checked inside it. */
    private sealed interface Plan {
        record Booking(BookingCore.Prepared prep, BookingCore.BookingBody body) implements Plan {}

        record Deposit(BookingRow booking, long amount) implements Plan {}

        record Balance(BookingRow booking, long amount) implements Plan {}
    }

    private Plan plan(CheckoutRow ck) {
        return switch (ck.kind()) {
            case "booking" -> {
                if (!(ck.draft() instanceof Map<?, ?> draft)) throw ApiError.internal("booking checkout without draft", null);
                BookingCore.BookingBody body;
                try {
                    body = malkkeum.domain.Serde.read(SerdeJson.write(draft.get("body")), BookingCore.BookingBody.class);
                } catch (RuntimeException e) {
                    throw ApiError.internal("booking checkout draft: " + e.getMessage(), e);
                }
                if (!(draft.get("district_code") instanceof String district)) throw ApiError.internal("booking checkout draft: district_code", null);
                @SuppressWarnings("unchecked")
                Map<String, Object> snapshot = draft.get("snapshot") instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
                @SuppressWarnings("unchecked")
                Map<String, Object> notes = draft.get("notes") instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
                if (snapshot == null || notes == null) throw ApiError.internal("booking checkout draft: snapshot or notes", null);
                Catalog.Service service = CatalogRoutes.loadService(db, body.serviceCode());
                yield new Plan.Booking(new BookingCore.Prepared(service, district, snapshot, notes, draft.get("household")), body);
            }
            case "deposit" -> {
                BookingRow b = checkoutBooking(ck);
                long amount = BookingCore.depositDue(b);
                if (amount != ck.amount()) throw ApiError.conflict("price_changed");
                yield new Plan.Deposit(b, amount);
            }
            case "balance" -> {
                BookingRow b = checkoutBooking(ck);
                long amount = BookingCore.balanceDue(b);
                if (amount != ck.amount()) throw ApiError.conflict("price_changed");
                yield new Plan.Balance(b, amount);
            }
            default -> throw ApiError.internal("unknown checkout kind", null);
        };
    }

    private BookingRow checkoutBooking(CheckoutRow ck) {
        if (ck.bookingId() == null) throw ApiError.internal("checkout without booking", null);
        return BookingRow.load(db, ck.bookingId());
    }

    /** Books or applies the payment and marks the checkout paid, in one transaction. Idempotent for the same payment. */
    private UUID fulfil(CheckoutRow ck, String paymentId) {
        // Read outside the transaction, but its error waits for the paid check below: a racing settle makes plan fail for
        // a payment that is already fulfilled.
        Plan planned = null;
        RuntimeException planError = null;
        try {
            planned = plan(ck);
        } catch (RuntimeException e) {
            planError = e;
        }
        Plan plan = planned;
        RuntimeException failure = planError;
        Object[] done = tx.execute(s -> {
            Object[] row = Sql.on(db, "SELECT status, provider_payment_id, result_booking_id FROM checkouts WHERE id = $1 FOR UPDATE", ck.id())
                    .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class)}).single();
            if (row[0].equals("paid")) {
                // A parallel confirm or webhook got here first: the same payment gets the same result.
                if (row[2] != null && paymentId.equals(row[1])) return new Object[] {row[2], false, null};
                throw ApiError.conflict("already_paid");
            }
            if (!canSettle((String) row[0])) throw ApiError.conflict("checkout_closed");
            if (failure != null) throw failure;
            UUID bookingId;
            String dbKind;
            String number = null;
            if (plan instanceof Plan.Booking b) {
                bookingId = RequestId.uuidV7();
                number = book(b.prep(), b.body(), ck, bookingId);
                dbKind = "full";
            } else if (plan instanceof Plan.Deposit d) {
                boolean full = BookingCore.takeDeposit(db, cfg, d.booking().id(), d.amount(), seenOn(ck));
                bookingId = d.booking().id();
                dbKind = full ? "full" : "deposit";
            } else {
                Plan.Balance b = (Plan.Balance) plan;
                bookingId = b.booking().id();
                // Points first: paying the balance completes the booking, and its cashback must count them as spent.
                if (ck.points() > 0) PointsRoutes.spend(db, ck.userId(), bookingId, new Won(ck.amount()), ck.points());
                BookingCore.takeBalance(db, b.booking(), b.amount());
                dbKind = "balance";
            }
            // Same transaction as the booking and the payment: a failure rolls everything back (the charge is then refunded).
            if (ck.points() > 0 && !(plan instanceof Plan.Balance)) PointsRoutes.spend(db, ck.userId(), bookingId, new Won(ck.amount()), ck.points());
            BookingCore.recordPayment(db, bookingId, ck.charge(), dbKind, ck.gateway(), paymentId, "checkout:" + ck.id());
            Sql.on(db, "UPDATE checkouts SET status = 'paid', provider_payment_id = $2, result_booking_id = $3 WHERE id = $1", ck.id(), paymentId, bookingId)
                    .update();
            return new Object[] {bookingId, true, number};
        });
        UUID bookingId = (UUID) done[0];
        if (!(Boolean) done[1]) return bookingId;
        Refunds.bestEffort("payment receipt", () -> notify.notify(Recipient.user(ck.userId()), "payment.receipt", "결제가 완료됐어요",
                "결제 내역은 예약 상세에서 확인할 수 있어요", Json.obj("checkout_id", ck.id().toString(), "booking_id", bookingId.toString())));
        TaxInvoiceRoutes.onSettled(db, ck.id(), ck.gateway(), paymentId);
        if (done[2] instanceof String number) BookingCore.afterBookingCreated(notify, bookingId, number);
        else if (ck.kind().equals("deposit")) BookingCore.afterDeposit(notify, chat, BookingRow.load(db, bookingId), ck.amount());
        else if (ck.kind().equals("balance")) BookingCore.afterBalance(notify, chat, BookingRow.load(db, bookingId), ck.amount());
        return bookingId;
    }

    /** Re-runs the slot, date and coupon rules inside the transaction and inserts the booking. Returns its number. */
    private String book(BookingCore.Prepared prep, BookingCore.BookingBody body, CheckoutRow ck, UUID id) {
        Schedule.checkDate(RustTime.todayKst(), body.visitDate());
        Schedule.checkSlot(prep.service().isQuote(), body.startHour());
        BookingCore.lockSlot(db, body.visitDate(), body.startHour(), null);
        malkkeum.domain.pricing.Pricing.PriceBreakdown price = BookingCore.priceFor(db, ck.userId(), prep, body, true);
        if (price.total().value() != ck.amount()) throw ApiError.conflict("price_changed");
        return BookingCore.insertPaid(db, cfg.dataKey(), id, ck.userId(), prep, body, price);
    }

    CheckoutRow loadOwned(UUID user, UUID id) {
        return Sql.on(db, "SELECT " + CHECKOUT_COLS + " FROM checkouts WHERE id = $1 AND user_id = $2", id, user).query((rs, n) -> row(rs)).optional()
                .orElseThrow(ApiError::notFound);
    }

    public Optional<CheckoutRow> findById(UUID id) {
        return Sql.on(db, "SELECT " + CHECKOUT_COLS + " FROM checkouts WHERE id = $1", id).query((rs, n) -> row(rs)).optional();
    }

    /** The checkout a provider payment belongs to: the Toss orderId is the checkout id; the stored payment id covers the rest. */
    public Optional<CheckoutRow> findByPayment(String paymentId) {
        Optional<UUID> id = RustTime.parseUuid(paymentId);
        if (id.isPresent()) {
            Optional<CheckoutRow> ck = findById(id.get());
            if (ck.isPresent()) return ck;
        }
        return Sql.on(db, "SELECT " + CHECKOUT_COLS + " FROM checkouts WHERE provider_payment_id = $1 ORDER BY created_at DESC LIMIT 1", paymentId)
                .query((rs, n) -> row(rs)).optional();
    }

    private void markFailed(UUID id) {
        Sql.on(db, "UPDATE checkouts SET status = 'failed' WHERE id = $1 AND status IN ('pending','awaiting_deposit','expired')", id).update();
    }
}
