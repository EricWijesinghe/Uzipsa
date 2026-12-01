package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/settings_registry.rs — database beats env, every write is audited, read-only and tighten-only rules hold,
 * a bad entry rejects the whole group, and only staff admins get in. The Rust tests read the registry in-process; here
 * the group view (the same resolve) stands in for settings_registry::get.
 */
class SettingsRegistryTest extends ConsoleSuite {
    static JsonNode item(JsonNode doc, String key) {
        for (JsonNode i : doc.get("items")) if (i.get("key").asString().equals(key)) return i;
        throw new AssertionError("no " + key + " in " + doc);
    }

    private Common.Res put(String token, String group, Map<String, Object> values) {
        return call(app, "PUT", "/v1/admin/settings/" + group, token, Map.of("values", values));
    }

    private static Map<String, Object> one(String k, Object v) {
        Map<String, Object> m = new HashMap<>();
        m.put(k, v);
        return m;
    }

    private JsonNode view(String token, String group) {
        Common.Res r = call(app, "GET", "/v1/admin/settings/" + group, token, null);
        assertEquals(200, r.status(), r.toString());
        return r.body();
    }

    @Test
    void databaseValueBeatsEnvSeed() {
        String token = tok(admin());
        assertEquals("env", item(view(token, "business"), "upload_daily_quota").get("source").asString());
        Common.Res r = put(token, "business", one("upload_daily_quota", 500));
        assertEquals(200, r.status(), r.toString());
        assertEquals(500, item(r.body(), "upload_daily_quota").get("value").asInt());
        assertEquals("db", item(r.body(), "upload_daily_quota").get("source").asString());
        assertEquals(500, item(view(token, "business"), "upload_daily_quota").get("value").asInt());
        r = put(token, "business", one("upload_daily_quota", null));
        assertEquals(200, r.status(), r.toString());
        assertEquals("env", item(r.body(), "upload_daily_quota").get("source").asString(), "reset returns to the env seed");
    }

    @Test
    void everyChangeWritesAnAuditRowWithOldAndNew() {
        Object[] a = admin();
        assertEquals(200, put(tok(a), "marketing", one("nudge_rebook_days", 45)).status());
        List<List<Object>> rows = Common.rows("SELECT action, actor_id, data::text FROM audit_log WHERE action = 'settings.update' AND target = 'nudge_rebook_days'");
        assertEquals(1, rows.size());
        assertEquals(id(a), (UUID) rows.get(0).get(1));
        JsonNode data = Common.JSON.readTree((String) rows.get(0).get(2));
        assertTrue(data.get("old").isNull());
        assertEquals(45, data.get("new").asInt());
    }

    @Test
    void readOnlyRowsRefuseAWrite() {
        Common.Res r = put(tok(admin()), "business", one("reconcile_interval_secs", 120));
        assertEquals(400, r.status(), r.toString());
        assertEquals(0, count("SELECT count(*) FROM settings WHERE key = 'reg.reconcile_interval_secs'"));
    }

    @Test
    void oneBadEntryRejectsTheWholeGroup() {
        Map<String, Object> v = one("upload_daily_quota", 200);
        v.put("max_open_quote_requests", 0);
        assertEquals(400, put(tok(admin()), "business", v).status());
        assertEquals(0, count("SELECT count(*) FROM settings WHERE key LIKE 'reg.%'"), "nothing is written when any entry fails");
    }

    @Test
    void tightenOnlyRefusesALoosening() {
        String token = tok(admin());
        assertEquals(400, put(token, "marketing", one("freq_cap_per_week", 3)).status(), "the marketing cap can only go down from 2");
        assertEquals(200, put(token, "marketing", one("freq_cap_per_week", 1)).status());
    }

    @Test
    void consultantCannotReadOrWrite() {
        String c = tok(consultant());
        assertEquals(403, call(app, "GET", "/v1/admin/settings/ops", c, null).status());
        assertEquals(403, put(c, "ops", one("disk_low_pct", 15)).status());
    }

    @Test
    void unknownGroupAndKeyAreRefused() {
        String token = tok(admin());
        assertEquals(404, call(app, "GET", "/v1/admin/settings/nope", token, null).status());
        assertEquals(400, put(token, "ops", one("upload_daily_quota", 5)).status(), "a key outside the group is refused");
    }

    @Test
    void orderRulesRefuseInvertedAlertLevels() {
        // Backup and disk alerts are the developer's (with the step-up call() sends); an admin is refused first.
        assertEquals(403, put(tok(admin()), "ops", one("backup_stale_hours", 30)).status());
        String token = tok(owner());
        assertEquals(400, put(token, "ops", one("backup_stale_hours", 10)).status(), "yellow (26h) would sit above red (10h)");
        assertEquals(400, put(token, "ops", one("disk_low_pct", 25)).status(), "red (25%) would sit above yellow (20%)");
        Common.Res r = put(token, "ops", one("backup_stale_hours", 30));
        assertEquals(200, r.status(), r.toString());
        // V1 visit hours keep their order too.
        Common.Res bad = put(token, "business", one("visit_hour_start", 21));
        assertEquals("400 threshold_order", bad.status() + " " + bad.code());
    }

    @Test
    void destructiveLimitsHoldTheirFloors() {
        String token = tok(admin());
        assertEquals(400, put(token, "business", one("upload_orphan_days", 6)).status(), "orphan uploads cannot be purged inside 7 days");
        assertEquals(200, put(token, "business", one("upload_orphan_days", 7)).status());
        assertEquals(7, item(view(token, "business"), "upload_orphan_days").get("value").asInt(), "the purge reads the stored value");
        assertEquals(400, put(token, "business", one("review_report_threshold", 1)).status(), "one report must not hide a review");
    }

    @Test
    void maintenanceFlagAndMessageRoundTrip() {
        assertEquals(403, put(tok(admin()), "ops", one("maintenance_on", true)).status(), "maintenance is the developer's");
        String token = tok(owner());
        Map<String, Object> v = one("maintenance_on", true);
        v.put("maintenance_message", "  잠시 쉬어요  ");
        Common.Res r = put(token, "ops", v);
        assertEquals(200, r.status(), r.toString());
        assertEquals("bool", item(r.body(), "maintenance_on").get("type").asString());
        assertEquals("잠시 쉬어요", item(r.body(), "maintenance_message").get("value").asString());
        assertTrue(item(view(token, "ops"), "maintenance_on").get("value").asBoolean());
        assertEquals(400, put(token, "ops", one("maintenance_on", "yes")).status(), "a flag takes only true or false");
        Map<String, Object> off = one("maintenance_on", null);
        off.put("maintenance_message", null);
        assertEquals(200, put(token, "ops", off).status(), "maintenance off again (and the config cache dropped)");
    }

    @Test
    void consultFirstKeysShowInTheBusinessGroupAndThePublicConfig() {
        String token = tok(admin());
        JsonNode doc = view(token, "business");
        assertEquals("bool", item(doc, "consult_first").get("type").asString());
        assertEquals(48, item(doc, "payment_request_hours").get("default").asInt());
        Map<String, Object> v = one("payment_request_hours", 24);
        v.put("visit_hour_start", 8);
        v.put("visit_hour_end", 18);
        assertEquals(200, put(token, "business", v).status());
        JsonNode booking = call(app, "GET", "/v1/config", null, null).body().get("booking");
        assertEquals(24, booking.get("payment_request_hours").asInt(), booking.toString());
        assertEquals(8, booking.get("visit_hour_start").asInt());
        assertEquals(18, booking.get("visit_hour_end").asInt());
    }
}
