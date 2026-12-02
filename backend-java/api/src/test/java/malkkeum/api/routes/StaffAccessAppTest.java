package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import malkkeum.api.security.Passwords;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * M10.1 account control over HTTP: the switch (off: 404 but for the developer), the rank matrix of every action, the
 * temporary password cycle with the forced change at sign-in, lock and session actions, the developer's role change,
 * the admin's factor reset of a consultant, and the audit rows (never a password).
 */
class StaffAccessAppTest {
    private static final String PASSWORD = "correct horse battery staple 42";
    private static final String NEW_PASSWORD = "a brand new staple for the horse 7";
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
        Features.set(app.db, Features.ACCOUNT_CONTROL, false);
        Features.set(app.db, Features.STAFF_MFA, false);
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

    private static Res login(String email, String password) throws Exception {
        return post("/v1/auth/staff/login", null, Json.obj("email", email, "password", password));
    }

    private static String at(UUID target, String action) { return "/v1/admin/staff/" + target + "/" + action; }

    private static Res issue(Account by, Account target) throws Exception { return post(at(target.id(), "temp-password"), by.token(), null, STEP, by.staff().stepup()); }

    private static Res change(String token, String password) throws Exception {
        return post("/v1/auth/staff/password/change", null, Json.obj("change_token", token, "new_password", password));
    }

    private static int epoch(UUID id) { return Sql.on(app.db, "SELECT session_epoch FROM staff WHERE id = $1", id).query(Integer.class).single(); }

    @Test
    void offAnswers404ButToTheDeveloper() throws Exception {
        Account dev = developer();
        Account admin = account("admin");
        Account consultant = account("consultant");
        String path = at(consultant.id(), "access");
        assertEquals(404, app.call("GET", path, admin.token(), null).status(), "switch off");
        assertEquals(403, app.call("GET", path, consultant.token(), null).status(), "below admin stays 403");
        Res preview = app.call("GET", path, dev.token(), null);
        assertEquals(200, preview.status(), preview.toString());
        assertEquals(false, preview.at("must_change"));
        assertEquals(0L, ((Number) preview.at("factors", "passkeys")).longValue());
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        assertEquals(200, app.call("GET", path, admin.token(), null).status());
    }

