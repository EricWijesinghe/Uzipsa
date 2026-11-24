package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.RealtimeTicket;
import malkkeum.api.routes.Setup;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The SQL of lockout, rate limits, tickets, staff epochs and owner codes on a migrated scratch database (TEST_DATABASE_URL). */
class SecurityDbTest {
    static final Map<String, String> ENV = Map.of(
            "DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x",
            "JWT_SECRET", "jwt-secret-for-tests-0000000000000000",
            "DATA_KEY", "07".repeat(32));
    private static TestDb t;
    private static JdbcClient db;
    private static Config cfg;
    private final Ip ip = Ip.parse("203.0.113.9").orElseThrow();

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("security");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
        cfg = Config.from(ENV::get);
    }

    @BeforeEach
    void clean() {
        for (String table : List.of("auth_lockouts", "rate_limits", "realtime_tickets", "refresh_tokens", "staff_recovery_codes", "owner_reset_codes", "idempotency_keys")) {
            db.sql("DELETE FROM " + table).update();
        }
        db.sql("DELETE FROM staff").update();
    }

    private UUID staff(String role, boolean owner) {
        UUID id = UUID.randomUUID();
        Sql.on(db, "INSERT INTO staff (id, email, name, password_hash, role, is_owner) VALUES ($1, $2, 'S', 'x', $3, $4)",
                id, id + "@x.test", role, owner).update();
        return id;
    }

    @Test
    void pairKeyLocksAfterFiveFailuresAndSuccessClearsIt() {
        Lockout l = new Lockout(db);
        List<Lockout.Key> keys = Lockout.keys("otp", ip, "01012345678");
        for (int i = 0; i < 4; i++) assertFalse(l.failure(keys), "inside the free budget");
        l.check(keys);
        assertTrue(l.failure(keys), "fifth failure sets a lock");
        assertEquals(429, assertThrows(ApiError.class, () -> l.check(keys)).status());
        Duration left = l.lockedFor(keys).orElseThrow();
        assertTrue(left.toSeconds() > 25 && left.toSeconds() <= 30, left.toString());
        l.success(keys);
        l.check(keys);
        assertEquals(Optional.empty(), l.lockedFor(keys));
    }

    @Test
    void staffAccountKeyOnlyDelays() {
        Lockout l = new Lockout(db);
        List<Lockout.Key> keys = Lockout.keys("staff", ip, "a@x.test");
        Lockout.Key account = keys.get(1);
        for (int i = 0; i < Lockout.ACCOUNT_FREE_FAILURES; i++) l.failure(List.of(account));
        l.check(keys); // the staff account key does not refuse
        db.sql("UPDATE auth_lockouts SET locked_until = now() + interval '200 milliseconds'").update();
        long start = System.nanoTime();
        l.delay(keys);
        assertTrue(System.nanoTime() - start >= 100_000_000L, "held while the account key is locked");
    }

    @Test
    void sharedRateWindowCountsAndResets() {
        assertEquals(1, RateLimit.windowHits(db, "auth:" + ip, RateLimit.WINDOW));
        assertEquals(2, RateLimit.windowHits(db, "auth:" + ip, RateLimit.WINDOW));
        db.sql("UPDATE rate_limits SET window_start = now() - interval '61 seconds'").update();
        assertEquals(1, RateLimit.windowHits(db, "auth:" + ip, RateLimit.WINDOW), "a new window starts");
    }

    @Test
    void ticketsAreSingleUseAndDieWithTheSession() {
        UUID customer = UUID.randomUUID();
        Map<String, Object> issued = RealtimeTicket.issueTicket(db, new Auth.CallerEpoch(new Auth.Caller(customer, Auth.Role.CUSTOMER), 0));
        assertEquals(30L, issued.get("expires_in"));
        String ticket = (String) issued.get("ticket");
        assertEquals(401, assertThrows(ApiError.class, () -> RealtimeTicket.redeem(db, ticket)).status(), "no signed-in device");
        Auth.OpaqueToken refresh = Auth.newRefreshToken();
        Sql.on(db, "INSERT INTO refresh_tokens (token_hash, subject, role, expires_at, family_id) VALUES ($1, $2, 'customer', now() + interval '1 day', $3)", refresh.hash(), customer, UUID.randomUUID()).update();
        String again = (String) RealtimeTicket.issueTicket(db, new Auth.CallerEpoch(new Auth.Caller(customer, Auth.Role.CUSTOMER), 0)).get("ticket");
        assertEquals(customer, RealtimeTicket.consumeTicket(db, again).id());
        assertThrows(ApiError.class, () -> RealtimeTicket.redeem(db, again), "single use");

        UUID admin = staff("admin", false);
        String staffTicket = (String) RealtimeTicket.issueTicket(db, new Auth.CallerEpoch(new Auth.Caller(admin, Auth.Role.STAFF_ADMIN), 0)).get("ticket");
        t.tx().executeWithoutResult(s -> Owner.endSessionsTx(db, admin));
        assertEquals(Optional.of(1), Auth.staffEpoch(db, admin));
        assertEquals(0L, db.sql("SELECT count(*) FROM realtime_tickets").query(Long.class).single(), "sign-out everywhere drops tickets");
        String fresh = (String) RealtimeTicket.issueTicket(db, new Auth.CallerEpoch(new Auth.Caller(admin, Auth.Role.STAFF_ADMIN), 0)).get("ticket");
        assertThrows(ApiError.class, () -> RealtimeTicket.redeem(db, fresh), "issued at an old epoch");
        assertThrows(ApiError.class, () -> RealtimeTicket.redeem(db, staffTicket));
    }

    @Test
    void staffTokensDieWhenTheEpochMovesAndLiveRoleIsRead() {
        UUID admin = staff("admin", false);
        List<byte[]> keys = Auth.jwtKeys(cfg);
        String token = Auth.issueAccessEpoch(cfg.jwtSecret(), admin, Auth.Role.STAFF_ADMIN, 0);
        assertEquals(admin, Auth.verifyAccessLive(db, keys, token).id());
        Sql.on(db, "UPDATE staff SET session_epoch = 2 WHERE id = $1", admin).update();
        assertEquals(401, assertThrows(ApiError.class, () -> Auth.verifyAccessLive(db, keys, token)).status());
        String unknownStaff = Auth.issueAccessEpoch(cfg.jwtSecret(), UUID.randomUUID(), Auth.Role.STAFF_ADMIN, 5);
        assertEquals(5, Auth.verifyAccessLiveEpoch(db, keys, unknownStaff).epoch(), "a missing staff row keeps the old behaviour");
        assertEquals(Auth.Role.STAFF_ADMIN, Auth.liveStaffRole(db, admin));
        UUID consultant = staff("consultant", false);
        assertEquals(403, assertThrows(ApiError.class, () -> Auth.liveAdmin(db, consultant)).status());
        Sql.on(db, "UPDATE staff SET active = FALSE WHERE id = $1", consultant).update();
        assertEquals(401, assertThrows(ApiError.class, () -> Auth.liveStaffRole(db, consultant)).status());
    }

    @Test
    void ownerTotpIsCheckedBurntOnceAndCountsFailures() {
        UUID owner = staff("admin", true);
        byte[] secret = Totp.newSecret();
        Owner o = new Owner(db, cfg, new Lockout(db));
        Auth.Caller caller = new Auth.Caller(owner, Auth.Role.STAFF_ADMIN);
        String code = String.format("%06d", Totp.codeAt(secret, Math.floorDiv(Instant.now().getEpochSecond(), Totp.STEP_SECS)));
        assertEquals("second_factor_required", assertThrows(ApiError.class, () -> o.verifyOwner(caller, code, ip, false)).code());
        Sql.on(db, "UPDATE staff SET totp_secret = $2, totp_enabled_at = now() WHERE id = $1", owner,
                Crypto.encrypt(cfg.dataKey(), Crypto.Aad.STAFF_TOTP, Totp.encodeSecret(secret))).update();
        assertEquals("recovery_unconfirmed", assertThrows(ApiError.class, () -> o.verifyOwner(caller, code, ip, true)).code());
        assertEquals("totp_invalid", assertThrows(ApiError.class, () -> o.verifyOwner(caller, "000000".equals(code) ? "111111" : "000000", ip, false)).code());
        assertTrue(db.sql("SELECT count(*) FROM auth_lockouts").query(Long.class).single() > 0, "failure counted");
        o.verifyOwner(caller, " " + code + " ", ip, false);
        assertEquals(0L, db.sql("SELECT count(*) FROM auth_lockouts").query(Long.class).single(), "success clears the owner keys");
        assertEquals("totp_reused", assertThrows(ApiError.class, () -> o.verifyOwner(caller, code, ip, false)).code());
        assertEquals(403, assertThrows(ApiError.class, () -> o.verifyOwner(new Auth.Caller(owner, Auth.Role.STAFF_CONSULTANT), code, ip, false)).status());
        assertTrue(o.isOwner(owner));
        assertFalse(o.isOwner(staff("admin", false)));
    }

    @Test
    void recoveryAndResetCodesStoreOnlyHashes() {
        UUID owner = staff("admin", true);
        List<String> codes = t.tx().execute(s -> Owner.insertRecoveryCodes(db, owner));
        assertEquals(Owner.RECOVERY_CODE_COUNT, codes.size());
        assertEquals(1, Sql.on(db, "UPDATE staff_recovery_codes SET used_at = now() WHERE staff_id = $1 AND code_hash = $2 AND used_at IS NULL",
                owner, Owner.codeHash(codes.get(0).toLowerCase())).update());
        String first = Owner.issueResetCode(db, t.tx(), owner);
        String second = Owner.issueResetCode(db, t.tx(), owner);
        assertEquals(1L, Sql.on(db, "SELECT count(*) FROM owner_reset_codes WHERE staff_id = $1 AND used_at IS NULL AND expires_at > now() + interval '59 minutes'",
                owner).query(Long.class).single(), "earlier unused codes are voided");
        assertEquals(Owner.codeHash(second), Sql.on(db, "SELECT code_hash FROM owner_reset_codes WHERE used_at IS NULL").query(String.class).single());
        assertFalse(first.equals(second));
    }

    @Test
    void setupCodeIsStoredOnlyWithoutRealStaff() {
        db.sql("DELETE FROM settings WHERE key = 'setup_code'").update();
        Setup.ensureSetupCode(db, Optional.of("ABCD23456789"), Optional.of(5L));
        assertEquals(Optional.of("{\"at\": 5, \"code\": \"ABCD23456789\"}"),
                db.sql("SELECT value::text FROM settings WHERE key = 'setup_code'").query(String.class).optional());
        db.sql("DELETE FROM settings WHERE key = 'setup_code'").update();
        staff("admin", false);
        Setup.ensureSetupCode(db, Optional.of("ABCD23456789"), Optional.of(5L));
        assertEquals(Optional.empty(), db.sql("SELECT value::text FROM settings WHERE key = 'setup_code'").query(String.class).optional(), "real staff exists: no code");
    }
}
