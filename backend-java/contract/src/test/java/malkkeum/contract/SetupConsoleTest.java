package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callOwner;
import static malkkeum.contract.Common.stepupFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/setup.rs (the console cases: business profile, card masking, Toss key mode, review login, payout
 * transfers, the retired PortOne card) and tests/brand.rs (payout switch, store-build notice). The owner here is a
 * staff row marked owner (the Rust tests create it through the setup code, which the auth suites already cover).
 * The webhook and AWS-template cases need the webhook routes or a server started with instance-backup env; not here.
 */
class SetupConsoleTest extends ConsoleSuite {
    static final String SECURITY_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private Common.Res owner(String method, String uri, String token, String stepup, Object body) { return callOwner(app, method, uri, token, stepup, body); }

    private void unlock(String token, String section) {
        Common.Res r = owner("POST", "/v1/admin/setup/" + section + "/unlock", token, stepupFor(token), null);
        assertEquals(200, r.status(), r.toString());
    }

    private static JsonNode card(JsonNode all, String code) {
        for (JsonNode c : all.get("integrations")) if (c.get("code").asString().equals(code)) return c;
        throw new AssertionError("no card " + code);
    }

    private static boolean noPortone(JsonNode all) {
        for (JsonNode c : all.get("integrations")) if (c.get("code").asString().equals("portone")) return false;
        return true;
    }

    private static String code(Common.Res r) { return r.status() + " " + r.code(); }

    @Test
    void ownerSavesBusinessAndKeysSecretsComeBackMasked() {
        String t = tok(owner());
        Common.Res r = call(app, "PUT", "/v1/admin/setup/business", t, Map.of("name", "다해", "primary_color", "#3b5bfd", "company", Map.of("hosting_provider", "예시호스팅(주)")));
        assertEquals(200, r.status(), r.toString());
        JsonNode brand = call(app, "GET", "/v1/brand", null, null).body();
        assertEquals("다해", brand.get("name").asString());
        assertEquals("#3B5BFD", brand.get("primary_color").asString());
        assertEquals("예시호스팅(주)", brand.get("company").get("hosting_provider").asString(), "seller details are public");
        assertEquals(400, owner("PUT", "/v1/admin/setup/tosspayments", t, stepupFor(t), Map.of("client_key", "test_ck_one0001")).status(), "secret is required");
        Common.Res c = owner("PUT", "/v1/admin/setup/tosspayments", t, stepupFor(t), Map.of("client_key", "test_ck_one0001", "secret_key", "test_sk_secret9876"));
        assertEquals(200, c.status(), c.toString());
        assertEquals("console", c.str("source"));
        for (JsonNode f : c.body().get("fields")) if (f.get("name").asString().equals("secret_key")) assertEquals("••••", f.get("preview").asString());
        String raw = Common.one("SELECT secret FROM integration_settings WHERE section = 'tosspayments'");
        assertFalse(raw.contains("test_sk_secret9876"), "stored encrypted");
        // Blank secret keeps the saved one; the client key is public and shows in full.
        unlock(t, "tosspayments");
        assertEquals(200, call(app, "PUT", "/v1/admin/setup/tosspayments", t, Map.of("client_key", "test_ck_two0002", "secret_key", "")).status());
        JsonNode all = call(app, "GET", "/v1/admin/setup", t, null).body();
        JsonNode toss = card(all, "tosspayments");
        assertEquals("test_ck_two0002", toss.get("fields").get(0).get("preview").asString());
        assertTrue(toss.get("fields").get(1).get("set").asBoolean());
        assertTrue(noPortone(all), "Toss is the only payment card");
        assertEquals(404, call(app, "PUT", "/v1/admin/setup/portone", t, Map.of("store_id", "store-1")).status(), "no PortOne card to save");
        unlock(t, "tosspayments");
        assertEquals(200, call(app, "DELETE", "/v1/admin/setup/tosspayments", t, null).status());
        assertEquals("none", card(call(app, "GET", "/v1/admin/setup", t, null).body(), "tosspayments").get("source").asString());
    }

