package malkkeum.api.security;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owner (소유자) gates. The owner is the one staff admin who changes accounts, staff roles and host settings. Every
 * owner-only request carries a password step-up token ({@code X-Step-Up}). The owner flag is read live, never from the
 * token, and is checked before the step-up so a non-owner is never asked for a password. rust: owner.rs.
 */
@Component
public class Owner {
    private static final Logger LOG = LoggerFactory.getLogger(Owner.class);
    /** One-time reset codes live one hour ({@code api owner-reset}). */
    public static final int RESET_CODE_TTL_MIN = 60;
    private static final int CODE_BYTES = 10;
    private static final int GROUP = 4;
    private static final int MIN_MASK_BYTES = 10;
    private static final int MASK_TAIL = 4;
    private static final int MASK_HEAD = 3;

    private final JdbcClient db;
    private final Config cfg;
    private final Lockout lockout;
    private final Sms sms;

    public Owner(JdbcClient db, Config cfg, Lockout lockout, Sms sms) {
        this.db = db;
        this.cfg = cfg;
        this.lockout = lockout;
        this.sms = sms;
    }

    /** Live owner flag of an active staff row. */
    public boolean isOwner(UUID staff) { return isOwner(db, staff); }

    public static boolean isOwner(JdbcClient db, UUID staff) {
        return Sql.on(db, "SELECT is_owner FROM staff WHERE id = $1 AND active", staff).query(Boolean.class).optional().orElse(false);
    }

    /** Owner gate: admin role and live owner flag (403) first, then the caller's step-up token (403 stepup_required). */
    public void requireOwner(Auth.Caller caller, String stepUpHeader) {
        if (caller.role() != Auth.Role.STAFF_ADMIN || !isOwner(caller.id())) throw ApiError.forbidden();
        StepUp.requireOwnerStepup(db, cfg, caller, stepUpHeader);
    }

    /** {@link #requireOwner} without spending the token: for a route that checks its input before it spends it. */
    public void checkOwner(Auth.Caller caller, String stepUpHeader) {
        if (caller.role() != Auth.Role.STAFF_ADMIN || !isOwner(caller.id())) throw ApiError.forbidden();
        StepUp.checkOwnerStepup(db, cfg, caller, stepUpHeader);
    }

    /**
     * Owner-power changes (make an admin, transfer, owner reset, payout not sent) need an out-of-band text route to
     * the owner: the sign-in or alert phone. Without one they wait (409 owner_phone_required). rust: owner.rs::require_owner_sms.
     */
    public static void requireOwnerSms(JdbcClient db, UUID owner) {
        boolean hasRoute = Sql.on(db, "SELECT COALESCE(NULLIF(phone, ''), NULLIF(alert_phone, '')) IS NOT NULL FROM staff WHERE id = $1 AND active", owner)
                .query(Boolean.class).optional().orElse(false);
        if (!hasRoute) throw ApiError.conflict("owner_phone_required");
    }

    /** Counts a failed owner action (a wrong current password) against the owner lockout. */
    public void recordFailure(UUID staff, Ip ip) { lockout.failure(Lockout.keys("owner", ip, staff.toString())); }

    /**
     * The office-money watch (manual deposit confirms, bank refunds, payee approvals): texts every other active admin,
     * never the actor and never the owner row, which is the developer and outside DODA's business. Nothing when the
     * actor is the only admin.
     * shortcut: every other admin, not one business_owner; switch to that flag once it can be set from the console.
     */
    public void notifyAdmins(UUID actor, String kind, String what) {
        List<UUID> ids;
        try {
            ids = Sql.on(db, "SELECT id FROM staff WHERE role = 'admin' AND active AND NOT is_owner AND id <> $1 ORDER BY id", actor).query(UUID.class).list();
        } catch (RuntimeException e) {
            LOG.warn("admin rows not read; office text skipped: {}", e.toString());
            return;
        }
        ids.forEach(o -> notify(o, kind, what));
    }

    /**
     * Texts the owner about an owner-power change, on the sign-in phone and on the alert phone when it is set and
     * different. Best effort: the change is already made, so a failure is only logged.
     */
    public void notify(UUID owner, String kind, String what) {
        List<String> to;
        try {
            to = Sql.on(db, "SELECT phone, alert_phone FROM staff WHERE id = $1", owner)
                    .query((rs, n) -> {
                        List<String> l = new ArrayList<>();
                        if (rs.getString(1) != null) l.add(rs.getString(1));
                        if (rs.getString(2) != null) l.add(rs.getString(2));
                        return l;
                    }).optional().orElse(List.of());
        } catch (RuntimeException e) {
            LOG.warn("owner phone not read; owner text skipped: {}", e.toString());
            return;
        }
        // Vec::dedup drops consecutive repeats; with at most two entries that is "the same number twice".
        List<String> unique = new ArrayList<>(new LinkedHashSet<>(to));
        if (unique.isEmpty()) {
            LOG.warn("owner has no phone on file; owner text skipped");
            // No text goes out, so leave a row the console can show: the owner otherwise never learns of the change.
            try {
                Ops.audit(db, "system", null, "owner.notice_skipped", owner.toString(), Json.obj("kind", kind));
            } catch (RuntimeException e) {
                LOG.warn("owner text skip not audited: {}", e.toString());
            }
            return;
        }
        String text = what + ". 본인이 하지 않았다면 바로 확인하세요.";
        for (String p : unique) {
            try {
                sms.enqueue(Optional.empty(), p, kind, text);
            } catch (RuntimeException e) {
                LOG.warn("owner text not queued: {}", e.toString());
            }
        }
    }

