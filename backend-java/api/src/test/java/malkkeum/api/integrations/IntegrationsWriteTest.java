package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import malkkeum.api.core.Config;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.Integrations.Kind;
import malkkeum.api.integrations.Integrations.Section;
import org.junit.jupiter.api.Test;

/** Ports of the merge, preview and card tests in integrations/tests.rs (the console write path). */
class IntegrationsWriteTest {
    static final String HEX64 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(String json) { return new TreeMap<>((Map<String, Object>) SerdeJson.parse(json.replace('\'', '"'))); }

    private static Object j(String json) { return SerdeJson.parse(json.replace('\'', '"')); }

    static Map<String, Object> tossCard() {
        return obj("{'client_key':'test_ck_w','secret_key':'test_sk_w','billing_client_key':'test_ck_b','billing_secret_key':'test_sk_b','security_key':'"
                + HEX64 + "','active':true}");
    }

    @Test
    void mergeKeepsBlankSecretsClearsNullAndDropsUnknown() {
        Map<String, Object> out = Integrations.merge(Section.SOLAPI, obj("{'api_key':'k','api_secret':'old','sender':'0212345678','pf_id':'pf'}"),
                obj("{'api_secret':'','pf_id':null,'sender':'0298765432','evil':'x'}"));
        assertEquals("old", out.get("api_secret"));
        assertEquals("0298765432", out.get("sender"));
        assertFalse(out.containsKey("pf_id"));
        assertFalse(out.containsKey("evil"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void savingOneTemplateKeepsTheOthers() {
        Map<String, Object> current = obj("{'api_key':'k','api_secret':'s','sender':'0212345678','templates':{'booking.arrival':'T1','booking.cancel':'T2'}}");
        Map<String, Object> text = new TreeMap<>(Map.of("templates", "{\"booking.status\":\"T4\"}"));
        assertEquals(3, ((Map<String, Object>) Integrations.merge(Section.SOLAPI, current, text).get("templates")).size(), "a JSON text map merges too");
        assertEquals(j("{'booking.cancel':'T2'}"), Integrations.merge(Section.SOLAPI, current, obj("{'templates':{'booking.arrival':null}}")).get("templates"),
                "null removes one entry");
        assertEquals(current.get("templates"), Integrations.merge(Section.SOLAPI, current, obj("{'templates':{}}")).get("templates"));
        assertEquals("not json", Integrations.merge(Section.SOLAPI, current, obj("{'templates':'not json'}")).get("templates"), "apply refuses it");
        assertEquals(j("{'booking.arrival':'T3','booking.cancel':'T2'}"),
                Integrations.merge(Section.SOLAPI, current, obj("{'templates':{'booking.arrival':'T3'}}")).get("templates"));
    }

    @Test
    void previewMasksSecretsAndShowsKeyFileEmail() {
        assertEquals("••••", Integrations.preview(Kind.SECRET, "abcdef123456"), "no part of a secret shows");
        assertEquals("••••", Integrations.preview(Kind.SECRET, "ab"));
        assertEquals("push@p.iam", Integrations.preview(Kind.FILE, j("{'client_email':'push@p.iam'}")));
        assertEquals("push@p.iam", Integrations.preview(Kind.FILE, "{\"client_email\":\"push@p.iam\"}"));
        assertEquals("••••", Integrations.preview(Kind.FILE, "not json"));
        assertEquals("test", Integrations.preview(Kind.TEXT, "test"), "a switch value shows in full");
        assertNull(Integrations.preview(Kind.TEXT, null));
        assertEquals(j("{'booking.status':'••••'}"), Integrations.preview(Kind.MAP, j("{'booking.status':'T1234'}")));
    }

    @Test
    void everyCardCodeRoundTripsAndPortoneIsNoCard() {
        for (Section s : Integrations.ALL) {
            assertEquals(s, Integrations.card(s.code()).orElseThrow());
            assertTrue(Integrations.fields(s).stream().anyMatch(Integrations.Field::required), s.code());
        }
        assertTrue(Integrations.card("nope").isEmpty());
        assertTrue(Integrations.card("portone").isEmpty(), "an older release's PortOne row has no card");
        assertEquals(10, Integrations.ALL.size());
    }

    @Test
    void tossPaymentsSaveStoresTheSwitchLiveKeysOnTestKeysOff() {
        Map<String, Object> none = new TreeMap<>();
        Function<String, Map<String, Object>> keys = sk -> new TreeMap<>(Map.of("client_key", sk.replace("_sk_", "_ck_"), "secret_key", sk));
        assertEquals(false, Integrations.merge(Section.TOSS_PAYMENTS, none, keys.apply("test_sk_w")).get("active"));
        assertEquals(true, Integrations.merge(Section.TOSS_PAYMENTS, none, keys.apply("live_sk_w")).get("active"));
        Map<String, Object> on = keys.apply("test_sk_w");
        on.put("active", true);
        assertEquals(true, Integrations.merge(Section.TOSS_PAYMENTS, none, on).get("active"), "a switch the owner set wins");
        Map<String, Object> saved = Integrations.merge(Section.TOSS_PAYMENTS, none, on);
        assertEquals(true, Integrations.merge(Section.TOSS_PAYMENTS, saved, keys.apply("live_sk_w")).get("active"), "kept on later saves");
        Map<String, Object> untouched = tossCard();
        untouched.remove("active");
        assertEquals(false, Integrations.merge(Section.TOSS_PAYMENTS, untouched, none).get("active"), "an older card saved without it");
        assertFalse(Integrations.merge(Section.SOLAPI, none, obj("{'api_key':'x'}")).containsKey("active"));
        assertTrue(Integrations.toggleDefault(Section.TOSS_PAYMENTS, "active"), "the switch shows on");
    }

    @Test
    void tossPaymentsMergeKeepsSecretsAndPreviewMasksThem() {
        Map<String, Object> saved = tossCard();
        Map<String, Object> merged = Integrations.merge(Section.TOSS_PAYMENTS, saved, obj("{'secret_key':'','billing_secret_key':'','active':false}"));
        assertEquals("test_sk_w", merged.get("secret_key"), "a blank secret keeps the saved one");
        assertEquals(false, merged.get("active"));
        for (Integrations.Field f : Integrations.fields(Section.TOSS_PAYMENTS)) {
            Object shown = Integrations.preview(f.kind(), saved.get(f.name()));
            switch (f.name()) {
                case "client_key", "billing_client_key" -> assertEquals(saved.get(f.name()), shown, "client keys are public");
                case "secret_key", "billing_secret_key", "security_key" -> assertEquals(Integrations.MASK, shown);
                default -> assertEquals(true, shown);
            }
        }
    }

    @Test
    void keyModeAndFingerprint() {
        assertEquals("test", Integrations.tossKeyMode("test_sk_x"));
        assertEquals("live", Integrations.tossKeyMode("live_sk_x"));
        assertNull(Integrations.tossKeyMode("sk_plain"));
        byte[] key = new byte[32];
        assertEquals(Integrations.keyFingerprint(key, "a"), Integrations.keyFingerprint(key, "a"));
        assertFalse(Integrations.keyFingerprint(key, "a").equals(Integrations.keyFingerprint(key, "b")));
    }

    @Test
    void paymentGatewaysAreTossWhileOfferedOnly() throws Exception {
        Config cfg = Config.from(Map.of("DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x", "JWT_SECRET", "x".repeat(32), "DATA_KEY", "07".repeat(32))::get);
        Integrations base = Integrations.fromConfig(cfg);
        assertEquals(List.of(), base.paymentGateways(List.of("card"), List.of("card")));
        Integrations off = base.apply(Section.TOSS_PAYMENTS, obj("{'client_key':'test_ck_w','secret_key':'test_sk_w','active':false}"));
        assertEquals(List.of(), off.paymentGateways(List.of("card"), List.of("card")), "a card switched off takes no payments");
        Integrations on = base.apply(Section.TOSS_PAYMENTS, obj("{'client_key':'test_ck_w','secret_key':'test_sk_w','active':true}"));
        assertEquals(List.of(Integrations.TOSS), on.paymentGateways(List.of("card"), List.of("card")));
        assertEquals(List.of(), on.paymentGateways(List.of("cheque"), List.of("card")), "an unknown method reaches no gateway");
        assertFalse(cfg.consultFirst(), "CONSULT_FIRST unset: pay at booking");
        assertFalse(Config.from(Map.of("DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x", "JWT_SECRET", "x".repeat(32), "DATA_KEY", "07".repeat(32),
                "CONSULT_FIRST", " false ")::get).consultFirst());
        assertTrue(Config.from(Map.of("DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x", "JWT_SECRET", "x".repeat(32), "DATA_KEY", "07".repeat(32),
                "CONSULT_FIRST", "1")::get).consultFirst());
    }
}
