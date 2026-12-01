package malkkeum.api.security;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The one role policy table: who may do what across the office, the team app and the customer app. Each row is a
 * capability, each column an actor, and each cell what that actor gets. The server enforces every rule in its handlers;
 * this table is what {@code GET /v1/me/capabilities} serves so clients hide what the caller cannot do, and a test
 * checks it cell by cell against the agreed matrix ({@code src/test/resources/roles/capability-matrix.md}).
 */
public final class Capabilities {
    /** Who acts: the developer is the owner admin; team leaders are crew pros; workers are members of the pool row. */
    public enum Actor { DEVELOPER, ADMIN, STAFF, TEAM_LEADER, WORKER, CUSTOMER }

    /** How much of the capability: read only, own scope only, a named part of it, or all of it. */
    public enum Level { DENY, READ, OWN, PARTIAL, ALLOW }

    /** A cell: the level, whether a fresh step-up is needed, and whether a second approver must confirm. */
    public record Grant(Level level, boolean stepUp, boolean secondApprover) {
        static final Grant DENIED = new Grant(Level.DENY, false, false);

        /** "A", "R", "O", "P" or "-", then "s" for step-up and "2" for a second approver: "As2". */
        static Grant of(String code) {
            Level level = switch (code.charAt(0)) {
                case 'A' -> Level.ALLOW;
                case 'R' -> Level.READ;
                case 'O' -> Level.OWN;
                case 'P' -> Level.PARTIAL;
                case '-' -> Level.DENY;
                default -> throw new IllegalArgumentException("capability code " + code);
            };
            return new Grant(level, code.indexOf('s') > 0, code.indexOf('2') > 0);
        }

        Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("level", level.name().toLowerCase(Locale.ROOT));
            m.put("step_up", stepUp);
            m.put("second_approver", secondApprover);
            return m;
        }
    }

    /** Rows in matrix order; {@code row} is how the matrix row starts. Columns: developer, admin, staff, leader, worker, customer. */
    public enum Cap {
        INTEGRATION_KEYS("Integration keys", "As", "-", "-", "-", "-", "-"),
        SERVER("Server:", "As", "R", "-", "-", "-", "-"),
        SECURITY_SETTINGS("Security settings", "As", "-", "-", "-", "-", "-"),
        FEATURE_FLAGS("Feature flags", "As", "-", "-", "-", "-", "-"),
        DEMO_AND_IMPORT("Demo load/clear", "As", "-", "-", "-", "-", "-"),
        AUDIT_LOG("Audit log", "A", "A", "-", "-", "-", "-"),
        STAFF_ACCOUNTS("Staff accounts", "A", "As", "-", "-", "-", "-"),
        ADMIN_ACCOUNTS("Admin accounts", "As", "-", "-", "-", "-", "-"),
        TEAM_LEADERS("Team leaders", "A", "As", "R", "-", "-", "-"),
        PAYEE_ACCOUNT_CHANGE("Payee bank account change", "A", "Ps", "-", "O", "O", "-"),
        WORKERS("Workers (pool)", "A", "A", "R", "P", "-", "-"),
        BUSINESS_SETTINGS("Business settings", "A", "A", "R", "-", "-", "-"),
        LEADS("Leads", "A", "A", "A", "-", "-", "P"),
        CALLS("Calls", "A", "A", "A", "-", "-", "-"),
        KEYPHONES("Keyphones", "As", "A", "O", "-", "-", "-"),
        BOOKING_EDIT("Booking: phone order", "A", "A", "A", "-", "-", "O"),
        BOOKING_CANCEL_REFUND("Booking: cancel", "A", "As", "P", "-", "-", "O"),
        MANUAL_REFUND("Manual refund", "A2", "As2", "-", "-", "-", "-"),
        DEPOSIT_CONFIRM("Deposit confirm", "A", "As", "P", "-", "-", "-"),
        ASSIGNMENT("Assignment", "A", "A", "A", "-", "-", "-"),
        CREW("Crew for a job/day", "R", "A", "A", "O", "O", "-"),
        JOB_PROGRESS("Job progress", "R", "P", "R", "O", "O", "P"),
        LEADER_SETTLE("Leader daily settle", "A", "Ps", "R", "O", "-", "-"),
        PAYOUTS("Payout runs", "As", "As2", "-", "O", "O", "-"),
        FINANCE_REPORTS("Finance reports", "As", "As", "-", "O", "-", "-"),
        TAX_INVOICES("Tax invoices", "A", "A", "R", "-", "-", "O"),
        SUBSCRIPTIONS("Subscriptions", "A", "A", "R", "-", "-", "O"),
        CHAT("Chat", "A", "A", "A", "O", "O", "O"),
        REVIEWS_CASES("Reviews moderation", "A", "A", "A", "O", "-", "O"),
        PRIVACY("Privacy export/delete", "As", "As", "-", "-", "-", "O"),
        NOTICES("Notices / FAQ", "A", "A", "A", "P", "P", "P"),
        TEAM_STATS("Team stats", "A", "A", "A", "O", "O", "-");

        public final String row;
        private final Map<Actor, Grant> grants = new EnumMap<>(Actor.class);

        Cap(String row, String... codes) {
            this.row = row;
            Actor[] actors = Actor.values();
            for (int i = 0; i < actors.length; i++) grants.put(actors[i], Grant.of(codes[i]));
        }

        public Grant grant(Actor a) { return grants.get(a); }
    }

    private Capabilities() {}

    private static String plainName(JdbcClient db, Auth.Caller a) {
        boolean pro = a.role() == Auth.Role.PRO;
        String kind = pro ? Guard.proKind(db, a.id()) : Guard.memberTeamKind(db, a.id());
        if (kind != null && !Guard.PARTNER.equals(kind)) return "none";
        return pro ? "partner" : "member";
    }

    /** Whether the actor has any part of the capability. */
    public static boolean allows(Actor actor, Cap cap) { return cap.grant(actor).level() != Level.DENY; }

    /** The actor behind a verified caller, read from the database now; empty for marketplace partners and their team members. */
    public static Optional<Actor> actor(JdbcClient db, Auth.Caller a) {
        UUID id = a.id();
        return Optional.ofNullable(switch (a.role()) {
            case CUSTOMER -> Actor.CUSTOMER;
            case STAFF_ADMIN, STAFF_CONSULTANT -> Auth.liveStaffRole(db, id) == Auth.Role.STAFF_CONSULTANT ? Actor.STAFF
                    : Owner.isOwner(db, id) ? Actor.DEVELOPER : Actor.ADMIN;
            case PRO -> Guard.isTeamLeader(db, id) ? Actor.TEAM_LEADER : null;
            case MEMBER -> Guard.isWorker(db, id) ? Actor.WORKER : null;
        });
    }

    /**
     * {"actor": "team_leader", "rank": 2, "capabilities": {"crew": {"level": "own", ...}}}; denied capabilities are left out.
     * A caller outside the table is "partner" or "member" (marketplace), or "none" (a lapsed leader or worker, or the pool
     * row). {@code rank} is the {@link Rank} level, 1 (customer) to 5 (developer).
     */
    public static Map<String, Object> view(JdbcClient db, Auth.Caller a) {
        Optional<Actor> actor = actor(db, a);
        Map<String, Object> caps = new LinkedHashMap<>();
        actor.ifPresent(x -> {
            for (Cap c : Cap.values()) if (allows(x, c)) caps.put(c.name().toLowerCase(Locale.ROOT), c.grant(x).json());
        });
        String name = actor.map(x -> x.name().toLowerCase(Locale.ROOT)).orElseGet(() -> plainName(db, a));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("actor", name);
        out.put("rank", actor.map(Rank::of).orElseGet(() -> Rank.of(db, a)).level());
        out.put("capabilities", caps);
        return out;
    }

}
