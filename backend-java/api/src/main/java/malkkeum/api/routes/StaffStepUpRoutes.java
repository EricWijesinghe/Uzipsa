package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Lockout;
import malkkeum.api.security.Passwords;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * {@code POST /v1/auth/staff/step-up}: the signed-in staff member proves the password again and gets a short-lived
 * token for sensitive actions. Wrong passwords count against the same lockout as sign-in. rust: routes/staff_stepup.rs.
 */
@RestController
public class StaffStepUpRoutes {
    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Lockout lockout;

    public StaffStepUpRoutes(JdbcClient db, Config cfg, Guard guard, Lockout lockout) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.lockout = lockout;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record StepUpInput(@Req String password) {}

    /** Any proof: the password (no factor on the account), or a TOTP code or passkey assertion (M1.2). */
    @JsonNaming(SnakeCaseStrategy.class)
    record StepUpAny(String password, String code, String recoveryCode, StaffMfa.PasskeyProof passkey) {}

    private record Row(String email, String hash, boolean locked, int epoch) {}

    @PostMapping("/v1/auth/staff/step-up")
    public ResponseEntity<byte[]> stepUp(HttpServletRequest req) {
        Auth.Caller st = guard.staff(req);
        if (StaffMfa.factors(db, st.id()).any()) {
            Body.Parsed any = Body.struct(req, StepUpAny.class);
            StepUpAny proof = Body.bind(any.node(), StepUpAny.class);
            any.end();
            return withFactor(req, st.id(), proof);
        }
        // No factor: exactly the password route as before (same body errors).
        Body.Parsed p = Body.struct(req, StepUpInput.class);
        StepUpInput in = Body.bind(p.node(), StepUpInput.class);
        p.end();
        UUID id = st.id();
        Row row = Sql.on(db, "SELECT email, password_hash, COALESCE(locked_until > now(), FALSE), session_epoch FROM staff WHERE id = $1 AND active", id)
                .query((rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getInt(4))).optional()
                .orElseThrow(ApiError::unauthorized);
        List<Lockout.Key> keys = Lockout.keys("staff", guard.ip(req), row.email());
        lockout.delay(keys);
        lockout.check(keys);
        if (row.locked()) throw ApiError.rateLimited();
        boolean ok = Codec.utf8(in.password()).length <= Passwords.MAX_PASSWORD_BYTES && Passwords.verifyPasswordBlocking(in.password(), row.hash());
        if (!ok) {
            if (lockout.failure(keys)) Ops.authAbuse(db, "staff_lockout");
            AuthRoutes.recordStaffFailure(db, id, "staff.stepup_failed");
            // 400, not 401: a wrong password here must not read as an expired session.
            throw ApiError.badRequest("wrong_password");
        }
        AuthRoutes.clearStaffFailures(db, id);
        lockout.success(keys);
        Ops.audit(db, "staff", id, "staff.stepup", "staff", Map.of());
        return Http.json(200, Json.obj("stepup_token", Auth.issueStepup(cfg.jwtSecret(), id, row.epoch()), "valid_minutes", Auth.STEPUP_TTL_MIN));
    }

    /**
     * With a factor on the account the password alone no longer steps up (400 mfa_required): a TOTP code or a passkey
     * assertion does; recovery codes are for sign-in only. Wrong proofs share the mfa lockout and the account failures.
     */
    private ResponseEntity<byte[]> withFactor(HttpServletRequest req, UUID id, StepUpAny in) {
        if (in.password() != null && in.code() == null && in.passkey() == null) throw ApiError.badRequest("mfa_required");
        if (in.recoveryCode() != null || in.password() != null) throw ApiError.badRequest("mfa_proof_required");
        List<Lockout.Key> keys = Lockout.keys("mfa", guard.ip(req), id.toString());
        lockout.delay(keys);
        lockout.check(keys);
        if (Sql.on(db, "SELECT COALESCE(locked_until > now(), FALSE) FROM staff WHERE id = $1 AND active", id).query(Boolean.class).optional()
                .orElseThrow(ApiError::unauthorized)) throw ApiError.rateLimited();
        if (!StaffMfa.check(db, cfg, req, id, "stepup", in.code(), null, in.passkey())) {
            if (lockout.failure(keys)) Ops.authAbuse(db, "staff_lockout");
            AuthRoutes.recordStaffFailure(db, id, "staff.stepup_failed");
            throw ApiError.badRequest("wrong_code");
        }
        AuthRoutes.clearStaffFailures(db, id);
        lockout.success(keys);
        int epoch = Auth.staffEpoch(db, id).orElseThrow(ApiError::unauthorized);
        Ops.audit(db, "staff", id, "staff.stepup", "staff", Map.of("factor", in.code() != null ? "totp" : "passkey"));
        return Http.json(200, Json.obj("stepup_token", Auth.issueStepup(cfg.jwtSecret(), id, epoch), "valid_minutes", Auth.STEPUP_TTL_MIN));
    }

    /** {@code navigator.credentials.get} options for a passkey step-up (409 passkey_none without one on this host). */
    @PostMapping("/v1/auth/staff/step-up/passkey-options")
    public ResponseEntity<byte[]> passkeyOptions(HttpServletRequest req) {
        Auth.Caller st = guard.staff(req);
        return Http.json(200, StaffMfa.requestOptions(db, StaffMfa.origin(req, cfg), st.id(), "stepup"));
    }
}
