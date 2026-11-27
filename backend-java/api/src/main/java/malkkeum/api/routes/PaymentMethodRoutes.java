package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Payments;
import malkkeum.api.integrations.Providers;
import malkkeum.api.privacy.BillingKeys;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The customer's saved cards (Toss 자동결제): registration ticket, list, register, delete with the gateway revoke.
 * rust: routes/me.rs::{billing_setup, list_methods, register_method, delete_method}.
 */
@RestController
public class PaymentMethodRoutes {
    static final int MAX_NAME_LEN = 40;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Providers providers;
    private final Payments payments;
    private final BillingKeys billingKeys;
    private final Config cfg;

    public PaymentMethodRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, Providers providers, Payments payments, BillingKeys billingKeys,
            Config cfg) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
        this.providers = providers;
        this.payments = payments;
        this.billingKeys = billingKeys;
        this.cfg = cfg;
    }

    private static Map<String, Object> method(java.sql.ResultSet rs) throws java.sql.SQLException {
        return Json.obj("id", rs.getObject(1, UUID.class).toString(), "provider", rs.getString(2), "display_name", rs.getString(3), "created_at",
                rs.getObject(4, OffsetDateTime.class).toInstant().toString());
    }

    /** What the app needs to open the card registration page; {@code enabled: false} while no gateway can save cards. */
    @GetMapping("/v1/me/payment-methods/setup")
    public ResponseEntity<byte[]> billingSetup(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        Optional<String> gateways = Query.parse(req.getQueryString()).opt("gateways");
        Integrations integ = providers.integ();
        String gw = integ.billingGateway();
        if (gw == null || !PaymentRoutes.opens(gateways, gw)) return Http.json(200, Map.of("enabled", false));
        // Single use, 30 minutes. Random (v4): Toss binds the card to it as the customerKey, which must not be guessable.
        UUID issue = Sql.on(db, "INSERT INTO billing_issues (id, user_id, expires_at) VALUES ($1, $2, now() + interval '30 minutes') RETURNING id",
                UUID.randomUUID(), a.id()).query(UUID.class).single();
        String card = integ.tossPayments().map(Integrations.TossPayments::billingClientKey).orElse(null);
        java.util.Map<String, Object> channels = new java.util.HashMap<>();
        channels.put("card", card);
        return Http.json(200, Json.obj("enabled", true, "gateway", gw, "channels", channels, "issue_id", issue.toString(), "customer_id", a.id().toString()));
    }

    @GetMapping("/v1/me/payment-methods")
    public ResponseEntity<byte[]> listMethods(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        List<Map<String, Object>> rows = Sql.on(db,
                "SELECT id, provider, display_name, created_at FROM payment_methods WHERE user_id = $1 AND deleted_at IS NULL ORDER BY created_at", a.id())
                .query((rs, n) -> method(rs)).list();
        return Http.json(200, rows);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record RegisterMethod(@Req String provider, @Req String authKey, @Req String displayName) {}

    @PostMapping("/v1/me/payment-methods")
    public ResponseEntity<byte[]> registerMethod(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        Body.Parsed p = Body.struct(req, RegisterMethod.class);
        RegisterMethod r = Body.bind(p.node(), RegisterMethod.class);
        p.end();
        // Toss 자동결제 saves cards only.
        if (!r.provider().equals("card") || r.displayName().codePointCount(0, r.displayName().length()) > MAX_NAME_LEN) {
            throw ApiError.badRequest("invalid_payment_method");
        }
        String gw = providers.integ().billingGateway();
        if (gw == null && providers.dev()) gw = Payments.TOSS;
        if (gw == null) throw ApiError.unavailable("provider_not_configured");
        String gateway = gw;
        Map<String, Object> row = tx.execute(s -> {
            // Newest open ticket of this customer, locked and consumed with the insert.
            UUID issue = Sql.on(db,
                    "SELECT id FROM billing_issues WHERE user_id = $1 AND consumed_at IS NULL AND expires_at > now() ORDER BY created_at DESC LIMIT 1 FOR UPDATE",
                    a.id()).query(UUID.class).optional().orElseThrow(() -> ApiError.badRequest("billing_issue_expired"));
            String key;
            try {
                key = payments.issueBillingKey(gateway, r.authKey(), issue.toString());
            } catch (Payments.ProviderError e) {
                throw ApiError.paymentFailed(e.getMessage());
            }
            Sql.on(db, "UPDATE billing_issues SET consumed_at = now() WHERE id = $1", issue).update();
            Crypto.SealedBillingKey sealed = Crypto.sealBillingKey(cfg.dataKey(), key);
            return Sql.on(db, """
                    INSERT INTO payment_methods (user_id, provider, billing_key, billing_key_digest, display_name, gateway, customer_key)
                             VALUES ($1,$2,$3,$4,$5,$6,$7) RETURNING id, provider, display_name, created_at""",
                    a.id(), r.provider(), sealed.sealed(), sealed.digest(), r.displayName(), gateway, issue.toString()).query((rs, n) -> method(rs)).single();
        });
        return Http.json(200, row);
    }

    @DeleteMapping("/v1/me/payment-methods/{id}")
    public ResponseEntity<byte[]> deleteMethod(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = AuthRoutes.pathUuid(idText);
        record Stored(String key, String gateway) {}
        Optional<Stored> stored = Sql.on(db, "SELECT billing_key, gateway FROM payment_methods WHERE id = $1 AND user_id = $2 AND billing_key <> ''", id, a.id())
                .query((rs, n) -> new Stored(rs.getString(1), rs.getString(2))).optional();
        // The gateway key is revoked before the local copy is erased: if the gateway refuses, the card stays on file to retry.
        stored.ifPresent(s -> billingKeys.revoke(id, s.gateway(), s.key()));
        Sql.on(db, "UPDATE payment_methods SET deleted_at = now(), billing_key = '', billing_key_digest = NULL WHERE id = $1 AND user_id = $2", id, a.id())
                .update();
        return Http.json(200, Json.obj("ok", true));
    }
}
