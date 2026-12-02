package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The counselor desk's signed update feed (M4.3). The owner signs a release offline (apps-desk/scripts/sign-update.mjs:
 * Ed25519 over the version and the installer's SHA-512); the developer publishes that here with a step-up. The desk
 * reads latest.yml (electron-updater's generic feed) to download, then the signed manifest, and installs only when the
 * signature checks against the public key built into it and the file's hash matches. This server never holds the key:
 * a row written here without the owner's signature installs nowhere. Public: the feed is no secret and is signed.
 */
@RestController
public class DeskUpdateRoutes {
    private static final String LATEST = """
            SELECT version, url, sha512, size, signature, published_at FROM desk_releases WHERE withdrawn_at IS NULL ORDER BY id DESC LIMIT 1""";

    private final JdbcClient db;
    private final Guard guard;

    public DeskUpdateRoutes(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    record Release(String version, String url, String sha512, long size, String signature, String publishedAt) {}

    private Release latest() {
        return Sql.on(db, LATEST).query((rs, n) -> new Release(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                rs.getObject(6, java.time.OffsetDateTime.class).toInstant().toString())).list().stream().findFirst().orElseThrow(ApiError::notFound);
    }

    /** electron-updater's generic-provider feed. Values are checked on write, so they need no YAML quoting beyond this. */
    @GetMapping("/v1/desk/update/latest.yml")
    public ResponseEntity<byte[]> latestYml() {
        Release r = latest();
        String yml = "version: " + r.version() + "\nfiles:\n  - url: " + r.url() + "\n    sha512: " + r.sha512() + "\n    size: " + r.size()
                + "\npath: " + r.url() + "\nsha512: " + r.sha512() + "\nreleaseDate: '" + r.publishedAt() + "'\n";
        return ResponseEntity.ok().header("content-type", "text/yaml; charset=utf-8").header("cache-control", "no-store")
                .body(yml.getBytes(StandardCharsets.UTF_8));
    }

    /** The signed release the desk verifies before it installs what latest.yml pointed it to. */
    @GetMapping("/v1/desk/update/manifest")
    public ResponseEntity<byte[]> manifest() {
        Release r = latest();
        return Http.json(200, Json.obj("version", r.version(), "url", r.url(), "sha512", r.sha512(), "size", r.size(), "signature", r.signature(),
                "released_at", r.publishedAt()));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ReleaseInput(@Req String version, @Req String url, @Req String sha512, @Req Long size, @Req String signature) {}

    static final String VERSION = "[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,6}";
    static final String BASE64_64_BYTES = "[A-Za-z0-9+/]{86}==";
    static final int URL_MAX = 500;

    /** Validates what the signing tool printed; the signature itself is the desk's to check (the key is offline). */
    static void check(ReleaseInput in) {
        if (!in.version().matches(VERSION)) throw ApiError.badRequest("invalid_version");
        if (!in.url().matches("https://\\S+") || in.url().length() > URL_MAX || in.url().contains("'")) throw ApiError.badRequest("invalid_url");
        if (!in.sha512().matches(BASE64_64_BYTES)) throw ApiError.badRequest("invalid_sha512");
        if (in.size() <= 0) throw ApiError.badRequest("invalid_size");
        if (!in.signature().matches(BASE64_64_BYTES)) throw ApiError.badRequest("invalid_signature");
    }

    /** Publishes a signed desk release (developer, step-up). Desks pick it up within their 4-hour check. */
    @PutMapping("/v1/admin/desk/update")
    public ResponseEntity<byte[]> publish(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        ReleaseInput in = StaffRoutes.strict(req, ReleaseInput.class);
        check(in);
        guard.developer(req, a);
        Sql.on(db, "INSERT INTO desk_releases (version, url, sha512, size, signature, published_by) VALUES ($1, $2, $3, $4, $5, $6)",
                in.version(), in.url(), in.sha512(), in.size(), in.signature(), a.id()).update();
        Ops.audit(db, a.role().asStr(), a.id(), "desk.update_published", in.version(), Json.obj("url", in.url(), "sha512", in.sha512()));
        return manifest();
    }

    /** Withdraws the current release (developer, step-up): the feed falls back to the one before, or to none. */
    @DeleteMapping("/v1/admin/desk/update")
    public ResponseEntity<byte[]> withdraw(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        guard.developer(req, a);
        String version = Sql.on(db, """
                UPDATE desk_releases SET withdrawn_at = now() WHERE id = (SELECT id FROM desk_releases WHERE withdrawn_at IS NULL ORDER BY id DESC LIMIT 1)
                RETURNING version""").query(String.class).list().stream().findFirst().orElseThrow(ApiError::notFound);
        Ops.audit(db, a.role().asStr(), a.id(), "desk.update_withdrawn", version, Map.of());
        return Http.json(200, Json.obj("withdrawn", version));
    }
}
