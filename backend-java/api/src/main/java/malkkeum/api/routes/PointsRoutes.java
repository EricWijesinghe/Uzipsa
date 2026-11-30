package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.Automation;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Replayable;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.growth.Growth;
import malkkeum.domain.points.Points;
import malkkeum.domain.points.Points.Lot;
import malkkeum.domain.points.Points.PointsError;
import malkkeum.domain.points.Points.PointsPolicy;
import malkkeum.domain.points.Points.Split;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Points ledger: cashback and grants, spend in split payments, refund-returns-points, expiry and console adjustments.
 * Loyalty only. Every write is keyed by {@code idempotency_key}; each user's ledger is written under a row lock on
 * {@code users}. Callers pass their transaction's JdbcClient as {@code conn}. rust: points.rs.
 */
@RestController
public class PointsRoutes {
    public static final String POLICY_KEY = "points_policy";
    static final long LEDGER_PAGE = 50;
    static final int REASON_MAX_CHARS = 200;
    private static final String LOT_KINDS = "('earn','welcome','referral','refund','grant')";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Config cfg;

    public PointsRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, Config cfg) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
        this.cfg = cfg;
    }

    /** The owner's current programme (default until saved). */
    public static PointsPolicy loadPolicy(JdbcClient conn) { return GrowthRoutes.loadSetting(conn, POLICY_KEY, PointsPolicy.class, PointsPolicy.defaults()); }

    /** One row to write. {@code lot} null makes the row the start of its own lot. */
    record Entry(UUID user, String kind, long amount, UUID lot, Instant expiresAt, String key, UUID booking, UUID actor, String reason) {
        static Entry of(UUID user, String kind, long amount, String key) { return new Entry(user, kind, amount, null, null, key, null, null, null); }

        Entry lot(UUID l) { return new Entry(user, kind, amount, l, expiresAt, key, booking, actor, reason); }
        Entry expires(Instant e) { return new Entry(user, kind, amount, lot, e, key, booking, actor, reason); }
        Entry booking(UUID b) { return new Entry(user, kind, amount, lot, expiresAt, key, b, actor, reason); }
        Entry by(UUID a, String r) { return new Entry(user, kind, amount, lot, expiresAt, key, booking, a, r); }
    }

    private static OffsetDateTime ts(Instant i) { return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC); }

    /** Instant now at Postgres precision, as chrono's Utc::now() is bound (microseconds kept by the column). */
    private static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MICROS); }

    /** False when the key was already written (a retry), so callers never double-count. */
    static boolean append(JdbcClient conn, Entry e) {
        return Sql.on(conn, """
                INSERT INTO points_ledger (id, user_id, kind, amount, lot_id, expires_at, booking_id, idempotency_key, actor_id, reason)
                         VALUES ($1, $2, $3, $4, COALESCE($5, $1), $6, $7, $8, $9, $10) ON CONFLICT (idempotency_key) DO NOTHING""",
                malkkeum.api.core.RequestId.uuidV7(), e.user(), e.kind(), e.amount(), e.lot(), ts(e.expiresAt()), e.booking(), e.key(), e.actor(), e.reason())
                .update() == 1;
    }

    static void lockUser(JdbcClient conn, UUID user) { Sql.on(conn, "SELECT id FROM users WHERE id = $1 FOR UPDATE", user).query((rs, n) -> 0).list(); }

    /** Every lot the user has ever been issued, with what has been consumed from it so far. */
    static List<Lot<UUID>> lots(JdbcClient conn, UUID user) {
        return Sql.on(conn, """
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

    /** Grants points that start their own lot. Keyed, so the same event never pays twice. */
    public static void grant(JdbcClient conn, UUID user, String kind, long amount, String key) {
        if (amount <= 0) return;
        PointsPolicy policy = loadPolicy(conn);
        append(conn, Entry.of(user, kind, amount, key).expires(policy.expiresAt(now())));
    }

    /** Cashback and the one-time welcome grant once a booking is completed and paid in full; repeats are no-ops. */
    public static void onCompleted(JdbcClient conn, UUID booking) {
        PointsPolicy policy = loadPolicy(conn);
        if (!policy.enabled() || !Automation.rewards(conn, booking)) return; // app orders only, never imported or pre-cutover ones
        record B(UUID user, long paid, Long finalPrice, Long listPrice, long discount, boolean completed) {}
        B b = Sql.on(conn, "SELECT user_id, paid_amount, final_price, list_price, discount, status = 3 FROM bookings WHERE id = $1", booking)
                .query((rs, n) -> new B(rs.getObject(1, UUID.class), rs.getLong(2), (Long) rs.getObject(3), (Long) rs.getObject(4), rs.getLong(5), rs.getBoolean(6)))
                .single();
        if (!b.completed() || !Growth.paidInFull(b.paid(), Growth.owedAmount(b.finalPrice(), b.listPrice(), b.discount()).orElse(null))) return;
        // Cashback is on cash paid only; points used to pay are not earned again.
        long spent = netSpent(conn, booking);
        long earned = Points.cashback(new Won(Math.max(b.paid() - spent, 0)), policy.earnBps());
        Instant expires = policy.expiresAt(now());
        if (earned > 0) append(conn, Entry.of(b.user(), "earn", earned, "earn:" + booking).expires(expires).booking(booking));
        grant(conn, b.user(), "welcome", policy.welcomePoints(), "welcome:" + b.user());
    }

    private record Quoted(Split split, List<Lot<UUID>> lots) {}

    private static Quoted quoteLots(JdbcClient conn, UUID user, UUID booking, Won total, long requested) {
        PointsPolicy policy = loadPolicy(conn);
        if (requested > 0 && !policy.enabled()) throw ApiError.conflict("points_disabled");
        boolean already = Sql.on(conn, "SELECT EXISTS (SELECT 1 FROM points_ledger WHERE booking_id = $1 AND kind = 'spend')", booking).query(Boolean.class).single();
        if (already) throw ApiError.conflict("points_already_spent");
        List<Lot<UUID>> owned = lots(conn, user);
        try {
            return new Quoted(Points.splitPayment(total, requested, Points.available(owned, now()), policy.maxUseBps()), owned);
        } catch (PointsError e) {
            throw pointsErr(e);
        }
    }

    /** Checkout preview: validates a points request without debiting it. */
    public static Split quote(JdbcClient conn, UUID user, UUID booking, Won total, long requested) { return quoteLots(conn, user, booking, total, requested).split(); }

    /** Points a booking has paid with and not got back. */
    public static long netSpent(JdbcClient conn, UUID booking) {
        return Sql.on(conn, "SELECT COALESCE(-SUM(amount), 0)::bigint FROM points_ledger WHERE booking_id = $1 AND kind IN ('spend','refund')", booking)
                .query(Long.class).single();
    }

    /** Pays part of a booking total with points inside the caller's transaction; the PG still charges {@code split.pg}. */
    public static Split spend(JdbcClient conn, UUID user, UUID booking, Won total, long requested) {
        lockUser(conn, user);
        Quoted q = quoteLots(conn, user, booking, total, requested);
        if (q.split().points() == 0) return q.split();
        List<Points.Allocation<UUID>> parts;
        try {
            parts = Points.allocate(q.lots(), q.split().points(), now());
        } catch (PointsError e) {
            throw pointsErr(e);
        }
        for (Points.Allocation<UUID> a : parts) {
            append(conn, Entry.of(user, "spend", -a.points(), "spend:" + booking + ":" + a.lot()).lot(a.lot()).booking(booking));
        }
        return q.split();
    }

    /** Gives back spent points in proportion to the cash refunded so far, as fresh lots. Returns the points restored now. */
    public static long reverseSpend(JdbcClient conn, UUID booking, long refunded, long paid) {
        record Spent(UUID user, long spent) {}
        var found = Sql.on(conn, "SELECT user_id, (-SUM(amount))::bigint FROM points_ledger WHERE booking_id = $1 AND kind = 'spend' GROUP BY user_id", booking)
                .query((rs, n) -> new Spent(rs.getObject(1, UUID.class), rs.getLong(2))).optional();
        if (found.isEmpty()) return 0;
        UUID user = found.get().user();
        long spent = found.get().spent();
        long target;
        if (paid <= 0 || refunded >= paid) {
            target = spent;
        } else {
            java.math.BigInteger t = java.math.BigInteger.valueOf(spent).multiply(java.math.BigInteger.valueOf(Math.max(refunded, 0)))
                    .divide(java.math.BigInteger.valueOf(paid));
            target = t.bitLength() < Long.SIZE ? t.longValue() : spent;
        }
        lockUser(conn, user);
        long returned = Sql.on(conn, "SELECT COALESCE(SUM(amount), 0)::bigint FROM points_ledger WHERE booking_id = $1 AND kind = 'refund'", booking)
                .query(Long.class).single();
        long owed = target - returned;
        if (owed <= 0) return 0;
        PointsPolicy policy = loadPolicy(conn);
        append(conn, Entry.of(user, "refund", owed, "refund:" + booking + ":" + target).expires(policy.expiresAt(now())).booking(booking));
        return owed;
    }

    /** One `expire` row per lapsed lot remainder; re-running writes nothing new. The `points` job pass. */
    public static long expireLapsed(JdbcClient db, TransactionTemplate tx) {
        List<UUID> users = db.sql("SELECT DISTINCT user_id FROM points_ledger WHERE amount > 0 AND kind IN " + LOT_KINDS + " AND expires_at <= now()")
                .query(UUID.class).list();
        Instant now = now();
        long written = 0;
        for (UUID user : users) {
            Long n = tx.execute(s -> {
                lockUser(db, user);
                long w = 0;
                for (Points.Allocation<UUID> a : Points.lapsed(lots(db, user), now)) {
                    if (append(db, Entry.of(user, "expire", -a.points(), "expire:" + a.lot()).lot(a.lot()))) w++;
                }
                return w;
            });
            written += n == null ? 0 : n;
        }
        return written;
    }

    /** {@code staff} adds the reason and the staff member behind an adjustment. */
    static Map<String, Object> snapshot(JdbcClient conn, UUID user, boolean staff) {
        PointsPolicy policy = loadPolicy(conn);
        List<Lot<UUID>> owned = lots(conn, user);
        Instant now = now();
        List<Object> entries = Sql.on(conn,
                "SELECT kind, amount, created_at, expires_at, booking_id, reason, actor_id FROM points_ledger WHERE user_id = $1 ORDER BY created_at DESC, id DESC LIMIT $2",
                user, LEDGER_PAGE).query((rs, n) -> {
                    Map<String, Object> e = new HashMap<>();
                    e.put("kind", rs.getString(1));
                    e.put("amount", rs.getLong(2));
                    e.put("at", rs.getObject(3, OffsetDateTime.class).toInstant().toString());
                    OffsetDateTime exp = rs.getObject(4, OffsetDateTime.class);
                    e.put("expires_at", exp == null ? null : exp.toInstant().toString());
                    UUID b = rs.getObject(5, UUID.class);
                    e.put("booking_id", b == null ? null : b.toString());
                    if (staff) {
                        e.put("reason", rs.getString(6));
                        UUID a = rs.getObject(7, UUID.class);
                        e.put("actor_id", a == null ? null : a.toString());
                    }
                    return (Object) e;
                }).list();
        return Json.obj("enabled", policy.enabled(), "balance", Points.available(owned, now), "expiring_soon",
                Points.expiringWithin(owned, now, policy.notifyDays()), "notify_days", policy.notifyDays(), "max_use_bps", policy.maxUseBps(), "entries", entries);
    }

    @GetMapping("/v1/me/points")
    public ResponseEntity<byte[]> myPoints(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        return Http.json(200, snapshot(db, a.id(), false));
    }

    /** The customer's own ledger, newest first; keyset cursor over (created_at, id). */
    @GetMapping("/v1/me/points/ledger")
    public ResponseEntity<byte[]> myLedger(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        Query q = Query.parse(req.getQueryString());
        long limit = Paging.pageLimit(q);
        Paging.TsId c = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        record Row(UUID id, String kind, long amount, Instant at, Instant expiresAt, UUID bookingId) {}
        List<Row> rows = Sql.on(db, """
                SELECT id, kind, amount, created_at AS at, expires_at, booking_id FROM points_ledger
                         WHERE user_id = $1 AND ($2::timestamptz IS NULL OR (created_at, id) < ($2, $3))
                         ORDER BY created_at DESC, id DESC LIMIT $4""", a.id(), ts(c.ts()), c.id(), limit)
                .query((rs, n) -> {
                    OffsetDateTime exp = rs.getObject(5, OffsetDateTime.class);
                    return new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3), rs.getObject(4, OffsetDateTime.class).toInstant(),
                            exp == null ? null : exp.toInstant(), rs.getObject(6, UUID.class));
                }).list();
        return Paging.paged(rows, limit, r -> {
            Map<String, Object> m = new HashMap<>();
            m.put("id", r.id().toString());
            m.put("kind", r.kind());
            m.put("amount", r.amount());
            m.put("at", r.at().toString());
            m.put("expires_at", r.expiresAt() == null ? null : r.expiresAt().toString());
            m.put("booking_id", r.bookingId() == null ? null : r.bookingId().toString());
            return m;
        }, r -> Paging.encodeCursor(RustTime.tsKey(r.at()), r.id().toString()));
    }

    @GetMapping("/v1/admin/growth/points/{user_id}")
    public ResponseEntity<byte[]> userPoints(HttpServletRequest req, @PathVariable("user_id") String userText) {
        guard.admin(req);
        UUID user = AuthRoutes.pathUuid(userText);
        return Http.json(200, snapshot(db, user, true));
    }

    @PutMapping("/v1/admin/growth/points")
    public ResponseEntity<byte[]> putPolicy(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Body.Parsed parsed = Body.struct(req, PointsPolicy.class);
        PointsPolicy p = Body.bind(parsed.node(), PointsPolicy.class);
        parsed.end();
        p.validate();
        Object value = SerdeJson.parse(Serde.MAPPER.writeValueAsString(p));
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()", POLICY_KEY,
                Sql.jsonb(value)).update();
        Ops.audit(db, "staff", a.id(), "points.policy", POLICY_KEY, value);
        return Http.json(200, value);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record AdjustInput(@Req UUID userId, @Req long amount, @Req String reason) {}

    /** Console grant (positive) or deduction (negative, oldest lots first). Always audited, in the same transaction. */
    @PostMapping("/v1/admin/growth/points/adjust")
    @Replayable(nest = "/v1/admin")
    public ResponseEntity<byte[]> adjust(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Body.Parsed parsed = Body.struct(req, AdjustInput.class);
        AdjustInput input = Body.bind(parsed.node(), AdjustInput.class);
        parsed.end();
        if (Auth.liveStaffRole(db, a.id()) != Auth.Role.STAFF_ADMIN) throw ApiError.forbidden();
        String reason = RustStr.trim(input.reason());
        long maxAdjust = SettingsRegistry.getInt(db, cfg, "points_adjust_max");
        if (input.amount() == 0 || Math.abs(input.amount()) > maxAdjust) throw ApiError.badRequest("points_adjust_amount");
        if (reason.isEmpty() || reason.codePointCount(0, reason.length()) > REASON_MAX_CHARS) throw ApiError.badRequest("points_adjust_reason");
        UUID batch = malkkeum.api.core.RequestId.uuidV7();
        tx.executeWithoutResult(s -> {
            lockUser(db, input.userId());
            PointsPolicy policy = loadPolicy(db);
            if (input.amount() > 0) {
                append(db, Entry.of(input.userId(), "grant", input.amount(), "adjust:" + batch).expires(policy.expiresAt(now())).by(a.id(), reason));
            } else {
                List<Points.Allocation<UUID>> parts;
                try {
                    parts = Points.allocate(lots(db, input.userId()), -input.amount(), now());
                } catch (PointsError e) {
                    throw pointsErr(e);
                }
                for (Points.Allocation<UUID> p : parts) {
                    append(db, Entry.of(input.userId(), "deduct", -p.points(), "deduct:" + batch + ":" + p.lot()).lot(p.lot()).by(a.id(), reason));
                }
            }
            Sql.on(db, "INSERT INTO audit_log (actor_role, actor_id, action, target, data) VALUES ('staff', $1, 'points.adjust', $2, $3)", a.id(),
                    input.userId().toString(), Sql.jsonb(Json.obj("amount", input.amount(), "reason", reason))).update();
        });
        return Http.json(200, Json.obj("ok", true));
    }
}
