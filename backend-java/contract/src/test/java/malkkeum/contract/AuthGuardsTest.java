package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callOwner;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The role guards of every route this phase serves (auth.rs extractors Auth, Staff, Admin and owner.rs Owner): no token,
 * a bad token, a step-up token used as a session, and the wrong role. Also from tests/text_outbox.rs (an OTP code is
 * sent inline, never queued), tests/hardening.rs (the general bucket stays out of the database; a login lockout survives a
 * restart, here checked on the reference server when one is set).
 */
class AuthGuardsTest extends AuthSuite {
    record Route(String method, String path, String body, String guard) {}

    static final String ID = "0190f3a2-7b1c-7cde-8f00-112233445566";

    static List<Route> routes() {
        return List.of(
                new Route("GET", "/v1/auth/sessions", null, "auth"),
                new Route("DELETE", "/v1/auth/sessions/" + ID, null, "auth"),
                new Route("POST", "/v1/realtime/ticket", null, "auth"),
                new Route("POST", "/v1/auth/staff/step-up", "{\"password\":\"x\"}", "staff"),
                new Route("GET", "/v1/admin/me/account", null, "admin"),
                new Route("POST", "/v1/admin/owner/claim", null, "admin"),
                new Route("POST", "/v1/admin/owner/transfer", "{\"to\":\"" + ID + "\"}", "admin"),
                new Route("POST", "/v1/admin/me/password", "{\"current_password\":\"x\",\"new_password\":\"y\"}", "admin"),
                new Route("PUT", "/v1/admin/me/alert-phone", "{\"phone\":\"01012345678\"}", "owner"),
                new Route("POST", "/v1/admin/me/sign-out-all", null, "owner"),
                new Route("GET", "/v1/admin/staff", null, "admin"),
                new Route("POST", "/v1/admin/staff", "{\"email\":\"a@b\",\"name\":\"n\",\"role\":\"consultant\",\"password\":\"x\"}", "admin"),
                new Route("POST", "/v1/admin/staff/" + ID + "/active", "{\"active\":true}", "admin"),
                new Route("POST", "/v1/admin/staff/invite", "{\"email\":\"a@b\",\"name\":\"n\",\"phone\":\"01012345678\",\"role\":\"consultant\"}", "admin"),
                new Route("POST", "/v1/admin/staff/" + ID + "/password-reset", "{}", "admin"),
                new Route("GET", "/v1/admin/keys/status", null, "admin"),
                new Route("POST", "/v1/admin/keys/bundle", null, "owner"),
                new Route("POST", "/v1/admin/keys/verify", "{\"bundle\":\"\",\"passphrase\":\"\"}", "owner"),
                // Last: for a staff caller it ends every session, so the routes above still see live tokens.
                new Route("POST", "/v1/auth/logout-all", null, "auth"));
    }

    @Test
    void everyGuardedRouteRefusesMissingBadAndWrongRoleTokens() {
        String customer = Common.login(app, "010-7700-0001", "customer")[0];
        String partner = Common.login(app, "010-7700-0002", "partner")[0];
        Object[] consultant = Common.staffToken("staff_consultant");
        Object[] admin = Common.staffToken("staff_admin");
        String step = Common.stepupToken((UUID) admin[1]);
        List<String> wrong = new ArrayList<>();
        for (Route r : routes()) {
            check(wrong, r, null, null, 401, "no token");
            check(wrong, r, "garbage", null, 401, "bad token");
            check(wrong, r, step, null, 401, "a step-up token is not a session");
            check(wrong, r, Common.issueAccess((UUID) admin[1], "staff_admin", 7), null, 401, "a staff token from another session epoch");
            int forCustomer = r.guard().equals("auth") ? -1 : 403;
            check(wrong, r, customer, null, forCustomer, "customer");
            check(wrong, r, partner, null, forCustomer, "partner");
            int forConsultant = r.guard().equals("auth") || r.guard().equals("staff") ? -1 : 403;
            check(wrong, r, (String) consultant[0], Common.stepupToken((UUID) consultant[1]), forConsultant, "consultant");
            if (r.guard().equals("owner")) check(wrong, r, (String) admin[0], step, 403, "an admin who is not the owner");
        }
        assertEquals(List.of(), wrong);
    }

    /** expected -1: anything but 401/403 (the guard let it through). The body is valid JSON, so a refusal is the guard's. */
    private void check(List<String> wrong, Route r, String token, String stepup, int expected, String who) {
        Common.Res b = callOwner(app, r.method(), r.path(), token, stepup, r.body());
        boolean ok = expected < 0 ? b.status() != 401 && b.status() != 403 : b.status() == expected;
        if (!ok) wrong.add(r.method() + " " + r.path() + " as " + who + ": " + b);
        if (expected == 403 && ok && !"forbidden".equals(b.code())) wrong.add(r.method() + " " + r.path() + " as " + who + " (code): " + b);
    }

    @Test
    void aBadTokenIsRefusedBeforeTheBodyIsRead() {
        Common.Res b = callOwner(app, "POST", "/v1/auth/staff/step-up", "garbage", null, "{not json");
        assertEquals(401, b.status(), b.toString());
        b = callOwner(app, "POST", "/v1/admin/owner/transfer", "garbage", null, "[]");
        assertEquals(401, b.status(), b.toString());
    }

    @Test
    void anOtpCodeIsSentInlineAndNeverQueued() {
        Common.Res b = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-7300-0001"));
        assertEquals(200, b.status(), b.toString());
        assertEquals(0, Common.count("SELECT count(*) FROM notification_outbox"), "the user is waiting on the code: it is not left for the job");
    }

    @Test
    void theGeneralBucketStaysOutOfTheDatabase() {
        call(app, "GET", "/v1/services", null, null);
        assertEquals(0, Common.count("SELECT count(*) FROM rate_limits"));
    }

    @Test
    void aLoginLockoutSurvivesARestart() {
        Common.exec("INSERT INTO staff (email, name, password_hash, role) VALUES ($1, 'Test', $2, 'consultant')", "restart@test.local", Common.hashPassword("staff-password-123"));
        for (int i = 0; i < 5; i++) {
            assertEquals(401, call(app, "POST", "/v1/auth/staff/login", null, Map.of("email", "restart@test.local", "password", "wrong-password-123")).status());
        }
        // Another process over the same database stands for a restart or another replica.
        Target after = Target.reference().orElse(app);
        assertEquals(429, call(after, "POST", "/v1/auth/staff/login", null, Map.of("email", "restart@test.local", "password", "staff-password-123")).status(),
                "still locked on a fresh process");
    }
}
