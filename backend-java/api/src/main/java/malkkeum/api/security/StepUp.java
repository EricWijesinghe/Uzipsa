package malkkeum.api.security;

import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Step-up for sensitive staff actions: the signed-in staff member enters the password again and gets a short-lived
 * token, sent back as {@code X-Step-Up}. It belongs to that caller, dies when the sessions end or one device signs out
 * (both move the epoch), and is never renewed. rust: routes/staff_stepup.rs::require_recent_stepup (the route is in routes/StaffStepUpRoutes).
 */
public final class StepUp {
    public static final String STEP_UP_HEADER = "x-step-up";

    private StepUp() {}

    /**
     * Sensitive staff actions (exports, payouts, finance) need a step-up token from this caller, for the current
     * session epoch, held by an active admin. Always on. The token is reusable until it expires. Every refusal is
     * 403 {@code stepup_required}.
     */
    public static void requireRecentStepup(JdbcClient db, Config cfg, Auth.Caller caller, String header) {
        checkedStepup(db, cfg, caller, header);
    }

    /**
     * Owner-only routes: the same check, and the token is spent. Its id is recorded, so a second owner action needs a
     * fresh password entry (403 {@code stepup_required}). Rows past the token lifetime are pruned on the way.
     * rust: routes/staff_stepup.rs::require_owner_stepup.
     */
    public static void requireOwnerStepup(JdbcClient db, Config cfg, Auth.Caller caller, String header) {
        UUID jti = checkedStepup(db, cfg, caller, header);
        Sql.on(db, "DELETE FROM stepup_burned WHERE expires_at < now()").update();
        int burned = Sql.on(db, "INSERT INTO stepup_burned (jti, expires_at) VALUES ($1, now() + make_interval(mins => $2)) ON CONFLICT (jti) DO NOTHING",
                jti, (int) Auth.STEPUP_TTL_MIN + 1).update();
        if (burned != 1) throw ApiError.stepUpRequired();
    }

    /** {@link #requireOwnerStepup}'s refusals, the token left unspent (a spent one is refused too). */
    public static void checkOwnerStepup(JdbcClient db, Config cfg, Auth.Caller caller, String header) {
        UUID jti = checkedStepup(db, cfg, caller, header);
        if (Sql.on(db, "SELECT 1 FROM stepup_burned WHERE jti = $1", jti).query(Integer.class).optional().isPresent()) throw ApiError.stepUpRequired();
    }

    /**
     * A staff member's own sign-in factor changes (M1.2): the same check for any active staff role, reusable. The step-up
     * of a recovery-code sign-in counts here only; returns true for one, so a lost last factor can be replaced.
     */
    public static boolean requireOwnStepup(JdbcClient db, Config cfg, Auth.Caller caller, String header) {
        try {
            checkedStepup(db, cfg, caller, header, false, false);
            return false;
        } catch (ApiError e) {
            checkedStepup(db, cfg, caller, header, false, true);
            return true;
        }
    }

    /** Staff-wide actions (the lead hand-off CSV): the same check for any active staff role, token left unspent. */
    public static void requireStaffStepup(JdbcClient db, Config cfg, Auth.Caller caller, String header) {
        checkedStepup(db, cfg, caller, header, false, false);
    }

    private static UUID checkedStepup(JdbcClient db, Config cfg, Auth.Caller caller, String header) { return checkedStepup(db, cfg, caller, header, true, false); }

    /**
     * Checks the step-up header for {@code caller} (an admin unless {@code adminOnly} is false; a recovery sign-in's token
     * when {@code recovery}) and returns the token id.
     */
    private static UUID checkedStepup(JdbcClient db, Config cfg, Auth.Caller caller, String header, boolean adminOnly, boolean recovery) {
        String token = RateLimit.headerText(header).map(RustStr::trim).filter(v -> !v.isEmpty()).orElseThrow(ApiError::stepUpRequired);
        Auth.StepUp s;
        try {
            s = recovery ? Auth.verifyRecoveryStepup(Auth.jwtKeys(cfg), token) : Auth.verifyStepup(Auth.jwtKeys(cfg), token);
        } catch (ApiError e) {
            throw ApiError.stepUpRequired();
        }
        if (!s.staff().equals(caller.id())) throw ApiError.stepUpRequired();
        Optional<Integer> live = Sql.on(db, "SELECT session_epoch FROM staff WHERE id = $1 AND active AND (role = 'admin' OR NOT $2)", s.staff(), adminOnly)
                .query(Integer.class).optional();
        if (!live.equals(Optional.of(s.epoch()))) throw ApiError.stepUpRequired();
        return s.jti();
    }
}
