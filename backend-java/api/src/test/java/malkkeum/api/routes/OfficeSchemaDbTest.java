package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The Phase-1 office tables and columns (migrations 9070-9075) on a migrated scratch database. */
class OfficeSchemaDbTest {
    private static TestDb t;
    private static JdbcClient db;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("office");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
    }

    @BeforeEach
    void clean() {
        TestDb.truncate(db, t.tx(), "booking_events, booking_tags, tags, payouts, settlements, payout_accounts, bookings, contracts, brands, inflow_sources, users, pros");
        db.sql("INSERT INTO services (code, pricing) VALUES ('svc-test', '{}'::jsonb) ON CONFLICT DO NOTHING").update();
    }

    private static UUID booking() {
        UUID user = Sql.on(db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", "010" + (10_000_000 + (long) (Math.random() * 89_999_999)))
                .query(UUID.class).single();
        return Sql.on(db, """
                INSERT INTO bookings (user_id, number, service_code, address, district_code, visit_date, start_hour, status)
                 VALUES ($1, $2, 'svc-test', '{}'::jsonb, '11680', CURRENT_DATE + 3, 10, 0) RETURNING id""",
                user, "B" + UUID.randomUUID().toString().substring(0, 8)).query(UUID.class).single();
    }

    private static void set(UUID booking, String column, Object value) {
        Sql.on(db, "UPDATE bookings SET " + column + " = $2 WHERE id = $1", booking, value).update();
    }

    @Test
    void aRetriedClientOpIsLoggedOnce() {
        UUID b = booking();
        long first = BookingEvents.append(db, b, "progress", null, "arrived", "member", null, "op-1", Map.of("lat", 37.5));
        assertEquals(first, BookingEvents.append(db, b, "progress", null, "arrived", "member", null, "op-1", Map.of()));
        long other = BookingEvents.append(db, b, "status", "0", "1", "staff", null, null, Map.of());
        assertNotEquals(first, other, "events without an op id are always written");
        assertEquals(2L, Sql.on(db, "SELECT count(*) FROM booking_events WHERE booking_id = $1", b).query(Long.class).single());
        assertThrows(RuntimeException.class, () -> BookingEvents.append(db, b, "teleport", null, null, "staff", null, null, Map.of()));
        ApiError reused = assertThrows(ApiError.class, () -> BookingEvents.append(db, booking(), "progress", null, "arrived", "member", null, "op-1", Map.of()));
        assertEquals("client_op_reused", reused.code(), "another booking never gets this event's id back");
        assertThrows(ApiError.class, () -> BookingEvents.append(db, b, "progress", null, "arrived", "member", UUID.randomUUID(), "op-1", Map.of()),
                "nor does another actor");
    }

    @Test
    void anEventKnowsItsTransactionSoASyncCanWaitForOlderOnes() {
        long id = BookingEvents.append(db, booking(), "status", "0", "1", "staff", null, null, Map.of());
        assertEquals(Boolean.TRUE, Sql.on(db, "SELECT tx_id < pg_snapshot_xmin(pg_current_snapshot()) FROM booking_events WHERE id = $1", id)
                .query(Boolean.class).single(), "a committed event is visible to a sync");
    }

    @Test
    void newBookingsKeepTheirDefaultsAndTheOfficeChecksHold() {
        UUID b = booking();
        assertEquals(Map.of("extra_amount", 0L, "version", 0),
                db.sql("SELECT extra_amount, version FROM bookings").query((rs, n) -> Map.of("extra_amount", rs.getLong(1), "version", rs.getInt(2))).single());
        assertDoesNotThrow(() -> set(b, "stage", "deposit_guided"));
        assertThrows(RuntimeException.class, () -> set(b, "stage", "teleported"));
        assertThrows(RuntimeException.class, () -> set(b, "house_state", "haunted"));
        assertThrows(RuntimeException.class, () -> set(b, "time_slot", "midnight"));
        assertThrows(RuntimeException.class, () -> set(b, "balance_collect", "cash"));
        assertThrows(RuntimeException.class, () -> set(b, "legal_dong_code", "11680"));
        assertThrows(RuntimeException.class, () -> set(b, "intake_token_hash", "short"));
        assertThrows(RuntimeException.class, () -> set(b, "brand_id", 999_999L));
        long brand = db.sql("INSERT INTO brands (name) VALUES ('B') RETURNING id").query(Long.class).single();
        assertDoesNotThrow(() -> set(b, "brand_id", brand));
        String token = "a".repeat(64);
        set(b, "intake_token_hash", token);
        assertThrows(RuntimeException.class, () -> set(booking(), "intake_token_hash", token), "one token opens one booking");
    }

    @Test
    void leaderHeldCashNeverWaitsForAPayout() {
        UUID pro = db.sql("INSERT INTO pros (name) VALUES ('Leader') RETURNING id").query(UUID.class).single();
        String insert = "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, state, settle_kind) VALUES ($1, $2, 100, 10, 90, $3, $4)";
        assertThrows(RuntimeException.class, () -> Sql.on(db, insert, pro, booking(), "pending", "leader_collected").update());
        assertDoesNotThrow(() -> Sql.on(db, insert, pro, booking(), "offset", "leader_collected").update());
        assertDoesNotThrow(() -> Sql.on(db, insert, pro, booking(), "pending", "office_collected").update());
        assertThrows(RuntimeException.class, () -> Sql.on(db, insert, pro, booking(), "pending", "wallet").update());
        assertEquals("toss", Sql.on(db, "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, state) VALUES ($1, $2, 100, 10, 90, 'pending') RETURNING settle_kind",
                pro, booking()).query(String.class).single(), "existing writers get the Toss kind");
    }

    @Test
    void aPayoutRunOverMixedKindsPaysTossAndOfficeCashOnly() {
        UUID pro = db.sql("INSERT INTO pros (name) VALUES ('Leader') RETURNING id").query(UUID.class).single();
        Sql.on(db, "INSERT INTO payout_accounts (pro_id, bank, account_enc, account_last4, holder, verified_at) VALUES ($1, 'b', 'enc', '6789', 'h', now())", pro).update();
        String insert = "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, state, settle_kind, payout_date) VALUES ($1, $2, 100, 10, $3, $4, $5, CURRENT_DATE)";
        Sql.on(db, insert, pro, booking(), 90L, "pending", "toss").update();
        Sql.on(db, insert, pro, booking(), 90L, "pending", "office_collected").update();
        Sql.on(db, insert, pro, booking(), -30L, "offset", "leader_collected").update();
        assertEquals(1, Sql.on(db, PayoutRoutes.CREATE_SQL, java.time.LocalDate.now(), "manual").query(UUID.class).list().size());
        assertEquals(180L, db.sql("SELECT amount FROM payouts").query(Long.class).single(), "leader-held cash is never paid out");
        assertEquals(1L, db.sql("SELECT count(*) FROM settlements WHERE payout_id IS NULL").query(Long.class).single());
        assertThrows(RuntimeException.class, () -> Sql.on(db, insert, pro, booking(), -1L, "pending", "toss").update(),
                "only leader-held cash may leave the office owed money");
        assertThrows(RuntimeException.class, () -> Sql.on(db, insert, pro, booking(), 80L, "pending", "office_collected").update(),
                "office-collected net is still gross - fee + tip");
    }

    @Test
    void tagsOnlyNameKnownRoles() {
        assertThrows(RuntimeException.class, () -> db.sql("INSERT INTO tags (name, visible_roles) VALUES ('x', '{customer}')").update());
        long tag = db.sql("INSERT INTO tags (name, visible_roles) VALUES ('VIP', '{admin,team_leader}') RETURNING id").query(Long.class).single();
        UUID b = booking();
        Sql.on(db, "INSERT INTO booking_tags (booking_id, tag_id) VALUES ($1, $2)", b, tag).update();
        assertThrows(RuntimeException.class, () -> Sql.on(db, "INSERT INTO booking_tags (booking_id, tag_id) VALUES ($1, $2)", b, tag).update());
    }
}
