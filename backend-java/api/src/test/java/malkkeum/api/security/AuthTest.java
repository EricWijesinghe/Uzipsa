package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** rust: auth.rs tests and known_answers, plus Rust-made tokens and verdicts in vectors/jwt.json and vectors/auth.json. */
class AuthTest {
    private static final JsonNode JWT = Vectors.load("jwt");
    private static final JsonNode AUTH = Vectors.load("auth");
    private static final byte[] OLD = Codec.utf8("old-key-old-key-old-key-old-key-00");
    private static final byte[] NEW = Codec.utf8("new-key-new-key-new-key-new-key-11");
    /** Any time before the vectors' far-future exp (2100-01-01). */
    private static final long NOW = 1_800_000_000L;

    private static JsonNode payload(String token) {
        return JsonMapper.builder().build().readTree(Codec.unb64url(token.split("\\.")[1]).orElseThrow());
    }

    @Test
    void keyIdsMatchRust() {
        for (JsonNode v : Vectors.list(JWT.get("kids"))) assertEquals(Vectors.str(v, "kid"), Auth.keyId(Vectors.hex(v.get("secret"))));
        assertEquals("18dcebebb5c227ba", Auth.keyId(Codec.utf8("jwt-secret-for-tests-0000000000000000")));
    }

    @Test
    void issuedTokensAreByteForByteRusts() {
        for (JsonNode v : Vectors.list(JWT.get("issued"))) {
            String token = Vectors.str(v, "token");
            JsonNode p = payload(token);
            byte[] secret = Vectors.hex(v.get("secret"));
            UUID sub = UUID.fromString(p.get("sub").stringValue());
            long iat = p.get("iat").longValue();
            if (Vectors.str(v, "kind").equals("stepup")) {
                int ep = v.get("ep").intValue();
                UUID jti = UUID.fromString(p.get("jti").stringValue());
                assertEquals(token, Auth.issueStepupAt(secret, sub, ep, iat, jti));
                assertEquals(new Auth.StepUp(sub, ep, jti), Auth.verifyStepupAt(List.of(secret), token, iat));
                assertThrows(ApiError.class, () -> Auth.decodeClaims(List.of(secret), token, iat), "a step-up token is not an access token");
            } else {
                Auth.Role role = Auth.Role.parse(Vectors.str(v, "role")).orElseThrow();
                int ep = v.get("ep").intValue();
                assertEquals(token, Auth.issueAccessAt(secret, sub, role, ep, iat));
                assertEquals(new Auth.CallerEpoch(new Auth.Caller(sub, role), ep), Auth.decodeClaims(List.of(secret), token, iat));
            }
        }
    }

    @Test
    void accessVerdictsMatchRust() {
        for (JsonNode v : Vectors.list(JWT.get("access"))) {
            String name = Vectors.str(v, "name");
            JsonNode want = v.get("result");
            List<byte[]> keys = Vectors.keys(v.get("keys"));
            String token = Vectors.str(v, "token");
            if (want.isNull()) {
                ApiError e = assertThrows(ApiError.class, () -> Auth.decodeClaims(keys, token, NOW), name);
                assertEquals(401, e.status());
            } else {
                Auth.CallerEpoch got = Auth.decodeClaims(keys, token, NOW);
                assertEquals(Vectors.str(want, "sub"), got.caller().id().toString(), name);
                assertEquals(Vectors.str(want, "role"), got.caller().role().asStr(), name);
                assertEquals(want.get("ep").intValue(), got.epoch(), name);
            }
        }
    }

    @Test
    void stepUpVerdictsMatchRust() {
        for (JsonNode v : Vectors.list(JWT.get("stepup"))) {
            List<byte[]> keys = Vectors.keys(v.get("keys"));
            String token = Vectors.str(v, "token");
            JsonNode want = v.get("result");
            // Tokens the generator issued live five minutes from generation time: check those at their own iat.
            long now = Vectors.str(v, "name").startsWith("issued") ? payload(token).get("iat").longValue() : NOW;
            Auth.StepUp got;
            try {
                got = Auth.verifyStepupAt(keys, token, now);
            } catch (ApiError e) {
                assertEquals(401, e.status());
                got = null;
            }
            Auth.StepUp expected = want.isNull() ? null : new Auth.StepUp(UUID.fromString(Vectors.str(want, "sub")), want.get("ep").intValue(),
                    UUID.fromString(Vectors.str(want, "jti")));
            assertEquals(expected, got, Vectors.str(v, "name"));
        }
    }

