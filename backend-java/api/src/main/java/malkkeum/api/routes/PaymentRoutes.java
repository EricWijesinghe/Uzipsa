package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Providers;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the apps may offer before sign-in: payment methods, receipt options, optional features.
 * rust: routes/payments.rs::enabled, routes/cash_receipts.rs::options, routes/address.rs::features.
 * Uzipsa edition: Toss Payments is the only gateway, so a method is offered only while the Toss card is on (in dev
 * mode the fake answers every enabled method under the Toss code), and PortOne cash receipts are never offered.
 */
@RestController
public class PaymentRoutes {
    private static final String SETTING = "payment_methods";
    /** (code, kind): `billing` methods may be a saved method; `checkout` ones are one-off. rust: payments.rs::METHODS. */
    static final List<String> METHODS = List.of("card", "kakaopay", "naverpay", "tosspay", "payco", "samsungpay", "applepay", "transfer",
            "virtual_account", "phone");

    private final JdbcClient db;
    private final Providers providers;

    public PaymentRoutes(JdbcClient db, Providers providers) {
        this.db = db;
        this.providers = providers;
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
    List<String[]> offered() {
        Integrations integ = providers.integ();
        List<String[]> out = new ArrayList<>();
        for (String c : enabledCodes(db)) {
            String g = integ.gatewayFor(c);
            if (g == null && providers.dev()) g = Integrations.TOSS;
            if (g != null) out.add(new String[] {c, g});
        }
        return out;
    }

    /** Card is a saved-card tile while some gateway can save cards; every other method is a one-off checkout. */
    static String flow(String code, boolean cardBilling) { return code.equals("card") && cardBilling ? "billing" : "checkout"; }

    /** `?gateways=a,b`: an app opens PortOne pages always (pre-Toss apps send nothing) and others only when listed. */
    static boolean opens(Optional<String> gateways, String gw) {
        return gw.equals("portone") || gateways.map(l -> Arrays.stream(l.split(",", -1)).anyMatch(g -> RustStr.trim(g).equals(gw))).orElse(false);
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

    /** Whether the app should offer receipt options. Carries no customer data, so it needs no login. */
    @GetMapping("/v1/receipt-options")
    public ResponseEntity<byte[]> receiptOptions() {
        return Http.json(200, Map.of("cash_receipts", false));
    }

    /** Optional features the apps switch on when the server can serve them. */
    @GetMapping("/v1/features")
    public ResponseEntity<byte[]> features() {
        Integrations integ = providers.integ();
        return Http.json(200, Json.obj("address_search", integ.jusoConfmKey().isPresent(), "card_billing", integ.billingGateway() != null));
    }
}
