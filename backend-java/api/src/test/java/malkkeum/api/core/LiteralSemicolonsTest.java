package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class LiteralSemicolonsTest {
    private static String seenUri(String uri) throws Exception {
        String[] seen = new String[1];
        new LiteralSemicolons().doFilter(new MockHttpServletRequest("GET", uri), new MockHttpServletResponse(),
                (rq, rs) -> seen[0] = ((HttpServletRequest) rq).getRequestURI());
        return seen[0];
    }

    @Test
    void semicolonsReachTheRouterAsSegmentData() throws Exception {
        assertEquals("/health%3Bjsessionid=1", seenUri("/health;jsessionid=1"));
        assertEquals("/v1%3Ba/config%3Bx", seenUri("/v1;a/config;x"));
        assertEquals("/v1/config", seenUri("/v1/config"));
    }
}