    @Test
    void tossKeyPrefixSetsTheWizardModeAndTheKeyStaysMasked() {
        String t = tok(owner());
        Common.Res test = call(app, "PUT", "/v1/admin/setup/payout", t, Map.of("mode", "manual", "secret_key", "test_sk_abcdef1234"));
        assertEquals(200, test.status(), test.toString());
        assertEquals("test", test.str("mode"));
        assertFalse(test.body().toString().contains("test_sk_abcdef1234"), "the key itself is never returned");
        unlock(t, "payout");
        Common.Res live = call(app, "PUT", "/v1/admin/setup/payout", t, Map.of("secret_key", "live_sk_zz9876"));
        assertEquals(200, live.status(), live.toString());
        assertEquals("live", live.str("mode"));
        unlock(t, "payout");
        Common.Res b = call(app, "PUT", "/v1/admin/setup/payout", t, Map.of("secret_key", "sk_plain_no_mode"));
        assertEquals(200, b.status(), b.toString());
        assertTrue(b.body().get("mode").isNull(), "an unknown prefix has no mode");
        assertTrue(noPortone(call(app, "GET", "/v1/admin/setup", t, null).body()));
    }

    @Test
    void customerCannotReadSetup() {
        String[] c = Common.login(app, "010-5000-0900", "customer");
        assertEquals(403, call(app, "GET", "/v1/admin/setup", c[0], null).status());
    }

    private Common.Res putReview(String t, Map<String, Object> body) { return owner("PUT", "/v1/admin/setup/review", t, stepupFor(t), body); }

    @Test
    void reviewSamplesSeedTwoBookingsOnceAndOnlyWhileActive() {
        String t = tok(owner());
        Map<String, Object> body = Map.of("phone", "010-9999-0001", "code", "123456");
        Common.Res r = putReview(t, body);
        assertEquals("200 2", r.status() + " " + r.body().get("samples"), r.toString());
        r = putReview(t, body);
        assertEquals("200 0", r.status() + " " + r.body().get("samples"), "saving again adds no samples: " + r);
        assertEquals(2, Common.count("SELECT count(*) FROM bookings"));
    }

    @Test
    void reviewAccountSignsInThroughTheOwnerGateAndNoSmsCodeIsEchoed() {
        String t = tok(owner());
        Common.Res r = putReview(t, Map.of("phone", "010-9999-0001", "code", "123456", "days", 7));
        assertEquals(200, r.status(), r.toString());
        assertEquals(400, putReview(t, Map.of("phone", "010-9999-0001", "code", "12ab")).status());
        Common.Res sent = call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-9999-0001"));
        assertTrue(sent.body().get("dev_code") == null || sent.body().get("dev_code").isNull(), "fixed code is never echoed: " + sent);
        Map<String, Object> verify = new HashMap<>(Map.of("phone", "010-9999-0001", "code", "123456", "audience", "customer"));
        verify.put("consents", Common.requiredConsents());
        r = call(app, "POST", "/v1/auth/verify", null, verify);
        assertEquals(200, r.status(), r.toString());
        assertEquals("403 stepup_required", code(owner("DELETE", "/v1/admin/setup/review", t, null, null)), "switching off needs the owner step-up too");
        assertEquals(200, owner("DELETE", "/v1/admin/setup/review", t, stepupFor(t), null).status());
        call(app, "POST", "/v1/auth/otp", null, Map.of("phone", "010-9999-0001"));
        assertEquals(400, call(app, "POST", "/v1/auth/verify", null, Map.of("phone", "010-9999-0001", "code", "123456", "audience", "customer")).status(),
                "switched off: the fixed code no longer works");
    }

