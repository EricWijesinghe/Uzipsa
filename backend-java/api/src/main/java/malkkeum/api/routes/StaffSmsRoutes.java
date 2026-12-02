package malkkeum.api.routes;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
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
import malkkeum.api.security.Owner;
import malkkeum.api.security.PasswordHygiene;
import malkkeum.api.security.Passwords;
import malkkeum.domain.Req;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Staff invites and password resets by one-time SMS code. A code is 6 digits, works once, lives 24 hours, and is
 * burned after too many wrong guesses. The admin can copy the code instead of sending it by SMS (invites only, once an
 * account is set). rust: routes/staff_sms.rs.
 */
@RestController
public class StaffSmsRoutes {
    static final long CODE_TTL_SECS = 24 * 60 * 60;
    static final int CODE_MAX_ATTEMPTS = 5;
    static final double CODE_RESEND_COOLDOWN_SECS = 60.0;
    static final long CODE_MAX_PER_DAY = 5;
    /** rust: contract.rs. */
    static final int MAX_EMAIL_BYTES = 254;
    static final int MAX_TEXT_CHARS = 200;

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Owner owner;
    private final Sms sms;
    private final PasswordHygiene hygiene;

    public StaffSmsRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Owner owner, Sms sms, PasswordHygiene hygiene) {
        this.db = db;
        this.hygiene = hygiene;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.owner = owner;
        this.sms = sms;
    }

    /** How the code reaches the staff member: an SMS, or shown once so the admin can copy it. */
    enum Channel {
        @JsonProperty("sms") SMS,
        @JsonProperty("copy") COPY;

        String text() { return this == SMS ? "sms" : "copy"; }
    }

    /** {@code #[serde(deny_unknown_fields)]}: an unknown field is 422 (Body.denyUnknown). */
    @JsonNaming(SnakeCaseStrategy.class)
    record InviteInput(@Req String email, @Req String name, @Req String phone, @Req String role, @Body.Default Channel channel) {
        Channel ch() { return channel == null ? Channel.SMS : channel; }
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ResetInput(@Body.Default Channel channel, @Body.Default String phone) {
        Channel ch() { return channel == null ? Channel.SMS : channel; }
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record RedeemInput(@Req String phone, @Req String code, @Req String password) {}

    /** Checks the invite fields and who may grant the role. Returns the stored role name. */
    static String validateInvite(InviteInput n, Auth.Role actor) {
        boolean tooLong = Codec.utf8(n.email()).length > MAX_EMAIL_BYTES || n.name().codePointCount(0, n.name().length()) > MAX_TEXT_CHARS;
        if (tooLong || !n.email().contains("@") || RustStr.trim(n.name()).isEmpty()) throw ApiError.badRequest("invalid_staff");
        String role = switch (n.role()) {
            case "admin" -> "admin";
            case "consultant" -> "consultant";
            default -> throw ApiError.badRequest("invalid_staff");
        };
        if (role.equals("admin") && actor == Auth.Role.STAFF_CONSULTANT) throw ApiError.forbidden();
        return role;
    }

    /** A duplicate-key failure on the staff row as a readable conflict. */
    static ApiError staffConflict(DuplicateKeyException e) {
        String constraint = e.getMostSpecificCause() instanceof org.postgresql.util.PSQLException pe && pe.getServerErrorMessage() != null
                ? pe.getServerErrorMessage().getConstraint() : null;
        return ApiError.conflict("staff_phone_unique".equals(constraint) ? "phone_taken" : "email_taken");
    }

    /**
     * Creates an inactive staff row with no usable password (an empty hash never verifies) and sends its first code.
     * The row and the code commit together; a failed SMS rolls the whole invite back.
     */
    @PostMapping("/v1/admin/staff/invite")
    public ResponseEntity<byte[]> invite(HttpServletRequest req) {
        Auth.Caller actor = guard.admin(req);
        Body.Parsed p = Body.struct(req, InviteInput.class);
        Body.denyUnknown(p, InviteInput.class);
        InviteInput n = Body.bind(p.node(), InviteInput.class);
        p.end();
        Auth.Role actorRole = Auth.liveStaffRole(db, actor.id());
        String role = validateInvite(n, actorRole);
        guard.mayGrant(actor, role);
        // An admin account carries the whole console, so only the developer, with a password step-up, can make one.
        if (role.equals("admin")) guard.developer(req, actor);
        String phone = AuthRoutes.phone(n.phone());
        Object[] done = tx.execute(s -> {
            UUID id;
            try {
                id = Sql.on(db, "INSERT INTO staff (email, name, role, phone, password_hash, active) VALUES ($1, $2, $3, $4, '', FALSE) RETURNING id",
                        RustStr.toLowercase(RustStr.trim(n.email())), RustStr.trim(n.name()), role, phone).query(UUID.class).single();
            } catch (DuplicateKeyException e) {
                throw staffConflict(e);
            }
            return new Object[] {id, issueAndDeliver(id, phone, "invite", n.ch())};
        });
        UUID id = (UUID) done[0];
        Ops.audit(db, "staff", actor.id(), "staff.invite", id.toString(), Json.obj("role", role, "channel", n.ch().text()));
        if (role.equals("admin")) owner.notify(actor.id(), "owner.notice", "새 관리자를 초대했어요");
        return Http.json(200, Json.obj("id", id.toString(), "expires_in", CODE_TTL_SECS, "code", done[1]));
    }

    private record Target(String phone, boolean pending) {}

    /**
     * Admin sends a reset code to an active staff member, or a fresh invite code to one who has not redeemed the first.
     * Revokes nothing until the code is redeemed.
     */
    @PostMapping("/v1/admin/staff/{id}/password-reset")
    public ResponseEntity<byte[]> issueReset(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller me = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        guard.outranksStaff(me, id);
        Body.Parsed p = Body.struct(req, ResetInput.class);
        ResetInput r = Body.bind(p.node(), ResetInput.class);
        p.end();
        // An admin's code (the owner's included) only through the owner gate: by copy, or to a phone the caller gives,
        // it would hand the caller a second admin identity that outlives their own removal.
        Optional<Boolean> adminRow = Sql.on(db, "SELECT is_owner OR role = 'admin' FROM staff WHERE id = $1", id).query(Boolean.class).optional();
        boolean isAdmin = adminRow.orElse(false);
        if (isAdmin) guard.developer(req, me);
        // An admin's code goes to that admin's own phone only, an invite resend included.
        if (isAdmin && r.ch() != Channel.SMS) throw ApiError.badRequest("sms_required");
        boolean[] pendingOut = new boolean[1];
        String shown = tx.execute(s -> {
            Target t = Sql.on(db, "SELECT phone, password_hash = '' FROM staff WHERE id = $1 AND (active OR password_hash = '') FOR UPDATE", id)
                    .query((rs, n) -> new Target(rs.getString(1), rs.getBoolean(2))).optional().orElseThrow(ApiError::notFound);
            // Copy shows the code to the admin, and an admin-given phone (no number on file) receives it: either one hands
            // the admin that account's password, so a set account resets by SMS to its own number only. An invite is
            // exempt: it is the first sign-in itself.
            boolean adminSeesCode = r.ch() == Channel.COPY || t.phone() == null;
            if (adminSeesCode && !t.pending()) throw ApiError.badRequest("sms_required");
            String phone = resolvePhone(id, t.phone(), r.phone());
            pendingOut[0] = t.pending();
            return issueAndDeliver(id, phone, t.pending() ? "invite" : "reset", r.ch());
        });
        boolean pending = pendingOut[0];
        Ops.audit(db, "staff", me.id(), pending ? "staff.invite_resent" : "staff.password_reset_issued", id.toString(), Json.obj("channel", r.ch().text()));
        if (isAdmin) owner.notify(me.id(), "owner.notice", "관리자 비밀번호 재설정 번호를 보냈어요");
        Map<String, Object> out = new TreeMap<>();
        out.put("expires_in", CODE_TTL_SECS);
        out.put("code", shown);
        return Http.json(200, out);
    }

    /** The phone on file, or the one the admin supplies when the staff member has none yet (then it is saved). */
    private String resolvePhone(UUID id, String stored, String given) {
        if (stored != null) return stored;
        if (given == null) throw ApiError.badRequest("no_phone");
        String phone = AuthRoutes.phone(given);
        try {
            Sql.on(db, "UPDATE staff SET phone = $2 WHERE id = $1", id, phone).update();
        } catch (DuplicateKeyException e) {
            throw staffConflict(e);
        }
        return phone;
    }

    /**
     * Refuses a resend inside the cooldown or past the daily cap, stores the new code (replacing older codes for the
     * purpose), and sends it; call inside the transaction. Returns the code only for the copy channel.
     */
    private String issueAndDeliver(UUID staff, String phone, String purpose, Channel channel) {
        Object[] c = Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM staff_sms_codes WHERE staff_id = $1 AND created_at > now() - make_interval(secs => $2)),
                                (SELECT count(*) FROM staff_sms_codes WHERE staff_id = $1 AND created_at > now() - interval '1 day')""",
                staff, CODE_RESEND_COOLDOWN_SECS).query((rs, n) -> new Object[] {rs.getBoolean(1), rs.getLong(2)}).single();
        if ((Boolean) c[0] || (Long) c[1] >= CODE_MAX_PER_DAY) throw ApiError.rateLimited();
        String code = Auth.otpCode();
        Sql.on(db, "DELETE FROM staff_sms_codes WHERE staff_id = $1 AND purpose = $2", staff, purpose).update();
        Sql.on(db, "INSERT INTO staff_sms_codes (staff_id, purpose, code_hash, expires_at) VALUES ($1, $2, $3, $4)", staff, purpose,
                codeHash(phone, code), OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(CODE_TTL_SECS)).update();
        String text = smsText(Brand.shortBrand(db), purpose.equals("invite"), channel, code);
        try {
            sms.send(phone, text);
        } catch (Sms.SmsError e) {
            throw ApiError.unavailable("sms");
        }
        return channel == Channel.COPY ? code : null;
    }

    /** What the staff member receives. A copy-channel code is never texted; they get a notice instead. */
    static String smsText(String brand, boolean invite, Channel channel, String code) {
        if (invite && channel == Channel.SMS) return "[" + brand + "] 직원 초대 인증번호는 " + code + "예요. 24시간 안에 입력해 주세요.";
        if (!invite && channel == Channel.SMS) return "[" + brand + "] 비밀번호 재설정 인증번호는 " + code + "예요. 24시간 안에 입력해 주세요.";
        if (invite) return "[" + brand + "] 직원 초대 절차가 시작됐어요. 본인이 아니면 관리자에게 알려 주세요.";
        return "[" + brand + "] 관리자가 회원님의 비밀번호 재설정을 요청했어요. 본인이 아니면 관리자에게 알려 주세요.";
    }

    /** Keyed on the phone so a code cannot be checked for a different number. */
    String codeHash(String phone, String code) { return Auth.otpHash(cfg.jwtSecret(), "staff:" + phone, RustStr.trim(code)); }

    private record Attempt(UUID id, UUID staff, String purpose) {}

    /**
     * Sets the password, burns the code, activates an invited account, clears lockout and signs the staff member out
     * everywhere. Every wrong guess counts, and a code is burned after CODE_MAX_ATTEMPTS.
     */
    @PostMapping("/v1/auth/staff/code/redeem")
    public ResponseEntity<byte[]> redeem(HttpServletRequest req) {
        Body.Parsed p = Body.struct(req, RedeemInput.class);
        RedeemInput r = Body.bind(p.node(), RedeemInput.class);
        p.end();
        Passwords.checkPasswordPolicy(r.password()).ifPresent(code -> { throw ApiError.badRequest(code); });
        List<String> warnings = hygiene.checkNew(Optional.empty(), r.password());
        Attempt a = consumeAttempt(r.phone(), r.code());
        boolean invite = a.purpose().equals("invite");
        // Only now is the account known (the code proved it); a repeat costs this guess, as a wrong code would.
        if (!invite) hygiene.refuseReused(a.staff(), r.password());
        String hash = Passwords.hashPassword(r.password());
        tx.executeWithoutResult(s -> {
            PasswordHygiene.replacingTx(db, a.staff());
            int burned = Sql.on(db, "DELETE FROM staff_sms_codes WHERE id = $1", a.id()).update();
            // A reset cannot revive a deactivated account; an invite activates it.
            Optional<UUID> updated = Sql.on(db, """
                    UPDATE staff SET password_hash = $2, failed_logins = 0, locked_until = NULL, active = (active OR $3),
                                     must_change_password = FALSE, temp_password_expires_at = NULL, temp_password_issued_by = NULL, password_changed_at = now()
                             WHERE id = $1 AND (active OR $3) RETURNING id""", a.staff(), hash, invite).query(UUID.class).optional();
            if (burned == 0 || updated.isEmpty()) throw ApiError.badRequest("code_invalid");
            // Access tokens and sockets end too: a reset after a compromise must cut the attacker off.
            Owner.endSessionsTx(db, a.staff());
        });
        Ops.audit(db, "staff", a.staff(), "staff.code_redeemed", a.staff().toString(), Json.obj("purpose", a.purpose()));
        return Http.json(200, warnings.isEmpty() ? Json.obj("ok", true) : Json.obj("ok", true, "warnings", warnings));
    }

    /** Counts one guess against the newest live code for the phone (atomically, before comparing), then checks it. */
    private Attempt consumeAttempt(String rawPhone, String code) {
        String phone = Auth.normalizePhone(rawPhone).orElseThrow(() -> ApiError.badRequest("code_invalid"));
        Object[] row = Sql.on(db, """
                UPDATE staff_sms_codes SET attempts = attempts + 1
                         WHERE id = (SELECT c.id FROM staff_sms_codes c JOIN staff st ON st.id = c.staff_id
                                     WHERE st.phone = $1 AND c.expires_at > now() ORDER BY c.created_at DESC LIMIT 1)
                           AND attempts < $2
                         RETURNING id, staff_id, purpose, code_hash""", phone, CODE_MAX_ATTEMPTS)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4)})
                .optional().orElseThrow(() -> ApiError.badRequest("code_invalid"));
        if (!Codec.ctEq(Codec.utf8(codeHash(phone, code)), Codec.utf8((String) row[3]))) throw ApiError.badRequest("code_invalid");
        return new Attempt((UUID) row[0], (UUID) row[1], (String) row[2]);
    }
}
