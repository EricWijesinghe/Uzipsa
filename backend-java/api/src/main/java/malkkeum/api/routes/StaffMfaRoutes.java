package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Lockout;
import malkkeum.api.security.Owner;
import malkkeum.api.security.PasswordHygiene;
import malkkeum.api.security.Rank;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Staff sign-in factors (M1.2). {@code /v1/auth/staff/login/*} finishes a password sign-in that answered
 * {@code mfa_required} (a factor, or a TOTP set-up when {@code feature.staff_mfa} makes one mandatory);
 * {@code /v1/admin/me/mfa*} lets every staff member manage their own factors (passkeys: developer and admins), each change
 * behind a step-up; only the developer resets someone's factors. Java only: the Rust reference has no second factor.
 */
@RestController
public class StaffMfaRoutes {
    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Lockout lockout;
    private final PasswordHygiene hygiene;
    private final Sms sms;

    public StaffMfaRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Lockout lockout, PasswordHygiene hygiene, Sms sms) {
        this.db = db;
        this.hygiene = hygiene;
        this.sms = sms;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.lockout = lockout;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record MfaToken(@Req String mfaToken) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record LoginVerify(@Req String mfaToken, String code, String recoveryCode, StaffMfa.PasskeyProof passkey) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record LoginEnrol(@Req String mfaToken, @Req String code) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record Code(@Req String code) {}

    private record Pending(UUID id, String role, UUID jti) {}

    /** The sign-in the token stands for: active staff, same session epoch, not yet finished. Anything else is 401. */
    private Pending pending(String token) {
        Auth.StepUp s;
        try {
            s = Auth.verifyMfa(Auth.jwtKeys(cfg), token);
        } catch (ApiError e) {
            throw ApiError.unauthorized();
        }
        Object[] row = Sql.on(db, "SELECT role, session_epoch FROM staff WHERE id = $1 AND active", s.staff())
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getInt(2)}).optional().orElseThrow(ApiError::unauthorized);
        if ((Integer) row[1] != s.epoch()) throw ApiError.unauthorized();
        if (Sql.on(db, "SELECT 1 FROM stepup_burned WHERE jti = $1", s.jti()).query(Integer.class).optional().isPresent()) throw ApiError.unauthorized();
        return new Pending(s.staff(), (String) row[0], s.jti());
    }

    /**
     * M10.3: the account's password was found in a breach. The factor is proven, so instead of a session the sign-in
     * answers a change token (StaffAccessRoutes.change); the sign-in token is spent all the same.
     */
    private ResponseEntity<byte[]> breachedChange(Pending p) {
        burn(p);
        Ops.audit(db, "staff", p.id(), "staff.login_mfa", "staff", Json.obj("password_change_required", true));
        return Http.json(200, AuthRoutes.changeRequired(db, cfg, p.id(), "breached"));
    }

    private void burn(Pending p) {
        int burned = Sql.on(db, "INSERT INTO stepup_burned (jti, expires_at) VALUES ($1, now() + make_interval(mins => $2)) ON CONFLICT (jti) DO NOTHING",
                p.jti(), (int) Auth.STEPUP_TTL_MIN + 1).update();
        if (burned != 1) throw ApiError.unauthorized();
    }

    /** Spends the sign-in token and answers the session (the console web gets the refresh token as a cookie). */
    private ResponseEntity<byte[]> finish(HttpServletRequest req, Pending p, Map<String, Object> extra) {
        burn(p);
        Ops.audit(db, "staff", p.id(), "staff.login_mfa", "staff", Map.of());
        Map<String, Object> out = new HashMap<>(AuthRoutes.issueTokens(db, cfg, p.id(), "admin".equals(p.role()) ? Auth.Role.STAFF_ADMIN : Auth.Role.STAFF_CONSULTANT, false, null));
        out.putAll(extra);
        return AuthRoutes.tokenResponse(req, out);
    }

    private List<Lockout.Key> keys(HttpServletRequest req, UUID id) {
        List<Lockout.Key> keys = Lockout.keys("mfa", guard.ip(req), id.toString());
        lockout.delay(keys);
        lockout.check(keys);
        return keys;
    }

    /** A wrong factor counts against the mfa lockout and the account's sign-in failures. */
    private void failed(List<Lockout.Key> keys, UUID id, String action) {
        if (lockout.failure(keys)) Ops.authAbuse(db, "staff_lockout");
        AuthRoutes.recordStaffFailure(db, id, action);
    }

    // ------------------------------------------------------------------ finishing a sign-in

    @PostMapping("/v1/auth/staff/login/passkey-options")
    public ResponseEntity<byte[]> loginPasskeyOptions(HttpServletRequest req) {
        Pending p = pending(AuthRoutes.body(req, MfaToken.class).mfaToken());
        return Http.json(200, StaffMfa.requestOptions(db, StaffMfa.origin(req, cfg), p.id(), "login"));
    }

    @PostMapping("/v1/auth/staff/login/verify")
    public ResponseEntity<byte[]> loginVerify(HttpServletRequest req) {
        LoginVerify in = AuthRoutes.body(req, LoginVerify.class);
        Pending p = pending(in.mfaToken());
        // No factor (a set-up is due): leftover recovery codes must not stand in for one.
        StaffMfa.Factors held = StaffMfa.factors(db, req, cfg, p.id());
        if (!held.any()) throw ApiError.conflict("mfa_enrol_required");
        // M10.2: with a passkey minimum and a passkey on this host, the authenticator code no longer finishes a sign-in.
        if (in.code() != null && !SignInPolicy.totpAllowed(SignInPolicy.minimum(db, p.role()), held)) throw ApiError.unauthorized("passkey_required");
        List<Lockout.Key> keys = keys(req, p.id());
        if (!StaffMfa.check(db, cfg, req, p.id(), "login", in.code(), in.recoveryCode(), in.passkey())) {
            failed(keys, p.id(), "staff.mfa_failed");
            throw ApiError.unauthorized();
        }
        lockout.success(keys);
        if (in.recoveryCode() != null) Ops.audit(db, "staff", p.id(), "staff.recovery_code_used", "staff", Map.of());
        if (hygiene.mustChange(p.id())) return breachedChange(p);
        if (in.recoveryCode() == null) return finish(req, p, Map.of());
        // A recovery code means a lost factor: the session comes with a step-up for its own factor changes only.
        return finish(req, p, Json.obj("stepup_token", Auth.issueRecoveryStepup(cfg.jwtSecret(), p.id(), Auth.staffEpoch(db, p.id()).orElse(0)),
                "valid_minutes", Auth.STEPUP_TTL_MIN, "recovered", true));
    }

    /** A mandatory set-up at sign-in: only while the switch requires a factor and the account has none. */
    private Pending enrolling(String token) {
        Pending p = pending(token);
        if (StaffMfa.factors(db, p.id()).any() || !StaffMfa.required(db, p.role())) throw ApiError.conflict("mfa_enrol_not_needed");
        return p;
    }

    @PostMapping("/v1/auth/staff/login/totp-setup")
    public ResponseEntity<byte[]> loginTotpSetup(HttpServletRequest req) {
        Pending p = enrolling(AuthRoutes.body(req, MfaToken.class).mfaToken());
        return Http.json(200, StaffMfa.startTotp(db, cfg, p.id(), StaffMfa.origin(req, cfg).rpId()));
    }

    @PostMapping("/v1/auth/staff/login/totp-enrol")
    public ResponseEntity<byte[]> loginTotpEnrol(HttpServletRequest req) {
        LoginEnrol in = AuthRoutes.body(req, LoginEnrol.class);
        Pending p = enrolling(in.mfaToken());
        List<Lockout.Key> keys = keys(req, p.id());
        if (!StaffMfa.checkTotp(db, cfg, p.id(), in.code(), true)) {
            failed(keys, p.id(), "staff.mfa_failed");
            throw ApiError.badRequest("totp_invalid");
        }
        lockout.success(keys);
        List<String> codes = tx.execute(s -> StaffMfa.enableTotp(db, p.id()));
        Ops.audit(db, "staff", p.id(), "staff.totp_enabled", "staff", Map.of());
        return finish(req, p, Json.obj("recovery_codes", codes));
    }

    // ------------------------------------------------------------------ own factors

    @GetMapping("/v1/admin/me/mfa")
    public ResponseEntity<byte[]> status(HttpServletRequest req) {
        Auth.Caller a = guard.staff(req);
        StaffMfa.Factors f = StaffMfa.factors(db, req, cfg, a.id());
        String role = StaffMfa.role(db, a.id());
        return Http.json(200, Json.obj("totp", f.totp(), "passkeys", StaffMfa.passkeys(db, a.id()), "recovery_codes_left", f.recoveryLeft(),
                "methods", f.methods(), "required", StaffMfa.required(db, role), "passkeys_allowed", "admin".equals(role),
                "enforced", Features.on(db, Features.STAFF_MFA)));
    }

    /**
     * Own-factor changes need a step-up (any staff role): a stolen session cannot add a factor and lock the owner out.
     * {@code recovering}: the step-up came from a recovery-code sign-in.
     */
    private record Stepped(Auth.Caller a, boolean recovering) {}

    private Stepped stepped(HttpServletRequest req) {
        Auth.Caller a = guard.staff(req);
        return new Stepped(a, StepUp.requireOwnStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER)));
    }

    @PostMapping("/v1/admin/me/mfa/totp/setup")
    public ResponseEntity<byte[]> totpSetup(HttpServletRequest req) {
        Auth.Caller a = stepped(req).a();
        return Http.json(200, StaffMfa.startTotp(db, cfg, a.id(), StaffMfa.origin(req, cfg).rpId()));
    }

    @PostMapping("/v1/admin/me/mfa/totp/enable")
    public ResponseEntity<byte[]> totpEnable(HttpServletRequest req) {
        Auth.Caller a = guard.staff(req);
        Code in = StaffRoutes.strict(req, Code.class);
        List<Lockout.Key> keys = keys(req, a.id());
        if (!StaffMfa.checkTotp(db, cfg, a.id(), in.code(), true)) {
            failed(keys, a.id(), "staff.mfa_failed");
            throw ApiError.badRequest("totp_invalid");
        }
        lockout.success(keys);
        List<String> codes = tx.execute(s -> StaffMfa.enableTotp(db, a.id()));
        Ops.audit(db, "staff", a.id(), "staff.totp_enabled", "staff", Map.of());
        return Http.json(200, Json.obj("recovery_codes", codes));
    }

    @DeleteMapping("/v1/admin/me/mfa/totp")
    public ResponseEntity<byte[]> totpDisable(HttpServletRequest req) {
        Stepped st = stepped(req);
        Auth.Caller a = st.a();
        tx.executeWithoutResult(s -> {
            StaffMfa.lockTx(db, a.id());
            StaffMfa.disableTotp(db, a.id());
            StaffMfa.afterRemoval(db, req, cfg, a.id(), st.recovering());
        });
        Ops.audit(db, "staff", a.id(), "staff.totp_disabled", "staff", Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    @PostMapping("/v1/admin/me/mfa/recovery-codes")
    public ResponseEntity<byte[]> recoveryCodes(HttpServletRequest req) {
        Auth.Caller a = stepped(req).a();
        if (!StaffMfa.factors(db, a.id()).any()) throw ApiError.conflict("mfa_not_enrolled");
        List<String> codes = tx.execute(s -> StaffMfa.newRecoveryCodes(db, a.id()));
        Ops.audit(db, "staff", a.id(), "staff.recovery_codes_renewed", "staff", Map.of());
        return Http.json(200, Json.obj("recovery_codes", codes));
    }

    @PostMapping("/v1/admin/me/mfa/passkeys/options")
    public ResponseEntity<byte[]> passkeyOptions(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        StepUp.requireOwnStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        return Http.json(200, StaffMfa.creationOptions(db, StaffMfa.origin(req, cfg), a.id()));
    }

    /** The challenge came from the stepped-up options call, so saving needs no second step-up. */
    @PostMapping("/v1/admin/me/mfa/passkeys")
    public ResponseEntity<byte[]> passkeyAdd(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        StaffMfa.PasskeyRegistration in = StaffRoutes.strict(req, StaffMfa.PasskeyRegistration.class);
        Map<String, Object> added = tx.execute(s -> {
            Map<String, Object> pk = new HashMap<>(StaffMfa.register(db, StaffMfa.nativeOrigin(db, req, cfg), a.id(), in));
            pk.put("recovery_codes", StaffMfa.codesIfNone(db, a.id()));
            return pk;
        });
        Ops.audit(db, "staff", a.id(), "staff.passkey_added", (String) added.get("id"), Map.of());
        return Http.json(200, added);
    }

    @DeleteMapping("/v1/admin/me/mfa/passkeys/{id}")
    public ResponseEntity<byte[]> passkeyRemove(HttpServletRequest req, @PathVariable("id") String idText) {
        Stepped st = stepped(req);
        Auth.Caller a = st.a();
        UUID id = AuthRoutes.pathUuid(idText);
        tx.executeWithoutResult(s -> {
            StaffMfa.lockTx(db, a.id());
            if (Sql.on(db, "DELETE FROM staff_passkeys WHERE id = $1 AND staff_id = $2", id, a.id()).update() == 0) throw ApiError.notFound();
            StaffMfa.afterRemoval(db, req, cfg, a.id(), st.recovering());
        });
        Ops.audit(db, "staff", a.id(), "staff.passkey_removed", id.toString(), Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ developer reset

    /**
     * A staff member lost every factor: the developer clears them; with {@code feature.account_control} on, an admin
     * clears a consultant's too, after a recent step-up (M10.1). An admin never strips another admin's factor or their
     * own. Every session of that account ends; the account sets a factor up again at its next sign-in.
     */
    @PostMapping("/v1/admin/staff/{id}/mfa/reset")
    public ResponseEntity<byte[]> reset(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        boolean consultant = Rank.ofStaff(db, id).equals(Optional.of(Rank.STAFF));
        boolean byAdmin = consultant && !a.id().equals(id) && Features.on(db, Features.ACCOUNT_CONTROL);
        if (byAdmin) StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        else guard.developer(req, a);
        guard.outranksStaff(a, id);
        String[] phone = tx.execute(s -> {
            List<String[]> row = Sql.on(db, "SELECT phone FROM staff WHERE id = $1 FOR UPDATE", id).query((rs, n) -> new String[] {rs.getString(1)}).list();
            if (row.isEmpty()) return null;
            StaffMfa.clearTx(db, id);
            Owner.endSessionsTx(db, id);
            Ops.audit(db, "staff", a.id(), "staff.mfa_reset", id.toString(), Map.of());
            return row.get(0);
        });
        if (phone == null) throw ApiError.notFound();
        // An admin's reset is new power over a consultant: the holder is told, as with a temporary password.
        if (byAdmin) StaffAccessRoutes.notice(db, sms, id, phone[0], "staff.mfa_reset_notice", "관리자가 2단계 인증을 초기화했어요");
        return Http.json(200, Json.obj("ok", true));
    }
}
