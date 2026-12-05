package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Providers;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * What the apps may offer before sign-in: payment methods and optional features.
 * rust: routes/payments.rs::enabled, routes/address.rs::features. Toss issues cash receipts in its own window, so the
 * Uzipsa server has no cash-receipt routes (GET /v1/receipt-options is a 404, as in Rust).
 * Uzipsa edition: Toss Payments is the only gateway, so a method is offered only while the Toss card is on (in dev
 * mode the fake answers every enabled method under the Toss code), and PortOne cash receipts are never offered.
 * Also the admin method switch: rust: payments.rs::{ensure_enabled, admin_list, admin_update}.
 */
@RestController
public class PaymentRoutes {
    private static final String SETTING = "payment_methods";
    /** (code, kind): `billing` methods may be a saved method; `checkout` ones are one-off. rust: payments.rs::METHODS. */
    static final List<String> METHODS = List.of("card", "kakaopay", "naverpay", "tosspay", "payco", "samsungpay", "applepay", "transfer",
            "virtual_account", "phone");

    private final JdbcClient db;
    private final Providers providers;
    private final Guard guard;

    public PaymentRoutes(JdbcClient db, Providers providers, Guard guard) {
        this.db = db;
        this.providers = providers;
        this.guard = guard;
    }

    /** Enabled codes from settings; every method is enabled until an admin changes the list. */
    static List<String> enabledCodes(JdbcClient db) {
        Optional<String> raw = Sql.on(db, "SELECT value FROM settings WHERE key = $1", SETTING).query(String.class).optional();
        if (raw.isEmpty()) return METHODS;
        Object v = SerdeJson.parse(raw.get());
        if (!(v instanceof List<?> l) || !l.stream().allMatch(x -> x instanceof String)) {
            throw ApiError.internal("settings.payment_methods is not a list of strings", null);
        }
        return l.stream().map(String.class::cast).toList();
    }

    /** Methods offered to customers with the gateway each goes to: switched on by an admin and served by a gateway. */
    List<String[]> offered() { return offered(db, providers); }

    static List<String[]> offered(JdbcClient db, Providers providers) {
        Integrations integ = providers.integ();
        List<String[]> out = new ArrayList<>();
        for (String c : enabledCodes(db)) {
            String g = integ.gatewayFor(c);
            if (g == null && providers.dev()) g = Integrations.TOSS;
            if (g != null) out.add(new String[] {c, g});
        }
        return out;
    }

    /** Rejects unknown, switched-off or unserved methods before any intent is created; returns the method's gateway. rust: payments.rs::ensure_enabled. */
    static String ensureEnabled(JdbcClient db, Providers providers, String code) {
        if (!METHODS.contains(code)) throw ApiError.badRequest("invalid_payment_method");
        return offered(db, providers).stream().filter(m -> m[0].equals(code)).map(m -> m[1]).findFirst()
                .orElseThrow(() -> ApiError.badRequest("payment_method_disabled"));
    }

    /** The catalogue kind of each method: `billing` ones a saved method may name, `checkout` ones are one-off. */
    static String kind(String code) {
        return switch (code) {
            case "card", "kakaopay", "naverpay", "tosspay", "payco" -> "billing";
            default -> "checkout";
        };
    }

    private List<Object> adminView() {
        List<String> on = enabledCodes(db);
        Integrations integ = providers.integ();
        List<Object> out = new ArrayList<>();
        for (String code : METHODS) {
            String gateway = integ.gatewayFor(code);
            out.add(Json.obj("code", code, "flow", kind(code), "enabled", on.contains(code), "configured", providers.dev() || gateway != null,
                    "gateway", gateway));
        }
        return out;
    }

    /** rust: payments.rs::admin_list. */
    @GetMapping("/v1/admin/payment-methods")
    public ResponseEntity<byte[]> adminList(HttpServletRequest req) {
        guard.admin(req);
        return Http.json(200, adminView());
    }

