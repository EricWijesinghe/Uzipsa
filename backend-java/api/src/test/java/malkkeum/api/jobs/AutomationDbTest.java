package malkkeum.api.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.Push;
import malkkeum.api.integrations.Sms;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.marketing.Marketing;
import malkkeum.api.realtime.Hub;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.BookingMoney;
import malkkeum.api.routes.BookingRow;
import malkkeum.api.routes.Bookings;
import malkkeum.api.routes.Consents;
import malkkeum.api.routes.Consult;
import malkkeum.api.routes.GrowthRoutes;
import malkkeum.api.routes.PointsRoutes;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The automation guard (migration 9030) on a migrated scratch database: a fixture of imported bookings, each shaped so
 * one job would act on it, goes through every job and customer notice path and nothing touches it (no case, no queued
 * text or push, no inbox row, no cancel or completion, no points). The same rows as app bookings then do trigger each
 * job, which proves the fixture is live and the guard is what held it.
 */
class AutomationDbTest {
    /** 2026-11-11 12:00 KST: outside the advertising quiet hours. */
    private static final Instant DAYTIME = Instant.parse("2026-11-11T03:00:00Z");
    private static TestDb t;
    private static JdbcClient db;
    private static Config cfg;
    private static Notify notify;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("automation");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
        cfg = Config.from(BookingJobsDbTest.ENV::get);
        Providers p = new Providers(db, cfg);
        notify = new Notify(db, new Hub(db, cfg), new Push(p, db), new SmsOutbox(p, cfg, db, new Sms(p, cfg, db)), p);
    }

    @BeforeEach
    void clean() {
        TestDb.truncate(db, t.tx(), "cases, notifications, notification_outbox, alert_sends, marketing_sends, user_consents, points_ledger, referrals, audit_log, bookings, users, pros");
        db.sql("DELETE FROM settings WHERE key LIKE 'reg.%' OR key = 'referral_offer'").update();
        db.sql("INSERT INTO services (code, pricing) VALUES ('studio', '{}'::jsonb) ON CONFLICT DO NOTHING").update();
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('points_policy', $1) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                Sql.jsonb(Json.obj("enabled", true, "earn_bps", 1000L, "welcome_points", 0L, "referral_points", 0L, "expiry_days", 365L, "notify_days", 30L,
                        "max_use_bps", 10000L))).update();
    }

    private static UUID customer() {
        UUID u = Sql.on(db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", "010" + (10_000_000 + (long) (Math.random() * 89_999_999))).query(UUID.class).single();
        Sql.on(db, "INSERT INTO user_consents (user_id, kind, version, granted) VALUES ($1, 'marketing', $2, true)", u, Consents.CONSENT_VERSION).update();
        return u;
    }

    /** One booking for its own customer (a later booking of the same customer would stop the nudges). */
    private static UUID booking(int status, boolean withPro, LocalDate visit, int hour, Long price, long paid, String payDue) {
        UUID pro = withPro ? Sql.on(db, "INSERT INTO pros (status) VALUES ('verified') RETURNING id").query(UUID.class).single() : null;
        return Sql.on(db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, pro_id,
                                      list_price, final_price, paid_amount, pay_due_at)
                 VALUES ('T' || substr(md5(random()::text), 1, 10), $1, 'studio', '{}'::jsonb, '11680', $2, $3, $4, $5, $6, $6, $7, now() + $8::interval)
                 RETURNING id""", customer(), visit, (short) hour, (short) status, pro, price, paid, payDue).query(UUID.class).single();
    }

    private static long count(String sql, Object... args) { return Sql.on(db, sql, args).query(Long.class).single(); }

    private static boolean deadlineMissing(UUID id) {
        return Sql.on(db, "SELECT pay_due_at IS NULL FROM bookings WHERE id = $1", id).query(Boolean.class).single();
    }

    private static short status(UUID id) { return Sql.on(db, "SELECT status FROM bookings WHERE id = $1", id).query(Short.class).single(); }

    /** Consult with a cancel that only records what the rules picked (the real cancel is the cancel tests' concern). */
    private static Consult consult(List<UUID> cancelled) {
        TransactionTemplate tx = t.tx();
        Bookings recording = new Bookings(db, tx, cfg, notify, (BookingMoney) null, null, null) {
            @Override
            public void applyCancelAs(BookingRow b, Long refundCap, BookingMoney.Actor actor, SystemCancel why) { cancelled.add(b.id()); }
        };
        return new Consult(db, tx, cfg, notify, recording, null, null, null);
    }

    /** Every customer-facing trace a job can leave. */
    private static long traces() {
        return count("SELECT (SELECT count(*) FROM cases) + (SELECT count(*) FROM notification_outbox) + (SELECT count(*) FROM notifications)"
                + " + (SELECT count(*) FROM alert_sends) + (SELECT count(*) FROM marketing_sends) + (SELECT count(*) FROM points_ledger)");
    }

    @Test
    void importedBookingsTriggerNoJobAndTheSameRowsAsAppBookingsDo() {
        LocalDate today = BookingJobsDbTest.todayKst();
        UUID noShow = booking(2, true, today.minusDays(1), 0, 50_000L, 50_000, null);
        UUID reminder = booking(1, false, today.plusDays(1), 9, 50_000L, 50_000, null);
        UUID rebook = booking(3, false, today.minusDays(30), 9, 50_000L, 50_000, null);
        UUID lapsed = booking(0, false, today.plusDays(5), 9, 50_000L, 0, "-1 hour");
        db.sql("UPDATE bookings SET created_at = now() - interval '36 hours' WHERE id = ?").param(lapsed).update();
        UUID unpriced = booking(0, false, today.minusDays(1), 9, null, 0, null);
        UUID paidVisit = booking(1, false, today.minusDays(1), 9, 50_000L, 50_000, "-2 days");
        UUID noDeadline = booking(0, false, today.plusDays(5), 9, 50_000L, 0, null);
        db.sql("UPDATE bookings SET channel = 'import'").update();
        Map<UUID, Short> before = Map.of(noShow, (short) 2, reminder, (short) 1, rebook, (short) 3, lapsed, (short) 0, unpriced, (short) 0, paidVisit, (short) 1);

        Noshow noshow = new Noshow(db, t.tx(), cfg, notify);
        Marketing marketing = new Marketing(db, cfg, new Sms(new Providers(db, cfg), cfg, db), notify);
        List<UUID> cancelled = new ArrayList<>();
        Consult rules = consult(cancelled);

        assertEquals(0L, noshow.scan(), "no no-show case");
        assertEquals(0, marketing.sendReminders(), "no day-before reminder");
        assertEquals(0, marketing.runNudgesAt(DAYTIME), "no rebook or quote nudge");
        assertEquals(0, rules.expirePaymentRequests(), "no payment-request expiry");
        assertEquals(0, rules.closeStaleRequests(), "no stale-request close");
        assertEquals(0, rules.autoCompleteVisits(), "no next-day completion");
        PointsRoutes.onCompleted(db, rebook);
        notify.notify(Recipient.user(BookingRow.load(db, reminder).userId()), "booking.status", "예약 상태가 바뀌었어요", "T", Json.obj("booking_id", reminder.toString()));
        Notify.Queued q = notify.enqueue(Recipient.user(BookingRow.load(db, rebook).userId()), "booking.completed", "청소가 끝났어요", "T",
                Json.obj("booking_id", rebook.toString()));
        notify.deliver(q, Instant.now());
        assertEquals(0L, traces(), "no case, outbox row, inbox row, claim, marketing send or points");
        assertTrue(cancelled.isEmpty(), "nothing cancelled");
        before.forEach((id, s) -> assertEquals(s, status(id), "status unchanged"));
        assertTrue(deadlineMissing(noDeadline), "no deadline backfilled");

        db.sql("UPDATE bookings SET channel = 'app'").update();
        assertEquals(1L, noshow.scan());
        assertEquals(1, marketing.sendReminders());
        assertEquals(2, marketing.runNudgesAt(DAYTIME));
        assertEquals(1, rules.expirePaymentRequests());
        assertEquals(1, rules.closeStaleRequests());
        assertEquals(List.of(lapsed, unpriced), cancelled);
        assertEquals(1, rules.autoCompleteVisits());
        assertEquals((short) 3, status(paidVisit));
        assertFalse(deadlineMissing(noDeadline), "deadline backfilled");
        assertEquals(1L, count("SELECT count(*) FROM points_ledger WHERE booking_id = $1", paidVisit), "completion earns points");
        assertTrue(count("SELECT count(*) FROM notification_outbox") > 0, "customer notices are queued");
    }

    @Test
    void anOldSystemsBookingWaitsForItsCutoverAndPhoneOrdersEarnNoRewards() {
        LocalDate today = BookingJobsDbTest.todayKst();
        UUID id = booking(2, true, today.minusDays(1), 0, 50_000L, 50_000, null);
        db.sql("UPDATE bookings SET channel = 'phone', source_system = 'brain'").update();
        Noshow noshow = new Noshow(db, t.tx(), cfg, notify);
        assertFalse(Automation.allowed(db, id));
        assertEquals(0L, noshow.scan(), "brain still owns it");
        UUID admin = UUID.randomUUID();
        SettingsRegistry.saveGroup(db, t.tx(), cfg, "cutover", admin, Map.of(Automation.cutoverKey("cleanus"), true, Automation.cutoverKey("brain"), false));
        assertEquals(0L, noshow.scan(), "a switch that is off, or another system's, hands nothing over");
        SettingsRegistry.saveGroup(db, t.tx(), cfg, "cutover", admin, Map.of(Automation.cutoverKey("brain"), true));
        assertEquals(3L, count("SELECT count(*) FROM audit_log WHERE action = 'settings.update' AND target LIKE 'feature.cutover.%'"), "every flip is audited");
        assertTrue(Automation.allowed(db, id));
        assertEquals(1L, noshow.scan(), "after brain's cutover the job runs");
        assertFalse(Automation.rewards(db, id), "a phone order earns no points or referral reward");
        db.sql("UPDATE bookings SET channel = 'app', source_system = NULL").update();
        assertTrue(Automation.rewards(db, id));
        assertTrue(Automation.allowed(db, UUID.randomUUID()), "an unknown id is not held");
    }

    @Test
    void aBookingImportedAfterTheRulePickedItIsLeftByTheRealCancel() {
        LocalDate today = BookingJobsDbTest.todayKst();
        UUID moved = booking(0, false, today.plusDays(5), 9, 50_000L, 0, "-1 hour");
        UUID stays = booking(0, false, today.plusDays(5), 9, 50_000L, 0, "-1 hour");
        db.sql("UPDATE bookings SET created_at = now() - interval '36 hours'").update();
        Providers p = new Providers(db, cfg);
        Bookings racing = new Bookings(db, t.tx(), cfg, notify, new BookingMoney(db, p, new Refunds(db, p, t.tx())), null, null) {
            @Override
            public void applyCancelAs(BookingRow b, Long refundCap, BookingMoney.Actor actor, SystemCancel why) {
                // The import lands between the rule's pick and the cancel's lock: only the re-check can see it.
                if (b.id().equals(moved)) db.sql("UPDATE bookings SET channel = 'import' WHERE id = ?").param(moved).update();
                super.applyCancelAs(b, refundCap, actor, why);
            }
        };
        assertEquals(1, new Consult(db, t.tx(), cfg, notify, racing, null, null, null).expirePaymentRequests());
        assertEquals((short) 0, status(moved), "the re-check under the lock leaves the imported booking");
        assertEquals((short) -1, status(stays), "the app booking is cancelled for real");
    }

    @Test
    void aNoticeWhoseBookingCannotBeCheckedIsHeldOutsideATransactionAndFailsTheTransactionInsideOne() {
        UUID id = booking(1, false, BookingJobsDbTest.todayKst().plusDays(1), 9, 50_000L, 50_000, null);
        UUID user = BookingRow.load(db, id).userId();
        Map<String, Object> data = Json.obj("booking_id", id.toString());
        JdbcClient down = JdbcClient.create(new DriverManagerDataSource("jdbc:unreachable:automation"));
        Providers p = new Providers(db, cfg);
        Notify cut = new Notify(down, new Hub(db, cfg), new Push(p, db), new SmsOutbox(p, cfg, db, new Sms(p, cfg, db)), p);
        assertDoesNotThrow(() -> cut.enqueue(Recipient.user(user), "booking.status", "t", "b", data), "held, so nothing is written to the broken database");
        boolean[] rethrown = {false};
        try {
            t.tx().executeWithoutResult(s -> {
                try {
                    db.sql("SELECT 1 / 0").query(Integer.class).single();
                } catch (RuntimeException e) {
                    // The failed statement aborts the transaction, as a broken check would.
                }
                try {
                    notify.enqueue(Recipient.user(user), "booking.status", "t", "b", data);
                } catch (RuntimeException e) {
                    rethrown[0] = true;
                    throw e;
                }
            });
        } catch (RuntimeException e) {
            // Rolled back, as expected.
        }
        assertTrue(rethrown[0], "inside a transaction the failed check is rethrown, not reported as held");
    }

    @Test
    void anImportedPaidBookingPaysNoReferralRewardOrPointsOnCompletion() {
        UUID id = booking(3, false, BookingJobsDbTest.todayKst().minusDays(1), 9, 50_000L, 50_000, null);
        UUID friend = BookingRow.load(db, id).userId();
        Sql.on(db, "INSERT INTO referrals (referred_user_id, referrer_id, referred_phone) VALUES ($1, $2, $3)", friend, customer(), "010-0000-" + id.toString().substring(0, 4)).update();
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('referral_offer', $1)", Sql.jsonb(Json.obj("enabled", true, "amount", 5_000L))).update();
        db.sql("UPDATE bookings SET channel = 'import'").update();
        GrowthRoutes.rewardInOwnTx(db, t.tx(), id);
        assertEquals(0L, count("SELECT count(*) FROM points_ledger") + count("SELECT count(*) FROM referrals WHERE state = 'rewarded'"), "no reward, no points");
        db.sql("UPDATE bookings SET channel = 'app'").update();
        GrowthRoutes.rewardInOwnTx(db, t.tx(), id);
        assertEquals(1L, count("SELECT count(*) FROM referrals WHERE state = 'rewarded'"), "the app booking pays the referral");
    }
}
