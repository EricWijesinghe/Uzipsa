package malkkeum.api.routes;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Body;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.WebAuthn;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Android App Links and Apple Universal Links for the Naver login callback. No values = a bare 404, so the link is
 * not verified. Saved console values (settings `app_links`) replace the env values as a set. The owner console reads, saves and dry-runs the values. rust: app_links.rs.
 */
@RestController
public class AppLinks {
    /** Built-in store app ids (customer, partner): Android applicationId and iOS bundle identifier. */
    static final List<String> APP_IDS = List.of("kr.co.dahae.customer", "kr.co.dahae.partner");
    /**
     * The staff and admin console apps (M5.1, apps-expo/apps/console/app.config.ts): passkey sign-in only, named in both
     * files while feature.native_passkeys is on. The admin app is Android only (Managed Google Play). Their Android
     * statements and app-signed passkeys trust only the console app keys ({@link #CONSOLE_KEYS_KEY}), never the
     * customer and partner certificates: a leaked key of those apps must not sign developer assertions.
     */
    static final List<String> CONSOLE_ANDROID_IDS = List.of("kr.co.uzipsa.console", "kr.co.uzipsa.admin");
    static final List<String> CONSOLE_IOS_IDS = List.of("kr.co.uzipsa.console");
    /** M10.5 (feature.autofill_links): the team app (apps-expo/apps/team DEFAULT_APP_ID) joins webcredentials for its sign-in codes. */
    static final List<String> TEAM_IOS_IDS = List.of("kr.co.uzipsa.team");
    /** Naver login returns here; must match the apps' intent filter and applinks entry. */
    static final String NAVER_CALLBACK_PATH = "/auth/naver/callback";
    private static final String SETTINGS_KEY = "app_links";
    /** Uzipsa only (M5.1): the console apps' Play app-signing fingerprints, `{android_cert_sha256: [...]}`. */
    private static final String CONSOLE_KEYS_KEY = "console_app_keys";
    /** Desk app and admin app, each with a rotation spare. */
    private static final int MAX_CONSOLE_CERTS = 4;

    /** Link values: certificate fingerprints, Apple team id, app ids (empty = built-in). */
    record Links(List<String> androidCertSha256, Optional<String> appleTeamId, List<String> androidPackages, List<String> iosBundleIds) {}

    /** Customer, partner, and a spare for a renamed or second app. */
    private static final int MAX_APP_IDS = 4;
    /** Debug, upload, Play app signing and one rotation spare fit comfortably. */
    private static final int MAX_CERTS = 8;
    private static final int MAX_APP_ID_LEN = 150;

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;

