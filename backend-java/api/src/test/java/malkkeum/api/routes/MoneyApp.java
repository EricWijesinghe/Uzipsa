package malkkeum.api.routes;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.App;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The whole Java app on a real port over a migrated scratch database (TEST_DATABASE_URL), dev or production mode, for
 * the money tests: HTTP calls, SQL fixtures for payment requests, and the Toss card. The SQL fixtures stand in for the
 * consult-first request and the staff payment request the Rust tests make through routes other slices port.
 */
final class MoneyApp implements AutoCloseable {
    static final String JWT_SECRET = "jwt-secret-for-tests-0000000000000000";
    static final String SERVICE = "j7a_clean";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    final ConfigurableApplicationContext ctx;
    final JdbcClient db;
    final Config cfg;
    final String base;

    record Res(int status, Object body, Map<String, java.util.List<String>> headers) {
        String code() { return malkkeum.api.core.Json.str(body, "error", "code"); }

        Object at(String... path) { return malkkeum.api.core.Json.at(body, path); }

        @Override public String toString() { return status + " " + SerdeJson.write(body); }
    }

    private MoneyApp(ConfigurableApplicationContext ctx, JdbcClient db, Config cfg) {
        this.ctx = ctx;
        this.db = db;
        this.cfg = cfg;
        this.base = "http://127.0.0.1:" + ctx.getEnvironment().getProperty("local.server.port");
    }

    static Optional<MoneyApp> boot(boolean dev) throws Exception {
        Optional<TestDb> t = TestDb.open("j7a_money");
        if (t.isEmpty()) return Optional.empty();
        Map<String, String> env = new HashMap<>();
        env.put("DATABASE_URL", t.get().url());
        env.put("JWT_SECRET", JWT_SECRET);
        env.put("DATA_KEY", "07".repeat(32));
        // Every call comes from 127.0.0.1, so the 20-a-minute sign-in bucket would 429 a class with many sign-ins.
        env.put("RATE_LIMIT_GENERAL_PER_MIN", "100000");
        env.put("RATE_LIMIT_AUTH_PER_MIN", "100000");
        // A host-job queue with an inbox, so a job request reaches its role checks (no runner reads it).
        java.nio.file.Path jobs = java.nio.file.Files.createTempDirectory("money-jobs");
        java.nio.file.Files.createDirectories(jobs.resolve("inbox"));
        env.put("HOST_JOBS_DIR", jobs.toString());
        if (dev) env.put("DEV_MODE", "1");
        Config cfg = Config.from(env::get);
        SpringApplication app = new SpringApplication(App.class);
        app.setDefaultProperties(Map.of("server.port", "0", "server.address", "127.0.0.1"));
        app.addInitializers(c -> c.getBeanFactory().registerSingleton("config", cfg));
        ConfigurableApplicationContext ctx = app.run();
        // Never the real breach service from a test: a closed local port answers "unknown" at once (fail-open).
        ctx.getBean(malkkeum.api.security.PwnedRange.class).withBase("http://127.0.0.1:9");
        MoneyApp m = new MoneyApp(ctx, t.get().db(), cfg);
        Sql.on(m.db, "INSERT INTO services (code, pricing) VALUES ($1, '{}'::jsonb) ON CONFLICT (code) DO NOTHING", SERVICE).update();
        // A customer's cancel refunds at once, as the Rust reference does (AutoRefundAppTest turns it off for its own cases).
        malkkeum.api.security.Features.set(m.db, malkkeum.api.security.Features.AUTO_REFUND, true);
        return Optional.of(m);
    }

    @Override
    public void close() { ctx.close(); }

    Providers providers() { return ctx.getBean(Providers.class); }

    <T> T bean(Class<T> c) { return ctx.getBean(c); }

    /** Saves the Toss card (encrypted, as the console stores it) and reloads the live keys. */
    void setToss(Map<String, Object> card) {
        String enc = Crypto.encrypt(cfg.dataKey(), Crypto.Aad.INTEGRATION, SerdeJson.write(card));
        Sql.on(db, "INSERT INTO integration_settings (section, secret) VALUES ('tosspayments', $1) ON CONFLICT (section) DO UPDATE SET secret = EXCLUDED.secret", enc)
                .update();
        providers().reload();
    }

