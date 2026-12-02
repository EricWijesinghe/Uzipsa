package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import malkkeum.api.security.Passwords;
import malkkeum.api.security.Totp;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * M10.2 sign-in choices over HTTP: the switch (off: 404 but for the developer), the minimum per role at sign-in, the
 * developer's refused raise of the admin minimum, console phones (register, forget, an admin's revoke ends that phone
 * only), the self-test of the switch, and no refresh token in the audit log.
 */
class SignInAppTest {
    private static final String PASSWORD = "correct horse battery staple 42";
    private static final String HASH = Passwords.hashPasswordBlocking(PASSWORD);
    private static final String STEP = "x-step-up";
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    @AfterEach
    void reset() {
        Features.set(app.db, Features.SIGN_IN_CHOICES, false);
        app.db.sql("DELETE FROM settings WHERE key LIKE 'reg.auth_min_%'").update();
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
    }

    private record Account(Staff staff, String email) {
        UUID id() { return staff.id(); }

        String token() { return staff.token(); }
    }

    private static Account account(String role) {
        Staff s = app.staff(role);
        String email = Sql.on(app.db, "UPDATE staff SET password_hash = $2 WHERE id = $1 RETURNING email", s.id(), HASH).query(String.class).single();
        return new Account(s, email);
    }

    private static Account developer() {
        Account d = account("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", d.id()).update();
        return d;
    }

    private static Res post(String path, String token, Object body, String... headers) throws Exception { return app.call("POST", path, token, body, headers); }

    private static Res login(Account a) throws Exception {
        return post("/v1/auth/staff/login", null, Json.obj("email", a.email(), "password", PASSWORD));
    }

    private static Res settings(Account by, Object values) throws Exception {
        return app.call("PUT", "/v1/admin/settings/access", by.token(), Json.obj("values", values), STEP, by.staff().stepup());
    }

    private static String code(String secret) {
        return String.format("%06d", Totp.codeAt(Totp.decodeSecret(secret).orElseThrow(), Instant.now().getEpochSecond() / Totp.STEP_SECS - 1));
    }

    private static void enrolTotp(Account a) throws Exception {
        Res setup = post("/v1/admin/me/mfa/totp/setup", a.token(), null, STEP, a.staff().stepup());
        assertEquals(200, setup.status(), setup.toString());
        Res on = post("/v1/admin/me/mfa/totp/enable", a.token(), Json.obj("code", code((String) setup.at("secret"))));
        assertEquals(200, on.status(), on.toString());
    }

    private static Res device(Account a, String refresh, String kind) throws Exception {
        return post("/v1/staff/devices", a.token(), Json.obj("platform", "android", "unlock_kind", kind, "refresh_token", refresh));
    }

    @Test
    void offAnswers404ButToTheDeveloper() throws Exception {
        Account dev = developer();
        Account consultant = account("consultant");
        Account admin = account("admin");
        assertEquals(404, app.call("GET", "/v1/admin/me/sign-in", consultant.token(), null).status());
        assertEquals(404, app.call("GET", "/v1/admin/access/policy", admin.token(), null).status());
        Res mine = app.call("GET", "/v1/admin/me/sign-in", dev.token(), null);
        assertEquals(200, mine.status(), mine.toString());
        assertEquals("password", mine.at("minimum"), "off: the password is the minimum");
        Features.set(app.db, Features.SIGN_IN_CHOICES, true);
        assertEquals(200, app.call("GET", "/v1/admin/me/sign-in", consultant.token(), null).status());
        assertEquals(403, app.call("GET", "/v1/admin/access/policy", consultant.token(), null).status());
    }

    @Test
    void eachRoleSignsInAtItsMinimum() throws Exception {
        Account admin = account("admin");
        Account consultant = account("consultant");
        assertEquals(200, settings(admin, Json.obj("auth_min_staff", "totp")).status(), "the staff minimum is an admin's");
        assertEquals(403, settings(admin, Json.obj("auth_min_admin", "totp")).status(), "the admin minimum is the developer's");
        assertEquals("invalid_choice", settings(admin, Json.obj("auth_min_staff", "passkey")).code());

        assertTrue(login(consultant).at("access_token") instanceof String, "switch off: stored minimums wait");
        Features.set(app.db, Features.SIGN_IN_CHOICES, true);
        Res below = login(consultant);
        assertEquals(true, below.at("enrol"), below.toString());
        assertEquals(List.of(), below.at("methods"));
        assertTrue(login(admin).at("access_token") instanceof String, "admins keep the password minimum");
        assertEquals("totp", app.call("GET", "/v1/admin/me/sign-in", consultant.token(), null).at("minimum"));
        assertTrue(((Number) app.call("GET", "/v1/admin/access/policy", admin.token(), null).at("below", "consultant")).longValue() >= 1, "counted below");

        enrolTotp(consultant);
        Res met = login(consultant);
        assertEquals(List.of("totp", "recovery"), met.at("methods"), met.toString());
        assertEquals(false, met.at("enrol"));
        assertEquals(409, app.call("DELETE", "/v1/admin/me/mfa/totp", consultant.token(), null, STEP, consultant.staff().stepup()).status(),
                "the last factor stays while the minimum asks for one");
    }

