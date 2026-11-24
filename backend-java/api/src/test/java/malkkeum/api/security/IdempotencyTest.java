package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** rust: idempotency.rs (claim, replay, release, scope, key rules) through the filter, on a scratch database. */
class IdempotencyTest {
    private static JdbcClient db;
    private static Config cfg;
    private final AtomicInteger calls = new AtomicInteger();
    private int nextStatus = 200;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("security");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        db = o.get().db();
        cfg = Config.from(SecurityDbTest.ENV::get);
    }

    @BeforeEach
    void clean() { db.sql("DELETE FROM idempotency_keys").update(); }

    @Test
    void hashAndKeyRules() {
        byte[] k7 = new byte[32];
        java.util.Arrays.fill(k7, (byte) 7);
        assertEquals("0d733feec304f131c0dcbceb873c317e2bcc4789397082bd429646222a2eb027", Idempotency.bodyHash(k7, Codec.utf8("{\"a\":1}")));
        assertTrue(Idempotency.validKey("a".repeat(128)).isPresent());
        assertEquals(Optional.empty(), Idempotency.validKey("a".repeat(129)));
        assertEquals(Optional.empty(), Idempotency.validKey(""));
        assertEquals(Optional.empty(), Idempotency.validKey("has space"));
        assertEquals(Optional.empty(), Idempotency.validKey("café"));
    }

    private MockHttpServletResponse post(String key, String body, String auth) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/bookings");
        req.setContent(body.getBytes(StandardCharsets.UTF_8));
        if (key != null) req.addHeader("idempotency-key", key);
        if (auth != null) req.addHeader("authorization", auth);
        MockHttpServletResponse res = new MockHttpServletResponse();
        HttpServlet handler = new HttpServlet() {
            @Override
            protected void service(HttpServletRequest r, HttpServletResponse s) throws IOException {
                int n = calls.incrementAndGet();
                String seen = new String(r.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                s.setStatus(nextStatus);
                s.setContentType("application/json");
                s.getOutputStream().write(("{\"n\":" + n + ",\"seen\":" + seen + "}").getBytes(StandardCharsets.UTF_8));
            }
        };
        new Idempotency(db, cfg, r -> true).doFilter(req, res, new MockFilterChain(handler));
        return res;
    }

    @Test
    void firstAnswerIsStoredAndReplayedForTheSameBody() throws Exception {
        MockHttpServletResponse first = post("k1", "{\"a\":1}", null);
        assertEquals(200, first.getStatus());
        assertEquals("{\"n\":1,\"seen\":{\"a\":1}}", first.getContentAsString(), "the handler sees the body the filter read");
        assertNull(first.getHeader("idempotent-replayed"));
        MockHttpServletResponse again = post("k1", "{\"a\":1}", null);
        assertEquals(1, calls.get(), "replayed, not run again");
        assertEquals("true", again.getHeader("idempotent-replayed"));
        assertEquals("application/json", again.getContentType());
        assertEquals(first.getContentAsString(), again.getContentAsString());
        MockHttpServletResponse other = post("k1", "{\"a\":2}", null);
        assertEquals(400, other.getStatus());
        assertTrue(other.getContentAsString().contains("\"idempotency_key_reused\""), other.getContentAsString());
        assertEquals(400, post("bad key", "{}", null).getStatus());
        assertEquals("anon:/v1/bookings", db.sql("SELECT scope FROM idempotency_keys").query(String.class).single());
    }

    @Test
    void refusalsAndServerErrorsReleaseTheKeyAndDropTheBody() throws Exception {
        nextStatus = 401;
        MockHttpServletResponse res = post("k2", "{}", null);
        assertEquals(401, res.getStatus());
        assertEquals("", res.getContentAsString(), "as in Rust, the released answer goes out without its body");
        assertEquals(0L, db.sql("SELECT count(*) FROM idempotency_keys").query(Long.class).single());
        nextStatus = 422;
        post("k2", "{}", null);
        assertEquals(422, post("k2", "{}", null).getStatus());
        assertEquals(2, calls.get(), "422 is a final answer and replays");
    }

    @Test
    void inFlightKeyIs409AndScopeFollowsTheVerifiedUser() throws Exception {
        db.sql("INSERT INTO idempotency_keys (scope, key, request_hash) VALUES ('anon:/v1/bookings', 'k3', ?)")
                .param(Idempotency.bodyHash(cfg.dataKey(), Codec.utf8("{}"))).update();
        MockHttpServletResponse busy = post("k3", "{}", null);
        assertEquals(409, busy.getStatus());
        assertTrue(busy.getContentAsString().contains("idempotency_in_progress"));
        UUID user = UUID.randomUUID();
        String bearer = "Bearer " + Auth.issueAccess(cfg.jwtSecret(), user, Auth.Role.CUSTOMER);
        post("k4", "{}", bearer);
        post("k5", "{}", "Bearer not-a-token");
        assertEquals(1L, db.sql("SELECT count(*) FROM idempotency_keys WHERE scope = ?").param("user:" + user + ":/v1/bookings").query(Long.class).single());
        assertEquals(1L, db.sql("SELECT count(*) FROM idempotency_keys WHERE scope = ?")
                .param(Codec.sha256Hex(Codec.utf8("Bearer not-a-token")) + ":/v1/bookings").query(Long.class).single());
        assertEquals(0, Idempotency.purge(db));
    }

    @Test
    void oversizedBodyIsPlain413() throws Exception {
        MockHttpServletResponse res = post("k6", "x".repeat(Idempotency.JSON_BODY_LIMIT + 1), null);
        assertEquals(413, res.getStatus());
        assertEquals(0, calls.get());
    }
}
