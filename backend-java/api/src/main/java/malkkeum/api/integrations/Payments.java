package malkkeum.api.integrations;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Ops;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The payment gateway calls of the saved-card, lookup and refund paths: Toss Payments, or the in-process fake in dev
 * mode. rust: providers.rs (ProviderError, Gateway, SavedCard, PaymentInfo, outcome, issue_billing_key, charge_billing,
 * delete_billing_key, refund, refund_checked, payment, observe) and providers/dev_pg.rs::dev_payment.
 */
@Component
public class Payments {
    private static final Logger LOG = LoggerFactory.getLogger(Payments.class);
    /** Gateway code (and `payments.provider`) of Toss one-time payments, on the window MID. */
    public static final String TOSS = Integrations.TOSS;
    /** `payments.provider` of a saved-card charge through Toss: made on the 자동결제 (billing) MID. */
    public static final String TOSS_BILLING = "tosspayments_billing";
    /** `payments.provider` from before Toss-only; no call reaches PortOne any more. */
    public static final String PORTONE = "portone";
    /** Billing key that the fake gateway always declines, for testing failure UX. */
    public static final String FAKE_DECLINE_KEY = "fake_decline";
    private static final int RANDOM_ID_BYTES = 12;
    private static final java.util.List<String> DEV_METHODS = java.util.List.of("card", "kakaopay", "naverpay", "tosspay", "transfer", "virtual_account");

    /** rust: providers.rs::ProviderError. */
    public static final class ProviderError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public enum Kind { DECLINED, NOT_CONFIGURED, UPSTREAM, NOT_FOUND }

        private final Kind kind;
        private final String detail;

        private ProviderError(Kind kind, String detail) {
            super(switch (kind) {
                case DECLINED -> "declined: " + detail;
                case NOT_CONFIGURED -> "provider not configured: " + detail;
                case UPSTREAM -> "provider request failed: " + detail;
                case NOT_FOUND -> "not found";
            }, null, false, false);
            this.kind = kind;
            this.detail = detail;
        }

        public static ProviderError declined(String code) { return new ProviderError(Kind.DECLINED, code); }
        public static ProviderError notConfigured(String what) { return new ProviderError(Kind.NOT_CONFIGURED, what); }
        public static ProviderError upstream(String cause) { return new ProviderError(Kind.UPSTREAM, cause); }
        public static ProviderError notFound() { return new ProviderError(Kind.NOT_FOUND, null); }

        public Kind kind() { return kind; }
        public String detail() { return detail; }

