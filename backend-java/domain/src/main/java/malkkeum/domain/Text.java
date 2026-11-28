package malkkeum.domain;

/** Rust std string and integer semantics the rules depend on: Unicode White_Space, trim, char counts, byte order, ranges. */
public final class Text {
    public static final long U8_MAX = 0xFF;
    public static final long U16_MAX = 0xFFFF;
    public static final long U32_MAX = 0xFFFF_FFFFL;

    private Text() {}

    /** Rust {@code char::is_whitespace}: the Unicode White_Space property (wider than Java's isWhitespace, e.g. NBSP). */
    public static boolean isWhitespace(int c) {
        return (c >= 0x09 && c <= 0x0D) || c == 0x20 || c == 0x85 || c == 0xA0 || c == 0x1680 || (c >= 0x2000 && c <= 0x200A)
                || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000;
    }

    /** Rust {@code str::trim}. Every White_Space character is in the BMP, so char-wise is exact. */
    public static String trim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isWhitespace(s.charAt(start))) start++;
        while (end > start && isWhitespace(s.charAt(end - 1))) end--;
        return s.substring(start, end);
    }

    /** Rust {@code s.chars().count()}. */
    public static int charCount(String s) { return s.codePointCount(0, s.length()); }

    /** Rust {@code String} ordering (UTF-8 bytes, i.e. code points); Java's compareTo orders UTF-16 units instead. */
    public static int compare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i);
            int y = b.codePointAt(j);
            if (x != y) return Integer.compare(x, y);
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Boolean.compare(i < a.length(), j < b.length());
    }

    /**
     * Range check for a value Rust holds in an unsigned or narrower integer type (u8, u16, u32) while Java holds it wider.
     * Records call it from their constructors, so an out-of-range JSON number fails to bind as serde's would.
     */
    public static long range(String field, long v, long min, long max) {
        if (v < min || v > max) throw new IllegalArgumentException(field + " out of range: " + v);
        return v;
    }

    public static int u8(String field, int v) { return (int) range(field, v, 0, U8_MAX); }

    public static int u16(String field, int v) { return (int) range(field, v, 0, U16_MAX); }

    public static long u32(String field, long v) { return range(field, v, 0, U32_MAX); }
}
