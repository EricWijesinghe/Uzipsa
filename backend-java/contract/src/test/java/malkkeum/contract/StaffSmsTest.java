package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callOwner;
import static malkkeum.contract.Common.count;
import static malkkeum.contract.Common.one;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/staff_sms.rs — staff invites and SMS-code password resets: single use, expiry, guess limit, resend
 * cooldown and daily cap, role limits, and session revocation.
 */
class StaffSmsTest extends AuthSuite {
    static final String OLD = "old-staff-password-1";
    static final String NEW = "fresh-staff-password-2";
    static final String PHONE = "010-1234-5678";

    static UUID insert(String email, String role, String phone) {
        return one("INSERT INTO staff (email, name, password_hash, role, phone) VALUES ($1, 'Test', $2, $3, $4) RETURNING id",
                email, Common.hashPassword(OLD), role, phone == null ? null : Common.digits(phone));
    }

    /** A known code for the SMS just sent to phone (dev SMS only logs): the stored hash is replaced with this one. */
    static String knownCode(UUID staff, String phone) {
        String code = "246802";
        Common.exec("UPDATE staff_sms_codes SET code_hash = $1 WHERE staff_id = $2", Common.otpHash(Common.secret(), "staff:" + Common.digits(phone), code), staff);
        return code;
    }

    static String adminToken(UUID id) { return Common.issueAccess(id, "staff_admin", 0); }

    private Common.Res login(String email, String password) {
        return call(app, "POST", "/v1/auth/staff/login", null, Map.of("email", email, "password", password));
    }

    private Common.Res resetCode(String admin, UUID staff) {
        return call(app, "POST", "/v1/admin/staff/" + staff + "/password-reset", admin, Map.of("channel", "sms"));
    }

    private Common.Res redeem(String phone, String code, String password) {
        return call(app, "POST", "/v1/auth/staff/code/redeem", null, Map.of("phone", phone, "code", code, "password", password));
    }

