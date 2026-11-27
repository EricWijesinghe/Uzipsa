package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;

/** rust: providers/toss_jwe.rs tests, plus the iat format and the payload rules. */
class TossJweTest {
    static final String KEY_HEX = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    static byte[] key() { return TossJwe.keyBytes(KEY_HEX).orElseThrow(); }

    static String err(byte[] key, String jwe) {
        return assertThrows(TossJwe.JweError.class, () -> TossJwe.open(key, jwe)).getMessage();
    }

    @Test
    void securityKeyMustBe64HexChars() {
        assertEquals(0x01, key()[0]);
        assertTrue(TossJwe.keyBytes("abcd").isEmpty());
        assertTrue(TossJwe.keyBytes("zz".repeat(32)).isEmpty());
        assertTrue(TossJwe.keyBytes(" " + KEY_HEX.toUpperCase() + "\n").isPresent(), "trimmed, any hex case");
    }

    @Test
    void compactFormHasEmptyCekAndDocumentedHeaders() {
        String jwe = TossJwe.sealWith(key(), Codec.utf8("{\"a\":1}"), "2026-11-11T10:00:00+09:00", "n-1");
        String[] parts = jwe.split("\\.", -1);
        assertEquals(5, parts.length);
        assertEquals("", parts[1], "dir mode carries no encrypted key");
        String header = new String(Base64.getUrlDecoder().decode(parts[0]), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("{\"alg\":\"dir\",\"enc\":\"A256GCM\",\"iat\":\"2026-11-11T10:00:00+09:00\",\"nonce\":\"n-1\"}", header, "sorted keys, compact");
        assertEquals(TossJwe.IV_LEN, Base64.getUrlDecoder().decode(parts[2]).length);
        assertEquals(TossJwe.TAG_LEN, Base64.getUrlDecoder().decode(parts[4]).length);
    }

    @Test
    void roundTripsARequestBody() throws Exception {
        Map<String, Object> body = Json.obj("refPayoutId", "p-1", "amount", Json.obj("currency", "KRW", "value", 120_000L));
        assertEquals(SerdeJson.write(body), SerdeJson.write(TossJwe.open(key(), TossJwe.seal(key(), body))));
    }

    @Test
    void sealCarriesUtcIatAndA32HexNonce() {
        String header = new String(Base64.getUrlDecoder().decode(TossJwe.seal(key(), List.of()).split("\\.")[0]), java.nio.charset.StandardCharsets.UTF_8);
        Object h = SerdeJson.parse(header);
        assertTrue(((String) Json.at(h, "iat")).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\+00:00"), header);
        assertTrue(((String) Json.at(h, "nonce")).matches("[0-9a-f]{32}"), header);
    }

    @Test
    void wrongKeyOrTamperedTextIsRefused() {
        String jwe = TossJwe.seal(key(), Json.obj("x", 1L));
        byte[] nine = new byte[32];
        Arrays.fill(nine, (byte) 9);
        assertEquals("jwe_auth", err(nine, jwe));
        String[] parts = jwe.split("\\.", -1);
        byte[] ct = Base64.getUrlDecoder().decode(parts[3]);
        ct[0] ^= 1;
        parts[3] = Codec.b64url(ct);
        assertEquals("jwe_auth", err(key(), String.join(".", parts)));
    }

    @Test
    void foreignAlgorithmsAndShapesAreRefused() {
        String header = Codec.b64url(Codec.utf8("{\"alg\":\"RSA-OAEP\",\"enc\":\"A256GCM\"}"));
        assertEquals("jwe_algorithm", err(key(), header + "..x.y.z"));
        assertEquals("jwe_format", err(key(), "a.b.c"));
        assertEquals("jwe_format", err(key(), "a..b.c.d"));
    }

    @Test
    void nullPayloadOpensAsNull() throws Exception {
        assertEquals(null, TossJwe.open(key(), TossJwe.sealWith(key(), Codec.utf8("null"), "t", "n")));
    }
}
