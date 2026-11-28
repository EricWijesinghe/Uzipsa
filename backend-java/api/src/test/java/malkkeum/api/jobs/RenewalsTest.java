package malkkeum.api.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** rust: renewals.rs tests, plus the alert-phone decoding of ops_alerts Prefs. */
class RenewalsTest {
    private static String code(Object v) { return assertThrows(Renewals.Invalid.class, () -> Renewals.parseInput(v)).code; }

    @Test
    void validInputIsTrimmedAndKindChecked() {
        assertEquals(new Renewals.Input("domain", "malkkeum.kr", LocalDate.of(2027, 3, 1)),
                Renewals.parseInput(Map.of("kind", "domain", "name", "  malkkeum.kr ", "due_on", "2027-03-01")));
        assertEquals("invalid_kind", code(Map.of("kind", "nope", "name", "x", "due_on", "2027-03-01")));
        assertEquals("invalid_kind", code(List.of()));
    }

    @Test
    void nameAndDateBoundsAreEnforced() {
        assertEquals("invalid_name", code(Map.of("kind", "other", "name", "   ", "due_on", "2027-03-01")));
        assertEquals("invalid_name", code(Map.of("kind", "other", "name", "가".repeat(81), "due_on", "2027-03-01")));
        assertEquals(new Renewals.Input("other", "가".repeat(80), LocalDate.of(2027, 3, 1)),
                Renewals.parseInput(Map.of("kind", "other", "name", "가".repeat(80), "due_on", "2027-03-01")));
        assertEquals("invalid_due_on", code(Map.of("kind", "other", "name", "x", "due_on", "2027-02-30")));
        assertEquals("invalid_due_on", code(Map.of("kind", "other", "name", "x", "due_on", "1999-12-31")));
        assertEquals("invalid_due_on", code(Map.of("kind", "other", "name", "x", "due_on", 20270301L)));
        assertEquals(LocalDate.of(2027, 3, 1), Renewals.parseInput(Map.of("kind", "other", "name", "x", "due_on", "2027-3-1")).dueOn());
    }

    @Test
    void thresholdIsTheNearestUnsentOne() {
        assertNull(Renewals.thresholdDue(45, List.of()));
        assertEquals(30L, Renewals.thresholdDue(30, List.of()));
        assertNull(Renewals.thresholdDue(20, List.of(30L)));
        assertEquals(7L, Renewals.thresholdDue(7, List.of(30L)));
        assertEquals(7L, Renewals.thresholdDue(5, List.of()));
        assertNull(Renewals.thresholdDue(-3, List.of(7L, 30L)));
    }

    @Test
    void keysTestIsOneKstYearAfterTheUpload() {
        // 2026-11-14 16:00 UTC is 2026-11-15 01:00 KST, so the year counts from the 15th.
        Instant at = Instant.parse("2026-11-14T16:00:00Z");
        assertEquals(LocalDate.of(2027, 11, 15), Renewals.keysTestDue(at));
        assertEquals(365, Renewals.daysLeft(Renewals.keysTestDue(at), Renewals.kstToday(at)));
    }

    @Test
    void whenTextReadsLikeTheConsole() {
        assertEquals(List.of("기한이 지났어요", "오늘이 기한이에요", "7일 남았어요"), List.of(Renewals.whenText(-1), Renewals.whenText(0), Renewals.whenText(7)));
    }

    @Test
    void alertPhoneFollowsServeDefaults() {
        assertEquals(Optional.of("01012345678"), Renewals.alertPhone(Map.of("alert_phone", "01012345678")));
        assertEquals(Optional.empty(), Renewals.alertPhone(Map.of("rules", Map.of())));
        assertEquals(Optional.empty(), Renewals.alertPhone(Map.of("alert_phone", "010", "quiet_start", -1L)), "prefs that do not decode are the default");
        assertEquals(Optional.empty(), Renewals.alertPhone(Map.of("alert_phone", 1L)));
        assertEquals(Optional.empty(), Renewals.alertPhone(null));
    }
}
