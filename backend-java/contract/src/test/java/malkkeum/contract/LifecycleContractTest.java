package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** /health, /ready and the request-id rule (lifecycle.rs, telemetry.rs). */
class LifecycleContractTest {
    static final Pattern UUID_V7 = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private final Target t = Target.underTest();

    @Test
    void healthIsOkWithVersionAndNeverTouchesTheBodyShape() {
        Target.Response r = t.get("/health");
        assertEquals(200, r.status());
        assertEquals("application/json", r.header("content-type"));
        Map<String, Object> body = r.object();
        assertEquals(Set.of("ok", "version"), body.keySet());
        assertEquals(true, body.get("ok"));
        assertTrue(body.get("version") instanceof String v && !v.isEmpty());
        assertEquals("{\"ok\":true,\"version\":\"" + body.get("version") + "\"}", r.text(), "compact, keys sorted");
    }

    @Test
    void headAnswersLikeGetWithoutABody() {
        Target.Response r = t.send("HEAD", "/health", null);
        assertEquals(200, r.status());
        assertEquals("application/json", r.header("content-type"));
        assertEquals(0, r.body().length);
    }

    @Test
    void readyReportsDatabaseAndMigrations() {
        Target.Response r = t.get("/ready");
        assertEquals(200, r.status(), r.text());
        assertEquals("application/json", r.header("content-type"));
        assertEquals("{\"db\":true,\"migrations\":true,\"ready\":true}", r.text());
    }

    @Test
    void requestIdIsKeptWhenSaneAndGeneratedOtherwise() {
        assertEquals("abc-123_x.y:z", t.get("/health", "x-request-id", "abc-123_x.y:z").header("x-request-id"));
        String replaced = t.get("/health", "x-request-id", "has space").header("x-request-id");
        assertTrue(UUID_V7.matcher(replaced).matches(), replaced);
        String tooLong = "a".repeat(129);
        assertNotEquals(tooLong, t.get("/health", "x-request-id", tooLong).header("x-request-id"));
        String generated = t.get("/health").header("x-request-id");
        assertTrue(UUID_V7.matcher(generated).matches(), generated);
    }
}
