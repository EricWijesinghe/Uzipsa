package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Ip;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Team app sign-in (M3.1, feature.team_app; off, every route here answers 404): phone code, then the device. The first
 * device of a person who never had one binds and gets a device key; the bound phone proves itself with that key. Any
 * other device (and every device after an office revoke) gets a one-time claim token and waits until the bound device
 * or an admin (step-up) approves it. Only live team leaders (crew) and pool workers sign in here; any other phone is
 * 409 not_team_member.
 */
@RestController
public class TeamAuthRoutes {
    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final AuthRoutes auth;

    public TeamAuthRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, AuthRoutes auth) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.auth = auth;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Verify(@Req String phone, @Req String code, @Req String deviceId, @Body.Default String deviceLabel, @Body.Default String deviceKey) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record Claim(@Req String claimToken) {}

    private void enabled() {
        if (!Features.on(db, Features.TEAM_APP)) throw ApiError.notFound();
    }

    private Map<String, Object> tokens(TeamDevices.Actor a, String device) {
        if (a.role() == Auth.Role.MEMBER) Sql.on(db, "UPDATE team_members SET last_login_at = now() WHERE id = $1", a.id()).update();
        Map<String, Object> t = AuthRoutes.issueTokens(db, cfg, a.id(), a.role(), false, null, device);
        t.put("status", "signed_in");
        return t;
    }

    /** Tokens plus the device key the phone keeps in secure storage; only its hash is stored. */
    private Map<String, Object> tokens(TeamDevices.Actor a, String device, Auth.OpaqueToken key) {
        Map<String, Object> t = tokens(a, device);
        t.put("device_key", key.token());
        return t;
    }

    @PostMapping("/v1/team/auth/verify")
    public ResponseEntity<byte[]> verify(HttpServletRequest req) {
        enabled();
        Ip ip = guard.ip(req);
        Verify r = AuthRoutes.body(req, Verify.class);
        String phone = AuthRoutes.phone(r.phone());
        String device = TeamDevices.deviceId(r.deviceId());
        String label = TeamDevices.label(r.deviceLabel());
        auth.checkCode(ip, phone, r.code(), Review.Fixed.TEAM);
        TeamDevices.Actor a = TeamDevices.actorForPhone(db, phone).orElseThrow(() -> ApiError.conflict("not_team_member"));
        // The store-review demo crew is shared by reviewers on several phones: no binding, demo rows only (TeamRoutes).
        if (a.demo()) return Http.json(200, tokens(a, null));
        String bound = TeamDevices.boundDevice(db, a, r.deviceKey());
        if (bound != null) return Http.json(200, tokens(a, bound));
        // Only a person who never had a phone binds without approval: after an office revoke (a lost or stolen phone,
        // a SIM swap) the next phone waits for the office like any other (plan §7.5).
        if (TeamDevices.activeDevice(db, a) == null && !TeamDevices.everBound(db, a)) {
            Auth.OpaqueToken key = Auth.newRefreshToken();
            if (TeamDevices.bindFirst(db, a, device, label, key.hash())) return Http.json(200, tokens(a, device, key));
        }
        Auth.OpaqueToken claim = Auth.newRefreshToken();
        UUID id = tx.execute(s -> TeamDevices.requestPending(db, a, device, label, claim.hash()));
        TeamDevices.audit(db, a.auditRole(), a.id(), "team.device_requested", id, Json.obj("label", label));
        return Http.json(202, Json.obj("status", "pending", "request_id", id.toString(), "claim_token", claim.token()));
    }

    /** The waiting device asks again: tokens once approved (the claim token works once), 202 while pending, else 404. */
    @PostMapping("/v1/team/auth/claim")
    public ResponseEntity<byte[]> claim(HttpServletRequest req) {
        enabled();
        String hash = Auth.sha256Hex(Codec.utf8(AuthRoutes.body(req, Claim.class).claimToken()));
        Auth.OpaqueToken key = Auth.newRefreshToken();
        Optional<Object[]> done = Sql.on(db, "UPDATE device_bindings SET claim_hash = NULL, key_hash = $2 WHERE claim_hash = $1 AND status = 'active' RETURNING actor_kind, actor_id, device_id",
                hash, key.hash()).query((rs, n) -> new Object[] {new TeamDevices.Actor(rs.getString(1), rs.getObject(2, UUID.class), false), rs.getString(3)}).optional();
        if (done.isPresent()) {
            TeamDevices.Actor a = (TeamDevices.Actor) done.get()[0];
            if (!TeamDevices.live(db, a)) throw ApiError.notFound();
            return Http.json(200, tokens(a, (String) done.get()[1], key));
        }
        boolean waiting = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM device_bindings WHERE claim_hash = $1 AND status = 'pending' AND " + TeamDevices.PENDING_FRESH + ")", hash)
                .query(Boolean.class).single();
        if (!waiting) throw ApiError.notFound();
        return Http.json(202, Json.obj("status", "pending"));
    }

    private static Map<String, Object> row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return Json.obj("id", rs.getObject("id", UUID.class).toString(), "label", rs.getString("label"), "status", rs.getString("status"),
                "approved_via", rs.getString("approved_via"), "created_at", String.valueOf(rs.getObject("created_at", java.time.OffsetDateTime.class)),
                "approved_at", Optional.ofNullable(rs.getObject("approved_at", java.time.OffsetDateTime.class)).map(String::valueOf).orElse(null),
                "unlock_kind", rs.getString("unlock_kind")); // M10.2: the phone's PIN or fingerprint unlock (SignInRoutes)
    }

    /** The caller's bound device and fresh waiting requests, newest first. */
    @GetMapping("/v1/team/devices")
    public ResponseEntity<byte[]> devices(HttpServletRequest req) {
        TeamDevices.Actor a = TeamDevices.caller(db, guard.auth(req));
        enabled();
        List<Map<String, Object>> out = Sql.on(db, "SELECT * FROM device_bindings WHERE actor_kind = $1 AND actor_id = $2 AND (status = 'active' OR (status = 'pending' AND "
                + TeamDevices.PENDING_FRESH + ")) ORDER BY created_at DESC", a.kind(), a.id()).query((rs, n) -> row(rs)).list();
        return Http.json(200, out);
    }

    /**
     * The bound device moves the sign-in to the new phone: it signs itself out by doing so. It proves it is the bound
     * device with its device key ({@link TeamDevices#KEY_HEADER}); a token alone (another sign-in route) is 403.
     */
    @PostMapping("/v1/team/devices/{id}/approve")
    public ResponseEntity<byte[]> approveOwn(HttpServletRequest req, @PathVariable("id") String idText) {
        TeamDevices.Actor a = TeamDevices.caller(db, guard.auth(req));
        enabled();
        if (TeamDevices.boundDevice(db, a, req.getHeader(TeamDevices.KEY_HEADER)) == null) throw ApiError.forbidden();
        UUID id = AuthRoutes.pathUuid(idText);
        tx.executeWithoutResult(s -> TeamDevices.approve(db, id, a, "device", a.id()));
        TeamDevices.audit(db, a.auditRole(), a.id(), "team.device_approved", id, Json.obj("via", "device"));
        return Http.json(200, Json.obj("ok", true));
    }

    /** Office list: {@code ?state=pending} (default) fresh waiting requests, {@code ?state=all} also the bound devices. */
    @GetMapping("/v1/admin/team/devices")
    public ResponseEntity<byte[]> adminDevices(HttpServletRequest req) {
        guard.admin(req);
        enabled();
        boolean all = Query.parse(req.getQueryString()).opt("state").filter("all"::equals).isPresent();
        String where = all ? "(d.status = 'active' OR (d.status = 'pending' AND d." + TeamDevices.PENDING_FRESH + "))" : "d.status = 'pending' AND d." + TeamDevices.PENDING_FRESH;
        List<Map<String, Object>> out = Sql.on(db, """
                SELECT d.*, COALESCE(NULLIF(p.name, ''), p.team_name, m.name, '') AS who, COALESCE(p.phone, m.phone) AS who_phone
                  FROM device_bindings d
                  LEFT JOIN pros p ON d.actor_kind = 'pro' AND p.id = d.actor_id
                  LEFT JOIN team_members m ON d.actor_kind = 'member' AND m.id = d.actor_id
                 WHERE""" + " " + where + " ORDER BY d.created_at DESC LIMIT 200").query((rs, n) -> {
                    Map<String, Object> m = row(rs);
                    m.put("actor_kind", rs.getString("actor_kind"));
                    m.put("actor_id", rs.getObject("actor_id", UUID.class).toString());
                    m.put("name", rs.getString("who"));
                    m.put("phone", rs.getString("who_phone"));
                    return m;
                }).list();
        return Http.json(200, out);
    }

    private Auth.Caller officeStepUp(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        enabled();
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        return a;
    }

    @PostMapping("/v1/admin/team/devices/{id}/approve")
    public ResponseEntity<byte[]> adminApprove(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = officeStepUp(req);
        UUID id = AuthRoutes.pathUuid(idText);
        TeamDevices.Actor who = tx.execute(s -> TeamDevices.approve(db, id, null, "office", a.id()));
        TeamDevices.audit(db, "staff", a.id(), "team.device_approved", id, Json.obj("via", "office", "actor", who.id().toString()));
        return Http.json(200, Json.obj("ok", true));
    }

    /** Ends a bound device or turns a request down; the phone signs in again from scratch. */
    @PostMapping("/v1/admin/team/devices/{id}/revoke")
    public ResponseEntity<byte[]> adminRevoke(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = officeStepUp(req);
        UUID id = AuthRoutes.pathUuid(idText);
        TeamDevices.Actor who = tx.execute(s -> TeamDevices.revoke(db, id));
        TeamDevices.audit(db, "staff", a.id(), "team.device_revoked", id, Json.obj("actor", who.id().toString()));
        return Http.json(200, Json.obj("ok", true));
    }
}
