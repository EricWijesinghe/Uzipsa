package malkkeum.domain.subscription;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.subscription.Subscription.Cadence;
import malkkeum.domain.subscription.Subscription.Policy;
import malkkeum.domain.subscription.Subscription.Retry;
import malkkeum.domain.subscription.Subscription.VisitPrice;
import org.junit.jupiter.api.Test;

class SubscriptionTest {
    private static LocalDate d(int y, int m, int day) { return LocalDate.of(y, m, day); }

    private static long days(LocalDate a, LocalDate b) { return ChronoUnit.DAYS.between(a, b); }

    @Test
    void cadenceWeeksRoundTrip() {
        for (Cadence c : Cadence.values()) assertEquals(c, Cadence.fromWeeks(c.weeks()));
        assertEquals(DomainError.outOfRange("cadence_weeks"), err(() -> Cadence.fromWeeks(3)));
    }

    /** Every day of 2026 and 2027 as a deterministic sweep (no RNG, so failures reproduce). */
    @Test
    void firstVisitIsTheRequestedWeekdayWithinSixDays() {
        for (int i = 0; i < 730; i++) {
            LocalDate earliest = d(2026, 1, 1).plusDays(i);
            for (int wd = 0; wd < 7; wd++) {
                DayOfWeek weekday = Subscription.weekdayFromIndex(wd);
                LocalDate v = Subscription.firstVisit(earliest, weekday);
                assertEquals(weekday, v.getDayOfWeek(), earliest + " -> " + v);
                assertTrue(!v.isBefore(earliest) && days(earliest, v) <= 6, earliest + " -> " + v);
            }
        }
    }

    @Test
    void weekdayIndexIsMondayBased() {
        assertEquals(DayOfWeek.MONDAY, Subscription.weekdayFromIndex(0));
        assertEquals(DayOfWeek.SUNDAY, Subscription.weekdayFromIndex(6));
        err(() -> Subscription.weekdayFromIndex(7));
    }

    @Test
    void visitsStepByCadenceAndStayInWindow() {
        LocalDate anchor = d(2026, 11, 16); // a Monday
        assertEquals(List.of(d(2026, 11, 16), d(2026, 11, 23), d(2026, 11, 30)), Subscription.visitDates(anchor, Cadence.WEEKLY, d(2026, 11, 1), d(2026, 11, 30)));
        assertEquals(List.of(d(2026, 11, 30), d(2026, 12, 14)), Subscription.visitDates(anchor, Cadence.BIWEEKLY, d(2026, 11, 17), d(2026, 12, 15)));
        assertEquals(List.of(d(2026, 11, 16), d(2026, 12, 14)), Subscription.visitDates(anchor, Cadence.EVERY4_WEEKS, d(2026, 11, 1), d(2026, 12, 31)));
        assertTrue(Subscription.visitDates(anchor, Cadence.WEEKLY, d(2026, 12, 1), d(2026, 11, 1)).isEmpty());
    }

    @Test
    void visitSchedulePropertiesHoldForEveryCadenceAndWindow() {
        for (Cadence cadence : Cadence.values()) {
            long step = cadence.weeks() * 7;
            for (int anchorOffset = 0; anchorOffset < 400; anchorOffset += 13) {
                LocalDate anchor = d(2026, 1, 1).plusDays(anchorOffset);
                for (int fromOffset = 0; fromOffset < 420; fromOffset += 29) {
                    LocalDate from = d(2026, 1, 1).plusDays(fromOffset);
                    LocalDate until = from.plusDays(Subscription.HORIZON_DAYS);
                    List<LocalDate> got = Subscription.visitDates(anchor, cadence, from, until);
                    assertTrue(got.stream().allMatch(v -> !v.isBefore(from) && !v.isAfter(until)), "window " + from + ".." + until + ": " + got);
                    assertTrue(got.stream().allMatch(v -> Math.floorMod(days(anchor, v), step) == 0), "off-cadence: " + got);
                    for (int k = 1; k < got.size(); k++) assertEquals(step, days(got.get(k - 1), got.get(k)), "gap: " + got);
                    // Nothing on the cadence inside the window is missed.
                    long expected = 0;
                    for (long i = 0; i <= Subscription.HORIZON_DAYS; i++) {
                        long n = days(anchor, from.plusDays(i));
                        if (n >= 0 && Math.floorMod(n, step) == 0) expected++;
                    }
                    assertEquals(expected, got.size(), "anchor " + anchor + " window " + from);
                }
            }
        }
    }

