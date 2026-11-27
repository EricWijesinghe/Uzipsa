package malkkeum.api.routes;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Sql;
import malkkeum.domain.Won;
import malkkeum.domain.growth.Growth;
import malkkeum.domain.points.Points;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The points-ledger writes the booking flow makes: points spent come back on a cancel, cashback and the welcome grant
 * on a completion. rust: points.rs (load_policy, append, lock_user, grant, on_completed, net_spent, reverse_spend).
 */
// shortcut: only what cancels and completions call; the points slice owns spending, expiry and the routes.
public final class PointsLedger {
    public static final String POLICY_KEY = "points_policy";

    private PointsLedger() {}

    public static Points.PointsPolicy loadPolicy(JdbcClient tx) {
        return GrowthRoutes.loadSetting(tx, POLICY_KEY, Points.PointsPolicy.class, Points.PointsPolicy.defaults());
    }

    /** Returns false when the key was already written (a retry). */
    static boolean append(JdbcClient tx, UUID user, String kind, long amount, UUID lot, Instant expiresAt, UUID booking, String key) {
        int done = Sql.on(tx, """
                INSERT INTO points_ledger (id, user_id, kind, amount, lot_id, expires_at, booking_id, idempotency_key, actor_id, reason)
                         VALUES ($1, $2, $3, $4, COALESCE($5, $1), $6, $7, $8, $9, $10) ON CONFLICT (idempotency_key) DO NOTHING""",
                malkkeum.api.core.RequestId.uuidV7(), user, kind, amount, lot, BookingCore.utc(expiresAt), booking, key, null, null).update();
        return done == 1;
    }

    static void lockUser(JdbcClient tx, UUID user) {
        Sql.on(tx, "SELECT id FROM users WHERE id = $1 FOR UPDATE", user).query(UUID.class).optional();
    }

    public static void grant(JdbcClient tx, UUID user, String kind, long amount, String key) {
        if (amount <= 0) return;
        Points.PointsPolicy policy = loadPolicy(tx);
        append(tx, user, kind, amount, null, policy.expiresAt(Instant.now()), null, key);
    }

    /** Points spent on a booking net of points already given back. */
    public static long netSpent(JdbcClient tx, UUID booking) {
        return Sql.on(tx, "SELECT COALESCE(-SUM(amount), 0)::bigint FROM points_ledger WHERE booking_id = $1 AND kind IN ('spend','refund')", booking)
                .query(Long.class).single();
    }

    /** Cashback and the one-time welcome grant, once a booking is completed and paid in full. Repeats are no-ops. */
    public static void onCompleted(JdbcClient tx, UUID booking) {
        Points.PointsPolicy policy = loadPolicy(tx);
        if (!policy.enabled()) return;
        record Row(UUID user, long paid, Long finalPrice, Long listPrice, long discount, boolean completed) {}
        Row r = Sql.on(tx, "SELECT user_id, paid_amount, final_price, list_price, discount, status = 3 FROM bookings WHERE id = $1", booking)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getLong(2), BookingRow.int8(rs, 3), BookingRow.int8(rs, 4), rs.getLong(5), rs.getBoolean(6)))
                .single();
        if (!r.completed() || !Growth.paidInFull(r.paid(), Growth.owedAmount(r.finalPrice(), r.listPrice(), r.discount()).orElse(null))) return;
        // Cashback is on cash paid only; points used to pay are not earned again.
        long spent = netSpent(tx, booking);
        long earned = Points.cashback(new Won(Math.max(r.paid() - spent, 0)), policy.earnBps());
        Instant expires = policy.expiresAt(Instant.now());
        if (earned > 0) append(tx, r.user(), "earn", earned, null, expires, booking, "earn:" + booking);
        grant(tx, r.user(), "welcome", policy.welcomePoints(), "welcome:" + r.user());
    }

    /** Gives back points a booking spent, in proportion to the cash refunded so far. Returns the points restored. */
    public static long reverseSpend(JdbcClient tx, UUID booking, long refunded, long paid) {
        record Spent(UUID user, long spent) {}
        Optional<Spent> s = Sql.on(tx, "SELECT user_id, (-SUM(amount))::bigint FROM points_ledger WHERE booking_id = $1 AND kind = 'spend' GROUP BY user_id", booking)
                .query((rs, n) -> new Spent(rs.getObject(1, UUID.class), rs.getLong(2))).optional();
        if (s.isEmpty()) return 0;
        long spent = s.get().spent();
        long target = paid <= 0 || refunded >= paid ? spent
                : java.math.BigInteger.valueOf(spent).multiply(java.math.BigInteger.valueOf(Math.max(refunded, 0))).divide(java.math.BigInteger.valueOf(paid)).longValue();
        lockUser(tx, s.get().user());
        long returned = Sql.on(tx, "SELECT COALESCE(SUM(amount), 0)::bigint FROM points_ledger WHERE booking_id = $1 AND kind = 'refund'", booking)
                .query(Long.class).single();
        long owed = target - returned;
        if (owed <= 0) return 0;
        Points.PointsPolicy policy = loadPolicy(tx);
        append(tx, s.get().user(), "refund", owed, null, policy.expiresAt(Instant.now()), booking, "refund:" + booking + ":" + target);
        return owed;
    }
}
