package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.routes.AppUpdateBundle.Answer;
import org.junit.jupiter.api.Test;

/** The upload checks of an OTA bundle and the manifest route's answer, without a database. */
class AppUpdateBundleTest {
    static final String BASE = "https://api.example.com";
    static final String SIG = "sig=\"c2ln\", keyid=\"main\"";

    /** A bundle as ota-bundle.mjs writes it (signatures are opaque to the server). */
    static Map<String, byte[]> files(String platform, UUID id, Instant createdAt, String runtime) {
        byte[] bundle = ("bundle " + id).getBytes(StandardCharsets.UTF_8);
        byte[] png = "png".getBytes(StandardCharsets.UTF_8);
        String bh = AppUpdateBundle.hash(bundle);
        String ph = AppUpdateBundle.hash(png);
        String manifest = SerdeJson.write(Json.obj("id", id.toString(), "createdAt", createdAt.toString(), "runtimeVersion", runtime,
                "launchAsset", asset(bh, "application/javascript"), "assets", List.of(asset(ph, "image/png"), asset(ph, "image/png")),
                "metadata", Json.obj(), "extra", Json.obj()));
        String rollback = SerdeJson.write(Json.obj("type", "rollBackToEmbedded", "parameters", Json.obj("commitTime", createdAt.plusMillis(1).toString())));
        Map<String, byte[]> f = new LinkedHashMap<>();
        f.put("update.json", SerdeJson.bytes(Json.obj("platform", platform, "channel", "default", "manifest", manifest,
                "manifest_signature", SIG, "rollback", rollback, "rollback_signature", SIG)));
        f.put("assets/" + bh, bundle);
        f.put("assets/" + ph, png);
        return f;
    }

    private static Map<String, Object> asset(String hash, String type) {
        return Json.obj("hash", hash, "key", "k", "contentType", type, "url", BASE + AppUpdateBundle.ASSET_PATH + hash);
    }

    static byte[] zip(Map<String, byte[]> files) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.putNextEntry(new ZipEntry("assets/"));
            for (var e : files.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue());
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    /** One fixed id, so a manifest taken from one valid() matches the assets of another. */
    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private static Map<String, byte[]> valid() { return files("android", ID, Instant.parse("2026-12-01T00:00:00Z"), "rv1"); }

    private static Map<String, byte[]> withUpdate(String key, Object value) {
        Map<String, byte[]> f = valid();
        @SuppressWarnings("unchecked")
        Map<String, Object> u = new LinkedHashMap<>((Map<String, Object>) SerdeJson.parse(new String(f.get("update.json"), StandardCharsets.UTF_8)));
        u.put(key, value);
        f.put("update.json", SerdeJson.bytes(u));
        return f;
    }

    private static String refusal(Map<String, byte[]> f) { return refusal(zip(f)); }

    private static String refusal(byte[] body) {
        ApiError e = assertThrows(ApiError.class, () -> AppUpdateBundle.read(body));
        assertEquals(400, e.status());
        return e.code();
    }

    @Test
    void readsTheSignedTextAsSentAndEachAssetOnce() {
        Map<String, byte[]> f = valid();
        AppUpdateBundle b = AppUpdateBundle.read(zip(f));
        assertEquals("android", b.platform());
        assertEquals("default", b.channel());
        assertEquals("rv1", b.runtimeVersion());
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"), b.commitTime());
        assertEquals(SIG, b.manifestSignature());
        assertEquals(Json.str(SerdeJson.parse(new String(f.get("update.json"), StandardCharsets.UTF_8)), "manifest"), b.manifest());
        assertEquals(2, b.assets().size(), "the png listed twice is stored once");
        for (AppUpdateBundle.Asset a : b.assets()) assertArrayEquals(f.get("assets/" + a.hash()), a.bytes());
    }

