package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Office texts (M2.3) end to end in dev mode (the text is logged, not sent): the feature switch, the automation guard,
 * the 15-minute throttle per recipient and kind, the verified-account rule with its masked snapshot, and the template
 * editor's checks and roles.
 */
class SmsTemplateAppTest {
    private static final String ACCOUNT = "110-222-345678";
    private static MoneyApp app;
    private Staff admin;
    private Staff consultant;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            Features.set(app.db, Features.SMS_CUSTOMER, false);
            app.close();
        }
    }

    @BeforeEach
    void fresh() {
        Features.set(app.db, Features.SMS_CUSTOMER, true);
        admin = app.staff("admin");
        consultant = app.staff("consultant");
    }

    private static UUID leader() {
        return Sql.on(app.db, "INSERT INTO pros (phone, name, kind, status) VALUES ($1, '김팀장', 'crew', 'verified') RETURNING id",
                "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L)).query(UUID.class).single();
    }

    private static UUID booking(UUID pro, String channel) {
        UUID user = app.customer().id();
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, deposit, extra_amount, pro_id, channel)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, 1, 300000, 50000, 30000, $5, $6) RETURNING id""",
                "SM" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE,
                LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(3), pro, channel).query(UUID.class).single();
    }

    private static void account(UUID pro, String verified, String changed, String approved) {
        Sql.on(app.db, "INSERT INTO payout_accounts (pro_id, bank, account_enc, account_last4, holder, verified_at, changed_at, approved_at) VALUES ($1, '국민은행', $2, '5678', '김팀장', "
                + verified + ", " + changed + ", " + approved + ")", pro, Crypto.encrypt(app.cfg.dataKey(), Crypto.Aad.PAYOUT_ACCOUNT, ACCOUNT)).update();
    }

    private Res send(Staff who, UUID booking, String kind) throws Exception {
        return app.call("POST", "/v1/admin/bookings/" + booking + "/sms/" + kind, who.token(), null);
    }

    private static long sends(UUID booking) { return app.count("SELECT count(*) FROM sms_sends WHERE booking_id = $1", booking); }

    @Test
    void offTheSendIsRefusedAndNothingIsQueued() throws Exception {
        Features.set(app.db, Features.SMS_CUSTOMER, false);
        UUID b = booking(leader(), "phone");
        assertEquals("sms_customer_off", send(consultant, b, "visit_guide").code());
        assertEquals(0, sends(b));
    }

    @Test
    void aConsultantSendsOnceThenTheSameKindWaitsFifteenMinutes() throws Exception {
        UUID b = booking(leader(), "phone");
        Res first = send(consultant, b, "visit_guide");
        assertEquals(200, first.status(), first.toString());
        String body = Sql.on(app.db, "SELECT rendered_body FROM sms_sends WHERE booking_id = $1", b).query(String.class).single();
        assertTrue(body.contains("김팀장 팀장입니다"), body);
        assertNotNull(Sql.on(app.db, "SELECT outbox_id FROM sms_sends WHERE booking_id = $1", b).query(Long.class).single(), "queued through the outbox");
        Res again = send(consultant, b, "visit_guide");
        assertEquals(429, again.status());
        assertEquals("sms_throttled", again.code());
        assertNotNull(app.call("GET", "/v1/admin/bookings/" + b + "/sms/visit_guide", consultant.token(), null).at("throttled_until"));
        assertEquals(200, send(consultant, b, "clean_info").status(), "another kind is not held");
        assertEquals(2, sends(b));
        Sql.on(app.db, "UPDATE sms_sends SET created_at = now() - interval '16 minutes' WHERE booking_id = $1", b).update();
        assertEquals(200, send(consultant, b, "visit_guide").status(), "free again after 15 minutes");
        Res log = app.call("GET", "/v1/admin/bookings/" + b + "/sms", consultant.token(), null);
        assertEquals(3, ((java.util.List<?>) log.at("items")).size());
    }

    @Test
    void anImportedBookingGetsNoText() throws Exception {
        UUID b = booking(leader(), "import");
        assertEquals("automation_blocked", send(admin, b, "visit_guide").code());
        assertEquals(0, sends(b));
    }

    @Test
    void theBalanceRequestNamesOnlyAVerifiedLeaderAccountAndTheLogMasksIt() throws Exception {
        UUID unverified = leader();
        account(unverified, "NULL", "NULL", "NULL");
        UUID b1 = booking(unverified, "phone");
        assertEquals("account_unverified", send(admin, b1, "balance_request").code());

        UUID cooling = leader();
        account(cooling, "now()", "now() - interval '2 hours'", "now() - interval '1 hour'");
        assertEquals("account_unverified", send(admin, booking(cooling, "phone"), "balance_request").code(), "a changed account waits out 24 h after approval");

        UUID ok = leader();
        account(ok, "now()", "NULL", "NULL");
        UUID b = booking(ok, "phone");
        Res preview = app.call("GET", "/v1/admin/bookings/" + b + "/sms/balance_request", admin.token(), null);
        assertTrue(String.valueOf(preview.at("body")).contains("국민은행 " + ACCOUNT + " (예금주 김팀장)"), preview.toString());
        assertTrue(String.valueOf(preview.at("body")).contains("합계 280,000원"), "balance 250,000 plus extra 30,000");
        assertEquals(200, send(admin, b, "balance_request").status());
        String logged = Sql.on(app.db, "SELECT rendered_body || '|' || (account_snapshot ->> 'account_last4') FROM sms_sends WHERE booking_id = $1", b).query(String.class).single();
        assertFalse(logged.contains(ACCOUNT), "the full number is not logged");
        assertTrue(logged.contains("****5678") && logged.endsWith("|5678"), logged);
    }

    @Test
    void textsThatNeedAMissingValueAreRefused() throws Exception {
        UUID noLeader = booking(null, "phone");
        assertEquals("leader_missing", send(admin, noLeader, "visit_guide").code());
        assertEquals("link_unavailable", send(admin, noLeader, "intake_request").code(), "the intake link comes from the intake page");
        assertEquals("account_unverified", send(admin, noLeader, "deposit_guide").code(), "no office account yet");
        assertEquals("unknown_kind", send(admin, noLeader, "worker_next_day").code());
    }

    @Test
    void onlyAdminsEditAndTheEditorRefusesAccountDigits() throws Exception {
        String path = "/v1/admin/sms-templates/complete";
        assertEquals(403, app.call("PUT", path, consultant.token(), Json.obj("title", "t", "body", "b")).status());
        assertEquals("literal_account", app.call("PUT", path, admin.token(), Json.obj("title", "완료", "body", "잔금은 110-222-345678로")).code());
        assertEquals("unknown_variable", app.call("PUT", path, admin.token(), Json.obj("title", "완료", "body", "{계좌번호}")).code());
        String original = Sql.on(app.db, "SELECT body FROM notify_templates WHERE kind = 'complete' AND locale = 'ko'").query(String.class).single();
        try {
            Res saved = app.call("PUT", path, admin.token(), Json.obj("title", "완료 인사", "body", "{팀장명} 팀장입니다.\r\n감사합니다."));
            assertEquals("김팀장 팀장입니다.\n감사합니다.", saved.at("preview"));
            Res list = app.call("GET", "/v1/admin/sms-templates", consultant.token(), null);
            assertEquals(true, list.at("enabled"));
            assertTrue(list.toString().contains("{팀장명} 팀장입니다.\\n감사합니다."), list.toString());
        } finally {
            Sql.on(app.db, "UPDATE notify_templates SET title = '청소 완료 인사', body = $1 WHERE kind = 'complete' AND locale = 'ko'", original).update();
        }
    }
}
