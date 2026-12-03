package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callKeyed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Booking checkouts (pay-now with consult-first off, dev gateway): the draft frozen at create, the booking made at
 * settlement under the slot lock, points taken once, a payment bound to its checkout, maintenance. rust: tests/points.rs
 * (checkout_debits_points_once_and_cancel_returns_them, checkout_refuses_points_over_balance_cap_or_total,
 * checkout_fails_whole_when_the_balance_is_gone_at_settlement, cancel_fee_is_kept_from_points_and_cash_alike),
 * tests/payment_integrity.rs (the dev-mode cases), tests/config.rs (maintenance_refuses_booking_checkouts_confirmations_
 * and_subscriptions) and tests/consult_flow.rs (the booking checkout closed while consult-first is on).
 */
class BookingCheckoutTest {
    final Target app = Target.underTest();

    @BeforeEach
    void fresh() {
        assumeTrue(Bk.enabled(), "CONTRACT_DATABASE_URL, CONTRACT_JWT_SECRET and CONTRACT_DATA_KEY not set");
        Bk.reset();
        Bk.setting("consult_first", "false");
        Common.exec("DELETE FROM refund_queue");
        Common.exec("DELETE FROM checkouts");
    }

    static Map<String, Object> studio(Bk.Customer c, int days) {
        return Map.of("service_code", "studio", "address_id", c.address().toString(), "visit_date", Bk.todayKst().plusDays(days).toString(),
                "start_hour", 9, "visit_notes", Map.of());
    }

    static Map<String, Object> checkoutBody(Bk.Customer c, int days, long points) {
        return Map.of("kind", "booking", "method", "card", "points", points, "booking", studio(c, days));
    }

    static void enablePoints() {
        Common.exec("""
                INSERT INTO settings (key, value) VALUES ('points_policy', '{"enabled": true, "earn_bps": 1000, "welcome_points": 0, "referral_points": 0,
                  "expiry_days": 365, "notify_days": 30, "max_use_bps": 10000}'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value""");
    }

    static void setCap(long bps) {
        Common.exec("UPDATE settings SET value = jsonb_set(value, '{max_use_bps}', to_jsonb($1::bigint)) WHERE key = 'points_policy'", bps);
    }

    /** points::grant: a new lot that expires with the policy. */
    static void grant(UUID user, long amount, String key) {
        Common.exec("""
                INSERT INTO points_ledger (id, user_id, kind, amount, lot_id, expires_at, idempotency_key)
                SELECT g, $1, 'grant', $2, g, now() + interval '365 days', $3 FROM gen_random_uuid() g""", user, amount, key);
    }

    long balance(Bk.Customer c) {
        Common.Res b = call(app, "GET", "/v1/me/points", c.token(), null);
        assertEquals(200, b.status(), b.toString());
        return b.body().get("balance").asLong();
    }

    static List<Long> spendRows(UUID user) {
        List<Object> r = Common.rows("SELECT COUNT(DISTINCT booking_id), COALESCE(-SUM(amount), 0)::bigint FROM points_ledger WHERE user_id = $1 AND kind = 'spend'", user)
                .get(0);
        return List.of(((Number) r.get(0)).longValue(), ((Number) r.get(1)).longValue());
    }

    Common.Res confirm(Bk.Customer c, Object checkout, String paymentId) {
        return call(app, "POST", "/v1/checkouts/" + checkout + "/confirm", c.token(), Map.of("payment_id", paymentId));
    }

