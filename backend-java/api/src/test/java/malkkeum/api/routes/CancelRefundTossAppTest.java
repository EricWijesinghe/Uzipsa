package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Staff cancels against the fake Toss API with the app in production mode: the console cancel (routes/admin.rs::cancel)
 * refunds through Toss once, names the staff member, checks the live staff row, and sends a legacy PortOne payment to
 * staff instead of to Toss. Ports of tests/cancel_refund.rs (customer_and_staff_cancelling_at_once_refund_once,
 * deactivated_or_demoted_staff_cannot_move_money, staff_cancel_refund_names_the_staff_member,
 * cancelling_a_booking_paid_through_portone_goes_to_staff_for_a_console_refund). The paid booking is written as the
 * saved-card booking route writes it (a full payment on the Toss 자동결제 MID, known to the fake).
 */
class CancelRefundTossAppTest {
    private static final String PROVIDER = "tosspayments_billing";
    private static final long PRICE = 50_000;
    private static MoneyApp app;
    private static FakeToss toss;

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
            app.db.sql("DELETE FROM settings WHERE key = 'cancel_policy'").update();
            app.clearToss();
            app.close();
        }
        if (toss != null) toss.close();
    }

    @BeforeEach
    void fresh() {
        toss.reset();
        app.setToss(FakeToss.card(true));
        app.db.sql("DELETE FROM settings WHERE key = 'cancel_policy'").update();
    }

    /** A confirmed booking {@code days} out, paid in full on the saved card. Returns {booking, order}. */
    private static Object[] book(Customer c, int days) {
        String order = "full-" + UUID.randomUUID().toString().replace("-", "");
        UUID id = Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, paid_amount)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, 1, $5, $5, $5) RETURNING id""",
                "CR" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), c.id(), MoneyApp.SERVICE,
                LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(days), PRICE).query(UUID.class).single();
        Sql.on(app.db, "INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key) VALUES ($1, $2, 'full', 'paid', $3, $4, $5)",
                id, PRICE, PROVIDER, order, id + ":full").update();
        toss.paid(order, PRICE);
        return new Object[] {id, order};
    }

    private static long refunded(UUID booking) {
        return app.count("SELECT COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1", booking);
    }

    private static int status(UUID booking) { return Sql.on(app.db, "SELECT status FROM bookings WHERE id = $1", booking).query(Integer.class).single(); }

    private static Res staffCancel(String token, UUID booking) throws Exception {
        return app.call("POST", "/v1/admin/bookings/" + booking + "/cancel", token, Map.of());
    }

    /** An admin's refunding cancel asks for the password again (a step-up). */
    private static Res adminCancel(MoneyApp.Staff admin, UUID booking) throws Exception {
        return app.call("POST", "/v1/admin/bookings/" + booking + "/cancel", admin.token(), Map.of(), "x-step-up", admin.stepup());
    }

    @Test
    void staffCancelRefundNamesTheStaffMember() throws Exception {
        Customer c = app.customer();
        UUID id = (UUID) book(c, 10)[0];
        MoneyApp.Staff admin = app.staff("admin");
        Res r = adminCancel(admin, id);
        assertEquals(200, r.status(), r.toString());
        List<List<Object>> actors = Sql.on(app.db, "SELECT actor_role, actor_id FROM audit_log WHERE action = 'payment.refund' AND data->>'booking' = $1 ORDER BY created_at, id",
                id.toString()).query((rs, n) -> List.<Object>of(rs.getString(1), rs.getObject(2, UUID.class))).list();
        assertEquals(List.of(List.of("staff", admin.id())), actors);
        assertEquals(PRICE, refunded(id));
        assertEquals(1, toss.callsOf("cancel").size(), "one provider cancel");
    }

    @Test
    void customerAndStaffCancellingAtOnceRefundOnce() throws Exception {
        // Free 3+ days ahead; 50% for anything closer.
        app.db.sql("""
                INSERT INTO settings (key, value) VALUES ('cancel_policy', '{"tiers": [{"min_days": 3, "percent": 0}, {"min_days": -100, "percent": 50}],
                  "min_fee": 0, "reschedule_min_days": 2}'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value""").update();
        Customer c = app.customer();
        UUID id = (UUID) book(c, 2)[0];
        Res preview = app.call("GET", "/v1/bookings/" + id + "/cancel-preview", c.token(), null);
        assertEquals(200, preview.status(), preview.toString());
        long fee = (Long) preview.at("fee");
        // An admin: a consultant's cancel refunds nothing, it leaves a request (DeveloperGuardAppTest).
        String staff = app.staffToken("admin");
        CompletableFuture<Res> customer = CompletableFuture.supplyAsync(() -> call("POST", "/v1/bookings/" + id + "/cancel", c.token(), Json.obj("accepted_fee", fee)));
        CompletableFuture<Res> desk = CompletableFuture.supplyAsync(() -> call("POST", "/v1/admin/bookings/" + id + "/cancel", staff, Map.of()));
        Res a = customer.join();
        Res b = desk.join();
        assertEquals(1, (a.status() == 200 ? 1 : 0) + (b.status() == 200 ? 1 : 0), "exactly one cancel wins: " + a + " / " + b);
        assertEquals(1, toss.callsOf("cancel").size(), "one provider cancel");
        long back = refunded(id);
        assertTrue(back == PRICE || back == PRICE - fee, "one of the two refunds, never both: " + back);
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'booking.cancel' AND target = $1", id.toString()));
    }

    private static Res call(String method, String path, String token, Object body) {
        try {
            return app.call(method, path, token, body);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void deactivatedOrDemotedStaffCannotMoveMoney() throws Exception {
        Customer c = app.customer();
        UUID id = (UUID) book(c, 10)[0];
        int before = status(id);
        MoneyApp.Staff consultant = app.staff("consultant");
        app.db.sql("UPDATE staff SET active = false WHERE id = ?").params(consultant.id()).update();
        Res r = staffCancel(consultant.token(), id);
        assertEquals(401, r.status(), "a deactivated token is refused within its TTL: " + r);
        assertTrue(toss.callsOf("cancel").isEmpty());
        assertEquals(before, status(id));

        MoneyApp.Staff admin = app.staff("admin");
        app.db.sql("UPDATE staff SET role = 'consultant' WHERE id = ?").params(admin.id()).update();
        r = app.call("POST", "/v1/admin/settlements/run-payouts", admin.token(), Json.obj("date", LocalDate.now(ZoneId.of("Asia/Seoul")).toString()),
                "x-step-up", admin.stepup());
        assertEquals(403, r.status(), "a demoted owner's admin token cannot run payouts: " + r);
    }

    @Test
    void cancellingABookingPaidThroughPortoneGoesToStaffForAConsoleRefund() throws Exception {
        Customer c = app.customer();
        Object[] b = book(c, 10);
        UUID id = (UUID) b[0];
        String tx = (String) b[1];
        app.db.sql("UPDATE payments SET provider = 'portone' WHERE booking_id = ?").params(id).update();
        app.db.sql("DELETE FROM ops_failures WHERE integration = 'payment_stuck' AND code = 'retired_gateway'").update();
        Res r = adminCancel(app.staff("admin"), id);
        assertEquals(200, r.status(), r.toString());
        assertEquals(-1, status(id), "the booking is cancelled");
        assertTrue(toss.callsOf("cancel").isEmpty(), "nothing is sent to Toss for a PortOne payment");
        Object[] pay = Sql.on(app.db, "SELECT status, refunded_amount FROM payments WHERE booking_id = $1", id).query((rs, n) -> new Object[] {rs.getString(1), rs.getLong(2)})
                .single();
        assertEquals(List.of("paid", 0L), List.of(pay), "no money moved here, so the books say so");
        assertEquals(0, app.count("SELECT count(*) FROM audit_log WHERE action = 'payment.refund' AND data->>'booking' = $1", id.toString()));
        List<String> summaries = Sql.on(app.db, "SELECT summary FROM cases WHERE booking_id = $1 AND kind = 'payment_dispute' AND source = 'provider'", id)
                .query(String.class).list();
        assertEquals(1, summaries.size(), summaries.toString());
        assertTrue(summaries.get(0).contains(tx) && summaries.get(0).contains(Long.toString(PRICE)), "names the transaction and amount: " + summaries.get(0));
        assertEquals(1, app.count("SELECT count(*) FROM ops_failures WHERE integration = 'payment_stuck' AND code = 'retired_gateway'"));
    }

    @Test
    void aTestPaymentUnderLiveKeysIsRefusedWithItsReasonAndTossIsNotCalled() throws Exception {
        app.setToss(Json.obj("client_key", "live_ck_window0001", "secret_key", "live_sk_window0001", "billing_client_key", "live_ck_billing0001",
                "billing_secret_key", "live_sk_billing0001", "active", true));
        Customer c = app.customer();
        UUID id = (UUID) book(c, 10)[0];
        Sql.on(app.db, "UPDATE payments SET provider_mode = 'test' WHERE booking_id = $1", id).update();
        Res r = adminCancel(app.staff("admin"), id);
        assertEquals("test_mode_payment", r.code(), r.toString());
        assertEquals(0, toss.callsOf("cancel").size(), "a live key never sees a test payment");
        assertEquals(0L, refunded(id));
    }
}
