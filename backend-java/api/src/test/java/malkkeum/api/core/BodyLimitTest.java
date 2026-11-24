package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.servlet.FilterChain;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** rust: RequestBodyLimitLayer, a declared length over the cap and a body that grows past it both end in 413. */
class BodyLimitTest {
    private static final int LIMIT = 16;
    private static final RouteTable NO_ROUTES = new RouteTable(new RequestMappingHandlerMapping());
    private static final String TOO_LARGE = "{\"error\":{\"code\":\"payload_too_large\"}}";

    private static MockHttpServletRequest post(byte[] body) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/x");
        req.setContent(body);
        req.setContentType("application/json");
        return req;
    }

    @Test
    void declaredLengthOverTheLimitIsRefusedBeforeTheChainRuns() throws Exception {
        // A declared length with no body sent yet (the mock would otherwise report its content's size).
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/x") {
            @Override public long getContentLengthLong() { return LIMIT + 1; }
        };
        MockHttpServletResponse res = new MockHttpServletResponse();
        boolean[] ran = {false};
        new BodyLimit(LIMIT, () -> NO_ROUTES).doFilter(req, res, (rq, rs) -> ran[0] = true);
        assertFalse(ran[0], "the handler never sees the request");
        assertEquals(413, res.getStatus());
        assertEquals("application/json", res.getContentType());
        assertEquals(TOO_LARGE, res.getContentAsString());
    }

    @Test
    void streamedBodyPastTheLimitFailsTheReadAndBecomes413() throws Exception {
        // No declared length, as with chunked encoding (the mock would otherwise report the content's size).
        MockHttpServletRequest chunked = new MockHttpServletRequest("POST", "/v1/x") {
            @Override public long getContentLengthLong() { return -1; }
        };
        chunked.setContent(new byte[LIMIT + 1]);
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain handler = (rq, rs) -> {
            assertThrows(IOException.class, () -> rq.getInputStream().readAllBytes());
            rs.getOutputStream().write("partial".getBytes(StandardCharsets.UTF_8)); // handler's own error, never sent
        };
        new BodyLimit(LIMIT, () -> NO_ROUTES).doFilter(chunked, res, handler);
        assertEquals(413, res.getStatus());
        assertEquals(TOO_LARGE, res.getContentAsString());
    }

    @Test
    void bodyAtTheLimitIsReadWhole() throws Exception {
        byte[] body = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        MockHttpServletResponse res = new MockHttpServletResponse();
        new BodyLimit(LIMIT, () -> NO_ROUTES).doFilter(post(body), res, (rq, rs) -> {
            assertEquals("0123456789abcdef", ((jakarta.servlet.http.HttpServletRequest) rq).getReader().readLine());
            ((jakarta.servlet.http.HttpServletResponse) rs).setStatus(200);
        });
        assertEquals(200, res.getStatus());
    }

    @Test
    void defaultIsTwelveMib() { assertEquals(12L * 1024 * 1024, BodyLimit.MAX_BYTES); }

    @Test
    void allowOnlyWhenTheRouteLacksTheMethod() throws Exception {
        RouteTable health = new RouteTable(RawPathMappingTest.mapping(new RequestMappingHandlerMapping()));
        for (String[] c : new String[][] {{"GET", null}, {"HEAD", null}, {"POST", "GET,HEAD"}, {"DELETE", "GET,HEAD"}}) {
            MockHttpServletRequest req = new MockHttpServletRequest(c[0], "/health") {
                @Override public long getContentLengthLong() { return LIMIT + 1; }
            };
            MockHttpServletResponse res = new MockHttpServletResponse();
            new BodyLimit(LIMIT, () -> health).doFilter(req, res, (rq, rs) -> { });
            assertEquals(413, res.getStatus(), c[0]);
            assertEquals(c[1], res.getHeader("allow"), c[0]);
        }
    }
}
