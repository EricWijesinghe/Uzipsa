package malkkeum.domain.peak;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import malkkeum.domain.DomainError;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Peak pricing: weekend, Korean public holiday, Seollal/Chuseok period and evening-hour surcharges. Pure: callers pass
 * the UTC start instant; all calendar math happens in KST (UTC+9). rust: peak.rs
 */
public final class Peak {
    private static final long FULL_BPS = 10_000;
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final long MAX_HOUR = 24;

    private Peak() {}

    public enum DayKind {
        /** Public holiday or its substitute holiday (대체공휴일). */
        @JsonProperty("public") PUBLIC,
        /** Day inside the Seollal (설날) or Chuseok (추석) holiday block, including its substitute days. */
        @JsonProperty("lunar_period") LUNAR_PERIOD
    }

    /**
     * Korean public holidays and lunar-holiday blocks, KST calendar dates.
     *
     * <p>Source: 대한민국 공휴일 (행정안전부 「관공서의 공휴일에 관한 규정」, 대체공휴일 적용 대상 포함), 음력 기반 날짜(설날·부처님오신날·추석)는
     * 한국천문연구원 음력 달력 기준. shortcut: 2027-2028 entries are hand-derived from the statute and lunar calendar and not
     * yet re-checked against the KASI published table, verify before go-live. Not included: 임시공휴일 (ad-hoc holidays
     * declared by the government) and 현충일 substitutes (not legally substitutable).
     */
    static final Map<LocalDate, DayKind> KR_HOLIDAYS = holidays();

    private static Map<LocalDate, DayKind> holidays() {
        DayKind p = DayKind.PUBLIC;
        DayKind l = DayKind.LUNAR_PERIOD;
        Object[][] rows = {
            // 2026
            {2026, 1, 1, p}, {2026, 2, 16, l}, {2026, 2, 17, l}, {2026, 2, 18, l}, {2026, 3, 1, p},
            {2026, 3, 2, p}, // substitute for 3/1 (Sunday)
            {2026, 5, 5, p},
            {2026, 5, 24, p}, // 부처님오신날
            {2026, 5, 25, p}, // substitute (Sunday)
            {2026, 6, 6, p}, {2026, 8, 15, p},
            {2026, 8, 17, p}, // substitute (Saturday)
            {2026, 9, 24, l}, {2026, 9, 25, l}, {2026, 9, 26, l}, {2026, 10, 3, p},
            {2026, 10, 5, p}, // substitute (Saturday)
            {2026, 10, 9, p}, {2026, 12, 25, p},
            // 2027
            {2027, 1, 1, p}, {2027, 2, 5, l}, {2027, 2, 6, l}, {2027, 2, 7, l},
            {2027, 2, 8, l}, // substitute for 설날 (Saturday)
            {2027, 3, 1, p}, {2027, 5, 5, p},
            {2027, 5, 13, p}, // 부처님오신날
            {2027, 6, 6, p}, {2027, 8, 15, p},
            {2027, 8, 16, p}, // substitute (Sunday)
            {2027, 10, 3, p},
            {2027, 10, 4, p}, // substitute (Sunday)
            {2027, 10, 9, p},
            {2027, 10, 11, p}, // substitute (Saturday)
            {2027, 10, 14, l}, {2027, 10, 15, l}, {2027, 10, 16, l}, {2027, 12, 25, p},
            {2027, 12, 27, p}, // substitute (Saturday)
            // 2028
            {2028, 1, 1, p}, {2028, 1, 25, l}, {2028, 1, 26, l}, {2028, 1, 27, l}, {2028, 3, 1, p},
            {2028, 5, 2, p}, // 부처님오신날
            {2028, 5, 5, p}, {2028, 6, 6, p}, {2028, 8, 15, p}, {2028, 10, 2, l},
            {2028, 10, 3, l}, // 추석 and 개천절 overlap
            {2028, 10, 4, l},
            {2028, 10, 5, p}, // substitute for overlapping 개천절
            {2028, 10, 9, p}, {2028, 12, 25, p},
        };
        Map<LocalDate, DayKind> out = new TreeMap<>();
        for (Object[] r : rows) {
            LocalDate d = LocalDate.of((Integer) r[0], (Integer) r[1], (Integer) r[2]);
            if (out.putIfAbsent(d, (DayKind) r[3]) != null) throw new IllegalStateException("duplicate holiday " + d);
        }
        return Map.copyOf(out);
    }

