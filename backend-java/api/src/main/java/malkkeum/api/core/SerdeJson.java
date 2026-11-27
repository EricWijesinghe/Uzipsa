package malkkeum.api.core;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.JacksonException;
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

    /** Parses JSON text; numbers become Long, BigInteger (u64 range) or Double, as serde_json::Value does. */
    public static Object parse(String text) {
        try {
            return normalise(MAPPER.readValue(text, Object.class));
        } catch (JacksonException ex) {
            throw new IllegalArgumentException(ex.getOriginalMessage(), ex);
        }
    }

    private static Object normalise(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new TreeMap<>();
            m.forEach((k, x) -> out.put((String) k, normalise(x)));
            return out;
        }
        if (v instanceof List<?> l) return l.stream().map(SerdeJson::normalise).toList();
        if (v instanceof Integer i) return i.longValue();
        if (v instanceof BigInteger b) return b.signum() >= 0 && b.compareTo(U64_MAX) <= 0 ? b : b.doubleValue();
        if (v instanceof BigDecimal d) return d.doubleValue();
        if (v instanceof Float f) return f.doubleValue();
        return v;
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
