package malkkeum.api.routes;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Auth;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * `GET /v1/openapi.json`: the hand-maintained spec (copied byte for byte from the Rust crate at build time), served to
 * staff admins only, with `info.title` set to `{business name} API`. rust: openapi.rs.
 */
@RestController
public class OpenApi {
    static final String SPEC = load();

    private final JdbcClient db;
    private final Config cfg;

    public OpenApi(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    private static String load() {
        try (InputStream in = OpenApi.class.getResourceAsStream("/data/openapi.json")) {
            if (in == null) throw new IllegalStateException("data/openapi.json is not on the classpath");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The spec with `info.title` set to `{name} API`; the file unchanged when it does not parse. */
    @SuppressWarnings("unchecked")
    static String titled(String name) {
        Object v;
        try {
            v = SerdeJson.parse(SPEC);
        } catch (IllegalArgumentException e) {
            return SPEC;
        }
        if (!(v instanceof Map<?, ?>)) return SPEC; // serde's IndexMut panics on a non-object; the shipped spec is an object
        Map<String, Object> doc = (Map<String, Object>) v;
        Object info = doc.get("info");
        Map<String, Object> infoMap = info instanceof Map<?, ?> ? (Map<String, Object>) info : new TreeMap<>();
        infoMap.put("title", name + " API");
        doc.put("info", infoMap);
        return SerdeJson.write(doc);
    }

    @GetMapping("/v1/openapi.json")
    public ResponseEntity<byte[]> spec(@RequestHeader(value = "authorization", required = false) String authorization) {
        String token = Auth.bearer(authorization).orElseThrow(ApiError::unauthorized);
        if (Auth.verifyAccessLive(db, Auth.jwtKeys(cfg), token).role() != Auth.Role.STAFF_ADMIN) throw ApiError.forbidden();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(titled(Brand.brandName(db)).getBytes(StandardCharsets.UTF_8));
    }
}
