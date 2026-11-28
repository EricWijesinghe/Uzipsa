package malkkeum.domain.peak;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.peak.Peak.DayKind;
import malkkeum.domain.peak.Peak.PeakConfig;
import malkkeum.domain.peak.Peak.PeakSurcharge;
import org.junit.jupiter.api.Test;

class PeakTest {
    /** KST is UTC+9: subtract 9 hours to get the UTC instant. */
    private static Instant kst(int y, int m, int d, int h) {
        return LocalDateTime.of(y, m, d, h, 0).toInstant(ZoneOffset.UTC).minus(Duration.ofHours(9));
    }

    private static PeakSurcharge at(Instant t) { return Peak.peakSurcharge(PeakConfig.defaults(), t); }

    @Test
    void weekdayDaytimeHasNoSurcharge() {
        // 2026-11-11 is a Wednesday, 10:00 KST.
        PeakSurcharge s = at(kst(2026, 11, 11, 10));
        assertEquals(new PeakSurcharge(0, 0, null, false, 0), s);
        assertNull(s.dayKind());
    }

    @Test
    void saturdayIsWeekendSurcharge() {
        // 2026-11-14 is a Saturday.
        PeakSurcharge s = at(kst(2026, 11, 14, 10));
        assertEquals(1_000, s.bps());
        assertEquals(1_000, s.dayBps());
        assertTrue(s.isWeekend());
    }

    @Test
    void sundayEveningStacksDayAndEvening() {
        // 2026-11-15 is a Sunday, 19:00 KST: weekend 10% + evening 10%.
        PeakSurcharge s = at(kst(2026, 11, 15, 19));
        assertEquals(1_000, s.dayBps());
        assertEquals(1_000, s.eveningBps());
        assertEquals(2_000, s.bps());
    }

    @Test
    void eveningWindowEndIsExclusive() {
        assertEquals(0, at(kst(2026, 11, 11, 17)).eveningBps());
        assertEquals(1_000, at(kst(2026, 11, 11, 18)).eveningBps());
        assertEquals(1_000, at(kst(2026, 11, 11, 21)).eveningBps());
        assertEquals(0, at(kst(2026, 11, 11, 22)).eveningBps());
    }

    @Test
    void publicHolidayOnWeekdayUsesHolidayRate() {
        // 2026-10-09 (한글날) is a Friday.
        PeakSurcharge s = at(kst(2026, 10, 9, 10));
        assertEquals(DayKind.PUBLIC, s.dayKind());
        assertEquals(2_000, s.dayBps());
        assertEquals(2_000, s.bps());
    }

    @Test
    void chuseokPeriodUsesLunarRateNotSumWithWeekend() {
        // 2026-09-26 is a Saturday inside the 추석 block: max(weekend 10%, lunar 30%) = 30%, not 40%.
        PeakSurcharge s = at(kst(2026, 9, 26, 10));
        assertEquals(DayKind.LUNAR_PERIOD, s.dayKind());
        assertEquals(3_000, s.dayBps());
        assertEquals(3_000, s.bps());
    }

    @Test
    void substituteHolidayCountsAsPublic() {
        // 2026-03-02 is the substitute for 삼일절 (Sunday 3/1).
        assertEquals(DayKind.PUBLIC, at(kst(2026, 3, 2, 10)).dayKind());
    }

    @Test
    void totalIsCappedAtMax() {
        // Chuseok Saturday evening would be 30% + 10% = 40%, capped to 25%.
        assertEquals(2_500, Peak.peakSurcharge(PeakConfig.defaults().withMaxBps(2_500), kst(2026, 9, 26, 19)).bps());
    }

    @Test
    void kstDateBoundaryIsUsedNotUtc() {
        // 2026-11-14 23:30 UTC is already 2026-11-15 08:30 KST (Sunday).
        assertTrue(at(Instant.parse("2026-11-14T23:30:00Z")).isWeekend());
    }

    @Test
    void amountOnRoundsTo100Won() {
        PeakSurcharge s = new PeakSurcharge(1_000, 1_000, null, true, 0);
        assertEquals(new Won(18_500), s.amountOn(new Won(185_000)));
        assertEquals(new Won(18_100), s.amountOn(new Won(180_000 + 1_234)));
    }

    @Test
    void kstToUtcConvertsVisitSlot() {
        LocalDate d = LocalDate.of(2026, 11, 11);
        assertEquals(Optional.of(Instant.parse("2026-11-11T01:00:00Z")), Peak.kstToUtc(d, 10));
        assertEquals(Optional.empty(), Peak.kstToUtc(d, 24));
    }

    @Test
    void savedConfigWithoutTheFixedScopeKeepsPeakOffForFixedVisits() {
        // Settings saved before the owner scope existed: fixed visits stay at base price, as before.
        String legacy = "{\"weekend_bps\":1000,\"public_holiday_bps\":2000,\"lunar_period_bps\":3000,\"evening_bps\":1000,"
                + "\n            \"evening_start_hour\":18,\"evening_end_hour\":22,\"max_bps\":5000}";
        PeakConfig c = Serde.read(legacy, PeakConfig.class);
        assertFalse(c.applyToFixed());
        assertEquals(PeakConfig.defaults(), c);
    }

    @Test
    void validateRejectsBadConfig() {
        assertDoesNotThrow(() -> PeakConfig.defaults().validate());
        PeakConfig badRate = new PeakConfig(10_001, 2_000, 3_000, 1_000, 18, 22, 5_000, false);
        assertEquals(DomainError.outOfRange("peak_bps"), err(badRate::validate));
        PeakConfig badHours = new PeakConfig(1_000, 2_000, 3_000, 1_000, 22, 18, 5_000, false);
        assertEquals(DomainError.outOfRange("evening_hours"), err(badHours::validate));
    }

    /** LocalDate.of refuses invalid dates at class load; this pins that every one of the 54 rows loaded. */
    @Test
    void everyHolidayEntryIsARealDate() {
        assertEquals(54, Peak.KR_HOLIDAYS.size());
    }

    // Java-only.
    @Test
    void surchargeJsonIsSnakeCase() {
        assertEquals(Serde.parse("{\"bps\":3000,\"day_bps\":3000,\"day_kind\":\"lunar_period\",\"is_weekend\":true,\"evening_bps\":0}"),
                Serde.tree(at(kst(2026, 9, 26, 10))));
        assertEquals(Serde.parse("{\"weekend_bps\":1000,\"public_holiday_bps\":2000,\"lunar_period_bps\":3000,\"evening_bps\":1000,"
                + "\"evening_start_hour\":18,\"evening_end_hour\":22,\"max_bps\":5000,\"apply_to_fixed\":false}"), Serde.tree(PeakConfig.defaults()));
    }
}
