package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.BodyLimit;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * OTA updates for the Expo apps (M1.5, migration 9150), served by the expo-updates protocol v1 with code signing. CI
 * exports and signs a bundle per platform; the developer uploads it (staged), publishes it (live for its platform,
 * runtime version and channel) or rolls the live one back to the store build's embedded bundle. Nothing published
 * means 204 (no update), so an app keeps its embedded bundle. Java only: the Rust reference has no such routes.
 */
@RestController
public class AppUpdateRoutes {
    static final String DEFAULT_CHANNEL = "default";
    private static final int LIST_LIMIT = 100;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;

    public AppUpdateRoutes(JdbcClient db, TransactionTemplate tx, Guard guard) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
    }

    private record Served(UUID id, String state, String manifest, String manifestSignature, String rollback, String rollbackSignature) {}

    @GetMapping("/v1/app-updates/manifest")
    public ResponseEntity<byte[]> manifest(HttpServletRequest req) {
        if (!"1".equals(req.getHeader("expo-protocol-version"))) throw ApiError.badRequest("app_update_protocol");
        String platform = req.getHeader("expo-platform");
        String runtime = req.getHeader("expo-runtime-version");
        String channel = Optional.ofNullable(req.getHeader("expo-channel-name")).orElse(DEFAULT_CHANNEL);
        if (!AppUpdateBundle.isPlatform(platform) || !AppUpdateBundle.isHeaderText(runtime)) throw ApiError.badRequest("app_update_request");
        Optional<Served> s = Sql.on(db, """
                SELECT id, state, manifest, manifest_signature, rollback, rollback_signature FROM app_updates
                 WHERE platform = $1 AND runtime_version = $2 AND channel = $3 AND state IN ('live', 'rolled_back')
                 ORDER BY commit_time DESC LIMIT 1""", platform, runtime, channel)
                .query((rs, i) -> new Served(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)))
                .optional();
        AppUpdateBundle.Answer answer = s.map(u -> AppUpdateBundle.answer(u.state(), u.id(), req.getHeader("expo-current-update-id"),
                req.getHeader("expo-embedded-update-id"))).orElse(AppUpdateBundle.Answer.NONE);
        ResponseEntity.BodyBuilder out = ResponseEntity.status(answer == AppUpdateBundle.Answer.NONE ? 204 : 200)
                .header("expo-protocol-version", "1").header("expo-sfv-version", "0").header("cache-control", "private, max-age=0");
        if (answer == AppUpdateBundle.Answer.NONE) return out.build();
        String boundary = "uzipsa-" + UUID.randomUUID();
        byte[] body = answer == AppUpdateBundle.Answer.MANIFEST
                ? AppUpdateBundle.multipart(boundary, "manifest", s.get().manifest(), s.get().manifestSignature())
                : AppUpdateBundle.multipart(boundary, "directive", s.get().rollback(), s.get().rollbackSignature());
        return out.contentType(MediaType.parseMediaType("multipart/mixed; boundary=" + boundary)).body(body);
    }

    @GetMapping("/v1/app-updates/assets/{hash}")
    public ResponseEntity<byte[]> asset(@PathVariable("hash") String hash) {
        if (!AppUpdateBundle.isHash(hash)) throw ApiError.notFound();
        record Row(String type, byte[] bytes) {}
        Row r = Sql.on(db, "SELECT content_type, bytes FROM app_update_assets WHERE hash = $1", hash)
                .query((rs, i) -> new Row(rs.getString(1), rs.getBytes(2))).optional().orElseThrow(ApiError::notFound);
        // The URL names the content's hash, so the bytes behind it never change. shortcut: every download reads the
        // bytes from Postgres; put a cache in front at the edge if update traffic ever matters.
        return ResponseEntity.ok().header("cache-control", "public, max-age=31536000, immutable").header("x-content-type-options", "nosniff")
                .contentType(MediaType.parseMediaType(r.type())).body(r.bytes());
    }

    @GetMapping("/v1/admin/app-updates")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.developer(req);
        List<Map<String, Object>> rows = Sql.on(db, """
                SELECT id, platform, runtime_version, channel, state, commit_time, created_at, published_at, rolled_back_at
                  FROM app_updates ORDER BY commit_time DESC LIMIT $1""", LIST_LIMIT).query((rs, i) -> Json.obj(
                "id", rs.getObject(1, UUID.class).toString(), "platform", rs.getString(2), "runtime_version", rs.getString(3),
                "channel", rs.getString(4), "state", rs.getString(5), "commit_time", iso(rs.getObject(6, OffsetDateTime.class)),
                "created_at", iso(rs.getObject(7, OffsetDateTime.class)), "published_at", iso(rs.getObject(8, OffsetDateTime.class)),
                "rolled_back_at", iso(rs.getObject(9, OffsetDateTime.class)))).list();
        return Http.json(200, Json.obj("updates", rows));
    }

    private static String iso(OffsetDateTime t) { return t == null ? null : t.toInstant().toString(); }

    /** Stores a CI bundle as staged. The body is checked before the step-up is spent. */
    @PostMapping("/v1/admin/app-updates")
    public ResponseEntity<byte[]> upload(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        guard.checkDeveloper(req, a);
        AppUpdateBundle b = AppUpdateBundle.read(Body.bytes(req, (int) BodyLimit.MAX_BYTES));
        guard.developer(req, a);
        tx.executeWithoutResult(t -> {
            for (AppUpdateBundle.Asset x : b.assets())
                Sql.on(db, "INSERT INTO app_update_assets (hash, content_type, bytes) VALUES ($1, $2, $3) ON CONFLICT (hash) DO NOTHING",
                        x.hash(), x.contentType(), x.bytes()).update();
            boolean added = Sql.on(db, """
                    INSERT INTO app_updates (id, platform, runtime_version, channel, commit_time, manifest, manifest_signature, rollback, rollback_signature, uploaded_by)
                    VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10) ON CONFLICT (id) DO NOTHING""",
                    b.id(), b.platform(), b.runtimeVersion(), b.channel(), OffsetDateTime.ofInstant(b.commitTime(), java.time.ZoneOffset.UTC),
                    b.manifest(), b.manifestSignature(), b.rollback(), b.rollbackSignature(), a.id()).update() == 1;
            if (!added) throw ApiError.conflict("app_update_exists");
            Ops.audit(db, "staff", a.id(), "app_update.upload", b.id().toString(),
                    Json.obj("platform", b.platform(), "runtime_version", b.runtimeVersion(), "channel", b.channel(),
                            "bytes", b.manifest().getBytes(StandardCharsets.UTF_8).length + b.assets().stream().mapToLong(x -> x.bytes().length).sum()));
        });
        return Http.json(201, Json.obj("id", b.id().toString(), "platform", b.platform(), "runtime_version", b.runtimeVersion(),
                "channel", b.channel(), "state", "staged", "commit_time", b.commitTime().toString()));
    }

    /**
     * Makes a staged update the live one for its platform, runtime version and channel. It must be newer than every
     * update served there before: apps keep the newest update they hold, so an older one would never be taken (to go
     * back to an older version, CI builds that commit again).
     */
    @PostMapping("/v1/admin/app-updates/{id}/publish")
    public ResponseEntity<byte[]> publish(HttpServletRequest req, @PathVariable("id") String id) {
        Auth.Caller a = guard.developer(req);
        UUID uid = AuthRoutes.pathUuid(id);
        tx.executeWithoutResult(t -> {
            // One publish at a time, so two can never both pass the newer-than check.
            Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext('app_updates'))").query().singleRow();
            record Row(String platform, String runtime, String channel, String state, OffsetDateTime commit) {}
            Row r = Sql.on(db, "SELECT platform, runtime_version, channel, state, commit_time FROM app_updates WHERE id = $1 FOR UPDATE", uid)
                    .query((rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, OffsetDateTime.class)))
                    .optional().orElseThrow(ApiError::notFound);
            if (!"staged".equals(r.state())) throw ApiError.conflict("app_update_not_staged");
            Optional<OffsetDateTime> newest = Sql.on(db, """
                    SELECT commit_time FROM app_updates WHERE platform = $1 AND runtime_version = $2 AND channel = $3 AND state <> 'staged'
                     ORDER BY commit_time DESC LIMIT 1""",
                    r.platform(), r.runtime(), r.channel()).query(OffsetDateTime.class).optional();
            if (newest.isPresent() && !r.commit().isAfter(newest.get())) throw ApiError.conflict("app_update_not_newer");
            Sql.on(db, "UPDATE app_updates SET state = 'superseded' WHERE platform = $1 AND runtime_version = $2 AND channel = $3 AND state = 'live'",
                    r.platform(), r.runtime(), r.channel()).update();
            Sql.on(db, "UPDATE app_updates SET state = 'live', published_at = now() WHERE id = $1", uid).update();
            Ops.audit(db, "staff", a.id(), "app_update.publish", uid.toString(),
                    Json.obj("platform", r.platform(), "runtime_version", r.runtime(), "channel", r.channel()));
        });
        return Http.json(200, Json.obj("id", uid.toString(), "state", "live"));
    }

    /** Sends apps on the live update back to the store build's embedded bundle (the update's signed directive). */
    @PostMapping("/v1/admin/app-updates/{id}/rollback")
    public ResponseEntity<byte[]> rollback(HttpServletRequest req, @PathVariable("id") String id) {
        Auth.Caller a = guard.developer(req);
        UUID uid = AuthRoutes.pathUuid(id);
        tx.executeWithoutResult(t -> {
            int n = Sql.on(db, "UPDATE app_updates SET state = 'rolled_back', rolled_back_at = now() WHERE id = $1 AND state = 'live'", uid).update();
            if (n != 1) throw ApiError.conflict("app_update_not_live");
            Ops.audit(db, "staff", a.id(), "app_update.rollback", uid.toString(), Json.obj());
        });
        return Http.json(200, Json.obj("id", uid.toString(), "state", "rolled_back"));
    }
}