    @Test
    void rotationAndClockSkew() {
        UUID id = UUID.randomUUID();
        String tOld = Auth.issueAccessAt(OLD, id, Auth.Role.CUSTOMER, 0, NOW);
        assertEquals(id, Auth.decodeClaims(List.of(NEW, OLD), tOld, NOW).caller().id(), "previous key still verifies during rotation");
        assertThrows(ApiError.class, () -> Auth.decodeClaims(List.of(NEW), tOld, NOW), "retired key is refused once dropped");
        String t = Auth.issueAccessAt(NEW, id, Auth.Role.PRO, 0, NOW);
        long exp = NOW + Auth.ACCESS_TTL_MIN * 60;
        assertEquals(Auth.Role.PRO, Auth.decodeClaims(List.of(NEW), t, exp + Auth.CLOCK_SKEW_SECS).caller().role(), "expired within clock skew");
        assertThrows(ApiError.class, () -> Auth.decodeClaims(List.of(NEW), t, exp + Auth.CLOCK_SKEW_SECS + 1), "expired beyond skew");
        UUID jti = UUID.randomUUID();
        String step = Auth.issueStepupAt(NEW, id, 3, NOW, jti);
        assertThrows(ApiError.class, () -> Auth.decodeClaims(List.of(NEW), step, NOW), "a step-up token is not an access token");
        assertThrows(ApiError.class, () -> Auth.verifyStepupAt(List.of(NEW), t, NOW), "an access token is not a step-up token");
        long stepExp = NOW + Auth.STEPUP_TTL_MIN * 60;
        assertEquals(new Auth.StepUp(id, 3, jti), Auth.verifyStepupAt(List.of(NEW), step, stepExp + Auth.CLOCK_SKEW_SECS), "within skew");
        assertThrows(ApiError.class, () -> Auth.verifyStepupAt(List.of(NEW), step, stepExp + Auth.CLOCK_SKEW_SECS + 1), "five minutes, never renewed");
        assertEquals(new Auth.StepUp(id, 3, jti), Auth.verifyStepupAt(List.of(NEW, OLD), Auth.issueStepupAt(OLD, id, 3, NOW, jti), NOW), "previous key during rotation");
        assertNotEquals(Auth.verifyStepup(List.of(NEW), Auth.issueStepup(NEW, id, 3)).jti(), Auth.verifyStepup(List.of(NEW), Auth.issueStepup(NEW, id, 3)).jti(),
                "every step-up token has its own id");
        assertTrue(Auth.verifyAccess(List.of(NEW), Auth.issueAccess(NEW, id, Auth.Role.MEMBER)).role() == Auth.Role.MEMBER);
    }

    @Test
    void uuidFormsAreThoseUuidCrateParses() {
        UUID u = UUID.fromString("0190f3a2-7b1c-7cde-8f00-112233445566");
        assertEquals(Optional.of(u), Auth.parseUuid("0190F3A2-7B1C-7CDE-8F00-112233445566"));
        assertEquals(Optional.of(u), Auth.parseUuid("0190f3a27b1c7cde8f00112233445566"));
        assertEquals(Optional.of(u), Auth.parseUuid("{0190f3a2-7b1c-7cde-8f00-112233445566}"));
        assertEquals(Optional.of(u), Auth.parseUuid("urn:uuid:0190f3a2-7b1c-7cde-8f00-112233445566"));
        assertEquals(Optional.empty(), Auth.parseUuid("{0190f3a27b1c7cde8f00112233445566}"));
        assertEquals(Optional.empty(), Auth.parseUuid("0190f3a2-7b1c-7cde-8f00-11223344556"));
        assertEquals(Optional.empty(), Auth.parseUuid("0190f3a2+7b1c-7cde-8f00-112233445566"));
    }

    @Test
    void hashesOtpPhoneAndNamesMatchRust() {
        for (JsonNode v : Vectors.list(AUTH.get("sha256"))) assertEquals(Vectors.str(v, "hex"), Auth.sha256Hex(Codec.utf8(Vectors.str(v, "input"))));
        for (JsonNode v : Vectors.list(AUTH.get("refresh"))) assertEquals(Vectors.str(v, "hash"), Auth.sha256Hex(Codec.utf8(Vectors.str(v, "token"))));
        for (JsonNode v : Vectors.list(AUTH.get("otp_hash"))) {
            assertEquals(Vectors.str(v, "hash"), Auth.otpHash(Vectors.hex(v.get("key")), Vectors.str(v, "phone"), Vectors.str(v, "code")));
        }
        for (JsonNode v : Vectors.list(AUTH.get("phones"))) assertEquals(Vectors.opt(v.get("result")), Auth.normalizePhone(Vectors.str(v, "input")), Vectors.str(v, "input"));
        for (JsonNode v : Vectors.list(AUTH.get("mask_name"))) assertEquals(Vectors.str(v, "result"), Auth.maskName(Vectors.str(v, "input")));
        assertEquals("3d092643b3afc76d0fe5f9c0cb5365ec133d36a1f4372371e9ca90b2ef397b5d", Auth.otpHash(Codec.utf8("p".repeat(32)), "01012345678", "123456"));
    }

    @Test
    void freshTokensAndCodesHaveRustsShape() {
        Auth.OpaqueToken t = Auth.newRefreshToken();
        assertTrue(t.token().matches("[0-9a-f]{64}"));
        assertEquals(Auth.sha256Hex(Codec.utf8(t.token())), t.hash());
        assertNotEquals(t.token(), Auth.newRefreshToken().token());
        assertTrue(Auth.otpCode().matches("[0-9]{6}"));
        assertEquals(Optional.empty(), Auth.bearer("Basic abc"));
        assertEquals(Optional.of("abc"), Auth.bearer("Bearer abc"));
        assertTrue(Auth.Role.STAFF_CONSULTANT.isStaff() && !Auth.Role.MEMBER.isStaff());
    }
}
