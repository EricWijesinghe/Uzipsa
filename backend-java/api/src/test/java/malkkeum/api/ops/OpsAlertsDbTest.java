package malkkeum.api.ops;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.Sms;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Business KPI alerts and flow metrics over a migrated Postgres. Ports of tests/ops_alerts.rs (rows inserted directly). */
class OpsAlertsDbTest {
    private static final String KST_TODAY = "(now() AT TIME ZONE 'Asia/Seoul')::date";
    private static JdbcClient db;
    private static org.springframework.transaction.support.TransactionTemplate tx;
    private static Config cfg;
    private static OpsAlerts alerts;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("opsalerts");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        db = o.get().db();
        tx = o.get().tx();
        Map<String, String> env = new HashMap<>(Map.of("DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x", "JWT_SECRET", "jwt-secret-for-tests-0000000000000000",
                "DATA_KEY", "07".repeat(32), "DEV_MODE", "1"));
        cfg = Config.from(env::get);
        alerts = new OpsAlerts(db, cfg, new Providers(db, cfg), new Sms(new Providers(db, cfg), cfg, db));
    }

    @BeforeEach
    void clean() {
        TestDb.truncate(db, tx, "cases, bookings, users, pros, payouts, otp_codes, ops_failures, ops_health, services");
        db.sql("DELETE FROM settings WHERE key LIKE 'reg.%' OR key = 'backup_status'").update();
        db.sql("INSERT INTO services (code, pricing) VALUES ('studio', '{}'::jsonb)").update();
    }

    private static UUID user(String phone) { return Sql.on(db, "INSERT INTO users (phone, name) VALUES ($1, 'kpi') RETURNING id", phone).query(UUID.class).single(); }

    private static UUID booking(UUID user, String number, int status, boolean visitToday) {
        String visit = visitToday ? KST_TODAY : "'2026-03-15'";
        return Sql.on(db, "INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount, cancelled_at)"
                + " VALUES ($1, $2, 'studio', '{}'::jsonb, '11680', " + visit + ", 10, $3, 50000, 50000, 0, CASE WHEN $3 = -1 THEN now() END) RETURNING id",
                number, user, (short) status).query(UUID.class).single();
    }

    private static void age(UUID id, String interval) { Sql.on(db, "UPDATE bookings SET created_at = now() - $2::interval WHERE id = $1", id, interval).update(); }

    private static void assignedAfter(UUID id, String interval) {
        Sql.on(db, "UPDATE bookings SET accepted_at = created_at + $2::interval WHERE id = $1", id, interval).update();
    }

    private static void noShowCase(UUID id) {
        Sql.on(db, "INSERT INTO cases (booking_id, kind, source, reporter_role, summary, sla_due_at) VALUES ($1, 'no_show', 'no_show', 'system', 'no show', now())", id).update();
    }

    private static boolean fired(List<OpsAlerts.Finding> findings, String rule) { return findings.stream().anyMatch(f -> f.rule().equals(rule)); }

    @Test
    void unassignedRuleCountsOnlyOldConfirmedBookingsWithNobodyOnThem() {
        UUID u = user("01080000001");
        age(booking(u, "KPI-1", 1, true), "30 hours");
        age(booking(u, "KPI-2", 1, true), "2 hours");
        UUID team = booking(u, "KPI-3", 1, true);
        age(team, "30 hours");
        Sql.on(db, "UPDATE bookings SET team_name = 'team' WHERE id = $1", team).update();
        assertEquals(1, OpsStatus.unassignedOlderThan(db, 24));
        assertEquals(1L, OpsStatus.flowMetrics(db).get("unassigned_over_24h"));
        assertTrue(fired(OpsAlerts.businessFindings(db, cfg), "unassigned_stale"));
    }

    @Test
    void unassignedRuleIgnoresBookingsWhoseVisitHasPassed() {
        UUID u = user("01080000007");
        age(booking(u, "KPI-PAST", 1, false), "30 hours");
        assertEquals(0, OpsStatus.unassignedOlderThan(db, 24), "a past visit needs no staffing");
        assertFalse(fired(OpsAlerts.businessFindings(db, cfg), "unassigned_stale"));
    }

    @Test
    void sameDayCancelRuleFiresOverTheThresholdOnly() {
        UUID u = user("01080000002");
        for (int i = 0; i < 6; i++) booking(u, "SDC-A" + i, i < 4 ? -1 : 1, true);
        for (int i = 0; i < 4; i++) booking(u, "SDC-B" + i, 1, true);
        assertArrayEquals(new long[] {4, 10}, OpsStatus.sameDayCancels(db));
        assertEquals(Json.obj("booked", 10L, "cancelled", 4L), OpsStatus.flowMetrics(db).get("same_day"));
        assertTrue(fired(OpsAlerts.businessFindings(db, cfg), "same_day_cancel"));
    }

    @Test
    void sameDayCancelRuleStaysQuietAtTheThreshold() {
        UUID u = user("01080000003");
        for (int i = 0; i < 3; i++) booking(u, "SDQ-A" + i, -1, true);
        for (int i = 0; i < 7; i++) booking(u, "SDQ-B" + i, 1, true);
        assertFalse(fired(OpsAlerts.businessFindings(db, cfg), "same_day_cancel"), "exactly the threshold stays quiet");
    }

    @Test
    void noShowRateIsPerServiceAndLeavesOutCancelledBookings() {
        UUID u = user("01080000004");
        UUID first = booking(u, "NS-1", 1, false);
        booking(u, "NS-2", 3, false);
        booking(u, "NS-3", 1, false);
        booking(u, "NS-4", -1, false);
        noShowCase(first);
        Map<String, Object> studio = OpsStatus.noShowByService(db).stream().filter(r -> r.get("service_code").equals("studio")).findFirst().orElseThrow();
        assertEquals(3L, studio.get("bookings"), "cancelled bookings are left out");
        assertEquals(1L, studio.get("no_shows"));
        assertEquals(3333L, studio.get("rate_bps"));
    }

    @Test
    void noShowRateIgnoresBookingsOutsideTheWindowAndCancelledOnes() {
        UUID u = user("01080000008");
        booking(u, "NSW-1", 1, false);
        UUID old = booking(u, "NSW-2", 1, false);
        age(old, "40 days");
        noShowCase(old);
        noShowCase(booking(u, "NSW-3", -1, false));
        Map<String, Object> studio = OpsStatus.noShowByService(db).stream().filter(r -> r.get("service_code").equals("studio")).findFirst().orElseThrow();
        assertEquals(List.of(1L, 0L, 0L), List.of(studio.get("bookings"), studio.get("no_shows"), studio.get("rate_bps")));
    }

    @Test
    void medianHoursToAssignReadsTheMiddleOfAssignedBookings() {
        UUID u = user("01080000005");
        assignedAfter(booking(u, "MED-1", 2, false), "2 hours");
        assignedAfter(booking(u, "MED-2", 2, false), "4 hours");
        assignedAfter(booking(u, "MED-3", 2, false), "9 hours");
        assertEquals(4.0, OpsStatus.medianHoursToAssign(db), 1e-9);
    }

    @Test
    void ownerAlertThresholdsHaveSafeDefaults() {
        assertEquals(24, SettingsRegistry.getInt(db, cfg, "unassigned_alert_hours"));
        assertEquals(30, SettingsRegistry.getInt(db, cfg, "same_day_cancel_alert_pct"));
        assertEquals(7, SettingsRegistry.getInt(db, cfg, "tax_deadline_remind_days"));
        db.sql("INSERT INTO settings (key, value) VALUES ('reg.unassigned_alert_hours', '48'::jsonb)").update();
        assertEquals(24, SettingsRegistry.getInt(db, cfg, "unassigned_alert_hours"), "a quieter stored value fails the registry");
        db.sql("UPDATE settings SET value = '12'::jsonb WHERE key = 'reg.unassigned_alert_hours'").update();
        assertEquals(12, SettingsRegistry.getInt(db, cfg, "unassigned_alert_hours"));
    }

    @Test
    void failedPhotoOffsiteBackupAlertsUntilALaterUploadSucceeds() {
        assertTrue(OpsAlerts.offsiteBackupFindings(db, true).isEmpty(), "no upload yet");
        Ops.writeOutcome(db, "backup", "unreachable");
        assertFalse(fired(OpsAlerts.offsiteBackupFindings(db, true), "backup_uploads_failing"));
        Ops.writeOutcome(db, Ops.PHOTOS_INTEGRATION, "unreachable");
        assertTrue(fired(OpsAlerts.offsiteBackupFindings(db, true), "backup_uploads_failing"));
        assertTrue(OpsAlerts.Prefs.defaults().enabled("backup_uploads_failing"));
        Ops.writeOutcome(db, Ops.PHOTOS_INTEGRATION, null);
        assertFalse(fired(OpsAlerts.offsiteBackupFindings(db, true), "backup_uploads_failing"));
    }

    @Test
    void failedDatabaseOffsiteBackupAlertsUntilALaterUploadSucceeds() {
        Ops.writeOutcome(db, "backup", "unreachable");
        List<OpsAlerts.Finding> findings = OpsAlerts.offsiteBackupFindings(db, true);
        assertTrue(fired(findings, "backup_offsite_failing"));
        assertFalse(fired(findings, "backup_uploads_failing"));
        Ops.writeOutcome(db, "backup", null);
        assertTrue(OpsAlerts.offsiteBackupFindings(db, true).isEmpty(), "a later success clears it");
    }

    private static void storeBackupStatus(Long unsetHours) {
        Object since = unsetHours == null ? null : Instant.now().minus(unsetHours, ChronoUnit.HOURS).toString();
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('backup_status', $1) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                Sql.jsonb(Json.obj("at", Instant.now().toString(), "file", "db.sql.gz.enc", "offsite", null, "offsite_unset_since", since))).update();
    }

    @Test
    void offsiteNeverSetUpAlertsAfterTwoDaysOfLocalBackups() {
        assertTrue(OpsAlerts.offsiteBackupFindings(db, false).isEmpty(), "no backup run yet");
        storeBackupStatus(72L);
        assertTrue(fired(OpsAlerts.offsiteBackupFindings(db, false), "backup_offsite_not_configured"));
        assertFalse(fired(OpsAlerts.offsiteBackupFindings(db, true), "backup_offsite_not_configured"), "a configured offsite never fires it");
        storeBackupStatus(24L);
        assertFalse(fired(OpsAlerts.offsiteBackupFindings(db, false), "backup_offsite_not_configured"), "a day unset is not yet an alert");
    }

    private static void seedOtp(long n) {
        Sql.on(db, "INSERT INTO otp_codes (phone, code_hash, expires_at) SELECT '0107' || lpad(g::text, 7, '0'), 'x', now() + interval '3 minutes' FROM generate_series(1, $1::int) g",
                (int) n).update();
    }

    @Test
    void otpVolumeAlertFiresAtTheWarnLevelOnly() {
        seedOtp(OpsAlerts.OTP_GLOBAL_WARN_PER_HOUR - 1);
        assertTrue(OpsAlerts.otpVolume(db).isEmpty(), "under the warn level");
        seedOtp(1);
        List<OpsAlerts.Finding> found = OpsAlerts.otpVolume(db);
        assertEquals(1, found.size());
        assertEquals("otp_volume", found.get(0).rule());
        assertFalse(found.get(0).body().contains("막고"));
    }

    @Test
    void otpVolumeAlertSaysCodesArePausedForEveryoneUntilTheHourRollsOver() {
        seedOtp(OpsAlerts.OTP_GLOBAL_CEILING_PER_HOUR);
        String body = OpsAlerts.otpVolume(db).get(0).body();
        assertTrue(body.contains("모든 번호") && body.contains("한 시간이 지나"), body);
        assertFalse(body.contains("계속 로그인할 수 있어요"));
    }

    private static void ambiguousTossPayout(String phone, int minutes) {
        UUID pro = Sql.on(db, "INSERT INTO pros (phone, name, status) VALUES ($1, 'pro', 'verified') RETURNING id", phone).query(UUID.class).single();
        Sql.on(db, """
                INSERT INTO payouts (pro_id, payout_date, amount, items, provider, state, bank, holder, account_enc, account_last4, failure_reason, updated_at)
                         VALUES ($1, current_date, 80000, 1, 'toss', 'requested', '국민은행', '홍길동', 'x', '6789', 'status 502', now() - make_interval(mins => $2))""",
                pro, minutes).update();
    }

    @Test
    void anUnansweredTossPayoutAlertsTheOwnerAfterHalfAnHour() {
        ambiguousTossPayout("01080000901", 10);
        assertFalse(fired(alerts.evaluate(), "payout_unconfirmed"), "a fresh one may still settle by itself");
        ambiguousTossPayout("01080000902", 45);
        assertTrue(fired(alerts.evaluate(), "payout_unconfirmed"));
        assertTrue(OpsAlerts.RULES.contains("payout_unconfirmed") && OpsAlerts.Prefs.defaults().enabled("payout_unconfirmed"));
    }

    @Test
    void aPassFiresOncePerCooldownAndSavesPrefs() {
        db.sql("TRUNCATE ops_alerts").update();
        db.sql("DELETE FROM settings WHERE key = 'ops_alerts'").update();
        OpsAlerts.savePrefs(db, new OpsAlerts.Prefs(new java.util.TreeMap<>(), 0, 0, "01022223333"));
        assertEquals("01022223333", OpsAlerts.loadPrefs(db).alertPhone());
        for (int i = 0; i < 3; i++) Ops.writeOutcome(db, "solapi", "provider_error");
        int first = alerts.runOnce();
        assertTrue(first >= 1, "sms_failing fires (no quiet window)");
        assertEquals(0, alerts.runOnce(), "the cooldown holds every rule that just fired");
        assertTrue(db.sql("SELECT count(*) FROM ops_alerts WHERE alert_key = 'sms_failing'").query(Long.class).single() == 1);
    }
}