    /** {@code #[serde(deny_unknown_fields)]}. */
    @JsonNaming(SnakeCaseStrategy.class)
    record Update(@Req List<String> enabled) {}

    /** rust: payments.rs::admin_update. */
    @PutMapping("/v1/admin/payment-methods")
    public ResponseEntity<byte[]> adminUpdate(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Body.Parsed p = Body.struct(req, Update.class);
        Body.denyUnknown(p, Update.class);
        Update u = Body.bind(p.node(), Update.class);
        p.end();
        // Saving nothing would hide every payment method from customers.
        if (u.enabled().isEmpty()) throw ApiError.badRequest("payment_methods_empty");
        if (u.enabled().stream().anyMatch(c -> !METHODS.contains(c))) throw ApiError.badRequest("invalid_payment_method");
        // Keep catalogue order and drop duplicates so the stored list is canonical.
        List<String> codes = METHODS.stream().filter(u.enabled()::contains).toList();
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = $2, updated_at = now()",
                SETTING, Sql.jsonb(codes)).update();
        Ops.audit(db, "staff", a.id(), "payment_methods.update", SETTING, codes);
        return Http.json(200, adminView());
    }

    /** Card is a saved-card tile while some gateway can save cards; every other method is a one-off checkout. */
    static String flow(String code, boolean cardBilling) { return code.equals("card") && cardBilling ? "billing" : "checkout"; }

    /**
     * `?gateways=tosspayments`: the hosted pages the calling app can open. Apps from before Toss Payments send nothing and
     * open PortOne pages only, so they are offered no method at all. rust: payments.rs::AppGateways::opens.
     */
    static boolean opens(Optional<String> gateways, String gw) {
        return gateways.map(l -> Arrays.stream(l.split(",", -1)).anyMatch(g -> RustStr.trim(g).equals(gw))).orElse(false);
    }

    @GetMapping("/v1/payments/methods")
    public ResponseEntity<byte[]> enabled(HttpServletRequest req) {
        Optional<String> gateways = Query.parse(req.getQueryString()).opt("gateways");
        List<String[]> on = offered();
        String billingGw = providers.integ().billingGateway();
        String billing = billingGw != null && opens(gateways, billingGw) ? billingGw : null;
        List<Object> out = new ArrayList<>();
        for (String code : METHODS) {
            String oneOff = on.stream().filter(m -> m[0].equals(code)).map(m -> m[1]).findFirst().orElse(null);
            if (oneOff == null) continue;
            String flow = flow(code, billing != null);
            String gw = flow.equals("billing") ? billing : oneOff;
            if (opens(gateways, gw)) out.add(Json.obj("code", code, "flow", flow, "gateway", gw));
        }
        return Http.json(200, out);
    }

    /** Optional features the apps switch on when the server can serve them. */
    @GetMapping("/v1/features")
    public ResponseEntity<byte[]> features() {
        Integrations integ = providers.integ();
        return Http.json(200, Json.obj("address_search", integ.jusoConfmKey().isPresent(), "card_billing", integ.billingGateway() != null,
                "pay_now_discounts", malkkeum.api.security.Features.on(db, malkkeum.api.security.Features.PAY_NOW_DISCOUNTS),
                "app_intake", malkkeum.api.security.Features.on(db, malkkeum.api.security.Features.APP_INTAKE)
                        && malkkeum.api.security.Features.on(db, malkkeum.api.security.Features.INTAKE_LINK),
                "booking_timeline", malkkeum.api.security.Features.on(db, malkkeum.api.security.Features.BOOKING_TIMELINE),
                "alias_lookup", malkkeum.api.security.Features.on(db, malkkeum.api.security.Features.ALIAS_LOOKUP),
                "customer_glass", malkkeum.api.security.Features.on(db, malkkeum.api.security.Features.CUSTOMER_GLASS)));
    }
}
