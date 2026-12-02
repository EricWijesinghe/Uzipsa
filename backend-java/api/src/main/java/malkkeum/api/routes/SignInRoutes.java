package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.Rank;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * M10.2 sign-in choices ({@code feature.sign_in_choices}): a staff member's own sign-in (minimum, preferred factor,
 * phones), the office's view of the minimums, and the phone unlock (PIN or fingerprint) of the console and team apps.
 * The unlock itself stays on the phone (it guards the stored refresh token); the server records which kind a phone
 * uses and ends that phone's session when it is forgotten or revoked. Off, the staff routes answer 404 to everyone but
 * the developer (the self-test path) and the team routes 404. Java only: the Rust reference has no such routes.
 */
@RestController
public class SignInRoutes {
    static final List<String> PLATFORMS = List.of("ios", "android");
    static final List<String> PREFERRED = List.of(SignInPolicy.PASSKEY, SignInPolicy.TOTP);

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Owner owner;

    public SignInRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Owner owner) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.owner = owner;
    }

    record Preferred(String preferred) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record Device(@Req String platform, @Req String unlockKind, @Req String refreshToken) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record Unlock(@Req String unlockKind) {}

    /** Off: 404 for all but the developer, so the developer can try the unlock before anyone else sees it. */
    private Auth.Caller open(Auth.Caller a) {
        if (!Features.on(db, Features.SIGN_IN_CHOICES) && !owner.isOwner(a.id())) throw ApiError.notFound();
        return a;
    }

    private static String iso(OffsetDateTime t) { return t == null ? null : t.toInstant().toString(); }

    private static String unlockKind(String raw) {
        if (!SignInPolicy.UNLOCK_KINDS.contains(raw)) throw ApiError.badRequest("invalid_unlock_kind");
        return raw;
    }

    /** A staff member's phones; {@code signed_in} is false once the phone's session ended (sign-out, revoke, expiry). */
    static List<Object> devices(JdbcClient db, UUID staff) {
        return Sql.on(db, """
                SELECT d.id, d.platform, d.unlock_kind, d.created_at, d.last_seen_at,
                       EXISTS (SELECT 1 FROM refresh_tokens r WHERE r.family_id = d.family_id AND r.subject = d.staff_id
                                  AND r.revoked_at IS NULL AND r.expires_at > now())
                  FROM staff_devices d WHERE d.staff_id = $1 ORDER BY d.last_seen_at DESC""", staff)
                .query((rs, n) -> (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "platform", rs.getString(2), "unlock_kind", rs.getString(3),
                        "created_at", iso(rs.getObject(4, OffsetDateTime.class)), "last_seen_at", iso(rs.getObject(5, OffsetDateTime.class)),
                        "signed_in", rs.getBoolean(6)))
                .list();
    }

    /** Forgets one phone of {@code staff}: the row goes and its session family ends (the staff epoch moves on, as a sign-out does). */
    static void forgetTx(JdbcClient db, UUID staff, UUID device) {
        UUID family = Sql.on(db, "DELETE FROM staff_devices WHERE id = $1 AND staff_id = $2 RETURNING family_id", device, staff)
                .query(UUID.class).optional().orElseThrow(ApiError::notFound);
        Sql.on(db, "WITH gone AS (UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND family_id = $2 AND revoked_at IS NULL "
                + "RETURNING subject, role) " + AuthRoutes.BUMP_STAFF_EPOCH, staff, family).update();
    }

    // ------------------------------------------------------------------ own sign-in

    @GetMapping("/v1/admin/me/sign-in")
    public ResponseEntity<byte[]> mine(HttpServletRequest req) {
        Auth.Caller a = open(guard.staff(req));
        String role = StaffMfa.role(db, a.id());
        String min = SignInPolicy.minimum(db, role);
        StaffMfa.Factors f = StaffMfa.factors(db, req, cfg, a.id());
        String preferred = Sql.on(db, "SELECT sign_in_preferred FROM staff WHERE id = $1", a.id()).query(String.class).optional().orElse(null);
        return Http.json(200, Json.obj("minimum", min, "meets", SignInPolicy.meets(min, f), "passkey_due", SignInPolicy.passkeyDue(min, f),
                "preferred", preferred, "methods", SignInPolicy.methods(min, f, preferred), "passkeys_allowed", "admin".equals(role),
                "devices", devices(db, a.id())));
    }

    /** The factor the sign-in asks for first ({@code passkey} or {@code totp}); null clears it. */
    @PutMapping("/v1/admin/me/sign-in")
    public ResponseEntity<byte[]> choose(HttpServletRequest req) {
        Auth.Caller a = open(guard.staff(req));
        Preferred in = StaffRoutes.strict(req, Preferred.class);
        if (in.preferred() != null && !PREFERRED.contains(in.preferred())) throw ApiError.badRequest("invalid_choice");
        if (Sql.on(db, "UPDATE staff SET sign_in_preferred = $2 WHERE id = $1 AND active", a.id(), in.preferred()).update() == 0) throw ApiError.unauthorized();
        Ops.audit(db, "staff", a.id(), "staff.sign_in_preferred", a.id().toString(), Json.obj("preferred", in.preferred()));
        return Http.json(200, Json.obj("ok", true, "preferred", in.preferred()));
    }

    /**
     * The console app on a phone records its unlock (none, PIN or fingerprint). The refresh token it holds names the
     * session family the phone stands for; it is only hashed and compared, never kept or logged. Sending it again
     * updates the same phone. Phones whose session already ended are dropped first.
     */
    @PostMapping("/v1/staff/devices")
    public ResponseEntity<byte[]> register(HttpServletRequest req) {
        Auth.Caller a = open(guard.staff(req));
        Device in = StaffRoutes.strict(req, Device.class);
        if (!PLATFORMS.contains(in.platform())) throw ApiError.badRequest("invalid_platform");
        String kind = unlockKind(in.unlockKind());
        UUID id = tx.execute(s -> {
            UUID family = Sql.on(db, """
                    SELECT family_id FROM refresh_tokens
                     WHERE token_hash = $1 AND subject = $2 AND revoked_at IS NULL AND expires_at > now()""",
                    Auth.sha256Hex(Codec.utf8(in.refreshToken())), a.id()).query(UUID.class).optional().orElseThrow(() -> ApiError.badRequest("device_unknown"));
            Sql.on(db, """
                    DELETE FROM staff_devices d WHERE d.staff_id = $1 AND NOT EXISTS (
                        SELECT 1 FROM refresh_tokens r WHERE r.family_id = d.family_id AND r.revoked_at IS NULL AND r.expires_at > now())""", a.id()).update();
            return Sql.on(db, """
                    INSERT INTO staff_devices (staff_id, family_id, platform, unlock_kind) VALUES ($1, $2, $3, $4)
                    ON CONFLICT (family_id) DO UPDATE SET platform = EXCLUDED.platform, unlock_kind = EXCLUDED.unlock_kind, last_seen_at = now()
                     WHERE staff_devices.staff_id = EXCLUDED.staff_id
                    RETURNING id""", a.id(), family, in.platform(), kind).query(UUID.class).optional().orElseThrow(ApiError::forbidden);
        });
        Ops.audit(db, "staff", a.id(), "none".equals(kind) ? "device.unlock_removed" : SignInPolicy.UNLOCK_ENROLLED, id.toString(),
                Json.obj("kind", kind, "platform", in.platform()));
        return Http.json(200, Json.obj("id", id.toString(), "unlock_kind", kind));
    }

    @DeleteMapping("/v1/staff/devices/{id}")
    public ResponseEntity<byte[]> forget(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = open(guard.staff(req));
        UUID id = AuthRoutes.pathUuid(idText);
        tx.executeWithoutResult(s -> forgetTx(db, a.id(), id));
        Ops.audit(db, "staff", a.id(), "device.forgotten", id.toString(), Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ the office

    /** The minimums in force and how many active accounts fall below them (they set a factor up at their next sign-in). */
    @GetMapping("/v1/admin/access/policy")
    public ResponseEntity<byte[]> policy(HttpServletRequest req) {
        open(guard.admin(req));
        Map<String, Object> stored = Json.obj();
        for (String k : List.of(SignInPolicy.ADMIN_KEY, SignInPolicy.STAFF_KEY, SignInPolicy.TEAM_KEY)) stored.put(k, SettingsRegistry.getText(db, cfg, k));
        Map<String, Object> below = Json.obj();
        Sql.on(db, """
                SELECT s.role,
                       count(*) FILTER (WHERE NOT EXISTS (SELECT 1 FROM staff_totp t WHERE t.staff_id = s.id AND t.enabled_at IS NOT NULL)
                                          AND NOT EXISTS (SELECT 1 FROM staff_passkeys p WHERE p.staff_id = s.id)),
                       count(*) FILTER (WHERE NOT EXISTS (SELECT 1 FROM staff_passkeys p WHERE p.staff_id = s.id))
                  FROM staff s WHERE s.active GROUP BY s.role""").query((rs, n) -> new Object[] {rs.getString(1), rs.getLong(2), rs.getLong(3)}).list()
                .forEach(r -> {
                    String min = SignInPolicy.minimum(db, (String) r[0]);
                    below.put((String) r[0], SignInPolicy.TOTP.equals(min) ? r[1] : SignInPolicy.PASSKEY.equals(min) ? r[2] : 0L);
                });
        long teamWithout = Sql.on(db, "SELECT count(*) FROM device_bindings WHERE status = 'active' AND unlock_kind = 'none'").query(Long.class).single();
        return Http.json(200, Json.obj("on", Features.on(db, Features.SIGN_IN_CHOICES), "stored", stored, "choices", SettingsRegistry.CHOICES,
                "below", below, "team_phones_without_unlock", teamWithout));
    }

    /**
     * Ends one phone's session of a lower account. An admin account's phone is the developer's (single-use step-up); the
     * own phones go through {@code DELETE /v1/staff/devices/{id}}.
     */
    @PostMapping("/v1/admin/staff/{id}/devices/{dev}/revoke")
    public ResponseEntity<byte[]> revoke(HttpServletRequest req, @PathVariable("id") String idText, @PathVariable("dev") String devText) {
        Auth.Caller a = open(guard.admin(req));
        UUID id = AuthRoutes.pathUuid(idText);
        UUID dev = AuthRoutes.pathUuid(devText);
        if (a.id().equals(id)) throw ApiError.badRequest("self_service");
        guard.outranksStaff(a, id);
        if (Rank.ofStaff(db, id).orElseThrow(ApiError::notFound) == Rank.ADMIN) guard.developer(req, a);
        tx.executeWithoutResult(s -> forgetTx(db, id, dev));
        Ops.audit(db, "staff", a.id(), "staff.device_revoked", id.toString(), Json.obj("device", dev.toString()));
        return Http.json(200, Json.obj("ok", true));
    }

    /** The phones of a lower account, for the account sheet. */
    @GetMapping("/v1/admin/staff/{id}/devices")
    public ResponseEntity<byte[]> staffDevices(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = open(guard.admin(req));
        UUID id = AuthRoutes.pathUuid(idText);
        guard.outranksStaff(a, id);
        return Http.json(200, Json.obj("devices", devices(db, id)));
    }

    // ------------------------------------------------------------------ team phones

    private TeamDevices.Actor teamCaller(HttpServletRequest req) {
        TeamDevices.Actor t = TeamDevices.caller(db, guard.auth(req));
        if (!Features.on(db, Features.TEAM_APP) || !Features.on(db, Features.SIGN_IN_CHOICES)) throw ApiError.notFound();
        return t;
    }

    /** Whether this install asks team phones for a PIN or fingerprint unlock. */
    @GetMapping("/v1/team/sign-in")
    public ResponseEntity<byte[]> teamPolicy(HttpServletRequest req) {
        teamCaller(req);
        return Http.json(200, Json.obj("unlock_required", SignInPolicy.teamUnlockRequired(db)));
    }

    /** The bound phone records its unlock; it proves it is that phone with its device key, as an approval does. */
    @PutMapping("/v1/team/devices/unlock")
    public ResponseEntity<byte[]> teamUnlock(HttpServletRequest req) {
        TeamDevices.Actor t = teamCaller(req);
        String device = TeamDevices.boundDevice(db, t, req.getHeader(TeamDevices.KEY_HEADER));
        if (device == null) throw ApiError.forbidden();
        Unlock in = StaffRoutes.strict(req, Unlock.class);
        String kind = unlockKind(in.unlockKind());
        UUID binding = Sql.on(db, "UPDATE device_bindings SET unlock_kind = $4 WHERE actor_kind = $1 AND actor_id = $2 AND device_id = $3 AND status = 'active' RETURNING id",
                t.kind(), t.id(), device, kind).query(UUID.class).optional().orElseThrow(ApiError::forbidden);
        TeamDevices.audit(db, t.auditRole(), t.id(), "none".equals(kind) ? "device.unlock_removed" : SignInPolicy.UNLOCK_ENROLLED, binding, Json.obj("kind", kind));
        return Http.json(200, Json.obj("ok", true, "unlock_kind", kind, "unlock_required", SignInPolicy.teamUnlockRequired(db)));
    }
}
