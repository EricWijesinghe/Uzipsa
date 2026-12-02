package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.TestDb;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.SetupProbe.Reply;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The stored side of the Solapi check: a refused send is kept while it is the latest outcome, and dead texts come back. */
class SolapiCheckDbTest {
    private static final String IP_REFUSAL = "{\"errorCode\":\"Forbidden\",\"errorMessage\":\"발송은 API Key 에 직접 지정한 IP 에서만 할 수 있습니다.\"}";
    private static final Optional<Reply> BALANCE = Optional.of(new Reply(200, "{\"balance\":1000,\"point\":0}"));
    private static final Optional<Reply> SENDERS = Optional.of(new Reply(200, "{\"senderIds\":[{\"phoneNumber\":\"0212345678\",\"status\":\"ACTIVE\"}]}"));
    private static JdbcClient db;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("solapi_check");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        db = o.get().db();
    }

    @BeforeEach
    void clean() {
        db.sql("DELETE FROM notification_outbox").update();
        db.sql("DELETE FROM ops_health").update();
        Sql.on(db, "DELETE FROM settings WHERE key = $1", Sms.LAST_FAILURE_KEY).update();
    }

    @Test
    void aRefusedSendIsKeptUntilASendWorksAndOnlyHintsAtThePassingCheck() {
        assertNull(SolapiCheck.lastFailure(db), "no outcome yet");

        Sms.failed(db, Sms.refusal(403, IP_REFUSAL));
        Object last = SolapiCheck.lastFailure(db);
        assertEquals("Forbidden", Json.str(last, "code"));
        assertEquals("provider_error:Forbidden", Sql.on(db, "SELECT last_error FROM ops_health WHERE integration = 'solapi'").query(String.class).single());

        Map<String, Object> v = SolapiCheck.verdict(BALANCE, SENDERS, "02-1234-5678", "203.0.113.7", last);
        assertEquals(true, v.get("ok"), "once the IP is allowed the reads pass and the resend may run");
        assertEquals("ip_not_allowed", v.get("hint"));

        Ops.record(db, "solapi", null);
        assertNull(SolapiCheck.lastFailure(db), "a later send worked: the old failure is no longer shown");
    }

    @Test
    void aSendRefusedForAPermissionIsKeptAsAWarningOnThePassingCheck() {
        Sms.failed(db, Sms.refusal(403, "{\"errorCode\":\"Forbidden\",\"errorMessage\":\"이 API Key 에는 message:write 권한이 없습니다\"}"));
        Map<String, Object> v = SolapiCheck.verdict(BALANCE, SENDERS, "02-1234-5678", "203.0.113.7", SolapiCheck.lastFailure(db));
        assertEquals(true, v.get("ok"));
        assertNull(v.get("hint"));
        assertEquals(List.of(Map.of("code", "missing_permission", "scope", "message:write")), v.get("warnings"));
    }

    @Test
    void theCardCountsOnlyTheTextsAResendPicksUp() {
        long recent = dead("sms", "1 hour");
        dead("sms", "4 days");
        assertEquals(1, SmsOutbox.revivableCount(db));
        assertEquals(1, SmsOutbox.revive(db));
        assertEquals(0, SmsOutbox.revivableCount(db));
        assertEquals(true, Sql.on(db, "SELECT dead_at IS NULL FROM notification_outbox WHERE id = $1", recent).query(Boolean.class).single());
    }

    private static long dead(String channel, String age) {
        return Sql.on(db, """
                INSERT INTO notification_outbox (kind, title, body, data, channel, phone, attempts, next_attempt_at, dead_at, created_at)
                     VALUES ('booking.status', '', 'hello', '{}', $1, '01012345678', 8, now(), now(), now() - $2::interval) RETURNING id""", channel, age)
                .query(Long.class).single();
    }
}