    @Test
    void aConsultantSignsInWithTheTemporaryPasswordAndMustSetItsOwn() throws Exception {
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Account admin = account("admin");
        Account consultant = account("consultant");
        String oldRefresh = (String) login(consultant.email(), PASSWORD).at("refresh_token");

        Res bare = post(at(consultant.id(), "temp-password"), admin.token(), null);
        assertEquals("stepup_required", bare.code(), "a recent step-up first");
        Res issued = issue(admin, consultant);
        assertEquals(200, issued.status(), issued.toString());
        assertEquals(List.of("no-store"), issued.headers().get("cache-control"));
        String temp = (String) issued.at("password");
        assertTrue(temp.matches("([A-HJ-NP-Za-km-z2-9]{4}-){3}[A-HJ-NP-Za-km-z2-9]{4}"), temp);
        assertEquals(401, post("/v1/auth/refresh", null, Json.obj("refresh_token", oldRefresh)).status(), "every session ended");
        assertEquals(401, login(consultant.email(), PASSWORD).status(), "the old password is gone");

        Res first = login(consultant.email(), temp);
        assertEquals(200, first.status(), first.toString());
        assertEquals(true, first.at("password_change_required"));
        assertNull(first.at("access_token"), "no session before the change");
        assertNull(first.at("refresh_token"));
        String token = (String) first.at("change_token");
        assertEquals("weak_password", change(token, "short").code());
        assertEquals("password_reused", change(token, temp).code());
        assertEquals(401, change(token.substring(0, token.length() - 2) + "xx", NEW_PASSWORD).status(), "a forged token");
        Res done = change(token, NEW_PASSWORD);
        assertEquals(200, done.status(), done.toString());
        assertEquals(401, change(token, NEW_PASSWORD + "!").status(), "the token dies with the change");
        assertEquals(401, login(consultant.email(), temp).status());
        Res signedIn = login(consultant.email(), NEW_PASSWORD);
        assertEquals(200, signedIn.status(), signedIn.toString());
        assertTrue(signedIn.at("access_token") instanceof String);
        assertTrue(app.count("SELECT count(*) FROM staff WHERE id = $1 AND last_login_at > now() - interval '1 minute' AND password_changed_at IS NOT NULL"
                + " AND NOT must_change_password AND temp_password_issued_by IS NULL", consultant.id()) == 1);

        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'staff.temp_password_issued' AND target = $1 AND actor_id = $2",
                consultant.id().toString(), admin.id()));
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'staff.temp_password_changed' AND data->>'issued_by' = $1",
                admin.id().toString()));
        assertEquals(0, app.count("SELECT count(*) FROM audit_log WHERE strpos(data::text, $1) > 0 OR strpos(data::text, $2) > 0", temp, NEW_PASSWORD),
                "no password in the audit log");
        assertEquals(0, app.count("SELECT count(*) FROM notification_outbox WHERE strpos(body, $1) > 0", temp), "never texted");
    }

    @Test
    void anExpiredTemporaryPasswordIsRefused() throws Exception {
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Account admin = account("admin");
        Account consultant = account("consultant");
        String temp = (String) issue(admin, consultant).at("password");
        String token = (String) login(consultant.email(), temp).at("change_token");
        Sql.on(app.db, "UPDATE staff SET temp_password_expires_at = now() - interval '1 minute' WHERE id = $1", consultant.id()).update();
        assertEquals("temp_password_expired", login(consultant.email(), temp).code());
        assertEquals(401, login(consultant.email(), temp).status());
        assertEquals("temp_password_expired", change(token, NEW_PASSWORD).code());
    }

    @Test
    void eachActionReachesOnlyLowerRanks() throws Exception {
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Account dev = developer();
        Account admin = account("admin");
        Account other = account("admin");
        for (String action : List.of("temp-password", "sessions/revoke", "unlock")) {
            assertEquals(403, post(at(other.id(), action), admin.token(), null, STEP, admin.staff().stepup()).status(), "admin -> admin " + action);
            assertEquals(403, post(at(dev.id(), action), admin.token(), null, STEP, admin.staff().stepup()).status(), "admin -> developer " + action);
            assertEquals("self_service", post(at(admin.id(), action), admin.token(), null, STEP, admin.staff().stepup()).code(), "self " + action);
            assertEquals("self_service", post(at(dev.id(), action), dev.token(), null, STEP, dev.staff().stepup()).code(), "developer self " + action);
        }
        assertEquals(403, app.call("GET", at(dev.id(), "access"), admin.token(), null).status());
        assertEquals(404, post(at(UUID.randomUUID(), "unlock"), admin.token(), null).status());

        assertEquals("stepup_required", post(at(other.id(), "unlock"), dev.token(), null).code(), "admin rows: developer step-up");
        assertEquals(200, post(at(other.id(), "sessions/revoke"), dev.token(), null, STEP, dev.staff().stepup()).status());
        assertEquals("stepup_required", post(at(other.id(), "temp-password"), dev.token(), null).code());
        String step = dev.staff().stepup();
        Res toAdmin = post(at(other.id(), "temp-password"), dev.token(), null, STEP, step);
        assertEquals(200, toAdmin.status(), toAdmin.toString());
        assertEquals("stepup_required", post(at(other.id(), "temp-password"), dev.token(), null, STEP, step).code(), "single-use for admin targets");
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'owner.notice_skipped' AND target = $1", dev.id().toString()),
                "the owner hears of it (no phone here: the skip is kept)");
    }

    @Test
    void unlockClearsOnlyThatAccountsKeys() throws Exception {
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Account admin = account("admin");
        Account consultant = account("consultant");
        String tag = Long.toString(ThreadLocalRandom.current().nextLong(1_000_000, 9_999_999));
        String email = "u_" + tag + "%@example.com";
        String lookalike = "ux" + tag + "zz@example.com"; // matches the email as a LIKE pattern
        Sql.on(app.db, "UPDATE staff SET email = $2, failed_logins = 7 WHERE id = $1", consultant.id(), email).update();
        for (String key : List.of("staff:" + email, "staff-ip:10.0.0.1|" + email, "staff:" + lookalike, "staff-ip:10.0.0.1|" + lookalike,
                "staff-ip:10.0.0.2|x" + email)) {
            Sql.on(app.db, "INSERT INTO auth_lockouts (key, fails, locked_until, expires_at) VALUES ($1, 9, now() + interval '1 hour', now() + interval '2 hours')",
                    key).update();
        }
        assertEquals(true, app.call("GET", at(consultant.id(), "access"), admin.token(), null).at("locked"));
        Res r = post(at(consultant.id(), "unlock"), admin.token(), null);
        assertEquals(200, r.status(), r.toString());
        assertEquals(0, app.count("SELECT count(*) FROM auth_lockouts WHERE key IN ($1, $2)", "staff:" + email, "staff-ip:10.0.0.1|" + email));
        assertEquals(3, app.count("SELECT count(*) FROM auth_lockouts WHERE key IN ($1, $2, $3)", "staff:" + lookalike, "staff-ip:10.0.0.1|" + lookalike,
                "staff-ip:10.0.0.2|x" + email), "other accounts keep their locks");
        assertEquals(0, app.count("SELECT failed_logins FROM staff WHERE id = $1", consultant.id()));
        assertEquals(false, app.call("GET", at(consultant.id(), "access"), admin.token(), null).at("locked"));
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'staff.unlocked' AND target = $1", consultant.id().toString()));
    }

    @Test
    void revokeEndsEverySession() throws Exception {
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Account admin = account("admin");
        Account consultant = account("consultant");
        int before = epoch(consultant.id());
        assertEquals(200, post(at(consultant.id(), "sessions/revoke"), admin.token(), null).status());
        assertEquals(before + 1, epoch(consultant.id()));
        assertEquals(401, app.call("GET", "/v1/admin/me/mfa", consultant.token(), null).status());
    }

    @Test
    void rolesAreTheDevelopers() throws Exception {
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Account dev = developer();
        Account admin = account("admin");
        Account consultant = account("consultant");
        String path = at(consultant.id(), "role");
        assertEquals(403, app.call("PUT", path, admin.token(), Json.obj("role", "admin"), STEP, admin.staff().stepup()).status());
        assertEquals("owner_phone_required", app.call("PUT", path, dev.token(), Json.obj("role", "admin"), STEP, dev.staff().stepup()).code());
        Sql.on(app.db, "UPDATE staff SET alert_phone = '01099990000' WHERE id = $1", dev.id()).update();
        assertEquals("invalid_role", app.call("PUT", path, dev.token(), Json.obj("role", "owner"), STEP, dev.staff().stepup()).code());
        Res up = app.call("PUT", path, dev.token(), Json.obj("role", "admin"), STEP, dev.staff().stepup());
        assertEquals(200, up.status(), up.toString());
        assertEquals("admin", Sql.on(app.db, "SELECT role FROM staff WHERE id = $1", consultant.id()).query(String.class).single());
        assertEquals(1, epoch(consultant.id()), "the change ends the sessions");
        assertEquals("self_service", app.call("PUT", at(dev.id(), "role"), dev.token(), Json.obj("role", "consultant"), STEP, dev.staff().stepup()).code());
    }

    @Test
    void anAdminResetsAConsultantsFactorsOnlyWithTheSwitchOn() throws Exception {
        Account admin = account("admin");
        Account other = account("admin");
        Account consultant = account("consultant");
        String path = at(consultant.id(), "mfa/reset");
        assertEquals(403, post(path, admin.token(), null, STEP, admin.staff().stepup()).status(), "off: the developer's");
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        assertEquals(403, post(path, consultant.token(), null).status(), "asked before the reset, which ends the consultant's sessions");
        assertEquals("stepup_required", post(path, admin.token(), null).code());
        assertEquals(200, post(path, admin.token(), null, STEP, admin.staff().stepup()).status());
        assertEquals(403, post(at(other.id(), "mfa/reset"), admin.token(), null, STEP, admin.staff().stepup()).status(), "admins stay the developer's");
        assertEquals(401, post(path, consultant.token(), null).status(), "the reset ended every session of the account");
    }

    private static long skipped(String kind, UUID target, String reason) {
        return app.count("SELECT count(*) FROM audit_log WHERE action = $1 AND target = $2 AND data->>'reason' = $3", kind + "_skipped", target.toString(), reason);
    }

    @Test
    void aNoticeThatCannotGoOutIsAudited() throws Exception {
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Account admin = account("admin");
        Account consultant = account("consultant");
        assertEquals(200, issue(admin, consultant).status());
        assertEquals(1, skipped("staff.temp_password_notice", consultant.id(), "no_phone"));
        Sql.on(app.db, "UPDATE staff SET phone = '01055550000' WHERE id = $1", consultant.id()).update();
        assertEquals(200, issue(admin, consultant).status());
        assertEquals(1, skipped("staff.temp_password_notice", consultant.id(), "not_queued"), "no text provider outside dev mode");
        assertEquals(200, post(at(consultant.id(), "mfa/reset"), admin.token(), null, STEP, admin.staff().stepup()).status());
        assertEquals(1, skipped("staff.mfa_reset_notice", consultant.id(), "not_queued"), "an admin's factor reset tells the holder too");
    }

    @Test
    void aFailedAuditKeepsTheOldPassword() throws Exception {
        Features.set(app.db, Features.ACCOUNT_CONTROL, true);
        Account admin = account("admin");
        Account consultant = account("consultant");
        // Refuse only this account's issue row, so other classes sharing the database are untouched.
        app.db.sql("CREATE FUNCTION j7a_refuse_audit() RETURNS trigger LANGUAGE plpgsql AS $f$ BEGIN"
                + " IF NEW.action = 'staff.temp_password_issued' AND NEW.target = '" + consultant.id() + "' THEN RAISE EXCEPTION 'refused'; END IF;"
                + " RETURN NEW; END $f$").update();
        app.db.sql("CREATE TRIGGER j7a_refuse_audit BEFORE INSERT ON audit_log FOR EACH ROW EXECUTE FUNCTION j7a_refuse_audit()").update();
        int before = epoch(consultant.id());
        try {
            assertEquals(500, issue(admin, consultant).status());
        } finally {
            app.db.sql("DROP TRIGGER j7a_refuse_audit ON audit_log").update();
            app.db.sql("DROP FUNCTION j7a_refuse_audit()").update();
        }
        assertEquals(before, epoch(consultant.id()), "sessions kept");
        assertEquals(200, login(consultant.email(), PASSWORD).status(), "the password was not replaced without its record");
    }

    @Test
    void theSwitchWaitsForTheDevelopersOwnCycle() throws Exception {
        Account dev = developer();
        Account consultant = account("consultant");
        String put = "/v1/admin/features/" + Features.ACCOUNT_CONTROL;
        assertEquals("selftest_required", app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.staff().stepup()).code());
        String temp = (String) issue(dev, consultant).at("password");
        String token = (String) login(consultant.email(), temp).at("change_token");
        assertNotEquals(null, token);
        assertEquals("selftest_required", app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.staff().stepup()).code(),
                "issued is not enough: the account sets its own");
        assertEquals(200, change(token, NEW_PASSWORD).status());
        assertEquals(200, app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.staff().stepup()).status());
        assertTrue(Features.on(app.db, Features.ACCOUNT_CONTROL));
        assertFalse(app.count("SELECT count(*) FROM audit_log WHERE action = 'staff.temp_password_changed' AND actor_id = $1", consultant.id()) == 0);
    }
}
