package malkkeum.api.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.ops.OpsAlerts.Finding;
import malkkeum.api.ops.OpsAlerts.Prefs;
import malkkeum.api.ops.OpsStatus.Level;
import malkkeum.api.ops.OpsStatus.Thresholds;
import org.junit.jupiter.api.Test;

/** Ports of the ops.rs and ops_alerts.rs unit tests. */
class OpsTest {
    private static Instant at(int h) { return Instant.parse(String.format("2026-11-11T%02d:00:00Z", h)); }

    private static Instant at(int h, int m) { return Instant.parse(String.format("2026-11-11T%02d:%02d:00Z", h, m)); }

    @Test
    void dfParsingReadsKilobyteColumns() {
        String text = "Filesystem     1024-blocks      Used Available Capacity Mounted on\n/dev/sda1        1000    600     400      60% /data\n";
        assertEquals(new OpsStatus.Disk(1000 * 1024, 400 * 1024), OpsStatus.parseDf(text));
        assertNull(OpsStatus.parseDf("garbage"));
        assertTrue(Math.abs(new OpsStatus.Disk(1000, 95).freePct() - 9.5) < 1e-9);
    }

    @Test
    void diskBelowTenPercentIsRed() {
        assertEquals(Level.RED, OpsStatus.diskLevel(9.9, Thresholds.DEFAULT));
        assertEquals(Level.YELLOW, OpsStatus.diskLevel(15.0, Thresholds.DEFAULT));
        assertEquals(Level.GREEN, OpsStatus.diskLevel(42.0, Thresholds.DEFAULT));
    }

    @Test
    void backupThresholdsFollowTheNightlySchedule() {
        assertEquals(Level.RED, OpsStatus.backupLevel(null, Thresholds.DEFAULT));
        assertEquals(Level.GREEN, OpsStatus.backupLevel(12.0, Thresholds.DEFAULT));
        assertEquals(Level.YELLOW, OpsStatus.backupLevel(30.0, Thresholds.DEFAULT));
        assertEquals(Level.RED, OpsStatus.backupLevel(37.0, Thresholds.DEFAULT));
    }

    @Test
    void integrationTurnsRedOnlyWhenFailingAfterLastSuccess() {
        Instant now = at(12);
        assertEquals(Level.YELLOW, OpsStatus.integrationLevel(false, null, null, now));
        assertEquals(Level.GREEN, OpsStatus.integrationLevel(true, null, null, now));
        assertEquals(Level.YELLOW, OpsStatus.integrationLevel(true, at(11), at(10), now), "recovered");
        assertEquals(Level.RED, OpsStatus.integrationLevel(true, at(9), at(11), now), "failing now");
        assertEquals(Level.GREEN, OpsStatus.integrationLevel(true, null, Instant.parse("2026-11-09T00:00:00Z"), now), "failure older than a day");
    }

    @Test
    void countsMapToLevelsAndOverallIsTheWorst() {
        assertEquals(Level.GREEN, OpsStatus.errorsLevel(19));
        assertEquals(Level.YELLOW, OpsStatus.errorsLevel(20));
        assertEquals(Level.RED, OpsStatus.errorsLevel(100));
        assertEquals(Level.YELLOW, OpsStatus.signatureLevel(1));
        assertEquals(Level.RED, OpsStatus.signatureLevel(3));
        assertTrue(Level.RED.compareTo(Level.YELLOW) > 0 && Level.YELLOW.compareTo(Level.GREEN) > 0);
    }

    @Test
    void backupAgeReadsTheStoredTimestamp() {
        assertEquals(17.5, OpsStatus.backupAgeHours(Json.obj("at", "2026-11-10T18:30:00Z"), at(12)));
        assertNull(OpsStatus.backupAgeHours(null, at(12)));
    }

    @Test
    void offsiteUnsetSinceKeepsTheFirstDaySeenUnset() {
        Map<String, Object> prior = Json.obj("offsite_unset_since", "2026-11-10T18:30:00Z");
        assertEquals("2026-11-10T18:30:00Z", Ops.offsiteUnsetSince(prior, true, at(12)));
        assertEquals(at(12).toString(), Ops.offsiteUnsetSince(null, true, at(12)));
        assertNull(Ops.offsiteUnsetSince(prior, false, at(12)), "set up clears it");
    }

    @Test
    void offsiteUnsetHoursCountsFromTheFirstDaySeenUnset() {
        assertEquals(17.5, OpsStatus.offsiteUnsetHours(Json.obj("offsite_unset_since", "2026-11-10T18:30:00Z"), at(12)));
        assertNull(OpsStatus.offsiteUnsetHours(Json.obj("at", "2026-11-10T18:30:00Z"), at(12)));
        assertNull(OpsStatus.offsiteUnsetHours(null, at(12)));
    }

    @Test
    void roundingIsHalfAwayFromZero() {
        assertEquals(3.0, OpsStatus.round(2.5));
        assertEquals(-3.0, OpsStatus.round(-2.5));
        assertEquals(42.0, OpsStatus.round(41.6));
    }

    private static Finding finding(String rule) { return new Finding(rule, "t", "b"); }

    @Test
    void cooldownAllowsOneMessagePerWindow() {
        assertTrue(OpsAlerts.due(at(12, 0), null));
        assertFalse(OpsAlerts.due(at(12, 0), at(9, 0)), "three hours later: still cooling down");
        assertTrue(OpsAlerts.due(at(12, 0), at(5, 59)), "six hours is enough");
    }

