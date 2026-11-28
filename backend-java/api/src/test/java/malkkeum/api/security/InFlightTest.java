package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import malkkeum.api.core.Config;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Each request in progress holds one of Tomcat's 100 threads. One client (an IPv4 address, an IPv6 /64) holding slow
 * requests must not take them all: past MAX_IN_FLIGHT its next request is 429 at once, while other clients still pass.
 */
class InFlightTest {
    private static RateLimitFilter filter() throws Config.ConfigError {
        Config cfg = Config.from(Map.of("DATABASE_URL", "postgres://u:p@localhost:5433/x", "JWT_SECRET", "x".repeat(32), "DATA_KEY", "07".repeat(32))::get);
        return new RateLimitFilter(cfg, null); // the general bucket never touches the database
    }

    private static MockHttpServletRequest get(String peer) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/v1/config");
        req.setRemoteAddr(peer);
        return req;
    }

    private static int status(RateLimitFilter f, String peer) throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        f.doFilter(get(peer), res, (rq, rs) -> { });
        return res.getStatus();
    }

    @Test
    void oneClientHoldsAtMostItsShareOfRequestThreads() throws Exception {
        RateLimitFilter f = filter();
        CountDownLatch inside = new CountDownLatch(RateLimitFilter.MAX_IN_FLIGHT);
        CountDownLatch release = new CountDownLatch(1);
        List<Thread> slow = new ArrayList<>();
        for (int i = 0; i < RateLimitFilter.MAX_IN_FLIGHT; i++) {
            // Same /64 as the probe below, different addresses: an IPv6 host has a whole /64 to pick from.
            String peer = "2001:db8:0:1:0:0:0:" + Integer.toHexString(i + 1);
            slow.add(Thread.ofPlatform().start(() -> {
                try {
                    f.doFilter(get(peer), new MockHttpServletResponse(), (rq, rs) -> {
                        inside.countDown();
                        try {
                            release.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
        }
        assertTrue(inside.await(10, TimeUnit.SECONDS));
        MockHttpServletResponse res = new MockHttpServletResponse();
        f.doFilter(get("2001:db8:0:1::ffff"), res, (rq, rs) -> { throw new AssertionError("must not run"); });
        assertEquals(429, res.getStatus());
        assertTrue(res.getContentAsString().contains("\"rate_limited\""));
        assertEquals(200, status(f, "2001:db8:0:2::1"), "another network still passes");
        assertEquals(200, status(f, "203.0.113.7"), "another client still passes");
        assertEquals(200, status(f, "127.0.0.1"), "loopback is not capped");
        release.countDown();
        for (Thread t : slow) t.join();
        assertEquals(200, status(f, "2001:db8:0:1::ffff"), "slots come back once the requests end");
    }

    @Test
    void clientKeys() {
        assertEquals("203.0.113.7", RateLimitFilter.clientKey(Ip.parse("203.0.113.7").orElseThrow()));
        assertEquals("203.0.113.7", RateLimitFilter.clientKey(Ip.parse("::ffff:203.0.113.7").orElseThrow()));
        assertEquals(RateLimit.networkOf(Ip.parse("2001:db8::1").orElseThrow()), RateLimitFilter.clientKey(Ip.parse("2001:db8::2").orElseThrow()));
        assertNull(RateLimitFilter.clientKey(Ip.parse("::1").orElseThrow()));
    }
}
