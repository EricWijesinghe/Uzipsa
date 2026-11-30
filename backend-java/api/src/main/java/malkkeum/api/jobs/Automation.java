package malkkeum.api.jobs;

import java.util.UUID;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Which bookings the jobs and customer notices may touch (migration 9030). An imported booking never triggers a case,
 * a text, a payment rule or a reward; a booking an old company system still owns does only once that system's
 * cutover switch ({@code settings.key = 'feature.cutover.<system>'}, JSON true) is on. Points and referral rewards
 * also need {@code channel = 'app'}.
 */
public final class Automation {
    private Automation() {}

    /** The settings key that hands bookings owned by {@code system} over to this server's automation. */
    public static String cutoverKey(String system) { return "feature.cutover." + system; }

    /** The SQL predicate for the bookings row named {@code b} (an alias, or {@code bookings} in an unaliased query). */
    public static String allowed(String b) {
        return "(" + b + ".channel <> 'import' AND (" + b + ".source_system IS NULL OR EXISTS (SELECT 1 FROM settings cut"
                + " WHERE cut.key = 'feature.cutover.' || " + b + ".source_system AND cut.value = 'true'::jsonb)))";
    }

    /** {@link #allowed} plus an app booking: the predicate for points and referral rewards. */
    public static String rewards(String b) { return "(" + b + ".channel = 'app' AND " + allowed(b) + ")"; }

    /** Whether automation may touch this booking. False only for a booking that exists and fails the predicate. */
    public static boolean allowed(JdbcClient db, UUID booking) { return check(db, booking, allowed("b")); }

    /** Whether points and referral rewards may be paid on this booking. False only for an existing booking that fails. */
    public static boolean rewards(JdbcClient db, UUID booking) { return check(db, booking, rewards("b")); }

    private static boolean check(JdbcClient db, UUID booking, String predicate) {
        return Sql.on(db, "SELECT NOT EXISTS (SELECT 1 FROM bookings b WHERE b.id = $1 AND NOT " + predicate + ")", booking).query(Boolean.class).single();
    }
}
