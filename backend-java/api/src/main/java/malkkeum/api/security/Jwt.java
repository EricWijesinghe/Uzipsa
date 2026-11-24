package malkkeum.api.security;

import java.util.List;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * HS256 JWTs exactly as jsonwebtoken 11.1 builds and checks them for auth.rs: header
 * {@code {"typ":"JWT","alg":"HS256","kid":…}}, URL-safe base64 without padding (strict), the key picked by {@code kid},
 * only HS256 accepted, then the claims checks of {@code Validation} (required exp/iss/aud/sub, exp with leeway, iss and
 * aud equal to the one expected value). Typed claim decoding is the caller's (as serde's is in Rust).
 */
public final class Jwt {
    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final String ALG = "HS256";
    private static final String HMAC = "HmacSHA256";

    private Jwt() {}

    /** Header JSON as jsonwebtoken serialises {@code Header { kid, ..Default }}. */
    static String header(String kid) { return "{\"typ\":\"JWT\",\"alg\":\"" + ALG + "\",\"kid\":" + jsonString(kid) + "}"; }

    public static String sign(byte[] secret, String kid, String claimsJson) {
        String message = Codec.b64url(Codec.utf8(header(kid))) + "." + Codec.b64url(Codec.utf8(claimsJson));
        return message + "." + Codec.b64url(Codec.hmac(HMAC, secret, Codec.utf8(message)));
    }

    /** JSON string literal for ASCII-safe values (kids, uuids, fixed claim strings). */
    static String jsonString(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }

    /**
     * The verified claims object, or empty. {@code keys} are tried by {@code kid} (missing or unknown kid fails);
     * {@code now} is unix seconds; {@code leeway} applies to exp only (nbf is not checked, as in Rust).
     */
    public static Optional<JsonNode> verify(List<byte[]> keys, String token, String iss, String aud, long now, long leeway) {
        int sigDot = token.lastIndexOf('.');
        if (sigDot < 0) return Optional.empty();
        String message = token.substring(0, sigDot);
        int payloadDot = message.lastIndexOf('.');
        if (payloadDot < 0) return Optional.empty();
        Optional<JsonNode> header = json(message.substring(0, payloadDot));
        if (header.isEmpty() || !header.get().isObject()) return Optional.empty();
        JsonNode h = header.get();
        JsonNode alg = h.get("alg");
        JsonNode kid = h.get("kid");
        JsonNode typ = h.get("typ");
        if (alg == null || !alg.isString() || !ALG.equals(alg.stringValue())) return Optional.empty();
        if (typ != null && !typ.isNull() && !typ.isString()) return Optional.empty();
        if (kid == null || !kid.isString()) return Optional.empty();
        byte[] key = keys.stream().filter(k -> Auth.keyId(k).equals(kid.stringValue())).findFirst().orElse(null);
        if (key == null) return Optional.empty();
        Optional<byte[]> sig = Codec.unb64url(token.substring(sigDot + 1));
        if (sig.isEmpty() || !Codec.ctEq(sig.get(), Codec.hmac(HMAC, key, Codec.utf8(message)))) return Optional.empty();
        Optional<JsonNode> claims = json(message.substring(payloadDot + 1));
        if (claims.isEmpty() || !claims.get().isObject()) return Optional.empty();
        JsonNode c = claims.get();
        // Validation: required spec claims present and well-formed, exp not past (with leeway), iss and aud as expected.
        JsonNode exp = c.get("exp");
        if (exp == null || !exp.isIntegralNumber() || !exp.canConvertToLong() || exp.longValue() < 0) return Optional.empty();
        if (exp.longValue() < now - leeway) return Optional.empty();
        if (!isString(c, "sub") || !stringIs(c, "iss", iss) || !stringIs(c, "aud", aud)) return Optional.empty();
        return claims;
    }

    private static boolean isString(JsonNode c, String field) {
        JsonNode v = c.get(field);
        return v != null && v.isString();
    }

    private static boolean stringIs(JsonNode c, String field, String expected) { return isString(c, field) && expected.equals(c.get(field).stringValue()); }

    private static Optional<JsonNode> json(String b64url) {
        Optional<byte[]> raw = Codec.unb64url(b64url);
        if (raw.isEmpty()) return Optional.empty();
        try {
            return Optional.of(STRICT.readTree(raw.get()));
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }
}
