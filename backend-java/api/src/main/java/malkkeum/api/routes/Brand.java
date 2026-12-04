package malkkeum.api.routes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Brand profile: `GET /v1/brand`, the PWA manifests, and the name helpers other pages use. rust: routes/setup/brand.rs. */
@RestController
public class Brand {
    /** Image slots the console derives from the logo: key, width, height. */
    static final List<String> SLOTS = List.of("favicon_32", "apple_180", "icon_192", "icon_512", "maskable_512", "og_1200", "store_1024");
    /** The product's own name, used only before an owner saves a profile. */
    public static final String DEFAULT_NAME = "다해";
    public static final String DEFAULT_COLOR = "#187A8F";
    /** SMS prefix and PG order names stay short; a longer name is cut to this many characters. */
    static final int SHORT_MAX = 12;

    private final JdbcClient db;
    private final Config cfg;

    public Brand(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    public static String nameOf(Object b) {
        String t = Json.text(b, "name");
        return t == null ? DEFAULT_NAME : t;
    }

    /** The English name for `en` when the owner set one; the main name otherwise. */
    public static String nameFor(Object b, String lang) {
        String en = Json.text(b, "name_en");
        return lang.startsWith("en") && en != null ? en : nameOf(b);
    }

    /** `short_name`, or the name cut to SHORT_MAX characters. */
    public static String shortOf(Object b) {
        String s = Json.text(b, "short_name");
        if (s != null) return s;
        String name = nameOf(b);
        return name.codePoints().limit(SHORT_MAX).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    /** Public, unsigned URL of a stored brand file (`/files/x` → `{base}/v1/files/x`); other links stay as they are. */
    public static String publicUrl(String base, String stored) {
        if (!stored.startsWith("/files/")) return stored;
        return stripTrailingSlashes(base) + "/v1/files/" + stored.substring("/files/".length());
    }

    static String stripTrailingSlashes(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '/') end--;
        return s.substring(0, end);
    }

    /** `assets` in `/v1/brand`: absolute public URLs, only the slots that are set (`logo` from `logo_url`). */
    static Map<String, Object> assets(String base, Object b) {
        Map<String, Object> out = new TreeMap<>();
        String logo = Json.text(b, "logo_url");
        if (logo != null) out.put("logo", publicUrl(base, logo));
        for (String k : SLOTS) {
            String p = Json.str(b, "brand_assets", k);
            if (p != null) out.put(k, publicUrl(base, p));
        }
        return out;
    }

    /** Whether `name` is the current logo or a current slot file: only those are served without a signature. */
    public static boolean isBrandFile(Object b, String name) {
        String path = "/files/" + name;
        if (path.equals(Json.str(b, "logo_url"))) return true;
        return Json.at(b, "brand_assets") instanceof Map<?, ?> m && m.values().stream().anyMatch(path::equals);
    }

    /** rust: brand.rs::brand_name_for — the name for texts in `lang`; a failed lookup uses the default brand. */
    public static String brandNameFor(JdbcClient db, String lang) {
        Object b;
        try {
            b = Business.value(db);
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(Brand.class).warn("brand lookup failed; using default brand: {}", e.toString());
            b = new java.util.TreeMap<String, Object>();
        }
        return nameFor(b, lang);
    }

    /** rust: setup.rs::brand_name — the Korean name. */
    public static String brandName(JdbcClient db) { return nameFor(Business.value(db), "ko"); }

    /** rust: brand.rs::short_brand — the SMS prefix; a failed lookup uses the default brand. */
    public static String shortBrand(JdbcClient db) {
        Object b;
        try {
            b = Business.value(db);
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(Brand.class).warn("brand lookup failed; using default brand: {}", e.toString());
            b = new java.util.TreeMap<String, Object>();
        }
        return shortOf(b);
    }

    /** `GET /v1/brand`: the stored profile, its version and public assets. rust: brand.rs::get_brand. */
    @GetMapping("/v1/brand")
    public ResponseEntity<byte[]> getBrand() {
        Object b = Business.value(db);
        Object out = b;
        if (b instanceof Map<?, ?> m) {
            Map<String, Object> copy = new TreeMap<>();
            m.forEach((k, v) -> copy.put((String) k, v));
            copy.put("version", ConfigRoutes.brandVersion(b));
            copy.put("assets", assets(cfg.publicBaseUrl(), b));
            out = copy;
        }
        return Http.json(200, out);
    }

    /** One icon entry: the brand slot's public path when set, else the built-in file. */
    private static Map<String, Object> icon(Object b, String slot, String fallback, String size, String purpose) {
        String p = Json.str(b, "brand_assets", slot);
        Map<String, Object> v = Json.obj("src", p == null ? fallback : publicUrl("", p), "sizes", size, "type", "image/png");
        if (purpose != null) v.put("purpose", purpose);
        return v;
    }

    private static List<Object> icons(Object b, String dir, boolean maskable) {
        String i192 = dir.equals("/assets") ? "/assets/icon-192.png" : dir + "/icons/Icon-192.png";
        String i512 = dir.equals("/assets") ? "/assets/icon-512.png" : dir + "/icons/Icon-512.png";
        List<Object> out = new ArrayList<>(List.of(icon(b, "icon_192", i192, "192x192", null), icon(b, "icon_512", i512, "512x512", null)));
        if (maskable) out.add(icon(b, "maskable_512", dir + "/icons/Icon-maskable-512.png", "512x512", "maskable"));
        return out;
    }

    /** The PWA manifest for `site`, `customer` or `console`; null for any other app. */
    static Map<String, Object> manifest(String app, Object b) {
        String name = nameOf(b);
        String shortName = shortOf(b);
        String color = Json.text(b, "primary_color");
        String tagline = Json.text(b, "tagline");
        Map<String, Object> m = switch (app) {
            case "site" -> Json.obj("name", name, "short_name", shortName, "lang", "ko", "start_url", "/", "display", "browser",
                    "description", tagline != null ? tagline : "입주청소·이사청소·아파트 청소, 상담으로 예약하는 홈클리닝.", "icons", icons(b, "/assets", false));
            case "customer" -> Json.obj("name", name, "short_name", shortName, "id", "/app/", "start_url", "/app/", "scope", "/app/",
                    "display", "standalone", "lang", "ko", "orientation", "portrait-primary", "prefer_related_applications", false,
                    "description", tagline != null ? tagline : "청소 상담을 요청하고 예약을 확인하세요.", "icons", icons(b, "/app", true));
            case "console" -> Json.obj("name", name + " 관리자", "short_name", shortName + " 관리", "id", "malkkeum-console",
                    "start_url", "/admin/", "display", "standalone", "lang", "ko", "orientation", "any",
                    "prefer_related_applications", false, "description", name + " 운영 콘솔 — 예약, 상담, 정산, 설정",
                    "icons", icons(b, "/admin", true));
            default -> null;
        };
        if (m == null) return null;
        m.put("background_color", "#0B1217");
        m.put("theme_color", color != null ? color : DEFAULT_COLOR);
        return m;
    }

    /** `GET /v1/brand/manifest/{site|customer|console}`. rust: brand.rs::get_manifest. */
    @GetMapping("/v1/brand/manifest/{app}")
    public ResponseEntity<byte[]> getManifest(@PathVariable String app) {
        Map<String, Object> m = manifest(app, Business.cached(db, cfg.databaseUrl()));
        if (m == null) throw ApiError.notFound();
        return ResponseEntity.ok().header("content-type", "application/manifest+json").header("cache-control", "no-cache").body(SerdeJson.bytes(m));
    }
}
