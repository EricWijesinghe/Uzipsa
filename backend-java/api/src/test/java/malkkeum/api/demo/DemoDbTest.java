package malkkeum.api.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.seed.Seed;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Demo sample data over a migrated Postgres: load fills every table it writes, clear returns each table to its
 * pre-load count, real rows survive both, and load refuses over real bookings unless forced. Ports of tests/demo.rs.
 */
class DemoDbTest {
    /** Every table demo load writes (CLEAR_ORDER). */
    private static final List<String> TOUCHED = List.of("users", "user_identities", "addresses", "payment_methods", "coupons", "pros", "team_members",
            "partner_prefs", "payout_accounts", "staff", "refresh_tokens", "otp_codes", "bookings", "payments", "checkouts", "quotes", "completion_reports",
            "settlements", "reviews", "chat_threads", "chat_messages", "notifications", "push_tokens", "audit_log", "content_items", "uploads");
    private static JdbcClient db;
    private static TransactionTemplate tx;
    @TempDir
    Path dir;
    private Config cfg;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("demo");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        db = o.get().db();
        tx = o.get().tx();
    }

    @BeforeEach
    void clean() throws Exception {
        Map<String, String> env = new HashMap<>(Map.of("DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x", "JWT_SECRET", "jwt-secret-for-tests-0000000000000000",
                "DATA_KEY", "07".repeat(32), "DEV_MODE", "1", "UPLOAD_DIR", dir.toString()));
        cfg = Config.from(env::get);
        TestDb.truncate(db, tx, "demo_rows, " + String.join(", ", TOUCHED) + ", services, user_consents");
        db.sql("DELETE FROM settings WHERE key = 'business'").update();
        Seed.run(db, cfg);
    }

    private List<Long> counts() {
        List<Long> out = new ArrayList<>();
        for (String t : TOUCHED) out.add(db.sql("SELECT count(*) FROM " + t).query(Long.class).single());
        return out;
    }

    private long registry() { return db.sql("SELECT count(*) FROM demo_rows").query(Long.class).single(); }

    @Test
    void loadFillsEveryTouchedTableAndClearRestoresCounts() {
        List<Long> before = counts();
        Demo.Report report = Demo.load(db, tx, cfg, false);
        assertFalse(report.tables().isEmpty());
        List<Long> after = counts();
        for (int i = 0; i < TOUCHED.size(); i++) assertTrue(after.get(i) > 0, TOUCHED.get(i) + " is empty after demo load");
        assertTrue(Files.exists(dir.resolve(Demo.PLACEHOLDER_FILE)), "placeholder photo written");
        assertEquals(Demo.DemoError.Kind.ALREADY_LOADED, assertThrows(Demo.DemoError.class, () -> Demo.load(db, tx, cfg, true)).kind());
        assertFalse(Demo.clear(db, tx, cfg).tables().isEmpty());
        assertEquals(before, counts(), "every touched table is back to its pre-load count");
        assertEquals(0, registry());
        assertFalse(Files.exists(dir.resolve(Demo.PLACEHOLDER_FILE)), "placeholder photo removed");
    }

    @Test
    void loadRefusesOverRealBookingsUnlessForced() {
        UUID u = Sql.on(db, "INSERT INTO users (phone) VALUES ('01050000301') RETURNING id").query(UUID.class).single();
        Sql.on(db, "INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status) VALUES ('R1', $1, 'studio', '{}'::jsonb, '11680', CURRENT_DATE + 10, 10, 1)",
                u).update();
        Demo.DemoError e = assertThrows(Demo.DemoError.class, () -> Demo.load(db, tx, cfg, false));
        assertEquals(Demo.DemoError.Kind.REAL_DATA, e.kind());
        assertTrue(e.getMessage().contains("(1 bookings, 0 payments)"), e.getMessage());
        assertEquals(0, registry(), "nothing written when refused");
    }

    @Test
    void realRowsSurviveLoadAndClear() {
        UUID u = Sql.on(db, "INSERT INTO users (phone) VALUES ('01050000401') RETURNING id").query(UUID.class).single();
        Sql.on(db, "INSERT INTO addresses (user_id, kind, label, road_address, detail, district_code, size_pyeong) VALUES ($1, 'home', '집', '서울 강남구 테헤란로 1', '1', '11680', 20)",
                u).update();
        Demo.load(db, tx, cfg, false);
        Demo.clear(db, tx, cfg);
        assertEquals(1L, Sql.on(db, "SELECT count(*) FROM users WHERE id = $1 AND name = ''", u).query(Long.class).single(), "real customer untouched");
        assertEquals(1L, Sql.on(db, "SELECT count(*) FROM addresses WHERE user_id = $1", u).query(Long.class).single());
    }

    private static Object business() { return Json.setting(db, "business"); }

    @Test
    void loadAddsAFakeBusinessProfileAndClearRemovesOnlyThat() {
        Demo.load(db, tx, cfg, false);
        Object b = business();
        assertEquals("다해", Json.str(b, "name"));
        assertEquals("000-00-00000", Json.str(b, "company", "registration_no"));
        assertTrue(Json.str(b, "company", "hosting_provider").contains("예시"));
        assertTrue(Json.str(b, "support_email").endsWith(".invalid"));
        Demo.clear(db, tx, cfg);
        assertNull(business(), "untouched demo profile is removed");
        db.sql("INSERT INTO settings (key, value) VALUES ('business', '{\"name\": \"우리집청소\"}'::jsonb)").update();
        Demo.load(db, tx, cfg, false);
        Demo.clear(db, tx, cfg);
        assertEquals("우리집청소", Json.str(business(), "name"));
    }

    @Test
    void demoDepositMessagesCarryThePaidAmount() {
        Demo.load(db, tx, cfg, false);
        List<Long> amounts = db.sql("SELECT (body->'params'->>'amount')::bigint FROM chat_messages WHERE kind = 'system' AND body->>'code' = 'deposit_paid'")
                .query(Long.class).list();
        assertFalse(amounts.isEmpty(), "the demo has paid quote deposits");
        assertTrue(amounts.stream().allMatch(a -> a != null && a > 0), amounts.toString());
    }

    @Test
    void demoSignInCustomerHasAUsableCouponAndHomeContent() {
        Demo.load(db, tx, cfg, false);
        long usable = db.sql("""
                SELECT count(*) FROM coupons k JOIN users u ON u.id = k.user_id
                         WHERE u.phone = '01000000001' AND k.used_booking_id IS NULL AND k.service_code IS NULL
                           AND k.issued_at <= now() AND k.expires_at > now() + interval '7 days'""").query(Long.class).single();
        assertTrue(usable >= 1);
        assertEquals("15,000원", db.sql("SELECT body->'card'->'value'->>'ko' FROM content_items WHERE kind = 'banner' AND link = 'coupons' AND jsonb_exists(body, 'card')")
                .query(String.class).single());
        assertEquals(1L, db.sql("SELECT count(*) FROM content_items WHERE kind = 'tip' AND slug = 'manager-training' AND active").query(Long.class).single());
    }

    private long activeBanners() { return db.sql("SELECT count(*) FROM content_items WHERE kind = 'banner' AND active").query(Long.class).single(); }

    @Test
    void demoHidesTheSeedWelcomeBannerAndClearBringsItBack() {
        assertEquals(1, activeBanners(), "a real install has the seed welcome banner");
        Demo.load(db, tx, cfg, false);
        assertEquals(1L, db.sql("SELECT count(*) FROM content_items WHERE kind = 'banner' AND active AND (link = 'coupons' OR body->>'link' = 'coupons')")
                .query(Long.class).single(), "one welcome banner in the carousel with demo data");
        Demo.clear(db, tx, cfg);
        assertEquals(1, activeBanners(), "clear shows the seed banner again");
        assertEquals(0L, db.sql("SELECT count(*) FROM content_items WHERE jsonb_exists(body, 'demo_hidden')").query(Long.class).single());
    }
}
