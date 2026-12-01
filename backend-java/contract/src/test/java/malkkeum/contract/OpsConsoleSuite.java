package malkkeum.contract;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.NullNode;

/**
 * Base of the ported console tests (phase 6): the account tables emptied as in {@link AuthSuite}, plus the console
 * tables these tests write, and the Rust tests' helpers (staff_token, make_owner, stepup_of, a keyed send).
 */
abstract class OpsConsoleSuite extends AuthSuite {
    private static final String CONSOLE_TABLES = "host_jobs, campaigns, marketing_sends, analytics_events, client_errors, ops_alerts";

    @BeforeEach
    void freshConsoleTables() {
        Common.exec("SET session_replication_role = replica");
        for (String t : CONSOLE_TABLES.split(",")) Common.exec("DELETE FROM " + t.strip());
        Common.exec("SET session_replication_role = DEFAULT");
        Common.exec("DELETE FROM settings WHERE key IN ('domains', 'app_links', 'ops_alerts')");
    }

    /** common::staff_token: a live staff row and a token for it. */
    static String staff(String role) { return (String) Common.staffToken(role)[0]; }

    static UUID subject(String token) { return UUID.fromString(Common.payload(token).get("sub").asString()); }

    /** The owner admin (enrolled_admin / owner_token in the Rust tests). */
    static String owner() {
        Object[] t = Common.staffToken("staff_admin");
        // One developer row at a time (partial unique index): a later call in the same test takes the flag over.
        Common.exec("UPDATE staff SET is_owner = FALSE WHERE is_owner");
        Common.makeOwner((UUID) t[1]);
        return (String) t[0];
    }

    static String stepupOf(String token) { return Common.stepupFor(token); }

    /** One request with an optional X-Step-Up and Idempotency-Key (host_jobs.rs::send, call_keyed). */
    Common.Res send(String method, String uri, String token, String stepup, String key, Object body) {
        List<String> h = new ArrayList<>();
        if (token != null) h.addAll(List.of("authorization", "Bearer " + token));
        if (stepup != null) h.addAll(List.of("x-step-up", stepup));
        if (key != null) h.addAll(List.of("idempotency-key", key));
        String text = body == null ? null : body instanceof String s ? s : Common.json(body);
        if (text != null) h.addAll(List.of("content-type", "application/json"));
        Target.Response r = app.send(method, uri, text, h.toArray(String[]::new));
        JsonNode parsed;
        try {
            parsed = r.body().length == 0 ? NullNode.getInstance() : Common.JSON.readTree(r.body());
        } catch (RuntimeException e) {
            parsed = NullNode.getInstance();
        }
        return new Common.Res(r.status(), parsed);
    }

    static String env(String name) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? null : v;
    }
}
