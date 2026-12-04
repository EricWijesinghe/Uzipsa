package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The customer account routes: tests/privacy.rs (consents, export, deletion), tests/address.rs and flows.rs (search
 * guards, the district rules on saved addresses), plus the profile, welcome pack, coupons, devices and notifications of
 * routes/me.rs.
 */
class MeTest {
    final Target app = Target.underTest();

    @BeforeEach
    void fresh() {
        assumeTrue(Bk.enabled(), "CONTRACT_DATABASE_URL, CONTRACT_JWT_SECRET and CONTRACT_DATA_KEY not set");
        Bk.reset();
    }

    static Map<String, Object> consents(Object... kindGranted) {
        List<Object> list = new ArrayList<>();
        for (int i = 0; i < kindGranted.length; i += 2) list.add(Common.grant((String) kindGranted[i], (Boolean) kindGranted[i + 1]));
        return Map.of("consents", list);
    }

    static JsonNode item(JsonNode state, String kind) {
        for (JsonNode i : state.get("items")) if (i.get("kind").asString().equals(kind)) return i;
        throw new AssertionError(kind);
    }

    @Test
    void locationTermsConsentIsRecordedOnItsOwnAndWithdrawable() {
        Bk.Customer c = Bk.customer(app, "010-8100-0009");
        assertTrue(!item(call(app, "GET", "/v1/me/consents", c.token(), null).body(), "location").get("granted").asBoolean());
        Common.Res s = call(app, "PUT", "/v1/me/consents", c.token(), consents("location", true));
        assertEquals(200, s.status(), s.toString());
        assertTrue(item(s.body(), "location").get("granted").asBoolean());
        assertTrue(!s.body().get("reconsent_required").asBoolean());
        s = call(app, "PUT", "/v1/me/consents", c.token(), consents("location", false));
        assertTrue(!item(s.body(), "location").get("granted").asBoolean());
        assertEquals(2L, Common.count("SELECT count(*) FROM user_consents WHERE user_id = $1 AND kind = 'location'", c.user()));
    }

    @Test
    void requiredConsentsGateTheServiceAndMarketingIsWithdrawable() {
        Bk.Customer c = Bk.customer(app, "010-8100-0001");
        Common.Res s = call(app, "GET", "/v1/me/consents", c.token(), null);
        assertTrue(!s.body().get("reconsent_required").asBoolean());
        assertEquals(5, s.body().get("items").size());
        Common.Res r = call(app, "PUT", "/v1/me/consents", c.token(), consents("terms", false));
        assertEquals(List.of(400, "required_consent"), List.of(r.status(), r.code()));
        r = call(app, "PUT", "/v1/me/consents", c.token(), Map.of("consents", List.of(Map.of("kind", "terms", "granted", true, "version", "2020-01-01"))));
        assertEquals(List.of(400, "stale_consent_version"), List.of(r.status(), r.code()));
        r = call(app, "PUT", "/v1/me/consents", c.token(), Map.of("consents", Common.requiredConsents()));
        assertEquals(200, r.status(), r.toString());
        assertEquals(200, call(app, "PUT", "/v1/me/consents", c.token(), consents("marketing", true)).status());
        assertEquals(200, call(app, "PUT", "/v1/me/consents", c.token(), consents("marketing", false)).status());
        assertEquals(8L, Common.count("SELECT count(*) FROM user_consents WHERE user_id = $1", c.user()));
        r = call(app, "PUT", "/v1/me/consents", c.token(), Map.of("consents", List.of()));
        assertEquals(List.of(400, "invalid_consents"), List.of(r.status(), r.code()));
        r = call(app, "PUT", "/v1/me/consents", c.token(), consents("marketing", true, "marketing", false));
        assertEquals(List.of(400, "duplicate_consent_kind"), List.of(r.status(), r.code()));
    }