    @Test
    void resetCodeSetsNewPasswordOnceAndSignsOutEverywhere() {
        UUID target = insert("consultant-reset@test.local", "consultant", PHONE);
        UUID admin = insert("admin-reset@test.local", "admin", null);
        Common.Res before = login("consultant-reset@test.local", OLD);
        String access = before.str("access_token");
        assertEquals(200, call(app, "POST", "/v1/realtime/ticket", access, null).status(), "the session works before the reset");
        Common.Res b = resetCode(adminToken(admin), target);
        assertEquals(200, b.status(), b.toString());
        assertTrue(b.body().get("code").isNull(), "an SMS reset never shows the code to the admin: " + b);
        assertEquals(86400, b.body().get("expires_in").asInt());
        String code = knownCode(target, PHONE);
        b = redeem(PHONE, code, NEW);
        assertEquals(200, b.status(), b.toString());
        assertEquals(401, login("consultant-reset@test.local", OLD).status(), "old password is dead");
        assertEquals(200, login("consultant-reset@test.local", NEW).status(), "new password works");
        assertEquals(401, call(app, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", before.str("refresh_token"))).status(), "existing sessions are revoked");
        assertEquals(401, call(app, "POST", "/v1/realtime/ticket", access, null).status(), "the old access token is dead at once");
        b = redeem(PHONE, code, "another-staff-password-3");
        assertEquals("400 code_invalid", b.status() + " " + b.code(), "a code works once: " + b);
    }

    @Test
    void inviteCreatesAnInactiveStaffWhoActivatesByRedeeming() {
        UUID admin = insert("admin-invite@test.local", "admin", null);
        String tok = adminToken(admin);
        Common.Res b = call(app, "POST", "/v1/admin/staff/invite", tok,
                Map.of("email", "New.Hire@Test.local", "name", "김지은", "phone", PHONE, "role", "consultant", "channel", "copy"));
        assertEquals(200, b.status(), b.toString());
        assertEquals(24 * 60 * 60, b.body().get("expires_in").asInt());
        String code = b.str("code");
        assertEquals(401, login("new.hire@test.local", "").status(), "no password before redeem");
        Common.Res act = call(app, "POST", "/v1/admin/staff/" + b.str("id") + "/active", tok, Map.of("active", true));
        assertEquals("409 invite_pending", act.status() + " " + act.code(), "an unredeemed invite cannot be switched on by hand: " + act);
        b = redeem(PHONE, code, NEW);
        assertEquals(200, b.status(), b.toString());
        assertEquals(200, login("new.hire@test.local", NEW).status(), "invited account signs in after redeem");
    }

    @Test
    void consultantsCannotInviteStaff() {
        UUID consultant = insert("consultant-caller@test.local", "consultant", null);
        String token = Common.issueAccess(consultant, "staff_consultant", 0);
        for (String[] rp : new String[][] {{"admin", "01011112222"}, {"consultant", "01033334444"}}) {
            Common.Res b = call(app, "POST", "/v1/admin/staff/invite", token,
                    Map.of("email", rp[0] + "@test.local", "name", "박", "phone", rp[1], "role", rp[0], "channel", "copy"));
            assertEquals(403, b.status(), rp[0] + ": " + b);
        }
        assertEquals(1, count("SELECT count(*) FROM staff"), "no account was made");
    }

    @Test
    void adminAccountsGetCodesOnlyThroughTheOwnerGate() {
        UUID owner = insert("owner-codes@test.local", "admin", null);
        Common.makeOwner(owner);
        UUID plain = insert("plain-codes@test.local", "admin", null);
        UUID pending = one("INSERT INTO staff (email, name, role, phone, password_hash, active) VALUES ('pending-admin@test.local', 'B', 'admin', $1, '', FALSE) RETURNING id",
                Common.digits(PHONE));
        UUID active = insert("active-admin@test.local", "admin", "010-2222-3333");
        String plainTok = adminToken(plain);
        String ownerTok = adminToken(owner);
        // An admin's code goes to that admin's own phone only, a pending invite included: never shown to the caller.
        Common.Res copy = callOwner(app, "POST", "/v1/admin/staff/" + pending + "/password-reset", ownerTok, Common.stepupToken(owner), Map.of("channel", "copy"));
        assertEquals("400 sms_required", copy.status() + " " + copy.code(), copy.toString());
        for (Object[] tc : new Object[][] {{pending, "sms"}, {active, "sms"}}) {
            UUID target = (UUID) tc[0];
            String uri = "/v1/admin/staff/" + target + "/password-reset";
            Common.Res b = resetCode(plainTok, target);
            assertEquals(403, b.status(), "a non-owner admin: " + b);
            b = callOwner(app, "POST", uri, ownerTok, null, Map.of("channel", tc[1]));
            assertEquals("403 stepup_required", b.status() + " " + b.code(), "the owner without a step-up: " + b);
            assertEquals(0, count("SELECT count(*) FROM staff_sms_codes WHERE staff_id = $1", target), "a refused request issues no code");
            b = callOwner(app, "POST", uri, ownerTok, Common.stepupToken(owner), Map.of("channel", tc[1]));
            assertEquals(200, b.status(), "the owner with a step-up: " + b);
            assertEquals(tc[1].equals("copy"), b.body().get("code").isString(), b.toString());
        }
    }

    @Test
    void wrongGuessesBurnTheCode() {
        UUID target = insert("consultant-guess@test.local", "consultant", PHONE);
        UUID admin = insert("admin-guess@test.local", "admin", null);
        assertEquals(200, resetCode(adminToken(admin), target).status());
        String code = knownCode(target, PHONE);
        for (int i = 0; i < 5; i++) assertEquals(400, redeem(PHONE, "000000", NEW).status());
        assertEquals(400, redeem(PHONE, code, NEW).status(), "the right code is refused after five misses");
    }

    @Test
    void expiredCodeIsRefused() {
        UUID target = insert("consultant-expired@test.local", "consultant", PHONE);
        UUID admin = insert("admin-expired@test.local", "admin", null);
        assertEquals(200, resetCode(adminToken(admin), target).status());
        String code = knownCode(target, PHONE);
        Common.exec("UPDATE staff_sms_codes SET expires_at = now() - interval '1 minute' WHERE staff_id = $1", target);
        Common.Res b = redeem(PHONE, code, NEW);
        assertEquals("400 code_invalid", b.status() + " " + b.code(), b.toString());
    }

    @Test
    void resendIsCooledDownAndCappedPerDay() {
        UUID target = insert("consultant-resend@test.local", "consultant", PHONE);
        UUID admin = insert("admin-resend@test.local", "admin", null);
        String tok = adminToken(admin);
        assertEquals(200, resetCode(tok, target).status());
        assertEquals(429, resetCode(tok, target).status());
        Common.exec("UPDATE staff_sms_codes SET created_at = now() - interval '2 hours' WHERE staff_id = $1", target);
        Common.exec("INSERT INTO staff_sms_codes (staff_id, purpose, code_hash, expires_at, created_at) SELECT $1, 'reset', 'x', now() + interval '1 day', now() - interval '3 hours' FROM generate_series(1, 4)", target);
        assertEquals(429, resetCode(tok, target).status(), "daily cap of five codes");
    }

    @Test
    void aSetAccountResetsOnlyBySmsToItsOwnNumber() {
        UUID withPhone = insert("consultant-copy@test.local", "consultant", PHONE);
        UUID noPhone = insert("consultant-nophone@test.local", "consultant", null);
        Common.exec("UPDATE staff SET totp_enabled_at = now()");
        UUID admin = insert("admin-nophone@test.local", "admin", null);
        String tok = adminToken(admin);
        Object[][] cases = {{withPhone, Map.of("channel", "copy")}, {noPhone, Map.of("channel", "copy")}, {noPhone, Map.of("channel", "sms", "phone", "010-5555-6666")}};
        for (Object[] c : cases) {
            Common.Res b = call(app, "POST", "/v1/admin/staff/" + c[0] + "/password-reset", tok, c[1]);
            assertEquals("400 sms_required", b.status() + " " + b.code(), b.toString());
        }
        assertEquals(0, count("SELECT count(*) FROM staff_sms_codes"), "nothing was issued");
        assertNull(one("SELECT phone FROM staff WHERE id = $1", noPhone), "the admin-given phone is not saved");
    }

    @Test
    void duplicatePhoneIsRefused() {
        insert("holder@test.local", "consultant", PHONE);
        UUID admin = insert("admin-dup@test.local", "admin", null);
        Common.Res b = call(app, "POST", "/v1/admin/staff/invite", adminToken(admin),
                Map.of("email", "dup@test.local", "name", "중복", "phone", PHONE, "role", "consultant", "channel", "copy"));
        assertEquals("409 phone_taken", b.status() + " " + b.code(), b.toString());
        b = call(app, "POST", "/v1/admin/staff/invite", adminToken(admin),
                Map.of("email", "HOLDER@test.local", "name", "중복", "phone", "010-9999-1111", "role", "consultant", "channel", "copy"));
        assertEquals("409 email_taken", b.status() + " " + b.code(), b.toString());
        b = call(app, "POST", "/v1/admin/staff/invite", adminToken(admin),
                Map.of("email", "x@test.local", "name", "중복", "phone", "010-9999-1112", "role", "consultant", "channel", "copy", "extra", true));
        assertEquals(422, b.status(), "deny_unknown_fields: " + b);
    }

    @Test
    void onlyStaffIssueCodesAndConsultantsCannotReset() {
        UUID target = insert("target-auth@test.local", "consultant", PHONE);
        UUID consultant = insert("consultant-caller@test.local", "consultant", null);
        assertEquals(403, call(app, "POST", "/v1/admin/staff/" + target + "/password-reset", Common.issueAccess(consultant, "staff_consultant", 0), Map.of()).status());
    }

    @Test
    void expiredInviteIsReissuedAndRedeemed() {
        UUID admin = insert("admin-reissue@test.local", "admin", null);
        String tok = adminToken(admin);
        Common.Res b = call(app, "POST", "/v1/admin/staff/invite", tok,
                Map.of("email", "lost-invite@test.local", "name", "분실", "phone", PHONE, "role", "consultant", "channel", "copy"));
        assertEquals(200, b.status(), b.toString());
        UUID id = UUID.fromString(b.str("id"));
        Common.exec("UPDATE staff_sms_codes SET expires_at = now() - interval '1 minute', created_at = now() - interval '2 hours' WHERE staff_id = $1", id);
        b = call(app, "POST", "/v1/admin/staff/" + id + "/password-reset", tok, Map.of("channel", "copy"));
        assertEquals(200, b.status(), "a pending invite gets a fresh code: " + b);
        String code = b.str("code");
        assertEquals("invite", one("SELECT purpose FROM staff_sms_codes WHERE staff_id = $1 AND expires_at > now()", id), "the fresh code activates the account");
        b = redeem(PHONE, code, NEW);
        assertEquals(200, b.status(), b.toString());
        assertEquals(200, login("lost-invite@test.local", NEW).status(), "reissued invite signs in");
    }

    @Test
    void deactivatedStaffCannotBeReset() {
        UUID target = insert("consultant-off@test.local", "consultant", PHONE);
        Common.exec("UPDATE staff SET active = FALSE WHERE id = $1", target);
        UUID admin = insert("admin-off@test.local", "admin", null);
        assertEquals(404, resetCode(adminToken(admin), target).status(), "a deactivated account is not revived by a reset");
    }
}
