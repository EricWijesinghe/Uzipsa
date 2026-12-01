package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callOwner;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/staff_stepup.rs — password-only staff sign-in and the password step-up for sensitive actions.
 * The Rust tests aim at the customer ledger export (money phase); here the sensitive admin route is the owner claim,
 * which runs the same require_recent_stepup after a live admin check and needs no owner, so every assertion holds
 * unchanged on both servers.
 */
class StaffStepUpTest extends AuthSuite {
    static final String PASSWORD = "staff-password-123";
    /** A sensitive admin route behind the step-up. */
    static final String SENSITIVE = "/v1/admin/owner/claim";

    static UUID insert(String email, String role) {
        return Common.one("INSERT INTO staff (email, name, password_hash, role) VALUES ($1, 'Test', $2, $3) RETURNING id", email, Common.hashPassword(PASSWORD), role);
    }

    private Common.Res login(String email, String password) {
        return call(app, "POST", "/v1/auth/staff/login", null, Map.of("email", email, "password", password));
    }

    private String signedIn(String email) {
        Common.Res b = login(email, PASSWORD);
        assertEquals(200, b.status(), b.toString());
        return b.str("access_token");
    }

    private Common.Res stepUp(String token, String password) {
        return callOwner(app, "POST", "/v1/auth/staff/step-up", token, null, Map.of("password", password));
    }

