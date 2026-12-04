package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** M14.1: an admin sets a group's or a service's icon to the office's own picture; customers get it on a public link. */
class ServiceIconAppTest {
    private static MoneyApp app;
    private static Staff admin;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        admin = app.staff("admin");
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    /** A file as /v1/uploads leaves it: random name in UPLOAD_DIR plus its uploads row. */
    private static String upload(String ext, byte[] bytes) throws Exception { return upload(ext, bytes, "staff_admin"); }

    private static String upload(String ext, byte[] bytes, String role) throws Exception {
        String file = Codec.hex(Codec.random(16)) + "." + ext;
        Files.createDirectories(app.cfg.uploadDir());
        Files.write(app.cfg.uploadDir().resolve(file), bytes);
        Sql.on(app.db, "INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ($1, $2, $3, $4)", role, admin.id(), file, (long) bytes.length).update();
        return file;
    }

    /** The link the console was shown after the upload (signed, on the public base). */
    private static String shown(String file) { return app.cfg.publicBaseUrl() + "/v1/files/" + file + "?exp=1&sig=ab"; }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> group(String code) throws Exception {
        List<Object> groups = (List<Object>) app.call("GET", "/v1/admin/service-groups", admin.token(), null).at("groups");
        return (Map<String, Object>) groups.stream().filter(g -> code.equals(Json.str(g, "code"))).findFirst().orElseThrow();
    }

    private static Res putGroup(Map<String, Object> g, String icon, String token) throws Exception {
        Map<String, Object> body = new HashMap<>();
        for (String k : List.of("title", "sort_order", "active", "services", "config")) body.put(k, g.get(k));
        body.put("icon", icon);
        return app.call("PUT", "/v1/admin/service-groups/" + g.get("code"), token, body);
    }

    private static HttpResponse<byte[]> fetch(String url) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void ownGroupIconIsCheckedAuditedAndPublic() throws Exception {
        // A scratch database has no catalogue; a group must keep at least one service to be saved.
        Sql.on(app.db, "INSERT INTO services (code, pricing, group_code) VALUES ($1, '{\"type\": \"quote\"}'::jsonb, 'living') ON CONFLICT (code) DO NOTHING",
                "m14_icon_member").update();
        Map<String, Object> g = group("living");
        String before = (String) g.get("icon");
        try {
            String ok = upload("png", ServiceIconsUnitTest.png(256, 256, 0));
            assertEquals("icon_wrong_type", putGroup(g, "/files/" + Codec.hex(Codec.random(16)) + ".svg", admin.token()).code(), "SVG is refused");
            assertEquals("icon_wrong_type", putGroup(g, shown(upload("jpg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0})), admin.token()).code());
            assertEquals("icon_too_big", putGroup(g, shown(upload("png", ServiceIconsUnitTest.png(256, 256, ServiceIcons.MAX_BYTES))), admin.token()).code());
            assertEquals("icon_not_square", putGroup(g, shown(upload("webp", ServiceIconsUnitTest.webpX(512, 300))), admin.token()).code());
            assertEquals("icon_too_small", putGroup(g, shown(upload("png", ServiceIconsUnitTest.png(100, 100, 0))), admin.token()).code());
            assertEquals("icon_unknown", putGroup(g, "https://elsewhere.test/a.png", admin.token()).code());
            assertEquals(403, putGroup(g, shown(ok), app.staffToken("consultant")).status(), "below admin rank");
            // A customer's chat photo or a team's completion photo is private: pasting its link must not publish it unsigned.
            for (String role : List.of("customer", "pro", "member")) {
                String theirs = upload("png", ServiceIconsUnitTest.png(256, 256, 0), role);
                assertEquals("icon_unknown", putGroup(g, shown(theirs), admin.token()).code(), role);
                assertFalse(ServiceIcons.inUse(app.db, theirs), role);
            }
            assertFalse(ServiceIcons.inUse(app.db, ok), "a refused save leaves nothing public");

            Res saved = putGroup(g, shown(ok), admin.token());
            assertEquals(200, saved.status(), saved.toString());
            assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'service_group.update' AND target = 'living' AND actor_id = $1 AND data->>'icon' = $2",
                    admin.id(), "/files/" + ok));

            String url = Json.str(((List<?>) app.call("GET", "/v1/service-groups", null, null).at("groups")).stream()
                    .filter(x -> "living".equals(Json.str(x, "code"))).findFirst().orElseThrow(), "icon");
            assertTrue(url.endsWith("/v1/files/" + ok) && !url.contains("sig="), url);
            HttpResponse<byte[]> img = fetch(app.base + "/v1/files/" + ok);
            assertEquals(200, img.statusCode());
            assertTrue(img.headers().firstValue("cache-control").orElse("").contains("immutable"));
        } finally {
            putGroup(g, before, admin.token());
        }
    }

    @Test
    void ownServiceIconIsStoredAsAPathAndAKeyStaysAKey() throws Exception {
        String code = "m14_icon_" + ThreadLocalRandom.current().nextInt(1_000_000);
        Map<String, Object> body = new HashMap<>(Map.of("code", code, "pricing", Map.of("type", "quote"), "needs_preparation", false,
                "content", Map.of("name", "아이콘 테스트", "icon", "svc_window"), "active", true, "sort_order", 100));
        body.put("max_pyeong", null);
        Res created = app.call("POST", "/v1/admin/services", admin.token(), body);
        assertEquals(200, created.status(), created.toString());

        String file = upload("webp", ServiceIconsUnitTest.webpX(320, 320));
        body.remove("code");
        body.put("content", Map.of("name", "아이콘 테스트", "icon", shown(file)));
        assertEquals(200, app.call("PUT", "/v1/admin/services/" + code, admin.token(), body).status());
        assertEquals("/files/" + file, Sql.on(app.db, "SELECT content->>'icon' FROM services WHERE code = $1", code).query(String.class).single());
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'service.update' AND target = $1 AND data->>'icon' = $2", code, "/files/" + file));
        // The admin list: /v1/services cannot read the bare test rows other suites add; every JSON answer gets the same link rule.
        Object listed = ((List<?>) app.call("GET", "/v1/admin/services", admin.token(), null).body()).stream().filter(x -> code.equals(Json.str(x, "code"))).findFirst().orElseThrow();
        String url = Json.str(listed, "content", "icon");
        assertTrue(url.endsWith("/v1/files/" + file) && !url.contains("sig="), url);

        body.put("content", Map.of("name", "아이콘 테스트", "icon", Map.of("x", 1)));
        assertEquals("icon_unknown", app.call("PUT", "/v1/admin/services/" + code, admin.token(), body).code());
        assertEquals(403, app.call("PUT", "/v1/admin/services/" + code, app.staffToken("consultant"), body).status());
    }
}
