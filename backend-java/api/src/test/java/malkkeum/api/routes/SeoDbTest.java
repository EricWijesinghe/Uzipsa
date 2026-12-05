package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.TestDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The keyword pages against a migrated database: services and regions from the console, the address fallback, the sitemap. */
class SeoDbTest {
    private static JdbcClient db;
    private static Config cfg;
    private static Seo seo;
    private static SeoEnglish en;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> t = TestDb.open("seo_m20");
        assumeTrue(t.isPresent(), "TEST_DATABASE_URL not set");
        db = t.get().db();
        Map<String, String> env = new HashMap<>();
        env.put("DATABASE_URL", t.get().url());
        env.put("JWT_SECRET", MoneyApp.JWT_SECRET);
        env.put("DATA_KEY", "07".repeat(32));
        env.put("PUBLIC_BASE_URL", "https://uzipsa.example");
        cfg = Config.from(env::get);
        seo = new Seo(db, cfg);
        en = new SeoEnglish(db, cfg);
    }

    @BeforeEach
    void fresh() {
        db.sql("DELETE FROM region_dongs").update();
        db.sql("DELETE FROM regions").update();
        db.sql("UPDATE services SET active = false").update();
        Sql.on(db, """
                INSERT INTO services (code, pricing, content, active, sort_order, updated_at) VALUES
                  ('move_in', '{"type":"fixed","price":180000,"minutes":240}', '{"name":{"ko":"입주 청소"}}', true, 1, '2026-12-01T03:00:00Z'),
                  ('aircon', '{"type":"quote"}', '{}', true, 2, '2026-11-02T03:00:00Z')
                ON CONFLICT (code) DO UPDATE SET pricing = EXCLUDED.pricing, content = EXCLUDED.content, active = true,
                  sort_order = EXCLUDED.sort_order, updated_at = EXCLUDED.updated_at""").update();
        Sql.on(db, """
                INSERT INTO settings (key, value) VALUES ('business', '{"name":"우집사","company":{"address":"광주광역시 북구 첨단과기로 1"}}')
                ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value""").update();
    }

    @Test
    void withoutRegionsTheAddressProvinceGetsThePages() {
        String page = seo.placePage("move_in", "gwangju").getBody();
        assertTrue(page.contains("<h1>광주 입주청소</h1>") && page.contains("180,000원부터"), page);
        assertEquals(404, assertThrows(ApiError.class, () -> seo.placePage("move_in", "11680")).status(), "no Seoul district pages any more");
        String sitemap = seo.sitemap().getBody();
        assertTrue(sitemap.contains("<loc>https://uzipsa.example/c/move_in/gwangju</loc><lastmod>2026-12-01</lastmod>"), sitemap);
        assertTrue(sitemap.contains("<loc>https://uzipsa.example/c/aircon</loc><lastmod>2026-11-02</lastmod>"), sitemap);
        assertTrue(sitemap.contains("<loc>https://uzipsa.example/en/c/aircon</loc>"), sitemap);
        assertTrue(seo.ogImage("aircon", "gwangju").getBody().contains("광주 에어컨청소"));
    }

    @Test
    void consoleRegionsReplaceTheAddressAndInactiveOnesHaveNoPage() {
        db.sql("INSERT INTO regions (code, name, sort, active) VALUES ('naju', '나주', 2, true), ('buk', '광주 북구', 1, true), ('old', '옛 지역', 0, false)").update();
        String page = seo.servicePage("aircon").getBody();
        assertTrue(page.contains("<a href=\"https://uzipsa.example/c/aircon/buk\">광주 북구 에어컨청소</a>"), page);
        assertTrue(page.indexOf("/c/aircon/buk") < page.indexOf("/c/aircon/naju"), "the console's order");
        assertTrue(page.contains("<p class=\"price\">방문 견적</p>"), page);
        assertEquals(404, assertThrows(ApiError.class, () -> seo.placePage("aircon", "old")).status());
        assertEquals(404, assertThrows(ApiError.class, () -> seo.placePage("aircon", "gwangju")).status());
        assertFalse(seo.sitemap().getBody().contains("/c/aircon/gwangju"));
        assertTrue(seo.placePage("move_in", "naju").getBody().contains("<title>나주 입주청소 가격·비용 상담 예약 | 우집사</title>"));
    }

    @Test
    void unknownOrSwitchedOffServicesAreNotFound() {
        assertEquals(404, assertThrows(ApiError.class, () -> seo.servicePage("nope")).status());
        db.sql("UPDATE services SET active = false WHERE code = 'aircon'").update();
        assertEquals(404, assertThrows(ApiError.class, () -> seo.servicePage("aircon")).status());
        assertEquals(404, assertThrows(ApiError.class, () -> en.service("aircon")).status());
        assertFalse(seo.sitemap().getBody().contains("/c/aircon"));
    }

    @Test
    void englishPagesAndHomeLinks() {
        assertTrue(en.home().getBody().contains("/en/c/move_in\">Move-in cleaning</a> · From ₩180,000"));
        assertTrue(en.service("move_in").getBody().contains("hreflang=\"ko\" href=\"https://uzipsa.example/c/move_in\""));
        assertEquals("<li><a href=\"/c/move_in\">입주청소</a></li><li><a href=\"/c/aircon\">에어컨청소</a></li>", Seo.seoLinks(Seo.services(db)));
    }

    @Test
    void indexNowIsOnForAPublicAddressAndItsKeyFileAnswersOnlyTheKey() {
        assertTrue(SettingsRegistry.getFlag(db, cfg, IndexNow.SETTING), "seeded on for an https public address");
        db.sql("DELETE FROM settings WHERE key = 'seo_indexnow'").update();
        assertEquals(404, assertThrows(ApiError.class, () -> seo.verificationFile("0123456789abcdef0123456789abcdef.txt")).status());
        db.sql("INSERT INTO settings (key, value) VALUES ('seo_indexnow', '{\"key\":\"0123456789abcdef0123456789abcdef\"}')").update();
        assertEquals("0123456789abcdef0123456789abcdef", seo.verificationFile("0123456789abcdef0123456789abcdef.txt").getBody());
        assertEquals(404, assertThrows(ApiError.class, () -> seo.verificationFile("x.txt")).status());
    }
}