    @Test
    void passwordAloneSignsInEvenForRowsEnrolledBeforeTheChange() {
        UUID id = insert("old-admin@test.local", "admin");
        // Live databases still hold a second factor for every enrolled staff member.
        Common.exec("UPDATE staff SET totp_enabled_at = now(), totp_secret = 'x', recovery_confirmed_at = now() WHERE id = $1", id);
        Common.Res b = login("old-admin@test.local", PASSWORD);
        assertEquals(200, b.status(), b.toString());
        assertTrue(b.body().get("access_token").isString() && b.body().get("refresh_token").isString(), "tokens at once: " + b);
        assertFalse(b.body().has("mfa_required") || b.body().has("mfa_token"), b.toString());
        Common.Res r = call(app, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", b.str("refresh_token")));
        assertEquals(200, r.status(), "refresh no longer depends on the old flag: " + r);
    }

    @Test
    void newStaffSignInWithoutAnyEnrolment() {
        insert("new-consultant@test.local", "consultant");
        Common.Res b = login("new-consultant@test.local", PASSWORD);
        assertEquals(200, b.status(), b.toString());
        assertTrue(b.body().get("access_token").isString(), b.toString());
        assertEquals("staff_consultant", b.str("role"));
        assertEquals(false, b.body().get("is_new").asBoolean());
    }

    @Test
    void oldSecondFactorRoutesAreGone() {
        insert("gone@test.local", "admin");
        String token = signedIn("gone@test.local");
        for (String path : new String[] {"/v1/auth/staff/mfa/enrol", "/v1/auth/staff/mfa/enrol/confirm", "/v1/auth/staff/mfa/verify"}) {
            assertEquals(404, call(app, "POST", path, null, Map.of("mfa_token", "x", "code", "123456")).status(), path);
        }
        for (String path : new String[] {"/v1/auth/staff/mfa/step-up", "/v1/admin/me/recovery-codes", "/v1/admin/me/recovery-codes/confirm"}) {
            assertEquals(404, callOwner(app, "POST", path, token, null, Map.of("code", "123456")).status(), path);
        }
        int st = callOwner(app, "POST", "/v1/admin/host/jobs/" + UUID.randomUUID() + "/approve", token, null, Map.of("code", "123456")).status();
        assertTrue(st == 404 || st == 405, String.valueOf(st));
    }

    @Test
    void sensitiveActionNeedsAStepUpByPassword() {
        insert("export@test.local", "admin");
        String token = signedIn("export@test.local");
        Common.Res b = callOwner(app, "POST", SENSITIVE, token, null, null);
        assertEquals("403 stepup_required", b.status() + " " + b.code(), b.toString());
        b = stepUp(token, "wrong-password-123");
        assertEquals("400 wrong_password", b.status() + " " + b.code(), b.toString());
        b = stepUp(token, PASSWORD);
        assertEquals(200, b.status(), b.toString());
        assertEquals(5, b.body().get("valid_minutes").asInt());
        String step = b.str("stepup_token");
        // Past the step-up the claim meets the permanent developer lock: the step-up itself was accepted.
        Common.Res claimed = callOwner(app, "POST", SENSITIVE, token, step, null);
        assertEquals("409 developer_guard_on", claimed.status() + " " + claimed.code(), claimed.toString());
        // The step-up token is not a session: it cannot stand in for the access token.
        assertEquals(401, callOwner(app, "GET", "/v1/admin/me/account", step, null, null).status());
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'staff.stepup'"));
    }

    @Test
    void wrongStepUpPasswordsCountTowardTheLock() {
        UUID id = insert("guess@test.local", "admin");
        String token = signedIn("guess@test.local");
        for (int i = 0; i < 5; i++) assertEquals(400, stepUp(token, "wrong-password-123").status());
        assertEquals(429, stepUp(token, PASSWORD).status(), "the right password waits out the lock from this address");
        assertEquals(429, login("guess@test.local", PASSWORD).status(), "sign-in shares the lock");
        assertEquals(5, Common.count("SELECT count(*) FROM audit_log WHERE action = 'staff.stepup_failed' AND actor_id = $1", id));
        assertEquals(1, Common.count("SELECT count(*) FROM ops_failures WHERE integration = 'auth_abuse' AND code = 'staff_lockout'"), "the guessing raises the alert");
        assertEquals(Boolean.FALSE, Common.one("SELECT locked_until IS NOT NULL FROM staff WHERE id = $1", id), "the account row itself is never locked");
    }

    /** Anyone can send wrong passwords for the developer's email; that must not keep the developer out from elsewhere. */
    @Test
    void wrongSignInsByAnOutsiderNeverLockTheDeveloperOut() {
        UUID id = insert("dev-target@test.local", "admin");
        Common.exec("UPDATE staff SET is_owner = FALSE WHERE is_owner");
        Common.makeOwner(id);
        for (int i = 0; i < 5; i++) assertEquals(401, login("dev-target@test.local", "wrong-password-123").status());
        assertEquals(429, login("dev-target@test.local", PASSWORD).status(), "the guessing address is held back");
        assertEquals(Boolean.FALSE, Common.one("SELECT locked_until IS NOT NULL FROM staff WHERE id = $1", id), "no lock on the account row");
        // The developer's own address has its own pair key; the account key only delays.
        Common.exec("DELETE FROM auth_lockouts WHERE starts_with(key, 'staff-ip:')");
        Common.Res b = login("dev-target@test.local", PASSWORD);
        assertEquals(200, b.status(), "the developer still signs in: " + b);
        String token = signedIn("dev-target@test.local");
        assertEquals(200, stepUp(token, PASSWORD).status(), "and still steps up");
    }

    @Test
    void aStepUpBelongsToOneCallerAndDiesWithTheSessions() {
        insert("a@test.local", "admin");
        UUID bId = insert("b@test.local", "admin");
        String a = signedIn("a@test.local");
        String b = signedIn("b@test.local");
        String aStep = stepUp(a, PASSWORD).str("stepup_token");
        Common.Res body = callOwner(app, "POST", SENSITIVE, b, aStep, null);
        assertEquals("403 stepup_required", body.status() + " " + body.code(), "A's step-up for B: " + body);

        String bStep = stepUp(b, PASSWORD).str("stepup_token");
        Common.exec("UPDATE staff SET session_epoch = session_epoch + 1 WHERE id = $1", bId);
        String fresh = Common.issueAccess(bId, "staff_admin", 1);
        body = callOwner(app, "POST", SENSITIVE, fresh, bStep, null);
        assertEquals("403 stepup_required", body.status() + " " + body.code(), "a step-up from before the sign-out: " + body);
    }

    @Test
    void aConsultantStepUpOpensNoAdminAction() {
        insert("consult-step@test.local", "consultant");
        String token = signedIn("consult-step@test.local");
        Common.Res body = stepUp(token, PASSWORD);
        assertEquals(200, body.status(), body.toString());
        assertEquals(403, callOwner(app, "POST", SENSITIVE, token, body.str("stepup_token"), null).status());
    }
}
