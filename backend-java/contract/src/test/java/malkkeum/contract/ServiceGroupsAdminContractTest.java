package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/service_groups.rs, the console cases — the audited edit, members keeping their own slots, and refused
 * edits changing nothing. The server's seeded catalog stands for seed_catalog; each test puts the groups and the
 * services' group and slot back afterwards.
 */
class ServiceGroupsAdminContractTest extends OpsConsoleSuite {
    private List<List<Object>> services;
    private List<List<Object>> groups;

    @BeforeEach
    void snapshot() {
        services = Common.rows("SELECT code, group_code, sort_order FROM services");
        groups = Common.rows("SELECT code, title::text, sort_order, active, icon, config::text FROM service_groups");
    }

    @AfterEach
    void restore() {
        for (List<Object> s : services) Common.exec("UPDATE services SET group_code = $1, sort_order = $2 WHERE code = $3", s.get(1), s.get(2), s.get(0));
        for (List<Object> g : groups) {
            Common.exec("UPDATE service_groups SET title = CAST($1 AS jsonb), sort_order = $2, active = $3, icon = $4, config = CAST($5 AS jsonb) WHERE code = $6",
                    g.get(1), g.get(2), g.get(3), g.get(4), g.get(5), g.get(0));
        }
    }

    private static Map<String, Object> livingUpdate(List<String> services) {
        return new HashMap<>(Map.of("title", Map.of("ko", "거주 청소", "en", "Living-space cleaning"), "sort_order", 5, "active", true, "icon", "svc_bathroom",
                "services", services, "config", Map.of()));
    }

    private static JsonNode group(JsonNode body, String code) {
        for (JsonNode g : body.path("groups")) if (code.equals(g.path("code").asString(null))) return g;
        throw new AssertionError(code + " missing: " + body);
    }

    @Test
    void consoleEditIsAuditedAndReordersMembersInTheirOwnSlots() {
        Common.Res b = call(app, "PUT", "/v1/admin/service-groups/living", staff("staff_admin"), livingUpdate(List.of("kitchen", "bathroom")));
        assertEquals(200, b.status(), b.toString());
        JsonNode living = group(call(app, "GET", "/v1/service-groups", null, null).body(), "living");
        assertEquals("[\"kitchen\",\"bathroom\"]", living.path("services").toString());
        assertEquals("Living-space cleaning", living.path("title").path("en").asString(null));
        assertEquals(5, living.path("sort_order").asInt());
        assertEquals(1L, Common.count("SELECT count(*) FROM audit_log WHERE action = 'service_group.update' AND target = 'living'"));
    }

    @Test
    void aServiceDroppedFromAGroupLeavesItAndOthersKeepTheirPlace() {
        String token = staff("staff_admin");
        List<List<Object>> before = Common.rows("SELECT code, sort_order FROM services ORDER BY code");
        assertEquals(200, call(app, "PUT", "/v1/admin/service-groups/living", token, livingUpdate(List.of("bathroom"))).status());
        assertNull(Common.one("SELECT group_code FROM services WHERE code = 'kitchen'"));
        assertEquals(before, Common.rows("SELECT code, sort_order FROM services ORDER BY code"), "no service moved its slot");
        assertEquals("[\"bathroom\"]", group(call(app, "GET", "/v1/admin/service-groups", token, null).body(), "living").path("services").toString());
    }

    @Test
    void badEditsAreRefusedAndChangeNothing() {
        String token = staff("staff_admin");
        String before = call(app, "GET", "/v1/service-groups", null, null).body().toString();
        int st = call(app, "PUT", "/v1/admin/service-groups/living", null, livingUpdate(List.of("bathroom"))).status();
        assertTrue(st == 401 || st == 403, "no token: " + st);
        Common.Res b = call(app, "PUT", "/v1/admin/service-groups/living", token, livingUpdate(List.of("bathroom", "no_such_service")));
        assertEquals(400, b.status(), b.toString());
        Map<String, Object> badConfig = livingUpdate(List.of("bathroom"));
        badConfig.put("config", Map.of("home_types", List.of("castle")));
        assertEquals(400, call(app, "PUT", "/v1/admin/service-groups/living", token, badConfig).status());
        assertEquals(404, call(app, "PUT", "/v1/admin/service-groups/nope", token, livingUpdate(List.of("bathroom"))).status());
        assertEquals(403, call(app, "PUT", "/v1/admin/service-groups/living", staff("staff_consultant"), livingUpdate(List.of("bathroom"))).status());
        assertEquals(before, call(app, "GET", "/v1/service-groups", null, null).body().toString());
    }
}
