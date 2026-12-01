package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callOwner;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Credentials cross between the two servers on one database (same JWT_SECRET and DATA_KEY): an access, refresh or step-up
 * token one server issues is accepted by the other, rotation and reuse detection span both, and a sign-out on one
 * ends the session on the other. Each case runs both ways (issuer = the server under test, then the reference).
 */
class CrossServerAuthTest extends AuthSuite {
    private Target ref;

    @BeforeEach
    void needsTwoServers() {
        ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
    }

    private Target[] pair(boolean issuerIsUnderTest) { return issuerIsUnderTest ? new Target[] {app, ref} : new Target[] {ref, app}; }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void customerTokensAndRotationCrossServers(boolean underTestIssues) {
        Target[] p = pair(underTestIssues);
        Target issuer = p[0];
        Target other = p[1];
        String phone = underTestIssues ? "010-7800-0001" : "010-7800-0002";
        Common.Res sent = call(issuer, "POST", "/v1/auth/otp", null, Map.of("phone", phone));
        assertEquals(200, sent.status(), sent.toString());
        // The code one server stored is verified by the other (same OTP hash and key).
        Map<String, Object> body = new HashMap<>(Map.of("phone", phone, "code", sent.str("dev_code"), "audience", "customer"));
        body.put("consents", Common.requiredConsents());
        Common.Res tokens = call(other, "POST", "/v1/auth/verify", null, body);
        assertEquals(200, tokens.status(), tokens.toString());
        assertEquals(200, call(issuer, "GET", "/v1/auth/sessions", tokens.str("access_token"), null).status(), "access token from the other server");
        Common.Res rotated = call(issuer, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", tokens.str("refresh_token")));
        assertEquals(200, rotated.status(), "refresh token from the other server: " + rotated);
        assertEquals(200, call(other, "POST", "/v1/realtime/ticket", rotated.str("access_token"), null).status());
        assertEquals(401, call(other, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", tokens.str("refresh_token"))).status(), "replay on the other server");
        assertEquals(401, call(issuer, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", rotated.str("refresh_token"))).status(), "the family is revoked for both");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void staffAccessAndStepUpTokensCrossServers(boolean underTestIssues) {
        Target[] p = pair(underTestIssues);
        Target issuer = p[0];
        Target other = p[1];
        String email = "cross-" + underTestIssues + "@test.local";
        UUID id = Common.one("INSERT INTO staff (email, name, password_hash, role) VALUES ($1, 'Test', $2, 'admin') RETURNING id", email,
                Common.hashPassword("staff-password-123"));
        Common.Res login = call(issuer, "POST", "/v1/auth/staff/login", null, Map.of("email", email, "password", "staff-password-123"));
        assertEquals(200, login.status(), login.toString());
        String access = login.str("access_token");
        Common.Res step = callOwner(issuer, "POST", "/v1/auth/staff/step-up", access, null, Map.of("password", "staff-password-123"));
        assertEquals(200, step.status(), step.toString());
        // The developer row is set on the server shell, never claimed through the API (the Java server refuses a claim).
        Common.exec("UPDATE staff SET is_owner = FALSE WHERE is_owner");
        Common.makeOwner(id);
        // Issuer's step-up on the other server opens an owner action there, and the other way round.
        assertEquals(200, callOwner(other, "PUT", "/v1/admin/me/alert-phone", access, step.str("stepup_token"), Map.of("phone", "010-1234-5677")).status(),
                "step-up from the other server");
        Common.Res other2 = callOwner(other, "POST", "/v1/auth/staff/step-up", access, null, Map.of("password", "staff-password-123"));
        assertEquals(200, callOwner(issuer, "PUT", "/v1/admin/me/alert-phone", access, other2.str("stepup_token"), Map.of("phone", "010-1234-5678")).status());
        assertEquals(401, callOwner(other, "GET", "/v1/admin/me/account", step.str("stepup_token"), null, null).status(), "never a session on either");
        // Owner step-ups are single use: the alert-phone change spent other2. Sign-out everywhere on one ends the session,
        // the refresh token and the step-up on the other.
        Common.Res other3 = callOwner(other, "POST", "/v1/auth/staff/step-up", access, null, Map.of("password", "staff-password-123"));
        assertEquals(200, callOwner(other, "POST", "/v1/admin/me/sign-out-all", access, other3.str("stepup_token"), null).status());
        assertEquals(401, call(issuer, "GET", "/v1/admin/me/account", access, null).status());
        assertEquals(401, call(issuer, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", login.str("refresh_token"))).status());
        String fresh = Common.issueAccess(id, "staff_admin", 1);
        Common.Res b = callOwner(issuer, "POST", "/v1/admin/me/sign-out-all", fresh, step.str("stepup_token"), null);
        assertEquals("403 stepup_required", b.status() + " " + b.code(), b.toString());
        assertEquals(List.of(3L), List.of(Common.count("SELECT count(*) FROM audit_log WHERE action = 'staff.stepup' AND actor_id = $1", id)));
    }
}
