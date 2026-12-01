package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.Integrations.Section;
import malkkeum.api.security.Crypto;
import org.junit.jupiter.api.Test;

/** Ports of the integrations.rs rules the public routes depend on (Toss offer, billing, section presence). */
class IntegrationsTest {
    private static final Integrations EMPTY = new Integrations(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), List.of(),
            List.of(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), false);
    private static final String SEC = "a".repeat(64);

    @SuppressWarnings("unchecked")
    private static Map<String, Object> m(String json) { return (Map<String, Object>) SerdeJson.parse(json); }

    @Test
    void tossIsOfferedOnlyWhileActiveAndSavesCardsOnlyWithItsBillingPair() throws Exception {
        Integrations test = EMPTY.apply(Section.TOSS_PAYMENTS, m("{\"client_key\":\"test_ck_1\",\"secret_key\":\"test_sk_1\"}"));
        assertFalse(test.tossOffered().isPresent(), "test keys default to off");
        assertNull(test.gatewayFor("card"));
        assertTrue(test.has(Section.TOSS_PAYMENTS));
        Integrations live = EMPTY.apply(Section.TOSS_PAYMENTS, m("{\"client_key\":\"live_ck_1\",\"secret_key\":\"live_sk_1\"}"));
        assertEquals("tosspayments", live.gatewayFor("card"));
        assertNull(live.billingGateway());
        Integrations billing = EMPTY.apply(Section.TOSS_PAYMENTS, m("{\"client_key\":\"test_ck_1\",\"secret_key\":\"test_sk_1\",\"active\":true,"
                + "\"billing_client_key\":\"test_ck_2\",\"billing_secret_key\":\"test_sk_2\",\"security_key\":\"" + SEC + "\"}"));
        assertEquals("tosspayments", billing.billingGateway());
    }

    @Test
    void invalidTossCardsAreRefused() {
        for (String bad : List.of("{\"client_key\":\"test_ck_1\"}", "{\"client_key\":\"test_ck_1\",\"secret_key\":\"live_sk_1\"}",
                "{\"client_key\":\"ck_1\",\"secret_key\":\"test_sk_1\"}", "{\"client_key\":\"test_ck_1\",\"secret_key\":\"test_sk_1\",\"billing_client_key\":\"test_ck_2\"}",
                "{\"client_key\":\"test_ck_1\",\"secret_key\":\"test_sk_1\",\"security_key\":\"zz\"}",
                "{\"client_key\":\"test_ck_1\",\"secret_key\":\"test_sk_1\",\"active\":\"yes\"}", "{\"client_key\":\"test_ck_\",\"secret_key\":\"test_sk_1\"}")) {
            assertThrows(Integrations.Invalid.class, () -> EMPTY.apply(Section.TOSS_PAYMENTS, m(bad)), bad);
        }
    }

    @Test
    void sectionsSetPresenceAndPortoneNeverApplies() throws Exception {
        assertTrue(EMPTY.apply(Section.JUSO, m("{\"confm_key\":\" k \"}")).has(Section.JUSO));
        assertTrue(EMPTY.apply(Section.NAVER, m("{\"client_id\":\"a\",\"client_secret\":\"b\"}")).has(Section.NAVER));
        assertEquals(List.of("a", "b"), EMPTY.apply(Section.GOOGLE, m("{\"client_ids\":\" a, ,b\"}")).googleClientIds());
        assertThrows(Integrations.Invalid.class, () -> EMPTY.apply(Section.APPLE, m("{\"client_ids\":[\"x\"],\"team_id\":\"ABCDE12345\"}")));
        assertFalse(EMPTY.apply(Section.PORTONE, m("{\"store_id\":\"store-1\",\"api_secret\":\"0123456789abcdef0\"}")).has(Section.PORTONE));
        assertTrue(EMPTY.apply(Section.SOLAPI, m("{\"api_key\":\"k\",\"api_secret\":\"s\",\"sender\":\"02-1234-5678\"}")).has(Section.SOLAPI));
        assertThrows(Integrations.Invalid.class,
                () -> EMPTY.apply(Section.SOLAPI, m("{\"api_key\":\"k\",\"api_secret\":\"s\",\"sender\":\"0212345678\",\"templates\":{\"x\":\"t\"}}")));
        assertEquals(Map.of("balance_request", "KA01", "booking.arrival", "KA02"), EMPTY.apply(Section.SOLAPI,
                m("{\"api_key\":\"k\",\"api_secret\":\"s\",\"sender\":\"0212345678\",\"templates\":{\"balance_request\":\" KA01 \",\"booking.arrival\":\"KA02\"}}"))
                .solapi().orElseThrow().templates(), "the office text kinds keep their AlimTalk ids");
        assertTrue(EMPTY.apply(Section.PUSH, m("{\"service_account\":\"{\\\"project_id\\\":\\\"p\\\",\\\"client_email\\\":\\\"e\\\",\\\"private_key\\\":\\\"-----BEGIN PRIVATE KEY-----\\\"}\"}"))
                .has(Section.PUSH));
        assertTrue(EMPTY.apply(Section.PAYOUT, m("{\"mode\":\"manual\"}")).has(Section.PAYOUT));
        assertThrows(Integrations.Invalid.class,
                () -> EMPTY.apply(Section.PAYOUT, m("{\"mode\":\"toss\",\"secret_key\":\"test_sk_1\",\"security_key\":\"" + SEC + "\"}")), "untested key");
    }

    @Test
    void backupEndpointsMustBePublicHttps() throws Exception {
        String ok = "{\"endpoint\":\"https://s3.ap-northeast-2.amazonaws.com/\",\"region\":\"ap-northeast-2\",\"bucket\":\"my-bucket\",\"access_key\":\"a\",\"secret_key\":\"s\"}";
        assertTrue(EMPTY.apply(Section.BACKUP, m(ok)).has(Section.BACKUP));
        for (String host : List.of("http://s3.example.com", "https://localhost", "https://10.0.0.1", "https://192.168.1.2:9000", "https://[::1]", "https://a.internal",
                "https://u@169.254.169.254/x")) {
            assertFalse(host.startsWith("https://") && Integrations.publicHost(host), host);
        }
        assertTrue(Integrations.publicHost("https://8.8.8.8"));
        assertThrows(Integrations.Invalid.class, () -> EMPTY.apply(Section.BACKUP, m(ok.replace("}", ",\"retention_days\":\"0\"}"))));
    }

    @Test
    void tossPayoutsNeedTheSwitchAndATestOfThisVeryKey() {
        byte[] key = new byte[32];
        String fp = Crypto.secretDigest(key, "test_sk_1");
        Object pass = SerdeJson.parse("{\"ok\":true,\"code\":\"sandbox_connected\",\"key_fp\":\"" + fp + "\"}");
        assertTrue(Integrations.tossReady(true, pass, key, "test_sk_1"));
        assertFalse(Integrations.tossReady(false, pass, key, "test_sk_1"));
        assertFalse(Integrations.tossReady(true, pass, key, "test_sk_2"));
        assertFalse(Integrations.tossReady(true, pass, key, "live_sk_1"));
    }
}
