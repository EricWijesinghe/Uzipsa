package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** M6.1 over HTTP: Caddy's question for /app/, the developer's check of the Expo build and the switch's self-test gate. */
class CustomerWebAppTest {
    private static final String STEP = "x-step-up";
    private static final String EXPO_SHELL = "<html><head><script src=\"/app/_expo/static/js/web/entry-abc.js\" defer></script></head></html>";
    private static final String FLUTTER_SHELL = "<html><head><script src=\"flutter_bootstrap.js\" async></script></head></html>";
    private static MoneyApp app;
    private static HttpServer web;
    /** What the stand-in web server answers per path (missing: 404). */
    private static final Map<String, String> FILES = new ConcurrentHashMap<>();

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        web = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        web.createContext("/", ex -> {
            String body = FILES.get(ex.getRequestURI().getPath());
            byte[] out = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(body == null ? 404 : 200, body == null ? -1 : out.length);
            if (body != null) ex.getResponseBody().write(out);
            ex.close();
        });
        web.start();
        app.bean(CustomerWebRoutes.class).withSite("http://127.0.0.1:" + web.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        if (web != null) web.stop(0);
        if (app != null) app.close();
    }

    @AfterEach
    void reset() {
        Features.set(app.db, Features.CUSTOMER_WEB_EXPO, false);
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        FILES.clear();
    }

    private static String pick() throws Exception {
        List<String> h = app.call("GET", "/internal/customer-web", null, null).headers().get(CustomerWebRoutes.HEADER.toLowerCase(java.util.Locale.ROOT));
        return h == null ? null : h.getFirst();
    }

    @Test
    void offAppServesFlutterAndTheSwitchWaitsForAPassingCheck() throws Exception {
        assertEquals("flutter", pick(), "off: today's Flutter build");
        Staff dev = app.staff("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", dev.id()).update();
        Staff admin = app.staff("admin");
        String put = "/v1/admin/features/" + Features.CUSTOMER_WEB_EXPO;
        assertEquals("web_selftest_required", app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.stepup()).code());
        assertEquals(403, app.call("POST", "/v1/admin/customer-web/check", admin.token(), null).status(), "the developer's only");

        Res none = app.call("POST", "/v1/admin/customer-web/check", dev.token(), null);
        assertEquals(false, none.at("ok"), "no Expo build in the web server: " + none);
        FILES.put("/app/", FLUTTER_SHELL);
        FILES.put("/app/health.json", "{\"app\":\"customer\"}");
        Res flutter = app.call("POST", "/v1/admin/customer-web/check", dev.token(), null);
        assertEquals(false, flutter.at("shell"), "the Flutter shell is no proof: " + flutter);
        assertEquals("web_selftest_required", app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.stepup()).code());

        FILES.put("/app/", EXPO_SHELL);
        Res ok = app.call("POST", "/v1/admin/customer-web/check", dev.token(), null);
        assertEquals(true, ok.at("ok"), ok.toString());
        assertEquals(200, app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.stepup()).status());
        assertEquals("expo", pick());
        assertEquals(200, app.call("PUT", put, dev.token(), Json.obj("on", false), STEP, dev.stepup()).status(), "off again needs no check");
        assertEquals("flutter", pick());
    }
}
