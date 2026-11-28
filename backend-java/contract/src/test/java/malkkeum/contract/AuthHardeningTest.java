package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** rust: tests/auth_hardening.rs — refresh rotation with reuse detection, logout and logout-all, OTP cooldown and lifetime. */
class AuthHardeningTest extends AuthSuite {
    /** Full sign-in through the OTP flow; returns the whole token payload. */
    private Common.Res signIn(String phone) {
        Common.Res sent = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", phone));
        assertEquals(200, sent.status(), sent.toString());
        Map<String, Object> body = new HashMap<>(Map.of("phone", phone, "code", sent.str("dev_code"), "audience", "customer"));
        body.put("consents", Common.requiredConsents());
        Common.Res tokens = call(app, "POST", "/v1/auth/verify", null, body);
        assertEquals(200, tokens.status(), tokens.toString());
        return tokens;
    }

    private Common.Res refresh(String token) { return call(app, "POST", "/v1/auth/refresh", null, Map.of("refresh_token", token)); }

    @Test
    void rotationIssuesANewRefreshTokenThatWorks() {
        Common.Res first = signIn("010-7200-0001");
        Common.Res second = refresh(first.str("refresh_token"));
        assertEquals(200, second.status(), second.toString());
        assertEquals(200, refresh(second.str("refresh_token")).status(), "the rotated-in token keeps the chain alive");
    }

    @Test
    void reusingARotatedTokenRevokesTheWholeFamily() {
        String old = signIn("010-7200-0002").str("refresh_token");
        String newest = refresh(old).str("refresh_token");
        assertEquals(401, refresh(old).status(), "replay refused");
        assertEquals(401, refresh(newest).status(), "the whole family is revoked");
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'auth.refresh_reuse'"), "reuse is audited");
        assertEquals(1, Common.count("SELECT count(*) FROM ops_failures WHERE integration = 'auth_abuse' AND code = 'refresh_reuse'"), "and feeds the alert");
    }

    @Test
    void logoutRevokesOnlyThisDeviceFamily() {
        String a = signIn("010-7200-0003").str("refresh_token");
        String b = signIn("010-7200-0003").str("refresh_token");
        assertEquals(200, call(app, "POST", "/v1/auth/logout", null, Map.of("refresh_token", a)).status());
        assertEquals(401, refresh(a).status(), "device A is signed out");
        assertEquals(200, refresh(b).status(), "device B keeps its session");
    }

    @Test
    void logoutAllRevokesEveryDevice() {
        Common.Res a = signIn("010-7200-0004");
        Common.Res b = signIn("010-7200-0004");
        assertEquals(200, call(app, "POST", "/v1/auth/logout-all", a.str("access_token"), null).status());
        assertEquals(401, refresh(a.str("refresh_token")).status());
        assertEquals(401, refresh(b.str("refresh_token")).status());
    }

    @Test
    void logoutAllNeedsASession() { assertEquals(401, call(app, "POST", "/v1/auth/logout-all", null, null).status()); }

    @Test
    void otpResendHasACooldownAndThreeMinuteLifetime() {
        Common.Res sent = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-7200-0005"));
        assertEquals(200, sent.status(), sent.toString());
        assertEquals(180, sent.body().get("expires_in").asInt());
        Common.Res b = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-7200-0005"));
        assertEquals(429, b.status(), "resend inside the cooldown is refused: " + b);
    }
}