    @Test
    void checkoutDebitsPointsOnceAndCancelReturnsThem() {
        enablePoints();
        Bk.Customer c = Bk.customer(app, "010-6100-0011");
        grant(c.user(), 20_000, "seed:11:" + c.user());
        // Same Idempotency-Key twice: one checkout.
        Map<String, Object> body = checkoutBody(c, 10, 10_000);
        Common.Res intent = callKeyed(app, "POST", "/v1/checkouts", c.token(), body, "ck-create-11");
        assertEquals(200, intent.status(), intent.toString());
        Common.Res replay = callKeyed(app, "POST", "/v1/checkouts", c.token(), body, "ck-create-11");
        assertEquals(intent.str("id"), replay.str("id"), "replayed, not a second checkout");
        long total = intent.body().get("total").asLong();
        assertEquals(List.of(10_000L, total - 10_000), List.of(intent.body().get("points").asLong(), intent.body().get("amount").asLong()), "PG charges the rest");
        assertEquals(20_000, balance(c), "nothing is debited before the payment settles");
        assertEquals("booking", Common.one("SELECT kind FROM checkouts WHERE id = $1", UUID.fromString(intent.str("id"))));

        // Confirm three times (same key, then no key): one debit, one payment.
        String uri = "/v1/checkouts/" + intent.str("id") + "/confirm";
        Map<String, Object> pay = Map.of("payment_id", "dev:paid");
        Common.Res done = callKeyed(app, "POST", uri, c.token(), pay, "ck-confirm-11");
        assertEquals(List.of(200, "paid"), List.of(done.status(), String.valueOf(done.str("status"))), done.toString());
        Common.Res again = callKeyed(app, "POST", uri, c.token(), pay, "ck-confirm-11");
        Common.Res third = call(app, "POST", uri, c.token(), pay);
        assertEquals(List.of(done.str("booking_id"), done.str("booking_id")), List.of(again.str("booking_id"), third.str("booking_id")));
        assertEquals(List.of(1L, 10_000L), spendRows(c.user()), "exactly one debit");
        assertEquals(10_000, balance(c));

        UUID booking = UUID.fromString(done.str("booking_id"));
        List<Object> money = Common.rows("""
                SELECT b.paid_amount, COALESCE(SUM(p.amount), 0)::bigint, COUNT(p.id), b.status FROM bookings b LEFT JOIN payments p ON p.booking_id = b.id
                 WHERE b.id = $1 GROUP BY b.id""", booking).get(0);
        assertEquals(List.of(total, total - 10_000, 1L, 1L), money.stream().map(v -> ((Number) v).longValue()).toList(),
                "booking is confirmed and paid in full; the PG took only the cash part");

        // A free cancel refunds the cash and gives every point back, once.
        Common.Res cancelled = call(app, "POST", "/v1/bookings/" + booking + "/cancel", c.token(), Map.of());
        assertEquals(200, cancelled.status(), cancelled.toString());
        assertEquals(total - 10_000, ((Number) Common.one("SELECT COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1", booking)).longValue());
        assertEquals(20_000, balance(c), "spent points are back");
    }

