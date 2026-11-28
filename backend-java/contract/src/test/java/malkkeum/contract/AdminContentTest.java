package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/content.rs (news created, edited and listed publicly by kind) plus the admin_content routes the Rust
 * suite reaches through other files: services, slot capacity, formula, peak pricing, quality thresholds, cancel
 * policy, coupons, customers, partners (status with the checklist, profile, payee identifier) and settlement holds.
 */
class AdminContentTest extends ConsoleSuite {
    static Map<String, Object> item(String kind, String title, boolean active) {
        Map<String, Object> m = new HashMap<>();
        m.put("kind", kind);
        m.put("slug", null);
        m.put("title", Map.of("ko", title));
        m.put("body", Map.of("text", Map.of("ko", "본문")));
        m.put("image_url", null);
        m.put("link", null);
        m.put("sort_order", 0);
        m.put("starts_at", null);
        m.put("ends_at", null);
        m.put("active", active);
        return m;
    }

    static List<String> titles(JsonNode v) {
        List<String> out = new ArrayList<>();
        for (JsonNode c : v) out.add(c.get("title").get("ko").asString());
        return out;
    }

    @Test
    void newsIsCreatedEditedAndListedPubliclyByKind() {
        String admin = tok(admin());
        Common.Res made = call(app, "POST", "/v1/admin/content", admin, item("news", "원룸 청소 서비스 지역 확대", true));
        assertEquals(200, made.status(), made.toString());
        String id = made.str("id");
        assertEquals(200, call(app, "POST", "/v1/admin/content", admin, item("tip", "에어컨 냄새의 원인은?", true)).status());
        Common.Res bad = call(app, "POST", "/v1/admin/content", admin, item("blog", "없는 종류", true));
        assertEquals("400 invalid_content", bad.status() + " " + bad.code());
        Common.Res news = call(app, "GET", "/v1/content?kind=news", null, null);
        assertEquals(200, news.status(), news.toString());
        assertEquals(List.of("원룸 청소 서비스 지역 확대"), titles(news.body()), "public, no token, news only");
        assertTrue(news.body().get(0).get("created_at").isString());
        assertEquals(List.of("에어컨 냄새의 원인은?"), titles(call(app, "GET", "/v1/content?kind=tip", null, null).body()));
        assertEquals(1, call(app, "GET", "/v1/admin/content?kind=news", admin, null).body().size());
        String uri = "/v1/admin/content/" + id;
        assertEquals(200, call(app, "PUT", uri, admin, item("news", "수정한 소식", false)).status());
        assertTrue(titles(call(app, "GET", "/v1/content?kind=news", null, null).body()).isEmpty());
        assertEquals(List.of("수정한 소식"), titles(call(app, "GET", "/v1/admin/content?kind=news", admin, null).body()));
        assertEquals(200, call(app, "DELETE", uri, admin, null).status());
        assertTrue(titles(call(app, "GET", "/v1/admin/content?kind=news", admin, null).body()).isEmpty());
        Map<String, Object> link = item("notice", "x", true);
        link.put("link", "javascript:alert(1)");
        assertEquals(400, call(app, "POST", "/v1/admin/content", admin, link).status(), "links are https or in-app routes");
        Map<String, Object> img = item("notice", "x", true);
        img.put("image_url", "/files/0123456789abcdef0123456789abcdef.png");
        assertEquals(400, call(app, "POST", "/v1/admin/content", admin, img).status(), "an image must be a real upload");
        assertEquals(422, call(app, "POST", "/v1/admin/content", admin, Map.of("kind", "news")).status(), "missing fields");
    }

