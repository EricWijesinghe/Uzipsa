package malkkeum.contract;

import static malkkeum.contract.Common.CONSENT_VERSION;
import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.count;
import static malkkeum.contract.Common.grant;
import static malkkeum.contract.Common.rows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/auth.rs — customer sign-up consents: a new account needs every required consent, and the grants are
 * recorded with the policy version and time.
 */
class AuthConsentsTest extends AuthSuite {
    private String requestCode(String phone) {
        Common.Res sent = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", phone));
        assertEquals(200, sent.status(), sent.toString());
        return sent.str("dev_code");
    }

    private Common.Res verify(String phone, String code, Object consents) {
        Map<String, Object> body = new HashMap<>(Map.of("phone", phone, "code", code, "audience", "customer"));
        if (consents != null) body.put("consents", consents);
        return call(app, "POST", "/v1/auth/verify", null, body);
    }

    @Test
    void signupWithoutRequiredConsentsIsRefusedAndCreatesNoAccount() {
        String phone = "010-7300-0001";
        Common.Res b = verify(phone, requestCode(phone), null);
        assertEquals(400, b.status(), b.toString());
        assertEquals("required_consent", b.code());
        assertEquals(0, count("SELECT COUNT(*) FROM users"), "a refused signup leaves no account");
    }

    @Test
    void signupMissingOneRequiredConsentIsRefused() {
        String phone = "010-7300-0006";
        Common.Res b = verify(phone, requestCode(phone), List.of(grant("terms", true), grant("overseas_transfer", true)));
        assertEquals("400 required_consent", b.status() + " " + b.code(), b.toString());
    }

    @Test
    void decliningARequiredConsentRefusesSignup() {
        String phone = "010-7300-0002";
        Common.Res b = verify(phone, requestCode(phone), List.of(grant("terms", true), grant("privacy", false), grant("overseas_transfer", true)));
        assertEquals("400 required_consent", b.status() + " " + b.code(), b.toString());
    }

    /**
     * Overseas transfer only carries push, so it is optional at signup: the account opens with it off. (The Rust test also
     * reads GET /v1/me/consents, which lands with the me routes; here the stored answer is checked directly.)
     */
    @Test
    void signupWithoutOverseasTransferOpensTheAccountWithItOff() {
        String phone = "010-7300-0009";
        Common.Res b = verify(phone, requestCode(phone), List.of(grant("terms", true), grant("privacy", true), grant("overseas_transfer", false)));
        assertEquals(200, b.status(), b.toString());
        UUID user = UUID.fromString(b.str("subject"));
        assertEquals(Boolean.FALSE, Common.one("SELECT granted FROM user_consents WHERE user_id = $1 AND kind = 'overseas_transfer'", user), "no push abroad without the grant");
    }

    @Test
    void stalePolicyVersionAtSignupIsRefused() {
        String phone = "010-7300-0003";
        Common.Res b = verify(phone, requestCode(phone),
                List.of(Map.of("kind", "terms", "granted", true, "version", "1999-01-01"), grant("privacy", true), grant("overseas_transfer", true)));
        assertEquals("400 stale_consent_version", b.status() + " " + b.code(), b.toString());
    }

    @Test
    void signupWithRequiredConsentsRecordsEachGrantWithVersionAndTime() {
        String phone = "010-7300-0004";
        Common.Res b = verify(phone, requestCode(phone),
                List.of(grant("terms", true), grant("privacy", true), grant("overseas_transfer", true), grant("marketing", false)));
        assertEquals(200, b.status(), b.toString());
        assertTrue(b.body().get("is_new").asBoolean());
        UUID user = UUID.fromString(b.str("subject"));
        List<List<Object>> r = rows("SELECT kind, version, granted, created_at IS NOT NULL FROM user_consents WHERE user_id = $1 ORDER BY id", user);
        assertEquals(List.of(List.of("terms", true), List.of("privacy", true), List.of("overseas_transfer", true), List.of("marketing", false)),
                r.stream().map(x -> List.of(x.get(0), x.get(2))).toList(), "every answer is kept as given");
        assertTrue(r.stream().allMatch(x -> x.get(1).equals(CONSENT_VERSION) && Boolean.TRUE.equals(x.get(3))), "each row names the policy version and has a timestamp");
    }

    @Test
    void existingCustomerSignsInWithoutConsents() {
        String phone = "010-7300-0005";
        Common.Res b = verify(phone, requestCode(phone), Common.requiredConsents());
        assertEquals(200, b.status(), b.toString());
        b = verify(phone, requestCode(phone), null);
        assertEquals(200, b.status(), b.toString());
        assertEquals(false, b.body().get("is_new").asBoolean(), "a returning customer is not asked again at sign-in");
    }

    private Common.Res socialSignup(String sub, Object consents) {
        Map<String, Object> body = new HashMap<>(Map.of("provider", "apple", "token", "dev:" + sub, "audience", "customer"));
        if (consents != null) body.put("consents", consents);
        return call(app, "POST", "/v1/auth/social", null, body);
    }

    @Test
    void socialSignupWithoutRequiredConsentsCreatesNoAccountOrIdentity() {
        Common.Res b = socialSignup("social-no-consent", null);
        assertEquals("400 required_consent", b.status() + " " + b.code(), b.toString());
        assertEquals(List.of(0L, 0L), List.of(count("SELECT COUNT(*) FROM users"), count("SELECT COUNT(*) FROM user_identities")),
                "a refused social signup leaves no account behind");
    }

    @Test
    void socialSignupWithADeclinedRequiredConsentIsRefused() {
        Common.Res b = socialSignup("social-declined", List.of(grant("terms", true), grant("privacy", false), grant("overseas_transfer", true)));
        assertEquals("400 required_consent", b.status() + " " + b.code(), b.toString());
        assertEquals(0, count("SELECT COUNT(*) FROM users"), "a declined required consent creates no account");
    }

    @Test
    void socialSignupWithRequiredConsentsRecordsThemAndReturningSignInSkipsThem() {
        Common.Res b = socialSignup("social-granted", List.of(grant("terms", true), grant("privacy", true), grant("overseas_transfer", true), grant("marketing", false)));
        assertEquals(200, b.status(), b.toString());
        assertTrue(b.body().get("is_new").asBoolean());
        assertTrue(b.body().has("needs_phone"), b.toString());
        UUID user = UUID.fromString(b.str("subject"));
        List<List<Object>> r = rows("SELECT kind, version, granted FROM user_consents WHERE user_id = $1 ORDER BY id", user);
        assertEquals(4, r.size(), "every answer is kept as given");
        assertTrue(r.stream().allMatch(x -> x.get(1).equals(CONSENT_VERSION)));
        assertEquals(List.of("marketing", CONSENT_VERSION, false), r.get(3));
        b = socialSignup("social-granted", null);
        assertEquals(200, b.status(), b.toString());
        assertEquals(false, b.body().get("is_new").asBoolean(), "a returning social customer is not asked again");
    }
}
