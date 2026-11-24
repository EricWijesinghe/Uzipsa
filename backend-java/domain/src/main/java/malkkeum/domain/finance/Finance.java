package malkkeum.domain.finance;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import malkkeum.domain.DomainError;
import malkkeum.domain.Won;

/**
 * Owner finance rules: reporting periods, chart buckets, VAT estimate and CSV escaping. Pure: callers pass the anchor
 * date (KST) and get inclusive date ranges back. rust: finance.rs
 */
public final class Finance {
    /** Korean VAT rate (10%) applied to the platform fee for the estimate. */
    public static final long VAT_BPS = 1_000;
    /** Longest custom range the reports accept (two years plus a little). */
    public static final long MAX_RANGE_DAYS = 800;
    /** UTF-8 byte order mark: makes Excel read Korean text correctly. */
    public static final String CSV_BOM = "﻿";
    private static final int MONTHS = 12;
    private static final int WEEK_DAYS = 7;

    private Finance() {}

    /** Inclusive {@code [from, to]} date range. */
    public record DateRange(LocalDate from, LocalDate to) {}

    /**
     * Inclusive range for a named period. {@code kind} is day | week | month | custom. {@code week} runs Monday to
     * Sunday. {@code custom} needs both {@code from} and {@code to} (nullable otherwise).
     */
    public static DateRange period(String kind, LocalDate anchor, LocalDate from, LocalDate to) {
        DateRange range = switch (kind) {
            case "day" -> new DateRange(anchor, anchor);
            case "week" -> {
                LocalDate monday = weekStart(anchor);
                yield new DateRange(monday, monday.plusDays(6));
            }
            case "month" -> {
                LocalDate first = anchor.withDayOfMonth(1);
                yield new DateRange(first, lastDayOfMonth(first));
            }
            case "custom" -> {
                if (from == null) throw DomainError.outOfRange("from");
                if (to == null) throw DomainError.outOfRange("to");
                yield new DateRange(from, to);
            }
            default -> throw DomainError.outOfRange("period");
        };
        if (range.from().isAfter(range.to()) || ChronoUnit.DAYS.between(range.from(), range.to()) >= MAX_RANGE_DAYS) {
            throw DomainError.outOfRange("period");
        }
        return range;
    }

    /** Chart grain. Buckets are keyed by their first day (Monday for weeks, the 1st for months). */
    public enum Grain {
        DAY, WEEK, MONTH;

        /** SQL {@code date_trunc} unit for this grain. */
        public String truncUnit() {
            return switch (this) {
                case DAY -> "day";
                case WEEK -> "week";
                case MONTH -> "month";
            };
        }

        public static Optional<Grain> parse(String s) {
            return switch (s) {
                case "day" -> Optional.of(DAY);
                case "week" -> Optional.of(WEEK);
                case "month" -> Optional.of(MONTH);
                default -> Optional.empty();
            };
        }
    }

    private static LocalDate weekStart(LocalDate d) { return d.minusDays(d.getDayOfWeek().getValue() - 1L); }

    /** The last {@code count} (u32) buckets ending with the one containing {@code today}: {@code (first_key, today)}. */
    public static DateRange seriesRange(Grain grain, LocalDate today, long count) {
        long back = Math.max(count, 1) - 1;
        LocalDate first = switch (grain) {
            case DAY -> today.minusDays(back);
            case WEEK -> buckets(Grain.WEEK, today, today).get(0).minusDays(WEEK_DAYS * back);
            case MONTH -> {
                int total = today.getYear() * MONTHS + (today.getMonthValue() - 1) - (int) back;
                yield LocalDate.of(Math.floorDiv(total, MONTHS), Math.floorMod(total, MONTHS) + 1, 1);
            }
        };
        return new DateRange(first, today);
    }

    /** Share of {@code whole} in basis points (10_000 = 100%), rounded half-up. Zero when {@code whole} is zero. */
    public static long ratioBps(long part, long whole) { return whole <= 0 ? 0 : (part * 10_000 + whole / 2) / whole; }

    /** Every bucket key from the one containing {@code from} up to the one containing {@code to}, in order. */
    public static List<LocalDate> buckets(Grain grain, LocalDate from, LocalDate to) {
        List<LocalDate> out = new ArrayList<>();
        LocalDate cur = switch (grain) {
            case DAY -> from;
            case WEEK -> weekStart(from);
            case MONTH -> from.withDayOfMonth(1);
        };
        while (!cur.isAfter(to)) {
            out.add(cur);
            cur = switch (grain) {
                case DAY -> cur.plusDays(1);
                case WEEK -> cur.plusDays(WEEK_DAYS);
                case MONTH -> cur.plusMonths(1);
            };
        }
        return List.copyOf(out);
    }

    /** Estimated VAT owed on the platform fee (fee is VAT-inclusive, so this is an estimate only). */
    public static Won vatEstimate(Won fee) { return fee.timesBps(VAT_BPS); }

    /** One CSV cell. Text is guarded against spreadsheet formula injection; numbers stay numeric. */
    public sealed interface Cell {
        record Text(String value) implements Cell {}

        record Number(long value) implements Cell {}

        static Cell text(String s) { return new Text(s); }

        static Cell number(long n) { return new Number(n); }
    }

    /** Escapes one text cell: formula triggers get a leading apostrophe, then RFC 4180 quoting. */
    public static String csvText(String v) {
        String guarded = !v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0 ? "'" + v : v;
        if (guarded.chars().anyMatch(c -> c == ',' || c == '"' || c == '\n' || c == '\r')) {
            return "\"" + guarded.replace("\"", "\"\"") + "\"";
        }
        return guarded;
    }

    /** A whole CSV document: BOM, then CRLF line endings. */
    public static String csvDocument(List<List<Cell>> rows) {
        StringBuilder out = new StringBuilder(CSV_BOM);
        for (List<Cell> row : rows) {
            out.append(row.stream().map(c -> switch (c) {
                case Cell.Text t -> csvText(t.value());
                case Cell.Number n -> Long.toString(n.value());
            }).collect(Collectors.joining(","))).append("\r\n");
        }
        return out.toString();
    }

    private static LocalDate lastDayOfMonth(LocalDate first) { return first.plusMonths(1).minusDays(1); }
}