    public AppLinks(JdbcClient db, Config cfg, Guard guard, Owner owner) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
    }

    Links current() { return current(db, cfg); }

    /** Saved values when the owner has saved any, otherwise the env values. A row that does not decode is a 500. */
    static Links current(JdbcClient db, Config cfg) {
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

    /**
     * With console app keys: one more statement per console app that lets it use this host's passkeys (Credential
     * Manager), signed by those keys only. No app-links certificates: no app-links statements.
     */
    static List<Object> assetlinksDocument(List<String> certs, List<String> appIds, List<String> consoleCerts) {
        List<Object> doc = new ArrayList<>(certs.isEmpty() ? List.of() : assetlinksDocument(certs, appIds));
        if (!consoleCerts.isEmpty()) for (String id : CONSOLE_ANDROID_IDS) doc.add(Json.obj("relation", List.of("delegate_permission/common.get_login_creds"),
                "target", Json.obj("namespace", "android_app", "package_name", id, "sha256_cert_fingerprints", consoleCerts)));
        return doc;
    }

    /** Apple App Site Association: applinks for the Naver callback and webcredentials for the same apps. */
    static Map<String, Object> aasaDocument(String team, List<String> bundleIds) { return aasaDocument(team, bundleIds, false); }

    /** With the console apps: webcredentials (passkeys) only, never the Naver callback. */
    static Map<String, Object> aasaDocument(String team, List<String> bundleIds, boolean consoleApps) {
        return aasaDocument(team, bundleIds, consoleApps, false);
    }

    /** With the team app too (autofill): webcredentials only, never the Naver callback. */
    static Map<String, Object> aasaDocument(String team, List<String> bundleIds, boolean consoleApps, boolean teamApp) {
        List<String> appIds = bundleIds.stream().map(id -> team + "." + id).toList();
        List<String> credApps = new ArrayList<>(appIds);
        List<String> extra = new ArrayList<>(consoleApps ? CONSOLE_IOS_IDS : List.of());
        if (teamApp) extra.addAll(TEAM_IOS_IDS);
        extra.stream().map(id -> team + "." + id).filter(id -> !credApps.contains(id)).forEach(credApps::add);
        return Json.obj("applinks", Json.obj("details", List.of(Json.obj("appIDs", appIds,
                        "components", List.of(Json.obj("/", NAVER_CALLBACK_PATH, "comment", "Naver login"))))),
                "webcredentials", Json.obj("apps", credApps));
    }

    /** The console app keys while feature.native_passkeys is on; else none. A row that does not decode is a 500. */
    static List<String> consoleCerts(JdbcClient db) {
        if (!Features.on(db, Features.NATIVE_PASSKEYS)) return List.of();
        return savedConsoleCerts(db);
    }

    /**
     * The console app keys in assetlinks.json (get_login_creds covers saved passwords and passkeys) while either
     * feature.native_passkeys or feature.autofill_links is on. Passkey origins stay with {@link #consoleCerts} alone.
     */
    static List<String> loginCredCerts(JdbcClient db) {
        if (!Features.on(db, Features.NATIVE_PASSKEYS) && !Features.on(db, Features.AUTOFILL_LINKS)) return List.of();
        return savedConsoleCerts(db);
    }

    private static List<String> savedConsoleCerts(JdbcClient db) {
        Object stored = Json.setting(db, CONSOLE_KEYS_KEY);
        if (stored == null) return List.of();
        if (!(stored instanceof Map<?, ?> m)) throw ApiError.internal("console_app_keys row does not decode", null);
        return strings(m, "android_cert_sha256");
    }

    /** The console apps' Android signing keys as passkey origins, while feature.native_passkeys is on; else none. */
    public static List<String> consoleApkKeyHashes(JdbcClient db, Config cfg) {
        return consoleCerts(db).stream().map(WebAuthn::apkKeyHash).toList();
    }

    @GetMapping("/.well-known/assetlinks.json")
    public ResponseEntity<byte[]> assetlinks() {
        Links links = current();
        List<String> console = loginCredCerts(db);
        if (links.androidCertSha256().isEmpty() && console.isEmpty()) return ResponseEntity.status(404).build();
        return Http.json(200, assetlinksDocument(links.androidCertSha256(), idsOrDefault(links.androidPackages()), console));
    }

    @GetMapping("/.well-known/apple-app-site-association")
    public ResponseEntity<byte[]> appleAppSiteAssociation() {
        Links links = current();
        if (links.appleTeamId().isEmpty()) return ResponseEntity.status(404).build();
        boolean autofill = Features.on(db, Features.AUTOFILL_LINKS);
        return Http.json(200, aasaDocument(links.appleTeamId().get(), idsOrDefault(links.iosBundleIds()),
                autofill || Features.on(db, Features.NATIVE_PASSKEYS), autofill));
    }

    // ------------------------------------------------------------------ owner console

    /** The admin API body: every field serde-default. */
    @JsonNaming(SnakeCaseStrategy.class)
    record LinksInput(List<String> androidCertSha256, String appleTeamId, List<String> androidPackages, List<String> iosBundleIds) {}

    private static List<String> orEmpty(List<String> l) { return l == null ? List.of() : l; }

    /** A refused value, with the error code for the 400. */
    static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;

        Refused(String code) { super(code, null, false, false); }
    }

    /** Checks and normalises owner input with the env rules: SHA-256 fingerprints and 10-character Team IDs. rust: app_links.rs::clean. */
    static Links clean(LinksInput in) throws Refused {
        List<String> deduped = cleanCerts(orEmpty(in.androidCertSha256()), MAX_CERTS);
        Optional<String> team = Optional.ofNullable(in.appleTeamId()).map(RustStr::trim).filter(t -> !t.isEmpty());
        Optional<String> teamId;
        try {
            teamId = Config.teamId(team);
        } catch (Config.ConfigError e) {
            throw new Refused("app_link_team_id");
        }
        return new Links(deduped, teamId, cleanIds(orEmpty(in.androidPackages()), false), cleanIds(orEmpty(in.iosBundleIds()), true));
    }

    /** Upper-case SHA-256 fingerprints, sorted and deduplicated, at most {@code max}. */
    static List<String> cleanCerts(List<String> in, int max) throws Refused {
        if (in.size() > max) throw new Refused("app_link_too_many_certs");
        try {
            return Config.certFingerprints("ANDROID_CERT_SHA256", in.stream().map(RustStr::trim).toList()).stream().sorted().distinct().toList();
        } catch (Config.ConfigError e) {
            throw new Refused("app_link_fingerprint");
        }
    }

    /** Trimmed, deduplicated in order, at most four. */
    private static List<String> cleanIds(List<String> input, boolean ios) throws Refused {
        if (input.size() > MAX_APP_IDS) throw new Refused("app_link_too_many_ids");
        List<String> out = new ArrayList<>();
        for (String raw : input) {
            String id = RustStr.trim(raw);
            if (!validAppId(id, ios)) throw new Refused("app_link_app_id");
            if (!out.contains(id)) out.add(id);
        }
        return List.copyOf(out);
    }

    /** Dot-separated segments that start with a letter; Android takes `_`, iOS `-`. At least two segments, 150 bytes at most. */
    static boolean validAppId(String id, boolean ios) {
        if (id.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_APP_ID_LEN) return false;
        String[] segs = id.split("\\.", -1);
        if (segs.length < 2) return false;
        for (String s : segs) {
            if (s.isEmpty() || !asciiAlpha(s.charAt(0))) return false;
            for (char c : s.toCharArray()) {
                if (!(asciiAlpha(c) || (c >= '0' && c <= '9') || (c == '_' && !ios) || (ios && c == '-'))) return false;
            }
        }
        return true;
    }

    private static boolean asciiAlpha(char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'); }

    /** What the two well-known files would contain, so the console can show it before the owner saves. */
    static Map<String, Object> preview(Links links, String source) {
        return Json.obj("android_cert_sha256", links.androidCertSha256(), "apple_team_id", links.appleTeamId().orElse(null),
                "android_packages", links.androidPackages(), "ios_bundle_ids", links.iosBundleIds(), "source", source,
                "assetlinks", links.androidCertSha256().isEmpty() ? null : assetlinksDocument(links.androidCertSha256(), idsOrDefault(links.androidPackages())),
                "aasa", links.appleTeamId().map(t -> (Object) aasaDocument(t, idsOrDefault(links.iosBundleIds()))).orElse(null));
    }

    /** The stored row, the audit payload: serde's Links. */
    private static Map<String, Object> linksJson(Links l) {
        return Json.obj("android_cert_sha256", l.androidCertSha256(), "apple_team_id", l.appleTeamId().orElse(null),
                "android_packages", l.androidPackages(), "ios_bundle_ids", l.iosBundleIds());
    }

    private String source() { return Json.setting(db, SETTINGS_KEY) == null ? "environment" : "database"; }

    private static Links input(HttpServletRequest req) {
        Body.Parsed p = Body.struct(req, LinksInput.class);
        LinksInput in = Body.bind(p.node(), LinksInput.class);
        p.end();
        try {
            return clean(in);
        } catch (Refused e) {
            throw ApiError.badRequest(e.getMessage());
        }
    }

    // rust: app_links.rs::get_links
    @GetMapping("/v1/admin/app-links")
    public ResponseEntity<byte[]> getLinks(HttpServletRequest req) {
        guard.staff(req);
        Links links = current();
        return Http.json(200, preview(links, source()));
    }

    /** Owner step-up: the package ids decide which app receives the Naver login callback. Validated before the gate. */
    @PutMapping("/v1/admin/app-links")
    public ResponseEntity<byte[]> putLinks(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        Links links = input(req);
        guard.developer(req, a);
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = $2, updated_at = now()",
                SETTINGS_KEY, Sql.jsonb(linksJson(links))).update();
        Ops.audit(db, "staff", a.id(), "app_links.update", "app_links", linksJson(links));
        owner.notify(a.id(), "owner.notice", "앱 링크 설정을 바꿨어요");
        return Http.json(200, preview(links, "database"));
    }

    /** Dry run of the save: checks the values and shows the two files that would be served. Saves nothing. */
    @PostMapping("/v1/admin/app-links/verify")
    public ResponseEntity<byte[]> verifyLinks(HttpServletRequest req) {
        guard.admin(req);
        return Http.json(200, preview(input(req), "unsaved"));
    }

    // ------------------------------------------------------------------ console app keys (Uzipsa only, M5.1)

    @JsonNaming(SnakeCaseStrategy.class)
    record ConsoleKeysInput(List<String> androidCertSha256) {}

    /** The console apps' Play app-signing fingerprints, saved whether or not the switch is on. */
    @GetMapping("/v1/admin/console-app-keys")
    public ResponseEntity<byte[]> getConsoleKeys(HttpServletRequest req) {
        guard.developerRank(req);
        return Http.json(200, Json.obj("android_cert_sha256", savedConsoleCerts(db)));
    }

    /** Developer step-up: these keys may sign admin and developer passkey assertions. Validated before the gate. */
    @PutMapping("/v1/admin/console-app-keys")
    public ResponseEntity<byte[]> putConsoleKeys(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        Body.Parsed p = Body.struct(req, ConsoleKeysInput.class);
        ConsoleKeysInput in = Body.bind(p.node(), ConsoleKeysInput.class);
        p.end();
        List<String> certs;
        try {
            certs = cleanCerts(orEmpty(in.androidCertSha256()), MAX_CONSOLE_CERTS);
        } catch (Refused e) {
            throw ApiError.badRequest(e.getMessage());
        }
        guard.developer(req, a);
        Map<String, Object> row = Json.obj("android_cert_sha256", certs);
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = $2, updated_at = now()",
                CONSOLE_KEYS_KEY, Sql.jsonb(row)).update();
        Ops.audit(db, "staff", a.id(), "console_app_keys.update", "console_app_keys", row);
        owner.notify(a.id(), "owner.notice", "콘솔 앱 서명 키를 바꿨어요");
        return Http.json(200, row);
    }
}
