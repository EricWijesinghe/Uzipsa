package malkkeum.api.privacy;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Payments;
import malkkeum.api.integrations.Providers;
import malkkeum.api.security.Crypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Saved-card billing keys at rest and at the gateway: the startup seal of legacy plaintext keys and the revoke before a
 * card's local copy is erased. rust: billing_keys.rs::seal_stored and privacy.rs::revoke_billing_key.
 */
@Component
public class BillingKeys {
    private static final Logger LOG = LoggerFactory.getLogger(BillingKeys.class);

    private final JdbcClient db;
    private final Config cfg;
    private final Providers providers;
    private final Payments payments;

    public BillingKeys(JdbcClient db, Config cfg, Providers providers, Payments payments) {
        this.db = db;
        this.cfg = cfg;
        this.providers = providers;
        this.payments = payments;
    }

    /** Seals every live plaintext billing key and fills its digest; v1 rows are skipped, so a rerun changes nothing. */
    // shortcut: runs once at startup only, so a plaintext row written by an old process after that is refused until the
    // next restart; upgrade to lazy sealing on the charge and delete paths if overlap ever happens.
    public static long sealStored(JdbcClient db, byte[] dataKey) {
        record Row(UUID id, String plain) {}
        List<Row> rows = db.sql("SELECT id, billing_key FROM payment_methods WHERE deleted_at IS NULL AND billing_key <> '' AND left(billing_key, 3) <> 'v1:'")
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2))).list();
        long sealed = 0;
        for (Row r : rows) {
            Crypto.SealedBillingKey s = Crypto.sealBillingKey(dataKey, r.plain());
            Sql.on(db, "UPDATE payment_methods SET billing_key = $2, billing_key_digest = $3 WHERE id = $1", r.id(), s.sealed(), s.digest()).update();
            sealed++;
        }
        return sealed;
    }

    /** Stops a saved card at its gateway before the local copy goes; refuses (503) while the key would stay billable. */
    public void revoke(UUID method, String gateway, String stored) {
        // Dev mode saves no gateway keys (the test cards are local rows), so there is nothing to revoke.
        if (cfg.devMode()) return;
        Optional<String> gw = Payments.parseGateway(gateway);
        if (gw.isEmpty()) {
            LOG.warn("billing key on a retired gateway: erased locally, delete it in the gateway console payment_method={} gateway={}", method, gateway);
            return;
        }
        boolean secretSet = providers.integ().tossPayments().map(t -> t.billing()).orElse(false);
        if (!secretSet) {
            LOG.warn("billing key cannot be deleted: the gateway's secret is not configured payment_method={} gateway={}", method, gateway);
            throw ApiError.unavailable("billing_key_delete_failed");
        }
        Optional<String> key = Crypto.openBillingKey(cfg.dataKey(), stored);
        if (key.isEmpty()) {
            LOG.error("saved-card billing key cannot be opened: revoke blocked payment_method={}", method);
            throw ApiError.unavailable("billing_key_delete_failed");
        }
        try {
            payments.deleteBillingKey(gw.get(), key.get());
        } catch (Payments.ProviderError e) {
            throw ApiError.unavailable("billing_key_delete_failed");
        }
    }
}
