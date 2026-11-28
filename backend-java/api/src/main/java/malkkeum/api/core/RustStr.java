package malkkeum.api.core;

import java.util.Locale;

/** Rust {@code str} methods whose Java look-alikes differ: {@code trim} uses the Unicode White_Space property. */
public final class RustStr {
    private RustStr() {}

    /** Unicode White_Space (what char::is_whitespace tests); Java's isWhitespace leaves out NBSP and friends. */
    public static boolean isWhitespace(int c) {
        return (c >= 0x09 && c <= 0x0d) || c == 0x20 || c == 0x85 || c == 0xa0 || c == 0x1680 || (c >= 0x2000 && c <= 0x200a)
                || c == 0x2028 || c == 0x2029 || c == 0x202f || c == 0x205f || c == 0x3000;
    }

    public static String trim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isWhitespace(s.codePointAt(start))) start += Character.charCount(s.codePointAt(start));
        while (end > start && isWhitespace(s.codePointBefore(end))) end -= Character.charCount(s.codePointBefore(end));
        return s.substring(start, end);
    }

    /** str::to_lowercase (full Unicode mapping, final sigma rule, no locale). */
    public static String toLowercase(String s) { return s.toLowerCase(Locale.ROOT); }

    /** u8::is_ascii_graphic: '!'..='~'. */
    public static boolean isAsciiGraphic(char c) { return c >= '!' && c <= '~'; }

    public static boolean isAsciiDigit(char c) { return c >= '0' && c <= '9'; }

    public static boolean isAsciiAlphanumeric(char c) { return isAsciiDigit(c) || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'); }

    /** {@code s.chars().take(n).collect::<String>()}: the first n code points. */
    public static String takeChars(String s, int n) {
        int count = s.codePointCount(0, s.length());
        return count <= n ? s : s.substring(0, s.offsetByCodePoints(0, n));
    }

    /** Rust {@code i64::from_str}: an optional sign then ASCII digits; anything else (or overflow) is NumberFormatException. */
    public static long parseI64(String s) {
        String digits = s.startsWith("+") || s.startsWith("-") ? s.substring(1) : s;
        if (digits.isEmpty() || !digits.chars().allMatch(c -> c >= '0' && c <= '9')) throw new NumberFormatException(s);
        return Long.parseLong(s);
    }
}
