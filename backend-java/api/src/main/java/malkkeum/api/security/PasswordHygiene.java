package malkkeum.api.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * M10.3 ({@code feature.breach_check}): a new staff password must not be in a known breach (Pwned Passwords, fail-open)
 * nor one of the account's last {@link #HISTORY}; a password found breached at sign-in marks the account, and the next
 * finished sign-in asks for a new one. Off, nothing here calls out, stores or refuses anything.
 */
@Component
public class PasswordHygiene {
    static final int HISTORY = 5;
    /** The lookup failed (fail-open): the password was taken unchecked. */
    public static final String UNCHECKED = "breach_check_unavailable";

    private final JdbcClient db;
    private final PwnedRange pwned;

    public PasswordHygiene(JdbcClient db, PwnedRange pwned) {
        this.db = db;
        this.pwned = pwned;
    }

    public boolean on() { return Features.on(db, Features.BREACH_CHECK); }

    /**
     * Refuses a breached password (400 {@code breached_password}) and, for an existing account, one of its current or
     * last five (400 {@code password_reused}). Answers the warnings to pass on: {@link #UNCHECKED} when the lookup failed.
     */
    public List<String> checkNew(Optional<UUID> staff, String password) {
        if (!on()) return List.of();
        staff.ifPresent(id -> refuseReused(id, password));
        PwnedRange.Result r = pwned.check(password);
        if (r == PwnedRange.Result.HIT) throw ApiError.badRequest("breached_password");
        return r == PwnedRange.Result.UNKNOWN ? List.of(UNCHECKED) : List.of();
    }

    /** Staff create: a breach refuses; a weak password (local list, under 12 characters) only warns, as the plan asks. */
    public List<String> checkInitial(String password) {
        if (!on()) return List.of();
        List<String> warnings = new ArrayList<>(checkNew(Optional.empty(), password));
        Passwords.checkPasswordPolicy(password).ifPresent(code -> warnings.add("weak_password"));
        return warnings;
    }

    /** 400 {@code password_reused} for the account's current password or one of its last five (switch on). */
    public void refuseReused(UUID staff, String password) {
        if (on() && reused(staff, password)) throw ApiError.badRequest("password_reused");
    }

    /** The account's current password and its last five, each checked with the hash's own parameters. */
    boolean reused(UUID staff, String password) {
        List<String> hashes = Sql.on(db, """
                SELECT password_hash FROM staff WHERE id = $1
                UNION ALL (SELECT hash FROM staff_password_history WHERE staff_id = $1 ORDER BY id DESC LIMIT $2)""", staff, HISTORY)
                .query(String.class).list();
        for (String h : hashes) if (h != null && Passwords.verifyPasswordBlocking(password, h)) return true;
        return false;
    }

    /**
     * Call inside the transaction, before {@code password_hash} is replaced: keeps the outgoing password (not a
     * temporary one) among the last five while the switch is on, and clears the breach mark either way.
     */
    public static void replacingTx(JdbcClient db, UUID staff) {
        if (Features.on(db, Features.BREACH_CHECK)) {
            Sql.on(db, """
                    INSERT INTO staff_password_history (staff_id, hash)
                    SELECT id, password_hash FROM staff WHERE id = $1 AND NOT must_change_password AND password_hash <> ''""", staff).update();
            Sql.on(db, """
                    DELETE FROM staff_password_history WHERE staff_id = $1
                       AND id NOT IN (SELECT id FROM staff_password_history WHERE staff_id = $1 ORDER BY id DESC LIMIT $2)""", staff, HISTORY).update();
        }
        Sql.on(db, "UPDATE staff SET password_breached_at = NULL WHERE id = $1 AND password_breached_at IS NOT NULL", staff).update();
    }

    /**
     * At a successful password sign-in (the password in hand): true when the account carries a breach mark, set now if
     * the lookup says so. Off, always false and no lookup. One lookup per sign-in until the mark is set.
     */
    public boolean breachedAtSignIn(UUID staff, String password) {
        if (!on()) return false;
        if (marked(staff)) return true;
        if (pwned.check(password) != PwnedRange.Result.HIT) return false;
        if (Sql.on(db, "UPDATE staff SET password_breached_at = now() WHERE id = $1 AND password_breached_at IS NULL", staff).update() == 1) {
            Ops.audit(db, "staff", staff, "staff.password_breached", staff.toString(), java.util.Map.of());
        }
        return true;
    }

    /** The account must set a new password before a session: switch on and a breach mark. */
    public boolean mustChange(UUID staff) { return on() && marked(staff); }

    private boolean marked(UUID staff) {
        return Sql.on(db, "SELECT password_breached_at IS NOT NULL FROM staff WHERE id = $1", staff).query(Boolean.class).optional().orElse(false);
    }
}