    @Test
    void repeatedPassesDoNotSpam() {
        Prefs prefs = Prefs.defaults();
        List<Finding> findings = List.of(finding("sms_failing"));
        Map<String, Instant> last = new HashMap<>();
        assertEquals(1, OpsAlerts.select(findings, prefs, last, at(12, 0), false).size());
        last.put("sms_failing", at(12, 0));
        assertTrue(OpsAlerts.select(findings, prefs, last, at(12, 5), false).isEmpty(), "five minutes later");
        assertTrue(OpsAlerts.select(findings, prefs, last, at(13, 0), false).isEmpty(), "an hour later");
        assertEquals(1, OpsAlerts.select(findings, prefs, last, at(18, 1), false).size(), "after cooldown, if still failing");
    }

    @Test
    void quietHoursHoldEverythingAndWrapMidnight() {
        assertTrue(OpsAlerts.inQuietHours(23, 22, 7));
        assertTrue(OpsAlerts.inQuietHours(3, 22, 7));
        assertFalse(OpsAlerts.inQuietHours(7, 22, 7));
        assertFalse(OpsAlerts.inQuietHours(12, 22, 7));
        assertTrue(OpsAlerts.inQuietHours(13, 12, 14));
        assertFalse(OpsAlerts.inQuietHours(5, 4, 4), "equal bounds mean no quiet window");
        assertTrue(OpsAlerts.select(List.of(finding("disk_low")), Prefs.defaults(), Map.of(), at(12, 0), true).isEmpty());
    }

    @Test
    void disabledRulesStaySilent() {
        Prefs prefs = Prefs.defaults();
        prefs.rules().put("push_failing", false);
        List<Finding> chosen = OpsAlerts.select(List.of(finding("push_failing"), finding("disk_low")), prefs, Map.of(), at(12, 0), false);
        assertEquals(List.of("disk_low"), chosen.stream().map(Finding::rule).toList());
    }

    private static String parseErr(String json) {
        try {
            OpsAlerts.parseInput(SerdeJson.parse(json));
            return "ok";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    @Test
    void inputIsValidatedAndUnknownRulesAreDropped() {
        Prefs ok = OpsAlerts.parseInput(SerdeJson.parse(
                "{\"rules\":{\"sms_failing\":false,\"made_up\":false},\"quiet_start\":23,\"quiet_end\":6,\"alert_phone\":\"010-1234-5678\"}"));
        assertEquals(1, ok.rules().size());
        assertFalse(ok.enabled("sms_failing"));
        assertTrue(ok.enabled("backup_stale"));
        assertEquals("01012345678", ok.alertPhone());
        assertEquals("invalid_quiet_hours", parseErr("{\"quiet_start\":24,\"quiet_end\":6}"));
        assertEquals("invalid_phone", parseErr("{\"quiet_start\":22,\"quiet_end\":7,\"alert_phone\":\"12\"}"));
        assertNull(OpsAlerts.parseInput(SerdeJson.parse("{\"quiet_start\":22,\"quiet_end\":7,\"alert_phone\":\" \"}")).alertPhone(), "blank phone ok");
        assertEquals("invalid_quiet_hours", parseErr("{\"quiet_start\":22.0,\"quiet_end\":7}"), "u64 only");
        assertEquals("invalid_phone", parseErr("{\"quiet_start\":22,\"quiet_end\":7,\"alert_phone\":\"060-1234-5678\"}"), "premium rate");
        assertThrows(IllegalArgumentException.class, () -> OpsAlerts.parseInput(List.of()));
    }

    @Test
    void sameDayCancelNeedsASampleAndMoreThanTheThreshold() {
        assertFalse(OpsAlerts.sameDayCancelHigh(4, 4, 30), "four bookings is too few to alert");
        assertFalse(OpsAlerts.sameDayCancelHigh(3, 10, 30), "exactly the threshold is not over it");
        assertTrue(OpsAlerts.sameDayCancelHigh(4, 10, 30), "40% is over 30%");
        assertFalse(OpsAlerts.sameDayCancelHigh(0, 0, 5), "an empty day never alerts");
    }

    @Test
    void vatReminderFiresBeforeEachFilingDayOnly() {
        assertTrue(OpsAlerts.vatDeadlineDue(LocalDate.of(2026, 4, 18), 7), "seven days ahead of 4/25");
        assertTrue(OpsAlerts.vatDeadlineDue(LocalDate.of(2026, 4, 25), 7), "the filing day itself");
        assertFalse(OpsAlerts.vatDeadlineDue(LocalDate.of(2026, 4, 17), 7), "eight days ahead");
        assertFalse(OpsAlerts.vatDeadlineDue(LocalDate.of(2026, 5, 10), 7), "no filing day near May");
        assertTrue(OpsAlerts.vatDeadlineDue(LocalDate.of(2027, 1, 20), 7), "January 25 is in reach");
        assertFalse(OpsAlerts.vatDeadlineDue(LocalDate.of(2026, 12, 20), 7), "January 25 is still five weeks off");
    }

    @Test
    void noPortoneTestChannelRuleIsLeft() {
        assertFalse(OpsAlerts.RULES.contains("payment_test_channel"));
        assertEquals(17, OpsAlerts.RULES.size());
    }
}