    @Test
    void regrantingAtTheNewPolicyVersionClearsReconsentAndOverseasCanBeWithdrawn() {
        Bk.Customer c = Bk.customer(app, "010-8100-0006");
        Common.exec("""
                INSERT INTO user_consents (user_id, kind, version, granted)
                 SELECT $1, kind, '2000-01-01', true FROM unnest(ARRAY['terms', 'privacy', 'overseas_transfer']) AS kind""", c.user());
        assertTrue(call(app, "GET", "/v1/me/consents", c.token(), null).body().get("reconsent_required").asBoolean());
        List<Object> all = new ArrayList<>(Common.requiredConsents());
        all.add(Common.grant("marketing", false));
        all.add(Common.grant("location", false));
        Common.Res r = call(app, "PUT", "/v1/me/consents", c.token(), Map.of("consents", all));
        assertEquals(200, r.status(), r.toString());
        assertTrue(!r.body().get("reconsent_required").asBoolean());
        r = call(app, "PUT", "/v1/me/consents", c.token(), consents("overseas_transfer", false));
        assertEquals(200, r.status());
        JsonNode s = call(app, "GET", "/v1/me/consents", c.token(), null).body();
        assertTrue(!s.get("reconsent_required").asBoolean(), "a withdrawn overseas consent is not asked again");
        assertTrue(!item(s, "overseas_transfer").get("granted").asBoolean());
        assertTrue(!item(s, "overseas_transfer").get("required").asBoolean());
    }

    @Test
    void exportContainsTheCustomersDataButNoGatewayKeys() {
        Bk.Customer c = Bk.customer(app, "010-8100-0003");
        Common.Res doc = call(app, "GET", "/v1/me/export", c.token(), null);
        assertEquals(200, doc.status());
        assertTrue(doc.body().path("profile").path("phone").isString());
        assertEquals(1, doc.body().get("addresses").size());
        assertEquals("test card", doc.body().path("payment_methods").path(0).path("display_name").asString());
        assertTrue(!doc.body().toString().contains("bk_test_"), "billing keys never leave the server");
        assertTrue(doc.body().path("leads").isArray(), "the customer's consult requests (Uzipsa only, M2.6)");
        assertEquals(25, doc.body().size(), "every section: " + doc.body().propertyNames());
    }

    @Test
    void deletionAnonymisesAndRemovesDevicesButKeepsRecords() {
        Bk.Customer c = Bk.customer(app, "010-8100-0004");
        String desk = Bk.desk();
        UUID booking = Bk.requestId(app, c, Bk.weekdayIn(5));
        Bk.sendOk(app, desk, booking, 45_000, Bk.weekdayIn(7), 9);
        Common.exec("INSERT INTO push_tokens (token, owner_role, owner_id, platform) VALUES ('tok-del-1', 'customer', $1, 'android')", c.user());
        Common.exec("""
                INSERT INTO waitlist_entries (id, user_id, service_code, visit_date, start_hour, end_hour, body, status, offer_expires_at)
                 VALUES (gen_random_uuid(), $1, 'studio', $2, 9, 10, '{"x":1}', 'offered', now() + interval '10 minutes')""", c.user(), Bk.weekdayIn(9));
        Common.Res r = call(app, "DELETE", "/v1/me", c.token(), null);
        assertEquals(200, r.status(), r.toString());
        List<Object> u = Common.rows("SELECT phone, name, deleted_at IS NOT NULL FROM users WHERE id = $1", c.user()).getFirst();
        assertTrue(((String) u.get(0)).startsWith("deleted:") && ((String) u.get(1)).isEmpty() && (Boolean) u.get(2));
        assertEquals(0L, Common.count("SELECT count(*) FROM addresses WHERE user_id = $1", c.user()));
        assertEquals("", Common.one("SELECT billing_key FROM payment_methods WHERE id = $1", c.card()));
        assertEquals(0L, Common.count("SELECT count(*) FROM push_tokens WHERE owner_id = $1", c.user()));
        assertEquals(1L, Common.count("SELECT count(*) FROM bookings WHERE id = $1", booking));
        assertEquals(3L, Common.count("SELECT count(*) FROM user_consents WHERE user_id = $1", c.user()), "consent evidence kept");
        assertEquals(List.of(List.of("cancelled", "{}")), Common.rows("SELECT status, body::text FROM waitlist_entries WHERE user_id = $1", c.user()));
        assertEquals(1L, Common.count("SELECT count(*) FROM refresh_tokens WHERE subject = $1 AND revoked_at IS NOT NULL", c.user()));
        // Safe to run twice: the token is no longer a customer's profile.
        assertEquals(404, call(app, "GET", "/v1/me", c.token(), null).status());
        assertEquals(200, call(app, "DELETE", "/v1/me", c.token(), null).status());
    }

