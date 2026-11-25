package malkkeum.api.routes;

import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.domain.Serde;
import malkkeum.domain.cancelpolicy.CancelPolicy;
import malkkeum.domain.subscription.Subscription;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The owner's cancellation and subscription rules, public so the apps and website show them before booking.
 * rust: routes/bookings.rs::{load_cancel_policy, public_cancel_policy}, routes/subscriptions.rs::{load_policy, public_policy}.
 */
@RestController
public class PolicyRoutes {
    static final String CANCEL_POLICY_KEY = "cancel_policy";
    static final String SUBSCRIPTION_POLICY_KEY = "subscription_policy";

    private final JdbcClient db;

    public PolicyRoutes(JdbcClient db) { this.db = db; }

    /** A typed policy and whether it is the built-in default. */
    record Loaded<T>(T policy, boolean isDefault) {}

    /** The stored setting as T, or the default; a row that does not decode is a 500. */
    static <T> Loaded<T> load(JdbcClient db, String key, Class<T> type, T fallback) {
        Optional<String> raw = Sql.on(db, "SELECT value FROM settings WHERE key = $1", key).query(String.class).optional();
        if (raw.isEmpty()) return new Loaded<>(fallback, true);
        try {
            return new Loaded<>(Serde.read(raw.get(), type), false);
        } catch (RuntimeException e) {
            throw ApiError.internal("bad setting " + key, e);
        }
    }

    static Loaded<CancelPolicy> loadCancelPolicy(JdbcClient db) {
        return load(db, CANCEL_POLICY_KEY, CancelPolicy.class, CancelPolicy.defaults());
    }

    @GetMapping("/v1/policy/cancellation")
    public ResponseEntity<byte[]> publicCancelPolicy() {
        Loaded<CancelPolicy> p = loadCancelPolicy(db);
        return Http.json(200, Json.obj("policy", SerdeJson.parse(Serde.MAPPER.writeValueAsString(p.policy())), "is_default", p.isDefault()));
    }

    @GetMapping("/v1/policy/subscription")
    public ResponseEntity<byte[]> publicPolicy() {
        Loaded<Subscription.Policy> p = load(db, SUBSCRIPTION_POLICY_KEY, Subscription.Policy.class, Subscription.Policy.DEFAULT);
        return Http.json(200, Json.obj("discount_percent", (long) p.policy().discountPercent(), "is_default", p.isDefault()));
    }
}
