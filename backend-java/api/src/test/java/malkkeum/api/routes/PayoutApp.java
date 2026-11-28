package malkkeum.api.routes;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.App;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.TossJwe;
import malkkeum.api.security.Auth;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The whole app on a real port over a migrated scratch database, in dev mode (fakes) or production mode (Toss calls
 * to a fake), as the Rust tests build {@code app}, {@code prod_app_gateways} and {@code toss_state}. Jobs never run.
 */
final class PayoutApp implements AutoCloseable {
    static final String SECRET = "flow-test-secret-flow-test-secret-0000";
    static final String SECURITY_HEX = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    final ConfigurableApplicationContext ctx;
    final Config cfg;
    final String base;

    private PayoutApp(ConfigurableApplicationContext ctx, Config cfg) {
        this.ctx = ctx;
        this.cfg = cfg;
        this.base = "http://127.0.0.1:" + ctx.getEnvironment().getProperty("local.server.port");
    }

    static PayoutApp boot(TestDb t, boolean dev) throws Exception {
        Map<String, String> env = new HashMap<>(Map.of("DATABASE_URL", t.url(), "JWT_SECRET", SECRET, "DATA_KEY", "07".repeat(32),
                "RATE_LIMIT_GENERAL_PER_MIN", "100000", "RATE_LIMIT_AUTH_PER_MIN", "100000"));
        if (dev) env.put("DEV_MODE", "1");
        Config cfg = Config.from(env::get);
        SpringApplication app = new SpringApplication(App.class);
        app.setDefaultProperties(Map.of("server.port", "0", "server.address", "127.0.0.1"));
        app.addInitializers(c -> c.getBeanFactory().registerSingleton("config", cfg));
        return new PayoutApp(app.run(), cfg);
    }

    <T> T bean(Class<T> type) { return ctx.getBean(type); }

    Providers providers() { return bean(Providers.class); }

    /** Toss payout keys live (rust: toss_state), Toss calls sent to {@code tossBase}. */
    void tossPayouts(String tossBase) {
        Integrations i = Integrations.fromConfig(cfg);
        providers().setIntegrations(new Integrations(i.kakaoAppId(), i.kakaoAdminKey(), i.naverClientId(), i.naverClientSecret(), i.googleClientIds(),
                i.appleClientIds(), i.appleSignin(), i.tossPayments(), i.solapi(), i.fcm(), i.backup(), i.jusoConfmKey(),
                Optional.of(new Integrations.PayoutSettings("toss", Optional.of("test_sk_payout"), Optional.of(SECURITY_HEX))), true));
        providers().withTossApi(tossBase);
    }

    /** Back to the saved keys (none) and the real Toss base. */
    void resetProviders() {
        providers().reload();
        providers().withTossApi("https://api.tosspayments.com");
    }

    @Override public void close() { ctx.close(); }

    record Res(int status, Object body, HttpResponse<String> raw) {
        String code() { return (String) malkkeum.api.core.Json.at(body, "error", "code"); }
        String str(String f) { return (String) malkkeum.api.core.Json.at(body, f); }
        @Override public String toString() { return status + " " + raw.body(); }
    }

    Res call(String method, String uri, String token, String stepup, String body) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + uri))
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            if (body != null) b.header("content-type", "application/json");
            if (token != null) b.header("authorization", "Bearer " + token);
            if (stepup != null) b.header("x-step-up", stepup);
            HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
            Object parsed;
            try {
                parsed = r.body().isEmpty() ? null : SerdeJson.parse(r.body());
            } catch (IllegalArgumentException e) {
                parsed = null;
            }
            return new Res(r.statusCode(), parsed, r);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** A staff call with the caller's own step-up token (common::call). */
    Res staff(String method, String uri, String token, String body) { return call(method, uri, token, stepupFor(token), body); }

    // ---- tokens (auth.rs) ----

    static String token(UUID id, Auth.Role role) { return Auth.issueAccess(SECRET.getBytes(StandardCharsets.UTF_8), id, role); }

    static String stepup(UUID id) { return Auth.issueStepup(SECRET.getBytes(StandardCharsets.UTF_8), id, 0); }

    private static final Map<String, UUID> STAFF = Collections.synchronizedMap(new HashMap<>());

    static String stepupFor(String token) { return STAFF.containsKey(token) ? stepup(STAFF.get(token)) : null; }

    /** A live staff row and its token (common::staff_token). */
    static String staffToken(JdbcClient db, Auth.Role role) {
        UUID id = UUID.randomUUID();
        db.sql("INSERT INTO staff (id, email, name, password_hash, role) VALUES (?, ?, 'tester', 'x', ?)")
                .params(id, id + "@test.local", role == Auth.Role.STAFF_ADMIN ? "admin" : "consultant").update();
        String t = token(id, role);
        STAFF.put(t, id);
        return t;
    }

    static UUID staffId(String token) { return STAFF.get(token); }

    // ---- a scripted Toss fake ----

    /** One scripted answer: status and JSON body. */
    record Answer(int status, Object body) {}

    /**
     * Toss fake: {@code POST /v2/payouts} answers {@code sends} in turn (the last repeats) and keeps each decrypted body;
     * {@code GET /v2/payouts} and {@code GET /v2/payouts/{id}} answer {@code get}, or a function of the id for status.
     */
    static final class TossFake implements AutoCloseable {
        final HttpServer server;
        final List<Object> sent = Collections.synchronizedList(new ArrayList<>());
        final String base;

        TossFake(List<Answer> sends, java.util.function.Function<String, Answer> get) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            byte[] key = TossJwe.keyBytes(SECURITY_HEX).orElseThrow();
            server.createContext("/v2/payouts", ex -> {
                Answer a;
                String path = ex.getRequestURI().getPath();
                if (ex.getRequestMethod().equals("POST") && path.equals("/v2/payouts")) {
                    String text = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    try {
                        sent.add(TossJwe.open(key, text));
                    } catch (TossJwe.JweError e) {
                        throw new IllegalStateException("encrypted body expected", e);
                    }
                    a = sends.get(Math.min(sent.size() - 1, sends.size() - 1));
                } else {
                    a = get.apply(path.startsWith("/v2/payouts/") ? path.substring("/v2/payouts/".length()) : null);
                }
                byte[] out = SerdeJson.bytes(a.body());
                ex.getResponseHeaders().set("content-type", "application/json");
                ex.sendResponseHeaders(a.status(), out.length);
                try (OutputStream o = ex.getResponseBody()) {
                    o.write(out);
                }
            });
            server.start();
            base = "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override public void close() { server.stop(0); }
    }
}