    @Test
    void profilePatchIssuesTheWelcomePackOnceAndValidates() {
        Bk.Customer c = Bk.customer(app, "010-8100-0010");
        Common.Res p = call(app, "GET", "/v1/me", c.token(), null);
        assertEquals(200, p.status());
        assertEquals("01081000010", p.str("phone"));
        assertTrue(p.body().get("phone_verified").asBoolean());
        assertEquals("[]", p.body().get("logins").toString());
        Common.Res r = call(app, "PATCH", "/v1/me", c.token(), Map.of("name", "가".repeat(41)));
        assertEquals(List.of(400, "name_too_long"), List.of(r.status(), r.code()));
        r = call(app, "PATCH", "/v1/me", c.token(), Map.of("email", "nope"));
        assertEquals(List.of(400, "invalid_email"), List.of(r.status(), r.code()));
        r = call(app, "PATCH", "/v1/me", c.token(), Map.of("locale", "fr"));
        assertEquals(List.of(400, "invalid_locale"), List.of(r.status(), r.code()));
        r = call(app, "PATCH", "/v1/me", c.token(), Map.of("name", "  홍길동 ", "locale", "en", "email", "a@b.c"));
        assertEquals(200, r.status(), r.toString());
        assertEquals(List.of("홍길동", "en", "a@b.c"), List.of(r.str("name"), r.str("locale"), r.str("email")));
        long issued = Common.count("SELECT count(*) FROM coupons WHERE user_id = $1 AND campaign = 'welcome'", c.user());
        assertTrue(issued > 0, "welcome pack issued");
        call(app, "PATCH", "/v1/me", c.token(), Map.of("name", "다시"));
        assertEquals(issued, Common.count("SELECT count(*) FROM coupons WHERE user_id = $1 AND campaign = 'welcome'", c.user()), "once per account");
        JsonNode coupons = call(app, "GET", "/v1/me/coupons", c.token(), null).body();
        assertEquals(issued, coupons.size());
    }

    @Test
    void addressesFollowTheDistrictRules() {
        Bk.Customer c = Bk.customer(app, "010-8100-0011");
        Map<String, Object> base = new HashMap<>(Map.of("kind", "home", "label", "집", "road_address", "테헤란로 152", "detail", "101호", "district_code", Bk.DISTRICT,
                "size_pyeong", 24));
        Common.Res r = call(app, "POST", "/v1/me/addresses", c.token(), base);
        assertEquals(200, r.status(), r.toString());
        assertEquals("서울특별시 강남구 테헤란로 152", r.str("road_address"), "a typed road takes the chosen district");
        String id = r.str("id");
        Map<String, Object> wrong = new HashMap<>(base);
        wrong.put("road_address", "서울특별시 서초구 서초대로 1");
        r = call(app, "POST", "/v1/me/addresses", c.token(), wrong);
        assertEquals(List.of(400, "invalid_address"), List.of(r.status(), r.code()), "the road must match its district");
        // Outside Seoul: 나주시 (46170) saves as juso.go.kr writes it, a 광주 road under the 나주 code does not.
        Map<String, Object> naju = new HashMap<>(base);
        naju.put("road_address", "전라남도 나주시 빛가람로 101");
        naju.put("district_code", "46170");
        r = call(app, "POST", "/v1/me/addresses", c.token(), naju);
        assertEquals(List.of(200, "전라남도 나주시 빛가람로 101"), List.of(r.status(), r.str("road_address")), r.toString());
        assertEquals(200, call(app, "DELETE", "/v1/me/addresses/" + r.str("id"), c.token(), null).status());
        naju.put("road_address", "광주광역시 남구 봉선로 12");
        r = call(app, "POST", "/v1/me/addresses", c.token(), naju);
        assertEquals(List.of(400, "invalid_address"), List.of(r.status(), r.code()), "a 광주 road under the 나주 code");
        Map<String, Object> edit = new HashMap<>(base);
        edit.put("label", "회사");
        edit.put("kind", "office");
        edit.put("household", Map.of("pets", List.of(Map.of("kind", "cat", "count", 2))));
        r = call(app, "PUT", "/v1/me/addresses/" + id, c.token(), edit);
        assertEquals(200, r.status(), r.toString());
        assertEquals(2, r.body().path("household").path("pets").path(0).path("count").asInt());
        edit.put("household", Map.of("pets", List.of(Map.of("kind", "lion", "count", 1))));
        r = call(app, "PUT", "/v1/me/addresses/" + id, c.token(), edit);
        assertEquals(List.of(400, "invalid_household"), List.of(r.status(), r.code()));
        assertEquals(2, call(app, "GET", "/v1/me/addresses", c.token(), null).body().size());
        assertEquals(200, call(app, "DELETE", "/v1/me/addresses/" + id, c.token(), null).status());
        assertEquals(404, call(app, "DELETE", "/v1/me/addresses/" + id, c.token(), null).status());
        assertEquals(404, call(app, "PUT", "/v1/me/addresses/" + UUID.randomUUID(), c.token(), base).status());
    }

