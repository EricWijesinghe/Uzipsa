package malkkeum.api.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Predicate;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The request extractors of auth.rs ({@code Auth}, {@code AuthEpoch}, {@code Customer}, {@code Pro}, {@code Member},
 * {@code Staff}, {@code Admin}) and owner.rs ({@code Owner}, here {@code developer}). A handler calls them first, in the order the Rust handler
 * lists its extractors, so a bad token is 401 before any body or path value is read (axum runs the parts extractors,
 * then the body).
 */
@Component
public class Guard {
    private final JdbcClient db;
    private final Config cfg;
    private final Owner owner;

    public Guard(JdbcClient db, Config cfg, Owner owner) {
        this.db = db;
        this.cfg = cfg;
        this.owner = owner;
    }

    /** A bearer token that verifies and, for staff, whose session epoch is still current. Anything else is 401. */
    public Auth.Caller auth(HttpServletRequest req) { return authEpoch(req).caller(); }

    /** The caller and the session epoch of its token, for a credential that must die with that session (socket tickets). */
    public Auth.CallerEpoch authEpoch(HttpServletRequest req) {
        String token = Auth.bearer(req.getHeader("authorization")).orElseThrow(ApiError::unauthorized);
        return Auth.verifyAccessLiveEpoch(db, Auth.jwtKeys(cfg), token);
    }

    private Auth.Caller role(HttpServletRequest req, Predicate<Auth.Role> check) {
        Auth.Caller a = auth(req);
        if (!check.test(a.role())) throw ApiError.forbidden();
        return a;
    }

    public Auth.Caller customer(HttpServletRequest req) { return role(req, r -> r == Auth.Role.CUSTOMER); }

    public Auth.Caller pro(HttpServletRequest req) { return role(req, r -> r == Auth.Role.PRO); }

    public Auth.Caller member(HttpServletRequest req) { return role(req, r -> r == Auth.Role.MEMBER); }

    public Auth.Caller staff(HttpServletRequest req) { return role(req, Auth.Role::isStaff); }

    public Auth.Caller admin(HttpServletRequest req) { return role(req, r -> r == Auth.Role.STAFF_ADMIN); }

    /**
     * Developer-only request: an admin token, the live owner flag (the developer is the single owner row), and a
     * single-use step-up token. The devnet and client-certificate checks join here (M0.4), so every developer gate,
     * including the conditional ones inside handlers, goes through {@link #developer(HttpServletRequest, Auth.Caller)}.
     */
    public Auth.Caller developer(HttpServletRequest req) {
        Auth.Caller a = auth(req);
        developer(req, a);
        return a;
    }

    /** The developer gate for a caller a handler already has (a condition decided inside the handler). */
    public void developer(HttpServletRequest req, Auth.Caller a) { owner.requireOwner(a, req.getHeader(StepUp.STEP_UP_HEADER)); }

    /** The same refusals as {@link #developer(HttpServletRequest, Auth.Caller)} without spending the step-up. */
    public void checkDeveloper(HttpServletRequest req, Auth.Caller a) { owner.checkOwner(a, req.getHeader(StepUp.STEP_UP_HEADER)); }

    /** Whether {@code feature.developer_guard} is on: developer settings leave the admins. */
    public boolean guarded() { return Features.on(db, Features.DEVELOPER_GUARD); }

    /** An admin while the developer guard is off (the old rule), the developer once it is on. */
    public Auth.Caller adminOrDeveloper(HttpServletRequest req) { return guarded() ? developer(req) : admin(req); }

    /** Client address for lockout keys (forwarded headers count only behind a trusted proxy). rust: lockout::ip_of. */
    public Ip ip(HttpServletRequest req) { return RateLimitFilter.requestIp(req, cfg.trustedProxy()); }
}
