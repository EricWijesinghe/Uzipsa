package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** rust: providers/social.rs and providers/apple.rs tests, plus the RS256 and ES256 paths with keys made here. */
class SocialTest {
    private static final long NOW = 1_800_000_000L;
    private static final List<String> IDS = List.of("com.example.app", "com.example.web");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void validClaimsPassAndWrongIssuerAudienceOrExpiryFail() {
        assertTrue(Social.idClaimsOk(true, "com.example.web", IDS, NOW + 60, NOW));
        assertFalse(Social.idClaimsOk(false, "com.example.app", IDS, NOW + 60, NOW));
        assertFalse(Social.idClaimsOk(true, "com.evil.app", IDS, NOW + 60, NOW));
        assertFalse(Social.idClaimsOk(true, "com.example.app", IDS, NOW, NOW));
        assertFalse(Social.idClaimsOk(true, "com.example.app", List.of(), NOW + 60, NOW));
    }

    @Test
    void nonceMustMatchWhenTheTokenCarriesOne() {
        String raw = "rawnonce123";
        String hashed = Auth.sha256Hex(Codec.utf8(raw));
        assertTrue(Social.nonceOk(hashed, raw), "sha256 of the raw nonce");
        assertTrue(Social.nonceOk(raw, raw), "unhashed nonce sent to the provider");
        assertFalse(Social.nonceOk(hashed, "other"), "a different nonce is a replay");
        assertFalse(Social.nonceOk(hashed, null), "token has a nonce but the app sent none");
        assertTrue(Social.nonceOk(null, null));
        assertTrue(Social.nonceOk(null, raw));
    }

    @Test
    void keyCacheTimings() {
        assertTrue(Social.useCache(Duration.ofSeconds(60), true));
        assertFalse(Social.useCache(Social.KEYS_TTL, true), "stale known key set refetches");
        assertTrue(Social.useCache(Duration.ofSeconds(60), false), "unknown kid inside the wait does not refetch");
        assertFalse(Social.useCache(Social.UNKNOWN_KID_REFETCH, false), "unknown kid after the wait refetches (rotation)");
        assertTrue(Social.mayRefetch(null));
        assertFalse(Social.mayRefetch(Duration.ofSeconds(1)));
        assertTrue(Social.mayRefetch(Social.UNKNOWN_KID_REFETCH));
    }

    @Test
    void providerIdsNaverCodesAndReplies() throws Exception {
        assertEquals("42", Social.jsonText(JSON.readTree("42")));
        assertEquals("abc", Social.jsonText(JSON.readTree("\"abc\"")));
        assertEquals("", Social.jsonText(JSON.readTree("null")));
        assertArrayEquals(new String[] {"abc", "xyz"}, Social.splitNaverCode("abc:xyz"));
        for (String bad : new String[] {"abc", ":xyz", "abc:", "abc:x:y", "a".repeat(513) + ":xyz"}) assertNull(Social.splitNaverCode(bad), bad);
        assertEquals("t0k", Social.naverAccessToken(JSON.readTree("{\"access_token\":\"t0k\",\"token_type\":\"bearer\",\"expires_in\":\"3600\"}")));
        assertThrows(ApiError.class, () -> Social.naverAccessToken(JSON.readTree("{\"error\":\"invalid_request\"}")));
        assertThrows(ApiError.class, () -> Social.naverAccessToken(JSON.readTree("{\"access_token\":\"\"}")));
        Social.SocialUser u = Social.naverProfile(JSON.readTree("{\"resultcode\":\"00\",\"response\":{\"id\":\"12345\",\"email\":\"a@example.com\"}}"));
        assertEquals("12345", u.providerUserId());
        assertEquals("a@example.com", u.email());
        assertThrows(ApiError.class, () -> Social.naverProfile(JSON.readTree("{\"response\":{}}")));
        assertEquals("grant_type=authorization_code&client_secret=a+b%2Bc%26d%3D%7E", Social.formBody("grant_type", "authorization_code", "client_secret", "a b+c&d=~"));
    }

    private static String b64(String s) { return Codec.b64url(s.getBytes(StandardCharsets.UTF_8)); }

    private static String rs256(KeyPair kp, String header, String claims) throws Exception {
        String msg = b64(header) + "." + b64(claims);
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(kp.getPrivate());
        s.update(msg.getBytes(StandardCharsets.US_ASCII));
        return msg + "." + Codec.b64url(s.sign());
    }

    private static Social.Jwk jwk(KeyPair kp, String kid) {
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();
        return new Social.Jwk(kid, Codec.b64url(unsigned(pub.getModulus())), Codec.b64url(unsigned(pub.getPublicExponent())));
    }

    private static byte[] unsigned(BigInteger v) {
        byte[] b = v.toByteArray();
        return b[0] == 0 ? java.util.Arrays.copyOfRange(b, 1, b.length) : b;
    }

    private static KeyPair rsa() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    private static String claims(Object events, long iat) {
        String ev = events instanceof String s ? JSON.writeValueAsString(s) : JSON.writeValueAsString(events);
        return "{\"iss\":\"https://appleid.apple.com\",\"aud\":\"com.example.app\",\"iat\":" + iat + ",\"jti\":\"j-1\",\"events\":" + ev + "}";
    }

