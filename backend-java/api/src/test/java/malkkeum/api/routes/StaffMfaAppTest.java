package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Features;
import malkkeum.api.security.Owner;
import malkkeum.api.security.Passwords;
import malkkeum.api.security.Totp;
import malkkeum.api.security.WebAuthn;
import malkkeum.api.security.WebAuthnTest.Authenticator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * M1.2 staff sign-in factors over HTTP: TOTP and recovery codes, passkeys, step-up by factor, the feature.staff_mfa
 * switch (off: nothing changes for staff without a factor), the developer-only reset, and the console's refresh cookie
 * next to the unchanged body token flow.
 */
class StaffMfaAppTest {
    private static final String PASSWORD = "correct horse battery staple 42";
    private static final String HASH = Passwords.hashPasswordBlocking(PASSWORD);
    private static final String COOKIE = "x-refresh-transport";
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
    void switchesOff() {
        Features.set(app.db, Features.STAFF_MFA, false);
        Features.set(app.db, Features.NATIVE_PASSKEYS, false);
        app.db.sql("DELETE FROM settings WHERE key IN ('app_links', 'console_app_keys')").update();
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
    }

    private record Account(Staff staff, String email) {}

    private static Account account(String role) {
        Staff s = app.staff(role);
        String email = Sql.on(app.db, "UPDATE staff SET password_hash = $2 WHERE id = $1 RETURNING email", s.id(), HASH).query(String.class).single();
        return new Account(s, email);
    }

    private static Res post(String path, String token, Object body, String... headers) throws Exception { return app.call("POST", path, token, body, headers); }

    private static Res login(Account a, String... headers) throws Exception {
        return post("/v1/auth/staff/login", null, Json.obj("email", a.email(), "password", PASSWORD), headers);
    }

    private static long step() { return Instant.now().getEpochSecond() / Totp.STEP_SECS; }

    private static String code(String secret, long step) { return String.format("%06d", Totp.codeAt(Totp.decodeSecret(secret).orElseThrow(), step)); }

    /** TOTP on for {@code a} through the console calls; returns the secret and the recovery codes. */
    private static Map.Entry<String, List<?>> enrolTotp(Account a) throws Exception {
        Res setup = post("/v1/admin/me/mfa/totp/setup", a.staff().token(), null, "x-step-up", a.staff().stepup());
        assertEquals(200, setup.status(), setup.toString());
        String secret = (String) setup.at("secret");
        assertTrue(((String) setup.at("otpauth_uri")).startsWith("otpauth://totp/127.0.0.1:"), setup.toString());
        Res on = post("/v1/admin/me/mfa/totp/enable", a.staff().token(), Json.obj("code", code(secret, step() - 1)));
        assertEquals(200, on.status(), on.toString());
        return Map.entry(secret, (List<?>) on.at("recovery_codes"));
    }

    private static Optional<String> setCookie(Res r) {
        return r.headers().getOrDefault("set-cookie", List.of()).stream().filter(c -> c.startsWith("__Host-uzipsa_rt=")).findFirst();
    }

