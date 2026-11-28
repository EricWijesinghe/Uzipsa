package malkkeum.domain.finance;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import malkkeum.domain.Won;
import malkkeum.domain.finance.Finance.Cell;
import malkkeum.domain.finance.Finance.DateRange;
import malkkeum.domain.finance.Finance.Grain;
import org.junit.jupiter.api.Test;

class FinanceTest {
    private static LocalDate d(int y, int m, int day) { return LocalDate.of(y, m, day); }

    private static DateRange r(LocalDate a, LocalDate b) { return new DateRange(a, b); }

    @Test
    void dayAndWeekPeriods() {
        assertEquals(r(d(2026, 11, 11), d(2026, 11, 11)), Finance.period("day", d(2026, 11, 11), null, null));
        // 2026-11-11 is a Wednesday: the week runs Mon 9th to Sun 15th.
        assertEquals(r(d(2026, 11, 9), d(2026, 11, 15)), Finance.period("week", d(2026, 11, 11), null, null));
        // Sunday belongs to the week that started the Monday before.
        assertEquals(r(d(2026, 11, 9), d(2026, 11, 15)), Finance.period("week", d(2026, 11, 15), null, null));
    }

    @Test
    void monthPeriodHandlesLeapFebruaryAndDecember() {
        assertEquals(r(d(2028, 2, 1), d(2028, 2, 29)), Finance.period("month", d(2028, 2, 10), null, null));
        assertEquals(r(d(2026, 2, 1), d(2026, 2, 28)), Finance.period("month", d(2026, 2, 1), null, null));
        assertEquals(r(d(2026, 12, 1), d(2026, 12, 31)), Finance.period("month", d(2026, 12, 31), null, null));
    }

    @Test
    void customPeriodValidatesOrderPresenceAndSpan() {
        err(() -> Finance.period("custom", d(2026, 1, 1), d(2026, 1, 5), d(2026, 1, 1)));
        err(() -> Finance.period("custom", d(2026, 1, 1), null, d(2026, 1, 5)));
        err(() -> Finance.period("custom", d(2026, 1, 1), d(2026, 1, 1), d(2029, 1, 1)));
        err(() -> Finance.period("nope", d(2026, 1, 1), null, null));
        assertEquals(r(d(2026, 1, 1), d(2026, 1, 3)), Finance.period("custom", d(2026, 1, 1), d(2026, 1, 1), d(2026, 1, 3)));
    }

    @Test
    void bucketsForDaysAndMonths() {
        assertEquals(3, Finance.buckets(Grain.DAY, d(2026, 1, 30), d(2026, 2, 1)).size());
        assertEquals(List.of(d(2026, 11, 1), d(2026, 12, 1), d(2027, 1, 1)), Finance.buckets(Grain.MONTH, d(2026, 11, 20), d(2027, 1, 3)));
        assertTrue(Finance.buckets(Grain.DAY, d(2026, 2, 2), d(2026, 2, 1)).isEmpty());
    }

    @Test
    void weeklyBucketsStartOnMonday() {
        // 2026-11-11 is a Wednesday, so its week starts on Monday 2026-11-09.
        assertEquals(List.of(d(2026, 11, 9), d(2026, 11, 16), d(2026, 11, 23)), Finance.buckets(Grain.WEEK, d(2026, 11, 11), d(2026, 11, 25)));
    }

    @Test
    void seriesRangesCoverTheLastNBuckets() {
        assertEquals(r(d(2026, 10, 13), d(2026, 11, 11)), Finance.seriesRange(Grain.DAY, d(2026, 11, 11), 30));
        assertEquals(r(d(2026, 8, 24), d(2026, 11, 11)), Finance.seriesRange(Grain.WEEK, d(2026, 11, 11), 12));
        assertEquals(r(d(2025, 12, 1), d(2026, 11, 11)), Finance.seriesRange(Grain.MONTH, d(2026, 11, 11), 12));
        assertEquals(r(d(2025, 2, 1), d(2026, 1, 5)), Finance.seriesRange(Grain.MONTH, d(2026, 1, 5), 12));
        assertEquals(12, Finance.buckets(Grain.MONTH, d(2025, 12, 1), d(2026, 11, 11)).size());
    }

    @Test
    void ratioInBasisPointsRoundsHalfUp() {
        assertEquals(3_333, Finance.ratioBps(1, 3));
        assertEquals(6_667, Finance.ratioBps(2, 3));
        assertEquals(0, Finance.ratioBps(0, 0));
    }

    @Test
    void vatEstimateIsTenPercentOfFee() {
        assertEquals(new Won(1_040), Finance.vatEstimate(new Won(10_400)));
        assertEquals(new Won(0), Finance.vatEstimate(new Won(0)));
    }

    @Test
    void csvTextGuardsFormulasAndQuotes() {
        assertEquals("'=SUM(A1)", Finance.csvText("=SUM(A1)"));
        assertEquals("'+1+1", Finance.csvText("+1+1"));
        assertEquals("'-2", Finance.csvText("-2"));
        assertEquals("'@cmd", Finance.csvText("@cmd"));
        assertEquals("\"a,b\"", Finance.csvText("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", Finance.csvText("say \"hi\""));
        assertEquals("\"줄\n바꿈\"", Finance.csvText("줄\n바꿈"));
        assertEquals("정상 텍스트", Finance.csvText("정상 텍스트"));
    }

    @Test
    void csvDocumentHasBomCrlfAndNumericCells() {
        String doc = Finance.csvDocument(List.of(List.of(Cell.text("구분"), Cell.text("금액")), List.of(Cell.text("=evil"), Cell.number(-5_000))));
        assertEquals("﻿구분,금액\r\n'=evil,-5000\r\n", doc);
    }

    // Java-only.
    @Test
    void grainNamesRoundTrip() {
        for (Grain g : Grain.values()) assertEquals(g, Grain.parse(g.truncUnit()).orElseThrow());
        assertTrue(Grain.parse("year").isEmpty());
        assertEquals("'\tx", Finance.csvText("\tx"));
        assertEquals("", Finance.csvText(""));
    }
}
