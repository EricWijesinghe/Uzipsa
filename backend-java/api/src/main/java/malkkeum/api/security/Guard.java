package malkkeum.api.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import java.util.function.Predicate;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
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
    /** pros.kind of a marketplace partner; the others are crew (a DODA team leader) and pool (the one row that owns every worker). */
    public static final String PARTNER = "partner";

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

    /** A marketplace partner. DODA team leaders (kind crew) and the worker pool row hold PRO tokens but never reach partner routes. */
    public Auth.Caller pro(HttpServletRequest req) {
        Auth.Caller a = role(req, r -> r == Auth.Role.PRO);
        String kind = proKind(db, a.id());
        if (kind != null && !PARTNER.equals(kind)) throw ApiError.forbidden();
        return a;
    }

    /** A partner's team member. Workers of the DODA pool hold MEMBER tokens but never reach member routes, so they never complete a job. */
    public Auth.Caller member(HttpServletRequest req) {
        Auth.Caller a = role(req, r -> r == Auth.Role.MEMBER);
        String kind = memberTeamKind(db, a.id());
        if (kind != null && !PARTNER.equals(kind)) throw ApiError.forbidden();
        return a;
    }

    /** A DODA team leader: a verified, not deleted pros row of kind crew. */
    public Auth.Caller teamLeader(HttpServletRequest req) {
        Auth.Caller a = role(req, r -> r == Auth.Role.PRO);
        if (!isTeamLeader(db, a.id())) throw ApiError.forbidden();
        return a;
    }

    /** Whether a pros row is a live team leader (the rule of {@link #teamLeader}, shared with the capability view). */
    public static boolean isTeamLeader(JdbcClient db, UUID pro) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM pros WHERE id = $1 AND kind = 'crew' AND status = 'verified' AND deleted_at IS NULL)", pro)
                .query(Boolean.class).single();
    }

    /** A DODA worker: a member of the pool row who has not been removed. */
    public Auth.Caller worker(HttpServletRequest req) {
        Auth.Caller a = role(req, r -> r == Auth.Role.MEMBER);
        if (!isWorker(db, a.id())) throw ApiError.forbidden();
        return a;
    }

    /** Whether a team member is a live pool worker (the rule of {@link #worker}, shared with the capability view). */
    public static boolean isWorker(JdbcClient db, UUID member) {
        return Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM team_members m JOIN pros p ON p.id = m.pro_id
                                WHERE m.id = $1 AND p.kind = 'pool' AND m.invite_status <> 'removed')""", member).query(Boolean.class).single();
    }

    /** pros.kind of a pro, or null when the row is gone (the route then answers as it always did). */
    public static String proKind(JdbcClient db, UUID pro) {
        return Sql.on(db, "SELECT kind FROM pros WHERE id = $1", pro).query(String.class).optional().orElse(null);
    }

    /** pros.kind of the team a member belongs to, or null when the member is gone. */
    public static String memberTeamKind(JdbcClient db, UUID member) {
        return Sql.on(db, "SELECT p.kind FROM team_members m JOIN pros p ON p.id = m.pro_id WHERE m.id = $1", member)
                .query(String.class).optional().orElse(null);
    }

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
    public void developer(HttpServletRequest req, Auth.Caller a) {
        requireDevHost(req, a);
        owner.requireOwner(a, req.getHeader(StepUp.STEP_UP_HEADER));
    }

    /** The same refusals as {@link #developer(HttpServletRequest, Auth.Caller)} without spending the step-up. */
    public void checkDeveloper(HttpServletRequest req, Auth.Caller a) {
        requireDevHost(req, a);
        owner.checkOwner(a, req.getHeader(StepUp.STEP_UP_HEADER));
    }

    /**
     * M5.3: once the developer host's self-test has passed (feature.legacy_admin_off, switched on only through that host),
     * developer requests come only through it (404 elsewhere, before the step-up is spent). Switching the former console
     * back on stays open on every host, the documented way back when the developer host stops answering. Every lower
     * rank keeps its 403 on every host; only the developer sees the 404.
     */
    private void requireDevHost(HttpServletRequest req, Auth.Caller a) {
        if (Edge.throughDevHost(req.getHeader(Edge.HEADER)) || !Features.on(db, Features.LEGACY_ADMIN_OFF)) return;
        if (req.getRequestURI().equals("/v1/admin/features/" + Features.LEGACY_ADMIN_OFF)) return;
        if (a.role() != Auth.Role.STAFF_ADMIN || !owner.isOwner(a.id())) throw ApiError.forbidden();
        throw ApiError.notFound();
    }

    /**
     * The developer's rank without the step-up: an admin token and the live owner flag (403 otherwise). For a developer
     * route that checks its input before it spends the step-up with {@link #developer(HttpServletRequest, Auth.Caller)},
     * so every lower rank is refused before anything is read.
     */
    public Auth.Caller developerRank(HttpServletRequest req) {
        Auth.Caller a = admin(req);
        if (!owner.isOwner(a.id())) throw ApiError.forbidden();
        return a;
    }

    /** The caller's live rank (developer, admin, staff, team or customer). */
    public Rank rank(Auth.Caller a) { return Rank.of(db, a); }

    /**
     * An action on another staff account (switch on or off, reset code, factor reset): the caller must be strictly above
     * the target. The caller's own account is self-service and passes; a missing target is left to the handler (404).
     */
    public void outranksStaff(Auth.Caller a, UUID target) {
        if (a.id().equals(target)) return;
        Rank.ofStaff(db, target).ifPresent(t -> Rank.requireOutranks(rank(a), t));
    }

    /** A staff role the caller grants (create or invite) sits strictly below the caller: only the developer makes an admin. */
    public void mayGrant(Auth.Caller a, String role) { Rank.requireOutranks(rank(a), Rank.ofStaffRow(false, role)); }

    /** Client address for lockout keys (forwarded headers count only behind a trusted proxy). rust: lockout::ip_of. */
    public Ip ip(HttpServletRequest req) { return RateLimitFilter.requestIp(req, cfg.trustedProxy()); }
}
