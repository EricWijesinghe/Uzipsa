package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callOwner;
import static malkkeum.contract.Common.one;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/owner_account.rs — the owner gate (live flag, then a password step-up), claim and transfer, alert number,
 * password, sign-out-everywhere, and the server-issued password reset.
 */
class OwnerAccountTest extends AuthSuite {
    static final String PASSWORD = "owner-password-123";
    static final String NEW_PASSWORD = "owner-password-456-new";
    static final String[] PHONE_CALL = {"PUT", "/v1/admin/me/alert-phone"};

    record Staff(UUID id, String token, String refresh) {}

    static UUID insertStaff(String email, String role, boolean isOwner) {
        return one("INSERT INTO staff (email, name, password_hash, role, is_owner) VALUES ($1, 'Test', $2, $3, $4) RETURNING id",
                email, Common.hashPassword(PASSWORD), role, isOwner);
    }

    private Common.Res passwordStep(String email, String password) {
        return call(app, "POST", "/v1/auth/staff/login", null, Map.of("email", email, "password", password));
    }

    /** An admin signed in with the password alone. */
    private Staff enrolled(String email, boolean isOwner) {
        UUID id = insertStaff(email, "admin", isOwner);
        Common.Res b = passwordStep(email, PASSWORD);
        assertEquals(200, b.status(), b.toString());
        return new Staff(id, b.str("access_token"), b.str("refresh_token"));
    }

    /** Enters the password again (POST /auth/staff/step-up) and returns the step-up token. */
    private String fresh(Staff s) {
        Common.Res b = callOwner(app, "POST", "/v1/auth/staff/step-up", s.token(), null, Map.of("password", PASSWORD));
        assertEquals(200, b.status(), b.toString());
        return b.str("stepup_token");
    }

    /** Gives an owner a sign-in phone; owner-power changes are refused without an SMS route (owner_phone_required). */
    private static void withPhone(UUID id) {
        Common.exec("UPDATE staff SET phone = $2 WHERE id = $1", id, String.format("010%08d", Math.floorMod(id.getLeastSignificantBits(), 100_000_000L)));
    }

    private static boolean isOwner(UUID id) { return Boolean.TRUE.equals(one("SELECT is_owner FROM staff WHERE id = $1", id)); }

    private Common.Res phone(String token, String step, String phone) { return callOwner(app, PHONE_CALL[0], PHONE_CALL[1], token, step, Map.of("phone", phone)); }

    @Test
    void nonOwnerAdminIsRefusedOnOwnerRoutes() {
        Staff staff = enrolled("plain@test.local", false);
        String code = fresh(staff);
        assertEquals(403, phone(staff.token(), code, "010-1234-5678").status(), "a step-up does not make a non-owner the owner");
        Common.Res b = phone(staff.token(), null, "010-1234-5678");
        assertEquals(403, b.status(), "a non-owner is refused before any password prompt: " + b);
        assertEquals("forbidden", b.code(), b.toString());
    }

    @Test
    void consultantCannotReadOwnerAccount() {
        UUID id = insertStaff("consult@test.local", "consultant", false);
        assertEquals(403, call(app, "GET", "/v1/admin/me/account", Common.issueAccess(id, "staff_consultant", 0), null).status());
    }

