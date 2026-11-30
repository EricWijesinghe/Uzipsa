package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.keys.KeysBundle;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.domain.Req;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Keys bundle for restores on a fresh server (KeysBundle). Making and checking one needs the owner and a password
 * step-up in {@code X-Step-Up}; the status needs an admin. rust: routes/keys.rs.
 */
@RestController
public class KeysRoutes {
    /** Base64 of the largest bundle, plus the passphrase and JSON framing. */
    static final int VERIFY_BODY_LIMIT = 8 * 1024;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;

    public KeysRoutes(JdbcClient db, Config cfg, Guard guard, Owner owner) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
    }

    private static ApiError bundleFailure(KeysBundle.BundleError e) { return ApiError.internal("keys bundle: " + e.getMessage(), null); }

    @GetMapping("/v1/admin/keys/status")
    public ResponseEntity<byte[]> status(HttpServletRequest req) {
        guard.admin(req);
        Optional<String> at = Sql.on(db, "SELECT verified_at FROM key_bundle_checks WHERE id = 1")
                .query((rs, n) -> {
                    OffsetDateTime t = rs.getObject(1, OffsetDateTime.class);
                    return t == null ? "" : t.toInstant().toString();
                }).optional();
        return Http.json(200, Json.obj("verified_at", at.filter(s -> !s.isEmpty()).orElse(null)));
    }

    /** Seals the live keys under a new passphrase and returns both. The passphrase is never stored. */
    @PostMapping("/v1/admin/keys/bundle")
    public ResponseEntity<byte[]> bundle(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        String passphrase = KeysBundle.newPassphrase();
        byte[] sealed;
        try {
            KeysBundle.Keys keys = KeysBundle.Keys.fromParts(cfg.dataKey(), cfg.jwtSecret());
            sealed = KeysBundle.seal(keys, passphrase);
            // The passphrase is shown only after the bundle has opened and matched the live keys.
            if (!KeysBundle.open(sealed, passphrase).matches(cfg.dataKey(), cfg.jwtSecret())) {
                throw ApiError.internal("keys bundle self-test failed", null);
            }
        } catch (KeysBundle.BundleError e) {
            throw bundleFailure(e);
        }
        // The bundle carries the master keys: never hand it out unseen.
        Ops.audit(db, "staff", a.id(), "owner.keys_bundle_issued", a.id().toString(), Map.of());
        owner.notify(a.id(), "owner.keys_bundle", "서버 열쇠 묶음을 내려받았어요");
        Map<String, Object> body = Json.obj("file_name", "keys-" + DAY.format(Instant.now()) + ".mkk", "bundle", Codec.b64(sealed),
                "passphrase", passphrase);
        return ResponseEntity.ok().header("cache-control", "no-store").contentType(MediaType.APPLICATION_JSON).body(SerdeJson.bytes(body));
    }

    record VerifyInput(@Req String bundle, @Req String passphrase) {}

    /** Upload test: a bundle that opens with the passphrase and matches the live keys sets verified_at. */
    @PostMapping("/v1/admin/keys/verify")
    public ResponseEntity<byte[]> verify(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        Body.Parsed p = Body.struct(req, VERIFY_BODY_LIMIT, VerifyInput.class);
        VerifyInput in = Body.bind(p.node(), VerifyInput.class);
        p.end();
        byte[] raw = Codec.unb64(RustStr.trim(in.bundle())).orElseThrow(() -> ApiError.badRequest("keys_not_opened"));
        KeysBundle.Keys opened;
        try {
            opened = KeysBundle.open(raw, in.passphrase());
        } catch (KeysBundle.BundleError e) {
            throw ApiError.badRequest("keys_not_opened");
        }
        if (!opened.matches(cfg.dataKey(), cfg.jwtSecret())) throw ApiError.badRequest("keys_mismatch");
        Instant verifiedAt = Sql.on(db, """
                INSERT INTO key_bundle_checks (id, verified_at) VALUES (1, now())
                         ON CONFLICT (id) DO UPDATE SET verified_at = excluded.verified_at
                         RETURNING verified_at""").query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant()).single();
        Ops.audit(db, "staff", a.id(), "owner.keys_bundle_verified", a.id().toString(), Map.of());
        owner.notify(a.id(), "owner.keys_bundle", "서버 열쇠 묶음을 확인했어요");
        return Http.json(200, Json.obj("verified_at", verifiedAt.toString()));
    }
}
