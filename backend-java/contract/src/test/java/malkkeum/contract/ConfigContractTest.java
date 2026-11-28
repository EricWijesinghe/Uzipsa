package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** GET /v1/config (routes/config.rs::public_config) and the x-brand-version stamp (config::enforce). */
class ConfigContractTest {
    private static final String HEX16 = "[0-9a-f]{16}";
    private final Target t = Target.underTest();

    @Test
    @SuppressWarnings("unchecked")
    void publicConfigHasTheDocumentedShape() {
        Target.Response r = t.get("/v1/config");
        assertEquals(200, r.status(), r.text());
        assertEquals("application/json", r.header("content-type"));
        assertEquals("public, max-age=30", r.header("cache-control"));
        Map<String, Object> d = r.object();
        assertEquals(Set.of("api_base", "app_versions", "booking", "brand_version", "flags", "install_id", "maintenance", "providers"), d.keySet());
        Map<String, Object> booking = (Map<String, Object>) d.get("booking");
        assertEquals(Set.of("consult_first", "max_open_requests", "payment_request_hours", "visit_hour_end", "visit_hour_start"), booking.keySet());
        assertTrue(booking.get("consult_first") instanceof Boolean);
        Map<String, Object> flags = (Map<String, Object>) d.get("flags");
        assertEquals(Set.of("booking", "chat", "payments"), flags.keySet());
        flags.values().forEach(v -> assertTrue(v instanceof Boolean));
        Map<String, Object> m = (Map<String, Object>) d.get("maintenance");
        assertEquals(Set.of("message", "on"), m.keySet());
        assertTrue(m.get("on") instanceof Boolean && m.get("message") instanceof String);
        assertTrue(d.get("app_versions") instanceof Map);
        assertTrue(d.get("providers") instanceof List);
        assertTrue(((String) d.get("install_id")).matches(HEX16));
        assertTrue(((String) d.get("brand_version")).matches(HEX16));
        assertFalse(((String) d.get("api_base")).endsWith("/"));
        assertEquals(d.get("brand_version"), r.header("x-brand-version"));
    }

    @Test
    void topLevelKeysComeOutSorted() {
        String text = t.get("/v1/config").text();
        List<String> order = List.of("\"api_base\"", "\"app_versions\"", "\"booking\"", "\"brand_version\"", "\"flags\"", "\"install_id\"", "\"maintenance\"", "\"providers\"");
        int last = -1;
        for (String k : order) {
            int at = text.indexOf(k + ":");
            assertTrue(at > last, k + " out of order in " + text);
            last = at;
        }
    }

    @Test
    void everyResponseCarriesTheBrandVersion() {
        String v = t.get("/v1/config").header("x-brand-version");
        assertEquals(v, t.get("/health").header("x-brand-version"));
        assertEquals(v, t.get("/v1/no-such-route").header("x-brand-version"));
    }
}