    @Test
    void visitPriceDiscountsAndBounds() {
        assertEquals(new VisitPrice(0, 50_000), Subscription.visitPrice(50_000, 0));
        assertEquals(new VisitPrice(5_000, 45_000), Subscription.visitPrice(50_000, 10));
        // Rounds the discount down: 10% of 12_345 is 1_234.5 -> 1_234.
        assertEquals(1_234, Subscription.visitPrice(12_345, 10).discount());
        assertEquals(DomainError.outOfRange("discount_percent"), err(() -> Subscription.visitPrice(50_000, 31)));
        for (long list = 0; list < 200_000; list += 997) {
            for (int pct = 0; pct <= Subscription.MAX_DISCOUNT_PERCENT; pct++) {
                VisitPrice p = Subscription.visitPrice(list, pct);
                assertEquals(list, p.total() + p.discount());
                assertTrue(p.discount() >= 0 && p.total() >= 0);
            }
        }
    }

    @Test
    void monthlyEquivalentMatchesVisitsPerMonth() {
        assertEquals(216_667, Subscription.monthlyEquivalent(50_000, Cadence.WEEKLY)); // 52 / 12 visits
        assertEquals(108_333, Subscription.monthlyEquivalent(50_000, Cadence.BIWEEKLY));
        assertEquals(54_167, Subscription.monthlyEquivalent(50_000, Cadence.EVERY4_WEEKS));
        for (long perVisit = 0; perVisit < 300_000; perVisit += 1_000) {
            assertTrue(Subscription.monthlyEquivalent(perVisit, Cadence.WEEKLY) >= Subscription.monthlyEquivalent(perVisit, Cadence.BIWEEKLY));
            assertTrue(Subscription.monthlyEquivalent(perVisit, Cadence.BIWEEKLY) >= Subscription.monthlyEquivalent(perVisit, Cadence.EVERY4_WEEKS));
        }
    }

    @Test
    void proratedPartsNeverExceedTheMonth() {
        LocalDate ms = d(2026, 2, 1);
        LocalDate me = d(2026, 2, 28);
        assertEquals(280_000, Subscription.prorate(280_000, 28, 28));
        assertEquals(140_000, Subscription.prorate(280_000, 14, 28));
        assertEquals(0, Subscription.prorate(100, 0, 28));
        assertEquals(0, Subscription.prorate(100, 1, 0));
        long last = 0;
        for (long used = 0; used <= 28; used++) {
            long part = Subscription.prorate(280_000, used, 28);
            assertTrue(part >= last && part <= 280_000, "not monotone at " + used);
            last = part;
        }
        // Active window math agrees with the calendar.
        assertEquals(19, Subscription.activeDays(d(2026, 2, 10), null, ms, me));
        assertEquals(5, Subscription.activeDays(d(2026, 1, 1), d(2026, 2, 5), ms, me));
        assertEquals(0, Subscription.activeDays(d(2026, 3, 1), null, ms, me));
        assertEquals(0, Subscription.activeDays(d(2025, 1, 1), d(2025, 1, 2), ms, me));
    }

    @Test
    void activeDaysPartitionAMonthWhenASubscriptionMovesBetweenMonths() {
        // A sub ending on day N of a month and the next one starting on N+1 cover every day once.
        for (int end = 1; end < 28; end++) {
            LocalDate ended = d(2026, 3, end);
            long a = Subscription.activeDays(d(2026, 1, 1), ended, d(2026, 3, 1), d(2026, 3, 31));
            long b = Subscription.activeDays(ended.plusDays(1), null, d(2026, 3, 1), d(2026, 3, 31));
            assertEquals(31, a + b, "end " + ended);
        }
    }

    @Test
    void failuresRetryThenPause() {
        assertEquals(new Retry.After(Subscription.RETRY_AFTER_HOURS), Subscription.afterFailure(1));
        assertEquals(new Retry.After(Subscription.RETRY_AFTER_HOURS), Subscription.afterFailure(Subscription.PAUSE_AFTER_FAILURES - 1));
        assertEquals(new Retry.Pause(), Subscription.afterFailure(Subscription.PAUSE_AFTER_FAILURES));
        assertEquals(new Retry.Pause(), Subscription.afterFailure(9));
    }

    @Test
    void churnNeedsABase() {
        assertEquals(Optional.empty(), Subscription.churnBps(0, 3));
        assertEquals(Optional.of(500L), Subscription.churnBps(200, 10)); // 5.00%
        assertEquals(Optional.of(0L), Subscription.churnBps(50, 0));
    }

    @Test
    void policyBounds() {
        assertDoesNotThrow(() -> Policy.DEFAULT.validate());
        assertDoesNotThrow(() -> new Policy(Subscription.MAX_DISCOUNT_PERCENT).validate());
        assertThrows(DomainError.class, () -> new Policy(Subscription.MAX_DISCOUNT_PERCENT + 1).validate());
    }

    // Java-only.
    @Test
    void jsonFollowsSerde() {
        assertEquals(Serde.parse("\"every4_weeks\""), Serde.tree(Cadence.EVERY4_WEEKS));
        assertEquals(Policy.DEFAULT, Serde.read("{}", Policy.class));
        assertEquals(new Policy(10), Serde.read("{\"discount_percent\":10}", Policy.class));
    }
}
