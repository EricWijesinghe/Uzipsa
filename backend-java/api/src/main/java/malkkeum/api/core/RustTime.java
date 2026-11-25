package malkkeum.api.core;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** chrono and uuid text forms the API reads and writes. */
public final class RustTime {
    /** chrono NaiveDate range: years i32::MIN >> 13 ..= i32::MAX >> 13. */
    private static final long MIN_YEAR = -262_144;
    private static final long MAX_YEAR = 262_143;
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final Pattern UUID_HYPHENATED = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern UUID_SIMPLE = Pattern.compile("[0-9a-fA-F]{32}");
    private static final DateTimeFormatter RFC2822 = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss '+0000'", Locale.ENGLISH);
    private static final DateTimeFormatter MICROS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private RustTime() {}

    /** rust: util.rs::today_kst. */
    public static LocalDate todayKst() { return LocalDate.ofInstant(Instant.now(), KST); }

    /**
     * chrono's {@code NaiveDate::from_str}: whitespace may lead each number and follow it; the year has an optional
     * sign (without one at most four digits), month and day one or two digits each, then nothing else.
     */
    public static Optional<LocalDate> parseNaiveDate(String s) {
        Cursor c = new Cursor(s);
        Long year = c.year();
        if (year == null || !c.literal('-')) return Optional.empty();
        Long month = c.number(2);
        if (month == null || !c.literal('-')) return Optional.empty();
        Long day = c.number(2);
        c.space();
        if (day == null || !c.done() || year < MIN_YEAR || year > MAX_YEAR) return Optional.empty();
        try {
            return Optional.of(LocalDate.of(year.intValue(), month.intValue(), day.intValue()));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }

    /** {@code DateTime<Utc>::from_str} for what the API writes: RFC 3339 with `T` or a space, any fraction, an offset. */
    public static Optional<Instant> parseUtc(String s) {
        try {
            return Optional.of(OffsetDateTime.parse(s.replaceFirst("^(\\d{4}-\\d{2}-\\d{2})[ t]", "$1T").replaceFirst("z$", "Z"),
                    DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant());
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** uuid's FromStr: hyphenated, simple, braced or urn form, any hex case. */
    public static Optional<UUID> parseUuid(String s) {
        String t = s.startsWith("urn:uuid:") ? s.substring("urn:uuid:".length()) : s;
        if (t.length() == 38 && t.startsWith("{") && t.endsWith("}")) t = t.substring(1, 37);
        if (UUID_SIMPLE.matcher(t).matches()) {
            t = t.substring(0, 8) + "-" + t.substring(8, 12) + "-" + t.substring(12, 16) + "-" + t.substring(16, 20) + "-" + t.substring(20);
        }
        return UUID_HYPHENATED.matcher(t).matches() ? Optional.of(UUID.fromString(t)) : Optional.empty();
    }

    /** rust: contract.rs::ts_key — RFC 3339 with microseconds and `Z`. */
    public static String tsKey(Instant t) { return MICROS.format(t.truncatedTo(ChronoUnit.MICROS)); }

    /** chrono to_rfc2822 of a UTC time: day not padded, `+0000`. */
    public static String rfc2822(Instant t) { return RFC2822.format(t.atOffset(ZoneOffset.UTC)); }

    /** Scanner over chrono's parse items. */
    private static final class Cursor {
        private final String s;
        private int i;

        Cursor(String s) { this.s = s; }

        void space() {
            while (i < s.length() && RustStr.isWhitespace(s.codePointAt(i))) i += Character.charCount(s.codePointAt(i));
        }

        boolean literal(char ch) {
            space();
            if (i < s.length() && s.charAt(i) == ch) {
                i++;
                return true;
            }
            return false;
        }

        boolean done() { return i == s.length(); }

        Long year() {
            space();
            if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
                boolean neg = s.charAt(i++) == '-';
                Long v = digits(Integer.MAX_VALUE);
                return v == null ? null : neg ? -v : v;
            }
            return digits(4);
        }

        Long number(int width) {
            space();
            return digits(width);
        }

        private Long digits(int max) {
            Matcher m = Pattern.compile("[0-9]{1," + Math.min(max, 19) + "}").matcher(s).region(i, s.length());
            if (!m.lookingAt()) return null;
            i = m.end();
            try {
                return Long.parseLong(m.group());
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}