    /** Looks up the holiday kind for a KST calendar date, if any. */
    public static Optional<DayKind> holidayKind(LocalDate date) { return Optional.ofNullable(KR_HOLIDAYS.get(date)); }

    /**
     * Owner-configurable surcharges, in basis points (10_000 = 100%) of the pre-VAT amount. Evening window is
     * {@code [eveningStartHour, eveningEndHour)} in KST hours (u32). {@code maxBps}: hard cap on the total surcharge.
     * {@code applyToFixed}: whether fixed-price and subscription visits pay the surcharge too (quotes always show it);
     * serde-default false, so live prices change only when the owner turns it on.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record PeakConfig(@Req long weekendBps, @Req long publicHolidayBps, @Req long lunarPeriodBps, @Req long eveningBps,
            @Req long eveningStartHour, @Req long eveningEndHour, @Req long maxBps, boolean applyToFixed) {
        public PeakConfig {
            Text.u32("evening_start_hour", eveningStartHour);
            Text.u32("evening_end_hour", eveningEndHour);
        }

        /** Prototype values; the business confirms final numbers. */
        public static PeakConfig defaults() { return new PeakConfig(1_000, 2_000, 3_000, 1_000, 18, 22, 5_000, false); }

        public PeakConfig withMaxBps(long v) {
            return new PeakConfig(weekendBps, publicHolidayBps, lunarPeriodBps, eveningBps, eveningStartHour, eveningEndHour, v, applyToFixed);
        }

        /** Rejects inconsistent owner input before it is stored or used. */
        public void validate() {
            for (long r : new long[] {weekendBps, publicHolidayBps, lunarPeriodBps, eveningBps, maxBps}) {
                if (r < 0 || r > FULL_BPS) throw DomainError.outOfRange("peak_bps");
            }
            if (eveningStartHour >= eveningEndHour || eveningEndHour > MAX_HOUR) throw DomainError.outOfRange("evening_hours");
        }
    }

    /**
     * Itemised surcharge so the quote breakdown can show each reason. {@code dayBps}: day-type component (weekend,
     * public holiday or lunar period: the largest applies, not a sum). {@code dayKind} nullable.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record PeakSurcharge(@Req long bps, @Req long dayBps, DayKind dayKind, @Req boolean isWeekend, @Req long eveningBps) {
        /** Surcharge amount on a pre-VAT base, rounded to 100 won like quotes. */
        public Won amountOn(Won base) { return base.timesBps(bps).round100(); }
    }

    /** UTC instant of a KST visit date and start hour (hour 0-23); empty for any other hour. */
    public static Optional<Instant> kstToUtc(LocalDate date, long hour) {
        if (hour < 0 || hour >= MAX_HOUR) return Optional.empty();
        return Optional.of(date.atTime((int) hour, 0).toInstant(KST));
    }

    /**
     * Surcharge for a booking starting at {@code start} (UTC instant). Rules: day-type = max(weekend, public holiday,
     * lunar period); evening is added on top; the total is capped at {@code maxBps}.
     */
    public static PeakSurcharge peakSurcharge(PeakConfig config, Instant start) {
        OffsetDateTime local = start.atOffset(KST);
        LocalDate date = local.toLocalDate();
        boolean isWeekend = date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
        DayKind dayKind = KR_HOLIDAYS.get(date);
        long weekendBps = isWeekend ? config.weekendBps() : 0;
        long holidayBps = dayKind == null ? 0 : dayKind == DayKind.PUBLIC ? config.publicHolidayBps() : config.lunarPeriodBps();
        long dayBps = Math.max(weekendBps, holidayBps);
        long hour = local.getHour();
        boolean inEvening = hour >= config.eveningStartHour() && hour < config.eveningEndHour();
        long eveningBps = inEvening ? config.eveningBps() : 0;
        return new PeakSurcharge(Math.min(dayBps + eveningBps, config.maxBps()), dayBps, dayKind, isWeekend, eveningBps);
    }
}
