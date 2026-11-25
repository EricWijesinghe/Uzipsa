package malkkeum.api.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * axum's {@code Query<T>} (serde_urlencoded): pairs split on `&`, `+` is a space, percent-decoding with lossy UTF-8,
 * unknown keys ignored, a known key given twice is an error. Every failure is a bare 400 (framework envelope).
 */
public final class Query {
    private final List<String[]> pairs;

    private Query(List<String[]> pairs) { this.pairs = pairs; }

    public static Query parse(String raw) {
        List<String[]> out = new ArrayList<>();
        if (raw != null) {
            for (String piece : raw.split("&")) {
                if (piece.isEmpty()) continue;
                int eq = piece.indexOf('=');
                String k = eq < 0 ? piece : piece.substring(0, eq);
                String v = eq < 0 ? "" : piece.substring(eq + 1);
                out.add(new String[] {decode(k), decode(v)});
            }
        }
        return new Query(out);
    }

    /** form_urlencoded: `+` → space, `%XX` decoded (an invalid escape stays as typed), bytes read as lossy UTF-8. */
    static String decode(String s) {
        byte[] in = s.getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(in.length);
        for (int i = 0; i < in.length; i++) {
            byte b = in[i];
            if (b == '+') {
                out.write(' ');
            } else if (b == '%' && i + 2 < in.length && hex(in[i + 1]) >= 0 && hex(in[i + 2]) >= 0) {
                out.write(hex(in[i + 1]) * 16 + hex(in[i + 2]));
                i += 2;
            } else {
                out.write(b);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8); // malformed bytes become U+FFFD, as String::from_utf8_lossy
    }

    private static int hex(byte b) { return Character.digit((char) b, 16); }

    /** An optional field: absent → empty, once → its value, twice → 400 (serde duplicate field). */
    public Optional<String> opt(String key) {
        String found = null;
        for (String[] p : pairs) {
            if (!p[0].equals(key)) continue;
            if (found != null) throw bad();
            found = p[1];
        }
        return Optional.ofNullable(found);
    }

    /** A required field: missing is 400. */
    public String req(String key) { return opt(key).orElseThrow(Query::bad); }

    /** `Option<bool>`: only `true` / `false` (Rust bool::from_str). */
    public Optional<Boolean> optBool(String key) {
        return opt(key).map(v -> switch (v) {
            case "true" -> true;
            case "false" -> false;
            default -> throw bad();
        });
    }

    /** `Option<i64>`: Rust i64::from_str (optional sign, digits only). */
    public Optional<Long> optI64(String key) {
        return opt(key).map(v -> {
            String digits = v.startsWith("+") || v.startsWith("-") ? v.substring(1) : v;
            if (digits.isEmpty() || !digits.chars().allMatch(c -> c >= '0' && c <= '9')) throw bad();
            try {
                return Long.parseLong(v);
            } catch (NumberFormatException e) {
                throw bad(); // overflow
            }
        });
    }

    public static ResponseStatusException bad() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }
}