    @Test
    void theDeveloperRaisesTheAdminMinimumOnlyToAFactorTheyHold() throws Exception {
        Account dev = developer();
        Account admin = account("admin");
        assertEquals("factor_not_held", settings(dev, Json.obj("auth_min_admin", "totp")).code());
        assertEquals("stepup_required", app.call("PUT", "/v1/admin/settings/access", dev.token(), Json.obj("values", Json.obj("auth_min_admin", "password"))).code());
        enrolTotp(dev);
        assertEquals("factor_not_held", settings(dev, Json.obj("auth_min_admin", "passkey")).code(), "no passkey on this host");
        assertEquals(200, settings(dev, Json.obj("auth_min_admin", "totp")).status());
        Features.set(app.db, Features.SIGN_IN_CHOICES, true);
        assertEquals(true, login(admin).at("enrol"), "an admin without a factor sets one up");
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ('reg.auth_min_admin', '\"passkey\"') ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value").update();
        Res due = login(dev);
        assertEquals(true, due.at("passkey_due"), due.toString());
        assertEquals(List.of("totp", "recovery"), due.at("methods"), "without a passkey here the code still gets in");
    }

    @Test
    void aRevokedPhoneEndsOnlyThatPhone() throws Exception {
        Features.set(app.db, Features.SIGN_IN_CHOICES, true);
        Account admin = account("admin");
        Account consultant = account("consultant");
        String first = (String) login(consultant).at("refresh_token");
        String second = (String) login(consultant).at("refresh_token");
        assertEquals("device_unknown", device(consultant, "not-a-token", "pin").code());
        assertEquals("device_unknown", device(admin, first, "pin").code(), "another account's token is no proof");
        assertEquals("invalid_unlock_kind", device(consultant, first, "face").code());
        Res one = device(consultant, first, "pin");
        assertEquals(200, one.status(), one.toString());
        String phone = (String) one.at("id");
        assertEquals(phone, device(consultant, first, "biometric").at("id"), "the same phone again updates it");
        Res two = device(consultant, second, "none");
        assertEquals(200, two.status(), two.toString());
        List<?> listed = (List<?>) app.call("GET", "/v1/admin/staff/" + consultant.id() + "/devices", admin.token(), null).at("devices");
        assertEquals(2, listed.size());

        String path = "/v1/admin/staff/" + consultant.id() + "/devices/" + phone + "/revoke";
        assertEquals(403, post("/v1/admin/staff/" + admin.id() + "/devices/" + phone + "/revoke", consultant.token(), null).status());
        assertEquals(404, post("/v1/admin/staff/" + consultant.id() + "/devices/" + UUID.randomUUID() + "/revoke", admin.token(), null).status());
        assertEquals(200, post(path, admin.token(), null).status());
        assertEquals(401, post("/v1/auth/refresh", null, Json.obj("refresh_token", first)).status(), "the revoked phone signs in again");
        assertEquals(200, post("/v1/auth/refresh", null, Json.obj("refresh_token", second)).status(), "the other phone stays");
        assertEquals(404, post(path, admin.token(), null).status(), "gone");

        Account other = account("admin");
        String otherRefresh = (String) login(other).at("refresh_token");
        String otherPhone = (String) device(other, otherRefresh, "pin").at("id");
        assertEquals(403, post("/v1/admin/staff/" + other.id() + "/devices/" + otherPhone + "/revoke", admin.token(), null).status(), "admins are the developer's");
        assertEquals(200, app.call("DELETE", "/v1/staff/devices/" + otherPhone, other.token(), null).status(), "an own phone is forgotten");
        assertEquals(401, post("/v1/auth/refresh", null, Json.obj("refresh_token", otherRefresh)).status());
        assertEquals(0, app.count("SELECT count(*) FROM audit_log WHERE strpos(data::text, $1) > 0 OR strpos(data::text, $2) > 0", first, second),
                "no refresh token in the audit log");
    }

    @Test
    void theSwitchWaitsForTheDevelopersOwnPhoneUnlock() throws Exception {
        Account dev = developer();
        String put = "/v1/admin/features/" + Features.SIGN_IN_CHOICES;
        assertEquals("unlock_selftest_required", app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.staff().stepup()).code());
        String refresh = (String) login(dev).at("refresh_token");
        assertEquals(200, device(dev, refresh, "none").status());
        assertEquals("unlock_selftest_required", app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.staff().stepup()).code(), "a phone without an unlock");
        assertEquals(200, device(dev, refresh, "pin").status());
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ('reg.auth_min_admin', '\"totp\"') ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value").update();
        assertEquals("unlock_selftest_required", app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.staff().stepup()).code(), "below the stored admin minimum");
        app.db.sql("DELETE FROM settings WHERE key = 'reg.auth_min_admin'").update();
        assertEquals(200, app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.staff().stepup()).status());
        assertTrue(Features.on(app.db, Features.SIGN_IN_CHOICES));
    }
}
