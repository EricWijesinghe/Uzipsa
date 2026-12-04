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
 * rust: routes/uploads.rs (url_key, sign, verify, expiry_bucket, safe_name, sign_urls, owned, owned_by_team),
 * util.rs::own_upload. The upload and serve routes are in routes/UploadRoutes.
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
    /** Keys whose stored paths become unsigned public links: service icons, served only while in use (ServiceIcons.inUse). */
    static final Set<String> PUBLIC_KEYS = Set.of("icon");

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
        return signUnder(v, new Signer(urlKey(dataKey), publicBaseUrl, base, expiryBucket(now)), "");
    }

    private record Signer(byte[] key, String publicBaseUrl, String base, long exp) {
        Optional<String> nameOf(String stored) {
            String path = stored.startsWith(publicBaseUrl) ? stored.substring(publicBaseUrl.length()) : stored;
            if (!path.startsWith("/files/")) return Optional.empty();
            return Optional.of(path.substring("/files/".length())).filter(Uploads::safeName);
        }

        /** The live link for a string under {@code key}: signed for photo keys, public for icon keys, else unchanged. */
        String linkFor(String key, String stored) {
            if (PHOTO_KEYS.contains(key)) return nameOf(stored).map(n -> base + "/v1/files/" + n + "?exp=" + exp + "&sig=" + sign(this.key, n, exp)).orElse(stored);
            if (PUBLIC_KEYS.contains(key)) return nameOf(stored).map(n -> base + "/v1/files/" + n).orElse(stored);
            return stored;
        }
    }

    private static Object signUnder(Object v, Signer s, String key) {
        if (v instanceof String str) return s.linkFor(key, str);
        if (v instanceof List<?> items) {
            List<Object> out = new ArrayList<>(items.size());
            for (Object x : items) out.add(signUnder(x, s, key));
            return out;
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = m instanceof TreeMap<?, ?> ? new TreeMap<>() : new LinkedHashMap<>();
            m.forEach((k, x) -> out.put((String) k, signUnder(x, s, (String) k)));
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

    /**
     * Stored form of one of our upload URLs ({@code /files/<32 hex>.<ext>}), or empty for anything else. Accepts the
     * relative or base-prefixed form (current or former domain), with {@code /v1} and a signed query string; no traversal,
     * no foreign hosts. rust: util.rs::own_upload.
     */
    public static Optional<String> ownUpload(String base, List<String> former, String url) {
        String path = url;
        if (url.startsWith(base)) path = url.substring(base.length());
        else for (String b : former) if (url.startsWith(b)) { path = url.substring(b.length()); break; }
        if (path.startsWith("/v1")) path = path.substring(3);
        if (!path.startsWith("/files/")) return Optional.empty();
        String name = path.substring("/files/".length());
        if (name.indexOf('?') >= 0) name = name.substring(0, name.indexOf('?'));
        int dot = name.indexOf('.');
        if (dot < 0) return Optional.empty();
        String stem = name.substring(0, dot);
        String ext = name.substring(dot + 1);
        boolean ok = stem.length() == 32 && stem.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))
                && IMAGE_EXTS.contains(ext);
        return ok ? Optional.of("/files/" + name) : Optional.empty();
    }

    /** True when every path is an upload of {@code owner} (any uploader when null). Names are random, so this stops one user attaching another's photo. */
    public static boolean owned(org.springframework.jdbc.core.simple.JdbcClient db, java.util.UUID owner, List<String> paths) {
        Object[] names = new java.util.TreeSet<>(paths.stream().map(Uploads::trimFilesPrefix).toList()).toArray();
        long found = malkkeum.api.core.Sql.on(db, "SELECT count(DISTINCT file) FROM uploads WHERE file = ANY($1) AND ($2::uuid IS NULL OR owner_id = $2)",
                new org.springframework.jdbc.support.SqlArrayValue("text", names), owner).query(Long.class).single();
        return found == names.length;
    }

    /** Uploader roles whose photos are private (chat, completion, inspection): never made a public brand file or icon. */
    static final Object[] PRIVATE_UPLOADER_ROLES = {"customer", "pro", "member"};

    /**
     * True when every path is an upload by staff. Brand files and service icons are served unsigned to anyone, so a
     * customer's or a team's photo (chat, completion, signature) must not become one by an admin pasting its link.
     */
    public static boolean ownedByStaff(org.springframework.jdbc.core.simple.JdbcClient db, List<String> paths) {
        Object[] names = new java.util.TreeSet<>(paths.stream().map(Uploads::trimFilesPrefix).toList()).toArray();
        long found = malkkeum.api.core.Sql.on(db, "SELECT count(DISTINCT file) FROM uploads WHERE file = ANY($1) AND owner_role <> ALL($2)",
                new org.springframework.jdbc.support.SqlArrayValue("text", names), new org.springframework.jdbc.support.SqlArrayValue("text", PRIVATE_UPLOADER_ROLES))
                .query(Long.class).single();
        return found == names.length;
    }

    /** Like {@link #owned}, for a pro: files uploaded by the pro or by anyone on the pro's team. */
    public static boolean ownedByTeam(org.springframework.jdbc.core.simple.JdbcClient db, java.util.UUID pro, List<String> paths) {
        Object[] names = new java.util.TreeSet<>(paths.stream().map(Uploads::trimFilesPrefix).toList()).toArray();
        long found = malkkeum.api.core.Sql.on(db, """
                SELECT count(DISTINCT file) FROM uploads WHERE file = ANY($1)
                           AND (owner_id = $2 OR owner_id IN (SELECT id FROM team_members WHERE pro_id = $2))""",
                new org.springframework.jdbc.support.SqlArrayValue("text", names), pro).query(Long.class).single();
        return found == names.length;
    }

    /** str::trim_start_matches("/files/"): every leading repeat is removed. */
    private static String trimFilesPrefix(String p) {
        String s = p;
        while (s.startsWith("/files/")) s = s.substring("/files/".length());
        return s;
    }
}
