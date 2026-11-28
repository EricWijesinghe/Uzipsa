package malkkeum.api.core;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON the way serde_json (without preserve_order / arbitrary_precision) reads and writes it: object keys sorted,
 * compact, lowercase \\u00xx escapes, floats as serde_json 1.0.154 prints them. Values are plain Java: Map, List, String, Boolean, null,
 * Long/BigInteger for integers, Double for everything else.
 */
public final class SerdeJson {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final BigInteger U64_MAX = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
    private static final int RYU_MAX_INT_DIGITS = 16;
    private static final int RYU_MIN_EXP = -5;

    private SerdeJson() {}

    /**
     * Parses JSON text; numbers become Long, BigInteger (u64 range) or Double, as serde_json::Value does. Floats are read
     * the way serde_json reads them without its float_roundtrip feature ({@link #serdeFloat}), which is not always the
     * nearest double: Rust's sign_json re-reads every JSON response this way, so a value can move by one ulp.
     */
    public static Object parse(String text) {
        try (JsonParser p = MAPPER.createParser(text)) {
            JsonToken t = p.nextToken();
            if (t == null) throw new IllegalArgumentException("end of input while parsing a value");
            Object v = read(p, t);
            if (p.nextToken() != null) throw new IllegalArgumentException("trailing characters");
            return v;
        } catch (JacksonException ex) {
            throw new IllegalArgumentException(ex.getOriginalMessage(), ex);
        }
    }

    private static Object read(JsonParser p, JsonToken t) {
        switch (t) {
            case START_OBJECT -> {
                Map<String, Object> out = new TreeMap<>();
                for (JsonToken k = p.nextToken(); k != JsonToken.END_OBJECT; k = p.nextToken()) {
                    String name = p.currentName();
                    out.put(name, read(p, p.nextToken())); // a repeated key keeps the last value, as serde_json's Value does
                }
                return out;
            }
            case START_ARRAY -> {
                List<Object> out = new ArrayList<>();
                for (JsonToken e = p.nextToken(); e != JsonToken.END_ARRAY; e = p.nextToken()) out.add(read(p, e));
                return Collections.unmodifiableList(out);
            }
            case VALUE_STRING -> { return p.getString(); }
            case VALUE_NUMBER_INT -> {
                if (p.getNumberType() != JsonParser.NumberType.BIG_INTEGER) return p.getLongValue();
                BigInteger b = p.getBigIntegerValue();
                return b.signum() >= 0 && b.compareTo(U64_MAX) <= 0 ? b : serdeFloat(p.getString());
            }
            case VALUE_NUMBER_FLOAT -> { return serdeFloat(p.getString()); }
            case VALUE_TRUE -> { return Boolean.TRUE; }
            case VALUE_FALSE -> { return Boolean.FALSE; }
            case VALUE_NULL -> { return null; }
            default -> throw new IllegalArgumentException("unexpected token " + t);
        }
    }

    /** serde_json's f64 POW10 table: 1e0 ..= 1e308, each the nearest double. */
    private static final double[] POW10 = java.util.stream.IntStream.rangeClosed(0, 308).mapToDouble(i -> Double.parseDouble("1e" + i)).toArray();
    private static final long U64_MAX_DIV_10 = Long.divideUnsigned(-1L, 10);
    private static final long U64_MAX_MOD_10 = Long.remainderUnsigned(-1L, 10);

