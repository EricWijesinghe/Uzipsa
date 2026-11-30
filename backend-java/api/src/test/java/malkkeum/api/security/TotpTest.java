package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** RFC 6238 vectors and the cases recorded from the Rust totp.rs (vectors/totp.json), restored for staff sign-in factors (M1.2). */
class TotpTest {
    private static final JsonNode V = Vectors.load("totp");
    private static final byte[] SEED = Codec.utf8("12345678901234567890");

    @Test
    void rfc6238Vectors() {
        assertEquals(287082, Totp.codeAt(SEED, 1));
        assertEquals(81804, Totp.codeAt(SEED, 37037036));
        assertEquals(279037, Totp.codeAt(SEED, 2_000_000_000L / 30));
    }

    @Test
    void codesMatchRustForEveryCounterIncludingUnsigned64() {
        for (JsonNode v : Vectors.list(V.get("codes"))) {
            long counter = Long.parseUnsignedLong(Vectors.str(v, "counter"));
            assertEquals(v.get("code").intValue(), Totp.codeAt(Vectors.hex(v.get("secret")), counter), v.toString());
        }
    }

    @Test
    void verifyMatchesRust() {
        for (JsonNode v : Vectors.list(V.get("verify"))) {
            Optional<Long> last = v.get("last_step").isNull() ? Optional.empty() : Optional.of(v.get("last_step").longValue());
            OptionalLong want = v.get("result").isNull() ? OptionalLong.empty() : OptionalLong.of(v.get("result").longValue());
            assertEquals(want, Totp.verify(Vectors.hex(v.get("secret")), Vectors.str(v, "code"), v.get("now").longValue(), last), Vectors.str(v, "name"));
        }
        long step = Totp.verify(SEED, "287082", 59, Optional.empty()).orElseThrow();
        assertEquals(OptionalLong.empty(), Totp.verify(SEED, "287082", 59, Optional.of(step)), "replay refused");
    }

    @Test
    void base32AndUrisMatchRust() {
        for (JsonNode v : Vectors.list(V.get("base32"))) {
            assertEquals(Vectors.str(v, "base32"), Totp.encodeSecret(Vectors.hex(v.get("bytes"))));
            assertArrayEquals(Vectors.hex(v.get("bytes")), Totp.decodeSecret(Vectors.str(v, "base32")).orElseThrow());
        }
        for (JsonNode v : Vectors.list(V.get("decode"))) {
            assertEquals(Vectors.opt(v.get("result")), Totp.decodeSecret(Vectors.str(v, "input")).map(Codec::hex), Vectors.str(v, "input"));
        }
        for (JsonNode v : Vectors.list(V.get("otpauth"))) {
            assertEquals(Vectors.str(v, "uri"), Totp.otpauthUri(Vectors.str(v, "issuer"), Vectors.str(v, "account"), Vectors.hex(v.get("secret"))));
        }
        byte[] s = Totp.newSecret();
        assertArrayEquals(s, Totp.decodeSecret(Totp.encodeSecret(s)).orElseThrow());
        assertEquals(32, Totp.encodeSecret(s).length());
    }
}
