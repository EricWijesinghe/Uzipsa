package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/uploads.rs — photos are reachable only through signed /v1/files links, every stored path leaves the API
 * signed, and uploads are stored without EXIF or GPS. The router-internal checks become checks on what the server
 * wrote: `owned` is read from the uploads row, the stored file from CONTRACT_UPLOAD_DIR (the server's UPLOAD_DIR, when
 * this process can read it), the expired link is signed with CONTRACT_DATA_KEY (the server's DATA_KEY, when given).
 */
class UploadsContractTest extends ChatSuite {
    /** Smallest container the metadata stripper accepts: signature, IHDR, IEND. */
    static final byte[] PNG = bytes("\u0089PNG\r\n\u001a\n\0\0\0\rIHDR\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0IEND\0\0\0\0");

    private static byte[] bytes(String latin1) { return latin1.getBytes(StandardCharsets.ISO_8859_1); }

    record Uploaded(int status, JsonNode body) {}

    private static final String BOUNDARY = "XBOUNDARY";

    /** A multipart/form-data body with one file field. */
    static byte[] multipart(byte[] data, String filename, String type) {
        ByteArrayOutputStream body = new ByteArrayOutputStream(data.length + 256);
        body.writeBytes(("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\nContent-Type: " + type + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        body.writeBytes(data);
        body.writeBytes(("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return body.toByteArray();
    }

    /** POST /v1/uploads with one multipart field. */
    static Uploaded upload(Target t, String token, byte[] data, String filename, String type) { return send(t, token, multipart(data, filename, type)); }

    /** POST /v1/uploads with a ready multipart body. */
    static Uploaded send(Target t, String token, byte[] body) {
        Target.Response r = t.sendBytes("POST", "/v1/uploads", body, "authorization", "Bearer " + token, "content-type", "multipart/form-data; boundary=" + BOUNDARY);
        JsonNode parsed;
        try {
            parsed = Common.JSON.readTree(r.body());
        } catch (RuntimeException e) {
            parsed = tools.jackson.databind.node.NullNode.getInstance();
        }
        return new Uploaded(r.status(), parsed);
    }

    /** Uploads one PNG and returns the URL the API hands back. */
    static String uploadPng(Target t, String token) {
        Uploaded u = upload(t, token, PNG, "p.png", "image/png");
        assertEquals(200, u.status(), "upload: " + u.body());
        return u.body().get("url").asString();
    }

    /** The request path (with query) and the file name of a URL the API returned. */
    private String[] pathOf(String url) {
        String path = url.substring(url.indexOf("/v1/files/"));
        assertTrue(url.startsWith("http"), url);
        String name = path.substring("/v1/files/".length()).split("\\?")[0];
        return new String[] {path, name};
    }

    @Test
    void signedUploadIsServedAndThePublicPathIsGone() {
        String[] c = Common.login(app, "010-5000-0601", "customer");
        String url = uploadPng(app, c[0]);
        assertTrue(url.contains("/v1/files/") && url.contains("?exp=") && url.contains("&sig="), url);
        String[] p = pathOf(url);
        Target.Response r = app.get(p[0]);
        assertEquals(200, r.status());
        assertEquals("image/png", r.header("content-type"));
        assertArrayEquals(PNG, r.body());
        assertEquals(404, app.get("/files/" + p[1]).status(), "no public static path");
    }

    @Test
    void missingTamperedOrExpiredSignaturesAreRefused() {
        String[] c = Common.login(app, "010-5000-0602", "customer");
        String[] p = pathOf(uploadPng(app, c[0]));
        String basePath = p[0].split("\\?")[0];
        String query = p[0].split("\\?")[1];
        String exp = query.split("&")[0].replaceFirst("^exp=", "");
        String sig = query.split("sig=")[1];
        assertEquals(403, app.get(basePath).status(), "no signature");
        String flipped = (sig.startsWith("0") ? "1" : "0") + sig.substring(1);
        assertEquals(403, app.get(basePath + "?exp=" + exp + "&sig=" + flipped).status(), "tampered signature");
        String dataKey = System.getenv("CONTRACT_DATA_KEY");
        assumeTrue(dataKey != null && !dataKey.isBlank(), "CONTRACT_DATA_KEY not set: the expired-link case needs the server's DATA_KEY");
        long expired = Instant.now().getEpochSecond() - 10;
        assertEquals(403, app.get("/v1/files/" + p[1] + "?exp=" + expired + "&sig=" + sign(dataKey, p[1], expired)).status(), "expired link");
        long fresh = Instant.now().getEpochSecond() + 600;
        assertEquals(200, app.get("/v1/files/" + p[1] + "?exp=" + fresh + "&sig=" + sign(dataKey, p[1], fresh)).status(), "the test signs as the server does");
    }

    @Test
    void traversalNamesAreNotServed() {
        long exp = Instant.now().getEpochSecond() + 600;
        String sig = "00".repeat(32);
        String dataKey = System.getenv("CONTRACT_DATA_KEY");
        if (dataKey != null && !dataKey.isBlank()) sig = sign(dataKey, "../secret.png", exp);
        assertEquals(404, app.get("/v1/files/..%2Fsecret.png?exp=" + exp + "&sig=" + sig).status());
    }

    @Test
    void aPhotoCanOnlyBeAttachedByItsUploader() {
        String[] owner = Common.login(app, "010-5000-0603", "customer");
        String[] other = Common.login(app, "010-5000-0604", "customer");
        String name = pathOf(uploadPng(app, owner[0]))[1];
        assertEquals(UUID.fromString(owner[1]), Common.one("SELECT owner_id FROM uploads WHERE file = $1", name));
        assertEquals("customer", Common.one("SELECT owner_role FROM uploads WHERE file = $1", name));
        // routes/chat.rs::send runs uploads::owned for a photo message: the uploader may attach it, nobody else.
        String mine = Common.call(app, "POST", "/v1/chat/threads", owner[0], java.util.Map.of("topic", "사진")).str("id");
        String theirs = Common.call(app, "POST", "/v1/chat/threads", other[0], java.util.Map.of("topic", "사진")).str("id");
        Common.Res ok = Common.call(app, "POST", "/v1/chat/threads/" + mine + "/messages", owner[0], java.util.Map.of("kind", "photo", "url", "/files/" + name));
        assertEquals(200, ok.status(), ok.toString());
        Common.Res refused = Common.call(app, "POST", "/v1/chat/threads/" + theirs + "/messages", other[0], java.util.Map.of("kind", "photo", "url", "/files/" + name));
        assertEquals(400, refused.status(), "someone else's photo");
        assertEquals("invalid_message", refused.code());
        Common.Res unknown = Common.call(app, "POST", "/v1/chat/threads/" + mine + "/messages", owner[0],
                java.util.Map.of("kind", "photo", "url", "/files/ffffffffffffffffffffffffffffffff.jpg"));
        assertEquals(400, unknown.status(), "unknown file");
    }

    @Test
    void storedPhotoPathsLeaveTheApiSigned() {
        Common.exec("DELETE FROM content_items WHERE kind = 'banner'");
        Common.exec("INSERT INTO content_items (kind, title, image_url, active) VALUES ('banner', '{\"ko\":\"t\"}', '/files/0123456789abcdef0123456789abcdef.png', true)");
        try {
            Common.Res r = Common.call(app, "GET", "/v1/content?kind=banner", null, null);
            assertEquals(200, r.status(), r.toString());
            String url = r.body().get(0).get("image_url").asString();
            assertTrue(url.matches("https?://[^/]+/v1/files/0123456789abcdef0123456789abcdef\\.png\\?exp=\\d+&sig=[0-9a-f]{64}"), url);
        } finally {
            Common.exec("DELETE FROM content_items WHERE kind = 'banner'");
        }
    }

    private static byte[] jpegSegment(int marker, byte[] body) {
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        s.write(0xFF);
        s.write(marker);
        int len = body.length + 2;
        s.write(len >> 8);
        s.write(len & 0xFF);
        s.writeBytes(body);
        return s.toByteArray();
    }

    /** A JPEG whose EXIF block carries GPS coordinates, device and time, plus an XMP block. */
    static byte[] jpegWithGps() {
        ByteArrayOutputStream j = new ByteArrayOutputStream();
        j.write(0xFF);
        j.write(0xD8);
        j.writeBytes(jpegSegment(0xE0, bytes("JFIF\0\u0001\u0001\0\0\u0001\0\u0001\0\0")));
        j.writeBytes(jpegSegment(0xE1, bytes("Exif\0\0MM\0*\0\0\0\u0008GPSLatitude37.5665N GPSLongitude126.9780E Make=Acme DateTimeOriginal")));
        j.writeBytes(jpegSegment(0xE1, bytes("http://ns.adobe.com/xap/1.0/\0<x:xmpmeta>GPSLatitude</x:xmpmeta>")));
        j.writeBytes(jpegSegment(0xDB, new byte[65]));
        j.writeBytes(jpegSegment(0xDA, new byte[] {1, 1, 0, 0, 63, 0}));
        j.writeBytes(new byte[] {0x12, 0x34, (byte) 0xFF, (byte) 0xD9});
        return j.toByteArray();
    }

    private static boolean contains(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int k = 0; k < needle.length; k++) if (hay[i + k] != needle[k]) continue outer;
            return true;
        }
        return false;
    }

    @Test
    void uploadedPhotosAreStoredWithoutExifOrGps() throws Exception {
        String[] c = Common.login(app, "010-5000-0602", "customer");
        Uploaded u = upload(app, c[0], jpegWithGps(), "p.bin", "application/octet-stream");
        assertEquals(200, u.status(), u.body().toString());
        String[] p = pathOf(u.body().get("url").asString());
        Target.Response served = app.get(p[0]);
        assertEquals(200, served.status());
        assertEquals("image/jpeg", served.header("content-type"));
        byte[] got = served.body();
        for (String needle : new String[] {"GPSLatitude", "GPSLongitude", "Exif", "Make=Acme", "xmpmeta"}) {
            assertFalse(contains(got, bytes(needle)), needle + " survived");
        }
        byte[] tail = java.util.Arrays.copyOfRange(got, got.length - 4, got.length);
        assertArrayEquals(new byte[] {0x12, 0x34, (byte) 0xFF, (byte) 0xD9}, tail, "image data is untouched");
        String dir = System.getenv("CONTRACT_UPLOAD_DIR");
        if (dir != null && !dir.isBlank()) assertArrayEquals(Files.readAllBytes(Path.of(dir, p[1])), got, "what is served is what was stripped");
    }

    @Test
    void imagesThatCannotBeCleanedAreRefused() {
        String[] c = Common.login(app, "010-5000-0603", "customer");
        byte[] heic = bytes("\0\0\0\u0018ftypheic\0\0\0\0mif1heicEXIF-GPS");
        byte[] truncated = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0x00, 0x40, 'E'};
        for (byte[] b : new byte[][] {heic, truncated}) {
            Uploaded u = upload(app, c[0], b, "p.bin", "application/octet-stream");
            assertEquals(400, u.status(), u.body().toString());
            assertEquals("unsupported_image", u.body().path("error").path("code").asString(""));
        }
        assertEquals(0, Common.count("SELECT count(*) FROM uploads WHERE owner_id = $1", UUID.fromString(c[1])), "refused images leave no upload row");
    }

    @Test
    void uploadsNeedAnAccountAndAnImage() {
        Target.Response anon = app.sendBytes("POST", "/v1/uploads", PNG, "content-type", "multipart/form-data; boundary=X");
        assertEquals(401, anon.status());
        String[] c = Common.login(app, "010-5000-0605", "customer");
        Uploaded text = upload(app, c[0], bytes("hello"), "a.txt", "text/plain");
        assertEquals(400, text.status());
        assertEquals("unsupported_image", text.body().path("error").path("code").asString(""));
        Target.Response notMultipart = app.sendBytes("POST", "/v1/uploads", PNG, "authorization", "Bearer " + c[0], "content-type", "image/png");
        assertEquals(400, notMultipart.status(), notMultipart.text());
    }

    @Test
    void theDailyUploadQuotaIsPerAccount() {
        String[] c = Common.login(app, "010-5000-0606", "customer");
        Common.exec("INSERT INTO settings (key, value) VALUES ('reg.upload_daily_quota', '2'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value");
        try {
            uploadPng(app, c[0]);
            uploadPng(app, c[0]);
            Uploaded third = upload(app, c[0], PNG, "p.png", "image/png");
            assertEquals(429, third.status(), third.body().toString());
            assertEquals("upload_quota", third.body().path("error").path("code").asString(""));
            // Checked before the body is read: a body that is no multipart form at all gets the same answer.
            Uploaded unread = send(app, c[0], "not a form".getBytes(StandardCharsets.UTF_8));
            assertEquals(429, unread.status(), unread.body().toString());
            assertEquals("upload_quota", unread.body().path("error").path("code").asString(""));
            uploadPng(app, Common.login(app, "010-5000-0607", "customer")[0]);
        } finally {
            Common.exec("DELETE FROM settings WHERE key = 'reg.upload_daily_quota'");
        }
    }

    /** routes/uploads.rs::sign with url_key: HMAC-SHA256(HMAC-SHA256(DATA_KEY, "malkkeum/file-urls/v1"), name \n exp), hex. */
    static String sign(String dataKeyHex, String name, long exp) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(HexFormat.of().parseHex(dataKeyHex), "HmacSHA256"));
            byte[] key = m.doFinal("malkkeum/file-urls/v1".getBytes(StandardCharsets.UTF_8));
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(m.doFinal((name + "\n" + exp).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A burst of 16 uploads with a body just under the 12 MiB request cap: each is refused 400 file_too_large and none
     * gets a 5xx. The Java server once read every body whole and ran out of heap (500) under this burst.
     */
    @Test
    void aBurstOfOversizedUploadsIsRefusedWithoutAServerError() throws Exception {
        String[] c = Common.login(app, "010-5000-0699", "customer");
        // One body for every request: 16 copies would crowd the test JVM's own heap.
        byte[] big = multipart(new byte[12 * 1024 * 1024 - 512], "big.jpg", "image/jpeg");
        int burst = 16;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(burst);
        try {
            java.util.List<java.util.concurrent.Future<Uploaded>> sent = new java.util.ArrayList<>();
            for (int i = 0; i < burst; i++) sent.add(pool.submit(() -> send(app, c[0], big)));
            for (java.util.concurrent.Future<Uploaded> f : sent) {
                Uploaded u = f.get(120, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals("400 file_too_large", u.status() + " " + u.body().path("error").path("code").asString(""), u.body().toString());
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(200, upload(app, c[0], PNG, "p.png", "image/png").status(), "the server still takes uploads after the burst");
        String dir = System.getenv("CONTRACT_UPLOAD_DIR");
        if (dir != null && !dir.isBlank()) {
            try (java.util.stream.Stream<Path> files = Files.list(Path.of(dir))) {
                assertEquals(List.of(), files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".part")).toList(), "no part file left behind");
            }
        }
    }
}
