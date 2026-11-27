package malkkeum.api.integrations;

import java.util.UUID;
import malkkeum.api.core.Config;
import malkkeum.api.core.Ops;
import malkkeum.api.integrations.DevPg.PaymentInfo;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The live integration snapshot. Loaded at startup and every 60 s by the settings_refresh job (so other replicas pick
 * up a console save within that period), and at once after a save on this node. A failed refresh keeps the previous
 * snapshot. Without the job (tests, one-off commands) the first use loads it. rust: providers.rs::{integ, dev,
 * billing_ready, set_integrations}, routes/setup.rs::reload.
 */
@Component
public class Providers {
    private static final Logger LOG = LoggerFactory.getLogger(Providers.class);
    /** rust: providers.rs::TOSS_BILLING, the payments.provider code of saved-card charges. */
    public static final String TOSS_BILLING = "tosspayments_billing";
    /** rust: providers.rs::FAKE_DECLINE_KEY. */
    public static final String FAKE_DECLINE_KEY = "fake_decline";

    private final JdbcClient db;
    private final Config cfg;
    private volatile Integrations snapshot;
    private volatile String tossApi = TossPayments.TOSS_API;
    private volatile TossPayments tossClient;

    public Providers(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    /** Sends Toss calls to {@code base} (a test mock) instead of Toss. rust: providers.rs::with_toss_api. */
    public Providers withTossApi(String base) {
        tossApi = base.replaceAll("/+$", "");
        return this;
    }

    String tossBase() { return tossApi; }

    private TossPayments toss() {
        TossPayments t = tossClient;
        if (t == null) {
            synchronized (this) {
                if (tossClient == null) tossClient = new TossPayments(this);
                t = tossClient;
            }
        }
        return t;
    }

    public Config cfg() { return cfg; }

    /** Records a live provider outcome for ops (never in dev mode). rust: providers.rs::observe. */
    public void observe(String integration, String failure) {
        if (!dev()) Ops.record(db, integration, failure);
    }

    /** The Toss MID a `payments.provider` code is charged and refunded on. */
    static TossPayments.Mid tossMid(String provider) {
        return switch (provider) {
            case Integrations.TOSS -> TossPayments.Mid.WINDOW;
            case TOSS_BILLING -> TossPayments.Mid.BILLING;
            default -> null;
        };
    }

    private <T> T observed(java.util.function.Supplier<T> call) {
        try {
            T v = call.get();
            observe(Integrations.TOSS, null);
            return v;
        } catch (ProviderError e) {
            observe(Integrations.TOSS, ProviderError.outcome(e));
            throw e;
        }
    }

    /** One provider payment by our id; the dev fake answers {@code dev:} ids and checkout ids. rust: providers.rs::payment. */
    public PaymentInfo payment(String provider, String paymentId, long devTotal) {
        if (dev()) return DevPg.devPayment(paymentId, devTotal).orElseThrow(ProviderError::notFound);
        TossPayments.Mid mid = tossMid(provider);
        if (mid == null) throw ProviderError.notConfigured("payments");
        return observed(() -> toss().payment(mid, paymentId));
    }

    /** Captures a Toss window payment with the amount we stored. rust: providers.rs::confirm_toss. */
    public PaymentInfo confirmToss(String paymentKey, String orderId, long amount) {
        if (!dev()) return observed(() -> toss().confirm(paymentKey, orderId, amount));
        if (paymentKey.equals("dev:failed")) throw ProviderError.declined("dev_declined");
        return DevPg.devPayment("dev:card", amount).orElseThrow(ProviderError::notFound);
    }

    public void refund(String provider, String txId, long amount) { cancelAt(provider, txId, amount, null); }

    public void refundChecked(String provider, String txId, long amount, long cancellable) { cancelAt(provider, txId, amount, cancellable); }

    private void cancelAt(String provider, String txId, long amount, Long cancellable) {
        TossPayments.Mid mid = tossMid(provider);
        if (mid != null && !dev()) {
            observed(() -> {
                toss().cancel(mid, txId, amount, cancellable);
                return null;
            });
            return;
        }
        if (!dev()) throw ProviderError.notConfigured("payments");
        LOG.info("fake_pg refunded provider={} tx_id={} amount={}", provider, txId, amount);
    }

    /** A saved card as the charge path reads it. rust: providers.rs::SavedCard. */
    public record SavedCard(String gateway, String sealedKey, String customerKey) {}

    /** Charges a saved card once under {@code paymentId}. rust: providers.rs::charge_billing. */
    public String chargeBilling(SavedCard card, long amount, String paymentId, String order, UUID customer) {
        String billingKey = Crypto.openBillingKey(cfg.dataKey(), card.sealedKey()).orElse(null);
        if (billingKey == null) {
            LOG.error("saved-card billing key cannot be opened: charge refused customer={} payment_id={}", customer, paymentId);
            throw ProviderError.declined("billing_key_unreadable");
        }
        if (!dev()) {
            if (card.customerKey() == null) throw ProviderError.declined("billing_key_not_bound");
            return observed(() -> toss().chargeBilling(billingKey, card.customerKey(), paymentId, amount, order));
        }
        if (billingKey.equals(FAKE_DECLINE_KEY)) throw ProviderError.declined("card_declined");
        LOG.info("fake_pg billed amount={} payment_id={}", amount, paymentId);
        return "tx_" + Codec.hex(Codec.random(12));
    }

    /** Every Toss transaction in the window on one MID. rust: toss_payments::transactions (not observed, as in Rust). */
    public java.util.List<TossPayments.ProviderPayment> tossTransactions(TossPayments.Mid mid, String start, String end) {
        return toss().transactions(mid, start, end);
    }

    public Integrations integ() {
        Integrations s = snapshot;
        if (s != null) return s;
        synchronized (this) {
            if (snapshot == null) snapshot = Integrations.load(db, cfg);
            return snapshot;
        }
    }

    /** Loads the keys again and switches to them; on a database error the previous snapshot stays and the error is thrown. */
    public void refresh() {
        Integrations fresh = Integrations.load(db, cfg);
        snapshot = fresh;
    }

    /** Called after a console save so this node switches keys at once. */
    public void reload() { snapshot = null; }

    /** Switches to these keys at once (rust: set_integrations); a later refresh or reload reads the database again. */
    public void setIntegrations(Integrations integ) { snapshot = integ; }

    /** Points the Toss calls at another base URL (a test fake). rust: providers.rs::with_toss_api. */
    public void withTossApi(String base) { tossApi = base.replaceAll("/+$", ""); }

    /** Where Toss calls go: the real API unless a test pointed them elsewhere. rust: providers.rs::toss_target. */
    public String tossBase() { return tossApi; }

    /** Feeds the status page and alert rules ({@code failure} null for success). Live traffic only: dev fakes never count. */
    public void observe(String integration, String failure) {
        if (!dev()) malkkeum.api.core.Ops.record(db, integration, failure);
    }

    /** Dev mode: every provider call is answered by the in-process fake. */
    public boolean dev() { return cfg.devMode(); }

    /** Whether some gateway can save cards. */
    public boolean billingReady() { return integ().billingGateway() != null; }
}
