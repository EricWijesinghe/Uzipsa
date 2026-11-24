package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.OptionalLong;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** rust: totp.rs and owner.rs tests, plus vectors/totp.json and the owner-code part of vectors/auth.json. */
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

    @Test
    void ownerCodesMatchRust() {
        JsonNode auth = Vectors.load("auth");
        for (JsonNode v : Vectors.list(auth.get("owner_codes"))) assertEquals(Vectors.str(v, "hash"), Owner.codeHash(Vectors.str(v, "code")));
        for (JsonNode v : Vectors.list(auth.get("code_normalize"))) {
            assertEquals(Vectors.str(v, "normalized"), Owner.normalizeCode(Vectors.str(v, "input")));
            assertEquals(Vectors.str(v, "hash"), Owner.codeHash(Vectors.str(v, "input")));
        }
        for (JsonNode v : Vectors.list(auth.get("mask_phone"))) assertEquals(Vectors.str(v, "result"), Owner.maskPhone(Vectors.str(v, "input")));
        String code = Owner.newCode();
        assertTrue(code.matches("[A-Z2-7]{4}(-[A-Z2-7]{4}){3}"), code);
        assertEquals(Owner.codeHash(code.toLowerCase()), Owner.codeHash(code.replace('-', ' ')));
        assertNotEquals(Owner.newCode(), Owner.newCode());
    }

    @Test
    void ownerCodeHeaderMustBePresentAndNonEmpty() {
        assertEquals("totp_required", assertThrows(ApiError.class, () -> Owner.ownerCode(null)).code());
        assertEquals("totp_required", assertThrows(ApiError.class, () -> Owner.ownerCode("  ")).code());
        assertEquals("123456", Owner.ownerCode(" 123456 "));
        assertEquals("totp_required", assertThrows(ApiError.class, () -> Owner.ownerCode("12345é6")).code(), "not a visible-ASCII header");
    }
}
