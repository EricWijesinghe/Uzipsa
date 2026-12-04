package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M2.4 office money over HTTP: the 예약금 Toss link (sent by the desk, paid by the customer through the normal Toss
 * checkout), the admin-only manual deposit confirm, the two-admin manual refund, and payee account maker-checker.
 */
class OfficeMoneyAppTest {
    private static final long PRICE = 200_000;
    private static final long DEPOSIT = 50_000;
    private static MoneyApp app;
    private static FakeToss toss;
    private Staff admin;
    private Staff other;
    private Staff consultant;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        toss = new FakeToss();
        app.providers().withTossApi(toss.base());
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            Features.set(app.db, Features.OFFICE_MONEY, false);
            app.clearToss();
            app.close();
        }
        if (toss != null) toss.close();
    }

    @BeforeEach
    void fresh() {
        toss.reset();
        app.setToss(FakeToss.card(true));
        Features.set(app.db, Features.OFFICE_MONEY, true);
        admin = app.staff("admin");
        other = app.staff("admin");
        consultant = app.staff("consultant");
    }

    /** A phone order with an open payment request: price PRICE, deposit DEPOSIT, at the office's first stage. */
    private static UUID phoneOrder(Customer c) {
        UUID id = app.request(c.id(), PRICE, 0, 48, 7);
        Sql.on(app.db, "UPDATE bookings SET deposit = $2, channel = 'phone', stage = 'received' WHERE id = $1", id, DEPOSIT).update();
        return id;
    }

    private static Res post(String path, Staff s, Object body, boolean stepUp) throws Exception {
        return stepUp ? app.call("POST", path, s.token(), body, "x-step-up", s.stepup()) : app.call("POST", path, s.token(), body);
    }

    private static String col(UUID booking, String column) {
        return Sql.on(app.db, "SELECT " + column + "::text FROM bookings WHERE id = $1", booking).query(String.class).optional().orElse(null);
    }

    private static String token(Res link) {
        String url = (String) link.at("url");
        assertTrue(url.contains("/pay/deposit.html#"), url);
        return url.substring(url.indexOf('#') + 1);
    }

    private static Res sendLink(UUID booking) throws Exception {
        return post("/v1/admin/bookings/" + booking + "/deposit-link", app.staff("consultant"), null, false);
    }

    private static UUID confirmByHand(UUID booking, String depositor) throws Exception {
        Res r = post("/v1/admin/bookings/" + booking + "/deposit-confirm", app.staff("admin"), Json.obj("depositor_name", depositor), true);
        assertEquals(200, r.status(), r.toString());
        return booking;
    }

    @Test
    void offTheSwitchHidesEveryOfficeMoneyRoute() throws Exception {
        Features.set(app.db, Features.OFFICE_MONEY, false);
        UUID b = phoneOrder(app.customer());
        assertEquals(404, sendLink(b).status());
        assertEquals(404, app.call("GET", "/v1/pay-links/" + "a".repeat(32), null, null).status());
        assertEquals(404, post("/v1/admin/bookings/" + b + "/deposit-confirm", admin, Json.obj("depositor_name", "홍길동"), true).status());
        assertEquals(404, post("/v1/admin/bookings/" + b + "/manual-refund", admin,
                Json.obj("amount", 1L, "bank", "국민", "account_number", "110123456789", "holder", "홍길동"), true).status());
        assertEquals("0", col(b, "status"));
    }

    @Test
    void aDepositLinkPaysExactlyItsAmountThroughToss() throws Exception {
        UUID b = phoneOrder(app.customer());
        Res sent = sendLink(b);
        assertEquals(200, sent.status(), sent.toString());
        assertEquals(DEPOSIT, ((Number) sent.at("amount")).longValue());
        assertNotNull(sent.at("sent"), "the desk learns whether the text went out");
        String token = token(sent);
        assertEquals("deposit_guided", col(b, "stage"));
        assertEquals(DepositRoutes.tokenHash(token), Sql.on(app.db, "SELECT token_hash FROM deposit_links WHERE booking_id = $1", b).query(String.class).single(),
                "only the hash is stored");
        assertEquals("deposit_link_recent", sendLink(b).code(), "a double click texts once");

        Res shown = app.call("GET", "/v1/pay-links/" + token, null, null);
        assertEquals(200, shown.status(), shown.toString());
        assertEquals(Set.of("brand", "number", "amount", "open", "paid", "expires_at", "full"), ((Map<?, ?>) shown.body()).keySet(), "no name, phone or address");
        assertEquals(Boolean.FALSE, shown.at("full"), "a phone order paid in two parts: the page says 예약금");
        assertEquals(Boolean.TRUE, shown.at("open"));
        assertEquals(404, app.call("POST", "/v1/pay-links/" + "b".repeat(32) + "/checkout", null, Json.obj("method", "card")).status());

        Res ck = app.call("POST", "/v1/pay-links/" + token + "/checkout", null, Json.obj("method", "card"));
        assertEquals(200, ck.status(), ck.toString());
        assertEquals(DEPOSIT, ((Number) ck.at("amount")).longValue());
        assertEquals(FakeToss.WINDOW_CK, ck.at("channel_key"), "the page gets the client key only");
        assertNull(ck.at("booking_id"));
        String checkout = (String) ck.at("id");
        Res paid = app.call("POST", "/v1/checkouts/" + checkout + "/toss-confirm", null, Json.obj("payment_key", "pk_link", "amount", DEPOSIT));
        assertEquals(Json.obj("status", "paid"), paid.body(), paid.toString());
        assertEquals("1", col(b, "status"));
        assertEquals("deposit_confirmed", col(b, "stage"));
        assertEquals("toss", col(b, "payment_mode"));
        assertEquals(String.valueOf(DEPOSIT), col(b, "paid_amount"));
        assertEquals(Boolean.TRUE, app.call("GET", "/v1/pay-links/" + token, null, null).at("paid"));
        assertEquals("already_confirmed", app.call("POST", "/v1/pay-links/" + token + "/checkout", null, Json.obj("method", "card")).code());
    }

    @Test
    void aReplacedOrExpiredLinkNoLongerOpens() throws Exception {
        UUID b = phoneOrder(app.customer());
        String first = token(sendLink(b));
        Sql.on(app.db, "UPDATE deposit_links SET created_at = now() - interval '2 minutes' WHERE booking_id = $1", b).update();
        String second = token(sendLink(b));
        assertNotEquals(first, second);
        assertEquals(404, app.call("GET", "/v1/pay-links/" + first, null, null).status(), "one live link per booking");
        assertEquals(200, app.call("GET", "/v1/pay-links/" + second, null, null).status());
        Sql.on(app.db, "UPDATE deposit_links SET expires_at = now() - interval '1 second' WHERE booking_id = $1", b).update();
        assertEquals(404, app.call("GET", "/v1/pay-links/" + second, null, null).status());
        assertEquals(404, app.call("GET", "/v1/pay-links/not-a-token", null, null).status());
    }

    @Test
    void offlineAndImportedBookingsTakeNoTossCheckout() throws Exception {
        Customer c = app.customer();
        UUID offline = phoneOrder(c);
        Sql.on(app.db, "UPDATE bookings SET payment_mode = 'offline' WHERE id = $1", offline).update();
        assertEquals("offline_booking", sendLink(offline).code());
        Res appCheckout = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", offline.toString(), "method", "card",
                "expected_deposit", DEPOSIT, "expected_final_price", PRICE, "expected_quote_message_id", app.quoteMessage(offline)));
        assertEquals("offline_booking", appCheckout.code(), "the app cannot charge a booking the office collects");
        UUID imported = phoneOrder(c);
        Sql.on(app.db, "UPDATE bookings SET channel = 'import' WHERE id = $1", imported).update();
        assertEquals("offline_booking", sendLink(imported).code());
        assertEquals("offline_booking", post("/v1/admin/bookings/" + imported + "/deposit-confirm", admin, Json.obj("depositor_name", "홍길동"), true).code());
        UUID fromApp = phoneOrder(c);
        Sql.on(app.db, "UPDATE bookings SET channel = 'app' WHERE id = $1", fromApp).update();
        assertEquals("app_booking", post("/v1/admin/bookings/" + fromApp + "/deposit-confirm", admin, Json.obj("depositor_name", "홍길동"), true).code(),
                "an app booking keeps paying in the app");
        assertEquals("toss", col(fromApp, "payment_mode"));
    }

    @Test
    void onlyAnAdminWithAStepUpConfirmsATransfer() throws Exception {
        UUID b = phoneOrder(app.customer());
        token(sendLink(b));
        String path = "/v1/admin/bookings/" + b + "/deposit-confirm";
        Object body = Json.obj("depositor_name", " 홍길동 ");
        assertEquals(403, post(path, consultant, body, true).status(), "a consultant may not confirm money");
        assertEquals("stepup_required", post(path, admin, body, false).code());
        assertEquals("invalid_depositor", post(path, admin, Json.obj("depositor_name", "  "), true).code());
        Res ok = post(path, admin, body, true);
        assertEquals(200, ok.status(), ok.toString());
        assertEquals("1", col(b, "status"));
        assertEquals("offline", col(b, "payment_mode"));
        assertEquals("홍길동", col(b, "depositor_name"));
        assertEquals("deposit_confirmed", col(b, "stage"));
        assertEquals(0L, app.count("SELECT count(*) FROM deposit_links WHERE booking_id = $1", b), "the texted link stops working");
        assertEquals(1L, app.count("SELECT count(*) FROM booking_events WHERE booking_id = $1 AND kind = 'money' AND to_value = 'deposit_confirmed'", b));
        assertEquals(1L, app.count("SELECT count(*) FROM audit_log WHERE action = 'deposit.manual_confirm' AND target = $1", b.toString()));
        Res detail = app.call("GET", "/v1/admin/bookings/" + b, consultant.token(), null);
        assertEquals("offline", detail.at("office", "payment_mode"), detail.toString());
        assertEquals(Boolean.TRUE, detail.at("office", "enabled"), "the console shows the office money actions");
        assertEquals(1L, app.count("SELECT count(*) FROM audit_log WHERE action = 'owner.notice_skipped' AND target = $1 AND data ->> 'kind' = 'deposit.manual_confirm'",
                other.id().toString()), "the other admin is told");
        assertEquals(0L, app.count("""
                SELECT count(*) FROM audit_log l JOIN staff s ON s.id::text = l.target WHERE l.action = 'owner.notice_skipped'
                   AND l.data ->> 'kind' = 'deposit.manual_confirm' AND (s.id = $1 OR s.is_owner)""", admin.id()), "never the actor, never the developer row");
        assertEquals("already_confirmed", post(path, other, body, true).code());
        assertTrue(toss.calls.isEmpty(), "no Toss call for a transfer");
    }

    @Test
    void aManualRefundNeedsTwoAdminsAndTheDepositorsName() throws Exception {
        UUID tossPaid = phoneOrder(app.customer());
        Object form = Json.obj("amount", 20_000L, "bank", "국민은행", "account_number", "110-123-456789", "holder", "홍 길동");
        assertEquals("not_offline_booking", post("/v1/admin/bookings/" + tossPaid + "/manual-refund", admin, form, true).code());

        Customer customer = app.customer();
        UUID b = confirmByHand(phoneOrder(customer), "홍길동");
        String path = "/v1/admin/bookings/" + b + "/manual-refund";
        assertEquals(403, post(path, consultant, form, true).status());
        assertEquals("stepup_required", post(path, admin, form, false).code());
        assertEquals("holder_mismatch", post(path, admin, Json.obj("amount", 20_000L, "bank", "국민은행", "account_number", "110-123-456789", "holder", "김철수"), true).code());
        assertEquals("refund_exceeds_paid", post(path, admin, Json.obj("amount", DEPOSIT + 1, "bank", "국민은행", "account_number", "110-123-456789", "holder", "홍길동"), true).code());
        assertEquals("invalid_account", post(path, admin, Json.obj("amount", 1L, "bank", "국민은행", "account_number", "12", "holder", "홍길동"), true).code());
        Res asked = post(path, admin, form, true);
        assertEquals(200, asked.status(), asked.toString());
        assertEquals(Boolean.TRUE, asked.at("manual"));
        assertEquals("pending", asked.at("state"));
        String id = (String) asked.at("id");
        assertFalse(Sql.on(app.db, "SELECT bank_enc FROM refund_requests WHERE id = $1::uuid", id).query(String.class).single().contains("456789"), "sealed");
        assertEquals("refund_request_open", post(path, admin, form, true).code());

        String approve = "/v1/admin/refund-requests/" + id + "/approve";
        String account = "/v1/admin/refund-requests/" + id + "/account";
        assertEquals("refund_request_not_approved", app.call("GET", account, other.token(), null, "x-step-up", other.stepup()).code());
        assertEquals(403, post(approve, admin, null, true).status(), "the requester never approves");
        assertEquals("stepup_required", post(approve, other, null, false).code());
        Res ok = post(approve, other, null, true);
        assertEquals(200, ok.status(), ok.toString());
        assertEquals("approved", ok.at("state"));
        assertEquals(20_000L, ((Number) ok.at("refunded")).longValue());
        assertEquals(other.id().toString(), ok.at("approved_by"));
        assertEquals("refund_request_closed", post(approve, app.staff("admin"), null, true).code());
        assertTrue(toss.callsOf("cancel").isEmpty(), "a manual refund never calls Toss");

        assertEquals("stepup_required", app.call("GET", account, other.token(), null).code());
        Res shown = app.call("GET", account, other.token(), null, "x-step-up", other.stepup());
        assertEquals(200, shown.status(), shown.toString());
        assertEquals("110123456789", shown.at("account"));
        assertEquals("국민은행", shown.at("bank"));
        assertEquals(1L, app.count("SELECT count(*) FROM audit_log WHERE action = 'pii.reveal' AND target = $1", id));
        String sent = "/v1/admin/refund-requests/" + id + "/transferred";
        assertEquals(403, post(sent, consultant, null, true).status());
        assertEquals("stepup_required", post(sent, admin, null, false).code());
        Res done = post(sent, admin, null, true);
        assertEquals(200, done.status(), done.toString());
        assertNotNull(done.at("transferred_at"));
        assertEquals("refund_request_not_transferable", post(sent, other, null, true).code(), "recorded once");
        assertEquals("refund_transferred", app.call("GET", account, other.token(), null, "x-step-up", other.stepup()).code(), "no reveal after the transfer");
        assertEquals(1L, app.count("SELECT count(*) FROM audit_log WHERE action = 'refund_request.transferred' AND target = $1", id));

        // What is left to give back is what was paid less the approved manual refunds.
        Object rest = Json.obj("amount", DEPOSIT - 20_000 + 1, "bank", "국민은행", "account_number", "110123456789", "holder", "홍길동");
        assertEquals("refund_exceeds_paid", post(path, other, rest, true).code());
        Res last = post(path, other, Json.obj("amount", DEPOSIT - 20_000, "bank", "국민은행", "account_number", "110123456789", "holder", "홍길동"), true);
        assertEquals(200, last.status(), last.toString());
        assertEquals(200, post("/v1/admin/refund-requests/" + last.at("id") + "/reject", admin, null, true).status(), "the other admin may reject it");
        assertEquals("refund_request_not_transferable", post("/v1/admin/refund-requests/" + last.at("id") + "/transferred", admin, null, true).code());

        // A deleted customer's closed booking keeps no typed bank account.
        Sql.on(app.db, "UPDATE bookings SET status = -1 WHERE id = $1", b).update();
        Sql.on(app.db, "UPDATE users SET deleted_at = now() WHERE id = $1", customer.id()).update();
        malkkeum.api.jobs.Retention.pseudonymiseClosedBookings(app.db, customer.id());
        assertEquals(404, app.call("GET", account, other.token(), null, "x-step-up", other.stepup()).status());
        assertEquals(0L, app.count("SELECT count(*) FROM refund_requests WHERE booking_id = $1 AND (holder IS NOT NULL OR bank_enc <> 'erased')", b));
    }

    @Test
    void aPayeeAccountChangeNeedsAnotherAdmin() throws Exception {
        UUID leader = app.db.sql("INSERT INTO pros (phone, name, kind) VALUES (?, 'Leader', 'crew') RETURNING id")
                .params("0107" + (1_000_000 + (long) (Math.random() * 8_999_999))).query(UUID.class).single();
        String put = "/v1/admin/payout-accounts/" + leader;
        Object acct = Json.obj("bank", "신한은행", "account_number", "110-555-123456", "holder", "이영희");
        assertEquals(403, app.call("PUT", put, consultant.token(), acct, "x-step-up", consultant.stepup()).status());
        assertEquals("stepup_required", app.call("PUT", put, admin.token(), acct).code());
        Res changed = app.call("PUT", put, admin.token(), acct, "x-step-up", admin.stepup());
        assertEquals(200, changed.status(), changed.toString());
        assertEquals("3456", changed.at("account_last4"));
        assertNull(changed.at("account_number"));
        assertEquals(Boolean.FALSE, Sql.on(app.db, "SELECT verified_at IS NOT NULL FROM payout_accounts WHERE pro_id = $1", leader).query(Boolean.class).single());

        Res pending = app.call("GET", "/v1/admin/payout-accounts", admin.token(), null);
        assertTrue(pending.toString().contains(leader.toString()), pending.toString());
        assertTrue(pending.toString().contains("j7a"), "the list names who typed it: " + pending);
        assertFalse(pending.toString().contains("555123456"), "never the account number");
        String approve = put + "/approve";
        Object seen = Json.obj("changed_at", changedAt(leader));
        assertEquals(403, app.call("POST", approve, admin.token(), seen, "x-step-up", admin.stepup()).status(), "the admin who typed it cannot approve it");
        assertEquals("invalid_changed_at", app.call("POST", approve, other.token(), Json.obj("changed_at", "x"), "x-step-up", other.stepup()).code());
        assertEquals("account_changed", app.call("POST", approve, other.token(), Json.obj("changed_at", "2020-01-01T00:00:00Z"), "x-step-up", other.stepup()).code(),
                "only the change the approver looked at");
        Res ok = app.call("POST", approve, other.token(), seen, "x-step-up", other.stepup());
        assertEquals(200, ok.status(), ok.toString());
        assertEquals(other.id(), Sql.on(app.db, "SELECT approved_by FROM payout_accounts WHERE pro_id = $1 AND verified_at IS NOT NULL AND approved_at IS NOT NULL", leader)
                .query(UUID.class).single());
        assertEquals("account_not_pending", app.call("POST", approve, admin.token(), seen, "x-step-up", admin.stepup()).code());
        assertEquals(404, app.call("POST", "/v1/admin/payout-accounts/" + UUID.randomUUID() + "/approve", other.token(), seen, "x-step-up", other.stepup()).status());

        // A partner's own change goes back to waiting, and any admin may approve it.
        UUID partner = app.db.sql("INSERT INTO pros (phone, name) VALUES (?, 'Partner') RETURNING id")
                .params("0108" + (1_000_000 + (long) (Math.random() * 8_999_999))).query(UUID.class).single();
        String pro = Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), partner, Auth.Role.PRO);
        assertEquals(200, app.call("PUT", "/v1/partner/payout-account", pro, acct).status());
        assertEquals(Boolean.TRUE, Sql.on(app.db, "SELECT verified_at IS NULL AND changed_at IS NOT NULL AND changed_by IS NULL FROM payout_accounts WHERE pro_id = $1", partner)
                .query(Boolean.class).single());
        Object partnerSeen = Json.obj("changed_at", changedAt(partner));
        // Another admin types a different account after the approver opened the list: the approval must not take it.
        assertEquals(200, app.call("PUT", "/v1/admin/payout-accounts/" + partner, other.token(),
                Json.obj("bank", "신한은행", "account_number", "110-999-000111", "holder", "이영희"), "x-step-up", other.stepup()).status());
        assertEquals("account_changed", app.call("POST", "/v1/admin/payout-accounts/" + partner + "/approve", admin.token(), partnerSeen, "x-step-up", admin.stepup()).code());
        assertEquals(200, app.call("POST", "/v1/admin/payout-accounts/" + partner + "/approve", admin.token(), Json.obj("changed_at", changedAt(partner)),
                "x-step-up", admin.stepup()).status());
    }

    /** {@code changed_at} as the pending list shows it. */
    private static String changedAt(UUID pro) {
        return Sql.on(app.db, "SELECT changed_at FROM payout_accounts WHERE pro_id = $1", pro).query(OffsetDateTime.class).single().toInstant().toString();
    }
}