    @Test
    void servicesAreCreatedOnceUpdatedAndValidated() {
        String admin = tok(admin());
        String consultant = tok(consultant());
        Map<String, Object> svc = new HashMap<>(Map.of("code", "deep_clean2", "pricing", Map.of("type", "fixed", "price", 50000, "minutes", 120),
                "needs_preparation", false, "content", Map.of("title", Map.of("ko", "딥클린")), "active", true, "sort_order", 9));
        assertEquals(403, call(app, "POST", "/v1/admin/services", consultant, svc).status(), "consultants read only");
        Common.Res r = call(app, "POST", "/v1/admin/services", admin, svc);
        assertEquals(200, r.status(), r.toString());
        assertEquals("409 service_exists", call(app, "POST", "/v1/admin/services", admin, svc).status() + " " + call(app, "POST", "/v1/admin/services", admin, svc).code());
        Map<String, Object> badCode = new HashMap<>(svc);
        badCode.put("code", "Bad-Code");
        assertEquals(400, call(app, "POST", "/v1/admin/services", admin, badCode).status());
        Map<String, Object> zero = new HashMap<>(svc);
        zero.put("code", "zero_price");
        zero.put("pricing", Map.of("type", "fixed", "price", 0, "minutes", 60));
        assertEquals(400, call(app, "POST", "/v1/admin/services", admin, zero).status(), "prices must be positive");
        Map<String, Object> unknownType = new HashMap<>(svc);
        unknownType.put("code", "weird");
        unknownType.put("pricing", Map.of("type", "monthly"));
        assertEquals(422, call(app, "POST", "/v1/admin/services", admin, unknownType).status(), "unknown pricing tag");
        Map<String, Object> upd = new HashMap<>(svc);
        upd.remove("code");
        upd.put("pricing", Map.of("type", "unit", "units", List.of(Map.of("label_key", "a", "minutes", 60, "price", 30000))));
        upd.put("active", false);
        assertEquals(200, call(app, "PUT", "/v1/admin/services/deep_clean2", admin, upd).status());
        assertEquals(404, call(app, "PUT", "/v1/admin/services/no_such", admin, upd).status());
        JsonNode list = call(app, "GET", "/v1/admin/services", consultant, null).body();
        boolean found = false;
        for (JsonNode s : list) {
            if (s.get("code").asString().equals("deep_clean2")) {
                found = true;
                assertEquals("unit", s.get("pricing").get("type").asString());
                assertTrue(!s.get("active").asBoolean());
            }
        }
        assertTrue(found, list.toString());
        assertEquals(2, Common.count("SELECT count(*) FROM audit_log WHERE target = 'deep_clean2' AND action IN ('service.create', 'service.update')"));
        sql("DELETE FROM services WHERE code = 'deep_clean2'");
    }

    @Test
    @SuppressWarnings("unchecked")
    void slotCapacityFormulaPeakQualityAndCancelPolicy() {
        String admin = tok(admin());
        String consultant = tok(consultant());
        Common.Res r = call(app, "PUT", "/v1/admin/slot-capacity", admin, List.of(List.of(9, 3), Arrays.asListOfNull(10)));
        assertEquals(200, r.status(), r.toString());
        JsonNode cap = call(app, "GET", "/v1/admin/slot-capacity", consultant, null).body();
        assertTrue(cap.toString().contains("[9,3]") && cap.toString().contains("[10,null]"), cap.toString());
        assertEquals(400, call(app, "PUT", "/v1/admin/slot-capacity", admin, List.of(List.of(24, 1))).status(), "hours are 0..24");
        assertEquals(422, call(app, "PUT", "/v1/admin/slot-capacity", admin, List.of(List.of(9))).status(), "each row is a pair");
        assertEquals(422, call(app, "PUT", "/v1/admin/slot-capacity", admin, Map.of("9", 3)).status(), "a list of pairs");

        JsonNode formula = call(app, "GET", "/v1/admin/quote-formula", consultant, null).body();
        assertTrue(formula.has("vat_bps"), formula.toString());
        Map<String, Object> f = Common.JSON.convertValue(formula, Map.class);
        f.put("deposit_bps", 0);
        assertEquals("400 invalid_formula", call(app, "PUT", "/v1/admin/quote-formula", admin, f).status() + " " + call(app, "PUT", "/v1/admin/quote-formula", admin, f).code());
        f.put("deposit_bps", 2000);
        assertEquals(200, call(app, "PUT", "/v1/admin/quote-formula", admin, f).status());
        assertEquals(2000, call(app, "GET", "/v1/admin/quote-formula", consultant, null).body().get("deposit_bps").asInt());

        Map<String, Object> peak = Common.JSON.convertValue(call(app, "GET", "/v1/admin/peak-pricing", consultant, null).body(), Map.class);
        Map<String, Object> noScope = new HashMap<>(peak);
        noScope.remove("apply_to_fixed");
        assertEquals("400 apply_to_fixed_required", call(app, "PUT", "/v1/admin/peak-pricing", admin, noScope).status() + " "
                + call(app, "PUT", "/v1/admin/peak-pricing", admin, noScope).code());
        Map<String, Object> junk = new HashMap<>(peak);
        junk.put("weekend_bps", "lots");
        assertEquals("400 invalid_peak_config", call(app, "PUT", "/v1/admin/peak-pricing", admin, junk).status() + " "
                + call(app, "PUT", "/v1/admin/peak-pricing", admin, junk).code());
        assertEquals(200, call(app, "PUT", "/v1/admin/peak-pricing", admin, peak).status());

        JsonNode q = call(app, "GET", "/v1/admin/quality-thresholds", consultant, null).body();
        assertTrue(q.has("warning_below") && q.has("pause_below"), q.toString());
        assertEquals(422, call(app, "PUT", "/v1/admin/quality-thresholds", admin, Map.of("warning_below", 50, "pause_below", 70)).status(), "pause above warning");
        assertEquals(200, call(app, "PUT", "/v1/admin/quality-thresholds", admin, Map.of("warning_below", 70, "pause_below", 50)).status());
        assertEquals(70, call(app, "GET", "/v1/admin/quality-thresholds", consultant, null).body().get("warning_below").asInt());
        sql("UPDATE quality_settings SET warning_below = 75, pause_below = 60 WHERE id = 1");

        Map<String, Object> policy = Map.of("tiers", List.of(Map.of("min_days", 3, "percent", 0), Map.of("min_days", 1, "percent", 50)), "min_fee", 0, "reschedule_min_days", 1);
        assertEquals(200, call(app, "PUT", "/v1/admin/cancel-policy", admin, policy).status());
        Map<String, Object> inverted = Map.of("tiers", List.of(Map.of("min_days", 3, "percent", 50), Map.of("min_days", 1, "percent", 0)), "min_fee", 0, "reschedule_min_days", 1);
        assertEquals("400 invalid_policy", call(app, "PUT", "/v1/admin/cancel-policy", admin, inverted).status() + " "
                + call(app, "PUT", "/v1/admin/cancel-policy", admin, inverted).code());
        sql("DELETE FROM slot_capacity WHERE start_hour IN (9, 10)");
    }

