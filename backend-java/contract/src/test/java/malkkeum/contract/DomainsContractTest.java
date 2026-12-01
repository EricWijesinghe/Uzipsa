package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/domains.rs over HTTP — Caddy's certificate question answers for aliases only, retiring needs the owner
 * step-up, and the checklist ticks stick. A running server cannot be restarted on another PUBLIC_BASE_URL, so the moved
 * state (new.co.kr, former old.co.kr) is the row domains::startup writes; the startup, CORS and rate-limit cases are
 * the api module's DomainsStartupTest and unit tests.
 */
class DomainsContractTest extends OpsConsoleSuite {
    @BeforeEach
    void moved() {
        Common.exec("INSERT INTO settings (key, value) VALUES ('domains', CAST($1 AS jsonb)) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                "{\"current\":\"new.co.kr\",\"aliases\":[{\"host\":\"old.co.kr\",\"since\":\"2026-11-01T00:00:00Z\"}],\"retired\":[],\"checklist\":{}}");
        // A write through the API drops the cached alias list the way a restart would.
        assertEquals(200, call(app, "PUT", "/v1/admin/domains/checklist/pg_site_url", owner(), Map.of("done", false)).status());
    }

    private int ask(String host) { return call(app, "GET", "/internal/tls-ask?domain=" + host, null, null).status(); }

    private int retire(String token, String host, String stepup) {
        return Common.callOwner(app, "DELETE", "/v1/admin/domains/" + host, token, stepup, null).status();
    }

    @Test
    void tlsAskAnswersForAliasesOnly() {
        assertEquals(200, ask("old.co.kr"));
        assertEquals(200, ask("www.old.co.kr"));
        assertEquals(404, ask("new.co.kr"), "current has its own site block");
        assertEquals(404, ask("evil.example"));
        assertEquals(404, ask("sub.old.co.kr"));
        String owner = owner();
        assertEquals(200, retire(owner, "old.co.kr", stepupOf(owner)));
        assertEquals(404, ask("old.co.kr"), "retired");
        assertEquals(404, ask("www.old.co.kr"));
    }

    @Test
    void retiringNeedsTheOwnerStepUpAndAnAlias() {
        String admin = staff("staff_admin");
        assertEquals(403, retire(admin, "old.co.kr", "123456"), "not the owner");
        String owner = owner();
        assertEquals(403, retire(owner, "old.co.kr", null), "no step-up");
        assertEquals(403, retire(owner, "old.co.kr", "000000"), "an old-style code");
        String code = stepupOf(owner);
        assertEquals(404, retire(owner, "new.co.kr", code), "current is not an alias");
        // The refused alias spent the owner step-up (single use), so the retire needs a fresh one.
        assertEquals(403, retire(owner, "OLD.co.kr", code), "a spent step-up is refused, even after a refused action");
        assertEquals(200, retire(owner, "OLD.co.kr", stepupOf(owner)));
        JsonNode d = Common.JSON.readTree((String) Common.one("SELECT value::text FROM settings WHERE key = 'domains'"));
        assertEquals(0, d.path("aliases").size());
        assertEquals("old.co.kr", d.path("retired").path(0).path("host").asString(null));
        assertEquals(1L, Common.count("SELECT COUNT(*) FROM audit_log WHERE action = 'domains.retire'"));
    }

    @Test
    void theListShowsTheChecklistAndTicksStick() {
        String admin = staff("staff_admin");
        Common.Res doc = call(app, "GET", "/v1/admin/domains", admin, null);
        assertEquals(200, doc.status(), doc.toString());
        assertEquals("new.co.kr", doc.str("current"));
        assertEquals("old.co.kr", doc.body().path("aliases").path(0).path("host").asString(null));
        assertEquals("https://new.co.kr/v1/webhooks/tosspayments", item(doc.body(), "toss_payments_webhook").path("value").asString(null));
        assertEquals(false, item(doc.body(), "toss_payments_webhook").path("done").asBoolean(true));
        assertEquals(403, call(app, "PUT", "/v1/admin/domains/checklist/toss_payments_webhook", admin, Map.of("done", true)).status(),
                "an admin reads the checklist, the developer ticks it");
        String owner = owner();
        doc = call(app, "PUT", "/v1/admin/domains/checklist/toss_payments_webhook", owner, Map.of("done", true));
        assertEquals(200, doc.status());
        assertEquals(true, item(doc.body(), "toss_payments_webhook").path("done").asBoolean(false));
        assertEquals(404, call(app, "PUT", "/v1/admin/domains/checklist/made_up", owner, Map.of("done", true)).status());
        assertEquals(403, call(app, "GET", "/v1/admin/domains", staff("staff_consultant"), null).status());
    }

    private static JsonNode item(JsonNode doc, String id) {
        for (JsonNode i : doc.path("checklist")) if (id.equals(i.path("id").asString(null))) return i;
        throw new AssertionError(id + " missing: " + doc);
    }
}
