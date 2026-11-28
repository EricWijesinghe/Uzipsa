package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.count;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** rust: tests/auth_lockout.rs — lockout, the owner's suspicious-activity alert and signed-in device rules. */
class AuthLockoutTest extends AuthSuite {
    static final String PASSWORD = "staff-password-123";
    /** rust: lockout::PAIR_FREE_FAILURES. */
    static final int PAIR_FREE_FAILURES = 5;

    static void insertConsultant(String email) {
        Common.exec("INSERT INTO staff (email, name, password_hash, role) VALUES ($1, 'Test', $2, 'consultant')", email, Common.hashPassword(PASSWORD));
    }

    Common.Res staffLogin(String email, String password) {
        return call(app, "POST", "/v1/auth/staff/login", null, Map.of("email", email, "password", password));
    }

    @Test
    void wrongPasswordsLockThePairEvenForTheRightPassword() {
        insertConsultant("lock@test.local");
        for (int i = 0; i < PAIR_FREE_FAILURES; i++) assertEquals(401, staffLogin("lock@test.local", "wrong-password-123").status());
        Common.Res b = staffLogin("lock@test.local", PASSWORD);
        assertEquals(429, b.status(), "locked: even the correct password is refused until the backoff ends: " + b);
        assertEquals("rate_limited", b.code());
    }

    @Test
    void aSuccessBeforeTheLockReturnsTheFreeBudget() {
        insertConsultant("reset@test.local");
        for (int i = 0; i < PAIR_FREE_FAILURES - 1; i++) staffLogin("reset@test.local", "wrong-password-123");
        Common.Res b = staffLogin("reset@test.local", PASSWORD);
        assertEquals(200, b.status(), b.toString());
        for (int i = 0; i < PAIR_FREE_FAILURES - 1; i++) staffLogin("reset@test.local", "wrong-password-123");
        assertEquals(200, staffLogin("reset@test.local", PASSWORD).status(), "budget came back after the success");
    }

    @Test
    void repeatedOtpGuessesAcrossCodesLockTheNumber() {
        String phone = "010-5400-0001";
        Common.Res sent = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", phone));
        assertEquals(200, sent.status(), sent.toString());
        String code = sent.str("dev_code");
        for (int i = 0; i < PAIR_FREE_FAILURES; i++) {
            assertEquals(400, call(app, "POST", "/v1/auth/verify", null, Map.of("phone", phone, "code", "000000", "audience", "customer")).status());
        }
        Common.Res b = call(app, "POST", "/v1/auth/verify", null, Map.of("phone", phone, "code", code, "audience", "customer"));
        assertEquals(429, b.status(), b.toString());
        assertEquals(1, count("SELECT count(*) FROM ops_failures WHERE integration = 'auth_abuse' AND code = 'otp_lockout'"));
    }

    @Test
    void lockoutsFeedTheOwnerSuspiciousActivityAlert() {
        insertConsultant("alert@test.local");
        for (int i = 0; i < PAIR_FREE_FAILURES; i++) staffLogin("alert@test.local", "wrong-password-123");
        assertEquals(1, count("SELECT count(*) FROM ops_failures WHERE integration = 'auth_abuse' AND code = 'staff_lockout'"), "one event per lock, not per refused request");
        for (int i = 0; i < 3; i++) staffLogin("alert@test.local", PASSWORD);
        assertEquals(1, count("SELECT count(*) FROM ops_failures WHERE integration = 'auth_abuse'"), "refused requests during a lock are not new events");
    }

    @Test
    void signedInDevicesListAndRevokeOneFamily() {
        insertConsultant("devices@test.local");
        Common.Res a = staffLogin("devices@test.local", PASSWORD);
        Common.Res b = staffLogin("devices@test.local", PASSWORD);
        String access = a.str("access_token");
        Common.Res list = call(app, "GET", "/v1/auth/sessions", access, null);
        assertEquals(200, list.status(), list.toString());
        assertEquals(2, list.body().get("sessions").size(), "one row per device");
        for (var s : list.body().get("sessions")) {
            assertEquals(java.util.Set.of("session_id", "signed_in_at", "last_refreshed_at"), toSet(s.propertyNames()));
            assertEquals(true, s.get("signed_in_at").asString().endsWith("Z"), s.toString());
        }
        String family = Common.one("SELECT family_id::text FROM refresh_tokens WHERE token_hash = $1", Common.sha256Hex(b.str("refresh_token")));
        assertEquals(200, call(app, "DELETE", "/v1/auth/sessions/" + family, access, null).status());
        assertEquals(401, call(app, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", b.str("refresh_token"))).status(), "revoked device cannot refresh");
        Common.Res renewed = call(app, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", a.str("refresh_token")));
        assertEquals(200, renewed.status(), "other device still signed in");
        // A staff sign-out moves the session epoch (step-up tokens end with it), so this device continues on a refreshed token.
        assertEquals(401, call(app, "GET", "/v1/auth/sessions", access, null).status(), "the staff epoch moved");
        access = renewed.str("access_token");
        assertEquals(404, call(app, "DELETE", "/v1/auth/sessions/" + family, access, null).status(), "an ended family is gone");
        assertEquals(400, call(app, "DELETE", "/v1/auth/sessions/not-a-uuid", access, null).status(), "a bad path value");
        assertEquals(401, call(app, "DELETE", "/v1/auth/sessions/not-a-uuid", null, null).status(), "the token is checked before the path");
    }

    private static java.util.Set<String> toSet(java.util.Collection<String> c) { return new java.util.TreeSet<>(c); }

    @Test
    void aDeviceOfAnotherAccountCannotBeRevoked() {
        String customer = Common.login(app, "010-5400-0002", "customer")[0];
        insertConsultant("other@test.local");
        Common.Res other = staffLogin("other@test.local", PASSWORD);
        String family = Common.one("SELECT family_id::text FROM refresh_tokens WHERE token_hash = $1", Common.sha256Hex(other.str("refresh_token")));
        assertEquals(404, call(app, "DELETE", "/v1/auth/sessions/" + family, customer, null).status(), "no cross-account revoke");
    }
}