    @Test
    void reviewLoginNeedsTheOwnerStepUpAndRefusesAPhoneSomeoneAlreadyHolds() {
        Object[] o = owner();
        String t = tok(o);
        Map<String, Object> free = Map.of("phone", "010-9999-0001", "code", "123456");
        assertEquals("403 stepup_required", code(owner("PUT", "/v1/admin/setup/review", t, null, free)));
        Common.login(app, "010-5000-0901", "customer");
        UUID pro = Common.one("INSERT INTO pros (phone, name, team_name, status) VALUES ('01050000902', 'pro', 'team', 'verified') RETURNING id");
        sql("INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, 'Member', '01050000903', 'member', 'active')", pro);
        sql("UPDATE staff SET phone = '01050000904' WHERE id = $1", id(o));
        for (String phone : new String[] {"010-5000-0901", "010-5000-0902", "010-5000-0903", "010-5000-0904"}) {
            assertEquals("409 phone_in_use", code(putReview(t, Map.of("phone", phone, "code", "123456"))), phone);
        }
        assertEquals(0, Common.count("SELECT count(*) FROM settings WHERE key = 'review_account'"), "a refused phone stores no review login");
        assertEquals(200, putReview(t, free).status());
        assertEquals(200, putReview(t, free).status(), "the review account's own row is not a conflict");
    }

    @Test
    void onlyTheOwnerCanSwitchTheReviewLoginOnOrOff() {
        String admin = tok(admin());
        assertEquals(403, call(app, "PUT", "/v1/admin/setup/review", admin, Map.of("phone", "010-9999-0001", "code", "123456")).status());
        assertEquals(403, call(app, "DELETE", "/v1/admin/setup/review", admin, null).status());
        assertEquals(0, Common.count("SELECT count(*) FROM settings WHERE key = 'review_account'"), "a refused call stores no review login");
    }

    @Test
    void openTossTransferRefusesManualSwitchAndCardClearUntilItSettles() {
        Object[] o = owner();
        String t = tok(o);
        saveCardRow("payout", "{\"mode\":\"toss\",\"secret_key\":\"live_sk_zz9876\",\"security_key\":\"" + SECURITY_KEY + "\"}", id(o));
        UUID pro = Common.one("INSERT INTO pros (phone, name, team_name, status) VALUES ('01073000101', 'pro', 'team', 'verified') RETURNING id");
        UUID batch = Common.one("""
                INSERT INTO payouts (pro_id, payout_date, amount, items, provider, state, bank, holder, account_enc, account_last4, provider_transfer_id, attempts)
                 VALUES ($1, '2026-11-10', 80000, 1, 'toss', 'sent', 'x', 'x', 'x', '0000', 'tp_open', 1) RETURNING id""", pro);
        unlock(t, "payout");
        assertEquals("409 payout_in_transfer", code(call(app, "PUT", "/v1/admin/setup/payout", t, Map.of("mode", "manual"))));
        assertEquals("409 payout_in_transfer", code(call(app, "DELETE", "/v1/admin/setup/payout", t, null)));
        String saved = Common.one("SELECT secret FROM integration_settings WHERE section = 'payout'");
        assertTrue(open(INTEGRATION_AAD, saved).contains("live_sk_zz9876"), "the card is unchanged while the transfer is open");
        sql("UPDATE payouts SET state = 'paid', provider_transfer_id = 'tp_open' WHERE id = $1", batch);
        Common.Res r = call(app, "PUT", "/v1/admin/setup/payout", t, Map.of("mode", "manual"));
        assertEquals(200, r.status(), "a settled transfer no longer blocks the switch: " + r);
    }

    @Test
    void aPortoneCardSavedByAnOlderReleaseIsIgnored() {
        Object[] o = owner();
        saveCardRow("portone", "{\"store_id\":\"store-1\",\"api_secret\":\"secret-value-9876\"}", id(o));
        Common.Res all = call(app, "GET", "/v1/admin/setup", tok(o), null);
        assertEquals(200, all.status(), all.toString());
        assertTrue(noPortone(all.body()));
        assertFalse(all.body().toString().contains("store-1"), "nothing of the old card is shown");
        assertEquals("[]", all.body().get("payment_gateways").toString(), "the old row takes no payments");
    }

