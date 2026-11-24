package malkkeum.api.uploads;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import malkkeum.api.security.Codec;

/**
 * Signed file URLs. Stored values are {@code /files/<name>}; responses carry
 * {@code <base>/v1/files/<name>?exp=<unix>&sig=<hex HMAC(url key, name "\n" exp)>}, the key derived from DATA_KEY.
 * rust: routes/uploads.rs (url_key, sign, verify, expiry_bucket, safe_name, sign_urls; the upload and serve routes and
 * the response filter land with phase 5).
 */
public final class Uploads {
    private static final long URL_BUCKET_SECS = 3600;
    private static final long URL_BUCKETS_AHEAD = 2;
    private static final byte[] KEY_CONTEXT = Codec.utf8("malkkeum/file-urls/v1");
    private static final int MAX_NAME_BYTES = 100;
    /** rust: util.rs::IMAGE_EXTS. */
    public static final List<String> IMAGE_EXTS = List.of("jpg", "png", "webp", "heic");
    /** JSON keys whose string values hold stored photo paths; free text elsewhere is never turned into a live link. */
    static final Set<String> PHOTO_KEYS = Set.of("url", "image_url", "logo_url", "photo", "photos", "before", "after", "before_photos", "after_photos");

    private Uploads() {}

    /** Key for file URL signatures, derived from DATA_KEY so the owner keeps one secret to protect. */
    public static byte[] urlKey(byte[] dataKey) { return Codec.hmacSha256(dataKey, KEY_CONTEXT); }

    private static byte[] tag(byte[] key, String name, long exp) { return Codec.hmacSha256(key, Codec.utf8(name + "\n" + exp)); }

    public static String sign(byte[] key, String name, long exp) { return Codec.hex(tag(key, name, exp)); }

    /** True only when the signature matches (constant-time) and {@code now} is not past {@code exp}. */
    public static boolean verify(byte[] key, String name, long exp, String sig, long now) {
        if (now > exp) return false;
        Optional<byte[]> raw = Codec.unhex(sig);
        return raw.isPresent() && Codec.ctEq(raw.get(), tag(key, name, exp));
    }

    /** Expiry for a URL issued at {@code now}: the hour boundary two buckets out (valid 1 to 2 hours, stable within the hour). */
    public static long expiryBucket(long now) { return (Math.floorDiv(now, URL_BUCKET_SECS) + URL_BUCKETS_AHEAD) * URL_BUCKET_SECS; }

    /** One plain file name with an image extension: no separators, no leading dot, at most 100 bytes. */
    public static boolean safeName(String name) {
        boolean charsOk = name.chars().allMatch(c -> (c < 0x80 && Character.isLetterOrDigit(c)) || c == '.' || c == '-' || c == '_');
        int dot = name.lastIndexOf('.');
        boolean extOk = dot >= 0 && IMAGE_EXTS.contains(name.substring(dot + 1));
        return charsOk && extOk && !name.startsWith(".") && Codec.utf8(name).length <= MAX_NAME_BYTES;
    }

    /**
     * Every stored {@code /files/<name>} (or {@code publicBaseUrl}-prefixed legacy form) under a photo key, as a signed URL
     * on {@code base}. Takes and returns SerdeJson values (Map/List/scalars); the input is not changed.
     */
    public static Object signUrls(Object v, byte[] dataKey, String publicBaseUrl, String base, long now) {
        return signUnder(v, new Signer(urlKey(dataKey), publicBaseUrl, base, expiryBucket(now)), false);
    }

    private record Signer(byte[] key, String publicBaseUrl, String base, long exp) {
        Optional<String> signedFor(String stored) {
            String path = stored.startsWith(publicBaseUrl) ? stored.substring(publicBaseUrl.length()) : stored;
            if (!path.startsWith("/files/")) return Optional.empty();
            String name = path.substring("/files/".length());
            if (!safeName(name)) return Optional.empty();
            return Optional.of(base + "/v1/files/" + name + "?exp=" + exp + "&sig=" + sign(key, name, exp));
        }
    }

    private static Object signUnder(Object v, Signer s, boolean photo) {
        if (v instanceof String str) return photo ? s.signedFor(str).orElse(str) : str;
        if (v instanceof List<?> items) {
            List<Object> out = new ArrayList<>(items.size());
            for (Object x : items) out.add(signUnder(x, s, photo));
            return out;
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = m instanceof TreeMap<?, ?> ? new TreeMap<>() : new LinkedHashMap<>();
            m.forEach((k, x) -> out.put((String) k, signUnder(x, s, PHOTO_KEYS.contains((String) k))));
            return out;
        }
        return v;
    }

    /**
     * Links point at the host the request came in on when it is one of ours ({@code https://<Host>} in ALLOWED_ORIGINS),
     * else at PUBLIC_BASE_URL. rust: uploads.rs::base_for_host.
     */
    public static String baseForHost(List<String> allowedOrigins, String publicBaseUrl, String host) {
        if (host == null) return publicBaseUrl;
        String origin = "https://" + host;
        return allowedOrigins.contains(origin) ? origin : publicBaseUrl;
    }
}
