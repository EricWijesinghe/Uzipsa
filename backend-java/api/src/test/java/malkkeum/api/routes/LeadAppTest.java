package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** M2.6 over HTTP: the public lead form, the staff pool, the price matrix and its quote, all behind feature.leads. */
class LeadAppTest {
    private static final String REGION = "lead-test";
    private static MoneyApp app;
    private Staff admin;
    private Staff consultant;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            Features.set(app.db, Features.LEADS, false);
            app.close();
        }
    }

    @BeforeEach
    void fresh() {
        app.db.sql("DELETE FROM leads").update();
        app.db.sql("DELETE FROM price_matrix").update();
        app.db.sql("DELETE FROM price_addons").update();
        app.db.sql("DELETE FROM rate_limits WHERE key LIKE 'lead_ip:%'").update();
        app.db.sql("UPDATE price_adjustments SET multiplier = 1.150 WHERE kind = 'condition' AND code = 'occupied'").update();
        Sql.on(app.db, "INSERT INTO regions (code, name) VALUES ($1, '리드시') ON CONFLICT (code) DO NOTHING", REGION).update();
        Features.set(app.db, Features.LEADS, true);
        admin = app.staff("admin");
        consultant = app.staff("consultant");
    }

    private static Map<String, Object> form(String kind, Object... extra) {
        Map<String, Object> m = Json.obj("kind", kind, "phone", "010-2222-3333", "name", "김고객", "consent", true, "third_party_consent", true);
        for (int i = 0; i + 1 < extra.length; i += 2) m.put((String) extra[i], extra[i + 1]);
        return m;
    }

    private long priceRow(long perPyeong) throws Exception {
        Res r = app.call("POST", "/v1/admin/price-matrix", admin.token(), Json.obj("region_code", REGION, "service", "move_in",
                "price_per_pyeong", perPyeong, "tiers", List.of(Json.obj("max_pyeong", 10, "multiplier", 2), Json.obj("max_pyeong", null, "multiplier", 1))));
        assertEquals(201, r.status(), r.toString());
        return ((Number) r.at("id")).longValue();
    }

    @Test
    void offEverythingAnswers404() throws Exception {
        Features.set(app.db, Features.LEADS, false);
        assertEquals(404, app.call("POST", "/v1/leads", null, form("blind")).status());
        assertEquals(404, app.call("GET", "/v1/admin/leads", consultant.token(), null).status());
        assertEquals(404, app.call("GET", "/v1/admin/price-matrix", consultant.token(), null).status());
        assertEquals(0, app.count("SELECT count(*) FROM leads"));
    }

    @Test
    void aBlindRequestLandsInThePoolWithoutAnEstimate() throws Exception {
        Res r = app.call("POST", "/v1/leads", null, form("blind", "address", "광주 서구 1-2", "message", "거실 블라인드"));
        assertEquals(201, r.status(), r.toString());
        assertNull(r.at("estimate"));
        Res pool = app.call("GET", "/v1/admin/leads?status=new&kind=blind", consultant.token(), null);
        assertEquals(200, pool.status());
        List<?> items = (List<?>) pool.at("items");
        assertEquals(1, items.size());
        assertEquals("01022223333", Json.str(items.get(0), "phone"));
        assertEquals("거실 블라인드", Json.str(items.get(0), "payload", "message"));
        assertEquals(1, app.count("SELECT count(*) FROM leads WHERE ip_hash IS NOT NULL AND third_party_at IS NOT NULL"));
        Map<String, Object> noHandOff = form("blind");
        noHandOff.remove("third_party_consent");
        assertEquals("third_party_consent_required", app.call("POST", "/v1/leads", null, noHandOff).code());
        // a size on a curtain request is kept for the partner but never priced as a cleaning
        priceRow(11000);
        Res sized = app.call("POST", "/v1/leads", null, form("blind", "area_pyeong", 8));
        assertEquals(201, sized.status(), sized.toString());
        assertNull(sized.at("estimate"));
    }

    @Test
    void aSizedRequestGetsTheMatrixEstimateWithAddons() throws Exception {
        priceRow(11000);
        app.db.sql("INSERT INTO price_addons (code, name, price) VALUES ('balcony', '베란다', 30000)").update();
        Res r = app.call("POST", "/v1/leads", null, form("text_estimate", "area_pyeong", 8, "region_code", REGION, "house_state", "occupied",
                "housing", "villa", "addons", List.of("balcony")));
        assertEquals(201, r.status(), r.toString());
        // 11,000 × 2 × 8 = 176,000; × 1.15 × 1.05 = 212,520; + 30,000
        assertEquals(242520L, ((Number) r.at("estimate", "total")).longValue());
        assertEquals(242520L, app.count("SELECT estimate FROM leads"));
        Object lead = ((List<?>) app.call("GET", "/v1/admin/leads", consultant.token(), null).at("items")).get(0);
        assertEquals("balcony", Json.str(((List<?>) Json.at(lead, "options")).get(0), "code"));
        assertEquals("unknown_addon", app.call("POST", "/v1/leads", null, form("text_estimate", "area_pyeong", 8, "addons", List.of("nope"))).code());
    }

    @Test
    void theTwentyFirstFormInAnHourFromOneAddressIs429() throws Exception {
        for (int i = 0; i < LeadRoutes.PER_IP_PER_HOUR; i++) assertEquals(201, app.call("POST", "/v1/leads", null, form("callback")).status());
        assertEquals(429, app.call("POST", "/v1/leads", null, form("callback")).status());
        assertEquals(LeadRoutes.PER_IP_PER_HOUR, app.count("SELECT count(*) FROM leads"));
    }

    @Test
    void staffClaimMoveAndConvertALead() throws Exception {
        String id = Json.str(app.call("POST", "/v1/leads", null, form("internet")).body(), "id");
        Res claimed = app.call("PUT", "/v1/admin/leads/" + id, consultant.token(), Json.obj("assigned_to", "me", "status", "contacted", "note", "내일 다시"));
        assertEquals(200, claimed.status(), claimed.toString());
        assertEquals(consultant.id().toString(), Json.str(claimed.body(), "assigned_to"));
        assertEquals(1, ((List<?>) app.call("GET", "/v1/admin/leads?assigned=me", consultant.token(), null).at("items")).size());
        assertEquals(0, ((List<?>) app.call("GET", "/v1/admin/leads?assigned=none", consultant.token(), null).at("items")).size());
        assertEquals("invalid_staff", app.call("PUT", "/v1/admin/leads/" + id, consultant.token(),
                Json.obj("assigned_to", java.util.UUID.randomUUID().toString())).code());
        Res cleared = app.call("PUT", "/v1/admin/leads/" + id, admin.token(), Json.obj("assigned_to", "", "status", "closed"));
        assertNull(Json.at(cleared.body(), "assigned_to"));
        assertEquals("내일 다시", Json.str(cleared.body(), "note"), "a field left out stays");
        assertEquals("invalid_status", app.call("PUT", "/v1/admin/leads/" + id, admin.token(), Json.obj("status", "won")).code());
        assertEquals(2, app.count("SELECT count(*) FROM audit_log WHERE action = 'lead.update' AND target = $1", id));
        assertEquals(401, app.call("GET", "/v1/admin/leads", null, null).status());
    }

    @Test
    void leadsWithoutABookingGoAfterAYear() throws Exception {
        app.call("POST", "/v1/leads", null, form("callback"));
        app.call("POST", "/v1/leads", null, form("blind"));
        app.call("POST", "/v1/leads", null, form("internet"));
        app.call("POST", "/v1/leads", null, form("commercial"));
        app.db.sql("UPDATE leads SET created_at = now() - interval '400 days'").update();
        // "converted" without a booking (set by hand, or its booking deleted) keeps nothing
        app.db.sql("UPDATE leads SET status = 'converted' WHERE kind = 'blind'").update();
        app.db.sql("UPDATE leads SET created_at = now() - interval '300 days' WHERE kind = 'internet'").update();
        java.util.UUID booking = app.request(app.customer().id(), 100000, 0, 24, 3);
        Sql.on(app.db, "UPDATE leads SET status = 'converted', booking_id = $1 WHERE kind = 'commercial'", booking).update();
        assertEquals(2, malkkeum.api.jobs.Retention.purgeLeads(app.db));
        assertEquals(List.of("commercial", "internet"), app.db.sql("SELECT kind FROM leads ORDER BY kind").query(String.class).list());
    }

    @Test
    void aDeletedCustomersLeadsAreInTheirExportThenGo() throws Exception {
        MoneyApp.Customer c = app.customer();
        String phone = Sql.on(app.db, "SELECT phone FROM users WHERE id = $1", c.id()).query(String.class).single();
        assertEquals(201, app.call("POST", "/v1/leads", null, form("callback", "phone", phone, "message", "연락 주세요")).status());
        Res export = app.call("GET", "/v1/me/export", c.token(), null);
        assertEquals(200, export.status(), export.toString());
        List<?> leads = (List<?>) export.at("leads");
        assertEquals(1, leads.size());
        assertEquals("연락 주세요", Json.str(leads.get(0), "payload", "message"));
        assertEquals(200, app.call("DELETE", "/v1/me", c.token(), null).status());
        assertEquals(0, app.count("SELECT count(*) FROM leads WHERE phone = $1", phone));
    }

    @Test
    void theHandOffCsvNeedsTheStepUp() throws Exception {
        app.call("POST", "/v1/leads", null, form("blind", "message", "=cmd"));
        // audit_log is append-only (hash chain) and other tests in this class export too: count this test's rows only
        long audited = app.count("SELECT count(*) FROM audit_log WHERE action = 'lead.export'");
        assertEquals("stepup_required", app.call("GET", "/v1/admin/leads/export?kind=blind", consultant.token(), null).code());
        assertEquals(400, app.call("GET", "/v1/admin/leads/export", consultant.token(), null, "x-step-up", consultant.stepup()).status());
        java.net.http.HttpResponse<String> csv = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest
                .newBuilder(java.net.URI.create(app.base + "/v1/admin/leads/export?kind=blind")).header("authorization", "Bearer " + consultant.token())
                .header("x-step-up", consultant.stepup()).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(200, csv.statusCode());
        assertTrue(csv.body().contains("01022223333"));
        assertTrue(csv.body().contains("'=cmd"), "a formula is defused");
        assertEquals(audited + 1, app.count("SELECT count(*) FROM audit_log WHERE action = 'lead.export'"));
    }

    @Test
    void staffHandOffOnlyPartnerKindsAndOnlyConsentedRows() throws Exception {
        app.call("POST", "/v1/leads", null, form("callback"));
        app.call("POST", "/v1/leads", null, form("blind", "message", "동의함"));
        // a hand-off row without the 제3자 제공 consent (an import, or a form from before it) stays out of the file
        app.db.sql("INSERT INTO leads (kind, phone, payload) VALUES ('blind', '01099998888', '{\"message\":\"동의 없음\"}'::jsonb)").update();
        assertEquals(403, app.call("GET", "/v1/admin/leads/export?kind=callback", consultant.token(), null, "x-step-up", consultant.stepup()).status());
        String blind = csv("blind", consultant);
        assertTrue(blind.contains("동의함"));
        assertTrue(!blind.contains("동의 없음") && !blind.contains("01099998888"), blind);
        assertTrue(csv("callback", admin).contains("01022223333"), "an admin still exports any kind with a step-up");
    }

    private static String csv(String kind, Staff who) throws Exception {
        java.net.http.HttpResponse<String> r = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest
                .newBuilder(java.net.URI.create(app.base + "/v1/admin/leads/export?kind=" + kind)).header("authorization", "Bearer " + who.token())
                .header("x-step-up", who.stepup()).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), r.body());
        return r.body();
    }

    @Test
    void adminsEditTheMatrixStaffReadAndQuote() throws Exception {
        Map<String, Object> row = Json.obj("service", "move_in", "price_per_pyeong", 12000);
        assertEquals(403, app.call("POST", "/v1/admin/price-matrix", consultant.token(), row).status());
        long id = priceRow(11000);
        assertEquals("price_row_exists", app.call("POST", "/v1/admin/price-matrix", admin.token(),
                Json.obj("region_code", REGION, "service", "move_in", "price_per_pyeong", 9000)).code());
        assertEquals("invalid_reference", app.call("POST", "/v1/admin/price-matrix", admin.token(),
                Json.obj("region_code", "no-such-region", "service", "move_in", "price_per_pyeong", 9000)).code());
        assertEquals("invalid_tiers", app.call("POST", "/v1/admin/price-matrix", admin.token(), Json.obj("service", "move_in", "price_per_pyeong", 9000,
                "tiers", List.of(Json.obj("max_pyeong", 10, "multiplier", 1), Json.obj("max_pyeong", 10, "multiplier", 2)))).code());
        Res q = app.call("GET", "/v1/admin/price-matrix/quote?pyeong=8&region_code=" + REGION, consultant.token(), null);
        assertEquals(176000L, ((Number) q.at("quote", "total")).longValue(), q.toString());
        assertNull(app.call("GET", "/v1/admin/price-matrix/quote?pyeong=8&service=commercial", consultant.token(), null).at("quote"));
        // a catch-all row answers where no regional row does; the regional row stays more specific
        app.call("POST", "/v1/admin/price-matrix", admin.token(), Json.obj("service", "move_in", "price_per_pyeong", 10000));
        assertEquals(80000L, ((Number) app.call("GET", "/v1/admin/price-matrix/quote?pyeong=8", consultant.token(), null).at("quote", "total")).longValue());
        assertEquals(176000L, ((Number) app.call("GET", "/v1/admin/price-matrix/quote?pyeong=8&region_code=" + REGION, consultant.token(), null)
                .at("quote", "total")).longValue());
        Res off = app.call("PUT", "/v1/admin/price-matrix/" + id, admin.token(), Json.obj("region_code", REGION, "service", "move_in",
                "price_per_pyeong", 11000, "active", false));
        assertEquals(200, off.status(), off.toString());
        assertEquals(80000L, ((Number) app.call("GET", "/v1/admin/price-matrix/quote?pyeong=8&region_code=" + REGION, consultant.token(), null)
                .at("quote", "total")).longValue(), "a row switched off is skipped");
        Res extras = app.call("PUT", "/v1/admin/price-extras", admin.token(), Json.obj("adjustments", List.of(Json.obj("kind", "condition", "code", "occupied", "multiplier", 1.2)),
                "addons", List.of(Json.obj("code", "window", "name", "창틀", "price", 20000))));
        assertEquals(200, extras.status(), extras.toString());
        assertEquals(1, ((List<?>) extras.at("addons")).size());
        assertEquals("unknown_adjustment", app.call("PUT", "/v1/admin/price-extras", admin.token(),
                Json.obj("adjustments", List.of(Json.obj("kind", "condition", "code", "haunted", "multiplier", 1)))).code());
        assertEquals(403, app.call("PUT", "/v1/admin/price-extras", consultant.token(), Json.obj()).status());
    }
}
