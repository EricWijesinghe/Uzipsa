package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import org.junit.jupiter.api.Test;

/** rust: providers/fcm.rs, providers/sms.rs (alert_key, alimtalk body) and sms_outbox.rs unit tests. */
class PushAndTextsTest {
    private static final long SEC = 1_000_000_000L;

    @Test
    void assertionClaimsCarryScopeAudienceAndOneHourTtl() {
        Map<String, Object> c = Push.assertionClaims("svc@proj.iam.gserviceaccount.com", 1_000);
        assertEquals("svc@proj.iam.gserviceaccount.com", c.get("iss"));
        assertEquals(Push.SCOPE, c.get("scope"));
        assertEquals(Push.TOKEN_URL, c.get("aud"));
        assertEquals(1_000L, c.get("iat"));
        assertEquals(4_600L, c.get("exp"));
    }

    @Test
    void cachedTokenIsReusedUntilTheRefreshMargin() {
        long t0 = 0;
        long expires = t0 + 3600 * SEC;
        assertTrue(Push.usable(expires, t0));
        assertTrue(Push.usable(expires, t0 + 3539 * SEC));
        assertFalse(Push.usable(expires, t0 + 3540 * SEC), "exactly 60 s left: refresh now");
        assertFalse(Push.usable(expires, t0 + 4000 * SEC));
    }

    @Test
    void dataValuesAreStringified() {
        assertEquals(Map.of("booking_id", "abc", "status", "2", "flag", "true"), Push.stringData(Map.of("booking_id", "abc", "status", 2L, "flag", true)));
        assertEquals(Map.of(), Push.stringData("not an object"));
    }

    @Test
    void messageSetsAndroidPriorityAndApnsSound() {
        Map<String, Object> m = Push.message("tok", "t", "b", Map.of());
        assertEquals("tok", Json.at(m, "message", "token"));
        assertEquals("HIGH", Json.at(m, "message", "android", "priority"));
        assertEquals("default", Json.at(m, "message", "apns", "payload", "aps", "sound"));
    }

    @Test
    void assertionIsAnRs256JwtOverTheClaims() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        String pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(kp.getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n";
        String jwt = Push.signAssertion(Map.of("client_email", "svc@p", "private_key", pem, "project_id", "p"), 1_000);
        String[] parts = jwt.split("\\.");
        assertEquals(3, parts.length);
        assertEquals(Map.of("alg", "RS256", "typ", "JWT"), SerdeJson.parse(new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8)));
        assertEquals("{\"iss\":\"svc@p\",\"scope\":\"" + Push.SCOPE + "\",\"aud\":\"" + Push.TOKEN_URL + "\",\"iat\":1000,\"exp\":4600}",
                new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8));
        Signature v = Signature.getInstance("SHA256withRSA");
        v.initVerify(kp.getPublic());
        v.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(v.verify(Base64.getUrlDecoder().decode(parts[2])));
    }

    @Test
    void alertKindsMapToTemplatesAndEverythingElseIsNotAnAlert() {
        assertEquals(Optional.of(Sms.TPL_CONFIRMED), Sms.alertKey("booking.status", Map.of("status", 1L)));
        assertEquals(Optional.of(Sms.TPL_ASSIGNED), Sms.alertKey("booking.status", Map.of("status", 2L)));
        assertEquals(Optional.empty(), Sms.alertKey("booking.status", Map.of("status", 3L)));
        assertEquals(Optional.empty(), Sms.alertKey("booking.status", Map.of("status", 1.0)));
        assertEquals(Optional.of(Sms.TPL_ARRIVAL), Sms.alertKey("booking.arrival", Map.of()));
        assertEquals(Optional.of(Sms.TPL_RECEIPT), Sms.alertKey("payment.receipt", Map.of()));
        assertEquals(Optional.of(Sms.TPL_COMPLETED), Sms.alertKey("booking.completed", Map.of()));
        assertEquals(Optional.of(Sms.TPL_CANCELLED), Sms.alertKey("booking.cancelled", Map.of()));
        assertEquals(Optional.empty(), Sms.alertKey("marketing.rebook", Map.of()));
        assertEquals(Optional.empty(), Sms.alertKey("chat.message", Map.of()));
    }

    @Test
    void alimtalkBodyIsAtaWithSmsFallbackEnabled() {
        Map<String, Object> m = Sms.alimtalkMessage("PF1", "TPL1", "01012345678", "0212345678", "t\nb", Json.obj("#{title}", "t"));
        assertEquals("ATA", m.get("type"));
        assertEquals("0212345678", m.get("from"));
        assertEquals("t\nb", m.get("text"));
        assertEquals("PF1", Json.at(m, "kakaoOptions", "pfId"));
        assertEquals("TPL1", Json.at(m, "kakaoOptions", "templateId"));
        assertEquals(false, Json.at(m, "kakaoOptions", "disableSms"));
        assertEquals("t", Json.at(m, "kakaoOptions", "variables", "#{title}"));
    }

    @Test
    void alimtalkWithoutTemplateBecomesSmsWithBothLines() {
        Object[] s = SmsOutbox.stored(new SmsOutbox.Message.Alimtalk("booking.status", "b", "t", "x"), false);
        assertArrayEquals(new Object[] {"sms", "", "t\nx", Map.of()}, s);
    }

    @Test
    void alimtalkWithTemplateKeepsTitleBodyAndTemplate() {
        Object[] s = SmsOutbox.stored(new SmsOutbox.Message.Alimtalk("booking.status", "b", "t", "x"), true);
        assertArrayEquals(new Object[] {"alimtalk", "t", "x", Map.of("template", "booking.status", "brand", "b")}, s);
    }

    @Test
    void plainSmsIsStoredAsItsText() {
        Object[] s = SmsOutbox.stored(new SmsOutbox.Message.Text("hello"), false);
        assertEquals(List.of("sms", "", "hello"), List.of(s[0], s[1], s[2]));
    }

    @Test
    void deadLetterOnlyOnceTheAttemptsAreUsedUp() {
        assertFalse(SmsOutbox.deadLetters(SmsOutbox.MAX_ATTEMPTS - 1));
        assertTrue(SmsOutbox.deadLetters(SmsOutbox.MAX_ATTEMPTS));
    }
}