    @Test
    void withoutAFactorSignInIsUnchangedAndTheConsoleCookieRotates() throws Exception {
        Account a = account("admin");
        // A database that went back to Dahae 1.6.x and forward again: old enrolment columns are never read.
        Sql.on(app.db, "UPDATE staff SET totp_enabled_at = now(), totp_secret = 'x' WHERE id = $1", a.staff().id()).update();
        Sql.on(app.db, "INSERT INTO staff_recovery_codes (staff_id, code_hash) VALUES ($1, 'x')", a.staff().id()).update();
        Res plain = login(a);
        assertEquals(200, plain.status(), plain.toString());
        assertNotNull(plain.at("refresh_token"), "native apps keep the body token");
        assertTrue(setCookie(plain).isEmpty());
        assertEquals(200, post("/v1/auth/refresh", null, Json.obj("refresh_token", plain.at("refresh_token"))).status());

        Res web = login(a, COOKIE, "cookie");
        assertEquals(200, web.status(), web.toString());
        assertNull(web.at("refresh_token"), "the web console never sees the refresh token");
        String cookie = setCookie(web).orElseThrow();
        assertTrue(cookie.contains("HttpOnly") && cookie.contains("Secure") && cookie.contains("SameSite=Strict") && cookie.contains("Path=/"), cookie);
        String jar = cookie.substring(0, cookie.indexOf(';'));

        Res rotated = post("/v1/auth/refresh", null, null, COOKIE, "cookie", "cookie", jar);
        assertEquals(200, rotated.status(), rotated.toString());
        assertNotNull(rotated.at("access_token"));
        assertNull(rotated.at("refresh_token"));
        String next = setCookie(rotated).orElseThrow();
        assertEquals(401, post("/v1/auth/refresh", null, null, COOKIE, "cookie", "cookie", jar).status(), "a rotated cookie is reuse");
        assertEquals(401, post("/v1/auth/refresh", null, null, COOKIE, "cookie", "cookie", next.substring(0, next.indexOf(';'))).status(),
                "reuse revoked the whole family");
        assertEquals(401, post("/v1/auth/refresh", null, null, COOKIE, "cookie").status(), "no cookie");
        assertNotEquals(200, post("/v1/auth/refresh", null, null, "cookie", jar).status(), "the cookie alone is not read without the transport header");

        Res moved = post("/v1/auth/refresh", null, Json.obj("refresh_token", login(a).at("refresh_token")), COOKIE, "cookie");
        assertEquals(200, moved.status(), "a stored body token moves to the cookie on its next refresh");
        assertNull(moved.at("refresh_token"));
        String moving = setCookie(moved).orElseThrow();
        Res out = post("/v1/auth/logout", null, null, COOKIE, "cookie", "cookie", moving.substring(0, moving.indexOf(';')));
        assertEquals(200, out.status(), out.toString());
        assertTrue(setCookie(out).orElseThrow().contains("Max-Age=0"), "sign-out clears the cookie");
    }