    void clearToss() {
        db.sql("DELETE FROM integration_settings WHERE section = 'tosspayments'").update();
        providers().reload();
    }

    Res call(String method, String path, String token, Object body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : SerdeJson.write(body)));
        if (body != null) b.header("content-type", "application/json");
        if (token != null) b.header("authorization", "Bearer " + token);
        for (int i = 0; i + 1 < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        Object parsed = r.body().isEmpty() ? null : SerdeJson.parse(r.body());
        return new Res(r.statusCode(), parsed, r.headers().map());
    }

    record Customer(UUID id, String token) {}

    Customer customer() {
        String phone = "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L);
        UUID id = Sql.on(db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", phone).query(UUID.class).single();
        return new Customer(id, Auth.issueAccess(JWT_SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8), id, Auth.Role.CUSTOMER));
    }

    String staffToken(String role) { return staff(role).token(); }

    record Staff(UUID id, String token) {
        /** A fresh X-Step-Up for this staff member, as after the console's password prompt. */
        String stepup() { return Auth.issueStepup(JWT_SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8), id, 0); }
    }

    /** A live staff row of {@code role} (admin or consultant) and an access token for it. */
    Staff staff(String role) {
        UUID id = Sql.on(db, "INSERT INTO staff (email, name, role, password_hash, active) VALUES ($1, 'j7a', $2, '', TRUE) RETURNING id",
                "j7a-" + UUID.randomUUID() + "@example.com", role).query(UUID.class).single();
        return new Staff(id, Auth.issueAccess(JWT_SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8), id,
                role.equals("admin") ? Auth.Role.STAFF_ADMIN : Auth.Role.STAFF_CONSULTANT));
    }

    /**
     * A consult-first booking with an open payment request: price {@code price}, payable {@code due} (whole price less the
     * coupon {@code discount}), deadline in {@code dueHours}, visit {@code days} out at 10:00 KST, plus its customer chat.
     */
    UUID request(UUID user, long price, long discount, long dueHours, int days) {
        String number = "J7A" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L);
        UUID id = Sql.on(db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, deposit, discount, pay_due_at)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 10, 0, $5, $6, $7, $8) RETURNING id""",
                number, user, SERVICE, LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(days), price, price - discount, discount,
                OffsetDateTime.ofInstant(Instant.now().plusSeconds(dueHours * 3600), ZoneOffset.UTC)).query(UUID.class).single();
        UUID thread = Sql.on(db, "INSERT INTO chat_threads (audience, user_id, booking_id, topic) VALUES ('customer', $1, $2, 'booking') RETURNING id", user, id)
                .query(UUID.class).single();
        Sql.on(db, "INSERT INTO chat_messages (thread_id, sender, kind, body) VALUES ($1, 'staff', 'quote', $2::jsonb)", thread,
                "{\"final_price\":" + price + "}").update();
        return id;
    }

    /** The id of the request's current quote card (the latest quote message in its customer chat). */
    String quoteMessage(UUID booking) {
        return Sql.on(db, """
                SELECT m.id FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
                 WHERE t.booking_id = $1 AND t.audience = 'customer' AND m.kind = 'quote' ORDER BY m.created_at DESC, m.id DESC LIMIT 1""", booking)
                .query(UUID.class).single().toString();
    }

    Object[] booking(UUID id) {
        return Sql.on(db, "SELECT status, paid_amount, balance_paid FROM bookings WHERE id = $1", id)
                .query((rs, n) -> new Object[] {rs.getInt(1), rs.getLong(2), rs.getBoolean(3)}).single();
    }

    Object[] checkout(UUID id) {
        return Sql.on(db, "SELECT status, result_booking_id, refund_reason, provider_payment_id FROM checkouts WHERE id = $1", id)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4)}).single();
    }

    long count(String sql, Object... args) { return Sql.on(db, sql, args).query(Long.class).single(); }
}