        /** rust: `impl From<ProviderError> for ApiError`. */
        public ApiError toApi() {
            return switch (kind) {
                case DECLINED -> ApiError.paymentFailed(detail);
                case NOT_FOUND -> ApiError.notFound();
                case NOT_CONFIGURED -> ApiError.unavailable("provider_not_configured");
                case UPSTREAM -> {
                    LOG.warn("provider request failed cause={}", detail);
                    yield ApiError.unavailable("provider_unreachable");
                }
            };
        }
    }

    /** What the gateway says about one payment (amount in won); {@code cancelled} is -1 when it reports none. */
    public record PaymentInfo(String status, long total, long cancelled, String currency, Object method) {}

    /** A saved card as stored: its gateway code, the sealed key and Toss's customerKey. */
    public record SavedCard(String gateway, String sealedKey, String customerKey) {
        /** `payments.provider` of this card's charges: Toss bills on its own MID. rust: Gateway::billing_provider. */
        public String billingProvider() { return TOSS_BILLING; }
    }

    private final Providers providers;
    private final Config cfg;
    private final JdbcClient db;
    private final TossPayments toss;

    @org.springframework.beans.factory.annotation.Autowired
    public Payments(Providers providers, Config cfg, JdbcClient db) {
        this(providers, cfg, db, new TossPayments(providers, TossPayments.TOSS_API));
    }

    /** With the Toss calls sent to {@code toss} (tests point it at a fake). rust: Providers::with_toss_api. */
    public Payments(Providers providers, Config cfg, JdbcClient db, TossPayments toss) {
        this.providers = providers;
        this.cfg = cfg;
        this.db = db;
        this.toss = toss;
    }

    /** Whether {@code provider} names a gateway this server no longer connects to. */
    public static boolean retiredGateway(String provider) { return PORTONE.equals(provider); }

    /** The gateway a stored code names; only Toss parses (rows of an older release say `portone`). rust: Gateway::parse. */
    public static Optional<String> parseGateway(String code) { return TOSS.equals(code) ? Optional.of(TOSS) : Optional.empty(); }

    /** The Toss MID a stored provider code was charged on; null for any other provider. */
    static TossPayments.Mid tossMid(String provider) {
        if (TOSS.equals(provider)) return TossPayments.Mid.WINDOW;
        if (TOSS_BILLING.equals(provider)) return TossPayments.Mid.BILLING;
        return null;
    }

    /** The ops health code of a result: a decline or a missing payment means the provider answered. rust: outcome. */
    static String outcome(ProviderError e) {
        if (e == null) return null;
        return switch (e.kind()) {
            case DECLINED, NOT_FOUND -> null;
            case NOT_CONFIGURED -> "not_configured";
            case UPSTREAM -> "provider_error";
        };
    }

    private void observe(ProviderError e) {
        if (!providers.dev()) Ops.record(db, TOSS, outcome(e));
    }

    private <T> T observed(java.util.function.Supplier<T> call) {
        try {
            T v = call.get();
            observe(null);
            return v;
        } catch (ProviderError e) {
            observe(e);
            throw e;
        }
    }

    static String randomId(String prefix) { return prefix + "_" + Codec.hex(Codec.random(RANDOM_ID_BYTES)); }

    /** The card-auth result exchanged for a reusable billing key bound to the customerKey {@code issue}. Dev fakes it. */
    public String issueBillingKey(String gateway, String authKey, String issue) {
        if (!providers.dev()) return observed(() -> toss.issueBillingKey(authKey, issue));
        if (authKey.equals(FAKE_DECLINE_KEY)) return FAKE_DECLINE_KEY;
        return randomId("bk");
    }

    /** Charges a saved card once; opens the sealed key first. Dev fakes it; FAKE_DECLINE_KEY declines. Returns the tx id. */
    public String chargeBilling(SavedCard card, long amount, String paymentId, String order, UUID customer) {
        Optional<String> key = Crypto.openBillingKey(cfg.dataKey(), card.sealedKey());
        if (key.isEmpty()) {
            LOG.error("saved-card billing key cannot be opened: charge refused customer={} payment_id={}", customer, paymentId);
            throw ProviderError.declined("billing_key_unreadable");
        }
        if (!providers.dev()) {
            if (card.customerKey() == null) throw ProviderError.declined("billing_key_not_bound");
            return observed(() -> toss.chargeBilling(key.get(), card.customerKey(), paymentId, amount, order));
        }
        if (key.get().equals(FAKE_DECLINE_KEY)) throw ProviderError.declined("card_declined");
        LOG.info("fake_pg billed amount={} payment_id={}", amount, paymentId);
        return randomId("tx");
    }

    /** Stops a saved card at its gateway. Takes the opened key. */
    public void deleteBillingKey(String gateway, String key) {
        observed(() -> {
            toss.deleteBillingKey(key);
            return null;
        });
    }

    /** Refunds (or cancels) a payment at the gateway that took it. */
    public void refund(String provider, String txId, long amount) { cancelAt(provider, txId, amount, null); }

    /** A refund that only goes through while the gateway's cancellable balance is still {@code cancellable}. */
    public void refundChecked(String provider, String txId, long amount, long cancellable) { cancelAt(provider, txId, amount, cancellable); }

    private void cancelAt(String provider, String txId, long amount, Long cancellable) {
        TossPayments.Mid mid = tossMid(provider);
        if (mid != null && !providers.dev()) {
            observed(() -> {
                toss.cancel(mid, txId, amount, cancellable);
                return null;
            });
            return;
        }
        if (!providers.dev()) throw ProviderError.notConfigured("payments");
        LOG.info("fake_pg refunded provider={} tx_id={} amount={}", provider, txId, amount);
    }

    /** A payment at the gateway {@code provider} names. Dev fakes only `dev:` ids and checkout ids, priced at {@code devTotal}. */
    public PaymentInfo payment(String provider, String paymentId, long devTotal) {
        if (providers.dev()) return devPayment(paymentId, devTotal).orElseThrow(ProviderError::notFound);
        TossPayments.Mid mid = tossMid(provider);
        if (mid == null) throw ProviderError.notConfigured("payments");
        return observed(() -> toss.payment(mid, paymentId));
    }

    static Optional<String> devMethod(String id) {
        return id.startsWith("dev:") && DEV_METHODS.contains(id.substring(4)) ? Optional.of(id.substring(4)) : Optional.empty();
    }

    /** rust: dev_pg.rs::dev_payment. */
    public static Optional<PaymentInfo> devPayment(String id, long total) {
        String status;
        Object method;
        switch (id) {
            case "dev:paid" -> {
                status = "PAID";
                method = Map.of("type", "PaymentMethodEasyPay");
            }
            case "dev:card" -> {
                status = "PAID";
                method = Map.of("type", "PaymentMethodCard");
            }
            case "dev:va", "dev:virtual_account" -> {
                status = "VIRTUAL_ACCOUNT_ISSUED";
                method = Map.of("type", "PaymentMethodVirtualAccount", "bank", "KOOKMIN", "accountNumber", "123-456-789012");
            }
            case "dev:failed" -> {
                status = "FAILED";
                method = Map.of();
            }
            case "dev:cancelled" -> {
                status = "CANCELLED";
                method = Map.of();
            }
            default -> {
                if (devMethod(id).isPresent()) {
                    status = "PAID";
                    method = Map.of("type", "PaymentMethodEasyPay", "easyPayProvider", id.substring(4));
                } else if (malkkeum.api.core.RustTime.parseUuid(id).isPresent()) {
                    status = "PAID";
                    method = Map.of("type", "PaymentMethodCard");
                } else {
                    return Optional.empty();
                }
            }
        }
        return Optional.of(new PaymentInfo(status, total, 0, "KRW", method));
    }
}