    @Test
    void refusesWhatAppsCouldNotUse() {
        assertEquals("app_update_invalid_zip", refusal("not a zip".getBytes(StandardCharsets.UTF_8)));
        Map<String, byte[]> noMeta = valid();
        noMeta.remove("update.json");
        assertEquals("app_update_invalid_zip", refusal(noMeta));
        Map<String, byte[]> extra = valid();
        extra.put("assets/stray", new byte[] {1});
        assertEquals("app_update_invalid_zip", refusal(extra));
        Map<String, byte[]> missing = valid();
        missing.keySet().removeIf(k -> k.startsWith("assets/") && missing.get(k).length == 3);
        assertEquals("app_update_invalid_asset_bytes", refusal(missing));
        Map<String, byte[]> changed = valid();
        changed.replaceAll((k, v) -> k.startsWith("assets/") ? "other".getBytes(StandardCharsets.UTF_8) : v);
        assertEquals("app_update_invalid_asset_bytes", refusal(changed));
        assertEquals("app_update_invalid_platform", refusal(withUpdate("platform", "web")));
        assertEquals("app_update_invalid_channel", refusal(withUpdate("channel", "Prod uction")));
        assertEquals("app_update_invalid_update", refusal(withUpdate("manifest_signature", "sig=\"x\"\r\nx-evil: 1")));
        assertEquals("app_update_invalid_manifest", refusal(withUpdate("manifest", "[]")));
    }

    @Test
    void refusesAssetsServedElsewhereAndARollbackNoNewerThanTheUpdate() {
        Map<String, byte[]> f = valid();
        String manifest = Json.str(SerdeJson.parse(new String(f.get("update.json"), StandardCharsets.UTF_8)), "manifest");
        assertEquals("app_update_invalid_asset", refusal(withUpdate("manifest", manifest.replace(BASE + AppUpdateBundle.ASSET_PATH, "https://evil.example/x/"))));
        for (String type : List.of("image/svg+xml", "text/html", "application/xhtml+xml"))
            assertEquals("app_update_invalid_asset", refusal(withUpdate("manifest", manifest.replace("image/png", type))), type);
        String same = SerdeJson.write(Json.obj("type", "rollBackToEmbedded", "parameters", Json.obj("commitTime", "2026-12-01T00:00:00Z")));
        assertEquals("app_update_invalid_rollback", refusal(withUpdate("rollback", same)));
        String other = SerdeJson.write(Json.obj("type", "noUpdateAvailable"));
        assertEquals("app_update_invalid_rollback", refusal(withUpdate("rollback", other)));
    }

    @Test
    void answersTheManifestUnlessRunningItAndTheRollbackUnlessOnTheEmbeddedBundle() {
        UUID id = UUID.randomUUID();
        String embedded = UUID.randomUUID().toString();
        assertEquals(Answer.NONE, AppUpdateBundle.answer(null, null, embedded, embedded));
        assertEquals(Answer.MANIFEST, AppUpdateBundle.answer("live", id, embedded, embedded));
        assertEquals(Answer.MANIFEST, AppUpdateBundle.answer("live", id, null, null));
        assertEquals(Answer.NONE, AppUpdateBundle.answer("live", id, id.toString().toUpperCase(java.util.Locale.ROOT), embedded));
        assertEquals(Answer.ROLLBACK, AppUpdateBundle.answer("rolled_back", id, id.toString(), embedded));
        assertEquals(Answer.NONE, AppUpdateBundle.answer("rolled_back", id, embedded, embedded));
        assertEquals(Answer.NONE, AppUpdateBundle.answer("rolled_back", id, null, embedded));
    }

    @Test
    void multipartCarriesOneSignedPart() {
        String body = new String(AppUpdateBundle.multipart("b1", "directive", "{\"type\":\"x\"}", SIG), StandardCharsets.UTF_8);
        assertEquals("--b1\r\ncontent-type: application/json; charset=utf-8\r\ncontent-disposition: form-data; name=\"directive\"\r\n"
                + "expo-signature: " + SIG + "\r\n\r\n{\"type\":\"x\"}\r\n--b1--\r\n", body);
    }
}
