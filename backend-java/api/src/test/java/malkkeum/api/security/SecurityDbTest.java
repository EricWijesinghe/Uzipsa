package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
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

/** The SQL of lockout, rate limits, tickets, staff epochs, the step-up and owner gates and owner codes on a migrated scratch database (TEST_DATABASE_URL). */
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
        for (String table : List.of("auth_lockouts", "rate_limits", "realtime_tickets", "refresh_tokens", "owner_reset_codes", "idempotency_keys")) {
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

    /** A step-up header for {@code staff} at {@code epoch}, signed with the test secret. */
    private String step(UUID staff, int epoch) { return Auth.issueStepup(cfg.jwtSecret(), staff, epoch); }

    @Test
    void stepUpBelongsToOneActiveAdminAtTheCurrentEpoch() {
        UUID admin = staff("admin", false);
        Auth.Caller caller = new Auth.Caller(admin, Auth.Role.STAFF_ADMIN);
        StepUp.requireRecentStepup(db, cfg, caller, step(admin, 0));
        StepUp.requireRecentStepup(db, cfg, caller, "  " + step(admin, 0) + "	");
        for (String bad : new String[] {null, "", "   ", "x.y.z", step(admin, 1), step(UUID.randomUUID(), 0), "é" + step(admin, 0),
                Auth.issueAccessEpoch(cfg.jwtSecret(), admin, Auth.Role.STAFF_ADMIN, 0), Auth.issueStepup(Codec.utf8("other-secret-other-secret-other-secret"), admin, 0)}) {
            ApiError e = assertThrows(ApiError.class, () -> StepUp.requireRecentStepup(db, cfg, caller, bad), String.valueOf(bad));
            assertEquals("stepup_required", e.code());
            assertEquals(403, e.status());
        }
        UUID other = staff("admin", false);
        assertEquals("stepup_required", assertThrows(ApiError.class, () -> StepUp.requireRecentStepup(db, cfg, new Auth.Caller(other, Auth.Role.STAFF_ADMIN), step(admin, 0))).code(), "another caller's token");
        t.tx().executeWithoutResult(s -> Owner.endSessionsTx(db, admin));
        assertEquals("stepup_required", assertThrows(ApiError.class, () -> StepUp.requireRecentStepup(db, cfg, caller, step(admin, 0))).code(), "dies with the sessions");
        StepUp.requireRecentStepup(db, cfg, caller, step(admin, 1));
        Sql.on(db, "UPDATE staff SET role = 'consultant' WHERE id = $1", admin).update();
        assertEquals("stepup_required", assertThrows(ApiError.class, () -> StepUp.requireRecentStepup(db, cfg, caller, step(admin, 1))).code(), "admins only, read live");
        Sql.on(db, "UPDATE staff SET role = 'admin', active = FALSE WHERE id = $1", admin).update();
        assertEquals("stepup_required", assertThrows(ApiError.class, () -> StepUp.requireRecentStepup(db, cfg, caller, step(admin, 1))).code(), "active only");
    }

    @Test
    void ownerGateChecksRoleAndLiveFlagBeforeTheStepUp() {
        Owner o = new Owner(db, cfg, new Lockout(db), null);
        UUID owner = staff("admin", true);
        UUID plain = staff("admin", false);
        o.requireOwner(new Auth.Caller(owner, Auth.Role.STAFF_ADMIN), step(owner, 0));
        assertEquals("stepup_required", assertThrows(ApiError.class, () -> o.requireOwner(new Auth.Caller(owner, Auth.Role.STAFF_ADMIN), null)).code());
        assertEquals("forbidden", assertThrows(ApiError.class, () -> o.requireOwner(new Auth.Caller(plain, Auth.Role.STAFF_ADMIN), step(plain, 0))).code(),
                "a step-up does not make a non-owner the owner");
        assertEquals("forbidden", assertThrows(ApiError.class, () -> o.requireOwner(new Auth.Caller(plain, Auth.Role.STAFF_ADMIN), null)).code(),
                "a non-owner is refused before any password prompt");
        assertEquals("forbidden", assertThrows(ApiError.class, () -> o.requireOwner(new Auth.Caller(owner, Auth.Role.STAFF_CONSULTANT), step(owner, 0))).code(),
                "the token's role must be admin");
        Sql.on(db, "UPDATE staff SET is_owner = FALSE WHERE id = $1", owner).update();
        assertEquals("forbidden", assertThrows(ApiError.class, () -> o.requireOwner(new Auth.Caller(owner, Auth.Role.STAFF_ADMIN), step(owner, 0))).code(),
                "the flag is read live");
        assertFalse(o.isOwner(plain));
        o.recordFailure(owner, ip);
        assertEquals(List.of("owner-ip:" + ip + "|" + owner, "owner:" + owner), db.sql("SELECT key FROM auth_lockouts ORDER BY key COLLATE \"C\"").query(String.class).list());
    }

    @Test
    void resetCodesStoreOnlyHashesAndTheCliVoidsEarlierOnes() {
        UUID owner = staff("admin", true);
        String first = Owner.issueResetCode(db, t.tx(), owner);
        String second = Owner.issueResetCode(db, t.tx(), owner);
        assertEquals(1L, Sql.on(db, "SELECT count(*) FROM owner_reset_codes WHERE staff_id = $1 AND used_at IS NULL AND expires_at > now() + interval '59 minutes'",
                owner).query(Long.class).single(), "earlier unused codes are voided");
        assertEquals(Owner.codeHash(second), Sql.on(db, "SELECT code_hash FROM owner_reset_codes WHERE used_at IS NULL").query(String.class).single());
        assertFalse(first.equals(second));
        Sql.on(db, "UPDATE staff SET active = FALSE WHERE id = $1", owner).update();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        assertEquals(0, Owner.resetCli(db, t.tx(), new java.io.PrintStream(out, true), new java.io.PrintStream(err, true)));
        String printed = out.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(printed.startsWith("the owner account was inactive and has been reactivated"), printed);
        String code = printed.lines().filter(l -> l.startsWith("reset code: ")).findFirst().orElseThrow().substring("reset code: ".length());
        assertEquals(Owner.codeHash(code), Sql.on(db, "SELECT code_hash FROM owner_reset_codes WHERE used_at IS NULL").query(String.class).single());
        assertTrue(Sql.on(db, "SELECT active FROM staff WHERE id = $1", owner).query(Boolean.class).single());
        db.sql("DELETE FROM owner_reset_codes").update();
        // No developer row (an install from before it): the shell names the first admin, never a consultant.
        Sql.on(db, "UPDATE staff SET is_owner = FALSE").update();
        UUID consultant = staff("consultant", false);
        Sql.on(db, "UPDATE staff SET created_at = now() - interval '1 day' WHERE id = $1", consultant).update();
        out.reset();
        assertEquals(0, Owner.resetCli(db, t.tx(), new java.io.PrintStream(out, true), new java.io.PrintStream(err, true)));
        assertTrue(out.toString(java.nio.charset.StandardCharsets.UTF_8).contains("is now the developer"), out.toString(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(Owner.isOwner(db, owner));
        assertFalse(Owner.isOwner(db, consultant));
        db.sql("DELETE FROM owner_reset_codes").update();
        db.sql("DELETE FROM staff").update();
        assertEquals(1, Owner.resetCli(db, t.tx(), new java.io.PrintStream(out, true), new java.io.PrintStream(err, true)));
        assertTrue(err.toString(java.nio.charset.StandardCharsets.UTF_8).contains("error: no admin account exists yet"));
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
