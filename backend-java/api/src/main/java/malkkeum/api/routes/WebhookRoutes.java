package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.DevPg.PaymentInfo;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.ProviderError;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.TossWebhook;
import malkkeum.api.routes.CheckoutRoutes.CheckoutRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Toss Payments callbacks: payment status changes, virtual-account deposits and payout events. Events never move money
 * on their own: the payment is re-read from Toss with our secret key. A cancellation made outside the app is recorded
 * at the amount Toss reports, with one dispute row and one staff case per cumulative amount (the webhook ledger).
 * rust: routes/webhooks.rs.
 */
@RestController
public class WebhookRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(WebhookRoutes.class);
    /** Dispute kinds of a cancellation Toss reports. The names are the ones stored in disputes.kind since the first release. */
    static final List<String> CANCEL_EVENTS = List.of("Transaction.Cancelled", "Transaction.PartialCancelled");
    /** The gateway's name in staff case summaries. */
    static final String TOSS_NAME = "Toss Payments";

    /** Starts one payout sync pass now (rust: payout_sync::kick); repeats coalesce. Implemented by the payout job. */
    public interface PayoutKick {
        void kick();
    }

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Providers providers;
    private final CheckoutRoutes checkouts;
    private final ObjectProvider<PayoutKick> payoutKick;

    public WebhookRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Providers providers, CheckoutRoutes checkouts,
            ObjectProvider<PayoutKick> payoutKick) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.providers = providers;
        this.checkouts = checkouts;
        this.payoutKick = payoutKick;
    }

    /** How a Toss Payments webhook is let in. */
    public enum TossGate {
        /** 보안 키 set and the header present: the signature must verify. */
        VERIFY,
        /** Accept as a hint (the handlers re-read the payment with our secret). */
        HINT,
        /** Production with no Toss card: refuse. */
        UNAVAILABLE
    }

    public static TossGate tossGate(boolean devMode, boolean configured, boolean securityKey, boolean signed) {
        if (configured) return securityKey && signed ? TossGate.VERIFY : TossGate.HINT;
        return devMode ? TossGate.HINT : TossGate.UNAVAILABLE;
    }

    /** What a Toss payment event is about: the orderId and, for a cancellation hint, the dispute kind (null otherwise). */
    public record TossEvent(String order, String cancelKind) {}

    /** Null for events about no payment. DEPOSIT_CALLBACK has no eventType and carries orderId at the top level. */
    public static TossEvent tossEvent(Object v) {
        Object kind = Json.at(v, "eventType");
        String k = kind instanceof String s ? s : null;
        if (kind != null && !"PAYMENT_STATUS_CHANGED".equals(k) && !"DEPOSIT_CALLBACK".equals(k)) return null;
        String order = Json.str(v, "data", "orderId");
        if (order == null) order = Json.str(v, "orderId");
        if (order == null) return null;
        String status = Json.str(v, "data", "status");
        if (status == null) status = Json.str(v, "status");
        String cancel = switch (status == null ? "" : status) {
            case "CANCELED" -> CANCEL_EVENTS.get(0);
            case "PARTIAL_CANCELED" -> CANCEL_EVENTS.get(1);
            default -> null;
        };
        return new TossEvent(order, cancel);
    }

    /** axum HeaderValue::to_str: visible ASCII (and tab) only, else the empty string. */
    static String header(HttpServletRequest req, String name) {
        String v = req.getHeader(name);
        if (v == null) return "";
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c != '\t' && (c < ' ' || c > '~')) return "";
        }
        return v;
    }

    /**
     * Toss Payments PAYMENT_STATUS_CHANGED and DEPOSIT_CALLBACK. The payment is always re-read with our secret key, so a
     * forged body can at most cause one lookup. A 5xx makes Toss retry.
     */
    @PostMapping("/v1/webhooks/tosspayments")
    public ResponseEntity<byte[]> tossPayments(HttpServletRequest req) {
        byte[] body = Body.bytes(req, Body.JSON_BODY_LIMIT);
        Optional<Integrations.TossPayments> toss = providers.integ().tossPayments();
        String key = toss.flatMap(Integrations.TossPayments::securityKey).orElse(null);
        String signature = header(req, TossWebhook.SIGNATURE_HEADER);
        switch (tossGate(cfg.devMode(), toss.isPresent(), key != null, !signature.isEmpty())) {
            case VERIFY -> {
                if (!TossWebhook.verify(key, header(req, TossWebhook.TRANSMISSION_TIME_HEADER), signature, body)) {
                    LOG.warn("tosspayments webhook rejected: bad signature");
                    providers.observe("tosspayments_webhook", "bad_signature");
                    throw ApiError.unauthorized();
                }
                providers.observe("tosspayments_webhook", null);
            }
            case HINT -> { }
            case UNAVAILABLE -> throw ApiError.unavailable("provider_not_configured");
        }
        // serde_json::from_slice: malformed UTF-8 or JSON is the same refusal.
        if (!utf8(body)) throw ApiError.badRequest("invalid_event");
        Object event;
        try {
            event = SerdeJson.parse(new String(body, java.nio.charset.StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw ApiError.badRequest("invalid_event");
        }
        TossEvent e = tossEvent(event);
        if (e != null && e.cancelKind() != null) syncCancellation(List.of(Integrations.TOSS, Providers.TOSS_BILLING), e.order(), e.cancelKind());
        else if (e != null) handlePayment(e.order());
        return Http.json(200, Json.obj("ok", true));
    }

    private static boolean utf8(byte[] b) {
        try {
            java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b));
            return true;
        } catch (java.nio.charset.CharacterCodingException e) {
            return false;
        }
    }

    /** Toss payout.changed / seller.changed, signed with the payout 보안 키. A verified event only kicks the payout sync. */
    @PostMapping("/v1/webhooks/toss")
    public ResponseEntity<byte[]> toss(HttpServletRequest req) {
        byte[] body = Body.bytes(req, Body.JSON_BODY_LIMIT);
        Optional<String> key = Integrations.payoutSecurityKey(db, cfg);
        if (key.isPresent()) {
            boolean verified = TossWebhook.verify(key.get(), header(req, TossWebhook.TRANSMISSION_TIME_HEADER), header(req, TossWebhook.SIGNATURE_HEADER), body);
            if (!verified) {
                LOG.warn("toss webhook rejected: bad signature");
                providers.observe("toss_webhook", "bad_signature");
                throw ApiError.unauthorized();
            }
            providers.observe("toss_webhook", null);
        } else if (cfg.devMode()) {
            LOG.warn("unsigned toss webhook accepted: DEV_MODE without a payout security key");
        } else {
            throw ApiError.unavailable("provider_not_configured");
        }
        PayoutKick kick = payoutKick.getIfAvailable();
        if (kick != null) kick.kick();
        else LOG.info("payout webhook received; no payout sync in this build");
        return ResponseEntity.ok().build();
    }

    /** What a provider cancellation changes: null when unchanged (our own refund or a replay), else the external status. */
    static String planCancellation(long amount, long recorded, long providerCancelled) {
        if (providerCancelled < 0 || providerCancelled > amount) {
            throw ApiError.internal("gateway cancelled amount " + providerCancelled + " does not fit the payment", null);
        }
        if (providerCancelled <= recorded) return null;
        return providerCancelled == amount ? "refunded" : "partially_refunded";
    }

    /**
     * Records a cancellation at the amount Toss reports, so a replay sets the same values again. A cancel the app already
     * recorded changes nothing. Any other cancel opens a dispute and a staff case once per cumulative cancelled amount.
     */
    void syncCancellation(List<String> providerCodes, String paymentId, String kind) {
        String[] codes = providerCodes.toArray(String[]::new);
        tx.executeWithoutResult(s -> {
            // Booking, then payment: the order apply_cancel and the refund paths lock in, so the two cannot deadlock.
            Optional<UUID> booking = Sql.on(db,
                    "SELECT b.id FROM bookings b JOIN payments p ON p.booking_id = b.id WHERE p.provider = ANY($2) AND p.provider_tx_id = $1 FOR UPDATE OF b",
                    paymentId, codes).query(UUID.class).optional();
            if (booking.isEmpty()) {
                LOG.info("gateway cancellation for a payment with no booking payment_id={}", paymentId);
                return;
            }
            // Locked until commit: a refund the app is making right now is recorded before this reads the amount.
            Optional<Object[]> row = Sql.on(db,
                    "SELECT id, amount, refunded_amount, provider FROM payments WHERE provider = ANY($2) AND provider_tx_id = $1 FOR UPDATE", paymentId, codes)
                    .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(3), rs.getString(4)}).optional();
            if (row.isEmpty()) return;
            UUID payment = (UUID) row.get()[0];
            long amount = (Long) row.get()[1];
            long recorded = (Long) row.get()[2];
            String provider = (String) row.get()[3];
            long cancelled;
            try {
                cancelled = providers.payment(provider, paymentId, amount).cancelled();
            } catch (ProviderError e) {
                if (e.is(ProviderError.Kind.NOT_FOUND)) {
                    LOG.warn("gateway cancellation for a payment the gateway does not know payment_id={} provider={}", paymentId, provider);
                    return;
                }
                throw e.api();
            }
            String status = planCancellation(amount, recorded, cancelled);
            if (status == null) return;
            recordExternalCancel(payment, booking.get(), kind, cancelled, status);
        });
    }

    private void recordExternalCancel(UUID payment, UUID booking, String kind, long cancelled, String status) {
        Sql.on(db, "UPDATE payments SET refunded_amount = $2, status = $3 WHERE id = $1", payment, cancelled, status).update();
        if (status.equals("refunded")) TaxInvoices.cancelForRefundedPayment(db, payment, "system", null);
        String key = payment + ":" + cancelled;
        Optional<UUID> opened = Sql.on(db,
                "INSERT INTO disputes (payment_id, provider_tx_id, kind) VALUES ($1, $2, $3) ON CONFLICT (provider_tx_id) DO NOTHING RETURNING id", payment, key, kind)
                .query(UUID.class).optional();
        if (opened.isPresent()) {
            Cases.insert(db, Cases.NewCase.provider(booking, "Refunded in the " + TOSS_NAME + " console, outside the app. Check the booking and its payout."));
        }
    }

    /** Settles the checkout a payment event is about (a Toss orderId is the checkout id). Unknown payments are ignored. */
    void handlePayment(String paymentId) {
        Optional<CheckoutRow> found = checkouts.findByPayment(paymentId);
        if (found.isEmpty()) {
            LOG.info("payment event for an unknown checkout payment_id={}", paymentId);
            return;
        }
        CheckoutRow ck = found.get();
        if (ck.status().equals("paid")) {
            depositReversed(ck, paymentId);
            return;
        }
        try {
            checkouts.settle(ck, paymentId);
        } catch (ApiError e) {
            // Retry later: Toss re-sends on a 5xx. Business refusals are handled inside settle.
            if (e.status() == 500 || e.status() == 503) throw e;
            LOG.warn("gateway payment not fulfilled checkout={}: {}", ck.id(), e.code());
        }
    }

    /**
     * A paid Toss checkout called about again: 입금 오류 moves a virtual-account deposit from DONE back to
     * WAITING_FOR_DEPOSIT. The booking stays (staff decide); one case per order, and the owner is alerted.
     */
    private void depositReversed(CheckoutRow ck, String order) {
        PaymentInfo info;
        try {
            info = providers.payment(ck.gateway(), order, ck.charge());
        } catch (ProviderError e) {
            if (e.is(ProviderError.Kind.NOT_FOUND)) return;
            throw e.api();
        }
        if (!info.status().equals("VIRTUAL_ACCOUNT_ISSUED")) return;
        String summary = "The virtual-account deposit for order " + order + " was reversed at " + TOSS_NAME
                + " (deposit error): the booking is marked paid with no money behind it. Check the payment in the " + TOSS_NAME
                + " console and contact the customer.";
        tx.executeWithoutResult(s -> {
            Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext($1))", "deposit_reversed:" + order).query((rs, n) -> 0).list();
            if (!Cases.disputeOpen(db, summary)) Cases.insert(db, Cases.NewCase.provider(ck.resultBookingId(), summary));
        });
        LOG.error("virtual-account deposit reversed after the booking was paid checkout={} order={}", ck.id(), order);
        Ops.record(db, "payment_stuck", "deposit_reversed");
    }
}
