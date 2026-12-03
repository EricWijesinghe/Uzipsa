package malkkeum.api.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Passwords;
import malkkeum.api.seed.Seed;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Store-review accounts: written only on a demo install (demo kit, nothing real), never on a live one. */
class DemoReviewDbTest {
    private static final String TABLES = "demo_rows, users, user_identities, addresses, payment_methods, coupons, pros, team_members, partner_prefs, "
            + "payout_accounts, staff, refresh_tokens, otp_codes, bookings, payments, checkouts, quotes, completion_reports, settlements, reviews, "
            + "chat_threads, chat_messages, notifications, push_tokens, audit_log, content_items, uploads, services, user_consents";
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
        TestDb.truncate(db, tx, TABLES);
        db.sql("DELETE FROM settings WHERE key IN ('business', 'team_review_account')").update();
        Seed.run(db, cfg);
    }

    private long deskRows() { return Sql.on(db, "SELECT count(*) FROM staff WHERE email = $1", DemoReview.DESK_EMAIL).query(Long.class).single(); }

    private boolean teamOn() { return db.sql("SELECT EXISTS (SELECT 1 FROM settings WHERE key = 'team_review_account')").query(Boolean.class).single(); }

    private void assertRefusedAndUntouched() {
        assertEquals(Demo.DemoError.Kind.REAL_DATA, assertThrows(Demo.DemoError.class, () -> DemoReview.seed(db, tx, cfg)).kind());
        assertEquals(0, deskRows(), "no desk account");
        assertFalse(teamOn(), "no team review login");
        assertEquals(0L, Sql.on(db, "SELECT count(*) FROM pros WHERE phone = $1", DemoReview.TEAM_PHONE).query(Long.class).single(), "no demo crew");
    }

    @Test
    void refusesWithoutTheDemoKit() {
        assertRefusedAndUntouched();
    }

    @Test
    void refusesOnALiveInstallWithARealCustomer() {
        Sql.on(db, "INSERT INTO users (phone) VALUES ('01050000501')").update();
        Demo.load(db, tx, cfg, false);
        assertRefusedAndUntouched();
    }

    @Test
    void refusesOnALiveInstallWithARealBooking() {
        Demo.load(db, tx, cfg, false);
        UUID u = db.sql("SELECT u.id FROM users u JOIN demo_rows d ON d.tbl = 'users' AND d.row_key = u.id::text LIMIT 1").query(UUID.class).single();
        Sql.on(db, "INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status) VALUES ('R9', $1, 'studio', '{}'::jsonb, '11680', CURRENT_DATE + 10, 10, 1)",
                u).update();
        assertRefusedAndUntouched();
    }

    @Test
    void refusesWhenARealStaffAccountHoldsTheDeskEmail() {
        Demo.load(db, tx, cfg, false);
        Sql.on(db, "INSERT INTO staff (email, name, password_hash, role) VALUES ($1, 'real', 'x', 'admin')", DemoReview.DESK_EMAIL).update();
        assertEquals(Demo.DemoError.Kind.REAL_DATA, assertThrows(Demo.DemoError.class, () -> DemoReview.seed(db, tx, cfg)).kind());
        assertEquals("admin", Sql.on(db, "SELECT role FROM staff WHERE email = $1", DemoReview.DESK_EMAIL).query(String.class).single(), "real row untouched");
        assertFalse(teamOn());
    }

    @Test
    void demoInstallGetsBothAccountsRerunRotatesAndClearRemovesTheDeskAccount() {
        Demo.load(db, tx, cfg, false);
        DemoReview.Accounts a = DemoReview.seed(db, tx, cfg);
        Object[] row = Sql.on(db, "SELECT role, active, password_hash FROM staff WHERE email = $1", a.deskEmail())
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getBoolean(2), rs.getString(3)}).single();
        assertEquals("consultant", row[0], "desk reviewer is a consultant, never an admin");
        assertTrue((Boolean) row[1]);
        assertTrue(Passwords.verifyPassword(a.deskPassword(), (String) row[2]));
        assertTrue(a.teamCode().matches("[0-9]{6}"));
        assertTrue(teamOn());
        assertTrue(Sql.on(db, "SELECT demo FROM pros WHERE phone = $1 AND kind = 'crew'", a.teamPhone()).query(Boolean.class).single());

        DemoReview.Accounts b = DemoReview.seed(db, tx, cfg);
        assertEquals(1, deskRows(), "rerun reuses the desk account");
        assertNotEquals(a.deskPassword(), b.deskPassword(), "rerun gives a new password");
        String hash = Sql.on(db, "SELECT password_hash FROM staff WHERE email = $1", b.deskEmail()).query(String.class).single();
        assertFalse(Passwords.verifyPassword(a.deskPassword(), hash), "old password stops working");

        Demo.clear(db, tx, cfg);
        assertEquals(0, deskRows(), "demo clear removes the desk reviewer");
        assertFalse(teamOn(), "demo clear turns off the team review login it made");
    }

    @Test
    void demoClearKeepsADeveloperSetTeamReviewLogin() {
        Demo.load(db, tx, cfg, false);
        db.sql("INSERT INTO settings (key, value) VALUES ('team_review_account', '{\"phone\":\"01000099009\"}'::jsonb)").update();
        Demo.clear(db, tx, cfg);
        assertTrue(teamOn(), "a review login on another number is the developer's, not the demo kit's");
    }
}
