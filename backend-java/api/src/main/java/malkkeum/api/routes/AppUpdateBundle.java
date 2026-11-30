package malkkeum.api.routes;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;

/**
 * One OTA update as CI hands it over (.github/workflows/app-update.yml): a zip of {@code update.json} (platform,
 * channel, the manifest and the rollBackToEmbedded directive as the exact signed text, each with its expo-signature
 * value) and {@code assets/<hash>} for the launch asset and every asset. The private key never reaches this server: it
 * checks shape and asset hashes and serves the signed text byte for byte; the app checks the signature.
 */
record AppUpdateBundle(String platform, String channel, UUID id, String runtimeVersion, Instant commitTime, String manifest,
                       String manifestSignature, String rollback, String rollbackSignature, List<Asset> assets) {

    record Asset(String hash, String contentType, byte[] bytes) {}

    static final String ASSET_PATH = "/v1/app-updates/assets/";
    static final int MAX_ENTRIES = 2000;
    static final long MAX_UNZIPPED = 64L * 1024 * 1024;
    private static final Pattern HASH = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern CHANNEL = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    /** Printable ASCII only: the values go into response headers and part headers as they are. */
    private static final Pattern HEADER_TEXT = Pattern.compile("[\\x20-\\x7e]{1,4096}");
    /**
     * The types ota-bundle.mjs writes (its TYPES, the launch asset, the fallback). Assets are served from the client
     * domain, so nothing a browser would run there (text/html, image/svg+xml) is taken.
     */
    static final Set<String> CONTENT_TYPES = Set.of("application/javascript", "application/octet-stream", "application/json",
            "image/png", "image/jpeg", "image/gif", "image/webp", "font/ttf", "font/otf", "audio/mpeg", "audio/wav", "video/mp4");
    private static final Set<String> PLATFORMS = Set.of("ios", "android");

    static boolean isHash(String s) { return s != null && HASH.matcher(s).matches(); }

    static boolean isPlatform(String s) { return PLATFORMS.contains(s); }

    static boolean isChannel(String s) { return s != null && CHANNEL.matcher(s).matches(); }

    static boolean isHeaderText(String s) { return s != null && HEADER_TEXT.matcher(s).matches(); }

    /** base64url (no padding) SHA-256, the {@code hash} the expo-updates protocol puts on each asset. */
    static String hash(byte[] bytes) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiError invalid(String what) { return ApiError.badRequest("app_update_invalid_" + what); }

    /** Reads and checks an upload; every refusal is a 400 {@code app_update_invalid_<what>}. */
    static AppUpdateBundle read(byte[] zip) {
        Map<String, byte[]> files = unzip(zip);
        byte[] meta = files.remove("update.json");
        if (meta == null) throw invalid("zip");
        Object u = parse(meta, "update");
        String platform = Json.str(u, "platform");
        String channel = Json.str(u, "channel");
        String manifest = Json.str(u, "manifest");
        String manifestSig = Json.str(u, "manifest_signature");
        String rollback = Json.str(u, "rollback");
        String rollbackSig = Json.str(u, "rollback_signature");
        if (!isPlatform(platform)) throw invalid("platform");
        if (!isChannel(channel)) throw invalid("channel");
        if (manifest == null || rollback == null || !isHeaderText(manifestSig) || !isHeaderText(rollbackSig)) throw invalid("update");

        Object m = parse(manifest.getBytes(StandardCharsets.UTF_8), "manifest");
        UUID id = uuid(Json.str(m, "id"));
        Instant createdAt = instant(Json.str(m, "createdAt"), "manifest");
        String runtime = Json.str(m, "runtimeVersion");
        if (!isHeaderText(runtime) || runtime.length() > 256) throw invalid("runtime_version");
        List<Object> entries = new ArrayList<>();
        entries.add(Json.at(m, "launchAsset"));
        if (!(Json.at(m, "assets") instanceof List<?> list)) throw invalid("manifest");
        entries.addAll(list);

        Object r = parse(rollback.getBytes(StandardCharsets.UTF_8), "rollback");
        if (!"rollBackToEmbedded".equals(Json.str(r, "type"))) throw invalid("rollback");
        // Clients roll back only when the directive is newer than the update they run (expo-updates selection policy).
        if (!instant(Json.str(r, "parameters", "commitTime"), "rollback").isAfter(createdAt)) throw invalid("rollback");

        Map<String, Asset> assets = new HashMap<>();
        for (Object e : entries) {
            String hash = Json.str(e, "hash");
            String type = Json.str(e, "contentType");
            String url = Json.str(e, "url");
            if (!isHash(hash) || !CONTENT_TYPES.contains(type) || url == null || !url.endsWith(ASSET_PATH + hash))
                throw invalid("asset");
            byte[] bytes = files.get("assets/" + hash);
            if (bytes == null || !hash.equals(hash(bytes))) throw invalid("asset_bytes");
            assets.putIfAbsent(hash, new Asset(hash, type, bytes));
        }
        Set<String> extra = new HashSet<>(files.keySet());
        assets.keySet().forEach(h -> extra.remove("assets/" + h));
        if (!extra.isEmpty()) throw invalid("zip");
        return new AppUpdateBundle(platform, channel, id, runtime, createdAt, manifest, manifestSig, rollback, rollbackSig,
                List.copyOf(assets.values()));
    }

    private static Map<String, byte[]> unzip(byte[] zip) {
        Map<String, byte[]> out = new HashMap<>();
        long total = 0;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                if (e.isDirectory()) continue;
                if (out.size() >= MAX_ENTRIES) throw ApiError.badRequest("app_update_too_large");
                byte[] b = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 1, MAX_UNZIPPED - total + 1));
                total += b.length;
                if (total > MAX_UNZIPPED) throw ApiError.badRequest("app_update_too_large");
                if (out.put(e.getName(), b) != null) throw invalid("zip");
            }
        } catch (IOException | IllegalArgumentException e) {
            throw invalid("zip");
        }
        if (out.isEmpty()) throw invalid("zip");
        return out;
    }

    private static Object parse(byte[] text, String what) {
        try {
            Object v = SerdeJson.parse(new String(text, StandardCharsets.UTF_8));
            if (!(v instanceof Map<?, ?>)) throw invalid(what);
            return v;
        } catch (IllegalArgumentException e) {
            throw invalid(what);
        }
    }

    private static UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw invalid("manifest");
        }
    }

    private static Instant instant(String s, String what) {
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException | NullPointerException e) {
            throw invalid(what);
        }
    }

    /** A multipart/mixed body with one signed JSON part ({@code manifest} or {@code directive}), as expo-updates reads it. */
    static byte[] multipart(String boundary, String name, String json, String signature) {
        String body = "--" + boundary + "\r\n"
                + "content-type: application/json; charset=utf-8\r\n"
                + "content-disposition: form-data; name=\"" + name + "\"\r\n"
                + "expo-signature: " + signature + "\r\n\r\n"
                + json + "\r\n--" + boundary + "--\r\n";
        return body.getBytes(StandardCharsets.UTF_8);
    }

    enum Answer { NONE, MANIFEST, ROLLBACK }

    /**
     * What the manifest route answers, from the newest served update for the app's platform, runtime and channel
     * ({@code state} null when there is none): its manifest unless the app already runs it; after a rollback, the
     * directive unless the app already runs its embedded bundle.
     */
    static Answer answer(String state, UUID id, String currentId, String embeddedId) {
        if ("live".equals(state)) return id.toString().equalsIgnoreCase(currentId) ? Answer.NONE : Answer.MANIFEST;
        if ("rolled_back".equals(state)) return currentId == null || currentId.equalsIgnoreCase(embeddedId) ? Answer.NONE : Answer.ROLLBACK;
        return Answer.NONE;
    }
}
