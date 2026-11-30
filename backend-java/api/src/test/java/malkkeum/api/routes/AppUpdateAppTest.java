package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Staff;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M1.5 end to end over HTTP: the developer uploads, publishes and rolls back; apps get 204, the signed manifest or the
 * signed rollback directive for their platform, runtime version and channel, and the assets by hash.
 */
class AppUpdateAppTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    private static MoneyApp app;
    private Staff dev;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
            app.close();
        }
    }

    @BeforeEach
    void fresh() {
        app.db.sql("DELETE FROM app_updates").update();
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        dev = app.staff("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", dev.id()).update();
    }

    private static HttpResponse<byte[]> send(HttpRequest.Builder b) throws Exception {
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> upload(Staff who, byte[] zip, boolean stepUp) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(app.base + "/v1/admin/app-updates"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(zip)).header("content-type", "application/zip")
                .header("authorization", "Bearer " + who.token());
        if (stepUp) b.header("x-step-up", who.stepup());
        return send(b);
    }

    private UUID uploaded(String platform, Instant at, String runtime) throws Exception {
        UUID id = UUID.randomUUID();
        HttpResponse<byte[]> r = upload(dev, AppUpdateBundleTest.zip(AppUpdateBundleTest.files(platform, id, at, runtime)), true);
        assertEquals(201, r.statusCode(), new String(r.body(), StandardCharsets.UTF_8));
        return id;
    }

    private MoneyApp.Res act(UUID id, String what) throws Exception {
        return app.call("POST", "/v1/admin/app-updates/" + id + "/" + what, dev.token(), null, "x-step-up", dev.stepup());
    }

    private static HttpResponse<byte[]> check(String platform, String runtime, String channel, String current) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(app.base + "/v1/app-updates/manifest")).GET()
                .header("expo-protocol-version", "1").header("expo-platform", platform).header("expo-runtime-version", runtime)
                .header("expo-embedded-update-id", "00000000-0000-4000-8000-0000000000e0");
        if (channel != null) b.header("expo-channel-name", channel);
        if (current != null) b.header("expo-current-update-id", current);
        return send(b);
    }

    private static String text(HttpResponse<byte[]> r) { return new String(r.body(), StandardCharsets.UTF_8); }

    @Test
    void stagedServesNothingPublishedServesTheSignedManifestOnlyToItsPlatformRuntimeAndChannel() throws Exception {
        HttpResponse<byte[]> none = check("android", "rv1", null, null);
        assertEquals(204, none.statusCode(), "nothing published: apps keep the embedded bundle");
        assertEquals("1", none.headers().firstValue("expo-protocol-version").orElse(null));

        UUID id = uploaded("android", T0, "rv1");
        assertEquals(204, check("android", "rv1", null, null).statusCode(), "staged is not served");
        assertEquals(200, act(id, "publish").status());

        HttpResponse<byte[]> got = check("android", "rv1", null, null);
        assertEquals(200, got.statusCode());
        assertTrue(got.headers().firstValue("content-type").orElse("").startsWith("multipart/mixed; boundary="));
        assertEquals("private, max-age=0", got.headers().firstValue("cache-control").orElse(null));
        String stored = Sql.on(app.db, "SELECT manifest FROM app_updates WHERE id = $1", id).query(String.class).single();
        assertTrue(text(got).contains("name=\"manifest\"\r\nexpo-signature: " + AppUpdateBundleTest.SIG + "\r\n\r\n" + stored + "\r\n"),
                "the signed text byte for byte");
        assertEquals(204, check("android", "rv1", null, id.toString()).statusCode(), "the app already runs it");
        assertEquals(204, check("ios", "rv1", null, null).statusCode(), "other platform");
        assertEquals(204, check("android", "rv2", null, null).statusCode(), "other runtime version");
        assertEquals(204, check("android", "rv1", "beta", null).statusCode(), "other channel");
        assertEquals(200, check("android", "rv1", "default", null).statusCode(), "no channel header is the default channel");
        assertEquals(400, check("web", "rv1", null, null).statusCode());

        Object manifest = SerdeJson.parse(stored);
        String hash = Json.str(manifest, "launchAsset", "hash");
        HttpResponse<byte[]> asset = send(HttpRequest.newBuilder(URI.create(app.base + "/v1/app-updates/assets/" + hash)).GET());
        assertEquals(200, asset.statusCode());
        assertEquals("application/javascript", asset.headers().firstValue("content-type").orElse(null));
        assertEquals(hash, AppUpdateBundle.hash(asset.body()));
        assertEquals(404, send(HttpRequest.newBuilder(URI.create(app.base + "/v1/app-updates/assets/" + "A".repeat(43))).GET()).statusCode());
    }

    @Test
    void rollbackSendsTheSignedDirectiveAndOnlyANewerUpdateCanFollow() throws Exception {
        UUID first = uploaded("ios", T0, "rv1");
        UUID second = uploaded("ios", T0.plusSeconds(60), "rv1");
        assertEquals(200, act(second, "publish").status());
        assertEquals("app_update_not_newer", act(first, "publish").code(), "apps keep the newest update they hold");
        assertEquals("app_update_not_live", act(first, "rollback").code());
        assertEquals(200, act(second, "rollback").status());

        HttpResponse<byte[]> got = check("ios", "rv1", null, second.toString());
        assertEquals(200, got.statusCode());
        assertTrue(text(got).contains("name=\"directive\"\r\nexpo-signature: " + AppUpdateBundleTest.SIG), text(got));
        assertTrue(text(got).contains("rollBackToEmbedded"));
        assertEquals(204, check("ios", "rv1", null, "00000000-0000-4000-8000-0000000000e0").statusCode(), "already on the embedded bundle");
        assertEquals("app_update_not_newer", act(first, "publish").code());

        UUID third = uploaded("ios", T0.plusSeconds(120), "rv1");
        assertEquals(200, act(third, "publish").status());
        assertTrue(text(check("ios", "rv1", null, second.toString())).contains(third.toString()), "a newer update replaces the rollback");
        assertEquals("app_update_not_staged", act(third, "publish").code());
        assertEquals(2, app.count("SELECT count(*) FROM audit_log WHERE action = 'app_update.publish' AND target IN ($1, $2)",
                second.toString(), third.toString()));
    }

    @Test
    void aDeviceOnASupersededOlderUpdateIsAlsoRolledBack() throws Exception {
        UUID first = uploaded("android", T0, "rv1");
        UUID second = uploaded("android", T0.plusSeconds(60), "rv1");
        assertEquals(200, act(first, "publish").status());
        assertEquals(200, act(second, "publish").status());
        assertEquals("superseded", Sql.on(app.db, "SELECT state FROM app_updates WHERE id = $1", first).query(String.class).single());
        assertEquals(200, act(second, "rollback").status());
        HttpResponse<byte[]> got = check("android", "rv1", null, first.toString());
        assertEquals(200, got.statusCode());
        assertTrue(text(got).contains("name=\"directive\"") && text(got).contains("rollBackToEmbedded"), text(got));
    }

    @Test
    void twoPublishesAtOnceLeaveOnlyTheNewerLive() throws Exception {
        UUID older = uploaded("ios", T0, "rv1");
        UUID newer = uploaded("ios", T0.plusSeconds(60), "rv1");
        String path = "/v1/admin/app-updates/";
        String s1 = dev.stepup();
        String s2 = dev.stepup();
        CompletableFuture<MoneyApp.Res> a = CompletableFuture.supplyAsync(() -> call(path + older + "/publish", s1));
        CompletableFuture<MoneyApp.Res> b = CompletableFuture.supplyAsync(() -> call(path + newer + "/publish", s2));
        assertEquals(200, b.join().status(), "the newer one always passes");
        MoneyApp.Res r = a.join();
        assertTrue(r.status() == 200 || "app_update_not_newer".equals(r.code()), r.toString());
        assertEquals(List.of(newer), Sql.on(app.db, "SELECT id FROM app_updates WHERE state = 'live'").query(UUID.class).list());
    }

    private MoneyApp.Res call(String path, String stepUp) {
        try {
            return app.call("POST", path, dev.token(), null, "x-step-up", stepUp);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void onlyTheSteppedUpDeveloperPublishesOrRollsBack() throws Exception {
        UUID id = uploaded("android", T0, "rv1");
        Staff other = app.staff("admin");
        for (String what : List.of("publish", "rollback")) {
            String path = "/v1/admin/app-updates/" + id + "/" + what;
            assertEquals(403, app.call("POST", path, other.token(), null, "x-step-up", other.stepup()).status(), "an admin who is not the developer");
            assertEquals(403, app.call("POST", path, dev.token(), null).status(), "the developer without a step-up");
        }
        assertEquals("staged", Sql.on(app.db, "SELECT state FROM app_updates WHERE id = $1", id).query(String.class).single());
        assertEquals(200, act(id, "publish").status());
        assertEquals(403, app.call("POST", "/v1/admin/app-updates/" + id + "/rollback", dev.token(), null).status());
        assertEquals("live", Sql.on(app.db, "SELECT state FROM app_updates WHERE id = $1", id).query(String.class).single());
    }

    @Test
    void onlyTheSteppedUpDeveloperUploadsAndABadBundleSpendsNoStepUp() throws Exception {
        byte[] zip = AppUpdateBundleTest.zip(AppUpdateBundleTest.files("android", UUID.randomUUID(), T0, "rv1"));
        assertEquals(403, upload(app.staff("admin"), zip, true).statusCode(), "an admin who is not the developer");
        assertEquals(403, upload(dev, zip, false).statusCode(), "the developer without a step-up");
        String stepUp = dev.stepup();
        HttpResponse<byte[]> bad = send(HttpRequest.newBuilder(URI.create(app.base + "/v1/admin/app-updates"))
                .POST(HttpRequest.BodyPublishers.ofByteArray("nope".getBytes(StandardCharsets.UTF_8)))
                .header("authorization", "Bearer " + dev.token()).header("x-step-up", stepUp));
        assertEquals(400, bad.statusCode());
        HttpResponse<byte[]> ok = send(HttpRequest.newBuilder(URI.create(app.base + "/v1/admin/app-updates"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(zip)).header("authorization", "Bearer " + dev.token()).header("x-step-up", stepUp));
        assertEquals(201, ok.statusCode(), "the refused body left the step-up unspent");
        assertEquals(409, upload(dev, zip, true).statusCode(), "the same update twice");
        assertEquals(403, app.call("GET", "/v1/admin/app-updates", app.staff("admin").token(), null).status());
        MoneyApp.Res list = app.call("GET", "/v1/admin/app-updates", dev.token(), null, "x-step-up", dev.stepup());
        assertEquals(200, list.status(), list.toString());
        assertEquals("staged", Json.str(((java.util.List<?>) list.at("updates")).get(0), "state"));
    }
}
