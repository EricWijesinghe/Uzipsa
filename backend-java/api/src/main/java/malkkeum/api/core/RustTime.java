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

    /**
     * chrono's {@code DateTime::parse_from_rfc3339}: `YYYY-MM-DD`, `T`/`t`/space, `hh:mm:ss` (second 60 is the leap
     * second, read as 59 plus one second of nanos), an optional `.` with at least one digit (any number, cut at nanos),
     * then `Z`/`z` or a `+hh:mm`/`-hh:mm`/`−hh:mm` offset under 24 h, and nothing else.
     */
    public static Optional<Instant> parseRfc3339(String s) {
        byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (b.length < 19 || b[4] != '-' || b[7] != '-' || b[13] != ':' || b[16] != ':') return Optional.empty();
        if (b[10] != 'T' && b[10] != 't' && b[10] != ' ') return Optional.empty();
        int year = digits(b, 0, 4), month = digits(b, 5, 2), day = digits(b, 8, 2);
        int hour = digits(b, 11, 2), minute = digits(b, 14, 2), sec = digits(b, 17, 2);
        if (year < 0 || month < 0 || day < 0 || hour < 0 || minute < 0 || sec < 0) return Optional.empty();
        long nanos = sec == 60 ? 1_000_000_000L : 0;
        if (sec == 60) sec = 59;
        int i = 19;
        if (i < b.length && b[i] == '.') {
            int from = ++i;
            while (i < b.length && b[i] >= '0' && b[i] <= '9') i++;
            if (i == from) return Optional.empty();
            String frac = (new String(b, from, Math.min(i - from, 9), java.nio.charset.StandardCharsets.US_ASCII) + "00000000").substring(0, 9);
            nanos += Long.parseLong(frac);
        }
        if (hour >= 24 || minute >= 60 || sec >= 60) return Optional.empty();
        Integer offset = rfc3339Offset(b, i);
        if (offset == null) return Optional.empty();
        try {
            LocalDate date = LocalDate.of(year, month, day);
            long epoch = date.toEpochDay() * 86_400 + hour * 3600L + minute * 60L + sec - offset;
            return Optional.of(Instant.ofEpochSecond(epoch, nanos));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }

    /** The ASCII digits at {@code from} as a number, or -1. */
    private static int digits(byte[] b, int from, int len) {
        int v = 0;
        for (int k = from; k < from + len; k++) {
            if (b[k] < '0' || b[k] > '9') return -1;
            v = v * 10 + (b[k] - '0');
        }
        return v;
    }

    /** chrono scan::timezone_offset as parse_rfc3339 calls it, which must end the text; seconds east, or null. */
    private static Integer rfc3339Offset(byte[] b, int i) {
        if (i < b.length && (b[i] == 'Z' || b[i] == 'z')) return i + 1 == b.length ? 0 : null;
        int sign;
        if (i < b.length && b[i] == '+') { sign = 1; i++; }
        else if (i < b.length && b[i] == '-') { sign = -1; i++; }
        else if (i + 2 < b.length && (b[i] & 0xff) == 0xE2 && (b[i + 1] & 0xff) == 0x88 && (b[i + 2] & 0xff) == 0x92) { sign = -1; i += 3; }
        else return null;
        if (b.length - i != 5 || b[i + 2] != ':') return null;
        int h1 = b[i] - '0', h2 = b[i + 1] - '0', m1 = b[i + 3] - '0', m2 = b[i + 4] - '0';
        if (h1 < 0 || h1 > 9 || h2 < 0 || h2 > 9 || m1 < 0 || m1 > 5 || m2 < 0 || m2 > 9) return null;
        int secs = (h1 * 10 + h2) * 3600 + (m1 * 10 + m2) * 60;
        return secs < 86_400 ? sign * secs : null;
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
