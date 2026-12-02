package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import malkkeum.api.security.Passwords;
import malkkeum.api.security.PwnedRange;
import malkkeum.api.security.Totp;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * M10.3 over HTTP: the self-test gate, a breached password found at sign-in (no factor: change at once; with a factor:
 * after it), new passwords refused when breached or among the last five, the fail-open path, and nothing at all while off.
 */
class BreachCheckAppTest {
    private static final String BREACHED = "correct horse battery staple 42";
    private static final String CLEAN = "a brand new staple for the horse 7";
    private static final String CLEAN2 = "yet another fresh staple for horses 9";
    private static final String HASH = Passwords.hashPasswordBlocking(BREACHED);
    private static final String STEP = "x-step-up";
    private static MoneyApp app;
    private static HttpServer range;
    /** SHA-1 hex of every password the stand-in reports as breached. */
    private static final Set<String> LISTED = ConcurrentHashMap.newKeySet();
    private static final List<String> SEEN = new java.util.concurrent.CopyOnWriteArrayList<>();

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        range = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        range.createContext("/range/", ex -> {
            String prefix = ex.getRequestURI().getPath().substring("/range/".length());
            SEEN.add(prefix);
            StringBuilder b = new StringBuilder("0000000000000000000000000000000000A:0\r\n");
            for (String h : LISTED) if (h.startsWith(prefix)) b.append(h.substring(5)).append(":42\r\n");
            byte[] out = b.toString().getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        range.start();
        app.bean(PwnedRange.class).withBase("http://127.0.0.1:" + range.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        if (range != null) range.stop(0);
        if (app != null) app.close();
    }

    @AfterEach
    void reset() {
        Features.set(app.db, Features.BREACH_CHECK, false);
        Features.set(app.db, Features.ACCOUNT_CONTROL, false);
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        LISTED.clear();
        SEEN.clear();
    }

    private record Account(Staff staff, String email) {
        UUID id() { return staff.id(); }
    }

    private static Account account(String role) {
        Staff s = app.staff(role);
        String email = Sql.on(app.db, "UPDATE staff SET password_hash = $2 WHERE id = $1 RETURNING email", s.id(), HASH).query(String.class).single();
        return new Account(s, email);
    }

    private static void listed(String password) { LISTED.add(sha1(password)); }

    private static String sha1(String p) {
        try {
            return java.util.HexFormat.of().withUpperCase().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(p.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Res post(String path, String token, Object body, String... headers) throws Exception { return app.call("POST", path, token, body, headers); }

    private static Res login(String email, String password) throws Exception {
        return post("/v1/auth/staff/login", null, Json.obj("email", email, "password", password));
    }

    private static Res change(String token, String password) throws Exception {
        return post("/v1/auth/staff/password/change", null, Json.obj("change_token", token, "new_password", password));
    }

    private static boolean marked(UUID id) {
        return app.count("SELECT count(*) FROM staff WHERE id = $1 AND password_breached_at IS NOT NULL", id) == 1;
    }

    @Test
    void theSwitchWaitsForAHitOnTheProbe() throws Exception {
        Account dev = account("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", dev.id()).update();
        Account admin = account("admin");
        String put = "/v1/admin/features/" + Features.BREACH_CHECK;
        assertEquals("breach_selftest_required", app.call("PUT", put, dev.staff().token(), Json.obj("on", true), STEP, dev.staff().stepup()).code());
        assertEquals(403, post("/v1/admin/access/breach-test", admin.staff().token(), null).status(), "the developer's only");
        Res miss = post("/v1/admin/access/breach-test", dev.staff().token(), null);
        assertEquals(false, miss.at("hit"), miss.toString());
        assertEquals(true, miss.at("reachable"));
        assertEquals("breach_selftest_required", app.call("PUT", put, dev.staff().token(), Json.obj("on", true), STEP, dev.staff().stepup()).code(),
                "a miss is no proof");
        listed("password");
        assertEquals(true, post("/v1/admin/access/breach-test", dev.staff().token(), null).at("hit"));
        assertEquals(200, app.call("PUT", put, dev.staff().token(), Json.obj("on", true), STEP, dev.staff().stepup()).status());
        assertEquals(List.of("5BAA6", "5BAA6"), SEEN, "only the five-character prefix leaves");
    }

    @Test
    void offNothingIsLookedUpOrRefused() throws Exception {
        listed(BREACHED);
        Account c = account("consultant");
        Res in = login(c.email(), BREACHED);
        assertTrue(in.at("access_token") instanceof String, in.toString());
        assertEquals(List.of(), SEEN);
        assertTrue(!marked(c.id()));
    }

    @Test
    void aBreachedPasswordWithoutAFactorIsChangedAtOnceAndNeverReused() throws Exception {
        Features.set(app.db, Features.BREACH_CHECK, true);
        listed(BREACHED);
        Account c = account("consultant");
        Res in = login(c.email(), BREACHED);
        assertEquals(true, in.at("password_change_required"), in.toString());
        assertEquals("breached", in.at("reason"));
        assertNull(in.at("access_token"));
        assertTrue(marked(c.id()));
        String token = (String) in.at("change_token");
        assertEquals("password_reused", change(token, BREACHED).code());
        listed(CLEAN2);
        assertEquals("breached_password", change(token, CLEAN2).code());
        Res done = change(token, CLEAN);
        assertEquals(200, done.status(), done.toString());
        assertTrue(!marked(c.id()));
        assertTrue(login(c.email(), CLEAN).at("access_token") instanceof String);
        assertEquals(1, app.count("SELECT count(*) FROM staff_password_history WHERE staff_id = $1", c.id()), "the breached one is kept as history");
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'staff.password_breached' AND target = $1", c.id().toString()));
        assertEquals(0, app.count("SELECT count(*) FROM audit_log WHERE strpos(data::text, $1) > 0 OR strpos(data::text, $2) > 0", BREACHED, CLEAN),
                "no password in the audit log");
    }

    @Test
    void withAFactorTheChangeComesAfterIt() throws Exception {
        Features.set(app.db, Features.BREACH_CHECK, true);
        listed(BREACHED);
        Account c = account("consultant");
        Res setup = post("/v1/admin/me/mfa/totp/setup", c.staff().token(), null, STEP, c.staff().stepup());
        String secret = (String) setup.at("secret");
        long step = Instant.now().getEpochSecond() / Totp.STEP_SECS;
        assertEquals(200, post("/v1/admin/me/mfa/totp/enable", c.staff().token(), Json.obj("code", code(secret, step - 1))).status());
        Res in = login(c.email(), BREACHED);
        assertEquals(true, in.at("mfa_required"), "the password alone gives no change token");
        assertNull(in.at("change_token"));
        Res verified = post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", in.at("mfa_token"), "code", code(secret, step)));
        assertEquals(true, verified.at("password_change_required"), verified.toString());
        assertNull(verified.at("access_token"));
        assertEquals(401, post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", in.at("mfa_token"), "code", code(secret, step))).status(),
                "the sign-in token is spent");
        assertEquals(200, change((String) verified.at("change_token"), CLEAN).status());
    }

    private static String code(String secret, long step) { return String.format("%06d", Totp.codeAt(Totp.decodeSecret(secret).orElseThrow(), step)); }

    @Test
    void theLastPasswordsComeBackAsReusedAndAnUnreachableServiceOnlyWarns() throws Exception {
        Features.set(app.db, Features.BREACH_CHECK, true);
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Account admin = account("admin");
        Account c = account("consultant");
        String temp = (String) post("/v1/admin/staff/" + c.id() + "/temp-password", admin.staff().token(), null, STEP, admin.staff().stepup()).at("password");
        String token = (String) login(c.email(), temp).at("change_token");
        assertEquals("password_reused", change(token, BREACHED).code(), "the password before the temporary one");
        app.bean(PwnedRange.class).withBase("http://127.0.0.1:9");
        try {
            Res done = change(token, CLEAN);
            assertEquals(200, done.status(), done.toString());
            assertEquals(List.of("breach_check_unavailable"), done.at("warnings"), "fail-open");
        } finally {
            app.bean(PwnedRange.class).withBase("http://127.0.0.1:" + range.getAddress().getPort());
        }
    }
}
