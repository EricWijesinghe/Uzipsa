package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Ip;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** rust: routes/auth.rs, routes/staff_sms.rs, privacy.rs and acquisition.rs unit tests, plus Rust-made OTP budget keys. */
class AuthUnitTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode vectors(String name) throws Exception {
        try (InputStream in = AuthUnitTest.class.getResourceAsStream("/vectors/" + name + ".json")) {
            return JSON.readTree(in);
        }
    }

    private static Ip ip(String s) { return Ip.parse(s).orElseThrow(); }

    @Test
    void networkCapLeavesRoomForCarrierNatOnIpv4Only() {
        assertEquals(AuthRoutes.OTP_MAX_PER_IPV4_NET_PER_HOUR, AuthRoutes.networkCap(ip("203.0.113.7").toCanonical()));
        assertEquals(AuthRoutes.OTP_MAX_PER_IPV4_NET_PER_HOUR, AuthRoutes.networkCap(ip("::ffff:203.0.113.7").toCanonical()), "IPv4-mapped counts as IPv4");
        assertEquals(AuthRoutes.OTP_MAX_PER_IPV6_NET_PER_HOUR, AuthRoutes.networkCap(ip("2001:db8::1").toCanonical()));
    }

    @Test
    void otpBudgetKeysEqualRusts() throws Exception {
        JsonNode keys = vectors("net").get("otp_keys");
        assertTrue(keys.size() > 30);
        for (JsonNode v : keys) {
            String[] got = AuthRoutes.otpKeys(ip(v.get("ip").stringValue()));
            assertArrayEquals(new String[] {v.get("ip_key").stringValue(), v.get("net_key").stringValue()}, got, v.toString());
        }
    }

    @Test
    void codeTextFollowsTheAppLanguage() {
        assertEquals("인증번호", AuthRoutes.otpLabel("ko"));
        assertEquals("Verification code", AuthRoutes.otpLabel("en"));
        assertEquals("Verification code", AuthRoutes.otpLabel("ja"), "every other locale reads English");
    }

    @Test
    void attributionKeepsKnownKeysTrimmedAndCut() throws Exception {
        assertNull(Acquisition.clean(null));
        assertNull(Acquisition.clean(JSON.readTree("\"x\"")));
        assertNull(Acquisition.clean(JSON.readTree("{\"other\":\"x\",\"utm_source\":\"  \"}")));
        Map<String, Object> got = Acquisition.clean(JSON.readTree("{\"utm_source\":\" naver\\u0007 \",\"ref\":\"" + "가".repeat(90) + "\",\"utm_term\":5}"));
        assertEquals(Map.of("utm_source", "naver", "ref", "가".repeat(Acquisition.MAX_CHARS)), got);
    }

    private static Consents.ConsentChange c(String kind, boolean granted) { return new Consents.ConsentChange(kind, granted, Consents.CONSENT_VERSION); }

    @Test
    void signupConsentsNeedTermsAndPrivacyForTheCurrentVersion() {
        assertDoesNotThrow(() -> Consents.checkSignupConsents(List.of(c("terms", true), c("privacy", true))));
        assertDoesNotThrow(() -> Consents.checkSignupConsents(List.of(c("terms", true), c("privacy", true), c("overseas_transfer", false), c("marketing", false))));
        assertEquals("required_consent", assertThrows(ApiError.class, () -> Consents.checkSignupConsents(List.of())).code());
        assertEquals("required_consent", assertThrows(ApiError.class, () -> Consents.checkSignupConsents(List.of(c("terms", true), c("privacy", false)))).code());
        assertEquals("stale_consent_version", assertThrows(ApiError.class,
                () -> Consents.checkSignupConsents(List.of(new Consents.ConsentChange("terms", true, "1999-01-01"), c("privacy", true)))).code());
        assertEquals("invalid_consent_kind", assertThrows(ApiError.class, () -> Consents.checkSignupConsents(List.of(c("cookies", true)))).code());
        assertEquals("duplicate_consent_kind", assertThrows(ApiError.class, () -> Consents.checkSignupConsents(List.of(c("terms", true), c("terms", true)))).code());
    }

    private static StaffSmsRoutes.InviteInput invite(String role) {
        return new StaffSmsRoutes.InviteInput("new@test.local", "Kim", "010-1234-5678", role, StaffSmsRoutes.Channel.SMS);
    }

    @Test
    void consultantCannotGrantAdminAndUnknownRolesAreRefused() {
        assertEquals(403, assertThrows(ApiError.class, () -> StaffSmsRoutes.validateInvite(invite("admin"), Auth.Role.STAFF_CONSULTANT)).status());
        assertEquals("consultant", StaffSmsRoutes.validateInvite(invite("consultant"), Auth.Role.STAFF_CONSULTANT));
        assertEquals("admin", StaffSmsRoutes.validateInvite(invite("admin"), Auth.Role.STAFF_ADMIN));
        assertEquals("invalid_staff", assertThrows(ApiError.class, () -> StaffSmsRoutes.validateInvite(invite("owner"), Auth.Role.STAFF_ADMIN)).code());
    }

    @Test
    void copyChannelNoticeNeverCarriesTheCode() {
        assertFalse(StaffSmsRoutes.smsText("다해", false, StaffSmsRoutes.Channel.COPY, "123456").contains("123456"));
        assertFalse(StaffSmsRoutes.smsText("다해", true, StaffSmsRoutes.Channel.COPY, "123456").contains("123456"));
        assertTrue(StaffSmsRoutes.smsText("다해", true, StaffSmsRoutes.Channel.SMS, "123456").contains("123456"));
        assertTrue(StaffSmsRoutes.smsText("반짝", true, StaffSmsRoutes.Channel.SMS, "123456").startsWith("[반짝] "), "the profile's short name");
    }

    @Test
    void applePayloadComesFromJsonOrTheForm() {
        assertEquals("a.b.c", SocialRoutes.applePayload("{\"payload\":\"a.b.c\"}".getBytes(StandardCharsets.UTF_8)));
        assertNull(SocialRoutes.applePayload("{\"payload\":5}".getBytes(StandardCharsets.UTF_8)), "JSON that is not a string payload does not fall back to the form");
        assertEquals("a.b c", SocialRoutes.applePayload("x=1&payload=a.b+c&payload=z".getBytes(StandardCharsets.UTF_8)));
        assertEquals("é", SocialRoutes.applePayload("payload=%C3%A9#frag".getBytes(StandardCharsets.UTF_8)));
        assertEquals("", SocialRoutes.applePayload("payload".getBytes(StandardCharsets.UTF_8)));
        assertNull(SocialRoutes.applePayload(new byte[] {(byte) 0xff, 'p'}), "not UTF-8");
        assertEquals("w", SocialRoutes.applePayload("{\"payload\":\"v\"} trailing=1&payload=w".getBytes(StandardCharsets.UTF_8)), "text after the JSON: read as a form");
    }
}
