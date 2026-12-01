package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.StepUp;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M3.4 field flow end to end in dev mode (texts are logged, not sent): the switch and own-job rule, photos with counts,
 * the 검수 사인, 추가금 locked by the 잔금 text, 방문 안내 by the office sender or the leader's phone, and the daily settle
 * with the admin's confirm and reopen.
 */
class TeamFieldAppTest {
    private static MoneyApp app;
    private Staff admin;
    private Staff consultant;
    private LocalDate today;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            Features.set(app.db, Features.TEAM_APP, false);
            Features.set(app.db, Features.SMS_CUSTOMER, false);
            app.close();
        }
    }

    @BeforeEach
    void on() {
        Features.set(app.db, Features.TEAM_APP, true);
        Features.set(app.db, Features.SMS_CUSTOMER, true);
        admin = app.staff("admin");
        consultant = app.staff("consultant");
        today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    }

    private static String phone() { return "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L); }

    private static UUID leader() {
        return Sql.on(app.db, "INSERT INTO pros (phone, name, kind, status, fee_bps) VALUES ($1, '박팀장', 'crew', 'verified', 2000) RETURNING id", phone())
                .query(UUID.class).single();
    }

    private static String token(UUID pro) { return Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), pro, Auth.Role.PRO); }

    /** A phone-order job of {@code pro}: 300,000 with a 50,000 deposit paid, on {@code day}. */
    private static UUID job(UUID pro, int status, LocalDate day, String channel) {
        UUID user = app.customer().id();
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, deposit, paid_amount, pro_id, channel)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, $5, 300000, 50000, 50000, $6, $7) RETURNING id""",
                "FF" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE, day, (short) status, pro, channel)
                .query(UUID.class).single();
    }

    private UUID job(UUID pro, int status) { return job(pro, status, today, "phone"); }

    /** An upload of {@code owner}, as the app's path. */
    private static String upload(UUID owner) {
        String name = UUID.randomUUID().toString().replace("-", "") + ".jpg";
        Sql.on(app.db, "INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ('pro', $1, $2, 10)", owner, name).update();
        return "/files/" + name;
    }

    private static void verifiedAccount(UUID pro) {
        Sql.on(app.db, "INSERT INTO payout_accounts (pro_id, bank, account_enc, account_last4, holder, verified_at) VALUES ($1, '국민은행', $2, '5678', '박팀장', now())",
                pro, Crypto.encrypt(app.cfg.dataKey(), Crypto.Aad.PAYOUT_ACCOUNT, "110-222-345678")).update();
    }

    private static void settlement(UUID pro, UUID booking, String state) {
        Sql.on(app.db, "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, state) VALUES ($1, $2, 300000, 60000, 240000, $3)", pro, booking, state).update();
    }

    private static Res call(String method, String path, String token, Object body) throws Exception { return app.call(method, path, token, body); }

    private static long n(String sql, Object... args) { return app.count(sql, args); }

    @Test
    void hiddenWhileOffAndOnlyForTheLeadersOwnJob() throws Exception {
        UUID me = leader();
        UUID b = job(me, 2);
        Features.set(app.db, Features.TEAM_APP, false);
        assertEquals(404, call("GET", "/v1/team/jobs/" + b + "/field", token(me), null).status());
        assertEquals(404, call("GET", "/v1/admin/bookings/" + b + "/field", consultant.token(), null).status());
        Features.set(app.db, Features.TEAM_APP, true);
        assertEquals(200, call("GET", "/v1/team/jobs/" + b + "/field", token(me), null).status());
        assertEquals(404, call("GET", "/v1/team/jobs/" + b + "/field", token(leader()), null).status(), "another crew's job is invisible");
        assertEquals(403, call("GET", "/v1/team/settle", app.customer().token(), null).status());
        Res office = call("GET", "/v1/admin/bookings/" + b + "/field", consultant.token(), null);
        assertEquals(200, office.status());
        assertEquals(TeamField.INSPECTION_NOTICE, office.at("inspection_notice"));
    }

    @Test
    void photosAreCountedPerSideOnceEachAndOnlyTheLeadersOwn() throws Exception {
        UUID me = leader();
        UUID b = job(me, 2);
        String p1 = upload(me);
        String p2 = upload(me);
        String path = "/v1/team/jobs/" + b + "/photos";
        Res r = call("POST", path, token(me), Json.obj("side", "before", "photos", List.of(p1, p2)));
        assertEquals(200, r.status(), r.toString());
        assertEquals(2L, r.at("photo_counts", "before"));
        assertEquals(0L, r.at("photo_counts", "after"));
        assertTrue(String.valueOf(((List<?>) r.at("photos", "before")).get(0)).contains("sig="), "paths come out signed");
        assertEquals(2L, call("POST", path, token(me), Json.obj("side", "before", "photos", List.of(p1))).at("photo_counts", "before"), "a resend adds nothing");
        assertEquals("invalid_photos", call("POST", path, token(me), Json.obj("side", "after", "photos", List.of(upload(leader())))).code());
        assertEquals("invalid_side", call("POST", path, token(me), Json.obj("side", "middle", "photos", List.of(p1))).code());
        UUID later = job(me, 2, today.plusDays(2), "phone");
        assertEquals("job_not_started", call("POST", "/v1/team/jobs/" + later + "/photos", token(me), Json.obj("side", "before", "photos", List.of(upload(me)))).code());
        Res gone = call("DELETE", path + "/" + p2.substring("/files/".length()), token(me), null);
        assertEquals(1L, gone.at("photo_counts", "before"));
        for (int i = 0; i < TeamField.MAX_PHOTOS_PER_SIDE - 1; i++) {
            assertEquals(200, call("POST", path, token(me), Json.obj("side", "before", "photos", List.of(upload(me)))).status());
        }
        assertEquals("too_many_photos", call("POST", path, token(me), Json.obj("side", "before", "photos", List.of(upload(me)))).code());
        assertEquals((long) TeamField.MAX_PHOTOS_PER_SIDE, n("SELECT count(*) FROM job_photos WHERE booking_id = $1", b));
        Sql.on(app.db, "UPDATE bookings SET status = 3 WHERE id = $1", b).update();
        assertEquals("job_not_active", call("DELETE", path + "/" + p1.substring("/files/".length()), token(me), null).code());
    }

    @Test
    void theInspectionSignatureKeepsTheNoticeAndANewOneReplacesIt() throws Exception {
        UUID me = leader();
        UUID b = job(me, 2);
        String path = "/v1/team/jobs/" + b + "/inspection";
        assertEquals("invalid_signature", call("PUT", path, token(me), Json.obj("photo", upload(leader()))).code());
        Res first = call("PUT", path, token(me), Json.obj("photo", upload(me), "signer_name", "김고객"));
        assertEquals(200, first.status(), first.toString());
        assertEquals(TeamField.INSPECTION_NOTICE, first.at("inspection", "notice"));
        assertEquals("김고객", first.at("inspection", "signer_name"));
        Sql.on(app.db, "UPDATE bookings SET status = 3, completed_at = now() - interval '3 hours' WHERE id = $1", b).update();
        assertEquals(Auth.maskName("김고객"), call("GET", "/v1/team/jobs/" + b + "/field", token(me), null).at("inspection", "signer_name"),
                "the leader's copy masks the name two hours after done");
        assertEquals("김고객", call("GET", "/v1/admin/bookings/" + b + "/field", consultant.token(), null).at("inspection", "signer_name"));
        Sql.on(app.db, "UPDATE bookings SET status = 2, completed_at = NULL WHERE id = $1", b).update();
        String again = upload(me);
        call("PUT", path, token(me), Json.obj("photo", again));
        assertEquals(again, Sql.on(app.db, "SELECT file FROM inspection_signs WHERE booking_id = $1", b).query(String.class).single());
        assertEquals(2, n("SELECT count(*) FROM booking_events WHERE booking_id = $1 AND to_value = 'inspection_signed'", b));
    }

    @Test
    void theExtraGoesIntoTheBalanceTextAndIsFixedOnceItWent() throws Exception {
        UUID me = leader();
        verifiedAccount(me);
        UUID b = job(me, 2);
        String extra = "/v1/team/jobs/" + b + "/extra";
        assertEquals("note_required", call("PUT", extra, token(me), Json.obj("amount", 30000)).code());
        assertEquals("invalid_extra", call("PUT", extra, token(me), Json.obj("amount", -1, "note", "x")).code());
        Res set = call("PUT", extra, token(me), Json.obj("amount", 30000, "note", "베란다 곰팡이"));
        assertEquals(30000L, set.at("extra_amount"));
        Res preview = call("GET", "/v1/team/jobs/" + b + "/balance-request", token(me), null);
        assertTrue(String.valueOf(preview.at("body")).contains("30,000"), preview.toString());
        assertTrue(String.valueOf(preview.at("body")).contains("****5678"), "the account is masked");
        Res sent = call("POST", "/v1/team/jobs/" + b + "/balance-request", token(me), null);
        assertEquals(200, sent.status(), sent.toString());
        assertNotNull(sent.at("balance_requested_at"));
        assertEquals("leader", sent.at("balance_collect"));
        assertEquals("balance_requested", Sql.on(app.db, "SELECT stage FROM bookings WHERE id = $1", b).query(String.class).single());
        assertEquals(me, Sql.on(app.db, "SELECT sent_by FROM sms_sends WHERE booking_id = $1 AND kind = 'balance_request'", b).query(UUID.class).single());
        assertEquals("balance_already_requested", call("PUT", extra, token(me), Json.obj("amount", 0)).code());
        assertEquals(403, call("PUT", "/v1/admin/bookings/" + b + "/extra", consultant.token(), Json.obj("amount", 10000, "note", "x")).status());
        Res fixed = call("PUT", "/v1/admin/bookings/" + b + "/extra", admin.token(), Json.obj("amount", 10000, "note", "사무실 정정"));
        assertEquals(10000L, fixed.at("extra_amount"));
        assertEquals(1, n("SELECT count(*) FROM audit_log WHERE action = 'booking.extra_correct' AND target = $1", b.toString()));
        Res log = call("GET", "/v1/admin/bookings/" + b + "/sms", consultant.token(), null);
        assertEquals("박팀장", ((Map<?, ?>) ((List<?>) log.at("items")).get(0)).get("sent_by_name"), "the office log names the leader");
    }

    @Test
    void theBalanceTextAsksOnlyForWhatIsStillOwedAndAPaidJobGetsNone() throws Exception {
        UUID me = leader();
        verifiedAccount(me);
        UUID b = job(me, 2);
        Sql.on(app.db, "UPDATE bookings SET discount = 20000, paid_amount = 80000, extra_amount = 30000, extra_note = 'x' WHERE id = $1", b).update();
        String body = String.valueOf(call("GET", "/v1/team/jobs/" + b + "/balance-request", token(me), null).at("body"));
        assertTrue(body.contains("잔금 200,000원") && body.contains("합계 230,000원"), body);

        UUID paid = job(me, 2);
        Sql.on(app.db, "UPDATE bookings SET paid_amount = 300000, deposit = NULL WHERE id = $1", paid).update();
        assertEquals("nothing_to_collect", call("POST", "/v1/team/jobs/" + paid + "/balance-request", token(me), null).code());
        assertEquals(0, n("SELECT count(*) FROM sms_sends WHERE booking_id = $1", paid), "nothing is texted");
        assertEquals(0, n("SELECT count(*) FROM bookings WHERE id = $1 AND (balance_collect IS NOT NULL OR balance_requested_at IS NOT NULL)", paid));
    }

    @Test
    void aBalanceRequestThatCannotGoChangesNothing() throws Exception {
        UUID me = leader();
        UUID b = job(me, 2);
        assertEquals("account_unverified", call("POST", "/v1/team/jobs/" + b + "/balance-request", token(me), null).code());
        assertEquals(0, n("SELECT count(*) FROM bookings WHERE id = $1 AND balance_collect IS NOT NULL", b), "who collects is put back");
        assertEquals(0, n("SELECT count(*) FROM bookings WHERE id = $1 AND balance_requested_at IS NOT NULL", b));
        assertEquals("invalid_collect", call("POST", "/v1/team/jobs/" + b + "/balance-request", token(me), Json.obj("collect", "card")).code());
    }

    @Test
    void theVisitGuideGoesFromTheOfficeOrIsLoggedFromTheLeadersPhone() throws Exception {
        UUID me = leader();
        UUID later = job(me, 2, today.plusDays(3), "phone");
        String path = "/v1/team/jobs/" + later + "/visit-guide";
        Res preview = call("GET", path, token(me), null);
        assertTrue(String.valueOf(preview.at("body")).contains("박팀장 팀장입니다"), preview.toString());
        assertNull(preview.at("phone"), "the phone stays hidden before D-1 18:00");
        assertEquals("customer_closed", call("POST", path, token(me), Json.obj("via", "device")).code());
        assertEquals("invalid_via", call("POST", path, token(me), Json.obj("via", "fax")).code());
        Res sent = call("POST", path, token(me), null);
        assertEquals(200, sent.status(), sent.toString());
        assertNotNull(sent.at("visit_guide_sent_at"));
        assertEquals(1, n("SELECT count(*) FROM sms_sends WHERE booking_id = $1 AND kind = 'visit_guide' AND sent_by = $2", later, me));
        UUID now = job(me, 2);
        assertNotNull(call("GET", "/v1/team/jobs/" + now + "/visit-guide", token(me), null).at("phone"));
        assertEquals(200, call("POST", "/v1/team/jobs/" + now + "/visit-guide", token(me), Json.obj("via", "device")).status());
        assertEquals(0, n("SELECT count(*) FROM sms_sends WHERE booking_id = $1", now), "a text from the leader's phone is only logged");
        assertEquals(1, n("SELECT count(*) FROM booking_events WHERE booking_id = $1 AND to_value = 'visit_guide'", now));
        UUID imported = job(me, 2, today, "import");
        assertEquals("automation_blocked", call("POST", "/v1/team/jobs/" + imported + "/visit-guide", token(me), Json.obj("via", "device")).code());
    }

    @Test
    void theDailySettleSplitsLeaderCashFromPayoutsAndTheAdminLocksTheDay() throws Exception {
        UUID me = leader();
        UUID cash = job(me, 3);
        UUID paid = job(me, 3);
        Sql.on(app.db, "UPDATE bookings SET extra_amount = 20000 WHERE id = $1", cash).update();
        Sql.on(app.db, "UPDATE bookings SET paid_amount = 300000, balance_paid = TRUE WHERE id = $1", paid).update();
        settlement(me, cash, "pending");
        settlement(me, paid, "pending");
        Map<String, Object> leaderItem = Json.obj("booking_id", cash.toString(), "collect", "leader");
        Map<String, Object> officeItem = Json.obj("booking_id", paid.toString(), "collect", "office", "expense_amount", 15000, "expense_note", "주차비");
        assertEquals("job_not_started", call("POST", "/v1/team/settle", token(me), Json.obj("date", today.plusDays(1).toString(), "items", List.of(leaderItem))).code());
        assertEquals("not_on_day", call("POST", "/v1/team/settle", token(me), Json.obj("date", today.minusDays(1).toString(), "items", List.of(leaderItem))).code());
        Res r = call("POST", "/v1/team/settle", token(me), Json.obj("date", today.toString(), "items", List.of(leaderItem, officeItem)));
        assertEquals(200, r.status(), r.toString());
        assertEquals(Json.obj("collected", 270000L, "office_due", 14000L, "expense", 15000L, "payout", 240000L), r.at("totals"));
        assertEquals(List.of("leader_collected", "offset", -14000L, 270000L),
                Sql.on(app.db, "SELECT settle_kind, state, net, collected_amount FROM settlements WHERE booking_id = $1", cash)
                        .query((rs, i) -> List.<Object>of(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4))).single());
        assertEquals("pending", Sql.on(app.db, "SELECT state FROM settlements WHERE booking_id = $1", paid).query(String.class).single());
        // Nothing left to collect on the paid job: the whole request is refused and the first item is not rewritten.
        Res bad = call("POST", "/v1/team/settle", token(me), Json.obj("date", today.toString(),
                "items", List.of(Json.obj("booking_id", cash.toString(), "collect", "office"), Json.obj("booking_id", paid.toString(), "collect", "leader"))));
        assertEquals("nothing_to_collect", bad.code());
        assertEquals("offset", Sql.on(app.db, "SELECT state FROM settlements WHERE booking_id = $1", cash).query(String.class).single());
        Res again = call("POST", "/v1/team/settle", token(me), Json.obj("date", today.toString(), "items",
                List.of(Json.obj("booking_id", cash.toString(), "collect", "office"))));
        assertEquals("waiting_balance", Sql.on(app.db, "SELECT state FROM settlements WHERE booking_id = $1", cash).query(String.class).single(), again.toString());
        call("POST", "/v1/team/settle", token(me), Json.obj("date", today.toString(), "items", List.of(leaderItem)));

        Res board = call("GET", "/v1/admin/field-settles?date=" + today, consultant.token(), null);
        assertTrue(((List<?>) board.at("leaders")).stream().anyMatch(l -> me.toString().equals(((Map<?, ?>) l).get("pro_id"))), board.toString());
        Map<String, Object> day = Json.obj("pro_id", me.toString(), "date", today.toString());
        assertEquals(403, call("POST", "/v1/admin/field-settles/approve", consultant.token(), day).status());
        assertEquals("stepup_required", call("POST", "/v1/admin/field-settles/approve", admin.token(), day).code());
        Res ok = app.call("POST", "/v1/admin/field-settles/approve", admin.token(), day, StepUp.STEP_UP_HEADER, admin.stepup());
        assertEquals(2L, ok.at("rows"), ok.toString());
        assertEquals(true, call("GET", "/v1/team/settle?date=" + today, token(me), null).at("approved"));
        assertEquals("settle_locked", call("POST", "/v1/team/settle", token(me), Json.obj("date", today.toString(), "items", List.of(leaderItem))).code());
        assertEquals("settle_locked", call("PUT", "/v1/team/jobs/" + cash + "/extra", token(me), Json.obj("amount", 0)).code());
        assertEquals("settle_locked", call("PUT", "/v1/admin/bookings/" + cash + "/extra", admin.token(), Json.obj("amount", 0)).code());
        assertEquals("nothing_to_approve", app.call("POST", "/v1/admin/field-settles/approve", admin.token(), day, StepUp.STEP_UP_HEADER, admin.stepup()).code());
        Sql.on(app.db, "UPDATE settlements SET state = 'paid' WHERE booking_id = $1", paid).update();
        Res undo = app.call("POST", "/v1/admin/field-settles/undo", admin.token(), day, StepUp.STEP_UP_HEADER, admin.stepup());
        assertEquals(1L, undo.at("rows"), "a paid row stays confirmed");
        assertEquals(200, call("POST", "/v1/team/settle", token(me), Json.obj("date", today.toString(), "items", List.of(leaderItem))).status());
    }

    @Test
    void anExtraChangedAfterTheSettleNeedsANewSettleBeforeTheAdminConfirms() throws Exception {
        UUID me = leader();
        UUID cash = job(me, 3);
        settlement(me, cash, "pending");
        Map<String, Object> item = Json.obj("booking_id", cash.toString(), "collect", "leader");
        assertEquals(200, call("POST", "/v1/team/settle", token(me), Json.obj("date", today.toString(), "items", List.of(item))).status());
        Map<String, Object> day = Json.obj("pro_id", me.toString(), "date", today.toString());

        assertEquals(200, call("PUT", "/v1/team/jobs/" + cash + "/extra", token(me), Json.obj("amount", 40000, "note", "곰팡이")).status());
        assertEquals("nothing_to_approve", app.call("POST", "/v1/admin/field-settles/approve", admin.token(), day, StepUp.STEP_UP_HEADER, admin.stepup()).code(),
                "the leader's settle counted the old extra");
        assertEquals(200, call("POST", "/v1/team/settle", token(me), Json.obj("date", today.toString(), "items", List.of(item))).status());
        assertEquals(290000L, Sql.on(app.db, "SELECT collected_amount FROM settlements WHERE booking_id = $1", cash).query(Long.class).single(),
                "the new settle counts the new extra");

        assertEquals(200, call("PUT", "/v1/admin/bookings/" + cash + "/extra", admin.token(), Json.obj("amount", 10000, "note", "사무실 정정")).status());
        assertEquals("nothing_to_approve", app.call("POST", "/v1/admin/field-settles/approve", admin.token(), day, StepUp.STEP_UP_HEADER, admin.stepup()).code(),
                "the admin's correction voids the settle too");
    }
}
