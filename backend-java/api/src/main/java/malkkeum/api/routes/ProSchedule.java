package malkkeum.api.routes;

import java.time.LocalDate;
import java.util.UUID;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Pro schedules: one live job per time window. rust: schedule.rs (clash, lock_schedule, schedule_clash, slot_clash). */
public final class ProSchedule {
    /** Minutes a booking holds its hour when no estimate is stored. */
    static final int SLOT_MINUTES = 60;

    private ProSchedule() {}

    /** SQL: booking {@code o} clashes with the booking aliased {@code cand} (same visit date, live, windows overlap). */
    public static String clash(String cand) {
        return "o.id <> " + cand + ".id AND o.visit_date = " + cand + ".visit_date AND o.status >= 0\n"
                + "           AND o.start_hour * 60 < " + cand + ".start_hour * 60 + COALESCE(" + cand + ".minutes, " + SLOT_MINUTES + ")\n"
                + "           AND " + cand + ".start_hour * 60 < o.start_hour * 60 + COALESCE(o.minutes, " + SLOT_MINUTES + ")";
    }

    /** Serializes schedule writes per pro, so two overlap checks cannot both pass before either commits. */
    public static void lockSchedule(JdbcClient tx, UUID pro) {
        Sql.on(tx, "SELECT pg_advisory_xact_lock(hashtextextended($1, 0))", pro.toString()).query(String.class).optional();
    }

    /** Whether booking {@code job}, moved to {@code date} at {@code hour} with its own length, would clash with the pro's live bookings. */
    public static boolean slotClash(JdbcClient tx, UUID job, UUID pro, LocalDate date, short hour) {
        return Sql.on(tx, """
                SELECT EXISTS (SELECT 1 FROM bookings c, bookings o WHERE c.id = $1 AND o.pro_id = $2 AND o.id <> c.id
                           AND o.visit_date = $3 AND o.status >= 0 AND o.start_hour * 60 < $4 * 60 + COALESCE(c.minutes, %d)
                           AND $4 * 60 < o.start_hour * 60 + COALESCE(o.minutes, %d))""".formatted(SLOT_MINUTES, SLOT_MINUTES),
                job, pro, date, hour).query(Boolean.class).single();
    }

    /** Whether booking {@code job} clashes with a live booking whose {@code ownerCol} (pro_id or assignee_id) is {@code owner}. */
    public static boolean scheduleClash(JdbcClient db, UUID job, String ownerCol, UUID owner) {
        String sql = "SELECT EXISTS (SELECT 1 FROM bookings c, bookings o WHERE c.id = $1 AND o." + ownerCol + " = $2 AND " + clash("c") + ")";
        return Sql.on(db, sql, job, owner).query(Boolean.class).single();
    }
}
