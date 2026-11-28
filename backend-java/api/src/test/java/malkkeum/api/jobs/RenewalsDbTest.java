package malkkeum.api.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.MoneyDb;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/renewals.rs — the reminder pass (one text per threshold, re-armed by a new date, the derived keys test, no
 * owner phone means nothing sent or recorded). The admin CRUD cases run in the contract suite.
 */
class RenewalsDbTest {
    private static MoneyDb m;
    private static Renewals renewals;

    @BeforeAll
    static void open() throws Exception {
        Optional<MoneyDb> o = MoneyDb.open("j7b_renewals");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        m = o.get();
        renewals = new Renewals(m.db, new Sms(m.providers, m.cfg, m.db));
    }

    @BeforeEach
    void fresh() { m.reset(); }

    private static String inDays(long n) { return Renewals.kstToday(Instant.now()).plusDays(n).toString(); }

    private void setOwnerPhone() {
        Sql.on(m.db, "INSERT INTO settings (key, value) VALUES ('ops_alerts', $1) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                Sql.jsonb(Json.obj("rules", java.util.Map.of(), "quiet_start", 22L, "quiet_end", 7L, "alert_phone", "01012345678"))).update();
    }

    private String create(String kind, String name, String due) {
        return Sql.on(m.db, "INSERT INTO renewals (kind, name, due_on) VALUES ($1, $2, $3::date) RETURNING id", kind, name, due).query(UUID.class).single().toString();
    }

    private List<Long> sentDays(String item, String due) {
        return Sql.on(m.db, "SELECT days::BIGINT FROM renewal_reminders WHERE item = $1 AND due_on = $2::DATE ORDER BY days", item, due).query(Long.class).list();
    }

    @Test
    void remindersFireOncePerThresholdAndRearmOnANewDate() {
        setOwnerPhone();
        String id = create("domain", "malkkeum.kr", inDays(30));
        assertEquals(1, renewals.runOnce(), "30-day text");
        assertEquals(0, renewals.runOnce(), "not twice");
        assertEquals(List.of(30L), sentDays(id, inDays(30)));
        assertEquals(1, m.count("SELECT count(*) FROM notification_outbox WHERE kind = 'renewal.due' AND phone = '01012345678' AND channel = 'sms'"));
        Sql.on(m.db, "UPDATE renewals SET due_on = $2::date WHERE id = $1::uuid", id, inDays(7)).update();
        assertEquals(1, renewals.runOnce(), "7-day text on the moved date");
        assertEquals(0, renewals.runOnce());
        assertEquals(List.of(7L, 30L), sentDays(id, inDays(7)), "a 7-day text also covers 30");
        String body = Sql.on(m.db, "SELECT body FROM notification_outbox WHERE kind = 'renewal.due' ORDER BY id DESC LIMIT 1").query(String.class).single();
        assertEquals("[" + malkkeum.api.routes.Brand.brandName(m.db) + "] 갱신 알림: malkkeum.kr (" + inDays(7) + ", 7일 남았어요)", body);
    }

    @Test
    void keysTestRemindsThirtyDaysBeforeItsYearIsUp() {
        setOwnerPhone();
        Sql.on(m.db, "INSERT INTO key_bundle_checks (id, verified_at) VALUES (1, $1)",
                OffsetDateTime.ofInstant(Instant.now().minus(335, ChronoUnit.DAYS), ZoneOffset.UTC)).update();
        assertEquals(1, renewals.runOnce());
        assertEquals(0, renewals.runOnce());
        assertEquals(List.of(30L), sentDays(Renewals.KEYS_TEST_ID, inDays(30)));
    }

    @Test
    void noOwnerPhoneMeansNoTextAndNoRecord() {
        create("apple", "Apple 개발자", inDays(3));
        assertEquals(0, renewals.runOnce());
        assertEquals(0, m.count("SELECT count(*) FROM renewal_reminders"));
    }

    @Test
    void businessSupportPhoneIsTheFallback() {
        Sql.on(m.db, "INSERT INTO settings (key, value) VALUES ('business', $1)", Sql.jsonb(Json.obj("support_phone", "02-123-4567"))).update();
        create("apple", "Apple 개발자", inDays(3));
        assertEquals(1, renewals.runOnce());
        assertEquals(1, m.count("SELECT count(*) FROM notification_outbox WHERE phone = '021234567'"));
    }
}