    /**
     * serde_json 1.0.154 de.rs without float_roundtrip: digits accumulate in a u64 while they fit (integer digits past
     * that raise the exponent, fraction digits past that are dropped), then {@code significand as f64} is multiplied or
     * divided by one POW10 entry (f64_from_parts). An exponent past i32 is 0 for a zero significand or a negative
     * exponent; anything that would be infinite is an error (serde: number out of range), as is malformed text.
     */
    static double serdeFloat(String s) {
        int i = 0;
        int n = s.length();
        boolean negative = i < n && s.charAt(i) == '-';
        if (negative) i++;
        long sig = 0;
        int exp = 0;
        if (i >= n || !digit(s.charAt(i))) throw new IllegalArgumentException("invalid number");
        if (s.charAt(i) == '0') {
            i++;
        } else {
            for (; i < n && digit(s.charAt(i)); i++) {
                int d = s.charAt(i) - '0';
                if (overflows(sig, d)) { // parse_long_integer: every further integer digit raises the exponent
                    for (; i < n && digit(s.charAt(i)); i++) exp++;
                    break;
                }
                sig = sig * 10 + d;
            }
        }
        if (i < n && s.charAt(i) == '.') {
            i++;
            int start = i;
            for (; i < n && digit(s.charAt(i)); i++) {
                int d = s.charAt(i) - '0';
                if (overflows(sig, d)) { // parse_decimal_overflow: the rest of the fraction is ignored
                    while (i < n && digit(s.charAt(i))) i++;
                    break;
                }
                sig = sig * 10 + d;
                exp--;
            }
            if (i == start) throw new IllegalArgumentException("invalid number");
        }
        if (i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
            i++;
            boolean positiveExp = true;
            if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) positiveExp = s.charAt(i++) == '+';
            if (i >= n || !digit(s.charAt(i))) throw new IllegalArgumentException("invalid number");
            int e = 0;
            for (; i < n && digit(s.charAt(i)); i++) {
                int d = s.charAt(i) - '0';
                if (e > Integer.MAX_VALUE / 10 || (e == Integer.MAX_VALUE / 10 && d > Integer.MAX_VALUE % 10)) { // parse_exponent_overflow
                    if (sig != 0 && positiveExp) throw new IllegalArgumentException("number out of range");
                    return negative ? -0.0 : 0.0;
                }
                e = e * 10 + d;
            }
            long sum = positiveExp ? (long) exp + e : (long) exp - e; // saturating i32 add / sub
            exp = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, sum));
        }
        if (i != n) throw new IllegalArgumentException("invalid number");
        double f = sig >= 0 ? (double) sig : ((double) ((sig >>> 1) | (sig & 1))) * 2.0; // u64 as f64, nearest even
        while (true) {
            int a = Math.abs(exp); // i32::wrapping_abs: MIN_VALUE stays negative and is no table index
            if (a >= 0 && a < POW10.length) {
                if (exp >= 0) {
                    f *= POW10[a];
                    if (Double.isInfinite(f)) throw new IllegalArgumentException("number out of range");
                } else {
                    f /= POW10[a];
                }
                break;
            }
            if (f == 0.0) break;
            if (exp >= 0) throw new IllegalArgumentException("number out of range");
            f /= 1e308;
            exp += 308;
        }
        return negative ? -f : f;
    }

    private static boolean digit(char c) { return c >= '0' && c <= '9'; }

    /** serde's overflow!(sig * 10 + d, u64::MAX). */
    private static boolean overflows(long sig, int d) {
        int c = Long.compareUnsigned(sig, U64_MAX_DIV_10);
        return c > 0 || (c == 0 && d > U64_MAX_MOD_10);
    }

    public static String write(Object v) {
        StringBuilder sb = new StringBuilder();
        write(sb, v);
        return sb.toString();
    }

    public static byte[] bytes(Object v) { return write(v).getBytes(StandardCharsets.UTF_8); }

    private static void write(StringBuilder sb, Object v) {
        switch (v) {
            case null -> sb.append("null");
            case Struct st -> {
                // A derived struct: declaration order.
                sb.append('{');
                boolean first = true;
                for (Map.Entry<String, Object> e : st.entrySet()) {
                    if (!first) sb.append(',');
                    first = false;
                    string(sb, e.getKey());
                    sb.append(':');
                    write(sb, e.getValue());
                }
                sb.append('}');
            }
            case Map<?, ?> m -> {
                // serde_json's Map is a BTreeMap: keys come out in byte order (same as UTF-16 order below U+10000).
                Map<String, Object> sorted = new TreeMap<>();
                m.forEach((k, x) -> sorted.put((String) k, x));
                sb.append('{');
                boolean first = true;
                for (Map.Entry<String, Object> e : sorted.entrySet()) {
                    if (!first) sb.append(',');
                    first = false;
                    string(sb, e.getKey());
                    sb.append(':');
                    write(sb, e.getValue());
                }
                sb.append('}');
            }
            case List<?> l -> {
                sb.append('[');
                for (int i = 0; i < l.size(); i++) {
                    if (i > 0) sb.append(',');
                    write(sb, l.get(i));
                }
                sb.append(']');
            }
            case String s -> string(sb, s);
            case Boolean b -> sb.append(b);
            case Long n -> sb.append(n);
            case Integer n -> sb.append(n);
            case BigInteger n -> sb.append(n);
            case Double d -> sb.append(ryu(d));
            default -> throw new IllegalArgumentException("not a JSON value: " + v.getClass());
        }
    }

    private static void string(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }

    /** serde_json 1.0.154 float text (shortest round-trip digits); non-finite values serialise as null. */
    static String ryu(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return "null";
        if (d == 0) return (1 / d < 0) ? "-0.0" : "0.0";
        BigDecimal bd = new BigDecimal(Double.toString(Math.abs(d))).stripTrailingZeros();
        String digits = bd.unscaledValue().toString();
        int k = digits.length();
        int kk = k - bd.scale(); // value = 0.digits * 10^kk
        StringBuilder sb = new StringBuilder(d < 0 ? "-" : "");
        if (k <= kk && kk <= RYU_MAX_INT_DIGITS) {
            sb.append(digits).append("0".repeat(kk - k)).append(".0");
        } else if (0 < kk && kk <= RYU_MAX_INT_DIGITS) {
            sb.append(digits, 0, kk).append('.').append(digits, kk, k);
        } else if (RYU_MIN_EXP < kk && kk <= 0) {
            sb.append("0.").append("0".repeat(-kk)).append(digits);
        } else {
            sb.append(digits, 0, 1);
            if (k > 1) sb.append('.').append(digits, 1, k);
            sb.append(kk - 1 > 0 ? "e+" : "e").append(kk - 1); // serde_json 1.0.154 writes 1e+21 and 1e-7
        }
        return sb.toString();
    }
}