    @Test
    void totpThenSignInNeedsACodeOrARecoveryCodeOnce() throws Exception {
        Account a = account("consultant");
        Map.Entry<String, List<?>> t = enrolTotp(a);
        assertEquals(StaffMfa.RECOVERY_CODES, t.getValue().size());

        Res first = login(a);
        assertEquals(200, first.status(), first.toString());
        assertEquals(true, first.at("mfa_required"));
        assertNull(first.at("access_token"), "no session before the factor");
        assertEquals(List.of("totp", "recovery"), first.at("methods"));
        String mfa = (String) first.at("mfa_token");
        assertEquals(401, post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa, "code", "000000")).status());
        assertEquals("mfa_proof_required", post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa)).code());
        long last = app.count("SELECT last_step FROM staff_totp WHERE staff_id = $1", a.staff().id());
        String used = code(t.getKey(), last);
        assertEquals(401, post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa, "code", used)).status(), "a seen code is not replayed");
        Res ok = post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa, "code", code(t.getKey(), last + 1)));
        assertEquals(200, ok.status(), ok.toString());
        assertNotNull(ok.at("access_token"));
        assertEquals(401, post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa, "code", code(t.getKey(), last + 2))).status(),
                "the sign-in token is spent");

        String recovery = (String) t.getValue().get(0);
        String again = (String) login(a).at("mfa_token");
        assertEquals(200, post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", again, "recovery_code", recovery.toLowerCase())).status());
        String third = (String) login(a).at("mfa_token");
        assertEquals(401, post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", third, "recovery_code", recovery)).status(), "one use");
    }

    @Test
    void stepUpTakesTheFactorOnceOneIsOn() throws Exception {
        Account a = account("admin");
        assertEquals(200, post("/v1/auth/staff/step-up", a.staff().token(), Json.obj("password", PASSWORD)).status(), "password while no factor");
        Map.Entry<String, List<?>> t = enrolTotp(a);
        assertEquals("mfa_required", post("/v1/auth/staff/step-up", a.staff().token(), Json.obj("password", PASSWORD)).code());
        assertEquals("wrong_code", post("/v1/auth/staff/step-up", a.staff().token(), Json.obj("code", "123456")).code());
        Res ok = post("/v1/auth/staff/step-up", a.staff().token(), Json.obj("code", code(t.getKey(), step())));
        assertEquals(200, ok.status(), ok.toString());
        assertNotNull(ok.at("stepup_token"));
        assertEquals("mfa_proof_required", post("/v1/auth/staff/step-up", a.staff().token(), Json.obj("recovery_code", t.getValue().get(0))).code(),
                "recovery codes are for sign-in only");
    }

    @Test
    void theSwitchMakesAdminsSetUpTotpAtSignInButNotConsultants() throws Exception {
        Features.set(app.db, Features.STAFF_MFA, true);
        Account consultant = account("consultant");
        assertNotNull(login(consultant).at("access_token"), "consultants are never forced");

        Account admin = account("admin");
        Res r = login(admin);
        assertEquals(true, r.at("enrol"), r.toString());
        String mfa = (String) r.at("mfa_token");
        assertEquals("mfa_enrol_required", post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa, "code", "123456")).code(),
                "a code cannot finish a sign-in that needs a set-up");
        Res setup = post("/v1/auth/staff/login/totp-setup", null, Json.obj("mfa_token", mfa));
        assertEquals(200, setup.status(), setup.toString());
        assertEquals("totp_invalid", post("/v1/auth/staff/login/totp-enrol", null, Json.obj("mfa_token", mfa, "code", "000000")).code());
        Res done = post("/v1/auth/staff/login/totp-enrol", null, Json.obj("mfa_token", mfa, "code", code((String) setup.at("secret"), step())));
        assertEquals(200, done.status(), done.toString());
        assertNotNull(done.at("access_token"));
        assertEquals(StaffMfa.RECOVERY_CODES, ((List<?>) done.at("recovery_codes")).size());
        assertEquals("mfa_enrol_not_needed", post("/v1/auth/staff/login/totp-setup", null, Json.obj("mfa_token", login(admin).at("mfa_token"))).code());

        String token = (String) done.at("access_token");
        Res off = app.call("DELETE", "/v1/admin/me/mfa/totp", token, null, "x-step-up", admin.staff().stepup());
        assertEquals("mfa_last_factor", off.code(), "the only factor stays while the switch is on");
        Res status = app.call("GET", "/v1/admin/me/mfa", token, null);
        assertEquals(true, status.at("required"));
        assertEquals(true, status.at("totp"));
    }

    @Test
    void theSwitchAndResetsBelongToTheDeveloper() throws Exception {
        Account dev = account("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", dev.staff().id()).update();
        Account admin = account("admin");
        enrolTotp(admin);

        Res early = app.call("PUT", "/v1/admin/features/staff_mfa", dev.staff().token(), Json.obj("on", true), "x-step-up", dev.staff().stepup());
        assertEquals("mfa_not_enrolled", early.code(), "the developer cannot lock himself out");
        assertEquals(403, app.call("PUT", "/v1/admin/features/staff_mfa", admin.staff().token(), Json.obj("on", true), "x-step-up", admin.staff().stepup()).status());
        enrolTotp(dev);
        assertEquals(200, app.call("PUT", "/v1/admin/features/staff_mfa", dev.staff().token(), Json.obj("on", true), "x-step-up", dev.staff().stepup()).status());
        assertTrue(Features.on(app.db, Features.STAFF_MFA));

        String path = "/v1/admin/staff/" + admin.staff().id() + "/mfa/reset";
        assertEquals(403, post(path, admin.staff().token(), null, "x-step-up", admin.staff().stepup()).status(), "no admin self-escalation");
        assertEquals("stepup_required", post(path, dev.staff().token(), null).code());
        Res reset = post(path, dev.staff().token(), null, "x-step-up", dev.staff().stepup());
        assertEquals(200, reset.status(), reset.toString());
        assertFalse(StaffMfa.factors(app.db, admin.staff().id()).any());
        assertEquals(0, app.count("SELECT count(*) FROM staff_mfa_recovery_codes WHERE staff_id = $1", admin.staff().id()));
        assertEquals(401, app.call("GET", "/v1/admin/me/mfa", admin.staff().token(), null).status(), "the reset ends every session");
        assertEquals(true, login(admin).at("enrol"), "set up again at the next sign-in");
        assertEquals(404, post("/v1/admin/staff/" + UUID.randomUUID() + "/mfa/reset", dev.staff().token(), null, "x-step-up", dev.staff().stepup()).status());
    }

    @Test
    void passkeysRegisterThenSignInAndStepUp() throws Exception {
        Account a = account("admin");
        String host = "127.0.0.1";
        String origin = "https://" + host;
        assertEquals(403, post("/v1/admin/me/mfa/passkeys/options", app.staffToken("consultant"), null).status(), "passkeys: developer and admins");
        assertEquals("stepup_required", post("/v1/admin/me/mfa/passkeys/options", a.staff().token(), null).code());
        Res opts = post("/v1/admin/me/mfa/passkeys/options", a.staff().token(), null, "x-step-up", a.staff().stepup());
        assertEquals(200, opts.status(), opts.toString());
        assertEquals(host, opts.at("public_key", "rp", "id"));
        byte[] cred = Codec.random(16);
        Authenticator key = Authenticator.es256(cred);
        String challenge = (String) opts.at("public_key", "challenge");
        Map<String, Object> reg = Json.obj("challenge_id", opts.at("challenge_id"), "credential_id", Codec.b64url(cred),
                "client_data_json", Codec.b64url(Authenticator.clientData("webauthn.create", challenge, origin)),
                "authenticator_data", Codec.b64url(Authenticator.authData(host, 0x45, 0, cred)),
                "public_key", Codec.b64url(key.spki()), "public_key_algorithm", WebAuthn.ES256, "transports", List.of("internal"), "name", "Laptop");
        Res added = post("/v1/admin/me/mfa/passkeys", a.staff().token(), reg);
        assertEquals(200, added.status(), added.toString());
        assertEquals(StaffMfa.RECOVERY_CODES, ((List<?>) added.at("recovery_codes")).size(), "the first factor brings recovery codes");
        assertEquals("passkey_challenge_expired", post("/v1/admin/me/mfa/passkeys", a.staff().token(), reg).code(), "a challenge answers once");

        Res first = login(a);
        assertEquals(List.of("passkey", "recovery"), first.at("methods"));
        String mfa = (String) first.at("mfa_token");
        Res get = post("/v1/auth/staff/login/passkey-options", null, Json.obj("mfa_token", mfa));
        assertEquals(200, get.status(), get.toString());
        Map<String, Object> proof = assertion(key, cred, get, host, origin, 0);
        Res ok = post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa, "passkey", proof));
        assertEquals(200, ok.status(), ok.toString());

        String again = (String) login(a).at("mfa_token");
        assertEquals(401, post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", again, "passkey", proof)).status(), "a replayed assertion");

        Res su = post("/v1/auth/staff/step-up/passkey-options", a.staff().token(), null);
        assertEquals(200, su.status(), su.toString());
        Res stepped = post("/v1/auth/staff/step-up", a.staff().token(), Json.obj("passkey", assertion(key, cred, su, host, origin, 0)));
        assertEquals(200, stepped.status(), stepped.toString());

        String pk = (String) added.at("id");
        assertEquals(200, app.call("DELETE", "/v1/admin/me/mfa/passkeys/" + pk, a.staff().token(), null, "x-step-up", a.staff().stepup()).status());
        assertFalse(StaffMfa.factors(app.db, a.staff().id()).any());
    }

    @Test
    void theAndroidConsoleAppSignsInOnlyWhileTheSwitchIsOnAndItsKeyIsAConsoleKey() throws Exception {
        Account a = account("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", a.staff().id()).update();
        String host = "127.0.0.1";
        byte[] cred = Codec.random(16);
        Authenticator key = Authenticator.es256(cred);
        Sql.on(app.db, """
                INSERT INTO staff_passkeys (staff_id, rp_id, credential_id, public_key, algorithm, sign_count, transports, name)
                VALUES ($1, $2, $3, $4, -7, 0, '{}', 'Phone')""", a.staff().id(), host, Codec.b64url(cred), Codec.b64url(key.spki())).update();
        String fp = String.join(":", java.util.Collections.nCopies(32, "CD"));
        String app1 = "android:apk-key-hash:" + WebAuthn.apkKeyHash(fp);
        // The customer and partner apps' certificates are no console key, whatever app id an APK signed with them claims.
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ('app_links', $1) ON CONFLICT (key) DO UPDATE SET value = $1",
                Sql.jsonb(Json.obj("android_cert_sha256", List.of(fp)))).update();
        Features.set(app.db, Features.NATIVE_PASSKEYS, true);
        String mfa = (String) login(a).at("mfa_token");
        Res appCert = post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa,
                "passkey", assertion(key, cred, post("/v1/auth/staff/login/passkey-options", null, Json.obj("mfa_token", mfa)), host, app1, 0)));
        assertEquals(401, appCert.status(), "an app-links certificate signs no console passkey");

        Res tooMany = app.call("PUT", "/v1/admin/console-app-keys", a.staff().token(), Json.obj("android_cert_sha256", List.of(fp, fp, fp, fp, fp)),
                "x-step-up", a.staff().stepup());
        assertEquals(400, tooMany.status(), tooMany.toString());
        assertEquals(403, app.call("PUT", "/v1/admin/console-app-keys", a.staff().token(), Json.obj("android_cert_sha256", List.of(fp))).status(),
                "developer step-up");
        Res saved = app.call("PUT", "/v1/admin/console-app-keys", a.staff().token(), Json.obj("android_cert_sha256", List.of(fp.toLowerCase())),
                "x-step-up", a.staff().stepup());
        assertEquals(200, saved.status(), saved.toString());
        assertEquals(List.of(fp), saved.at("android_cert_sha256"));
        assertEquals(List.of(fp), app.call("GET", "/v1/admin/console-app-keys", a.staff().token(), null).at("android_cert_sha256"));

        Features.set(app.db, Features.NATIVE_PASSKEYS, false);
        mfa = (String) login(a).at("mfa_token");
        Res off = post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa,
                "passkey", assertion(key, cred, post("/v1/auth/staff/login/passkey-options", null, Json.obj("mfa_token", mfa)), host, app1, 0)));
        assertEquals(401, off.status(), "switch off: an app-signed assertion is not a factor");

        Features.set(app.db, Features.NATIVE_PASSKEYS, true);
        mfa = (String) login(a).at("mfa_token");
        Res stranger = post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa, "passkey", assertion(key, cred,
                post("/v1/auth/staff/login/passkey-options", null, Json.obj("mfa_token", mfa)), host, "android:apk-key-hash:" + WebAuthn.apkKeyHash(fp.replace("CD", "EF")), 0)));
        assertEquals(401, stranger.status(), "an app signed with an unlisted key");
        mfa = (String) login(a).at("mfa_token");
        Res ok = post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", mfa,
                "passkey", assertion(key, cred, post("/v1/auth/staff/login/passkey-options", null, Json.obj("mfa_token", mfa)), host, app1, 1)));
        assertEquals(200, ok.status(), ok.toString());
    }

    @Test
    void aRecoverySignInCanReplaceTheLostAuthenticatorButNothingElse() throws Exception {
        Account dev = account("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", dev.staff().id()).update();
        Map.Entry<String, List<?>> t = enrolTotp(dev);
        Features.set(app.db, Features.STAFF_MFA, true);

        Res in = post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", login(dev).at("mfa_token"), "recovery_code", t.getValue().get(0)));
        assertEquals(200, in.status(), in.toString());
        assertEquals(true, in.at("recovered"));
        String token = (String) in.at("access_token");
        String recovery = (String) in.at("stepup_token");
        assertNotNull(recovery);
        assertEquals("stepup_required", app.call("PUT", "/v1/admin/features/staff_mfa", token, Json.obj("on", false), "x-step-up", recovery).code(),
                "developer actions still need a factor step-up");
        assertEquals(401, post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", recovery, "code", "000000")).status(), "nor a sign-in token");

        assertEquals(200, app.call("DELETE", "/v1/admin/me/mfa/totp", token, null, "x-step-up", recovery).status(), "the lost last factor can go");
        assertEquals(0, app.count("SELECT count(*) FROM staff_mfa_recovery_codes WHERE staff_id = $1", dev.staff().id()), "its recovery codes go with it");
        Res setup = post("/v1/admin/me/mfa/totp/setup", token, null, "x-step-up", recovery);
        assertEquals(200, setup.status(), setup.toString());
        Res on = post("/v1/admin/me/mfa/totp/enable", token, Json.obj("code", code((String) setup.at("secret"), step())));
        assertEquals(StaffMfa.RECOVERY_CODES, ((List<?>) on.at("recovery_codes")).size());

        Res plain = post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", login(dev).at("mfa_token"), "code", code((String) setup.at("secret"), step() + 1)));
        assertEquals(200, plain.status(), plain.toString());
        assertNull(plain.at("stepup_token"), "only a recovery code brings one");
    }

    @Test
    void leftoverRecoveryCodesNeverStandInForAFactor() throws Exception {
        Account a = account("admin");
        enrolTotp(a);
        assertEquals(200, app.call("DELETE", "/v1/admin/me/mfa/totp", a.staff().token(), null, "x-step-up", a.staff().stepup()).status());
        assertEquals(0, app.count("SELECT count(*) FROM staff_mfa_recovery_codes WHERE staff_id = $1", a.staff().id()));

        String code = Owner.newCode();
        Sql.on(app.db, "INSERT INTO staff_mfa_recovery_codes (staff_id, code_hash) VALUES ($1, $2)", a.staff().id(), Owner.codeHash(code)).update();
        Features.set(app.db, Features.STAFF_MFA, true);
        Res r = login(a);
        assertEquals(true, r.at("enrol"), r.toString());
        assertEquals("mfa_enrol_required", post("/v1/auth/staff/login/verify", null, Json.obj("mfa_token", r.at("mfa_token"), "recovery_code", code)).code());
        assertEquals(1, app.count("SELECT count(*) FROM staff_mfa_recovery_codes WHERE staff_id = $1 AND used_at IS NULL", a.staff().id()));
    }

    @Test
    void aPasskeyFromAnotherHostIsNotAFactorHere() throws Exception {
        Account a = account("admin");
        Sql.on(app.db, """
                INSERT INTO staff_passkeys (staff_id, rp_id, credential_id, public_key, algorithm, sign_count, transports, name)
                VALUES ($1, 'old.example', 'cred-old', 'pk', -7, 0, '{}', 'Old')""", a.staff().id()).update();
        StaffMfa.newRecoveryCodes(app.db, a.staff().id());
        Features.set(app.db, Features.STAFF_MFA, true);

        Res r = login(a);
        assertEquals(List.of("recovery"), r.at("methods"), r.toString());
        assertEquals("passkey_none", post("/v1/auth/staff/login/passkey-options", null, Json.obj("mfa_token", r.at("mfa_token"))).code());
        assertEquals(List.of("recovery"), app.call("GET", "/v1/admin/me/mfa", a.staff().token(), null).at("methods"));

        enrolTotp(a);
        assertEquals("mfa_last_factor", app.call("DELETE", "/v1/admin/me/mfa/totp", a.staff().token(), null, "x-step-up", a.staff().stepup()).code(),
                "a passkey made on another host keeps no one signed in here");
        assertEquals(404, app.call("DELETE", "/v1/admin/me/mfa/passkeys/" + UUID.randomUUID(), a.staff().token(), null, "x-step-up", a.staff().stepup()).status(),
                "someone else's or no passkey is 404 before the last-factor rule");
    }

    @Test
    void theDeveloperNeedsTheAuthenticatorAppBeforeTheSwitch() throws Exception {
        Account dev = account("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", dev.staff().id()).update();
        Sql.on(app.db, """
                INSERT INTO staff_passkeys (staff_id, rp_id, credential_id, public_key, algorithm, sign_count, transports, name)
                VALUES ($1, '127.0.0.1', 'cred-dev', 'pk', -7, 0, '{}', 'Key')""", dev.staff().id()).update();
        assertEquals("mfa_not_enrolled", app.call("PUT", "/v1/admin/features/staff_mfa", dev.staff().token(), Json.obj("on", true), "x-step-up", dev.staff().stepup()).code());
    }

    @Test
    void aFactorStepUpIgnoresAnAccountRowLock() throws Exception {
        // Guesses by someone else must not keep the account out: only the address-keyed lockout refuses.
        Account a = account("admin");
        Map.Entry<String, List<?>> t = enrolTotp(a);
        Sql.on(app.db, "UPDATE staff SET locked_until = now() + interval '15 minutes', failed_logins = 2 WHERE id = $1", a.staff().id()).update();
        assertEquals(200, post("/v1/auth/staff/step-up", a.staff().token(), Json.obj("code", code(t.getKey(), step()))).status());
        assertEquals(0, app.count("SELECT failed_logins::bigint FROM staff WHERE id = $1", a.staff().id()), "success clears the failures");
    }

    private static Map<String, Object> assertion(Authenticator key, byte[] cred, Res options, String host, String origin, long count) throws Exception {
        byte[] cd = Authenticator.clientData("webauthn.get", (String) options.at("public_key", "challenge"), origin);
        byte[] ad = Authenticator.authData(host, 0x05, count, null);
        return Json.obj("challenge_id", options.at("challenge_id"), "credential_id", Codec.b64url(cred), "client_data_json", Codec.b64url(cd),
                "authenticator_data", Codec.b64url(ad), "signature", Codec.b64url(key.sign(ad, cd)));
    }
}
