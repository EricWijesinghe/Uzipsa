package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Lockout;
import malkkeum.api.security.Owner;
import malkkeum.api.security.PasswordHygiene;
import malkkeum.api.security.Passwords;
import malkkeum.api.security.Rank;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * M10.1 account control ({@code feature.account_control}): an admin sees a lower account's sign-in state and issues a
 * temporary password, ends its sessions or lifts its sign-in lock; the developer changes roles. A temporary password is
 * shown once, stored only hashed, and the account sets its own at the next sign-in ({@code /v1/auth/staff/password/change}).
 * Off, the admin routes answer 404 to everyone but the developer (the self-test path). Java only: the Rust reference
 * has no such routes, and its sign-in ignores the new columns (a temporary password then works as a plain one).
 */
@RestController
public class StaffAccessRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(StaffAccessRoutes.class);
    static final int TEMP_PASSWORD_HOURS = 24;
    static final String CHANGED = "staff.temp_password_changed";

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Owner owner;
    private final Lockout lockout;
    private final Sms sms;
    private final PasswordHygiene hygiene;

    public StaffAccessRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Owner owner, Lockout lockout, Sms sms, PasswordHygiene hygiene) {
        this.db = db;
        this.hygiene = hygiene;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.owner = owner;
        this.lockout = lockout;
        this.sms = sms;
    }

    record RoleInput(@Req String role) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record ChangeInput(@Req String changeToken, @Req String newPassword) {}

    /** An admin; with the switch off only the developer (404 for the rest, so the routes stay unseen). */
    private Auth.Caller admin(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        if (!Features.on(db, Features.ACCOUNT_CONTROL) && !owner.isOwner(a.id())) throw ApiError.notFound();
        return a;
    }

    /** The target of an admin action: not the caller (no self-service here; own password by reset code), strictly below the caller, existing. */
    private Rank target(Auth.Caller a, UUID id) {
        if (a.id().equals(id)) throw ApiError.badRequest("self_service");
        guard.outranksStaff(a, id);
        return Rank.ofStaff(db, id).orElseThrow(ApiError::notFound);
    }

    /** An admin account is the developer's: the developer gate (single-use step-up) on top of the rank check. */
    private void adminTargetGate(HttpServletRequest req, Auth.Caller a, UUID id) {
        if (target(a, id) == Rank.ADMIN) guard.developer(req, a);
    }

    /** Lockout rows of one account: its staff sign-in keys by email (exact match, no LIKE on the email) and its factor keys by id. */
    static int clearLockoutsTx(JdbcClient db, UUID id, String email) {
        return Sql.on(db, """
                DELETE FROM auth_lockouts
                 WHERE key IN ('staff:' || $1, 'mfa:' || $2)
                    OR (key LIKE 'staff-ip:%' AND substr(key, strpos(key, '|') + 1) = $1)
                    OR (key LIKE 'mfa-ip:%' AND substr(key, strpos(key, '|') + 1) = $2)""", lower(email), id.toString()).update();
    }

    private static String lower(String email) { return malkkeum.api.core.RustStr.toLowercase(malkkeum.api.core.RustStr.trim(email)); }

    private static String iso(OffsetDateTime t) { return t == null ? null : t.toInstant().toString(); }

    @GetMapping("/v1/admin/staff/{id}/access")
    public ResponseEntity<byte[]> access(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        guard.outranksStaff(a, id);
        Map<String, Object> row = Sql.on(db, """
                SELECT s.password_breached_at, s.last_login_at, s.failed_logins, s.must_change_password, s.temp_password_expires_at, s.password_changed_at,
                       s.locked_until > now()
                         OR EXISTS (SELECT 1 FROM auth_lockouts l WHERE l.locked_until > now()
                                       AND (l.key = 'staff:' || lower(s.email)
                                            OR (l.key LIKE 'staff-ip:%' AND substr(l.key, strpos(l.key, '|') + 1) = lower(s.email)))),
                       (SELECT count(DISTINCT r.family_id) FROM refresh_tokens r WHERE r.subject = s.id AND r.revoked_at IS NULL AND r.expires_at > now())
                  FROM staff s WHERE s.id = $1""", id)
                .query((rs, n) -> Json.obj("last_login_at", iso(rs.getObject(2, OffsetDateTime.class)), "failed_logins", rs.getInt(3),
                        "must_change", rs.getBoolean(4), "temp_expires_at", iso(rs.getObject(5, OffsetDateTime.class)),
                        "password_changed_at", iso(rs.getObject(6, OffsetDateTime.class)), "locked", rs.getBoolean(7), "sessions", rs.getLong(8),
                        "password_breached_at", iso(rs.getObject(1, OffsetDateTime.class))))
                .optional().orElseThrow(ApiError::notFound);
        StaffMfa.Factors f = StaffMfa.factors(db, id);
        row.put("factors", Json.obj("totp", f.totp(), "passkeys", f.passkeys(), "recovery_left", f.recoveryLeft()));
        return Http.json(200, row);
    }

    /**
     * A temporary password for a lower account: a consultant needs an admin with a recent step-up; an admin needs the
     * developer (single-use step-up) and the owner gets a text. The account's sessions end, its lock lifts, and it must
     * set its own password at the next sign-in within 24 hours. The password is in this one answer only.
     */
    @PostMapping("/v1/admin/staff/{id}/temp-password")
    public ResponseEntity<byte[]> tempPassword(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        boolean adminTarget = target(a, id) == Rank.ADMIN;
        if (adminTarget) guard.developer(req, a);
        else StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        String password = Passwords.generate();
        String hash = Passwords.hashPasswordBlocking(password);
        Object[] done = tx.execute(s -> {
            Object[] row = Sql.on(db, "SELECT email, phone, active FROM staff WHERE id = $1 FOR UPDATE", id)
                    .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getBoolean(3)}).optional().orElseThrow(ApiError::notFound);
            if (!(Boolean) row[2]) throw ApiError.conflict("staff_inactive");
            PasswordHygiene.replacingTx(db, id);
            OffsetDateTime expires = Sql.on(db, """
                    UPDATE staff SET password_hash = $2, must_change_password = TRUE, temp_password_expires_at = now() + make_interval(hours => $3),
                                     temp_password_issued_by = $4, failed_logins = 0, locked_until = NULL
                     WHERE id = $1 RETURNING temp_password_expires_at""", id, hash, TEMP_PASSWORD_HOURS, a.id()).query(OffsetDateTime.class).single();
            clearLockoutsTx(db, id, (String) row[0]);
            Owner.endSessionsTx(db, id);
            Ops.audit(db, "staff", a.id(), "staff.temp_password_issued", id.toString(), Json.obj("target_rank", adminTarget ? "admin" : "staff"));
            return new Object[] {row[1], expires};
        });
        if (adminTarget) owner.notify(a.id(), "owner.notice", "관리자 계정에 임시 비밀번호를 발급했어요");
        notice(db, sms, id, (String) done[0], "staff.temp_password_notice", "관리자가 임시 비밀번호를 발급했어요");
        return ResponseEntity.status(200).header("cache-control", "no-store").contentType(MediaType.APPLICATION_JSON)
                .body(SerdeJson.bytes(Json.obj("password", password, "expires_at", iso((OffsetDateTime) done[1]))));
    }

    /**
     * The account holder learns of an admin's change to their sign-in (never a secret). Best effort: the change is
     * already made. No phone or no text queued leaves audit {@code <kind>_skipped}, so the owner sees the holder was not told.
     */
    static void notice(JdbcClient db, Sms sms, UUID id, String phone, String kind, String what) {
        boolean noPhone = phone == null || phone.isBlank();
        try {
            if (!noPhone) {
                sms.enqueue(Optional.empty(), phone, kind, "[" + Brand.shortBrand(db) + "] " + what + ". 본인이 요청하지 않았다면 관리자에게 알려 주세요.");
                return;
            }
        } catch (RuntimeException e) {
            LOG.warn("{} not queued: {}", kind, e.toString());
        }
        try {
            Ops.audit(db, "system", null, kind + "_skipped", id.toString(), Json.obj("reason", noPhone ? "no_phone" : "not_queued"));
        } catch (RuntimeException e) {
            LOG.warn("{} skip not audited: {}", kind, e.toString());
        }
    }

    @PostMapping("/v1/admin/staff/{id}/sessions/revoke")
    public ResponseEntity<byte[]> revokeSessions(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        adminTargetGate(req, a, id);
        tx.executeWithoutResult(s -> {
            Owner.endSessionsTx(db, id);
            Ops.audit(db, "staff", a.id(), "staff.sessions_revoked", id.toString(), Map.of());
        });
        return Http.json(200, Json.obj("ok", true));
    }

    @PostMapping("/v1/admin/staff/{id}/unlock")
    public ResponseEntity<byte[]> unlock(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        adminTargetGate(req, a, id);
        tx.executeWithoutResult(s -> {
            String email = Sql.on(db, "UPDATE staff SET failed_logins = 0, locked_until = NULL WHERE id = $1 RETURNING email", id)
                    .query(String.class).optional().orElseThrow(ApiError::notFound);
            clearLockoutsTx(db, id, email);
            Ops.audit(db, "staff", a.id(), "staff.unlocked", id.toString(), Map.of());
        });
        return Http.json(200, Json.obj("ok", true));
    }

    /**
     * The developer moves an account between consultant and admin. Making an admin needs a text route to the owner, as
     * an admin invite does; any change ends the account's sessions so its tokens carry the new role.
     */
    @PutMapping("/v1/admin/staff/{id}/role")
    public ResponseEntity<byte[]> role(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.developerRank(req);
        UUID id = AuthRoutes.pathUuid(idText);
        RoleInput in = StaffRoutes.strict(req, RoleInput.class);
        if (!in.role().equals("admin") && !in.role().equals("consultant")) throw ApiError.badRequest("invalid_role");
        Rank was = target(a, id);
        guard.mayGrant(a, in.role());
        boolean promote = in.role().equals("admin");
        if (promote) Owner.requireOwnerSms(db, a.id());
        guard.developer(req, a);
        if ((was == Rank.ADMIN) == promote) return Http.json(200, Json.obj("ok", true, "changed", false));
        tx.executeWithoutResult(s -> {
            if (Sql.on(db, "UPDATE staff SET role = $2 WHERE id = $1 AND NOT is_owner", id, in.role()).update() == 0) throw ApiError.notFound();
            Owner.endSessionsTx(db, id);
            Ops.audit(db, "staff", a.id(), "staff.role_changed", id.toString(), Json.obj("role", in.role()));
        });
        if (promote) owner.notify(a.id(), "owner.notice", "직원을 관리자로 바꿨어요");
        return Http.json(200, Json.obj("ok", true, "changed", true));
    }

    /**
     * Sets the account's own password after a temporary one, with the token the sign-in answered. Not the temporary
     * password again, and the policy of every staff password; every session ends, so the next sign-in is a fresh one.
     */
    @PostMapping("/v1/auth/staff/password/change")
    public ResponseEntity<byte[]> change(HttpServletRequest req) {
        ChangeInput in = AuthRoutes.body(req, ChangeInput.class);
        Auth.StepUp t;
        try {
            t = Auth.verifyPwChange(Auth.jwtKeys(cfg), in.changeToken());
        } catch (ApiError e) {
            throw ApiError.unauthorized();
        }
        Pending p = pending(t);
        List<Lockout.Key> keys = Lockout.keys("staff", guard.ip(req), p.email());
        lockout.delay(keys);
        lockout.check(keys);
        if (p.expired()) throw ApiError.unauthorized("temp_password_expired");
        Passwords.checkPasswordPolicy(in.newPassword()).ifPresent(code -> { throw ApiError.badRequest(code); });
        if (Passwords.verifyPasswordBlocking(in.newPassword(), p.hash())) throw ApiError.badRequest("password_reused");
        List<String> warnings = hygiene.checkNew(Optional.of(p.id()), in.newPassword());
        String hash = Passwords.hashPasswordBlocking(in.newPassword());
        tx.executeWithoutResult(s -> {
            // Under the row lock: a second change with the same token lost the race (the epoch moved on).
            Integer epoch = Sql.on(db, "SELECT session_epoch FROM staff WHERE id = $1 AND active AND " + PENDING + " FOR UPDATE", p.id(), hygiene.on())
                    .query(Integer.class).optional().orElseThrow(ApiError::unauthorized);
            if (epoch != t.epoch()) throw ApiError.unauthorized();
            PasswordHygiene.replacingTx(db, p.id());
            Sql.on(db, """
                    UPDATE staff SET password_hash = $2, must_change_password = FALSE, temp_password_expires_at = NULL,
                                     temp_password_issued_by = NULL, password_changed_at = now(), failed_logins = 0, locked_until = NULL
                     WHERE id = $1""", p.id(), hash).update();
            Owner.endSessionsTx(db, p.id());
            if (p.temporary()) {
                Ops.audit(db, "staff", p.id(), CHANGED, p.id().toString(), Json.obj("issued_by", p.issuedBy() == null ? null : p.issuedBy().toString()));
            } else {
                Ops.audit(db, "staff", p.id(), "staff.breached_password_changed", p.id().toString(), Map.of());
            }
        });
        lockout.success(keys);
        return Http.json(200, warnings.isEmpty() ? Json.obj("ok", true) : Json.obj("ok", true, "warnings", warnings));
    }

    private record Pending(UUID id, String email, String hash, boolean expired, UUID issuedBy, int epoch, boolean temporary) {}

    /** Waiting for a change: a temporary password, or (M10.3) a breach mark while the switch is on. */
    private static final String PENDING = "(must_change_password OR (password_breached_at IS NOT NULL AND $2))";

    /** The account the change token stands for: active, still waiting for a change, same session epoch. Else 401. */
    private Pending pending(Auth.StepUp t) {
        Pending p = Sql.on(db, """
                SELECT email, password_hash, must_change_password AND COALESCE(temp_password_expires_at <= now(), TRUE), temp_password_issued_by,
                       session_epoch, must_change_password
                  FROM staff WHERE id = $1 AND active""" + " AND " + PENDING, t.staff(), hygiene.on())
                .query((rs, n) -> new Pending(t.staff(), rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getObject(4, UUID.class), rs.getInt(5),
                        rs.getBoolean(6)))
                .optional().orElseThrow(ApiError::unauthorized);
        if (p.epoch() != t.epoch()) throw ApiError.unauthorized();
        return p;
    }

    /** The switch's self-test: the developer issued a temporary password and that account set its own (audit row). */
    static boolean selfTested(JdbcClient db, UUID developer) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM audit_log WHERE action = $1 AND data->>'issued_by' = $2)", CHANGED, developer.toString())
                .query(Boolean.class).single();
    }
}
