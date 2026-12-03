package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.routes.MoneyApp.Res;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The website price cards over HTTP: a service the console adds shows on the served page with its texts and icon, a
 * price change shows at once (the cached fragment is dropped on save), and an archived service leaves the page.
 */
class PriceGridAppTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    private static HttpResponse<String> grid() throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(app.base + "/v1/public/seller-info?field=price_grid")).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** The one card of {@code name} in the served grid, or "" when the page does not show it. */
    private static String cardOf(String html, String name) {
        int at = html.indexOf("<h3>" + name + "</h3>");
        if (at < 0) return "";
        return html.substring(html.lastIndexOf("<article", at), html.indexOf("</article>", at));
    }

    private static Map<String, Object> body(long price, boolean active, Map<String, Object> content) {
        return Json.obj("pricing", Json.obj("type", "fixed", "price", price, "minutes", 60), "needs_preparation", false, "max_pyeong", null,
                "content", content, "active", active, "sort_order", 0);
    }

    @Test
    void consoleSavesShowOnTheServedPage() throws Exception {
        String admin = app.staffToken("admin");
        String code = "grid" + ThreadLocalRandom.current().nextInt(1_000_000, 9_999_999);
        String name = "베란다 " + code;
        Map<String, Object> content = Json.obj("name", Json.obj("ko", name, "en", "Balcony"), "desc", Json.obj("ko", "바닥과 창틀까지", "en", "Floor and frames"),
                "icon", "svc_window");
        assertFalse(grid().body().contains(name));

        Map<String, Object> create = body(30000, true, content);
        create.put("code", code);
        Res made = app.call("POST", "/v1/admin/services", admin, create);
        assertEquals(200, made.status(), made.toString());
        HttpResponse<String> page = grid();
        assertEquals(200, page.statusCode());
        assertEquals("public, max-age=60", page.headers().firstValue("cache-control").orElse(""));
        String card = cardOf(page.body(), name);
        assertTrue(card.contains("<p>바닥과 창틀까지</p>") && card.contains("₩30,000") && card.contains("/assets/icons3d/svc_window.webp"), card);
        assertTrue(card.contains("₩30,000 <small>부터</small>") && !card.contains("결제 후 추가 금액"), card);

        Res changed = app.call("PUT", "/v1/admin/services/" + code, admin, body(35000, true, content));
        assertEquals(200, changed.status(), changed.toString());
        card = cardOf(grid().body(), name);
        assertTrue(card.contains("₩35,000") && !card.contains("₩30,000"), card);
        Res listed = app.call("GET", "/v1/admin/services", admin, null);
        Object row = ((List<?>) listed.body()).stream().filter(r -> code.equals(Json.str(r, "code"))).findFirst().orElseThrow();
        assertEquals(35000L, ((Number) Json.at(row, "pricing", "price")).longValue());

        Res archived = app.call("PUT", "/v1/admin/services/" + code, admin, body(35000, false, content));
        assertEquals(200, archived.status(), archived.toString());
        assertEquals("", cardOf(grid().body(), name));
    }
}