    /**
     * Ends every session of a staff member; call inside the caller's transaction. The epoch moves on (access tokens
     * stop at the next request), every refresh token is revoked and unspent socket tickets are deleted.
     */
    public static void endSessionsTx(JdbcClient tx, UUID staff) {
        Sql.on(tx, "DELETE FROM realtime_tickets WHERE subject = $1", staff).update();
        Sql.on(tx, "UPDATE staff SET session_epoch = session_epoch + 1 WHERE id = $1", staff).update();
        Sql.on(tx, "UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND revoked_at IS NULL", staff).update();
    }

    /** Random code shown once, grouped for reading: XXXX-XXXX-XXXX-XXXX. */
    public static String newCode() {
        String raw = Codec.base32(Codec.random(CODE_BYTES));
        List<String> groups = new ArrayList<>();
        for (int i = 0; i < raw.length(); i += GROUP) groups.add(raw.substring(i, Math.min(raw.length(), i + GROUP)));
        return String.join("-", groups);
    }

    /** Input form does not matter: case, spaces and dashes are ignored. */
    public static String normalizeCode(String code) {
        StringBuilder out = new StringBuilder();
        for (char c : code.toCharArray()) if (RustStr.isAsciiAlphanumeric(c)) out.append(Character.toUpperCase(c));
        return out.toString();
    }

    /** Stored form of a code: SHA-256 of its normalised text. */
    public static String codeHash(String code) { return Codec.sha256Hex(Codec.utf8(normalizeCode(code))); }

    /** Masks a Korean mobile number for display: 010-****-5678. */
    public static String maskPhone(String digits) {
        if (Codec.utf8(digits).length < MIN_MASK_BYTES || !digits.chars().allMatch(c -> c < 0x80)) return "***";
        return digits.substring(0, MASK_HEAD) + "-****-" + digits.substring(digits.length() - MASK_TAIL);
    }

    /** Issues the one-time reset code for the owner. Earlier unused codes are voided. Only the hash is stored. */
    public static String issueResetCode(JdbcClient db, TransactionTemplate tx, UUID staff) {
        String code = newCode();
        tx.executeWithoutResult(s -> {
            Sql.on(db, "UPDATE owner_reset_codes SET used_at = now() WHERE staff_id = $1 AND used_at IS NULL", staff).update();
            Sql.on(db, "INSERT INTO owner_reset_codes (staff_id, code_hash, expires_at) VALUES ($1, $2, now() + make_interval(mins => $3))",
                    staff, codeHash(code), RESET_CODE_TTL_MIN).update();
        });
        return code;
    }

    private record OwnerRow(UUID id, String email, boolean active) {}

    /**
     * {@code api owner-reset}: prints a one-time code for the current owner (run on the server: SSH or the desktop
     * helper). Config and migrations are already done by the caller. Returns the exit status.
     */
    public static int resetCli(JdbcClient db, TransactionTemplate tx, java.io.PrintStream out, java.io.PrintStream err) {
        Optional<OwnerRow> owner;
        try {
            owner = db.sql("SELECT id, email, active FROM staff WHERE is_owner")
                    .query((rs, n) -> new OwnerRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3))).optional();
        } catch (RuntimeException e) {
            return fail(err, "database: " + e.getMessage());
        }
        boolean named = false;
        if (owner.isEmpty()) {
            // Nobody claims the developer role through the API, so an install without one gets it here, on the server
            // shell: the first admin account becomes the developer.
            try {
                owner = db.sql("""
                        UPDATE staff SET is_owner = TRUE WHERE id = (SELECT id FROM staff WHERE role = 'admin' ORDER BY active DESC, created_at, id LIMIT 1)
                        RETURNING id, email, active""").query((rs, n) -> new OwnerRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3))).optional();
            } catch (RuntimeException e) {
                return fail(err, "database: " + e.getMessage());
            }
            if (owner.isEmpty()) return fail(err, "no admin account exists yet; finish the console setup first");
            named = true;
        }
        OwnerRow o = owner.get();
        if (named) out.println("no developer was set; " + o.email() + " is now the developer");
        try {
            // The reset sign-in only accepts an active account. Reactivating here is the server operator's call, not an API route.
            if (!o.active()) Sql.on(db, "UPDATE staff SET active = TRUE WHERE id = $1", o.id()).update();
            String code = issueResetCode(db, tx, o.id());
            if (!o.active()) out.println("the owner account was inactive and has been reactivated");
            out.println("owner: " + o.email());
            out.println("reset code: " + code);
            out.println("Valid for one hour, one use. On the console sign-in screen, choose the password reset and enter it with a new password.");
            return 0;
        } catch (RuntimeException e) {
            return fail(err, "database: " + e.getMessage());
        }
    }

    private static int fail(java.io.PrintStream err, String msg) {
        err.println("error: " + msg);
        return 1;
    }
}
