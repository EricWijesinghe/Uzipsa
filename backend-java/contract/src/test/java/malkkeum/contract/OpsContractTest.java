package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/ops.rs — the status page is for staff only, alert settings are owner-only, and a failing integration shows
 * up as red with its error code. ops::write_outcome is the same SQL here.
 */
class OpsContractTest extends OpsConsoleSuite {
    /** ops::INTEGRATIONS (Toss only, no PortOne). */
    private static final int INTEGRATIONS = 8;

    static void writeOutcome(String integration, String error) {
        if (error == null) {
            Common.exec("INSERT INTO ops_health (integration, last_ok_at) VALUES ($1, now()) ON CONFLICT (integration) DO UPDATE SET last_ok_at = now()", integration);
            return;
        }
        Common.exec("INSERT INTO ops_health (integration, last_fail_at, last_error) VALUES ($1, now(), $2) "
                + "ON CONFLICT (integration) DO UPDATE SET last_fail_at = now(), last_error = EXCLUDED.last_error", integration, error);
        Common.exec("INSERT INTO ops_failures (integration, code) VALUES ($1, $2)", integration, error);
    }

    private static JsonNode row(JsonNode status, String code) {
        for (JsonNode i : status.get("integrations")) if (code.equals(i.path("code").asString(null))) return i;
        throw new AssertionError(code + " row missing: " + status);
    }

    @Test
    void statusIsStaffOnly() {
        assertEquals(401, call(app, "GET", "/v1/admin/ops/status", null, null).status(), "anonymous");
        String customer = Common.login(app, "010-7000-0001", "customer")[0];
        assertEquals(403, call(app, "GET", "/v1/admin/ops/status", customer, null).status(), "customer");
        String consultant = staff("staff_consultant");
        Common.Res st = call(app, "GET", "/v1/admin/ops/status", consultant, null);
        assertEquals(200, st.status(), st.toString());
        assertEquals(6, st.body().get("checks").size(), "six checks: " + st);
        assertEquals(INTEGRATIONS + 1, st.body().get("integrations").size(), "every integration plus the photo backup: " + st);
        assertEquals(403, call(app, "PUT", "/v1/admin/ops/alerts", consultant, Map.of("quiet_start", 22, "quiet_end", 7)).status(),
                "consultant cannot change alert settings");
    }

    @Test
    void ownerSavesAlertSettingsAndBadInputIsRefused() {
        String admin = staff("staff_admin");
        Map<String, Object> off = Map.of("rules", Map.of("backup_stale", false, "sms_failing", false), "quiet_start", 23, "quiet_end", 6,
                "alert_phone", "010-2222-3333");
        assertEquals(403, Common.callOwner(app, "PUT", "/v1/admin/ops/alerts", admin, stepupOf(admin), off).status(),
                "an admin cannot silence the backup alert or move the alert phone");
        String owner = owner();
        Common.Res noStep = Common.callOwner(app, "PUT", "/v1/admin/ops/alerts", owner, null, off);
        assertEquals("403 stepup_required", noStep.status() + " " + noStep.code(), "the developer steps up");
        Common.Res st = Common.callOwner(app, "PUT", "/v1/admin/ops/alerts", owner, stepupOf(owner), off);
        assertEquals(200, st.status(), st.toString());
        Common.Res saved = call(app, "GET", "/v1/admin/ops/alerts", owner, null);
        assertEquals(200, saved.status());
        assertFalse(saved.body().path("prefs").path("rules").path("sms_failing").asBoolean(true));
        assertEquals("01022223333", saved.body().path("prefs").path("alert_phone").asString(null));
        assertEquals(400, call(app, "PUT", "/v1/admin/ops/alerts", owner, Map.of("quiet_start", 30, "quiet_end", 6)).status());
    }

    @Test
    void failingIntegrationTurnsRedWithItsCodeAndRecovers() {
        String consultant = staff("staff_consultant");
        writeOutcome("solapi", "provider_error");
        JsonNode solapi = row(call(app, "GET", "/v1/admin/ops/status", consultant, null).body(), "solapi");
        assertEquals("provider_error", solapi.path("last_error").asString(null));
        assertEquals("yellow", solapi.path("level").asString(null), "not configured in the test config");
        assertEquals(1L, Common.count("SELECT count(*) FROM ops_failures WHERE integration = 'solapi' AND at > now() - interval '15 minutes'"));
        writeOutcome("solapi", null);
        solapi = row(call(app, "GET", "/v1/admin/ops/status", consultant, null).body(), "solapi");
        assertTrue(solapi.path("last_ok_at").isString(), "success is recorded");
    }

    @Test
    void failingPhotoOffsiteBackupHasItsOwnStatusRow() {
        String consultant = staff("staff_consultant");
        writeOutcome("backup-uploads", "unreachable");
        JsonNode r = row(call(app, "GET", "/v1/admin/ops/status", consultant, null).body(), "backup-uploads");
        assertEquals("unreachable", r.path("last_error").asString(null));
        assertTrue(r.path("last_fail_at").isString(), "the failure time is shown");
    }

    @Test
    void theStatusPageHasNoPortoneChecks() {
        Common.Res st = call(app, "GET", "/v1/admin/ops/status", staff("staff_admin"), null);
        assertEquals(200, st.status(), st.toString());
        List<String> keys = new ArrayList<>();
        st.body().get("checks").forEach(c -> keys.add(c.path("key").asString(null)));
        assertFalse(keys.contains("test_channel"), keys.toString());
        List<String> codes = new ArrayList<>();
        st.body().get("integrations").forEach(i -> codes.add(i.path("code").asString(null)));
        assertTrue(codes.contains("tosspayments") && !codes.contains("portone"), codes.toString());
        assertFalse(st.body().has("cash_receipts"), st.toString());
    }
}
