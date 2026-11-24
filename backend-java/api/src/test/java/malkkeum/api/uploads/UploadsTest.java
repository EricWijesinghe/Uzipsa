package malkkeum.api.uploads;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.util.HexFormat;
import java.util.List;
import malkkeum.api.core.SerdeJson;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** rust: routes/uploads.rs signing helpers, against vectors/uploads.json. */
class UploadsTest {
    private static final JsonNode V;

    static {
        try (InputStream in = UploadsTest.class.getResourceAsStream("/vectors/uploads.json")) {
            V = JsonMapper.builder().build().readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hex(JsonNode n) { return HexFormat.of().parseHex(n.stringValue()); }

    @Test
    void keysSignaturesAndExpiryMatchRust() {
        V.get("url_keys").forEach(v -> assertEquals(v.get("url_key").stringValue(), HexFormat.of().formatHex(Uploads.urlKey(hex(v.get("data_key"))))));
        V.get("sign").forEach(v -> assertEquals(v.get("sig").stringValue(),
                Uploads.sign(hex(v.get("key")), v.get("name").stringValue(), v.get("exp").longValue())));
        V.get("verify").forEach(v -> assertEquals(v.get("result").booleanValue(), Uploads.verify(hex(v.get("key")), v.get("file").stringValue(),
                v.get("exp").longValue(), v.get("sig").stringValue(), v.get("now").longValue()), v.get("name").stringValue()));
        V.get("expiry").forEach(v -> assertEquals(v.get("exp").longValue(), Uploads.expiryBucket(v.get("now").longValue()), v.toString()));
        V.get("safe_name").forEach(v -> assertEquals(v.get("result").booleanValue(), Uploads.safeName(v.get("name").stringValue()), v.get("name").stringValue()));
    }

    @Test
    void signUrlsRewritesTheSameValuesAsRust() {
        JsonNode s = V.get("sign_urls");
        Object in = SerdeJson.parse(s.get("input").toString());
        String base = s.get("public_base_url").stringValue();
        Object out = Uploads.signUrls(in, hex(s.get("data_key")), base, base, s.get("now").longValue());
        assertEquals(SerdeJson.write(SerdeJson.parse(s.get("output").toString())), SerdeJson.write(out));
        assertEquals(in, SerdeJson.parse(s.get("input").toString()), "input left unchanged");
    }

    @Test
    void baseFollowsAnAllowedHost() {
        List<String> allowed = List.of("https://app.example.kr", "https://old.example.kr");
        assertEquals("https://old.example.kr", Uploads.baseForHost(allowed, "https://api.example.kr", "old.example.kr"));
        assertEquals("https://api.example.kr", Uploads.baseForHost(allowed, "https://api.example.kr", "evil.example"));
        assertEquals("https://api.example.kr", Uploads.baseForHost(allowed, "https://api.example.kr", null));
    }
}
