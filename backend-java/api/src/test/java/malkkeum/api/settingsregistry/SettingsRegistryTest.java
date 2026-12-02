package malkkeum.api.settingsregistry;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import malkkeum.api.core.ApiError;
import malkkeum.api.settingsregistry.SettingsRegistry.Resolved;
import malkkeum.api.settingsregistry.SettingsRegistry.Source;
import malkkeum.api.settingsregistry.SettingsRegistry.Spec;
import org.junit.jupiter.api.Test;

/** Ports of the unit tests in settings_registry.rs. */
class SettingsRegistryTest {
    private static Spec byKey(String key) {
        Spec s = SettingsRegistry.find(key);
        if (s == null) throw new AssertionError("registered key " + key);
        return s;
    }

    private static boolean ok(String key, Object v) {
        try {
            SettingsRegistry.validate(byKey(key), v);
            return true;
        } catch (ApiError e) {
            return false;
        }
    }

    private static Map<String, Object> after(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @Test
    void keysAreUniqueAndEveryDefaultIsInBounds() {
        Set<String> seen = new HashSet<>();
        for (Spec s : SettingsRegistry.SPECS) {
            assertTrue(seen.add(s.key()), "duplicate key " + s.key());
            if (s.type() == SettingsRegistry.Type.INT) {
                long d = (Long) s.defaultValue();
                assertTrue(s.min() <= d && d <= s.max(), "default out of bounds for " + s.key());
            }
            assertTrue(SettingsRegistry.GROUPS.contains(s.group()), "unknown group for " + s.key());
        }
    }

    @Test
    void boundsRejectOutOfRangeAndNonIntegers() {
        assertEquals(1L, SettingsRegistry.validate(byKey("upload_daily_quota"), 1L));
        assertEquals(10_000L, SettingsRegistry.validate(byKey("upload_daily_quota"), 10_000L));
        assertTrue(!ok("upload_daily_quota", 0L) && !ok("upload_daily_quota", 10_001L) && !ok("upload_daily_quota", 2.5) && !ok("upload_daily_quota", "50"));
        assertTrue(!ok("upload_daily_quota", new java.math.BigInteger("18446744073709551615")), "as_i64 refuses past i64");
    }

    @Test
    void signInMinimumsTakeOnlyTheirWords() {
        assertTrue(ok("auth_min_admin", "passkey") && ok("auth_min_admin", " totp ") && ok("auth_min_staff", "totp") && ok("auth_min_team", "unlock"));
        assertTrue(!ok("auth_min_staff", "passkey"), "consultants cannot hold a passkey");
        assertTrue(!ok("auth_min_team", "totp") && !ok("auth_min_admin", "sms") && !ok("auth_min_admin", ""));
        assertEquals("invalid_choice", assertThrows(ApiError.class, () -> SettingsRegistry.validate(byKey("auth_min_team"), "passkey")).code());
        for (String k : SettingsRegistry.CHOICES.keySet()) assertTrue(ok(k, byKey(k).defaultValue()), "default of " + k);
    }

    @Test
    void destructiveFloorsRefuseValuesThatDeleteTooSoon() {
        assertTrue(!ok("upload_orphan_days", 6L) && !ok("noshow_grace_minutes", 9L));
    }

    @Test
    void staleDaysAreOffOrAtLeastAMonth() {
        assertTrue(ok("stale_account_days", 0L) && ok("stale_account_days", 30L) && ok("stale_account_days", 3_650L));
        assertTrue(!ok("stale_account_days", 1L) && !ok("stale_account_days", 29L) && !ok("stale_account_days", 3_651L));
        assertTrue(SettingsRegistry.critical("stale_includes_admins") && !SettingsRegistry.critical("stale_account_days"),
                "only the developer lets the job switch admins off");
    }

    @Test
    void tightenDownRefusesAValueAboveTheDefault() {
        assertTrue(ok("freq_cap_per_week", 1L) && ok("freq_cap_per_week", 2L) && !ok("freq_cap_per_week", 3L));
        assertTrue(ok("points_adjust_max", 50_000L) && !ok("points_adjust_max", 1_000_000L), "the money guard cannot be loosened");
        assertEquals("tighten_only", assertThrows(ApiError.class, () -> SettingsRegistry.validate(byKey("freq_cap_per_week"), 3L)).code());
    }

    @Test
    void tightenUpRefusesAValueBelowTheDefault() {
        assertTrue(ok("disk_low_pct", 25L) && !ok("disk_low_pct", 5L));
        assertTrue(!ok("review_report_threshold", 1L), "one report must not hide a review");
    }

    @Test
    void businessAlertsCanOnlyAlertSooner() {
        assertTrue(ok("unassigned_alert_hours", 12L) && !ok("unassigned_alert_hours", 48L));
        assertTrue(ok("same_day_cancel_alert_pct", 20L) && !ok("same_day_cancel_alert_pct", 50L));
        assertTrue(ok("tax_deadline_remind_days", 14L) && !ok("tax_deadline_remind_days", 3L));
    }

    @Test
    void readOnlyRowsRefuseAnyValue() {
        Spec r = byKey("reconcile_interval_secs");
        assertTrue(r.readOnly());
        assertEquals("read_only_setting", assertThrows(ApiError.class, () -> SettingsRegistry.validate(r, 60L)).code());
    }

    @Test
    void flagAndTextKeepTheirOwnTypes() {
        assertEquals(true, SettingsRegistry.validate(byKey("maintenance_on"), true));
        assertTrue(!ok("maintenance_on", "yes") && !ok("maintenance_on", 1L));
        assertEquals("곧 돌아와요", SettingsRegistry.validate(byKey("maintenance_message"), "  곧 돌아와요  "));
        assertTrue(!ok("maintenance_message", "가".repeat(201)) && !ok("maintenance_message", 5L));
    }

    @Test
    void v1BookingKeysAreRegistered() {
        assertEquals(false, byKey("consult_first").defaultValue(), "pay at booking unless the owner turns consultations on");
        assertEquals("business", byKey("consult_first").group());
        assertTrue(ok("payment_request_hours", 720L) && !ok("payment_request_hours", 721L) && !ok("payment_request_hours", 0L));
        assertTrue(ok("visit_hour_start", 0L) && ok("visit_hour_end", 23L) && !ok("visit_hour_end", 24L));
        assertEquals(true, byKey("auto_complete_visits").defaultValue());
        assertEquals(3L, byKey("max_open_quote_requests").defaultValue());
    }

    @Test
    void storedValueBeatsEnvSeedThenDefault() {
        Spec spec = byKey("upload_daily_quota");
        assertEquals(new Resolved(500L, Source.DB), SettingsRegistry.resolve(spec, true, 500L, 100L));
        assertEquals(new Resolved(100L, Source.ENV), SettingsRegistry.resolve(spec, false, null, 100L));
        assertEquals(new Resolved(100L, Source.DEFAULT), SettingsRegistry.resolve(spec, false, null, null));
    }

    @Test
    void invalidStoredValueFallsBackToTheSeed() {
        assertEquals(new Resolved(100L, Source.ENV), SettingsRegistry.resolve(byKey("upload_daily_quota"), true, 0L, 100L));
        assertEquals(new Resolved(100L, Source.ENV), SettingsRegistry.resolve(byKey("upload_daily_quota"), true, null, 100L), "a JSON null row");
    }

    @Test
    void orderRulesRejectInvertedAlertLevels() {
        assertThrows(ApiError.class, () -> SettingsRegistry.checkOrder(after("backup_late_hours", 26L, "backup_stale_hours", 10L)));
        assertThrows(ApiError.class, () -> SettingsRegistry.checkOrder(after("backup_late_hours", 10L, "backup_stale_hours", 10L)));
        assertDoesNotThrow(() -> SettingsRegistry.checkOrder(after("backup_late_hours", 10L, "backup_stale_hours", 26L)));
        assertThrows(ApiError.class, () -> SettingsRegistry.checkOrder(after("disk_low_pct", 30L, "disk_warn_pct", 20L)));
        assertDoesNotThrow(() -> SettingsRegistry.checkOrder(after("disk_low_pct", 10L, "disk_warn_pct", 20L)));
        assertThrows(ApiError.class, () -> SettingsRegistry.checkOrder(after("visit_hour_start", 20L, "visit_hour_end", 8L)));
    }

    @Test
    void orderRulesSkipPairsOutsideTheGroup() {
        assertDoesNotThrow(() -> SettingsRegistry.checkOrder(after("disk_low_pct", 30L)));
    }

    @Test
    void aWholeGroupPlanFailsOnItsFirstBadKeyInKeyOrder() {
        var specs = SettingsRegistry.groupSpecs("business");
        assertEquals("unknown_setting", assertThrows(ApiError.class, () -> SettingsRegistry.planChanges(specs, after("disk_low_pct", 10L))).code());
        assertEquals("invalid_input", assertThrows(ApiError.class,
                () -> SettingsRegistry.planChanges(specs, after("upload_daily_quota", 0L, "max_open_quote_requests", "x"))).code(), "keys are checked in order: max_open_quote_requests first");
        assertEquals(404, assertThrows(ApiError.class, () -> SettingsRegistry.groupSpecs("nope")).status());
    }
}
