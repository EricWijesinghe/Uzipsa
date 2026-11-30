package malkkeum.api.routes;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import malkkeum.api.core.Config;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Providers;
import malkkeum.api.security.Edge;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Remote config: feature flags, maintenance mode and store version floors in one public document.
 * rust: routes/config.rs (public part; GET/PUT /v1/admin/config are in SettingsRoutes).
 */
@RestController
public class ConfigRoutes {
    static final List<String> FLAGS = List.of("booking", "chat", "payments");
    static final String CONFIG_KEY = "app_config";
    static final String BUSINESS_KEY = "business";
    private static final long CACHE_TTL_NANOS = 30_000_000_000L;
    static final String CACHE_CONTROL = "public, max-age=30";
    private static final byte[] INSTALL_ID_CONTEXT = "malkkeum/install-id/v1".getBytes(StandardCharsets.UTF_8);
    private static final int INSTALL_ID_HEX = 16;
    private static final int VERSION_HEX = 16;
    private static final List<String> OPEN_PREFIXES = List.of("/v1/config", "/v1/admin", "/v1/webhooks", "/v1/setup",
            "/v1/brand", "/v1/auth/staff/", "/v1/auth/refresh", "/v1/auth/logout");

    /** One entry, tagged with the database it was read from. */
    private record Cached(String db, long at, Map<String, Object> doc) {}
    private static volatile Cached cache;

    private final JdbcClient db;
    private final Config cfg;
    private final Providers providers;
    private final Edge edge;

    public ConfigRoutes(JdbcClient db, Config cfg, Providers providers, Edge edge) {
        this.db = db;
        this.cfg = cfg;
        this.providers = providers;
        this.edge = edge;
    }

    /** rust: config.rs::public_config. */
    @GetMapping("/v1/config")
    public ResponseEntity<byte[]> publicConfig() {
        Map<String, Object> doc = deepCopy(currentDocument(db, cfg));
        // Per response, not cached: a cleared sign-in card must hide its button on the next poll.
        doc.put("providers", providers(providers.integ()));
        // The console and staff host while the host split is on, so the apps can follow it; absent otherwise.
        String workBase = edge.workBase();
        if (workBase != null) doc.put("work_base", workBase);
        return ResponseEntity.ok().header("cache-control", CACHE_CONTROL).contentType(MediaType.APPLICATION_JSON).body(SerdeJson.bytes(doc));
    }

    /** Sign-in providers whose server keys are saved, so apps hide buttons the server would refuse. rust: config.rs::providers. */
    static List<String> providers(Integrations integ) {
        List<String> out = new ArrayList<>();
        if (integ.has(Integrations.Section.KAKAO)) out.add("kakao");
        if (integ.has(Integrations.Section.NAVER)) out.add("naver");
        if (integ.has(Integrations.Section.GOOGLE)) out.add("google");
        if (integ.has(Integrations.Section.APPLE)) out.add("apple");
        return out;
    }

    /** The public document, from the 30 s cache when fresh. */
    static Map<String, Object> currentDocument(JdbcClient db, Config cfg) {
        String key = cfg.databaseUrl();
        Cached c = cache;
        if (c != null && c.db.equals(key) && System.nanoTime() - c.at < CACHE_TTL_NANOS) return c.doc;
        Map<String, Object> d = publicDocument(load(db, CONFIG_KEY), load(db, BUSINESS_KEY), maintenanceState(db, cfg));
        d.put("api_base", stripTrailing(cfg.publicBaseUrl(), '/'));
        d.put("install_id", installId(cfg.dataKey()));
        d.put("booking", bookingRules(db, cfg));
        cache = new Cached(key, System.nanoTime(), d);
        return d;
    }

    /** The owner's booking-flow settings the apps follow: consult-first, the payment window and the visit hours. rust: config.rs::booking_rules. */
    static Map<String, Object> bookingRules(JdbcClient db, Config cfg) {
        Map<String, Object> m = new TreeMap<>();
        m.put("consult_first", SettingsRegistry.getFlag(db, cfg, "consult_first"));
        m.put("payment_request_hours", SettingsRegistry.getInt(db, cfg, "payment_request_hours"));
        m.put("visit_hour_start", SettingsRegistry.getInt(db, cfg, "visit_hour_start"));
        m.put("visit_hour_end", SettingsRegistry.getInt(db, cfg, "visit_hour_end"));
        m.put("max_open_requests", SettingsRegistry.getInt(db, cfg, "max_open_quote_requests"));
        return m;
    }

