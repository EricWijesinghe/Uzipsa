package malkkeum.api.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.Push;
import malkkeum.api.integrations.Sms;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.security.Auth;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The hub, sockets' session checks, the notification outbox and the text outbox on a migrated scratch database
 * (TEST_DATABASE_URL). Ports of realtime.rs tests (staff and customer socket sessions), tests/text_outbox.rs (all but the
 * OTP route case, which is in the contract suite, and the ops_alerts rule, which lands with ops_alerts), tests/jobs.rs
 * (push_provider_error..., a_failing_notification_insert...: notify called directly, the booking routes come later) and
 * tests/marketing_db.rs (advertising_notice_is_held_in_quiet_hours_and_stored_at_noon). The NOTIFY round trip runs two
 * hubs (two nodes) on one database.
 */
class RealtimeDbTest {
    private static final String PHONE = "01012345678";
    private static TestDb t;
    private static JdbcClient db;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("realtime");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
    }

    @BeforeEach
    void clean() {
        for (String table : List.of("notification_outbox", "notifications", "push_tokens", "refresh_tokens", "realtime_events", "ops_failures", "ops_health")) {
            db.sql("DELETE FROM " + table).update();
        }
        db.sql("DELETE FROM staff").update();
    }

    /** One node's beans, live mode unless {@code dev}; {@code extra} env adds Solapi keys and the like. */
    private record Node(Config cfg, Providers providers, SmsOutbox texts, Hub hub, Notify notifier) {}

    private static Node node(boolean dev, Map<String, String> extra) {
        Map<String, String> env = new HashMap<>(Map.of("DATABASE_URL", t.url(), "JWT_SECRET", "jwt-secret-for-tests-0000000000000000", "DATA_KEY", "07".repeat(32)));
        if (dev) env.put("DEV_MODE", "1");
        env.putAll(extra);
        Config cfg;
        try {
            cfg = Config.from(env::get);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        Providers p = new Providers(db, cfg);
        Sms sms = new Sms(p, cfg, db);
        SmsOutbox texts = new SmsOutbox(p, cfg, db, sms);
        Hub hub = new Hub(db, cfg);
        hub.startPublisher();
        return new Node(cfg, p, texts, hub, new Notify(db, hub, new Push(p, db), texts, p));
    }

    /** A customer with a fresh phone (users rows stay: consents are append-only and reference them). */
    private static UUID customer() {
        String phone = "010" + String.format("%08d", (System.nanoTime() / 1000) % 100_000_000);
        return Sql.on(db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", phone).query(UUID.class).single();
    }

    private static long count(String sql, Object... args) { return Sql.on(db, sql, args).query(Long.class).single(); }

    // ---------------------------------------------------------------- sockets (realtime.rs tests)

    @Test
    void staffSocketStopsBeingCurrentOnceItsSessionsEnd() {
        UUID id = db.sql("INSERT INTO staff (email, name, password_hash, role) VALUES ('socket@test.local', 'Socket', 'x', 'admin') RETURNING id").query(UUID.class).single();
        Socket.Live s = new Socket.Live(new Auth.CallerEpoch(new Auth.Caller(id, Auth.Role.STAFF_ADMIN), 0), db, null);
        assertTrue(s.stillCurrent());
        Sql.on(db, "UPDATE staff SET session_epoch = session_epoch + 1 WHERE id = $1", id).update();
        assertFalse(s.stillCurrent(), "sign-out everywhere must close the socket");
    }

    @Test
    void customerSocketLivesAsLongAsASignedInDevice() {
        UUID id = UUID.randomUUID();
        Sql.on(db, "INSERT INTO refresh_tokens (token_hash, subject, role, expires_at, family_id) VALUES ('h', $1, 'customer', now() + interval '1 day', $1)", id).update();
        Socket.Live s = new Socket.Live(new Auth.CallerEpoch(new Auth.Caller(id, Auth.Role.CUSTOMER), 0), db, null);
        assertTrue(s.stillCurrent());
        Sql.on(db, "UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1", id).update();
        assertFalse(s.stillCurrent(), "sign-out everywhere, deletion or removal closes the socket");
    }

    // ---------------------------------------------------------------- cross-node bus

    private static Hub.Event next(BlockingQueue<Hub.Event> q) throws InterruptedException {
        Hub.Event e = q.poll(10, TimeUnit.SECONDS);
        assertNotNull(e, "event in time");
        return e;
    }

    @Test
    void anotherNodesEventsArriveInlineAndStoredAndOwnEchoesDoNot() throws Exception {
        Node a = node(true, Map.of());
        Node b = node(true, Map.of());
        BlockingQueue<Hub.Event> atA = new LinkedBlockingQueue<>();
        BlockingQueue<Hub.Event> atB = new LinkedBlockingQueue<>();
        a.hub().subscribe(atA::add);
        b.hub().subscribe(atB::add);
        b.hub().spawnListener();
        a.hub().spawnListener();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!(a.hub().isListening() && b.hub().isListening()) && System.nanoTime() < deadline) Thread.sleep(20);
        assertTrue(a.hub().isListening() && b.hub().isListening());

        UUID u = UUID.randomUUID();
        a.hub().send(Recipient.user(u), "chat.read", Json.obj("thread_id", "t1"));
        assertEquals("chat.read", next(atA).kind(), "local delivery first");
        Hub.Event got = next(atB);
        assertEquals(Recipient.user(u), got.to());
        assertEquals("{\"type\":\"chat.read\",\"data\":{\"thread_id\":\"t1\"}}", got.frame());

        // Over 7000 bytes: the payload goes through realtime_events and only its id is notified.
        String big = "가".repeat(3000);
        b.hub().send(Recipient.STAFF, "chat.message", Json.obj("text", big));
        assertEquals("chat.message", next(atB).kind());
        Hub.Event far = next(atA);
        assertEquals(big, Json.str(far.data(), "text"));
        assertEquals(1, count("SELECT count(*) FROM realtime_events"));
        Thread.sleep(300);
        assertTrue(atA.isEmpty() && atB.isEmpty(), "no echo of a node's own events");
        a.hub().drain();
        b.hub().drain();
    }

    // ---------------------------------------------------------------- text outbox (tests/text_outbox.rs)

    private static long insertSms(int attempts) {
        return Sql.on(db, """
                INSERT INTO notification_outbox (kind, title, body, data, channel, phone, attempts, next_attempt_at)
                         VALUES ('booking.status', '', 'hello', '{}', 'sms', '01012345678', $1, now()) RETURNING id""", attempts).query(Long.class).single();
    }

    private static Object[] stateOf(long id) {
        return Sql.on(db, "SELECT attempts, last_error, dead_at IS NOT NULL FROM notification_outbox WHERE id = $1", id)
                .query((rs, n) -> new Object[] {rs.getInt(1), rs.getString(2), rs.getBoolean(3)}).single();
    }

    private static double secsUntilNext(long id) {
        return Sql.on(db, "SELECT extract(epoch FROM next_attempt_at - now())::float8 FROM notification_outbox WHERE id = $1", id).query(Double.class).single();
    }

    private static void makeDue(long id, int attempts) { Sql.on(db, "UPDATE notification_outbox SET attempts = $2, next_attempt_at = now() WHERE id = $1", id, attempts).update(); }

    @Test
    void aFailedTextBacksOffThenDeadLettersAndAlertsTheOwner() {
        Node s = node(false, Map.of());
        long id = insertSms(0);
        assertEquals(1, s.texts().pass());
        assertEquals(List.of(1, "sms_failed", false), List.of(stateOf(id)));
        double first = secsUntilNext(id);
        assertTrue(first >= 55 && first <= 65, "the first retry waits a minute: " + first);

        makeDue(id, 1);
        assertEquals(1, s.texts().pass());
        double second = secsUntilNext(id);
        assertTrue(second >= 115 && second <= 125, "the backoff doubles: " + second);

        // Attempt eight fails: the row is dead-lettered, kept for inspection and reported to the owner.
        makeDue(id, 7);
        assertEquals(1, s.texts().pass());
        assertEquals(List.of(8, "sms_failed", true), List.of(stateOf(id)));
        assertEquals(1, SmsOutbox.revivableCount(db), "the console counts it");
        assertEquals(1, count("SELECT count(*) FROM ops_failures WHERE integration = 'sms_dead_letter' AND at > now() - interval '60 minutes'"));
        assertEquals(0, s.texts().pass(), "a dead text is not tried again");
    }

    @Test
    void reviveSendsRecentDeadTextsAgainButNotOldOnes() {
        Node s = node(false, Map.of());
        long recent = insertSms(8);
        long old = insertSms(8);
        Sql.on(db, "UPDATE notification_outbox SET dead_at = now(), last_error = 'sms_failed', next_attempt_at = now() + interval '1 day' WHERE id IN ($1, $2)", recent, old).update();
        Sql.on(db, "UPDATE notification_outbox SET created_at = now() - interval '4 days' WHERE id = $1", old).update();

        assertEquals(1, SmsOutbox.revivableCount(db), "the card counts only what a resend would send");
        assertEquals(1, SmsOutbox.revive(db));
        assertEquals(0, SmsOutbox.revivableCount(db), "nothing left to resend: the card hides the button");
        assertEquals(java.util.Arrays.asList(0, null, false), java.util.Arrays.asList(stateOf(recent)), "fresh attempts, due now");
        assertEquals(List.of(8, "sms_failed", true), List.of(stateOf(old)), "a days-old text stays dead");
        assertEquals(1, s.texts().pass(), "the job tries the revived text");
    }

    private static final Map<String, String> SOLAPI = Map.of("SOLAPI_API_KEY", "key", "SOLAPI_API_SECRET", "secret", "SMS_SENDER", "0212345678", "ALIMTALK_PF_ID", "PF1");

    @Test
    void alimtalkIsQueuedOnlyWhenItsTemplateAndChannelAreConfigured() {
        SmsOutbox.Message msg = new SmsOutbox.Message.Alimtalk("booking.status", "brand", "title", "body");
        // Nothing configured in live mode: refused, no row at all.
        Node none = node(false, Map.of());
        org.junit.jupiter.api.Assertions.assertThrows(Sms.SmsError.class, () -> none.texts().enqueue(Optional.empty(), PHONE, "booking.status", msg));
        assertEquals(0, count("SELECT count(*) FROM notification_outbox"));

        long plain = node(false, SOLAPI).texts().enqueue(Optional.empty(), PHONE, "booking.status", msg);
        assertEquals(List.of("sms", "title\nbody"), Sql.on(db, "SELECT channel, body FROM notification_outbox WHERE id = $1", plain)
                .query((rs, n) -> List.of(rs.getString(1), rs.getString(2))).single(), "no template: SMS with both lines");

        Map<String, String> withTemplate = new HashMap<>(SOLAPI);
        withTemplate.put("ALIMTALK_TEMPLATES", "{\"booking.status\":\"TPL1\"}");
        long ata = node(false, withTemplate).texts().enqueue(Optional.empty(), PHONE, "booking.status", msg);
        assertEquals(List.of("alimtalk", "{\"brand\": \"brand\", \"template\": \"booking.status\"}"),
                Sql.on(db, "SELECT channel, data::text FROM notification_outbox WHERE id = $1", ata).query((rs, n) -> List.of(rs.getString(1), rs.getString(2))).single());
    }

    @Test
    void liveWithoutSolapiRefusesAPlainTextAndQueuesNothing() {
        Node s = node(false, Map.of());
        org.junit.jupiter.api.Assertions.assertThrows(Sms.SmsError.class, () -> s.texts().send(Optional.empty(), PHONE, "team.invite", new SmsOutbox.Message.Text("hi")));
        assertEquals(0, count("SELECT count(*) FROM notification_outbox"), "a text that was never sent is not queued or counted");
    }

    @Test
    void devWithoutSolapiQueuesAPlainTextSoTheFakeLogGetsIt() {
        Node s = node(true, Map.of());
        long id = s.texts().enqueue(Optional.empty(), PHONE, "team.invite", new SmsOutbox.Message.Text("hi"));
        assertEquals(List.of("sms", "hi"), Sql.on(db, "SELECT channel, body FROM notification_outbox WHERE id = $1", id).query((rs, n) -> List.of(rs.getString(1), rs.getString(2))).single());
        assertEquals(1, s.texts().pass(), "the attempt runs and logs the text");
        assertEquals(0, count("SELECT count(*) FROM notification_outbox"), "delivered in dev: the row is removed");
    }

    // ---------------------------------------------------------------- notification outbox

    private static long inbox(UUID owner, String kind) { return count("SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = $2", owner, kind); }

    private static boolean outboxFailed(UUID owner, String code, long want) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (count("SELECT count(*) FROM notification_outbox WHERE owner_id = $1 AND last_error = $2", owner, code) == want) return true;
            Thread.sleep(50);
        }
        return false;
    }

    private static boolean drained(UUID owner) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (count("SELECT count(*) FROM notification_outbox WHERE owner_id = $1", owner) == 0) return true;
            Thread.sleep(50);
        }
        return false;
    }

    private static int retryFailed(Node n, String code) {
        Sql.on(db, "UPDATE notification_outbox SET next_attempt_at = now() WHERE last_error = $1", code).update();
        return n.notifier().outboxPass();
    }

    private static void grant(UUID user, String kind) {
        Sql.on(db, "INSERT INTO user_consents (user_id, kind, version, granted) VALUES ($1, $2, $3, true)", user, kind, malkkeum.api.routes.Consents.CONSENT_VERSION).update();
    }

    @Test
    void pushProviderErrorIsRecordedAndRetriedWithoutASecondInboxRow() throws Exception {
        UUID c = customer();
        grant(c, "overseas_transfer");
        Sql.on(db, "INSERT INTO push_tokens (token, owner_role, owner_id, platform) VALUES ('tok-wp3', 'customer', $1, 'ios')", c).update();
        node(false, Map.of()).notifier().notify(Recipient.user(c), "booking.status", "예약 상태가 바뀌었어요", "B-1", Json.obj("status", 3L));
        assertEquals(1, inbox(c, "booking.status"), "the inbox row is there at once");
        assertTrue(outboxFailed(c, "push_failed", 1), "the failed push is recorded for retry");
        // The push service is back (dev fake): the job delivers and clears the row. No second inbox row.
        assertEquals(1, retryFailed(node(true, Map.of()), "push_failed"));
        assertTrue(drained(c), "delivered");
        assertEquals(1, inbox(c, "booking.status"), "stored once");
    }

    @Test
    void aFailingInboxInsertNeverFailsTheCallerAndIsStoredLater() throws Exception {
        UUID c = customer();
        Node n = node(true, Map.of());
        db.sql("ALTER TABLE notifications ADD CONSTRAINT broken CHECK (false) NOT VALID").update();
        try {
            n.notifier().notify(Recipient.user(c), "booking.status", "예약 상태가 바뀌었어요", "B-1", Json.obj("status", 3L));
            n.notifier().notify(Recipient.user(c), "booking.completed", "청소가 끝났어요", "B-1", Json.obj());
            assertTrue(outboxFailed(c, "store_failed", 2), "both wait in the outbox");
            assertEquals(0, inbox(c, "booking.status"));
        } finally {
            db.sql("ALTER TABLE notifications DROP CONSTRAINT broken").update();
        }
        assertEquals(2, retryFailed(n, "store_failed"));
        assertEquals(1, inbox(c, "booking.status"));
        assertEquals(1, inbox(c, "booking.completed"));
        assertTrue(drained(c), "nothing left to retry");
    }

    @Test
    void retriesAreDroppedAfterSixAndStaffGetNoRow() throws Exception {
        UUID c = customer();
        Node n = node(true, Map.of());
        long id = Sql.on(db, """
                INSERT INTO notification_outbox (owner_role, owner_id, kind, title, body, data, attempts, next_attempt_at)
                         VALUES ('customer', $1, 'booking.status', 't', 'b', '{}', 6, now()) RETURNING id""", c).query(Long.class).single();
        assertEquals(1, n.notifier().outboxPass());
        assertEquals(0, count("SELECT count(*) FROM notification_outbox WHERE id = $1", id), "the seventh try drops the row");
        assertEquals(0, inbox(c, "booking.status"));
        n.notifier().notify(Recipient.STAFF, "chat.read", "", "", Json.obj());
        assertEquals(0, count("SELECT count(*) FROM notification_outbox"), "staff: live event only");
    }

    @Test
    void englishCustomersReadTranslatedInboxText() {
        UUID c = customer();
        Sql.on(db, "UPDATE users SET locale = 'en' WHERE id = $1", c).update();
        node(true, Map.of()).notifier().notify(Recipient.user(c), "booking.completed", "청소가 끝났어요", "전후 사진을 확인하고 후기를 남겨 주세요", Json.obj());
        String data = Sql.on(db, "SELECT data::text FROM notifications WHERE owner_id = $1", c).query(String.class).single();
        assertTrue(data.contains("Cleaning is done") && data.contains("Check the before and after photos"), data);
    }

    @Test
    void advertisingNoticeIsHeldInQuietHoursAndStoredAtNoon() {
        UUID c = customer();
        grant(c, "marketing");
        Node n = node(true, Map.of());
        Instant tenPm = Instant.parse("2026-11-11T13:00:00Z");
        n.notifier().notifyAt(Recipient.user(c), "marketing.campaign", "t", "b", Json.obj(), tenPm);
        assertEquals(0, count("SELECT count(*) FROM notifications WHERE owner_id = $1", c), "no inbox row at 22:00 KST");
        Object[] row = Sql.on(db, "SELECT stored, last_error, next_attempt_at FROM notification_outbox WHERE owner_id = $1 AND kind = 'marketing.campaign'", c)
                .query((rs, i) -> new Object[] {rs.getBoolean(1), rs.getString(2), rs.getObject(3, OffsetDateTime.class)}).single();
        assertEquals(false, row[0], "not stored yet");
        assertEquals("quiet_hours", row[1]);
        assertEquals(OffsetDateTime.of(2026, 11, 11, 23, 0, 0, 0, ZoneOffset.UTC).toInstant(), ((OffsetDateTime) row[2]).toInstant(), "held until 08:00 KST");
        n.notifier().notifyAt(Recipient.user(c), "marketing.campaign", "t", "b", Json.obj(), Instant.parse("2026-11-11T03:00:00Z"));
        assertEquals(1, count("SELECT count(*) FROM notifications WHERE owner_id = $1", c), "stored at 12:00 KST");
    }

    @Test
    void withdrawnMarketingConsentSettlesTheNoticeUnsent() {
        UUID c = customer();
        node(true, Map.of()).notifier().notifyAt(Recipient.user(c), "marketing.campaign", "t", "b", Json.obj(), Instant.parse("2026-11-11T03:00:00Z"));
        assertEquals(0, count("SELECT count(*) FROM notifications WHERE owner_id = $1", c));
        assertEquals(0, count("SELECT count(*) FROM notification_outbox WHERE owner_id = $1", c), "no consent: dropped, not retried");
    }
}
