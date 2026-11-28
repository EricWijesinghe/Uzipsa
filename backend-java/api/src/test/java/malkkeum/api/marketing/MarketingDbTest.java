package malkkeum.api.marketing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.Sms;
import malkkeum.api.integrations.Push;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.realtime.Hub;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.Consents;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The marketing dispatcher, weekly cap, quiet-hour deferral, nudges, reminders and the advertising hold, on a migrated
 * scratch database (TEST_DATABASE_URL). Ports of tests/marketing_db.rs; fixtures are written with SQL (customers and
 * bookings come from other phases' routes), time rules run at fixed instants as in Rust.
 */
class MarketingDbTest {
    /** 2026-11-11 12:00 KST. */
    private static final Instant DAYTIME = Instant.parse("2026-11-11T03:00:00Z");
    /** 2026-11-11 23:30 KST. */
    private static final Instant NIGHT = Instant.parse("2026-11-11T14:30:00Z");
    /** 2026-11-11 22:00 KST. */
    private static final Instant TEN_PM = Instant.parse("2026-11-11T13:00:00Z");
    private static JdbcClient db;
    private static org.springframework.transaction.support.TransactionTemplate tx;
    private static Config cfg;
    private static Marketing marketing;
    private static Notify notify;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("marketing");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        db = o.get().db();
        tx = o.get().tx();
        Map<String, String> env = new HashMap<>(Map.of("DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x", "JWT_SECRET", "jwt-secret-for-tests-0000000000000000",
                "DATA_KEY", "07".repeat(32), "DEV_MODE", "1"));
        cfg = Config.from(env::get);
        Providers p = new Providers(db, cfg);
        Sms sms = new Sms(p, cfg, db);
        notify = new Notify(db, new Hub(db, cfg), new Push(p, db), new SmsOutbox(p, cfg, db, sms), p);
        marketing = new Marketing(db, cfg, sms, notify);
    }

    @BeforeEach
    void clean() {
        TestDb.truncate(db, tx, "marketing_sends, campaigns, notifications, notification_outbox, alert_sends, user_consents, bookings, users, services");
        db.sql("DELETE FROM settings WHERE key LIKE 'reg.%'").update();
        db.sql("INSERT INTO services (code, pricing) VALUES ('studio', '{}'::jsonb)").update();
    }

    private static UUID customer(String phone) { return Sql.on(db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", phone).query(UUID.class).single(); }

    private static void grant(UUID user, boolean granted) {
        Sql.on(db, "INSERT INTO user_consents (user_id, kind, version, granted) VALUES ($1, 'marketing', $2, $3)", user, Consents.CONSENT_VERSION, granted).update();
    }

    private static UUID scheduledPush() {
        return Sql.on(db, "INSERT INTO campaigns (name, channel, title, body, status, scheduled_at) VALUES ('test', 'push', '신규 혜택', '이번 주 할인 안내', 'scheduled', $1) RETURNING id",
                OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1)).query(UUID.class).single();
    }

    private static String campaignStatus(UUID id) { return Sql.on(db, "SELECT status FROM campaigns WHERE id = $1", id).query(String.class).single(); }

    private static String sendStatus(UUID user) {
        return Sql.on(db, "SELECT status FROM marketing_sends WHERE user_id = $1 AND campaign_id IS NOT NULL", user).query(String.class).optional().orElse(null);
    }

    private static void seedSent(UUID user, int n) {
        for (int i = 0; i < n; i++) {
            Sql.on(db, "INSERT INTO marketing_sends (dedupe_key, user_id, channel, status) VALUES ($1, $2, 'push', 'sent')", "seed:" + user + ":" + i, user).update();
        }
    }

    private static UUID booking(UUID user, String number, int status, String visit) {
        return Sql.on(db, "INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status) VALUES ($1, $2, 'studio', '{}'::jsonb, '11680', "
                + visit + ", 10, $3) RETURNING id", number, user, (short) status).query(UUID.class).single();
    }

    @Test
    void campaignReachesConsentedCustomersAndLogsTheRest() {
        UUID yes = customer("01054000001");
        UUID no = customer("01054000002");
        grant(yes, true);
        grant(no, false);
        UUID campaign = scheduledPush();
        assertEquals(1, marketing.dispatchAt(DAYTIME));
        assertEquals("sent", campaignStatus(campaign));
        assertEquals("sent", sendStatus(yes));
        assertEquals("skipped_consent", sendStatus(no));
        Object inbox = SerdeJson.parse(Sql.on(db, "SELECT data::text FROM notifications WHERE owner_id = $1 AND kind = 'marketing.campaign'", yes).query(String.class).single());
        assertTrue(((String) ((Map<?, ?>) inbox).get("title")).startsWith("(광고)"), "advertising push is marked: " + inbox);
    }

    @Test
    void englishSegmentAlsoReachesAccountsOnAnArchivedLanguage() {
        UUID ko = customer("01054000011");
        UUID en = customer("01054000012");
        UUID vi = customer("01054000013");
        for (Object[] c : new Object[][] {{ko, "ko"}, {en, "en"}, {vi, "vi"}}) {
            Sql.on(db, "UPDATE users SET locale = $2 WHERE id = $1", c[0], c[1]).update();
            grant((UUID) c[0], true);
        }
        UUID campaign = scheduledPush();
        Sql.on(db, "UPDATE campaigns SET audience = '[{\"type\":\"language\",\"locale\":\"en\"}]'::jsonb WHERE id = $1", campaign).update();
        marketing.dispatchAt(DAYTIME);
        assertNull(sendStatus(ko));
        assertEquals("sent", sendStatus(en));
        assertEquals("sent", sendStatus(vi), "a stored archived language reads English");
    }

    @Test
    void quietHoursDeferTheCampaignToEightKst() {
        UUID c = customer("01054000003");
        grant(c, true);
        UUID campaign = scheduledPush();
        marketing.dispatchAt(NIGHT);
        assertEquals("scheduled", campaignStatus(campaign), "reopened, not sent");
        Instant resume = Sql.on(db, "SELECT scheduled_at FROM campaigns WHERE id = $1", campaign).query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant()).single();
        assertEquals(Instant.parse("2026-11-11T23:00:00Z"), resume, "2026-11-12 08:00 KST");
        assertNull(sendStatus(c), "nothing recorded during quiet hours");
    }

    @Test
    void weeklyCapSkipsCappedCustomersWithoutRecordingThem() {
        UUID capped = customer("01054000004");
        UUID open = customer("01054000005");
        grant(capped, true);
        grant(open, true);
        seedSent(capped, 2);
        seedSent(open, 1);
        scheduledPush();
        marketing.dispatchAt(DAYTIME);
        assertNull(sendStatus(capped), "capped: no row, so a later pass can still reach them");
        assertEquals("sent", sendStatus(open), "one send left under the cap");
    }

    @Test
    void rebookNudgeIsHeldDuringQuietHours() {
        UUID c = customer("01054000006");
        grant(c, true);
        UUID b = booking(c, "BKN-1", 3, "(now() AT TIME ZONE 'Asia/Seoul')::date - 30");
        String key = "nudge:rebook:" + b + ":" + c + ":push";
        assertEquals(0, marketing.runNudgesAt(NIGHT));
        assertTrue(Sql.on(db, "SELECT status FROM marketing_sends WHERE dedupe_key = $1", key).query(String.class).optional().isEmpty());
        assertEquals(1, marketing.runNudgesAt(DAYTIME));
        assertEquals("sent", Sql.on(db, "SELECT status FROM marketing_sends WHERE dedupe_key = $1", key).query(String.class).single());
    }

    @Test
    void dayBeforeRemindersReachEveryDueVisitAcrossPasses() {
        UUID c = customer("01054000009");
        db.sql("INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status) "
                + "SELECT 'RM' || g, ?, 'studio', '{}'::jsonb, '11680', (now() AT TIME ZONE 'Asia/Seoul')::date + 1, (g % 20 + 8)::smallint, 1 FROM generate_series(1, 600) AS g")
                .param(c).update();
        assertEquals(500, marketing.sendReminders(), "one batch");
        assertEquals(100, marketing.sendReminders(), "claimed visits are skipped in SQL, so the rest are reached");
        assertEquals(600L, db.sql("SELECT count(*) FROM alert_sends WHERE dedupe_key LIKE 'reminder:%'").query(Long.class).single());
        assertEquals(600L, db.sql("SELECT count(*) FROM notification_outbox WHERE kind = 'booking.reminder' AND channel = 'sms'").query(Long.class).single(),
                "no AlimTalk set up: the SMS fallback is queued");
    }

    @Test
    void advertisingNoticeIsHeldInQuietHoursAndStoredAtNoon() {
        UUID c = customer("01054000021");
        grant(c, true);
        notify.notifyAt(Recipient.user(c), "marketing.campaign", "t", "b", Map.of(), TEN_PM);
        assertEquals(0L, Sql.on(db, "SELECT count(*) FROM notifications WHERE owner_id = $1", c).query(Long.class).single(), "no inbox row at 22:00 KST");
        Object[] row = Sql.on(db, "SELECT stored, last_error, next_attempt_at FROM notification_outbox WHERE owner_id = $1 AND kind = 'marketing.campaign'", c)
                .query((rs, n) -> new Object[] {rs.getBoolean(1), rs.getString(2), rs.getObject(3, OffsetDateTime.class).toInstant()}).single();
        assertFalse((Boolean) row[0], "not stored yet");
        assertEquals("quiet_hours", row[1]);
        assertEquals(Instant.parse("2026-11-11T23:00:00Z"), row[2], "held until 08:00 KST");
        notify.notifyAt(Recipient.user(c), "marketing.campaign", "t", "b", Map.of(), DAYTIME);
        assertEquals(1L, Sql.on(db, "SELECT count(*) FROM notifications WHERE owner_id = $1", c).query(Long.class).single(), "stored at 12:00 KST");
    }

    @Test
    void withdrawnConsentDropsTheNoticeAndEnglishCustomersReadEnglish() {
        UUID no = customer("01054000031");
        grant(no, false);
        notify.notifyAt(Recipient.user(no), "marketing.rebook", "다음 청소를 예약해 보세요", "b", Map.of(), DAYTIME);
        assertEquals(0L, Sql.on(db, "SELECT count(*) FROM notification_outbox WHERE owner_id = $1", no).query(Long.class).single(), "settled: deleted");
        UUID en = customer("01054000032");
        Sql.on(db, "UPDATE users SET locale = 'en' WHERE id = $1", en).update();
        grant(en, true);
        notify.notifyAt(Recipient.user(en), "marketing.rebook", "다음 청소를 예약해 보세요", "지난번과 같은 조건으로 빠르게 예약할 수 있어요", Map.of(), DAYTIME);
        Object data = SerdeJson.parse(Sql.on(db, "SELECT data::text FROM notifications WHERE owner_id = $1", en).query(String.class).single());
        assertEquals("Book your next cleaning", ((Map<?, ?>) data).get("title"));
        // The push runs on its own thread; with no device token it settles (deletes) the row, so it is stored or gone.
        assertTrue(List.of(true).containsAll(Sql.on(db, "SELECT stored FROM notification_outbox WHERE owner_id = $1", en).query(Boolean.class).list()),
                "stored before the push");
    }
}