    /** The owner's maintenance switch and message from the settings registry. rust: config.rs::maintenance_state. */
    static Map<String, Object> maintenanceState(JdbcClient db, Config cfg) {
        Map<String, Object> m = new TreeMap<>();
        m.put("on", SettingsRegistry.getFlag(db, cfg, "maintenance_on"));
        m.put("message", SettingsRegistry.getText(db, cfg, "maintenance_message"));
        return m;
    }

    /** Called after any write that changes what publicDocument returns. */
    public static void invalidate() { cache = null; }

    static Object load(JdbcClient db, String key) {
        return db.sql("SELECT value FROM settings WHERE key = ?").param(key).query(String.class).optional()
                .map(SerdeJson::parse).orElseGet(TreeMap::new);
    }

    /** rust: config.rs::public_document. */
    static Map<String, Object> publicDocument(Object config, Object business, Map<String, Object> maintenance) {
        Map<String, Object> flags = new TreeMap<>();
        Object storedFlags = field(config, "flags");
        for (String f : FLAGS) flags.put(f, field(storedFlags, f) instanceof Boolean b ? b : true);
        Map<String, Object> m = new TreeMap<>();
        m.put("on", maintenance.get("on") instanceof Boolean b ? b : false);
        m.put("message", maintenance.get("message") instanceof String s ? s : "");
        Map<String, Object> d = new TreeMap<>();
        d.put("flags", flags);
        d.put("maintenance", m);
        d.put("app_versions", business instanceof Map<?, ?> bm && bm.containsKey("app_versions") ? bm.get("app_versions") : new TreeMap<>());
        d.put("brand_version", brandVersion(business));
        return d;
    }

    /** serde `value[key]`: the field of an object, else null. */
    private static Object field(Object v, String key) { return v instanceof Map<?, ?> m ? m.get(key) : null; }

    static boolean flagValue(Map<String, Object> doc, String feature) {
        return !(field(doc.get("flags"), feature) instanceof Boolean b) || b;
    }

    /** rust: setup/brand.rs::brand_version — first 16 hex of SHA-256 over serde_json::to_vec(business). */
    static String brandVersion(Object business) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(SerdeJson.bytes(business));
            return HexFormat.of().formatHex(h).substring(0, VERSION_HEX);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Same on every node of one install, never the same across installs. HMAC-SHA256(DATA_KEY, context), 16 hex. */
    static String installId(byte[] dataKey) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(dataKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(INSTALL_ID_CONTEXT)).substring(0, INSTALL_ID_HEX);
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Which feature a request path belongs to; payment paths under booking are checked first. */
    static String featureFor(String path) {
        if (path.endsWith("/deposit") || path.endsWith("/balance") || path.startsWith("/v1/checkouts") || path.startsWith("/v1/payments")) return "payments";
        if (path.startsWith("/v1/chat") || path.startsWith("/v1/partner/threads")) return "chat";
        if (path.startsWith("/v1/bookings") || path.startsWith("/v1/quote")) return "booking";
        return null;
    }

    private static boolean isNewBooking(String path) {
        return path.equals("/v1/bookings") || path.equals("/v1/subscriptions") || (path.startsWith("/v1/waitlist/") && path.endsWith("/accept"));
    }

    /** Stable error code for a refused request, or null when it may proceed. rust: config.rs::block_code. */
    static String blockCode(Map<String, Object> doc, String method, String path) {
        if (!path.startsWith("/v1/") || OPEN_PREFIXES.stream().anyMatch(path::startsWith)) return null;
        if (Boolean.TRUE.equals(field(doc.get("maintenance"), "on")) && method.equals("POST") && isNewBooking(path)) return "maintenance";
        String f = featureFor(path);
        if (f == null || flagValue(doc, f)) return null;
        return switch (f) {
            case "payments" -> "payments_disabled";
            case "chat" -> "chat_disabled";
            default -> "booking_disabled";
        };
    }

    private static String stripTrailing(String s, char c) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == c) end--;
        return s.substring(0, end);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepCopy(Map<String, Object> m) {
        Map<String, Object> out = new TreeMap<>();
        m.forEach((k, v) -> out.put(k, v instanceof Map<?, ?> inner ? deepCopy((Map<String, Object>) inner) : v));
        return out;
    }
}
