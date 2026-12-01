package malkkeum.api.security;

import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The one privilege order of every part of the system: developer (the single owner staff row) above admin, admin above
 * staff (consultant), staff above team (leaders and workers), team above customer. An action on another account needs
 * a strictly higher rank than that account, and a role granted to someone sits strictly below the granter. Self-service
 * (one's own password, factors, sessions) is not an action on another account. The rank is always read live from the
 * database, never from a token.
 */
public enum Rank {
    CUSTOMER, TEAM, STAFF, ADMIN, DEVELOPER;

    /** 1 (customer) to 5 (developer). */
    public int level() { return ordinal() + 1; }

    public boolean outranks(Rank other) { return compareTo(other) > 0; }

    /** The rank of a capability-table actor: leaders and workers are both team. */
    public static Rank of(Capabilities.Actor a) {
        return switch (a) {
            case DEVELOPER -> DEVELOPER;
            case ADMIN -> ADMIN;
            case STAFF -> STAFF;
            case TEAM_LEADER, WORKER -> TEAM;
            case CUSTOMER -> CUSTOMER;
        };
    }

    /** The rank a staff row holds: the owner flag is the developer, whatever the role column says. */
    public static Rank ofStaffRow(boolean owner, String role) {
        if (owner) return DEVELOPER;
        return "admin".equals(role) ? ADMIN : STAFF;
    }

    /** Live rank of a staff row, active or not (an inactive admin is still an admin to act on); empty when it is gone. */
    public static Optional<Rank> ofStaff(JdbcClient db, UUID staff) {
        return Sql.on(db, "SELECT is_owner, role FROM staff WHERE id = $1", staff)
                .query((rs, n) -> ofStaffRow(rs.getBoolean(1), rs.getString(2))).optional();
    }

    /** Live rank of a verified caller. A staff token of a removed row is 401 (as every live staff check). */
    public static Rank of(JdbcClient db, Auth.Caller a) {
        return switch (a.role()) {
            case CUSTOMER -> CUSTOMER;
            case PRO, MEMBER -> TEAM;
            case STAFF_ADMIN, STAFF_CONSULTANT -> Auth.liveStaffRole(db, a.id()) == Auth.Role.STAFF_CONSULTANT ? STAFF
                    : Owner.isOwner(db, a.id()) ? DEVELOPER : ADMIN;
        };
    }

    /** 403 unless the actor is strictly above the target. */
    public static void requireOutranks(Rank actor, Rank target) {
        if (!actor.outranks(target)) throw ApiError.forbidden();
    }
}