    @Test
    void searchNeedsASignedInCustomerOrPartnerAndFeaturesStayPublic() {
        assertEquals(401, call(app, "GET", "/v1/address/search?q=테헤란로", null, null).status());
        String staff = Bk.desk();
        assertEquals(403, call(app, "GET", "/v1/address/search?q=테헤란로", staff, null).status());
        Bk.Customer c = Bk.customer(app, "010-8100-0012");
        Common.Res r = call(app, "GET", "/v1/address/search?q=테헤란로", c.token(), null);
        assertEquals(List.of(503, "provider_not_configured"), List.of(r.status(), r.code()), "no juso key on file");
        assertEquals(400, call(app, "GET", "/v1/address/search?q=x&page=abc", c.token(), null).status());
        Common.Res f = call(app, "GET", "/v1/features", null, null);
        assertEquals(200, f.status());
        assertTrue(f.body().has("address_search"));
    }

    @Test
    void pushTokensAndNotifications() {
        Bk.Customer c = Bk.customer(app, "010-8100-0013");
        Common.Res r = call(app, "POST", "/v1/me/push-token", c.token(), Map.of("token", "tok-1", "platform", "beos"));
        assertEquals(List.of(400, "invalid_push_token"), List.of(r.status(), r.code()));
        assertEquals(200, call(app, "POST", "/v1/me/push-token", c.token(), Map.of("token", "tok-1", "platform", "android")).status());
        String staff = Bk.desk();
        assertEquals(200, call(app, "POST", "/v1/me/push-token", staff, Map.of("token", "tok-2", "platform", "web")).status());
        assertEquals(List.of(List.of("tok-1", "customer"), List.of("tok-2", "staff")), Common.rows("SELECT token, owner_role FROM push_tokens ORDER BY token"));
        assertEquals(200, call(app, "DELETE", "/v1/me/push-token", staff, Map.of("token", "tok-1")).status());
        assertEquals(2L, Common.count("SELECT count(*) FROM push_tokens"), "only the caller's own token goes");
        for (int i = 0; i < 3; i++) {
            Common.exec("INSERT INTO notifications (owner_role, owner_id, kind, data, created_at) VALUES ('customer', $1, 'k', '{}', now() - make_interval(mins => $2))",
                    c.user(), i);
        }
        Target.Response page = app.get("/v1/me/notifications?limit=2", "authorization", "Bearer " + c.token());
        assertEquals(200, page.status());
        String cursor = page.header("x-next-cursor");
        assertTrue(cursor != null, "a full page has a cursor");
        Target.Response next = app.get("/v1/me/notifications?limit=2&cursor=" + cursor, "authorization", "Bearer " + c.token());
        assertEquals(1, ((List<?>) next.json()).size());
        assertEquals(400, app.get("/v1/me/notifications?cursor=bad!", "authorization", "Bearer " + c.token()).status());
        assertEquals(200, call(app, "POST", "/v1/me/notifications/read", c.token(), null).status());
        assertEquals(0L, Common.count("SELECT count(*) FROM notifications WHERE owner_id = $1 AND read_at IS NULL", c.user()));
    }
}
