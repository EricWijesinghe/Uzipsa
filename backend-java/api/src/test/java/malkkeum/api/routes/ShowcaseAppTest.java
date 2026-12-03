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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** M14.4: the console's before/after photo pairs for the website: checks, GPS removal, rank refusal, audit, public view. */
class ShowcaseAppTest {
    private static final int MB3 = 3 * 1024 * 1024;
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        Files.createDirectories(app.cfg.uploadDir());
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    /** Stores {@code bytes} as one of our uploads (as POST /v1/uploads leaves it) and returns its /files/ path. */
    private static String upload(UUID owner, byte[] bytes, String ext) throws Exception {
        String file = UUID.randomUUID().toString().replace("-", "") + "." + ext;
        Files.write(app.cfg.uploadDir().resolve(file), bytes);
        Sql.on(app.db, "INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ('staff', $1, $2, $3)", owner, file, (long) bytes.length).update();
        return "/files/" + file;
    }

    private static Map<String, Object> pair(String before, String after, boolean shown) {
        return Map.of("before_url", before, "after_url", after, "caption_ko", "거실 청소 전후", "caption_en", "Living room", "shown", shown);
    }

    /** Ids of the pairs the website gets (other tests' pairs may be there too). */
    private static List<Object> publicIds() throws Exception {
        Res r = app.call("GET", "/v1/public/showcase", null, null);
        assertEquals(200, r.status(), r.toString());
        return ((List<?>) r.at("pairs")).stream().map(p -> ((Map<?, ?>) p).get("id")).map(Object.class::cast).toList();
    }

    private static long audits(String action, String target) {
        return app.count("SELECT count(*) FROM audit_log WHERE action = $1 AND target = $2", action, target);
    }

    @Test
    void anAdminPairsTwoPhotosTheGpsIsRemovedAndTheSiteShowsItOnceShown() throws Exception {
        Staff admin = app.staff("admin");
        String before = upload(admin.id(), ShowcaseUnitTest.jpeg(1600, 900, true, false, 0), "jpg");
        String after = upload(admin.id(), ShowcaseUnitTest.jpeg(1920, 1080, false, false, 0), "jpg");

        Res made = app.call("POST", "/v1/admin/showcase", admin.token(), pair(before, after, false));
        assertEquals(200, made.status(), made.toString());
        String id = (String) made.at("id");
        byte[] onDisk = Files.readAllBytes(app.cfg.uploadDir().resolve(before.substring("/files/".length())));
        assertFalse(ShowcaseUnitTest.contains(onDisk, ShowcaseUnitTest.GPS_MARK), "the stored photo no longer carries its EXIF/GPS");
        assertEquals(1, audits("showcase.create", id));

        // Hidden: not on the site, and its files are not served without a signature.
        assertFalse(publicIds().contains(id));
        assertEquals(403, raw("/v1" + before).statusCode());

        assertEquals(200, app.call("PUT", "/v1/admin/showcase/" + id, admin.token(),
                Map.of("caption_ko", "주방", "caption_en", "Kitchen", "shown", true)).status());
        assertEquals(1, audits("showcase.update", id));
        Res site = app.call("GET", "/v1/public/showcase", null, null);
        Map<?, ?> shown = ((List<?>) site.at("pairs")).stream().map(p -> (Map<?, ?>) p).filter(p -> id.equals(p.get("id"))).findFirst().orElseThrow();
        assertEquals("/v1" + before, shown.get("before_image"));
        assertEquals("주방", ((Map<?, ?>) shown.get("caption")).get("ko"));
        assertTrue(site.headers().getOrDefault("cache-control", List.of("")).get(0).startsWith("public"));
        HttpResponse<byte[]> img = raw("/v1" + after);
        assertEquals(200, img.statusCode());
        assertTrue(img.headers().firstValue("cache-control").orElse("").startsWith("public"));

        assertEquals(200, app.call("DELETE", "/v1/admin/showcase/" + id, admin.token(), null).status());
        assertEquals(1, audits("showcase.delete", id));
        assertFalse(publicIds().contains(id));
        assertEquals(403, raw("/v1" + after).statusCode(), "a deleted pair's photos are no longer public");
    }

