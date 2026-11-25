package malkkeum.api.routes;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Android App Links and Apple Universal Links for the Naver login callback. No values = a bare 404, so the link is
 * not verified. Saved console values (settings `app_links`) replace the env values as a set. rust: app_links.rs (public part).
 */
@RestController
public class AppLinks {
    /** Built-in store app ids (customer, partner): Android applicationId and iOS bundle identifier. */
    static final List<String> APP_IDS = List.of("kr.co.dahae.customer", "kr.co.dahae.partner");
    /** Naver login returns here; must match the apps' intent filter and applinks entry. */
    static final String NAVER_CALLBACK_PATH = "/auth/naver/callback";
    private static final String SETTINGS_KEY = "app_links";

    /** Link values: certificate fingerprints, Apple team id, app ids (empty = built-in). */
    record Links(List<String> androidCertSha256, Optional<String> appleTeamId, List<String> androidPackages, List<String> iosBundleIds) {}

    private final JdbcClient db;
    private final Config cfg;

    public AppLinks(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    /** Saved values when the owner has saved any, otherwise the env values. A row that does not decode is a 500. */
    Links current() {
        Object stored = Json.setting(db, SETTINGS_KEY);
        if (stored == null) return new Links(cfg.androidCertSha256(), cfg.appleTeamId(), List.of(), List.of());
        if (!(stored instanceof Map<?, ?> m)) throw ApiError.internal("app_links row does not decode", null);
        return new Links(strings(m, "android_cert_sha256"), optString(m, "apple_team_id"), strings(m, "android_packages"), strings(m, "ios_bundle_ids"));
    }

    /** serde `#[serde(default)] Vec<String>`: absent is empty; present must be a list of strings. */
    private static List<String> strings(Map<?, ?> m, String k) {
        if (!m.containsKey(k)) return List.of();
        if (!(m.get(k) instanceof List<?> l) || !l.stream().allMatch(x -> x instanceof String)) {
            throw ApiError.internal("app_links." + k + " does not decode", null);
        }
        return l.stream().map(String.class::cast).toList();
    }

    private static Optional<String> optString(Map<?, ?> m, String k) {
        Object v = m.get(k);
        if (v == null) return Optional.empty();
        if (!(v instanceof String s)) throw ApiError.internal("app_links." + k + " does not decode", null);
        return Optional.of(s);
    }

    private static List<String> idsOrDefault(List<String> ids) { return ids.isEmpty() ? APP_IDS : ids; }

    /** Digital Asset Links, one statement per app. */
    static List<Object> assetlinksDocument(List<String> certs, List<String> appIds) {
        return appIds.stream().map(id -> (Object) Json.obj("relation", List.of("delegate_permission/common.handle_all_urls"),
                "target", Json.obj("namespace", "android_app", "package_name", id, "sha256_cert_fingerprints", certs))).toList();
    }

    /** Apple App Site Association: applinks for the Naver callback and webcredentials for the same apps. */
    static Map<String, Object> aasaDocument(String team, List<String> bundleIds) {
        List<String> appIds = bundleIds.stream().map(id -> team + "." + id).toList();
        return Json.obj("applinks", Json.obj("details", List.of(Json.obj("appIDs", appIds,
                        "components", List.of(Json.obj("/", NAVER_CALLBACK_PATH, "comment", "Naver login"))))),
                "webcredentials", Json.obj("apps", appIds));
    }

    @GetMapping("/.well-known/assetlinks.json")
    public ResponseEntity<byte[]> assetlinks() {
        Links links = current();
        if (links.androidCertSha256().isEmpty()) return ResponseEntity.status(404).build();
        return Http.json(200, assetlinksDocument(links.androidCertSha256(), idsOrDefault(links.androidPackages())));
    }

    @GetMapping("/.well-known/apple-app-site-association")
    public ResponseEntity<byte[]> appleAppSiteAssociation() {
        Links links = current();
        if (links.appleTeamId().isEmpty()) return ResponseEntity.status(404).build();
        return Http.json(200, aasaDocument(links.appleTeamId().get(), idsOrDefault(links.iosBundleIds())));
    }
}
