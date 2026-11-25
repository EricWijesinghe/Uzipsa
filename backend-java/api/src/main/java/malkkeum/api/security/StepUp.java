package malkkeum.api.security;

import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Step-up for sensitive staff actions: the signed-in staff member enters the password again and gets a short-lived
 * token, sent back as {@code X-Step-Up}. It belongs to that caller, dies when the sessions end (epoch), and is never
 * renewed. rust: routes/staff_stepup.rs::require_recent_stepup (the route is in routes/StaffStepUpRoutes).
 */
public final class StepUp {
    public static final String STEP_UP_HEADER = "x-step-up";

    private StepUp() {}

    /**
     * Sensitive staff actions (exports, payouts, owner actions) need a step-up token from this caller, for the current
     * session epoch, held by an active admin. Always on. Every refusal is 403 {@code stepup_required}.
     */
    public static void requireRecentStepup(JdbcClient db, Config cfg, Auth.Caller caller, String header) {
        String token = RateLimit.headerText(header).map(RustStr::trim).filter(v -> !v.isEmpty()).orElseThrow(ApiError::stepUpRequired);
        Auth.StepUp s;
        try {
            s = Auth.verifyStepup(Auth.jwtKeys(cfg), token);
        } catch (ApiError e) {
            throw ApiError.stepUpRequired();
        }
        if (!s.staff().equals(caller.id())) throw ApiError.stepUpRequired();
        Optional<Integer> live = Sql.on(db, "SELECT session_epoch FROM staff WHERE id = $1 AND active AND role = 'admin'", s.staff())
                .query(Integer.class).optional();
        if (!live.equals(Optional.of(s.epoch()))) throw ApiError.stepUpRequired();
    }
}
