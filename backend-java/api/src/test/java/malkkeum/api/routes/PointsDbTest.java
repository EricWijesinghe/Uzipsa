package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.MoneyDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.domain.Won;
import malkkeum.domain.points.Points;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/points.rs — the ledger cases (earn then spend, refund returns points once and in proportion, expiry, the
 * append-only guarantee) on a migrated scratch database. Bookings are SQL fixtures (the booking routes belong to another
 * slice); the checkout-spend cases run with the checkout slice; the console adjustment runs in the contract suite.
 */
class PointsDbTest {
    private static MoneyDb m;

    @BeforeAll
    static void open() throws Exception {
        Optional<MoneyDb> o = MoneyDb.open("j7b_points");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        m = o.get();
    }

    @BeforeEach
    void fresh() {
        m.reset();
        m.seedCatalog();
        Sql.on(m.db, "INSERT INTO settings (key, value) VALUES ('points_policy', $1) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                Sql.jsonb(Json.obj("enabled", true, "earn_bps", 1000L, "welcome_points", 0L, "referral_points", 0L, "expiry_days", 365L, "notify_days", 30L,
                        "max_use_bps", 10000L))).update();
    }

    private UUID book(MoneyDb.Customer c, int days) {
        return Sql.on(m.db, """
                INSERT INTO bookings (user_id, number, service_code, address, district_code, visit_date, start_hour, status, list_price, discount, paid_amount)
                         VALUES ($1, $2, 'studio', '{}'::jsonb, '11680', $3, 9, 1, 52000, 0, 52000) RETURNING id""",
                c.user(), "BK-" + UUID.randomUUID().toString().substring(0, 8), MoneyDb.kstToday().plusDays(days)).query(UUID.class).single();
    }

    private long balance(MoneyDb.Customer c) { return (Long) PointsRoutes.snapshot(m.db, c.user(), false).get("balance"); }

    private void grant(UUID user, long amount, String key) { PointsRoutes.grant(m.db, user, "grant", amount, key); }

    @Test
    void earnThenSpendTakesPointsBeforeThePg() {
        var c = m.customer("010-6100-0001");
        UUID id = book(c, 10);
        PointsRoutes.onCompleted(m.db, id);
        assertEquals(0, balance(c), "no earn before completion is paid");
        grant(c.user(), 20_000, "seed:1");
        Points.Split split = m.tx.execute(s -> PointsRoutes.spend(m.db, c.user(), id, new Won(52_000), 10_000));
        assertEquals(List.of(10_000L, new Won(42_000)), List.of(split.points(), split.pg()));
        assertEquals(10_000, balance(c));
        ApiError again = assertThrows(ApiError.class, () -> m.tx.execute(s -> PointsRoutes.spend(m.db, c.user(), id, new Won(52_000), 5_000)));
        assertEquals("points_already_spent", again.code(), "a booking can be paid with points only once");
        assertEquals(10_000, balance(c));
    }

    @Test
    void completedPaidBookingEarnsCashbackOnCashOnly() {
        var c = m.customer("010-6100-0005");
        UUID id = book(c, 10);
        grant(c.user(), 2_000, "seed:5");
        m.tx.execute(s -> PointsRoutes.spend(m.db, c.user(), id, new Won(52_000), 2_000));
        Sql.on(m.db, "UPDATE bookings SET status = 3 WHERE id = $1", id).update();
        PointsRoutes.onCompleted(m.db, id);
        PointsRoutes.onCompleted(m.db, id);
        // 10% of the 50,000 paid in cash; the 2,000 points are not earned again, and a repeat writes nothing.
        assertEquals(5_000, balance(c));
    }

    @Test
    void refundReturnsSpentPointsOnce() {
        var c = m.customer("010-6100-0002");
        UUID id = book(c, 10);
        grant(c.user(), 8_000, "seed:2");
        m.tx.execute(s -> PointsRoutes.spend(m.db, c.user(), id, new Won(52_000), 8_000));
        assertEquals(0, balance(c));
        assertEquals(8_000, PointsRoutes.reverseSpend(m.db, id, 52_000, 52_000));
        assertEquals(0, PointsRoutes.reverseSpend(m.db, id, 52_000, 52_000), "already returned, no second lot");
        assertEquals(8_000, balance(c));
    }

    @Test
    void partialRefundReturnsPointsInProportion() {
        var c = m.customer("010-6100-0009");
        UUID id = book(c, 11);
        grant(c.user(), 8_000, "seed:9");
        m.tx.execute(s -> PointsRoutes.spend(m.db, c.user(), id, new Won(52_000), 8_000));
        assertEquals(2_000, PointsRoutes.reverseSpend(m.db, id, 13_000, 52_000));
        assertEquals(0, PointsRoutes.reverseSpend(m.db, id, 13_000, 52_000));
        assertEquals(6_000, PointsRoutes.reverseSpend(m.db, id, 52_000, 52_000));
        assertEquals(8_000, balance(c));
    }

    @Test
    void lapsedLotsExpireOnceAndStopCounting() {
        var c = m.customer("010-6100-0003");
        Sql.on(m.db, """
                INSERT INTO points_ledger (id, user_id, kind, amount, lot_id, expires_at, idempotency_key)
                         VALUES ($1, $2, 'earn', 3000, $1, now() - interval '1 day', 'test:old')""", UUID.randomUUID(), c.user()).update();
        grant(c.user(), 1_000, "test:fresh");
        assertEquals(1_000, balance(c), "lapsed lot is not spendable even before the sweep");
        assertEquals(1, PointsRoutes.expireLapsed(m.db, m.tx));
        assertEquals(0, PointsRoutes.expireLapsed(m.db, m.tx), "idempotent");
        assertEquals(1_000, balance(c));
    }

    @Test
    void ledgerRowsAreAppendOnly() {
        var c = m.customer("010-6100-0004");
        grant(c.user(), 500, "test:immutable");
        assertThrows(RuntimeException.class, () -> m.db.sql("UPDATE points_ledger SET amount = 999999").update(), "UPDATE must be refused");
        assertThrows(RuntimeException.class, () -> m.db.sql("DELETE FROM points_ledger").update(), "DELETE must be refused");
        assertEquals(500, balance(c));
    }

    @Test
    void quoteRefusesOverBalanceCapAndDisabledProgramme() {
        var c = m.customer("010-6100-0012");
        grant(c.user(), 5_000, "seed:12");
        assertEquals("points_insufficient", assertThrows(ApiError.class, () -> PointsRoutes.quote(m.db, c.user(), null, new Won(52_000), 5_001)).code());
        assertEquals("points_non_positive", assertThrows(ApiError.class, () -> PointsRoutes.quote(m.db, c.user(), null, new Won(52_000), -1)).code());
        assertEquals(400, assertThrows(ApiError.class, () -> PointsRoutes.quote(m.db, c.user(), null, new Won(52_000), -1)).status());
        m.db.sql("UPDATE settings SET value = jsonb_set(value, '{max_use_bps}', to_jsonb(500::bigint)) WHERE key = 'points_policy'").update();
        ApiError cap = assertThrows(ApiError.class, () -> PointsRoutes.quote(m.db, c.user(), null, new Won(52_000), 5_000));
        assertEquals(List.of(409, "points_over_cap"), List.of(cap.status(), cap.code()));
        m.db.sql("UPDATE settings SET value = jsonb_set(value, '{enabled}', 'false') WHERE key = 'points_policy'").update();
        assertEquals("points_disabled", assertThrows(ApiError.class, () -> PointsRoutes.quote(m.db, c.user(), null, new Won(52_000), 1)).code());
        assertEquals(new Points.Split(0, new Won(52_000)), PointsRoutes.quote(m.db, c.user(), null, new Won(52_000), 0));
    }

    @Test
    void snapshotShowsExpiringSoonAndHidesStaffNotesFromTheCustomer() {
        var c = m.customer("010-6100-0016");
        Sql.on(m.db, """
                INSERT INTO points_ledger (id, user_id, kind, amount, lot_id, expires_at, idempotency_key, actor_id, reason)
                         VALUES ($1, $2, 'grant', 700, $1, now() + interval '10 days', 'test:soon', $1, 'note')""", UUID.randomUUID(), c.user()).update();
        Map<String, Object> mine = PointsRoutes.snapshot(m.db, c.user(), false);
        assertEquals(List.of(700L, 700L, 30L, 10000L, true), List.of(mine.get("balance"), mine.get("expiring_soon"), mine.get("notify_days"),
                mine.get("max_use_bps"), mine.get("enabled")));
        @SuppressWarnings("unchecked")
        Map<String, Object> e = ((List<Map<String, Object>>) mine.get("entries")).get(0);
        assertTrue(!e.containsKey("reason") && !e.containsKey("actor_id"), e.toString());
        @SuppressWarnings("unchecked")
        Map<String, Object> staff = ((List<Map<String, Object>>) PointsRoutes.snapshot(m.db, c.user(), true).get("entries")).get(0);
        assertEquals("note", staff.get("reason"));
    }
}