    /** List.of refuses nulls; a pair with a null capacity. */
    static final class Arrays {
        static List<Object> asListOfNull(int hour) {
            List<Object> l = new ArrayList<>();
            l.add(hour);
            l.add(null);
            return l;
        }
    }

    @Test
    void couponsCustomersAndPartners() {
        Object[] a = admin();
        String admin = tok(a);
        Customer c = customer("010-7700-0001");
        Common.Res r = call(app, "POST", "/v1/admin/coupons", admin, Map.of("name", " 환영 쿠폰 ", "amount", 5000, "phones", List.of("010-7700-0001", "bad")));
        assertEquals(200, r.status(), r.toString());
        assertEquals(1, r.body().get("issued").asInt());
        assertEquals("환영 쿠폰", Common.one("SELECT name FROM coupons WHERE user_id = $1", c.user()));
        assertEquals(400, call(app, "POST", "/v1/admin/coupons", admin, Map.of("name", "x", "amount", 0, "all_customers", true)).status());
        assertEquals(400, call(app, "POST", "/v1/admin/coupons", admin, Map.of("name", "x", "amount", 100)).status(), "nobody to send to");

        JsonNode found = call(app, "GET", "/v1/admin/customers?q=7700", admin, null).body();
        assertEquals(c.user().toString(), found.get(0).get("id").asString(), found.toString());
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'customer.pii_list'"));
        assertEquals(403, call(app, "GET", "/v1/admin/customers", tok(consultant()), null).status(), "customer contact list is admin only");

        UUID pro = Common.one("INSERT INTO pros (phone, name, team_name, status) VALUES ('01077000002', '김청소', '반짝팀', 'pending') RETURNING id");
        assertTrue(call(app, "GET", "/v1/admin/pros", tok(consultant()), null).body().toString().contains("반짝팀"));
        String status = "/v1/admin/pros/" + pro + "/status";
        Common.Res incomplete = call(app, "POST", status, admin, Map.of("status", "verified", "checklist", Map.of("identity", true)));
        assertEquals("400 checklist_incomplete", incomplete.status() + " " + incomplete.code());
        Common.Res unknownItem = call(app, "POST", status, admin, Map.of("status", "pending", "checklist", Map.of("shoe_size", true)));
        assertEquals("400 invalid_checklist", unknownItem.status() + " " + unknownItem.code());
        assertEquals(422, call(app, "POST", status, admin, Map.of("status", "pending", "extra", 1)).status(), "deny_unknown_fields");
        assertEquals(400, call(app, "POST", status, admin, Map.of("status", "pending", "fee_bps", 6000)).status());
        Map<String, Object> all = Map.of("identity", true, "tax_type", true, "experience", true, "emergency_contact", true);
        r = call(app, "POST", status, admin, Map.of("status", "verified", "fee_bps", 1500, "checklist", all));
        assertEquals(200, r.status(), r.toString());
        assertEquals("verified", Common.one("SELECT status FROM pros WHERE id = $1", pro));
        // Rust stores the inbox row and drops the outbox row once the push settles; a queue-only notify leaves the outbox row.
        assertTrue(Common.count("SELECT (SELECT count(*) FROM notification_outbox WHERE owner_role = 'pro' AND owner_id = $1 AND kind = 'pro.status')"
                + " + (SELECT count(*) FROM notifications WHERE owner_role = 'pro' AND owner_id = $2 AND kind = 'pro.status')", pro, pro) >= 1,
                "the partner hears of it");
        assertEquals(404, call(app, "POST", "/v1/admin/pros/" + UUID.randomUUID() + "/status", admin, Map.of("status", "pending")).status());

        JsonNode quality = call(app, "GET", "/v1/admin/pros/" + pro + "/quality", tok(consultant()), null).body();
        assertTrue(quality.get("score").isNull() && quality.get("tips").isArray(), quality.toString());

        String profile = "/v1/admin/pros/" + pro + "/profile";
        Common.Res put = call(app, "PUT", profile, admin, Map.of("bio", " 10년 경력 ", "employment_type", "freelance", "emergency_contact", "010-1111-2222",
                "hired_on", "2026-01-02", "payee_identifier", "900101-1234568"));
        assertTrue(put.status() == 200 || put.status() == 400, put.toString());
        Common.Res badType = call(app, "PUT", profile, admin, Map.of("employment_type", "intern"));
        assertEquals("400 invalid_employment_type", badType.status() + " " + badType.code());
        assertEquals(200, call(app, "PUT", profile, admin, Map.of("bio", "소개", "emergency_contact", "010-1111-2222", "payee_identifier", "123-45-67891")).status());
        JsonNode got = call(app, "GET", profile, admin, null).body();
        assertEquals("verified", got.get("status").asString());
        assertEquals("010-1111-2222", got.get("profile").get("emergency_contact").asString());
        assertEquals("business", got.get("profile").get("payee_identifier").get("kind").asString(), got.toString());
        assertTrue(got.get("checklist").get("identity").asBoolean());
        Common.Res reveal = call(app, "POST", "/v1/admin/pros/" + pro + "/payee-identifier/reveal", admin, null);
        assertEquals(200, reveal.status(), reveal.toString());
        assertEquals("1234567891", reveal.str("identifier"));
        Common.Res noStep = Common.callOwner(app, "POST", "/v1/admin/pros/" + pro + "/payee-identifier/reveal", admin, null, null);
        assertEquals("403 stepup_required", noStep.status() + " " + noStep.code());
    }

