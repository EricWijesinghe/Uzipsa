package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Ip;
import malkkeum.api.security.Lockout;
import malkkeum.api.security.Owner;
import malkkeum.api.security.PasswordHygiene;
import malkkeum.api.security.Passwords;
import malkkeum.api.security.Rank;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Owner account: claim and transfer of the owner role, alert number, password, sign out everywhere, and the one-time
 * password reset with a server-issued code. Owner-only routes need a password step-up. rust: routes/owner.rs.
 */
@RestController
public class OwnerRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(OwnerRoutes.class);
    static final int MAX_PASSWORD_BYTES = 256;
    static final int MAX_CODE_BYTES = 64;
    static final int MAX_EMAIL_BYTES = 320;

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Owner owner;
    private final Lockout lockout;
    private final Sms sms;
    private final PasswordHygiene hygiene;

    public OwnerRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Owner owner, Lockout lockout, Sms sms, PasswordHygiene hygiene) {
        this.db = db;
        this.hygiene = hygiene;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.owner = owner;
        this.lockout = lockout;
        this.sms = sms;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record TransferInput(@Req String to, @Req String confirm) {
        /** serde's Uuid: any form the uuid crate parses; anything else fails the body while it binds (422). */
        TransferInput {
            if (to != null && Auth.parseUuid(to).isEmpty()) throw new IllegalArgumentException("invalid uuid");
        }

        UUID id() { return Auth.parseUuid(to).orElseThrow(Body::invalid); }
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record PhoneInput(@Req String phone) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record PasswordInput(@Req String currentPassword, @Req String newPassword) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record ResetInput(@Req String email, @Req String code, @Req String newPassword) {}

    static <T> T body(HttpServletRequest req, Class<T> type) {
        Body.Parsed p = Body.struct(req, type);
        T v = Body.bind(p.node(), type);
        p.end();
        return v;
    }

    /** Owner-facing status for the 내 계정 screen. Never includes a full phone number or any code. */
    @GetMapping("/v1/admin/me/account")
    public ResponseEntity<byte[]> account(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Object[] row = Sql.on(db, """
                SELECT is_owner, alert_phone, EXISTS (SELECT 1 FROM staff WHERE is_owner), role
                         FROM staff WHERE id = $1 AND active""", a.id())
                .query((rs, n) -> new Object[] {rs.getBoolean(1), rs.getString(2), rs.getBoolean(3), Rank.ofStaffRow(rs.getBoolean(1), rs.getString(4))})
                .optional().orElseThrow(ApiError::unauthorized);
        long sessions = Sql.on(db, "SELECT count(DISTINCT family_id) FROM refresh_tokens WHERE subject = $1 AND revoked_at IS NULL AND expires_at > now()", a.id())
                .query(Long.class).single();
        return Http.json(200, Json.obj("id", a.id().toString(), "is_owner", row[0], "owner_exists", row[2], "rank", ((Rank) row[3]).name().toLowerCase(Locale.ROOT),
                "alert_phone_masked", row[1] == null ? null : Owner.maskPhone((String) row[1]), "active_sessions", sessions));
    }

    /**
     * Claiming the developer role is closed for good (409 developer_guard_on): nobody makes themselves or anyone else
     * the developer through the API. Setup makes the first admin the developer, the developer hands the role on by
     * transfer, and a lost account is recovered on the server shell ({@code sudo dahae owner-reset}).
     */
    @PostMapping("/v1/admin/owner/claim")
    public ResponseEntity<byte[]> claim(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        // The same refusals as before (a live admin, the claimant's own step-up), then the permanent answer.
        if (Auth.liveStaffRole(db, a.id()) != Auth.Role.STAFF_ADMIN) throw ApiError.forbidden();
        StepUp.checkOwnerStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        throw ApiError.conflict("developer_guard_on");
    }

    /**
     * Hands the developer role to another active admin, as one transaction: the developer's step-up and the new
     * developer's email typed out as the confirmation ({@code confirm}).
     */
    @PostMapping("/v1/admin/owner/transfer")
    public ResponseEntity<byte[]> transfer(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        TransferInput in = body(req, TransferInput.class);
        UUID to = in.id();
        if (to.equals(a.id())) throw ApiError.badRequest("owner_transfer_self");
        guard.developer(req, a);
        Owner.requireOwnerSms(db, a.id());
        String email = Sql.on(db, "SELECT email FROM staff WHERE id = $1 AND role = 'admin' AND active AND NOT is_owner", to)
                .query(String.class).optional().orElseThrow(() -> ApiError.badRequest("owner_target_invalid"));
        if (!RustStr.toLowercase(RustStr.trim(in.confirm())).equals(RustStr.toLowercase(email))) throw ApiError.badRequest("owner_confirm_mismatch");
        tx.executeWithoutResult(s -> {
            int released = Sql.on(db, "UPDATE staff SET is_owner = FALSE WHERE id = $1 AND is_owner", a.id()).update();
            int moved = Sql.on(db, "UPDATE staff SET is_owner = TRUE WHERE id = $1 AND role = 'admin' AND active", to).update();
            // Throwing rolls back the release as well.
            if (released != 1 || moved != 1) throw ApiError.badRequest("owner_target_invalid");
        });
        Ops.audit(db, "staff", a.id(), "owner.transferred", to.toString(), Map.of());
        owner.notify(a.id(), "owner.notice", "개발자 권한을 다른 관리자에게 넘겼어요");
        return Http.json(200, Json.obj("ok", true));
    }

    /**
     * Sets the SMS number for owner alerts. The number it replaces is told by SMS when possible. A dead phone must not
     * lock the owner out, so a failed notice is logged and audited, and the change still happens.
     */
    @PutMapping("/v1/admin/me/alert-phone")
    public ResponseEntity<byte[]> setAlertPhone(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        PhoneInput in = body(req, PhoneInput.class);
        String phone = AuthRoutes.phone(in.phone());
        Optional<String> old = Sql.on(db, "SELECT alert_phone FROM staff WHERE id = $1", a.id()).query((rs, n) -> Optional.ofNullable(rs.getString(1)))
                .optional().flatMap(x -> x);
        boolean oldNotified = old.map(o -> notifyOldNumber(o, phone)).orElse(false);
        Sql.on(db, "UPDATE staff SET alert_phone = $2 WHERE id = $1", a.id(), phone).update();
        Ops.audit(db, "staff", a.id(), "owner.alert_phone_changed", a.id().toString(), Json.obj("had_previous", old.isPresent(), "old_notified", oldNotified));
        return Http.json(200, Json.obj("ok", true, "alert_phone_masked", Owner.maskPhone(phone)));
    }

    /** Best-effort SMS to the number being replaced. False when it could not be sent (logged, never fatal). */
    private boolean notifyOldNumber(String old, String newPhone) {
        String text = "[" + Brand.shortBrand(db) + "] 소유자 알림 번호가 " + Owner.maskPhone(newPhone) + "(으)로 바뀌었어요. 본인이 아니라면 바로 알려 주세요.";
        try {
            sms.send(old, text);
            return true;
        } catch (Sms.SmsError e) {
            LOG.warn("owner alert phone: the previous number could not be notified");
            return false;
        }
    }

    /**
     * Changes the owner's password. The current password is the re-entry, so no step-up token is needed. Every session
     * ends, including this one. A wrong current password counts against the owner lockout.
     */
    @PostMapping("/v1/admin/me/password")
    public ResponseEntity<byte[]> changePassword(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        PasswordInput in = body(req, PasswordInput.class);
        if (Codec.utf8(in.currentPassword()).length > MAX_PASSWORD_BYTES) throw ApiError.badRequest("wrong_password");
        Passwords.checkPasswordPolicy(in.newPassword()).ifPresent(code -> { throw ApiError.badRequest(code); });
        Ip ip = guard.ip(req);
        List<Lockout.Key> keys = Lockout.keys("owner", ip, a.id().toString());
        lockout.delay(keys);
        lockout.check(keys);
        String hash = Sql.on(db, "SELECT password_hash FROM staff WHERE id = $1", a.id()).query(String.class).single();
        if (!Passwords.verifyPasswordBlocking(in.currentPassword(), hash)) {
            owner.recordFailure(a.id(), ip);
            throw ApiError.badRequest("wrong_password");
        }
        lockout.success(keys);
        List<String> warnings = hygiene.checkNew(Optional.of(a.id()), in.newPassword());
        String newHash = Passwords.hashPasswordBlocking(in.newPassword());
        tx.executeWithoutResult(s -> {
            PasswordHygiene.replacingTx(db, a.id());
            Sql.on(db, """
                    UPDATE staff SET password_hash = $2, must_change_password = FALSE, temp_password_expires_at = NULL,
                                     temp_password_issued_by = NULL, password_changed_at = now() WHERE id = $1""", a.id(), newHash).update();
            Owner.endSessionsTx(db, a.id());
        });
        Ops.audit(db, "staff", a.id(), "owner.password_changed", a.id().toString(), Map.of());
        owner.notify(a.id(), "owner.notice", "사장님 비밀번호가 바뀌었어요");
        return Http.json(200, warnings.isEmpty() ? Json.obj("ok", true) : Json.obj("ok", true, "warnings", warnings));
    }

    /** Ends every session of the owner, this one included. */
    @PostMapping("/v1/admin/me/sign-out-all")
    public ResponseEntity<byte[]> signOutAll(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        tx.executeWithoutResult(s -> Owner.endSessionsTx(db, a.id()));
        Ops.audit(db, "staff", a.id(), "owner.sessions_ended", a.id().toString(), Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    /**
     * Forgotten owner password: the owner proves access to the server with a one-time code from {@code api owner-reset}
     * and sets a new password. The lockout clears and every session ends. A wrong email, wrong code or expired code all
     * give the same answer and count against the lockout.
     */
    @PostMapping("/v1/auth/staff/owner-reset")
    public ResponseEntity<byte[]> resetWithCode(HttpServletRequest req) {
        ResetInput in = body(req, ResetInput.class);
        if (Codec.utf8(in.code()).length > MAX_CODE_BYTES || Codec.utf8(in.email()).length > MAX_EMAIL_BYTES) throw ApiError.badRequest("reset_code_invalid");
        Passwords.checkPasswordPolicy(in.newPassword()).ifPresent(code -> { throw ApiError.badRequest(code); });
        List<Lockout.Key> keys = Lockout.keys("owner_reset", guard.ip(req), in.email());
        lockout.delay(keys);
        lockout.check(keys);
        Optional<UUID> ownerId = Sql.on(db, "SELECT id FROM staff WHERE lower(email) = lower($1) AND active AND is_owner", RustStr.trim(in.email()))
                .query(UUID.class).list().stream().findFirst();
        // No SMS route needed: the code from the server shell already proves server access (and a 409 would name the email).
        boolean done = ownerId.isPresent() && resetPassword(ownerId.get(), in.code(), in.newPassword());
        if (!done) {
            lockout.failure(keys);
            throw ApiError.badRequest("reset_code_invalid");
        }
        lockout.success(keys);
        return Http.json(200, Json.obj("ok", true));
    }

    /**
     * Burns the reset code, sets the new password, clears the account lock and the sign-in lockout and ends every session,
     * in one transaction.
     * False when the code is not valid. The code is checked before the slow hash, so a wrong code answers as fast as an
     * unknown email.
     */
    private boolean resetPassword(UUID staff, String code, String newPassword) {
        String codeHash = Owner.codeHash(code);
        boolean live = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM owner_reset_codes WHERE staff_id = $1 AND code_hash = $2 AND used_at IS NULL AND expires_at > now())",
                staff, codeHash).query(Boolean.class).single();
        if (!live) return false;
        String newHash = Passwords.hashPasswordBlocking(newPassword);
        Boolean ok = tx.execute(s -> {
            // The used_at guard still burns the code once: a racing second reset finds no row.
            int used = Sql.on(db, "UPDATE owner_reset_codes SET used_at = now() WHERE staff_id = $1 AND code_hash = $2 AND used_at IS NULL AND expires_at > now()",
                    staff, codeHash).update();
            if (used != 1) {
                s.setRollbackOnly();
                return false;
            }
            PasswordHygiene.replacingTx(db, staff);
            Sql.on(db, "UPDATE staff SET password_hash = $2, failed_logins = 0, locked_until = NULL, "
                    + "must_change_password = FALSE, temp_password_expires_at = NULL, temp_password_issued_by = NULL, password_changed_at = now() WHERE id = $1", staff, newHash).update();
            // The sign-in lockout too (Lockout.keys("staff", ip, email)), or the owner still gets 429 with the new password.
            Sql.on(db, """
                    DELETE FROM auth_lockouts USING staff WHERE staff.id = $1
                         AND (key = 'staff:' || lower(staff.email) OR (starts_with(key, 'staff-ip:') AND substr(key, strpos(key, '|') + 1) = lower(staff.email)))""",
                    staff).update();
            // The code proves access to the server, so it also clears a lost authenticator or passkey (M1.2).
            StaffMfa.clearTx(db, staff);
            Owner.endSessionsTx(db, staff);
            return true;
        });
        if (!Boolean.TRUE.equals(ok)) return false;
        Ops.audit(db, "staff", staff, "owner.password_reset", staff.toString(), Map.of());
        owner.notify(staff, "owner.notice", "사장님 비밀번호가 서버 코드로 다시 설정됐어요");
        return true;
    }
}
