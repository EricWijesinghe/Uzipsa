package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import malkkeum.api.core.SerdeJson;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.Won;
import org.junit.jupiter.api.Test;

/** The website price cards the server renders into the home page; rust: routes/seller/price_grid.rs tests. */
class PriceGridTest {
    private static Object j(String json) { return SerdeJson.parse(json); }

    @Test
    void cardsShowTheFromPriceOrAnOnSiteQuote() {
        String fixed = PriceGrid.card("studio", new Catalog.Pricing.Fixed(new Won(45000), 120), j("{\"name\":{\"ko\":\"원룸\"},\"desc\":{\"ko\":\"2시간\"}}"), null);
        assertTrue(fixed.contains("<h3>원룸</h3><p>2시간</p><div class=\"price\">₩45,000 <small>부터</small></div>"), fixed);
        assertTrue(fixed.contains("--hue: #1E9EBA") && fixed.contains("/assets/icons3d/svc_studio.webp") && !fixed.contains("no-extra"), fixed);
        Catalog.Pricing unit = new Catalog.Pricing.Unit(List.of(new Catalog.UnitOption("count_2", 60, new Won(52000)), new Catalog.UnitOption("count_1", 60, new Won(39000))));
        String list = PriceGrid.card("new_x", unit, j("{\"name\":\"새<b>\"}"), null);
        assertTrue(list.contains("<div class=\"price\">₩39,000 <small>부터</small></div>") && list.contains("새&lt;b&gt;"), list);
        assertTrue(list.contains("var(--brand)") && list.contains("svc_whole_home"), list);
        assertTrue(PriceGrid.card("x", unit, j("{}"), null).contains("<h3>" + PriceGrid.GENERIC + "</h3>"));
        String quote = PriceGrid.card("move_in", new Catalog.Pricing.Quote(), j("{\"name\":{\"ko\":\"입주청소\"}}"), null);
        assertTrue(quote.contains("<div class=\"price\">방문 견적</div>") && quote.contains("--hue: #10B981") && quote.contains("/assets/icons3d/svc_move.webp"), quote);
        assertEquals("₩1,234,567", PriceGrid.won(1_234_567));
    }

    @Test
    void iconsTakeAKeyOrAnUploadAndNeverAScriptAddress() {
        assertEquals("/assets/icons3d/svc_sofa.webp", PriceGrid.iconSrc("x", "svc_sofa"));
        assertEquals("/assets/icons3d/svc_aircon.webp", PriceGrid.iconSrc("x", "aircon"));
        assertEquals("/v1/files/ab.png", PriceGrid.iconSrc("x", "/files/ab.png"));
        assertEquals("https://cdn.example/a.webp", PriceGrid.iconSrc("x", Map.of("url", "https://cdn.example/a.webp")));
        assertEquals("/assets/icons3d/svc_move.webp", PriceGrid.iconSrc("x", Map.of("key", "svc_move")));
        assertEquals("/assets/icons3d/svc_window.webp", PriceGrid.iconSrc("window", "javascript:alert(1)"));
        assertEquals("/assets/icons3d/svc_whole_home.webp", PriceGrid.iconSrc("x", "//evil.example/a.png"));
        String quoted = PriceGrid.card("x", new Catalog.Pricing.Fixed(new Won(1000), 60), j("{}"), "/a\"onerror=\"x.png");
        assertTrue(quoted.contains("src=\"/a&quot;onerror=&quot;x.png\""), quoted);
    }
}
