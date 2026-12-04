package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 서비스 지역 over HTTP: the owner adds 시·군·구 from the nationwide list, the search pages and the sitemap follow at
 * once, the booking list filters by area, and an area taken off the list loses its page but keeps its row.
 */
class ServiceAreasAppTest {
    private static final String SVC = "area_clean";
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        Sql.on(app.db, """
                INSERT INTO services (code, pricing, content, active) VALUES ($1, '{"type":"fixed","price":150000,"minutes":180}', '{"name":{"ko":"지역청소"}}', true)
                ON CONFLICT (code) DO UPDATE SET active = true""", SVC).update();
        // The pages need a business name; another class's saved business is kept.
        app.db.sql("INSERT INTO settings (key, value) VALUES ('business', '{\"name\":\"우집사\"}') ON CONFLICT (key) DO NOTHING").update();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            Sql.on(app.db, "UPDATE services SET active = false WHERE code = $1", SVC).update();
            app.close();
        }
    }

    private static Map<String, Object> add(String district, String name) {
        return Json.obj("code", null, "district", district, "name", name, "name_en", null, "active", true);
    }

    private static Object item(Res r, String code) {
        return ((List<?>) r.at("items")).stream().filter(i -> code.equals(Json.str(i, "code"))).findFirst().orElse(null);
    }

    private static String sitemap() { return app.bean(Seo.class).sitemap().getBody(); }

    @Test
    void ownerAddsAreasAndThePagesSitemapAndBookingFilterFollow() throws Exception {
        String admin = app.staffToken("admin");
        Res listed = app.call("GET", "/v1/admin/service-areas", app.staffToken("consultant"), null);
        assertEquals(200, listed.status(), listed.toString());
        assertEquals(17, ((List<?>) listed.at("provinces")).size());

        Res saved = app.call("PUT", "/v1/admin/service-areas", admin, Json.obj("items", List.of(add("46170", "나주시"), add("29155", "광주 남구"))));
        assertEquals(200, saved.status(), saved.toString());
        Object naju = item(saved, "jeonnam-naju-si");
        assertEquals(List.of("46170"), Json.at(naju, "districts"));
        assertEquals(0L, ((Number) Json.at(naju, "sort")).longValue());
        String map = sitemap();
        assertTrue(map.contains("/c/" + SVC + "/jeonnam-naju-si</loc>") && map.contains("/c/" + SVC + "/gwangju-nam-gu</loc>"), map);
        String page = app.bean(Seo.class).placePage(SVC, "jeonnam-naju-si").getBody();
        assertTrue(page.contains("나주시 지역청소"), page);

        // The booking list's area filter: a 나주 booking shows under 나주시, not under 광주 남구.
        UUID b = app.request(app.customer().id(), 150000, 0, 48, 3);
        Sql.on(app.db, "UPDATE bookings SET district_code = '46170' WHERE id = $1", b).update();
        Res inNaju = app.call("GET", "/v1/admin/bookings?area=jeonnam-naju-si&limit=100", admin, null);
        assertTrue(inNaju.toString().contains(b.toString()), inNaju.toString());
        Res inNam = app.call("GET", "/v1/admin/bookings?area=gwangju-nam-gu&limit=100", admin, null);
        assertFalse(inNam.toString().contains(b.toString()), inNam.toString());
        // An imported booking has district_code '' and its legal-dong code: it shows only under the area that code is in.
        UUID imported = app.request(app.customer().id(), 150000, 0, 48, 3);
        Sql.on(app.db, "UPDATE bookings SET district_code = '', legal_dong_code = '2915510100' WHERE id = $1", imported).update();
        assertFalse(app.call("GET", "/v1/admin/bookings?area=jeonnam-naju-si&limit=100", admin, null).toString().contains(imported.toString()));
        assertTrue(app.call("GET", "/v1/admin/bookings?area=gwangju-nam-gu&limit=100", admin, null).toString().contains(imported.toString()));

        // Renamed and reordered by code; 나주시 left out is switched off (its page and sitemap entry go), never deleted.
        Res again = app.call("PUT", "/v1/admin/service-areas", admin, Json.obj("items", List.of(
                Json.obj("code", "gwangju-nam-gu", "district", null, "name", "광주 남구", "name_en", "Nam-gu, Gwangju", "active", true))));
        assertEquals(200, again.status(), again.toString());
        assertEquals(false, Json.at(item(again, "jeonnam-naju-si"), "active"));
        assertEquals("Nam-gu, Gwangju", Json.str(item(again, "gwangju-nam-gu"), "name_en"));
        assertFalse(sitemap().contains("/jeonnam-naju-si</loc>"));

        // Adding 나주시 again switches its old row back on.
        Res back = app.call("PUT", "/v1/admin/service-areas", admin, Json.obj("items", List.of(add("46170", "나주"))));
        assertEquals(true, Json.at(item(back, "jeonnam-naju-si"), "active"));
        assertEquals("나주", Json.str(item(back, "jeonnam-naju-si"), "name"));
    }

    @Test
    void aBadListSavesNothing() throws Exception {
        String admin = app.staffToken("admin");
        long before = app.count("SELECT count(*) FROM regions WHERE active");
        Res unknown = app.call("PUT", "/v1/admin/service-areas", admin, Json.obj("items", List.of(
                Json.obj("code", "no-such-area", "district", null, "name", "없음", "name_en", null, "active", true))));
        assertEquals(400, unknown.status(), unknown.toString());
        assertEquals("invalid_service_area", unknown.code());
        assertEquals(before, app.count("SELECT count(*) FROM regions WHERE active"), "the switch-off rolled back");
        Res staff = app.call("PUT", "/v1/admin/service-areas", app.staffToken("consultant"), Json.obj("items", List.of()));
        assertEquals(403, staff.status());
    }
}