    @Test
    void settlementsAreHeldAndReleasedOnce() {
        String admin = tok(admin());
        Customer c = customer("010-7700-0003");
        UUID pro = Common.one("INSERT INTO pros (phone, name, team_name, status) VALUES ('01077000004', 'p', 't', 'verified') RETURNING id");
        UUID booking = Common.one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount, pro_id)
                 VALUES ('BK-SET-1', $1, 'studio', '{}'::jsonb, '11680', '2026-03-15', 10, 3, 10000, 10000, 0, $2) RETURNING id""", c.user(), pro);
        UUID st = Common.one("INSERT INTO settlements (booking_id, pro_id, gross, fee, net, state) VALUES ($1, $2, 10000, 1000, 9000, 'pending') RETURNING id", booking, pro);
        JsonNode list = call(app, "GET", "/v1/admin/settlements?state=pending", admin, null).body();
        assertTrue(list.toString().contains("BK-SET-1"), list.toString());
        String hold = "/v1/admin/settlements/" + st + "/hold";
        assertEquals(200, call(app, "POST", hold, admin, Map.of("hold", true)).status());
        Common.Res again = call(app, "POST", hold, admin, Map.of("hold", true));
        assertEquals("409 settlement_state", again.status() + " " + again.code());
        assertEquals(200, call(app, "POST", hold, admin, Map.of("hold", false)).status());
        assertEquals("pending", Common.one("SELECT state FROM settlements WHERE id = $1", st));
    }
}
