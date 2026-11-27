package malkkeum.api.routes;

import java.util.UUID;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Pro and team-member schedules: one live job per time window. Writers take {@link #lockSchedule} for the pro first,
 * write, then ask {@link #scheduleClash} whether the written row now overlaps another live job. rust: schedule.rs.
 */
// shortcut: lock_schedule, schedule_clash and clash only (what the deposit path needs); slot_clash comes with the
// booking routes.
public final class Schedule {
    /** Minutes a booking holds its hour when no estimate is stored. */
    static final int SLOT_MINUTES = 60;

    private Schedule() {}

    /** SQL: booking {@code o} clashes with the booking aliased {@code cand} (same visit date, live, windows overlap). */
    public static String clash(String cand) {
        return "o.id <> " + cand + ".id AND o.visit_date = " + cand + ".visit_date AND o.status >= 0\n"
                + "           AND o.start_hour * 60 < " + cand + ".start_hour * 60 + COALESCE(" + cand + ".minutes, " + SLOT_MINUTES + ")\n"
                + "           AND " + cand + ".start_hour * 60 < o.start_hour * 60 + COALESCE(o.minutes, " + SLOT_MINUTES + ")";
    }

    /** Serializes schedule writes per pro, so two overlap checks cannot both pass before either commits. Inside a transaction. */
    public static void lockSchedule(JdbcClient db, UUID pro) {
        Sql.on(db, "SELECT pg_advisory_xact_lock(hashtextextended($1, 0))", pro.toString()).query((rs, n) -> 0).list();
    }

    /** Whether booking {@code job} clashes with a live booking whose {@code ownerCol} (pro_id or assignee) is {@code owner}. */
    public static boolean scheduleClash(JdbcClient db, UUID job, String ownerCol, UUID owner) {
        String sql = "SELECT EXISTS (SELECT 1 FROM bookings c, bookings o WHERE c.id = $1 AND o." + ownerCol + " = $2 AND " + clash("c") + ")";
        return Sql.on(db, sql, job, owner).query(Boolean.class).single();
    }
}