    // ------------------------------------------------------------------ rust: tests/brand.rs (operator)

    @Test
    void tossPayoutSwitchNeedsTheOwnerStepUpAndOpensTheGate() {
        String t = tok(owner());
        assertEquals("403 stepup_required", code(owner("PUT", "/v1/admin/setup/payout/switch", t, null, Map.of("on", true))));
        String a = tok(admin());
        assertEquals(403, owner("PUT", "/v1/admin/setup/payout/switch", a, stepupFor(a), Map.of("on", true)).status(), "not the owner");
        Common.Res r = owner("PUT", "/v1/admin/setup/payout/switch", t, stepupFor(t), Map.of("on", true));
        assertEquals(200, r.status(), r.toString());
        assertTrue(r.body().get("on").asBoolean());
        JsonNode sw = call(app, "GET", "/v1/admin/setup", t, null).body().get("payout_toss_switch");
        assertTrue(sw.get("on").asBoolean(), sw.toString());
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'setup.payout_switch'"));
        r = owner("PUT", "/v1/admin/setup/payout/switch", t, stepupFor(t), Map.of("on", false));
        assertEquals(200, r.status(), r.toString());
        assertFalse(call(app, "GET", "/v1/admin/setup", t, null).body().get("payout_toss_switch").get("on").asBoolean());
    }

    @Test
    void storeBuildNoticeListsChangesUntilTheOwnerAcks() {
        String t = tok(owner());
        JsonNode first = call(app, "GET", "/v1/admin/setup", t, null).body().get("store_build");
        assertEquals("[]", first.get("changed").toString(), "the first read stores today's values as the baseline");
        assertTrue(first.get("acked_at").isNull());
        assertEquals(200, call(app, "PUT", "/v1/admin/setup/business", t, Map.of("name", "새이름", "primary_color", "#112233")).status());
        JsonNode after = call(app, "GET", "/v1/admin/setup", t, null).body().get("store_build");
        assertEquals("[\"name\",\"color\"]", after.get("changed").toString(), after.toString());
        assertEquals(403, call(app, "POST", "/v1/admin/setup/store-build/ack", tok(admin()), Map.of()).status(), "only the owner acks");
        assertEquals("400 invalid_link", code(call(app, "POST", "/v1/admin/setup/store-build/ack", t, Map.of("build_url", "http://x"))));
        assertEquals("403 stepup_required", code(owner("POST", "/v1/admin/setup/store-build/ack", t, null, Map.of())), "a new baseline is a developer write");
        Common.Res ack = owner("POST", "/v1/admin/setup/store-build/ack", t, stepupFor(t), Map.of("build_url", " https://builds.example/1 "));
        assertEquals(200, ack.status(), ack.toString());
        assertEquals("https://builds.example/1", ack.str("build_url"));
        JsonNode done = call(app, "GET", "/v1/admin/setup", t, null).body().get("store_build");
        assertEquals("[]", done.get("changed").toString());
        assertTrue(done.get("acked_at").isString());
    }

