package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.servlet.FilterChain;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** Only JSON is held for signing, and never past the cap; every other body streams through as written. */
class SignJsonTest {
    private static final Config CFG;

    static {
        try {
            CFG = Config.from(Map.of("DATABASE_URL", "postgres://u:p@localhost:5433/x", "JWT_SECRET", "x".repeat(32), "DATA_KEY", "07".repeat(32),
                    "PUBLIC_BASE_URL", "https://shop.example.com", "ALLOWED_ORIGINS", "https://shop.example.com,https://old.example.com")::get);
        } catch (Config.ConfigError e) {
            throw new IllegalStateException(e);
        }
    }

    private static MockHttpServletResponse run(String host, FilterChain chain) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/x");
        if (host != null) req.addHeader("host", host);
        MockHttpServletResponse res = new MockHttpServletResponse();
        new SignJson(CFG).doFilter(req, res, chain);
        return res;
    }

    @Test
    void nonJsonStreamsAndFlushesThroughUnheld() throws Exception {
        byte[] chunk = new byte[1024 * 1024];
        Arrays.fill(chunk, (byte) 'a');
        int chunks = SignJson.MAX_JSON_BYTES / chunk.length + 2;
        MockHttpServletResponse res = run(null, (rq, rs) -> {
            rs.setContentType("image/jpeg");
            rs.setContentLength(chunks * chunk.length);
            var out = rs.getOutputStream();
            assertNotSame(SignJson.Held.class, out.getClass().getEnclosingClass(), "the real stream, not a holding one");
            out.write(chunk);
            rs.flushBuffer();
            MockHttpServletResponse real = (MockHttpServletResponse) ((jakarta.servlet.ServletResponseWrapper) rs).getResponse();
            assertTrue(real.isCommitted(), "a flush reaches the client");
            assertEquals(chunk.length, real.getContentAsByteArray().length, "written before the handler ends");
            for (int i = 1; i < chunks; i++) out.write(chunk);
        });
        assertEquals(200, res.getStatus());
        assertEquals(chunks * chunk.length, res.getContentLength());
        assertEquals(chunks * chunk.length, res.getContentAsByteArray().length, "larger than the JSON cap, unchanged");
    }

    @Test
    void nonJsonWriterIsTheRealOne() throws Exception {
        MockHttpServletResponse res = run(null, (rq, rs) -> {
            rs.setContentType("text/html; charset=utf-8");
            rs.getWriter().write("<p>/files/abc.jpg</p>");
        });
        assertEquals("<p>/files/abc.jpg</p>", res.getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void jsonPastTheCapIsAnErrorWithoutHoldingIt() throws Exception {
        byte[] chunk = new byte[1024 * 1024];
        MockHttpServletResponse res = run(null, (rq, rs) -> {
            rs.setContentType("application/json");
            var out = rs.getOutputStream();
            out.write('"');
            for (int i = 0; i < SignJson.MAX_JSON_BYTES / chunk.length; i++) out.write(chunk);
            out.write('"');
            rs.flushBuffer();
            assertFalse(rs.isCommitted(), "a held response is never flushed early");
        });
        assertEquals(500, res.getStatus());
        assertEquals("{\"error\":{\"code\":\"internal\"}}", res.getContentAsString(), "the detail stays in the log, as in Rust");
    }

    @Test
    void jsonLinksAreSignedUnderTheRequestHostWhenItIsOurs() throws Exception {
        FilterChain chain = (rq, rs) -> {
            byte[] body = "{\"logo_url\":\"/files/0123456789abcdef0123456789abcdef.png\",\"z\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8);
            rs.setContentType("application/json");
            rs.setContentLength(body.length);
            rs.getOutputStream().write(body);
        };
        String old = run("old.example.com", chain).getContentAsString();
        assertTrue(old.startsWith("{\"a\":2,\"logo_url\":\"https://old.example.com/v1/files/0123456789abcdef0123456789abcdef.png?exp="), old);
        String other = run("evil.example", chain).getContentAsString();
        assertTrue(other.contains("\"https://shop.example.com/v1/files/"), other);
        MockHttpServletResponse res = run(null, chain);
        assertEquals(res.getContentAsByteArray().length, res.getContentLength(), "the length is the signed body's");
    }

    @Test
    void invalidJsonAndEmptyBodiesPassUnchanged() throws Exception {
        MockHttpServletResponse res = run(null, (rq, rs) -> {
            rs.setContentType("application/json");
            rs.getOutputStream().write("{nope".getBytes(StandardCharsets.UTF_8));
        });
        assertArrayEquals("{nope".getBytes(StandardCharsets.UTF_8), res.getContentAsByteArray());
        res = run(null, (rq, rs) -> {
            rs.setContentType("application/json");
            rs.setContentLength(42); // HEAD: the inner layers declare the GET length but write nothing
        });
        assertEquals(42, res.getContentLength());
    }
}
