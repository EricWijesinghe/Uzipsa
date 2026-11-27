package malkkeum.api.points;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.growth.Growth;
import malkkeum.domain.points.Points.Lot;
import malkkeum.domain.points.Points.PointsError;
import malkkeum.domain.points.Points.PointsPolicy;
import malkkeum.domain.points.Points.Split;
import malkkeum.api.core.RequestId;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The points ledger as the money paths use it: checkout preview, spend at settlement, cashback on a paid completion and
 * grants. Every call runs on {@code db} inside the caller's transaction. rust: points.rs (load_policy, append, lock_user,
 * lots, points_err, grant, quote_lots, quote, net_spent, spend, on_completed).
 */
// shortcut: the customer and admin points routes, reverse_spend and the expiry job are the points slice of the port.
public final class Points {
    public static final String POLICY_KEY = "points_policy";

    private Points() {}

    public static PointsPolicy loadPolicy(JdbcClient db) {
        Optional<String> raw = Sql.on(db, "SELECT value FROM settings WHERE key = $1", POLICY_KEY).query(String.class).optional();
        if (raw.isEmpty()) return PointsPolicy.defaults();
        try {
            return Serde.read(raw.get(), PointsPolicy.class);
        } catch (RuntimeException e) {
            throw ApiError.internal("bad setting " + POLICY_KEY, e);
        }
    }

    record Entry(UUID user, String kind, long amount, UUID lot, Instant expiresAt, String key, UUID booking) {}

    private static boolean append(JdbcClient db, Entry e) {
        int n = Sql.on(db, """
                INSERT INTO points_ledger (id, user_id, kind, amount, lot_id, expires_at, booking_id, idempotency_key, actor_id, reason)
                         VALUES ($1, $2, $3, $4, COALESCE($5, $1), $6, $7, $8, $9, $10) ON CONFLICT (idempotency_key) DO NOTHING""",
                RequestId.uuidV7(), e.user(), e.kind(), e.amount(), e.lot(), e.expiresAt() == null ? null : OffsetDateTime.ofInstant(e.expiresAt(), java.time.ZoneOffset.UTC),
                e.booking(), e.key(), null, null).update();
        return n == 1;
    }

    private static void lockUser(JdbcClient db, UUID user) {
        Sql.on(db, "SELECT id FROM users WHERE id = $1 FOR UPDATE", user).query((rs, n) -> 0).list();
    }

    private static List<Lot<UUID>> lots(JdbcClient db, UUID user) {
        return Sql.on(db, """
                SELECT l.lot_id, l.amount, l.expires_at, COALESCE(-SUM(c.amount), 0)::bigint
                         FROM points_ledger l
                         LEFT JOIN points_ledger c ON c.lot_id = l.lot_id AND c.amount < 0
                         WHERE l.user_id = $1 AND l.amount > 0 AND l.kind IN ('earn','welcome','referral','refund','grant')
                         GROUP BY l.id""", user)
                .query((rs, n) -> new Lot<UUID>(rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(4), rs.getObject(3, OffsetDateTime.class).toInstant()))
                .list();
    }

    static ApiError pointsErr(PointsError e) {
        return e.kind() == PointsError.Kind.NON_POSITIVE ? ApiError.badRequest(e.code()) : ApiError.conflict(e.code());
    }

    public static void grant(JdbcClient db, UUID user, String kind, long amount, String key) {
        if (amount <= 0) return;
        PointsPolicy policy = loadPolicy(db);
        append(db, new Entry(user, kind, amount, null, policy.expiresAt(Instant.now()), key, null));
    }

    private record Quoted(Split split, List<Lot<UUID>> owned) {}

    private static Quoted quoteLots(JdbcClient db, UUID user, UUID booking, Won total, long requested) {
        PointsPolicy policy = loadPolicy(db);
        if (requested > 0 && !policy.enabled()) throw ApiError.conflict("points_disabled");
        boolean already = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM points_ledger WHERE booking_id = $1 AND kind = 'spend')", booking)
                .query(Boolean.class).single();
        if (already) throw ApiError.conflict("points_already_spent");
        List<Lot<UUID>> owned = lots(db, user);
        try {
            return new Quoted(malkkeum.domain.points.Points.splitPayment(total, requested,
                    malkkeum.domain.points.Points.available(owned, Instant.now()), policy.maxUseBps()), owned);
        } catch (PointsError e) {
            throw pointsErr(e);
        }
    }

    /** Checkout preview: validates a points request without debiting it. */
    public static Split quote(JdbcClient db, UUID user, UUID booking, Won total, long requested) {
        return quoteLots(db, user, booking, total, requested).split();
    }

    /** Points a booking has paid with and not got back. Zero for most bookings. */
    public static long netSpent(JdbcClient db, UUID booking) {
        return Sql.on(db, "SELECT COALESCE(-SUM(amount), 0)::bigint FROM points_ledger WHERE booking_id = $1 AND kind IN ('spend','refund')", booking)
                .query(Long.class).single();
    }

    /** Pays part of a booking total with points, inside the caller's transaction. Asking for more than the cap or the balance fails. */
    public static Split spend(JdbcClient db, UUID user, UUID booking, Won total, long requested) {
        lockUser(db, user);
        Quoted q = quoteLots(db, user, booking, total, requested);
        if (q.split().points() == 0) return q.split();
        List<malkkeum.domain.points.Points.Allocation<UUID>> taken;
        try {
            taken = malkkeum.domain.points.Points.allocate(q.owned(), q.split().points(), Instant.now());
        } catch (PointsError e) {
            throw pointsErr(e);
        }
        for (var a : taken) {
            append(db, new Entry(user, "spend", -a.points(), a.lot(), null, "spend:" + booking + ":" + a.lot(), booking));
        }
        return q.split();
    }

    /** Cashback on cash paid for a completed booking paid in full, plus the welcome grant. Inside the completion transaction. */
    public static void onCompleted(JdbcClient db, UUID booking) {
        PointsPolicy policy = loadPolicy(db);
        if (!policy.enabled()) return;
        Object[] row = Sql.on(db, "SELECT user_id, paid_amount, final_price, list_price, discount, status = 3 FROM bookings WHERE id = $1", booking)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2), rs.getObject(3, Long.class), rs.getObject(4, Long.class),
                        rs.getLong(5), rs.getBoolean(6)})
                .single();
        UUID user = (UUID) row[0];
        long paid = (Long) row[1];
        boolean completed = (Boolean) row[5];
        if (!completed || !Growth.paidInFull(paid, Growth.owedAmount((Long) row[2], (Long) row[3], (Long) row[4]).orElse(null))) return;
        // Cashback is on cash paid only; points used to pay are not earned again.
        long spent = netSpent(db, booking);
        long earned = malkkeum.domain.points.Points.cashback(new Won(Math.max(paid - spent, 0)), policy.earnBps());
        if (earned > 0) {
            append(db, new Entry(user, "earn", earned, null, policy.expiresAt(Instant.now()), "earn:" + booking, booking));
        }
        grant(db, user, "welcome", policy.welcomePoints(), "welcome:" + user);
    }
}