    @Test
    void checkoutRefusesPointsOverBalanceCapOrTotal() {
        enablePoints();
        Bk.Customer c = Bk.customer(app, "010-6100-0012");
        grant(c.user(), 5_000, "seed:12:" + c.user());
        Common.Res b = call(app, "POST", "/v1/checkouts", c.token(), checkoutBody(c, 10, 5_001));
        assertEquals(List.of(409, "points_insufficient"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        b = call(app, "POST", "/v1/checkouts", c.token(), checkoutBody(c, 10, -1));
        assertEquals(List.of(400, "points_non_positive"), List.of(b.status(), String.valueOf(b.code())), b.toString());

        setCap(500); // 5% of the total
        b = call(app, "POST", "/v1/checkouts", c.token(), checkoutBody(c, 10, 5_000));
        assertEquals(List.of(409, "points_over_cap"), List.of(b.status(), String.valueOf(b.code())), b.toString());

        setCap(10_000);
        grant(c.user(), 500_000, "seed:12b:" + c.user());
        Common.Res free = call(app, "POST", "/v1/checkouts", c.token(), checkoutBody(c, 10, 0));
        long total = free.body().get("total").asLong();
        b = call(app, "POST", "/v1/checkouts", c.token(), checkoutBody(c, 10, total));
        assertEquals(List.of(400, "points_cover_total"), List.of(b.status(), String.valueOf(b.code())), "the PG cannot charge zero: " + b);
        assertEquals(List.of(0L, 0L), spendRows(c.user()));
    }

    @Test
    void checkoutFailsWholeWhenTheBalanceIsGoneAtSettlement() {
        enablePoints();
        Bk.Customer c = Bk.customer(app, "010-6100-0013");
        grant(c.user(), 6_000, "seed:13:" + c.user());
        Common.Res first = call(app, "POST", "/v1/checkouts", c.token(), checkoutBody(c, 10, 6_000));
        assertEquals(200, first.status(), first.toString());
        Common.Res second = call(app, "POST", "/v1/checkouts", c.token(), checkoutBody(c, 12, 6_000));
        // Both checkouts were quoted against the same 6,000 points; only the first to settle gets them.
        assertEquals(200, confirm(c, first.str("id"), "dev:paid").status());
        Common.Res b = confirm(c, second.str("id"), "dev:paid");
        assertEquals(List.of(409, "points_insufficient"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        assertEquals(List.of(1L, 6_000L), spendRows(c.user()), "the failed checkout debits nothing");
        List<Object> row = Common.rows("SELECT status, result_booking_id FROM checkouts WHERE id = $1", UUID.fromString(second.str("id"))).get(0);
        assertEquals(new ArrayList<>(java.util.Arrays.asList("failed", null)), row, "no booking without its points");
    }

    @Test
    void cancelFeeIsKeptFromPointsAndCashAlike() {
        enablePoints();
        Common.exec("""
                INSERT INTO settings (key, value) VALUES ('cancel_policy', '{"tiers": [{"min_days": 3, "percent": 0}, {"min_days": -100, "percent": 50}],
                  "min_fee": 0, "reschedule_min_days": 2}'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value""");
        Bk.Customer c = Bk.customer(app, "010-6100-0014");
        grant(c.user(), 10_000, "seed:14:" + c.user());
        // 2 days out, still in the 50% tier.
        Common.Res intent = call(app, "POST", "/v1/checkouts", c.token(), checkoutBody(c, 2, 10_000));
        assertEquals(200, intent.status(), intent.toString());
        long total = intent.body().get("total").asLong();
        Common.Res done = confirm(c, intent.str("id"), "dev:paid");
        assertEquals(200, done.status(), done.toString());
        String booking = done.str("booking_id");
        long fee = call(app, "GET", "/v1/bookings/" + booking + "/cancel-preview", c.token(), null).body().get("fee").asLong();
        assertEquals(total / 2, fee);
        Common.Res b = call(app, "POST", "/v1/bookings/" + booking + "/cancel", c.token(), Map.of("accepted_fee", fee));
        assertEquals(200, b.status(), b.toString());
        long refunded = ((Number) Common.one("SELECT COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1", UUID.fromString(booking)))
                .longValue();
        long back = balance(c);
        assertTrue(back >= 4_999 && back <= 5_000, "half the points come back, not all: " + back);
        assertTrue(refunded + back <= total - fee && refunded + back >= total - fee - 2, "cash " + refunded + " + points " + back + " is the policy refund");
    }

    // ------------------------------------------------------------------ payment_integrity.rs (dev mode)

    UUID newCheckout(Bk.Customer c, int days) {
        Common.Res intent = call(app, "POST", "/v1/checkouts", c.token(), Map.of("kind", "booking", "method", "card", "booking", studio(c, days)));
        assertEquals(200, intent.status(), intent.toString());
        return UUID.fromString(intent.str("id"));
    }

    static String checkoutStatus(UUID id) { return Common.one("SELECT status FROM checkouts WHERE id = $1", id); }

    static long refunds() { return Common.count("SELECT count(*) FROM refund_queue"); }

    /** Checkout A paid with its own id (the Toss orderId). Returns (checkout A, booking A). */
    UUID[] paidCheckout(Bk.Customer c) {
        UUID a = newCheckout(c, 10);
        Common.Res done = confirm(c, a, a.toString());
        assertEquals(List.of(200, "paid"), List.of(done.status(), String.valueOf(done.str("status"))), done.toString());
        assertEquals(0, refunds());
        return new UUID[] {a, UUID.fromString(done.str("booking_id"))};
    }

    static void assertAUntouched(UUID a, UUID booking, UUID user) {
        assertEquals("paid", checkoutStatus(a));
        assertEquals(List.of("paid", 0L), Common.rows("SELECT status, refunded_amount FROM payments WHERE booking_id = $1", booking).get(0),
                "A's payment is not refunded");
        assertEquals(1, Common.count("SELECT count(*) FROM bookings WHERE user_id = $1", user), "no second booking");
        assertEquals(0, refunds(), "no provider refund was attempted");
    }

    @Test
    void aForeignPaymentWithAnotherAmountIsRefusedWithoutRefundingIt() {
        Bk.Customer c = Bk.customer(app, "010-7100-0001");
        UUID[] a = paidCheckout(c);
        UUID b = newCheckout(c, 12);
        Common.exec("UPDATE checkouts SET amount = amount + 1000 WHERE id = $1", b);
        Common.Res body = confirm(c, b, a[0].toString());
        assertEquals(List.of(400, "payment_not_for_checkout"), List.of(body.status(), String.valueOf(body.code())), body.toString());
        assertEquals("pending", checkoutStatus(b), "B is left as it was");
        assertAUntouched(a[0], a[1], c.user());
    }

    @Test
    void aForeignPaymentWithTheSameAmountBooksNothing() {
        Bk.Customer c = Bk.customer(app, "010-7100-0002");
        UUID[] a = paidCheckout(c);
        UUID b = newCheckout(c, 12);
        Common.Res body = confirm(c, b, a[0].toString());
        assertEquals(List.of(400, "payment_not_for_checkout"), List.of(body.status(), String.valueOf(body.code())), body.toString());
        // A dev id bound to another checkout is refused the same way.
        body = confirm(c, b, "dev:paid:" + a[0]);
        assertEquals(List.of(400, "payment_not_for_checkout"), List.of(body.status(), String.valueOf(body.code())), body.toString());
        assertEquals("pending", checkoutStatus(b));
        assertAUntouched(a[0], a[1], c.user());
    }

    @Test
    void devPaymentIdsAreBoundToTheirCheckout() {
        Bk.Customer c = Bk.customer(app, "010-7100-0003");
        UUID first = newCheckout(c, 10);
        UUID second = newCheckout(c, 12);
        for (UUID ck : List.of(first, second)) {
            Common.Res done = confirm(c, ck, "dev:paid");
            assertEquals(200, done.status(), done.toString());
            Common.Res again = confirm(c, ck, "dev:paid");
            assertEquals(List.of(200, done.str("booking_id")), List.of(again.status(), again.str("booking_id")), "re-confirming is idempotent: " + again);
        }
        List<Object> ids = Common.rows("SELECT provider_tx_id FROM payments p JOIN bookings b ON b.id = p.booking_id WHERE b.user_id = $1 ORDER BY 1", c.user())
                .stream().map(r -> r.get(0)).toList();
        List<String> want = new ArrayList<>(List.of("dev:paid:" + first, "dev:paid:" + second));
        want.sort(null);
        assertEquals(want, ids, "one stored payment id per checkout");
    }

    @Test
    void partialCancelWebhookLeavesTheRefundedAmountAlone() {
        Bk.Customer c = Bk.customer(app, "010-7100-0005");
        UUID[] a = paidCheckout(c);
        Common.exec("UPDATE payments SET refunded_amount = 1000, status = 'partially_refunded' WHERE booking_id = $1", a[1]);
        Map<String, Object> body = Map.of("eventType", "PAYMENT_STATUS_CHANGED", "data", Map.of("orderId", a[0].toString(), "status", "PARTIAL_CANCELED"));
        assertEquals(200, call(app, "POST", "/v1/webhooks/tosspayments", null, body).status());
        assertEquals(200, call(app, "POST", "/v1/webhooks/tosspayments", null, body).status());
        assertEquals(List.of("partially_refunded", 1000L), Common.rows("SELECT status, refunded_amount FROM payments WHERE booking_id = $1", a[1]).get(0),
                "a repeated partial-cancel event moves no money");
        assertEquals("paid", checkoutStatus(a[0]));
        assertEquals(0, refunds(), "no compensating refund was queued");
    }

    @Test
    void aLatePaymentWhoseSlotIsGoneIsRefunded() {
        Bk.Customer c = Bk.customer(app, "010-7100-0006");
        UUID ck = newCheckout(c, 10);
        Common.exec("UPDATE checkouts SET expires_at = now() - interval '1 minute' WHERE id = $1", ck);
        Bk.capacity(9, 0);
        Common.Res body = confirm(c, ck, ck.toString());
        assertEquals(List.of(409, "checkout_refunded"), List.of(body.status(), String.valueOf(body.code())), body.toString());
        assertEquals("refunded", checkoutStatus(ck));
        assertEquals(0, Common.count("SELECT count(*) FROM bookings WHERE user_id = $1", c.user()), "no booking for a slot that is gone");
        assertEquals(1, Common.count("SELECT count(*) FROM notifications WHERE owner_role = 'customer' AND owner_id = $1 AND kind = 'payment.refunded'", c.user()));
    }

    @Test
    void aStaleExpectedTotalIsAPriceChangeAndAQuoteServiceIsNotPayable() {
        Bk.Customer c = Bk.customer(app, "010-7100-0007");
        Common.Res b = call(app, "POST", "/v1/checkouts", c.token(), Map.of("kind", "booking", "method", "card", "expected_total", 1, "booking", studio(c, 10)));
        assertEquals(List.of(409, "price_changed"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        Map<String, Object> move = new java.util.HashMap<>(studio(c, 10));
        move.put("service_code", "move_out");
        move.put("start_hour", 8);
        move.put("answers", Common.JSON.readValue(QuoteChatTest.MOVE_ANSWERS, Map.class));
        b = call(app, "POST", "/v1/checkouts", c.token(), Map.of("kind", "booking", "method", "card", "booking", move));
        assertEquals(List.of(400, "quote_not_payable"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        assertEquals(0, Common.count("SELECT count(*) FROM checkouts WHERE user_id = $1", c.user()), "no row for a refused intent");
    }

    @Test
    void aNewInstallStartsEveryBookingWithAConsultation() {
        // No stored switch: the default (consult_first on) holds, as on a fresh install or after migration 9926.
        Common.exec("DELETE FROM settings WHERE key = 'reg.consult_first'");
        Bk.Customer c = Bk.customer(app, "010-7190-0003");
        Common.Res b = call(app, "POST", "/v1/checkouts", c.token(), Map.of("kind", "booking", "method", "card", "booking", studio(c, 11)));
        assertEquals(List.of(400, "consultation_required"), List.of(b.status(), String.valueOf(b.code())), b.toString());
    }

    @Test
    void withPayNowOnAFixedServiceIsPaidInFullAtBookingWithNoConsultation() {
        Bk.Customer c = Bk.customer(app, "010-7190-0001");
        Common.Res intent = call(app, "POST", "/v1/checkouts", c.token(), Map.of("kind", "booking", "method", "card", "booking", studio(c, 11)));
        assertEquals(200, intent.status(), "payable at booking: " + intent);
        long total = intent.body().get("total").asLong();
        assertTrue(total > 0, "the final price is set by the server: " + intent);
        assertEquals(total, intent.body().get("amount").asLong(), "the card pays the whole price, nothing later");
        Common.Res done = confirm(c, intent.str("id"), "dev:paid");
        assertEquals(List.of(200, "paid"), List.of(done.status(), String.valueOf(done.str("status"))), done.toString());
        List<Object> row = Common.rows("SELECT status, paid_amount FROM bookings WHERE id = $1", UUID.fromString(done.str("booking_id"))).get(0);
        assertEquals(List.of(1L, total), row.stream().map(v -> ((Number) v).longValue()).toList(), "confirmed and paid, not a consultation");
    }

    @Test
    void aStoreAppBuiltForConsultFirstStillBooksAConsultationWithPayNowOn() {
        // Store builds before pay-now send POST /v1/bookings with no payment method; they must not start failing.
        Bk.Customer c = Bk.customer(app, "010-7190-0002");
        Common.Res b = call(app, "POST", "/v1/bookings", c.token(), studio(c, 13));
        assertEquals(200, b.status(), "an old app keeps working: " + b);
        List<Object> row = Common.rows("SELECT status FROM bookings WHERE id = $1", UUID.fromString(b.str("id"))).get(0);
        assertEquals(0L, ((Number) row.get(0)).longValue(), "a consultation request, nothing charged");
    }

    @Test
    void aBookingCheckoutIsClosedWhileConsultFirstIsOn() {
        Bk.setting("consult_first", "true");
        Bk.Customer c = Bk.customer(app, "010-7100-0008");
        Common.Res b = call(app, "POST", "/v1/checkouts", c.token(), Map.of("kind", "booking", "method", "card", "booking", studio(c, 10)));
        assertEquals(List.of(400, "consultation_required"), List.of(b.status(), String.valueOf(b.code())), b.toString());
    }

    @Test
    void maintenanceRefusesBookingCheckoutsConfirmationsAndSubscriptions() {
        Bk.Customer c = Bk.customer(app, "010-7300-0001");
        Map<String, Object> checkout = Map.of("kind", "booking", "method", "card", "booking", studio(c, 12));
        // A checkout made before maintenance: confirming it would still create the booking, so it is refused too.
        Common.Res intent = call(app, "POST", "/v1/checkouts", c.token(), checkout);
        assertEquals(200, intent.status(), intent.toString());
        Object[] owner = Common.staffToken("staff_admin");
        Common.makeOwner((UUID) owner[1]);
        String token = (String) owner[0];
        String saved = Common.one("SELECT value::text FROM settings WHERE key = 'app_config'");
        Common.Res b = call(app, "PUT", "/v1/admin/config", token, Map.of("maintenance", Map.of("on", true)));
        assertEquals(200, b.status(), b.toString());
        try {
            b = call(app, "POST", "/v1/checkouts", c.token(), checkout);
            assertEquals(List.of(503, "maintenance"), List.of(b.status(), String.valueOf(b.code())), b.toString());
            b = confirm(c, intent.str("id"), "p-1");
            assertEquals(List.of(503, "maintenance"), List.of(b.status(), String.valueOf(b.code())), b.toString());
            b = call(app, "POST", "/v1/subscriptions", c.token(), Map.of("service_code", "studio", "address_id", c.address().toString(), "payment_method_id",
                    c.card().toString(), "cadence_weeks", 1, "weekday", 1, "start_hour", 9));
            assertEquals(List.of(503, "maintenance"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        } finally {
            assertEquals(200, call(app, "PUT", "/v1/admin/config", token, Map.of("maintenance", Map.of("on", false))).status());
            // The shared database keeps the document the other suites expect.
            if (saved == null) Common.exec("DELETE FROM settings WHERE key = 'app_config'");
            else Common.exec("UPDATE settings SET value = $1::jsonb WHERE key = 'app_config'", saved);
        }
    }
}