    @Test
    void onlyAdminsAndUpManagePairs() throws Exception {
        Staff admin = app.staff("admin");
        String before = upload(admin.id(), ShowcaseUnitTest.jpeg(1600, 900, false, false, 0), "jpg");
        String after = upload(admin.id(), ShowcaseUnitTest.jpeg(1600, 900, false, false, 0), "jpg");
        Staff consultant = app.staff("consultant");
        String customer = app.customer().token();
        for (String token : new String[] {consultant.token(), customer}) {
            assertEquals(403, app.call("POST", "/v1/admin/showcase", token, pair(before, after, true)).status());
            assertEquals(403, app.call("GET", "/v1/admin/showcase", token, null).status());
        }
        assertEquals(401, app.call("POST", "/v1/admin/showcase", null, pair(before, after, true)).status());
        assertEquals(0, app.count("SELECT count(*) FROM website_showcase WHERE before_file = $1", before));
    }

    @Test
    void photosThatDoNotFitAreRefused() throws Exception {
        Staff admin = app.staff("admin");
        String ok = upload(admin.id(), ShowcaseUnitTest.jpeg(1600, 900, false, false, 0), "jpg");
        String big = upload(admin.id(), ShowcaseUnitTest.jpeg(1600, 900, false, false, MB3 + 10), "jpg");
        String square = upload(admin.id(), ShowcaseUnitTest.jpeg(1200, 1200, false, false, 0), "jpg");
        String tiny = upload(admin.id(), ShowcaseUnitTest.jpeg(320, 180, false, false, 0), "jpg");
        String text = upload(admin.id(), "hello, not a photo".getBytes(java.nio.charset.StandardCharsets.UTF_8), "jpg");
        Map<String, String> want = Map.of(big, "file_too_large", square, "aspect_mismatch", tiny, "invalid_dimensions", text, "unsupported_image",
                "https://example.com/x.jpg", "invalid_showcase", "/files/" + "ab".repeat(16) + ".jpg", "invalid_showcase", ok, "invalid_showcase");
        for (Map.Entry<String, String> e : want.entrySet()) {
            Res r = app.call("POST", "/v1/admin/showcase", admin.token(), pair(ok, e.getKey(), true));
            assertEquals(400, r.status(), e.getKey() + " " + r);
            assertEquals(e.getValue(), r.code(), e.getKey());
        }
        Res longCaption = app.call("POST", "/v1/admin/showcase", admin.token(),
                Map.of("before_url", ok, "after_url", ok, "caption_ko", "가".repeat(121), "shown", true));
        assertEquals("invalid_caption", longCaption.code());
        assertEquals(0, app.count("SELECT count(*) FROM website_showcase WHERE before_file = $1", ok));
    }

    @Test
    void anotherAccountsUploadCannotBeMadePublic() throws Exception {
        Staff admin = app.staff("admin");
        String mine = upload(admin.id(), ShowcaseUnitTest.jpeg(1600, 900, false, false, 0), "jpg");
        String customers = upload(app.customer().id(), ShowcaseUnitTest.jpeg(1600, 900, false, false, 0), "jpg");
        String otherAdmins = upload(app.staff("admin").id(), ShowcaseUnitTest.jpeg(1600, 900, false, false, 0), "jpg");
        for (String theirs : List.of(customers, otherAdmins)) {
            Res r = app.call("POST", "/v1/admin/showcase", admin.token(), pair(mine, theirs, true));
            assertEquals(400, r.status(), r.toString());
            assertEquals("invalid_showcase", r.code());
            assertEquals(403, raw("/v1" + theirs).statusCode());
        }
    }

    private static HttpResponse<byte[]> raw(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(app.base + path)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }
}