    @Test
    void anAdminCannotMoveTheUpdateFloorStoreLinksOrSiteVerification() {
        String dev = tok(owner());
        Map<String, Object> floor = Map.of("name", "다해", "app_store_url", "https://apps.example/1",
                "app_versions", Map.of("customer", Map.of("min_app_version", "1.0.0")));
        assertEquals("403 stepup_required", code(owner("PUT", "/v1/admin/setup/business", dev, null, floor)), "the developer steps up");
        assertEquals(200, owner("PUT", "/v1/admin/setup/business", dev, stepupFor(dev), floor).status());
        String admin = tok(admin());
        Map<String, Object> renamed = Map.of("name", "새이름", "app_store_url", "https://apps.example/1",
                "app_versions", Map.of("customer", Map.of("min_app_version", "1.0.0", "latest_app_version", "1.1.0")));
        assertEquals(200, call(app, "PUT", "/v1/admin/setup/business", admin, renamed).status(), "the rest of the profile stays with admins");
        for (Map<String, Object> bad : List.of(
                Map.of("name", "새이름", "app_store_url", "https://apps.example/1", "app_versions", Map.of("customer", Map.of("min_app_version", "99.0.0"))),
                Map.of("name", "새이름", "app_store_url", "https://evil.example/", "app_versions", Map.of("customer", Map.of("min_app_version", "1.0.0"))),
                Map.of("name", "새이름", "app_store_url", "https://apps.example/1", "google_site_verification", "outsider",
                        "app_versions", Map.of("customer", Map.of("min_app_version", "1.0.0"))))) {
            assertEquals(403, owner("PUT", "/v1/admin/setup/business", admin, stepupFor(admin), bad).status(), bad.toString());
        }
        JsonNode saved = call(app, "GET", "/v1/admin/setup", dev, null).body().get("business");
        assertEquals("1.0.0", saved.path("app_versions").path("customer").path("min_app_version").asString(null));
        assertEquals("https://apps.example/1", saved.path("app_store_url").asString(null));
        assertTrue(saved.path("google_site_verification").isMissingNode(), saved.toString());
    }

    @Test
    void businessProfileRulesAndOverviewShape() {
        String t = tok(owner());
        assertEquals("400 missing_field", code(call(app, "PUT", "/v1/admin/setup/business", t, Map.of("primary_color", "#112233"))));
        assertEquals("400 invalid_color", code(call(app, "PUT", "/v1/admin/setup/business", t, Map.of("name", "a", "primary_color", "blue"))));
        assertEquals("400 invalid_logo", code(call(app, "PUT", "/v1/admin/setup/business", t, Map.of("name", "a", "logo_url", "/files/../etc/passwd"))));
        assertEquals("400 invalid_link", code(call(app, "PUT", "/v1/admin/setup/business", t, Map.of("name", "a", "app_store_url", "http://apps.example"))));
        assertEquals("400 invalid_version", code(call(app, "PUT", "/v1/admin/setup/business", t,
                Map.of("name", "a", "app_versions", Map.of("customer", Map.of("min_app_version", "1.2"))))));
        assertEquals("400 invalid_brand_asset", code(call(app, "PUT", "/v1/admin/setup/business", t, Map.of("name", "a", "brand_assets", Map.of("nope", "x")))));
        assertEquals("400 invalid_input", code(call(app, "PUT", "/v1/admin/setup/business", t, Map.of("name", 5))));
        Common.Res ok = call(app, "PUT", "/v1/admin/setup/business", t, Map.of("name", "  다해 ", "unknown_key", "dropped", "fill_color", "#abcdef"));
        assertEquals(200, ok.status(), ok.toString());
        assertEquals("다해", ok.str("name"));
        assertEquals("#ABCDEF", ok.str("fill_color"));
        assertTrue(ok.body().get("unknown_key") == null);
        JsonNode all = call(app, "GET", "/v1/admin/setup", t, null).body();
        assertEquals(10, all.get("integrations").size(), "every card but PortOne");
        for (String k : new String[] {"counts", "payment_gateways", "toss_webhook_url", "heartbeat_configured", "review_account", "dev_mode"}) {
            assertTrue(all.has(k), k + " in " + all);
        }
        assertTrue(card(all, "tosspayments").get("can_test").asBoolean(), "anyone tests a card never saved");
        assertEquals(400, call(app, "PUT", "/v1/admin/setup/kakao", t, "[1]").status(), "a card takes an object");
    }
}
