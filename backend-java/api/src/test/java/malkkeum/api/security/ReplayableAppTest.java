package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import malkkeum.api.App;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The whole app on a real port, as if on Kubernetes: replay through the real handler mapping and filter order, and the
 * client address staying the TCP peer whatever X-Forwarded-For says (TRUSTED_PROXY is off).
 */
class ReplayableAppTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static ConfigurableApplicationContext ctx;
    private static JdbcClient db;
    private static Config cfg;
    private static String base;

    /** Test handlers, mounted on the running app's mapping. */
    public static final class Routes {
        @Replayable(nest = "/v1")
        public ResponseEntity<String> book() { return json("{\"n\":" + CALLS.incrementAndGet() + "}"); }

        @Replayable(nest = "/v1/admin")
        public ResponseEntity<String> enqueue() { return json("{\"queued\":" + CALLS.incrementAndGet() + "}"); }

        public ResponseEntity<String> peer(HttpServletRequest req) { return json("\"" + req.getRemoteAddr() + "\""); }

        private static ResponseEntity<String> json(String body) { return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body); }
    }

    @BeforeAll
    static void boot() throws Exception {
        Optional<TestDb> t = TestDb.open("security");
        assumeTrue(t.isPresent(), "TEST_DATABASE_URL not set");
        db = t.get().db();
        Map<String, String> env = new HashMap<>(SecurityDbTest.ENV);
        env.put("DATABASE_URL", t.get().url());
        cfg = Config.from(env::get);
        SpringApplication app = new SpringApplication(App.class);
        app.setDefaultProperties(Map.of("server.port", "0", "server.address", "127.0.0.1"));
        app.addInitializers(c -> {
            c.getBeanFactory().registerSingleton("config", cfg);
            // What Spring Boot looks at to decide it runs on Kubernetes (CloudPlatform.KUBERNETES).
            Map<String, Object> sys = new HashMap<>(System.getenv());
            sys.put("KUBERNETES_SERVICE_HOST", "10.0.0.1");
            sys.put("KUBERNETES_SERVICE_PORT", "443");
            c.getEnvironment().getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, sys));
        });
        ctx = app.run();
        RequestMappingHandlerMapping mapping = ctx.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        Routes routes = new Routes();
        mount(mapping, routes, "/v1/replay-probe", RequestMethod.POST, Routes.class.getMethod("book"));
        mount(mapping, routes, "/v1/admin/test/replay", RequestMethod.POST, Routes.class.getMethod("enqueue"));
        mount(mapping, routes, "/v1/peer", RequestMethod.GET, Routes.class.getMethod("peer", HttpServletRequest.class));
        base = "http://127.0.0.1:" + ctx.getEnvironment().getProperty("local.server.port");
    }

    private static void mount(RequestMappingHandlerMapping m, Object handler, String path, RequestMethod method, Method h) {
        m.registerMapping(RequestMappingInfo.paths(path).methods(method).options(m.getBuilderConfiguration()).build(), handler, h);
    }

    @AfterAll
    static void stop() {
        if (ctx != null) ctx.close();
    }

    private static HttpResponse<String> send(String method, String path, String key, String body, String auth) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).method(method, HttpRequest.BodyPublishers.ofString(body))
                .header("content-type", "application/json").header("x-forwarded-for", "198.51.100.7");
        if (key != null) b.header("idempotency-key", key);
        if (auth != null) b.header("authorization", auth);
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static long rows(String scope, String key) {
        return db.sql("SELECT count(*) FROM idempotency_keys WHERE scope = ? AND key = ?").params(scope, key).query(Long.class).single();
    }

    @Test
    void replayableRouteStoresAndReplaysThroughTheRealMapping() throws Exception {
        String key = "app-" + UUID.randomUUID();
        HttpResponse<String> first = send("POST", "/v1/replay-probe", key, "{\"a\":1}", null);
        assertEquals(200, first.statusCode(), first.body());
        assertTrue(first.headers().firstValue("idempotent-replayed").isEmpty());
        int ran = CALLS.get();
        HttpResponse<String> again = send("POST", "/v1/replay-probe", key, "{\"a\":1}", null);
        assertEquals(200, again.statusCode());
        assertEquals("true", again.headers().firstValue("idempotent-replayed").orElse(null));
        assertEquals(first.body(), again.body());
        assertEquals(ran, CALLS.get(), "replayed, the handler did not run again");
        HttpResponse<String> reused = send("POST", "/v1/replay-probe", key, "{\"a\":2}", null);
        assertEquals(400, reused.statusCode());
        assertTrue(reused.body().contains("\"idempotency_key_reused\""), reused.body());
        assertEquals(1L, rows("anon:/replay-probe", key), "scoped below the /v1 nest, as Rust stores it");
    }

    @Test
    void adminNestIsStrippedFromTheScope() throws Exception {
        String key = "app-" + UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        String bearer = "Bearer " + Auth.issueAccess(cfg.jwtSecret(), admin, Auth.Role.STAFF_ADMIN);
        assertEquals(200, send("POST", "/v1/admin/test/replay", key, "{}", bearer).statusCode());
        assertEquals(1L, rows("user:" + admin + ":/test/replay", key));
    }

    @Test
    void routesThatAreNotReplayableAreLeftAlone() throws Exception {
        String key = "app-" + UUID.randomUUID();
        HttpResponse<String> wrongMethod = send("POST", "/v1/peer", key, "{}", null);
        assertEquals(405, wrongMethod.statusCode(), "method mismatch is not a lookup failure");
        assertEquals(404, send("POST", "/v1/nowhere", key, "{}", null).statusCode());
        assertEquals(0L, db.sql("SELECT count(*) FROM idempotency_keys WHERE key = ?").param(key).query(Long.class).single());
    }

    @Test
    void forwardedForNeverReplacesThePeerOnACloudPlatform() throws Exception {
        HttpResponse<String> res = send("GET", "/v1/peer", null, "", null);
        assertEquals(200, res.statusCode(), res.body());
        assertEquals("\"127.0.0.1\"", res.body());
    }

    /**
     * An answer that is not stored (401, 403, 429, 5xx) keeps its status and JSON content type with an empty body, as
     * idempotency.rs::finish returns it, and the key is released.
     */
    @Test
    void anUnstoredAnswerKeepsItsStatusWithAnEmptyBody() throws Exception {
        for (String auth : new String[] {null, "Bearer garbage"}) {
            String key = "app-" + UUID.randomUUID();
            HttpResponse<String> r = send("POST", "/v1/bookings", key, "{\"x\":1}", auth);
            assertEquals(401, r.statusCode(), r.body());
            assertEquals("", r.body(), "rust drops the body of an answer it does not store");
            assertEquals("application/json", r.headers().firstValue("content-type").orElse(null));
            assertEquals("0", r.headers().firstValue("content-length").orElse(null));
            assertEquals(0L, db.sql("SELECT count(*) FROM idempotency_keys WHERE key = ?").param(key).query(Long.class).single(), "key released");
        }
    }

    /**
     * Parity exception (README): a stored 4xx is replayed as the enveloped body the first answer had. Rust stores before its
     * error envelope runs, so its replay of an axum rejection is the raw rejection text under a JSON content type.
     */
    @Test
    void aStoredRejectionReplaysTheEnvelopedBody() throws Exception {
        String key = "app-" + UUID.randomUUID();
        UUID user = db.sql("INSERT INTO users (phone) VALUES (?) RETURNING id").param("010" + (10_000_000 + (int) (Math.random() * 89_999_999)))
                .query(UUID.class).single();
        String bearer = "Bearer " + Auth.issueAccess(cfg.jwtSecret(), user, Auth.Role.CUSTOMER);
        HttpResponse<String> first = send("POST", "/v1/bookings", key, "{\"x\":1}", bearer);
        assertEquals(422, first.statusCode(), first.body());
        assertEquals("{\"error\":{\"code\":\"invalid_body\"}}", first.body());
        HttpResponse<String> again = send("POST", "/v1/bookings", key, "{\"x\":1}", bearer);
        assertEquals(422, again.statusCode());
        assertEquals("true", again.headers().firstValue("idempotent-replayed").orElse(null));
        assertEquals(first.body(), again.body());
    }

    /**
     * Rust stores an axum rejection as axum wrote it (plain text, replayed under application/json): the first answer is
     * the envelope, the replay is the text. The texts below are what axum 0.8.9 + serde_json 1.0.154 write.
     */
    @Test
    void aStoredSyntaxRejectionReplaysAxumsText() throws Exception {
        UUID user = db.sql("INSERT INTO users (phone) VALUES (?) RETURNING id").param("010" + (10_000_000 + (int) (Math.random() * 89_999_999)))
                .query(UUID.class).single();
        String bearer = "Bearer " + Auth.issueAccess(cfg.jwtSecret(), user, Auth.Role.CUSTOMER);
        String valid = "{\"service_code\":\"studio\",\"address_id\":\"" + UUID.randomUUID() + "\",\"visit_date\":\"2030-01-02\",\"start_hour\":9}";
        for (String[] c : new String[][] {
                {"", "Failed to parse the request body as JSON: EOF while parsing a value at line 1 column 0"},
                {"  \n ", "Failed to parse the request body as JSON: EOF while parsing a value at line 2 column 1"},
                {"x", "Failed to parse the request body as JSON: expected value at line 1 column 1"},
                {"\n  ?", "Failed to parse the request body as JSON: expected value at line 2 column 3"},
                {valid + " x", "Failed to parse the request body as JSON: trailing characters at line 1 column " + (valid.length() + 2)},
                {valid + "\n\n {}", "Failed to parse the request body as JSON: trailing characters at line 3 column 2"}}) {
            String key = "app-" + UUID.randomUUID();
            HttpResponse<String> first = send("POST", "/v1/bookings", key, c[0], bearer);
            assertEquals(400, first.statusCode(), c[0] + ": " + first.body());
            assertEquals("{\"error\":{\"code\":\"bad_request\"}}", first.body(), "the client sees the envelope");
            HttpResponse<String> again = send("POST", "/v1/bookings", key, c[0], bearer);
            assertEquals(400, again.statusCode());
            assertEquals("true", again.headers().firstValue("idempotent-replayed").orElse(null));
            assertEquals("application/json", again.headers().firstValue("content-type").orElse(null));
            assertEquals(c[1], again.body(), "stored as axum wrote it: " + c[0]);
        }
        // No JSON content type: 415, stored as axum's text.
        String key = "app-" + UUID.randomUUID();
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/v1/bookings")).POST(HttpRequest.BodyPublishers.ofString(valid))
                .header("content-type", "text/plain").header("idempotency-key", key).header("authorization", bearer);
        HttpResponse<String> first = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(415, first.statusCode(), first.body());
        HttpResponse<String> again = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(List.of(415, "Expected request with `Content-Type: application/json`"), List.of(again.statusCode(), again.body()));
    }
}