    @Test
    void ownerRequestNeedsAFreshStepUp() {
        Staff owner = enrolled("owner1@test.local", true);
        Common.Res b = phone(owner.token(), null, "010-1234-5678");
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "missing step-up: " + b);
        b = phone(owner.token(), "000000", "010-1234-5678");
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "an old-style code is not a step-up: " + b);
        b = phone(owner.token(), owner.token(), "010-1234-5678");
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "the access token's audience is the API, not step-up: " + b);
        String code = fresh(owner);
        assertEquals(200, phone(owner.token(), code, "010-1234-5678").status());
        // The token is spent by the first owner action: a second one needs a fresh password entry.
        b = phone(owner.token(), code, "010-1234-5678");
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "single use: " + b);
        assertEquals(200, phone(owner.token(), fresh(owner), "010-1234-5678").status());
    }

    @Test
    void ownerStepUpIsBurnedEvenWhenTheActionIsRefused() {
        Staff owner = enrolled("owner-burn@test.local", true);
        String code = fresh(owner);
        // A bad phone number is refused by the handler, but the token is already spent.
        assertEquals(400, phone(owner.token(), code, "12").status());
        Common.Res b = phone(owner.token(), code, "010-1234-5678");
        assertEquals("403 stepup_required", b.status() + " " + b.code(), b.toString());
    }

    @Test
    void nonOwnerSensitiveRoutesKeepAReusableStepUp() {
        Staff admin = enrolled("reuse-admin@test.local", false);
        String code = fresh(admin);
        for (int i = 0; i < 2; i++) {
            Common.Res b = callOwner(app, "GET", EXPORT, admin.token(), code, null);
            assertNotEquals("stepup_required", b.code(), "the export is not owner-only: " + b);
        }
    }

    @Test
    void demotedOwnerIsRefusedOnTheLiveFlag() {
        Staff owner = enrolled("owner4@test.local", true);
        Common.exec("UPDATE staff SET is_owner = FALSE WHERE id = $1", owner.id());
        assertEquals(403, phone(owner.token(), fresh(owner), "010-1234-5678").status(), "token still says admin, the row says no");
    }

    @Test
    void signOutEverywhereKillsTokensRefreshAndTheStepUp() {
        Staff owner = enrolled("owner5@test.local", true);
        String code = fresh(owner);
        assertEquals(200, callOwner(app, "POST", "/v1/admin/me/sign-out-all", owner.token(), code, null).status());
        assertEquals(401, call(app, "GET", "/v1/admin/me/account", owner.token(), null).status(), "access token from before the epoch bump");
        assertNotEquals(200, call(app, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", owner.refresh())).status(), "refresh token is revoked");
        String token = passwordStep("owner5@test.local", PASSWORD).str("access_token");
        Common.Res b = phone(token, code, "010-1234-5678");
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "a new session cannot reuse the step-up from before the sign-out: " + b);
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'owner.sessions_ended' AND actor_id = $1", owner.id()));
    }

    static final String EXPORT = "/v1/admin/finance/export/ledger?period=month&anchor=2026-01-15";

    @Test
    void signingOutOneDeviceEndsItsStepUpTokens() {
        Staff owner = enrolled("owner-logout@test.local", true);
        String code = fresh(owner);
        assertNotEquals("stepup_required", callOwner(app, "GET", EXPORT, owner.token(), code, null).code(), "the reusable step-up works before");
        assertEquals(200, call(app, "POST", "/v1/auth/logout", null, Map.of("refresh_token", owner.refresh())).status());
        assertEquals(401, call(app, "GET", "/v1/admin/me/account", owner.token(), null).status(), "the signed-out device's access token ends");
        String token = passwordStep("owner-logout@test.local", PASSWORD).str("access_token");
        Common.Res b = callOwner(app, "GET", EXPORT, token, code, null);
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "the reusable step-up ends with the sign-out: " + b);
        b = phone(token, code, "010-1234-5678");
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "so does the owner gate: " + b);
    }

    @Test
    void signingOutAnotherDeviceEndsItsStepUpAndKeepsTheOthersSignedIn() {
        Staff mobile = enrolled("two-devices@test.local", false);
        String code = fresh(mobile);
        Common.Res desk = passwordStep("two-devices@test.local", PASSWORD);
        Common.Res list = call(app, "GET", "/v1/auth/sessions", desk.str("access_token"), null);
        assertEquals(200, list.status(), list.toString());
        // Most recently refreshed first: the phone signed in before the desk.
        String phoneSession = list.body().path("sessions").path(1).path("session_id").asString();
        assertEquals(200, call(app, "DELETE", "/v1/auth/sessions/" + phoneSession, desk.str("access_token"), null).status());
        Common.Res renewed = call(app, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", desk.str("refresh_token")));
        assertEquals(200, renewed.status(), "the desk stays signed in: " + renewed);
        Common.Res b = callOwner(app, "GET", EXPORT, renewed.str("access_token"), code, null);
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "the phone's step-up ends with its session: " + b);
        assertNotEquals(200, call(app, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", mobile.refresh())).status(), "the phone is signed out");
    }

    @Test
    void nobodyClaimsTheDeveloperRoleThroughTheApi() {
        Staff first = enrolled("claim1@test.local", false);
        Staff second = enrolled("claim2@test.local", false);
        Common.Res b = callOwner(app, "POST", "/v1/admin/owner/claim", first.token(), fresh(first), null);
        assertEquals("409 developer_guard_on", b.status() + " " + b.code(), "even with no owner row: " + b);
        assertFalse(isOwner(first.id()));
        b = callOwner(app, "POST", "/v1/admin/owner/claim", second.token(), fresh(second), null);
        assertEquals("409 developer_guard_on", b.status() + " " + b.code(), b.toString());
        assertFalse(isOwner(second.id()));
    }

    @Test
    void claimNeedsTheClaimantsOwnStepUp() {
        Staff claimant = enrolled("noclaim@test.local", false);
        Staff other = enrolled("other-claim@test.local", false);
        Common.Res b = callOwner(app, "POST", "/v1/admin/owner/claim", claimant.token(), null, null);
        assertEquals("403 stepup_required", b.status() + " " + b.code(), b.toString());
        b = callOwner(app, "POST", "/v1/admin/owner/claim", claimant.token(), fresh(other), null);
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "another admin's step-up does not count: " + b);
        assertFalse(isOwner(claimant.id()));
    }

    @Test
    void transferNeedsTheOwnerStepUpAndAnActiveAdmin() {
        Staff owner = enrolled("from@test.local", true);
        withPhone(owner.id());
        Staff target = enrolled("to@test.local", false);
        UUID consultant = insertStaff("consultant-target@test.local", "consultant", false);
        String code = fresh(owner);
        assertEquals(400, callOwner(app, "POST", "/v1/admin/owner/transfer", owner.token(), code, Map.of("to", owner.id().toString(), "confirm", "from@test.local")).status(),
                "cannot transfer to self");
        Common.Res b = callOwner(app, "POST", "/v1/admin/owner/transfer", owner.token(), null, Map.of("to", target.id().toString(), "confirm", "to@test.local"));
        assertEquals("403 stepup_required", b.status() + " " + b.code(), b.toString());
        b = callOwner(app, "POST", "/v1/admin/owner/transfer", owner.token(), code, Map.of("to", consultant.toString(), "confirm", "consultant-target@test.local"));
        assertEquals("400 owner_target_invalid", b.status() + " " + b.code(), b.toString());
        assertEquals(422, callOwner(app, "POST", "/v1/admin/owner/transfer", owner.token(), fresh(owner), Map.of("to", target.id().toString())).status(),
                "the typed confirmation is required");
        b = callOwner(app, "POST", "/v1/admin/owner/transfer", owner.token(), fresh(owner), Map.of("to", target.id().toString(), "confirm", "someone@test.local"));
        assertEquals("400 owner_confirm_mismatch", b.status() + " " + b.code(), b.toString());
        assertTrue(isOwner(owner.id()), "nothing changed");
        // An old console still sends the new owner's code: it is ignored. The refused target spent the last step-up.
        code = fresh(owner);
        b = callOwner(app, "POST", "/v1/admin/owner/transfer", owner.token(), code, Map.of("to", target.id().toString(), "confirm", "TO@test.local", "code", "000000"));
        assertEquals(200, b.status(), b.toString());
        assertFalse(isOwner(owner.id()));
        assertTrue(isOwner(target.id()));
        assertEquals(403, phone(owner.token(), code, "010-1234-5678").status(), "the old owner is out");
    }

    @Test
    void alertPhoneIsValidatedMaskedAndToldToTheOldNumber() {
        Staff owner = enrolled("phone@test.local", true);
        String code = fresh(owner);
        assertEquals(400, phone(owner.token(), code, "123").status());
        Common.Res b = phone(owner.token(), fresh(owner), "010-1234-5678");
        assertEquals(200, b.status(), b.toString());
        assertEquals("010-****-5678", b.str("alert_phone_masked"));
        // Second change: the number being replaced gets the SMS (dev mode only logs it, so this passes).
        assertEquals(200, phone(owner.token(), fresh(owner), "010-9999-0000").status());
        Common.Res account = call(app, "GET", "/v1/admin/me/account", owner.token(), null);
        assertEquals(200, account.status());
        assertEquals("010-****-0000", account.str("alert_phone_masked"));
        assertTrue(account.body().get("is_owner").asBoolean());
        assertFalse(account.body().has("two_factor_enrolled"), account.toString());
        assertFalse(account.body().has("recovery_confirmed"), account.toString());
        assertEquals("developer", account.str("rank"));
        assertEquals(List.of("active_sessions", "alert_phone_masked", "id", "is_owner", "owner_exists", "rank"),
                new java.util.TreeSet<>(account.body().propertyNames()).stream().toList());
    }

    @Test
    void passwordChangeNeedsTheCurrentPasswordAndEndsSessions() {
        Staff owner = enrolled("pw@test.local", true);
        Staff plain = enrolled("pw-plain@test.local", false);
        Map<String, Object> good = Map.of("current_password", PASSWORD, "new_password", NEW_PASSWORD);
        assertEquals(403, callOwner(app, "POST", "/v1/admin/me/password", plain.token(), null, good).status(), "owner only");
        Common.Res b = callOwner(app, "POST", "/v1/admin/me/password", owner.token(), null, Map.of("current_password", "not-the-one-123", "new_password", NEW_PASSWORD));
        assertEquals("400 wrong_password", b.status() + " " + b.code(), b.toString());
        // The current password is the re-entry: no step-up token is needed.
        b = callOwner(app, "POST", "/v1/admin/me/password", owner.token(), null, good);
        assertEquals(200, b.status(), b.toString());
        assertEquals(401, call(app, "GET", "/v1/admin/me/account", owner.token(), null).status(), "the session that changed the password ends too");
        assertEquals(401, passwordStep("pw@test.local", PASSWORD).status(), "old password is dead");
        b = passwordStep("pw@test.local", NEW_PASSWORD);
        assertEquals(200, b.status(), b.toString());
        assertTrue(b.body().get("access_token").isString(), "the new password signs in straight away: " + b);
    }

    private static Map<String, Object> reset(String email, String code, String newPassword) {
        return Map.of("email", email, "code", code, "new_password", newPassword);
    }

    /**
     * owner::issue_reset_code as `api owner-reset` runs it: earlier unused codes voided, the hash stored. The code text
     * uses the same alphabet and grouping (RFC 4648 base32 of 10 random bytes).
     */
    private static String issueResetCode(UUID staff) {
        byte[] b = new byte[10];
        new java.security.SecureRandom().nextBytes(b);
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        StringBuilder raw = new StringBuilder();
        long bits = 0;
        int n = 0;
        for (byte x : b) {
            bits = (bits << 8) | (x & 0xff);
            n += 8;
            while (n >= 5) {
                raw.append(alphabet.charAt((int) (bits >> (n - 5)) & 31));
                n -= 5;
            }
        }
        String code = String.join("-", raw.substring(0, 4), raw.substring(4, 8), raw.substring(8, 12), raw.substring(12, 16));
        Common.exec("UPDATE owner_reset_codes SET used_at = now() WHERE staff_id = $1 AND used_at IS NULL", staff);
        Common.exec("INSERT INTO owner_reset_codes (staff_id, code_hash, expires_at) VALUES ($1, $2, now() + make_interval(mins => $3))",
                staff, Common.sha256Hex(code.replace("-", "")), 60);
        return code;
    }

    @Test
    void resetCodeSetsANewPasswordOnceAndEndsSessions() {
        Staff owner = enrolled("lost@test.local", true);
        withPhone(owner.id());
        String code = issueResetCode(owner.id());
        Common.exec("UPDATE staff SET locked_until = now() + interval '15 minutes', failed_logins = 3 WHERE id = $1", owner.id());
        Common.Res b = call(app, "POST", "/v1/auth/staff/owner-reset", null, reset("lost@test.local", code, "short"));
        assertEquals("400 weak_password", b.status() + " " + b.code(), b.toString());
        b = call(app, "POST", "/v1/auth/staff/owner-reset", null, reset("lost@test.local", code.toLowerCase().replace("-", " "), NEW_PASSWORD));
        assertEquals(200, b.status(), "case, spaces and dashes do not matter: " + b);
        assertTrue(isOwner(owner.id()), "owner keeps the role");
        assertEquals(401, call(app, "GET", "/v1/admin/me/account", owner.token(), null).status(), "every session ends");
        assertNotEquals(200, call(app, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", owner.refresh())).status(), "refresh token is revoked");
        assertEquals(400, call(app, "POST", "/v1/auth/staff/owner-reset", null, reset("lost@test.local", code, "another-password-789")).status(), "the code is single use");
        assertEquals(401, passwordStep("lost@test.local", PASSWORD).status(), "the old password is dead");
        b = passwordStep("lost@test.local", NEW_PASSWORD);
        assertEquals(200, b.status(), "the lock is cleared and the new password signs in with no second step: " + b);
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'owner.password_reset' AND actor_id = $1", owner.id()), "audited");
    }

    @Test
    void resetCodeClearsTheSignInLockout() {
        Staff owner = enrolled("locked@test.local", true);
        withPhone(owner.id());
        assertEquals(401, passwordStep("locked@test.local", "wrong-password-000").status());
        // Lock the keys that failure wrote (the server's own view of this client's address) for an hour.
        Common.exec("UPDATE auth_lockouts SET fails = 20, locked_until = now() + interval '1 hour', expires_at = now() + interval '2 hours'");
        Common.exec("INSERT INTO auth_lockouts (key, fails, locked_until, expires_at) VALUES ('staff:other@test.local', 20, now() + interval '1 hour', now() + interval '2 hours')");
        long locked = Common.count("SELECT count(*) FROM auth_lockouts WHERE key = 'staff:locked@test.local' OR (key LIKE 'staff-ip:%' AND key LIKE '%|locked@test.local')");
        assertEquals(2, locked, "the failure wrote the pair and the account key");
        assertEquals(429, passwordStep("locked@test.local", PASSWORD).status(), "locked out before the reset");
        Common.Res b = call(app, "POST", "/v1/auth/staff/owner-reset", null, reset("locked@test.local", issueResetCode(owner.id()), NEW_PASSWORD));
        assertEquals(200, b.status(), b.toString());
        b = passwordStep("locked@test.local", NEW_PASSWORD);
        assertEquals(200, b.status(), "the new password signs in at once: " + b);
        assertEquals(1, Common.count("SELECT count(*) FROM auth_lockouts WHERE key LIKE 'staff%'"), "only another account's lockout is left");
    }

    @Test
    void wrongExpiredOrForeignResetCodesAllFailTheSameWay() {
        Staff owner = enrolled("late@test.local", true);
        withPhone(owner.id());
        Staff plain = enrolled("notowner@test.local", false);
        String code = issueResetCode(owner.id());
        Common.exec("UPDATE owner_reset_codes SET expires_at = now() - interval '1 second' WHERE staff_id = $1", owner.id());
        String plainCode = issueResetCode(plain.id());
        String[][] cases = {{"late@test.local", code, "expired"}, {"late@test.local", "AAAA-AAAA-AAAA-AAAA", "wrong code"},
            {"nobody@test.local", "AAAA-AAAA-AAAA-AAAA", "unknown email"}, {"notowner@test.local", plainCode, "not the owner"}};
        for (String[] c : cases) {
            Common.Res b = call(app, "POST", "/v1/auth/staff/owner-reset", null, reset(c[0], c[1], NEW_PASSWORD));
            assertEquals("400 reset_code_invalid", b.status() + " " + b.code(), c[2] + ": " + b);
        }
        assertEquals(200, passwordStep("late@test.local", PASSWORD).status(), "a failed attempt changes nothing");
    }

    @Test
    void repeatedWrongResetCodesLockOut() {
        Staff owner = enrolled("guess@test.local", true);
        withPhone(owner.id());
        String code = issueResetCode(owner.id());
        int last = 200;
        for (int i = 0; i < 12 && last != 429; i++) {
            last = call(app, "POST", "/v1/auth/staff/owner-reset", null, reset("guess@test.local", "AAAA-AAAA-AAAA-AAAA", NEW_PASSWORD)).status();
        }
        assertEquals(429, last, "guessing is counted");
        assertEquals(429, call(app, "POST", "/v1/auth/staff/owner-reset", null, reset("guess@test.local", code, NEW_PASSWORD)).status(),
                "even the right code waits out the lockout");
    }

    @Test
    void setupMarksTheFirstAdminAsOwner() {
        // routes::setup::ensure_setup_code(db, Some("OWNERSET2026"), None) on an install with no staff.
        Common.exec("INSERT INTO settings (key, value) VALUES ('setup_code', $1::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                "{\"at\": " + Instant.now().getEpochSecond() + ", \"code\": \"OWNERSET2026\"}");
        Common.Res b = call(app, "POST", "/v1/setup/admin", null,
                Map.of("code", "OWNERSET2026", "email", "first@test.local", "name", "First", "password", "Dahae-first-owner-2026"));
        assertEquals(200, b.status(), b.toString());
        assertEquals(Boolean.TRUE, one("SELECT is_owner FROM staff WHERE email = 'first@test.local'"));
        assertNull(one("SELECT value FROM settings WHERE key = 'setup_code'"), "the code is spent");
        b = call(app, "POST", "/v1/setup/admin", null, Map.of("code", "OWNERSET2026", "email", "second@test.local", "name", "Second", "password", "Dahae-first-owner-2026"));
        assertEquals("409 already_set_up", b.status() + " " + b.code(), b.toString());
    }

    @Test
    void ownerCannotBeDeactivatedByAnotherAdmin() {
        Staff owner = enrolled("keep-owner@test.local", true);
        Staff other = enrolled("other-admin@test.local", false);
        Common.Res b = call(app, "POST", "/v1/admin/staff/" + owner.id() + "/active", other.token(), Map.of("active", false));
        assertEquals("403 forbidden", b.status() + " " + b.code(), "an admin never acts on the developer: " + b);
        assertEquals(Boolean.TRUE, one("SELECT active FROM staff WHERE id = $1", owner.id()), "the owner stays active");
        assertTrue(isOwner(owner.id()));
    }

    @Test
    void makingAnAdminNeedsTheOwnerStepUp() {
        Staff owner = enrolled("make-owner@test.local", true);
        withPhone(owner.id());
        Staff plain = enrolled("make-plain@test.local", false);
        Map<String, Object> newAdmin = Map.of("email", "new-admin@test.local", "name", "New Admin", "role", "admin", "password", "Dahae-new-admin-2026");
        assertEquals(403, call(app, "POST", "/v1/admin/staff", plain.token(), newAdmin).status());
        Common.Res b = callOwner(app, "POST", "/v1/admin/staff", owner.token(), null, newAdmin);
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "no step-up: " + b);
        b = callOwner(app, "POST", "/v1/admin/staff", owner.token(), fresh(owner), newAdmin);
        assertEquals(200, b.status(), b.toString());
        b = call(app, "POST", "/v1/admin/staff", plain.token(), Map.of("email", "consult-new@test.local", "name", "Consult", "role", "consultant", "password", "Dahae-consult-2026"));
        assertEquals(200, b.status(), "consultants need no owner step-up: " + b);
        b = call(app, "POST", "/v1/admin/staff", plain.token(), Map.of("email", "x@test.local", "name", "X", "role", "consultant", "password", "Dahae-consult-2026", "extra", 1));
        assertEquals(422, b.status(), "deny_unknown_fields: " + b);
        Common.Res list = call(app, "GET", "/v1/admin/staff", plain.token(), null);
        assertEquals(200, list.status(), list.toString());
        assertEquals(4, list.body().size());
    }

    @Test
    void ownerPasswordResetIsRefusedToOthersAndNeedsTheOwnerStepUp() {
        Staff owner = enrolled("reset-owner@test.local", true);
        Staff other = enrolled("reset-other@test.local", false);
        Common.exec("UPDATE staff SET phone = '01099990000' WHERE id = $1", owner.id());
        String uri = "/v1/admin/staff/" + owner.id() + "/password-reset";
        assertEquals(403, call(app, "POST", uri, other.token(), Map.of("channel", "sms")).status());
        Common.Res b = callOwner(app, "POST", uri, owner.token(), null, Map.of("channel", "sms"));
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "no step-up: " + b);
        b = callOwner(app, "POST", uri, owner.token(), fresh(owner), Map.of("channel", "sms"));
        assertEquals(200, b.status(), b.toString());
    }

    @Test
    void anInactiveDeveloperRowIsNotClaimedEither() {
        Staff old = enrolled("old-owner@test.local", true);
        Staff heir = enrolled("heir@test.local", false);
        Common.exec("UPDATE staff SET active = FALSE WHERE id = $1", old.id());
        Common.Res b = callOwner(app, "POST", "/v1/admin/owner/claim", heir.token(), fresh(heir), null);
        assertEquals("409 developer_guard_on", b.status() + " " + b.code(), b.toString());
        assertFalse(isOwner(heir.id()));
        assertEquals(Boolean.TRUE, one("SELECT is_owner FROM staff WHERE id = $1", old.id()), "the server shell (owner-reset) recovers it");
    }

    @Test
    void liveCheckRefusesAStaffTokenFromBeforeSignOut() {
        Staff owner = enrolled("ws-owner@test.local", true);
        assertEquals(200, call(app, "GET", "/v1/auth/sessions", owner.token(), null).status(), "a live session passes");
        assertEquals(200, callOwner(app, "POST", "/v1/admin/me/sign-out-all", owner.token(), fresh(owner), null).status());
        assertEquals(401, call(app, "GET", "/v1/auth/sessions", owner.token(), null).status(), "the old token is refused");
    }

    @Test
    void adminInviteNeedsTheOwnerStepUpAndAConsultantInviteDoesNot() {
        Staff owner = enrolled("invite-owner@test.local", true);
        Staff plain = enrolled("invite-plain@test.local", false);
        Map<String, Object> adminInvite = Map.of("email", "invite-admin@test.local", "name", "Admin", "phone", "01055556666", "role", "admin", "channel", "copy");
        Common.Res b = callOwner(app, "POST", "/v1/admin/staff/invite", owner.token(), null, adminInvite);
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "admin invite without step-up: " + b);
        b = callOwner(app, "POST", "/v1/admin/staff/invite", owner.token(), fresh(owner), adminInvite);
        assertEquals(200, b.status(), b.toString());
        b = call(app, "POST", "/v1/admin/staff/invite", plain.token(),
                Map.of("email", "invite-consult@test.local", "name", "Consult", "phone", "01077778888", "role", "consultant", "channel", "copy"));
        assertEquals(200, b.status(), "consultant invite needs no step-up: " + b);
    }

    @Test
    void reactivatingAnAdminNeedsTheOwnerStepUp() {
        Staff owner = enrolled("revive-owner@test.local", true);
        withPhone(owner.id());
        Staff plain = enrolled("revive-plain@test.local", false);
        UUID removed = insertStaff("revive-removed@test.local", "admin", false);
        UUID consultant = insertStaff("revive-consultant@test.local", "consultant", false);
        for (UUID id : List.of(removed, consultant)) Common.exec("UPDATE staff SET active = FALSE WHERE id = $1", id);
        Map<String, Object> on = Map.of("active", true);
        String uri = "/v1/admin/staff/" + removed + "/active";
        assertEquals(403, call(app, "POST", uri, plain.token(), on).status());
        Common.Res b = callOwner(app, "POST", uri, owner.token(), null, on);
        assertEquals("403 stepup_required", b.status() + " " + b.code(), "no step-up: " + b);
        assertEquals(Boolean.FALSE, one("SELECT active FROM staff WHERE id = $1", removed), "still off");
        assertEquals(200, callOwner(app, "POST", uri, owner.token(), fresh(owner), on).status());
        assertEquals(200, call(app, "POST", "/v1/admin/staff/" + consultant + "/active", plain.token(), on).status(), "a consultant needs no step-up");
        assertEquals(403, call(app, "POST", uri, plain.token(), Map.of("active", false)).status(), "an admin never switches another admin off");
        assertEquals(200, callOwner(app, "POST", uri, owner.token(), fresh(owner), Map.of("active", false)).status(), "the developer does");
    }

    @Test
    void ownerPowerChangesTextTheOwnerOnBothNumbersOnce() {
        Staff owner = enrolled("notify-owner@test.local", true);
        Staff target = enrolled("notify-target@test.local", false);
        Common.exec("UPDATE staff SET phone = '01011112222', alert_phone = '01011112222' WHERE id = $1", owner.id());
        assertEquals(200, callOwner(app, "POST", "/v1/admin/owner/transfer", owner.token(), fresh(owner),
                Map.of("to", target.id().toString(), "confirm", "notify-target@test.local")).status());
        List<List<Object>> texts = Common.rows("SELECT phone, kind, channel, body FROM notification_outbox WHERE kind = 'owner.notice' ORDER BY id");
        assertEquals(List.of(List.of("01011112222", "owner.notice", "sms", "개발자 권한을 다른 관리자에게 넘겼어요. 본인이 하지 않았다면 바로 확인하세요.")), texts,
                "the same number on file twice is texted once");
    }

    /**
     * rust: an_owner_without_a_phone_has_the_skipped_text_audited, through an owner action that texts the owner and is
     * not refused without a phone (the password change; owner-power changes answer owner_phone_required).
     */
    @Test
    void anOwnerWithoutAPhoneHasTheSkippedTextAudited() {
        Staff owner = enrolled("nophone-owner@test.local", true);
        Common.exec("UPDATE staff SET phone = NULL, alert_phone = NULL WHERE id = $1", owner.id());
        String texts = "SELECT count(*) FROM notification_outbox WHERE kind = 'owner.notice'";
        long before = Common.count(texts);
        assertEquals(200, callOwner(app, "POST", "/v1/admin/me/password", owner.token(), null,
                Map.of("current_password", PASSWORD, "new_password", NEW_PASSWORD)).status());
        assertEquals(1L, Common.count("SELECT count(*) FROM audit_log WHERE action = 'owner.notice_skipped' AND target = $1 AND actor_role = 'system' AND data->>'kind' = 'owner.notice'",
                owner.id().toString()), "one audit row for the skipped text");
        assertEquals(0L, Common.count(texts) - before, "no text was queued");
    }

    @Test
    void ownerPowerChangesNeedAnSmsRouteOnFile() {
        Staff owner = enrolled("no-phone-owner@test.local", true);
        Map<String, Object> newAdmin = Map.of("email", "gated-admin@test.local", "name", "Gated", "role", "admin", "password", "Dahae-gated-admin-2026");
        String code = fresh(owner);
        Common.Res b = callOwner(app, "POST", "/v1/admin/staff", owner.token(), code, newAdmin);
        assertEquals("409 owner_phone_required", b.status() + " " + b.code(), "no phone: " + b);
        b = callOwner(app, "POST", "/v1/admin/staff", owner.token(), code, newAdmin);
        assertEquals(403, b.status(), "the refused action spent the step-up too: " + b);
        // A sign-in phone is an SMS route too (an alert phone is the other one).
        withPhone(owner.id());
        b = callOwner(app, "POST", "/v1/admin/staff", owner.token(), fresh(owner), newAdmin);
        assertEquals(200, b.status(), b.toString());
    }

    /** The other owner-power changes give the same refusal (Rust's tests cover make-admin and the reset). */
    @Test
    void everyOwnerPowerChangeWaitsForAnOwnerPhone() {
        Staff owner = enrolled("gate-all-owner@test.local", true);
        Staff target = enrolled("gate-all-target@test.local", false);
        UUID removed = insertStaff("gate-all-removed@test.local", "admin", false);
        Common.exec("UPDATE staff SET active = FALSE WHERE id = $1", removed);
        Common.Res b = callOwner(app, "POST", "/v1/admin/owner/transfer", owner.token(), fresh(owner),
                Map.of("to", target.id().toString(), "confirm", "gate-all-target@test.local"));
        assertEquals("409 owner_phone_required", b.status() + " " + b.code(), "transfer: " + b);
        b = callOwner(app, "POST", "/v1/admin/staff/" + removed + "/active", owner.token(), fresh(owner), Map.of("active", true));
        assertEquals("409 owner_phone_required", b.status() + " " + b.code(), "reactivate: " + b);
        b = callOwner(app, "POST", "/v1/admin/settlements/payouts/" + UUID.randomUUID() + "/not-sent", owner.token(), fresh(owner), null);
        assertEquals("409 owner_phone_required", b.status() + " " + b.code(), "payout not sent: " + b);
        assertTrue(isOwner(owner.id()), "nothing changed");
        assertEquals(Boolean.FALSE, one("SELECT active FROM staff WHERE id = $1", removed), "still off");
        // An alert phone alone is enough.
        Common.exec("UPDATE staff SET alert_phone = '01012340000' WHERE id = $1", owner.id());
        assertEquals(200, callOwner(app, "POST", "/v1/admin/staff/" + removed + "/active", owner.token(), fresh(owner), Map.of("active", true)).status());
    }

    @Test
    void ownerResetWorksWithoutAPhoneAndDoesNotNameTheOwner() {
        Staff owner = enrolled("reset-no-phone@test.local", true);
        Common.exec("UPDATE staff SET phone = NULL, alert_phone = NULL WHERE id = $1", owner.id());
        Common.Res wrong = call(app, "POST", "/v1/auth/staff/owner-reset", null, reset("reset-no-phone@test.local", "AAAA-BBBB-CCCC", NEW_PASSWORD));
        assertEquals("400 reset_code_invalid", wrong.status() + " " + wrong.code(), "the same answer as an unknown email: " + wrong);
        String code = issueResetCode(owner.id());
        Common.Res b = call(app, "POST", "/v1/auth/staff/owner-reset", null, reset("reset-no-phone@test.local", code, NEW_PASSWORD));
        assertEquals(200, b.status(), "the server-shell code alone recovers a developer with no phone: " + b);
    }
}
