package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/auth_p08.rs — copy-channel resets stay off set accounts, deactivation ends the staff session, OTP sends are
 * not cut off globally by one busy client. (exports_need_a_live_admin_and_a_fresh_step_up exercises the finance export
 * routes, which land with the money phase; the step-up rule itself is covered by StaffStepUpTest.)
 */
class AuthP08Test extends AuthSuite {
    /** rust: ops_alerts.rs. */
    static final int OTP_GLOBAL_CEILING_PER_HOUR = 30_000;
    static final int OTP_MAX_PER_IP_PER_HOUR = 100;
    static final int OTP_MAX_PER_IPV4_NET_PER_HOUR = 1_000;

    /** An active staff row with a password (the reset target in the findings). */
    static UUID plainStaff(String role, String phone) {
        return Common.one("INSERT INTO staff (email, name, password_hash, role, phone) VALUES ($1, 'Target', 'x', $2, $3) RETURNING id",
                UUID.randomUUID() + "@test.local", role, phone);
    }

    @Test
    void copyChannelResetIsRefusedForASetAccount() {
        String admin = (String) Common.staffToken("staff_admin")[0];
        UUID target = plainStaff("consultant", "01012345678");
        String uri = "/v1/admin/staff/" + target + "/password-reset";
        Common.Res b = call(app, "POST", uri, admin, Map.of("channel", "copy"));
        assertEquals("400 sms_required", b.status() + " " + b.code(), b.toString());
        b = call(app, "POST", uri, admin, Map.of("channel", "sms"));
        assertEquals(200, b.status(), "the code goes to the staff member's own phone: " + b);
    }

    @Test
    void smsResetWithAnAdminSuppliedPhoneIsRefusedForASetAccount() {
        String admin = (String) Common.staffToken("staff_admin")[0];
        UUID target = plainStaff("consultant", null);
        Common.Res b = call(app, "POST", "/v1/admin/staff/" + target + "/password-reset", admin, Map.of("channel", "sms", "phone", "010-1234-5678"));
        assertEquals("400 sms_required", b.status() + " " + b.code(), b.toString());
        assertNull(Common.one("SELECT phone FROM staff WHERE id = $1", target), "a refused reset saves no phone number");
    }

    @Test
    void deactivatingStaffEndsTheirAccessToken() {
        String admin = (String) Common.staffToken("staff_admin")[0];
        // A consultant: an admin never switches another admin off (the developer does).
        Object[] other = Common.staffToken("staff_consultant");
        assertEquals(200, call(app, "GET", "/v1/auth/sessions", (String) other[0], null).status(), "token works before deactivation");
        Common.Res b = call(app, "POST", "/v1/admin/staff/" + other[1] + "/active", admin, Map.of("active", false));
        assertEquals(200, b.status(), b.toString());
        b = call(app, "POST", "/v1/realtime/ticket", (String) other[0], null);
        assertEquals(401, b.status(), "the deactivated session's token is dead at once: " + b);
    }

    @Test
    void otpSendsAreNotCutOffForEveryNumberByAGlobalCount() {
        // 3000 codes for other numbers in the last hour: the old global ceiling refused every sign-in.
        Common.exec("INSERT INTO otp_codes (phone, code_hash, expires_at) SELECT '0108' || lpad(g::text, 7, '0'), 'x', now() + interval '3 minutes' FROM generate_series(1, 3000) g");
        Common.Res b = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-5555-0101"));
        assertEquals(200, b.status(), b.toString());
    }

    @Test
    void otpSendsStopAtTheHardCeiling() {
        Common.exec("INSERT INTO otp_codes (phone, code_hash, expires_at) SELECT '0108' || lpad(g::text, 7, '0'), 'x', now() + interval '3 minutes' FROM generate_series(1, $1::int) g",
                OTP_GLOBAL_CEILING_PER_HOUR);
        Common.Res b = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-5555-0102"));
        assertEquals("429 rate_limited", b.status() + " " + b.code(), b.toString());
        // Past the ceiling every number gets the same refusal: an account neither earns a code nor changes the answer.
        Common.exec("INSERT INTO users (phone, name) VALUES ('01055550103', 'c')");
        Common.exec("INSERT INTO pros (phone, name) VALUES ('01055550104', 'p')");
        for (String phone : new String[] {"010-5555-0103", "010-5555-0104"}) {
            Common.Res b2 = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", phone));
            assertEquals(b.status() + " " + b.code(), b2.status() + " " + b2.code(), phone + ": " + b2);
        }
        assertEquals(0, count("SELECT count(*) FROM otp_codes WHERE phone LIKE '0105555%'"), "no code goes out past the ceiling");
    }

    /** Sets the hourly sign-in code counter of key (an address or a network) as if hits codes had gone out. */
    private static void spendOtpWindow(String key, int hits) {
        Common.exec("INSERT INTO rate_limits (key, window_start, hits) VALUES ($1, now(), $2)", key, hits);
    }

    @Test
    void otpSendsAreCappedPerAddressAndPerNetwork() {
        Common.Res b = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-5555-0201"));
        assertEquals(200, b.status(), b.toString());
        assertEquals(1, ((Number) Common.one("SELECT hits FROM rate_limits WHERE key = 'otp_net:127.0.0.0/24'")).intValue(), "the code counts against the /24");

        Common.exec("DELETE FROM rate_limits");
        spendOtpWindow("otp_net:127.0.0.0/24", OTP_MAX_PER_IPV4_NET_PER_HOUR);
        assertEquals(429, call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-5555-0202")).status());

        Common.exec("DELETE FROM rate_limits");
        spendOtpWindow("otp_ip:127.0.0.1", OTP_MAX_PER_IP_PER_HOUR);
        assertEquals(429, call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-5555-0203")).status());
    }

    @Test
    void aCarrierNatIpv4NetworkIsNotCutOffAtAFewHundredCodes() {
        spendOtpWindow("otp_net:127.0.0.0/24", 300);
        Common.Res b = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-5555-0204"));
        assertEquals(200, b.status(), b.toString());
    }

    @Test
    void staffLogoutAllEndsTheAccessTokenAndItsSocketTickets() {
        Object[] st = Common.staffToken("staff_admin");
        String token = (String) st[0];
        assertEquals(200, call(app, "POST", "/v1/realtime/ticket", token, null).status());
        assertEquals(200, call(app, "POST", "/v1/auth/logout-all", token, null).status());
        assertEquals(401, call(app, "POST", "/v1/realtime/ticket", token, null).status(), "the signed-out access token is dead at once");
        assertEquals(0, count("SELECT count(*) FROM realtime_tickets WHERE subject = $1", st[1]), "unspent socket tickets go with the sessions");
    }
}