    @Test
    void appleNotificationsDecodeWithStringOrObjectEventsAndForgeriesFail() throws Exception {
        KeyPair kp = rsa();
        KeyPair other = rsa();
        Social.Jwk key = jwk(kp, "k1");
        String h = "{\"alg\":\"RS256\",\"kid\":\"k1\"}";
        java.util.Map<String, Object> event = java.util.Map.of("type", "account-deleted", "sub", "001.abc");
        Apple.Notification n = Apple.decodeNotification(rs256(kp, h, claims(event, NOW)), key, IDS, NOW);
        assertEquals(new Apple.Notification("j-1", "account-delete", "001.abc"), n);
        String asText = JSON.writeValueAsString(java.util.Map.of("type", "consent-revoked", "sub", "001.abc"));
        assertEquals("consent-revoked", Apple.decodeNotification(rs256(kp, h, claims(asText, NOW)), key, IDS, NOW).kind());
        assertEquals("k1", Social.headerKid(rs256(kp, h, claims(event, NOW))));
        for (String bad : new String[] {
            rs256(other, h, claims(event, NOW)),                                                   // signed by another key
            rs256(kp, "{\"alg\":\"RS384\",\"kid\":\"k1\"}", claims(event, NOW)),                  // algorithm swap
            rs256(kp, h, claims(event, NOW + Apple.MAX_SKEW + 1)),                                   // from the future
            rs256(kp, h, claims(event, NOW - Apple.MAX_AGE - 1)),                                    // too old
            rs256(kp, h, claims(event, NOW).replace("com.example.app", "com.evil")),                // foreign app
            rs256(kp, h, claims(event, NOW).replace("https://appleid.apple.com", "https://evil")),  // wrong issuer
            rs256(kp, h, claims(event, NOW).replace("\"j-1\"", "\"\"")),                             // no id
            rs256(kp, h, claims(java.util.Map.of("type", "account-delete"), NOW)),                   // no user
            rs256(kp, h, claims(event, NOW).replace("}", ",\"exp\":" + NOW + "}")),                  // expired
        }) {
            assertEquals(401, assertThrows(ApiError.class, () -> Apple.decodeNotification(bad, key, IDS, NOW)).status());
        }
        String good = rs256(kp, h, claims(event, NOW));
        String tampered = good.substring(0, good.indexOf('.') + 1) + b64(claims(event, NOW).replace("001.abc", "001.xyz")) + good.substring(good.lastIndexOf('.'));
        assertThrows(ApiError.class, () -> Apple.decodeNotification(tampered, key, IDS, NOW));
    }

    @Test
    void idTokensVerifyAgainstTheProviderKey() throws Exception {
        KeyPair kp = rsa();
        String token = rs256(kp, "{\"alg\":\"RS256\",\"kid\":\"g1\"}", "{\"iss\":\"accounts.google.com\",\"aud\":\"x\",\"sub\":\"s\",\"exp\":1,\"nonce\":null}");
        assertEquals("s", Social.verifyRs256(token, jwk(kp, "g1")).get("sub").stringValue());
        assertThrows(ApiError.class, () -> Social.verifyRs256(token, jwk(rsa(), "g1")));
        assertThrows(ApiError.class, () -> Social.headerKid(rs256(kp, "{\"alg\":\"RS256\"}", "{}")), "no kid");
    }

    @Test
    void clientSecretNamesTeamKeyAndAppAndVerifiesWithItsPublicKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        String pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(kp.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        String secret = Apple.clientSecret(new Config.AppleSignIn("TEAM123456", "KEY1234567", pem), "com.example.app", NOW);
        assertNotNull(secret);
        String[] parts = secret.split("\\.");
        assertEquals("{\"typ\":\"JWT\",\"alg\":\"ES256\",\"kid\":\"KEY1234567\"}", new String(Codec.unb64url(parts[0]).orElseThrow(), StandardCharsets.UTF_8));
        assertEquals("{\"iss\":\"TEAM123456\",\"iat\":" + NOW + ",\"exp\":" + (NOW + Apple.CLIENT_SECRET_TTL)
                + ",\"aud\":\"https://appleid.apple.com\",\"sub\":\"com.example.app\"}", new String(Codec.unb64url(parts[1]).orElseThrow(), StandardCharsets.UTF_8));
        Signature v = Signature.getInstance("SHA256withECDSAinP1363Format");
        v.initVerify(kp.getPublic());
        v.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(v.verify(Codec.unb64url(parts[2]).orElseThrow()));
        assertEquals(64, Codec.unb64url(parts[2]).orElseThrow().length, "JOSE r||s, not DER");
        assertNull(Apple.clientSecret(new Config.AppleSignIn("TEAM123456", "KEY1234567", "not a key"), "com.example.app", NOW));
        assertEquals("001.abc", Apple.idTokenSub("x." + b64("{\"sub\":\"001.abc\"}") + ".y"));
        assertNull(Apple.idTokenSub("x." + b64("{\"sub\":5}") + ".y"));
    }

    @Test
    void solapiSignatureMatchesHmacSha256KnownVector() {
        // RFC 4231 test case 2, split as date + salt to pin the concatenation order Solapi requires: HMAC(secret, date || salt).
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", Sms.signature("Jefe", "what do ya want ", "for nothing?"));
        assertEquals("HMAC-SHA256 apiKey=K, date=D, salt=S, signature=" + Sms.signature("X", "D", "S"), Sms.authHeader("K", "X", "D", "S"));
    }
}
