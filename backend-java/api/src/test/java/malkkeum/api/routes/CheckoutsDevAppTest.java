package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Checkouts, payment requests, refunds and webhooks through the whole app in dev mode (the dev payment fake), on a
 * migrated scratch database. Ports of tests/consult_flow.rs (full payment with a coupon, a coupon covering the price,
 * the Toss checkout paying a request in full, a payment landing after the deadline or after the visit started),
 * tests/payment_integrity.rs (foreign payments, dev ids bound to their checkout, one Toss payment recorded once, a
 * partial-cancel webhook, compensating refunds pending then retried, and landing at once), tests/webhooks.rs (a replayed
 * event settles once, the payout hook, an unknown event), tests/payments.rs (the admin switch) and the checkout lists.
 * Payment requests are written with SQL: the booking and staff payment-request routes are other slices of the port.
 */
class CheckoutsDevAppTest {
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    private static Map<String, Object> depositBody(UUID booking, long deposit, long price) {
        return Json.obj("kind", "deposit", "booking_id", booking.toString(), "method", "card", "expected_deposit", deposit, "expected_final_price", price,
                "expected_quote_message_id", app.quoteMessage(booking));
    }

    private static Res checkout(Customer c, UUID booking, long deposit, long price) throws Exception {
        return app.call("POST", "/v1/checkouts", c.token(), depositBody(booking, deposit, price));
    }

    private static UUID newCheckout(Customer c, UUID booking, long deposit, long price) throws Exception {
        Res r = checkout(c, booking, deposit, price);
        assertEquals(200, r.status(), r.toString());
        return UUID.fromString((String) r.at("id"));
    }

    private static Res confirm(Customer c, UUID ck, String paymentId) throws Exception {
        return app.call("POST", "/v1/checkouts/" + ck + "/confirm", c.token(), Json.obj("payment_id", paymentId));
    }

    private static List<List<Object>> payments(UUID booking) {
        return Sql.on(app.db, "SELECT kind, amount, refunded_amount, status, provider, provider_tx_id, idempotency_key FROM payments WHERE booking_id = $1 ORDER BY created_at",
                booking).query((rs, n) -> List.<Object>of(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7))).list();
    }

    private static long notices(UUID user, String kind) {
        return app.count("SELECT count(*) FROM notifications WHERE owner_role = 'customer' AND owner_id = $1 AND kind = $2", user, kind);
    }

    private static long queued(UUID checkout) { return app.count("SELECT count(*) FROM refund_queue WHERE checkout_id = $1", checkout); }

    @Test
    void tossCheckoutPaysTheRequestInFull() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 80_000, 10_000, 48, 7);
        Res intent = checkout(c, id, 70_000, 80_000);
        assertEquals(200, intent.status(), intent.toString());
        assertEquals(70_000L, intent.at("amount"));
        assertEquals(70_000L, intent.at("total"));
        assertEquals(0L, intent.at("points"));
        assertEquals("청소 예약", intent.at("order_name"));
        assertEquals("tosspayments", intent.at("gateway"));
        assertEquals("", intent.at("channel_key"), "dev mode: no client key");
        assertEquals("card", intent.at("method"));
        UUID ck = UUID.fromString((String) intent.at("id"));
        Object draft = malkkeum.api.core.SerdeJson.parse(app.db.sql("SELECT draft::text FROM checkouts WHERE id = ?").param(ck).query(String.class).single());
        assertEquals(Json.obj("seen", Json.obj("expected_deposit", 70_000L, "expected_final_price", 80_000L, "expected_quote_message_id", app.quoteMessage(id))), draft,
                "the server's locked card is stored with the checkout");

        Res done = confirm(c, ck, "dev:card");
        assertEquals(200, done.status(), done.toString());
        assertEquals("paid", done.at("status"));
        assertEquals(id.toString(), done.at("booking_id"));
        assertNull(done.at("virtual_account"));
        Object[] b = app.booking(id);
        assertEquals(1, b[0]);
        assertEquals(70_000L, b[1]);
        assertEquals(true, b[2], "nothing left to collect after the visit");
        assertEquals(List.of(List.of("full", 70_000L, 0L, "paid", "tosspayments", "dev:card:" + ck, "checkout:" + ck)), payments(id));
        assertEquals("card", app.db.sql("SELECT method FROM checkouts WHERE id = ?").param(ck).query(String.class).single());
        String code = app.db.sql("""
                SELECT m.body->>'code' FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id WHERE t.booking_id = ? ORDER BY m.created_at DESC LIMIT 1""")
                .param(id).query(String.class).single();
        assertEquals("deposit_paid", code);
        Boolean full = app.db.sql("""
                SELECT (m.body->'params'->>'full')::bool FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
                 WHERE t.booking_id = ? AND m.body->>'code' = 'deposit_paid'""").param(id).query(Boolean.class).single();
        assertEquals(true, full);
        assertEquals(1, notices(c.id(), "payment.receipt"));

        Res again = confirm(c, ck, "dev:card");
        assertEquals(200, again.status());
        assertEquals(id.toString(), again.at("booking_id"), "the same payment gets the same booking");
        assertEquals(1, payments(id).size());
        Res next = checkout(c, id, 70_000, 80_000);
        assertEquals(409, next.status());
        assertEquals("already_confirmed", next.code());
    }

    /** rust: tests/quote_chat.rs::a_settle_read_before_the_payment_landed_returns_the_same_booking_and_never_refunds. */
    @Test
    void aSettleReadBeforeThePaymentLandedReturnsTheSameBookingAndNeverRefunds() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 80_000, 0, 48, 7);
        UUID ck = newCheckout(c, id, 80_000, 80_000);
        CheckoutRoutes routes = app.bean(CheckoutRoutes.class);
        // The webhook reads the checkout while it is still pending...
        CheckoutRoutes.CheckoutRow stale = routes.findById(ck).orElseThrow();
        assertEquals("pending", stale.status());
        // ...the client's confirm fulfils it...
        Res done = confirm(c, ck, "dev:paid");
        assertEquals(200, done.status(), done.toString());
        // ...and the webhook settles the same payment from its stale read: same result, no refund.
        CheckoutRoutes.ConfirmResult late = routes.settle(stale, "dev:paid");
        assertEquals(List.of(done.at("status"), done.at("booking_id")), List.of(late.status(), late.bookingId().toString()));
        assertEquals("paid", app.checkout(ck)[0], "never refunded");
        assertEquals(1, app.booking(id)[0], "confirmed");
        assertEquals(0, queued(ck), "nothing refunded");
        assertEquals(1, payments(id).size(), "one payment");
    }

    @Test
    void aStaleCardIsAPriceChangeWithTheCurrentValues() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 45_000, 5_000, 48, 9);
        Res r = checkout(c, id, 45_000, 45_000);
        assertEquals(409, r.status(), r.toString());
        assertEquals("price_changed", r.code());
        assertEquals(40_000L, r.at("error", "current"));
        assertEquals(45_000L, r.at("error", "final_price"));
        assertTrue(((Map<?, ?>) r.at("error")).containsKey("quote_message_id"));
        Res partial = app.call("POST", "/v1/checkouts", c.token(),
                Json.obj("kind", "deposit", "booking_id", id.toString(), "method", "card", "expected_deposit", 40_000L));
        assertEquals(400, partial.status());
        assertEquals("invalid_request", partial.code(), "all three card fields or none");
    }

    @Test
    void aCouponCoveringThePriceConfirmsWithoutACharge() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 45_000, 45_000, 48, 7);
        Res r = checkout(c, id, 0, 45_000);
        assertEquals(400, r.status(), r.toString());
        assertEquals("amount_required", r.code(), "the PG cannot take 0");
        Res paid = app.call("POST", "/v1/bookings/" + id + "/deposit", c.token(),
                Json.obj("expected_deposit", 0L, "expected_final_price", 45_000L, "expected_quote_message_id", app.quoteMessage(id)));
        assertEquals(200, paid.status(), paid.toString());
        assertEquals(1L, paid.at("status"));
        assertEquals(0L, paid.at("paid_amount"));
        assertEquals(true, paid.at("balance_paid"));
        assertEquals(id.toString(), paid.at("id"));
        assertTrue(payments(id).isEmpty(), "nothing charged");
        assertEquals(1, notices(c.id(), "booking.status"), "the customer hears the booking is confirmed");
        assertEquals(0, notices(c.id(), "payment.receipt"), "no money moved: no receipt");
        Res again = app.call("POST", "/v1/bookings/" + id + "/deposit", c.token(), Json.obj());
        assertEquals("already_confirmed", again.code());
        Res balance = app.call("POST", "/v1/bookings/" + id + "/balance", c.token(), Json.obj("payment_method_id", UUID.randomUUID().toString()));
        assertEquals(409, balance.status());
        assertEquals("balance_not_due", balance.code());

        Customer c2 = app.customer();
        UUID id2 = app.request(c2.id(), 45_000, 0, 48, 7);
        Res need = app.call("POST", "/v1/bookings/" + id2 + "/deposit", c2.token(),
                Json.obj("expected_deposit", 45_000L, "expected_final_price", 45_000L, "expected_quote_message_id", app.quoteMessage(id2)));
        assertEquals(400, need.status());
        assertEquals("payment_method_required", need.code(), "an amount above zero still needs a card");
    }

    @Test
    void aPaymentLandingAfterTheDeadlineIsRefunded() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 45_000, 0, 48, 7);
        UUID ck = newCheckout(c, id, 45_000, 45_000);
        Sql.on(app.db, "UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", id).update();
        Res r = confirm(c, ck, "dev:card");
        assertEquals(409, r.status(), r.toString());
        assertEquals("payment_request_expired", r.code());
        Object[] row = app.checkout(ck);
        assertEquals("refunded", row[0], "the money went back");
        assertEquals("payment_request_expired", row[2]);
        assertTrue(payments(id).isEmpty(), "no payment recorded on the booking");
        assertEquals(0, app.booking(id)[0]);
        assertEquals(1, notices(c.id(), "payment.refunded"));
        assertEquals(1L, app.count("SELECT count(*) FROM refund_queue WHERE checkout_id = $1 AND done_at IS NOT NULL AND tx_id = $2", ck, "dev:card:" + ck));
    }

    @Test
    void aPaymentLandingAfterTheVisitStartIsRefunded() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 45_000, 0, 48, 7);
        UUID ck = newCheckout(c, id, 45_000, 45_000);
        Sql.on(app.db, "UPDATE bookings SET visit_date = (now() AT TIME ZONE 'Asia/Seoul')::date - 1 WHERE id = $1", id).update();
        Res r = confirm(c, ck, "dev:card");
        assertEquals("payment_request_expired", r.code(), r.toString());
        assertEquals("refunded", app.checkout(ck)[0]);
        assertEquals(0, app.booking(id)[0], "not confirmed");
    }

    @Test
    void aForeignPaymentIsRefusedWithoutRefundingIt() throws Exception {
        Customer c = app.customer();
        UUID first = app.request(c.id(), 30_000, 0, 48, 7);
        UUID a = newCheckout(c, first, 30_000, 30_000);
        Res paid = confirm(c, a, a.toString());
        assertEquals("paid", paid.at("status"), paid.toString());
        UUID second = app.request(c.id(), 30_000, 0, 48, 8);
        UUID b = newCheckout(c, second, 30_000, 30_000);
        Sql.on(app.db, "UPDATE checkouts SET amount = amount + 1000 WHERE id = $1", b).update();
        for (String foreign : List.of(a.toString(), "dev:paid:" + a, "pay-123")) {
            Res r = confirm(c, b, foreign);
            assertEquals(400, r.status(), foreign + " " + r);
            assertEquals("payment_not_for_checkout", r.code());
        }
        assertEquals("pending", app.checkout(b)[0], "B is left as it was");
        assertEquals("paid", app.checkout(a)[0]);
        assertEquals(List.of("paid", 0L), payments(first).stream().map(p -> List.of(p.get(3), p.get(2))).findFirst().orElseThrow());
        assertEquals(0, queued(a) + queued(b), "no provider refund was attempted");
        assertEquals(0, app.booking(second)[0]);
    }

    @Test
    void devPaymentIdsAreBoundToTheirCheckout() throws Exception {
        Customer c = app.customer();
        UUID r1 = app.request(c.id(), 20_000, 0, 48, 7);
        UUID r2 = app.request(c.id(), 20_000, 0, 48, 8);
        UUID first = newCheckout(c, r1, 20_000, 20_000);
        UUID second = newCheckout(c, r2, 20_000, 20_000);
        for (UUID ck : List.of(first, second)) {
            Res done = confirm(c, ck, "dev:paid");
            assertEquals(200, done.status(), done.toString());
            Res again = confirm(c, ck, "dev:paid");
            assertEquals(done.at("booking_id"), again.at("booking_id"), "re-confirming with the same dev id is idempotent");
        }
        List<String> ids = Sql.on(app.db, "SELECT provider_tx_id FROM payments p JOIN bookings b ON b.id = p.booking_id WHERE b.user_id = $1 ORDER BY 1", c.id())
                .query(String.class).list();
        assertEquals(List.of("dev:paid:" + first, "dev:paid:" + second).stream().sorted().toList(), ids, "one stored payment id per checkout");
    }

    @Test
    void aVirtualAccountWaitsForTheDeposit() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 50_000, 0, 48, 7);
        UUID ck = newCheckout(c, id, 50_000, 50_000);
        Res r = confirm(c, ck, "dev:va");
        assertEquals(200, r.status(), r.toString());
        assertEquals("awaiting_deposit", r.at("status"));
        assertNull(r.at("booking_id"));
        assertEquals("KOOKMIN", r.at("virtual_account", "bank"));
        assertEquals("123-456-789012", r.at("virtual_account", "account_number"));
        assertNotNull(r.at("virtual_account", "holder"), "the brand stands in for the holder");
        assertEquals(50_000L, r.at("virtual_account", "amount"));
        Res list = app.call("GET", "/v1/checkouts?status=awaiting_deposit", c.token(), null);
        assertEquals(200, list.status());
        Object first = ((List<?>) list.body()).get(0);
        assertEquals(ck.toString(), Json.at(first, "id"));
        assertEquals(r.at("virtual_account"), Json.at(first, "virtual_account"), "listed like the confirm answer");
        assertTrue(!((Map<?, ?>) first).containsKey("points"), "points stay off the customer view");
    }

    @Test
    void aVirtualAccountIsNotOfferedWhenItWouldOutliveThePaymentRequest() throws Exception {
        Customer c = app.customer();
        UUID soon = app.request(c.id(), 50_000, 0, 10, 7);
        Map<String, Object> body = new java.util.TreeMap<>(depositBody(soon, 50_000, 50_000));
        body.put("method", "virtual_account");
        Res late = app.call("POST", "/v1/checkouts", c.token(), body);
        assertEquals(409, late.status(), late.toString());
        assertEquals("virtual_account_too_late", late.code());
        body.put("method", "card");
        assertEquals(200, app.call("POST", "/v1/checkouts", c.token(), body).status(), "a card settles at once: still offered");
        UUID roomy = app.request(c.id(), 50_000, 0, 48, 7);
        Map<String, Object> ok = new java.util.TreeMap<>(depositBody(roomy, 50_000, 50_000));
        ok.put("method", "virtual_account");
        Res r = app.call("POST", "/v1/checkouts", c.token(), ok);
        assertEquals(200, r.status(), r.toString());
    }

    @Test
    void aRequestRePricedAfterTheTapIsRefundedWithItsReason() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 45_000, 0, 48, 7);
        UUID ck = newCheckout(c, id, 45_000, 45_000);
        Sql.on(app.db, "UPDATE bookings SET deposit = 46000, final_price = 46000 WHERE id = $1", id).update();
        Res r = confirm(c, ck, ck.toString());
        assertEquals(409, r.status(), r.toString());
        assertEquals("price_changed", r.code(), "the deposit changed: the reason, not a generic refund answer");
        assertEquals("refunded", app.checkout(ck)[0]);
        assertEquals("price_changed", app.checkout(ck)[2]);
        assertEquals(1, notices(c.id(), "payment.refunded"));
        Res again = confirm(c, ck, ck.toString());
        assertEquals("checkout_closed", again.code(), "a replay refunds nothing again");
        assertEquals(1, queued(ck));
    }

    @Test
    void aFailedCompensatingRefundIsPendingThenRetriedUntilRefunded() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 45_000, 0, 48, 7);
        UUID ck = newCheckout(c, id, 45_000, 45_000);
        // Paid after expiry, and settling fails under lock (points the programme no longer takes): FulfilLate refunds.
        Sql.on(app.db, "UPDATE checkouts SET expires_at = now() - interval '1 minute', points = 1000 WHERE id = $1", ck).update();
        Refunds.failDevRefunds(ck.toString(), 2);
        Res r = confirm(c, ck, ck.toString());
        assertEquals(409, r.status(), r.toString());
        assertEquals("checkout_refund_pending", r.code());
        assertEquals("refund_pending", app.checkout(ck)[0], "never 'refunded' before the money went back");
        assertEquals("points_disabled", app.checkout(ck)[2]);
        assertEquals(0, app.booking(id)[0], "the booking change rolled back with the failure");
        assertEquals(0, notices(c.id(), "payment.refunded"));
        assertEquals(1, notices(c.id(), "payment.refund_pending"));
        assertEquals(1, queued(ck));
        assertEquals(44_000L, app.count("SELECT amount FROM refund_queue WHERE checkout_id = $1", ck), "the charge, after points");

        Res again = confirm(c, ck, ck.toString());
        assertEquals("checkout_closed", again.code(), "a retry queues nothing new");
        assertEquals(1, queued(ck));

        CheckoutRecon recon = app.bean(CheckoutRecon.class);
        Runnable due = () -> Sql.on(app.db, "UPDATE refund_queue SET next_at = now() WHERE checkout_id = $1", ck).update();
        recon.drainRefunds(); // other tests' rows are not due; this one is leased
        assertEquals(1, app.count("SELECT attempts::bigint FROM refund_queue WHERE checkout_id = $1", ck));
        due.run();
        recon.drainRefunds();
        assertEquals(2, app.count("SELECT attempts::bigint FROM refund_queue WHERE checkout_id = $1", ck), "second failure");
        assertEquals("refund_pending", app.checkout(ck)[0]);
        due.run();
        recon.drainRefunds();
        assertEquals(3, app.count("SELECT attempts::bigint FROM refund_queue WHERE checkout_id = $1", ck));
        assertEquals(1, app.count("SELECT count(*) FROM refund_queue WHERE checkout_id = $1 AND done_at IS NOT NULL", ck), "provider recovered");
        assertEquals("refunded", app.checkout(ck)[0]);
        assertEquals(1, notices(c.id(), "payment.refunded"), "told once when it landed");
        due.run();
        recon.drainRefunds();
        assertEquals(3, app.count("SELECT attempts::bigint FROM refund_queue WHERE checkout_id = $1", ck), "done rows are never retried");
        assertEquals(1, notices(c.id(), "payment.refunded"));
    }

    @Test
    void aCompensatingRefundThatLandsIsRefundedAtOnce() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 26_000, 0, 48, 7);
        UUID ck = newCheckout(c, id, 26_000, 26_000);
        Sql.on(app.db, "UPDATE checkouts SET expires_at = now() - interval '1 minute', points = 1000 WHERE id = $1", ck).update();
        Res r = confirm(c, ck, ck.toString());
        assertEquals(409, r.status(), r.toString());
        assertEquals("checkout_refunded", r.code());
        assertEquals("refunded", app.checkout(ck)[0]);
        assertEquals(1, notices(c.id(), "payment.refunded"));
        assertEquals(1L, app.count("SELECT count(*) FROM refund_queue WHERE checkout_id = $1 AND done_at IS NOT NULL", ck), "the refund is recorded as done");
        assertEquals(409, confirm(c, ck, ck.toString()).status(), "a replay refunds nothing again");
        assertEquals(1, queued(ck));
    }

    @Test
    void oneTossPaymentCannotBeRecordedTwice() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 14_000, 0, 48, 7);
        UUID ck = newCheckout(c, id, 14_000, 14_000);
        assertEquals("paid", confirm(c, ck, ck.toString()).at("status"));
        String provider = Sql.on(app.db, "SELECT provider FROM payments WHERE booking_id = $1", id).query(String.class).single();
        try {
            Sql.on(app.db, "INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key) VALUES ($1, 1000, 'full', 'paid', $2, $3, 'dup')",
                    id, provider, ck.toString()).update();
            throw new AssertionError("the unique index refuses a second row for one payment");
        } catch (org.springframework.dao.DuplicateKeyException e) {
            assertTrue(e.getMessage().contains("23505") || e.getCause() instanceof java.sql.SQLException s && "23505".equals(s.getSQLState()), e.getMessage());
        }
    }

    @Test
    void aReplayedTossEventSettlesACheckoutOnce() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 33_000, 0, 48, 7);
        UUID ck = newCheckout(c, id, 33_000, 33_000);
        Object event = Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "data", Json.obj("orderId", ck.toString(), "status", "DONE"));
        for (int i = 0; i < 2; i++) {
            Res r = app.call("POST", "/v1/webhooks/tosspayments", null, event);
            assertEquals(200, r.status(), r.toString());
            assertEquals(Json.obj("ok", true), r.body());
        }
        assertEquals("paid", app.checkout(ck)[0]);
        assertEquals(1, payments(id).size(), "one payment for two events");
        // A partial cancel for the paid payment: re-read, nothing moves (dev fake reports nothing cancelled).
        Sql.on(app.db, "UPDATE payments SET refunded_amount = 1000, status = 'partially_refunded' WHERE booking_id = $1", id).update();
        Object partial = Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "data", Json.obj("orderId", ck.toString(), "status", "PARTIAL_CANCELED"));
        assertEquals(200, app.call("POST", "/v1/webhooks/tosspayments", null, partial).status());
        assertEquals(List.of("partially_refunded", 1000L), payments(id).stream().map(p -> List.of(p.get(3), p.get(2))).findFirst().orElseThrow());
        assertEquals(0, queued(ck));

        Res unknown = app.call("POST", "/v1/webhooks/tosspayments", null, Json.obj("eventType", "BILLING_DELETED", "data", Json.obj("billingKey", "k")));
        assertEquals(200, unknown.status());
        Res bad = app.call("POST", "/v1/webhooks/tosspayments", null, "{not json");
        assertEquals(400, bad.status());
        assertEquals("invalid_event", bad.code());
        Res payout = app.call("POST", "/v1/webhooks/toss", null, Json.obj("eventType", "payout.changed"));
        assertEquals(200, payout.status(), "dev mode without a payout key accepts the hint");
    }

    @Test
    void createAndConfirmKeepTheirRefusals() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 10_000, 0, 48, 7);
        Res bad = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", id.toString(), "method", "bitcoin"));
        assertEquals("invalid_payment_method", bad.code());
        Res noKind = app.call("POST", "/v1/checkouts", c.token(), Json.obj("booking_id", id.toString(), "method", "card"));
        assertEquals(422, noKind.status());
        Res unknownKind = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "tip", "booking_id", id.toString(), "method", "card"));
        assertEquals(422, unknownKind.status());
        Res nullPoints = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "balance", "booking_id", id.toString(), "method", "card", "points", null));
        assertEquals(422, nullPoints.status());
        Res balance = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "balance", "booking_id", id.toString(), "method", "card"));
        assertEquals(409, balance.status());
        assertEquals("balance_not_due", balance.code());
        Res booking = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "booking", "method", "card", "booking", Json.obj("service_code", "x",
                "address_id", UUID.randomUUID().toString(), "visit_date", "2030-01-01", "start_hour", 9)));
        assertEquals(400, booking.status());
        assertEquals("consultation_required", booking.code(), "consult-first: never paid up front");
        Res pointsOff = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", id.toString(), "method", "card", "points", 500L));
        assertEquals(409, pointsOff.status());
        assertEquals("points_disabled", pointsOff.code());
        Customer other = app.customer();
        Res notMine = app.call("POST", "/v1/checkouts", other.token(), depositBody(id, 10_000, 10_000));
        assertEquals(404, notMine.status());
        Res anon = app.call("POST", "/v1/checkouts", null, depositBody(id, 10_000, 10_000));
        assertEquals(401, anon.status());
        UUID ck = newCheckout(c, id, 10_000, 10_000);
        assertEquals(404, confirm(other, ck, "dev:card").status(), "another customer's checkout");
        Res unpaid = confirm(c, ck, "dev:failed");
        assertEquals(402, unpaid.status(), unpaid.toString());
        Res missing = confirm(c, ck, "nope");
        assertEquals(400, missing.status());
        assertEquals("payment_not_for_checkout", missing.code());
        Res badPath = app.call("POST", "/v1/checkouts/not-a-uuid/confirm", c.token(), Json.obj("payment_id", "x"));
        assertEquals(400, badPath.status());
        Res tossDev = app.call("POST", "/v1/checkouts/" + ck + "/toss-confirm", null, Json.obj("payment_key", "dev:failed", "amount", 10_000L));
        assertEquals(402, tossDev.status(), tossDev.toString());
        Res tossOk = app.call("POST", "/v1/checkouts/" + ck + "/toss-confirm", null, Json.obj("payment_key", "pk_1", "amount", 10_000L));
        assertEquals(Json.obj("status", "paid"), tossOk.body(), "only the status goes back");
        assertEquals(ck.toString(), app.checkout(ck)[3], "a Toss payment is stored under the order id");
    }

    @Test
    void idempotencyKeyReplaysTheCheckoutIntent() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 12_000, 0, 48, 7);
        String key = "j7a-" + UUID.randomUUID();
        Res first = app.call("POST", "/v1/checkouts", c.token(), depositBody(id, 12_000, 12_000), "idempotency-key", key);
        Res again = app.call("POST", "/v1/checkouts", c.token(), depositBody(id, 12_000, 12_000), "idempotency-key", key);
        assertEquals(200, again.status());
        assertEquals(first.body(), again.body(), "the same intent, not a second checkout");
        assertEquals(List.of("true"), again.headers().get("idempotent-replayed"));
        assertEquals(1L, app.count("SELECT count(*) FROM checkouts WHERE booking_id = $1", id));
        assertEquals(1L, app.count("SELECT count(*) FROM idempotency_keys WHERE key = $1 AND scope = $2", key, "user:" + c.id() + ":/checkouts"));
        UUID ck = UUID.fromString((String) first.at("id"));
        String ckey = "j7a-" + UUID.randomUUID();
        Res paid = app.call("POST", "/v1/checkouts/" + ck + "/confirm", c.token(), Json.obj("payment_id", "dev:card"), "idempotency-key", ckey);
        assertEquals(200, paid.status());
        assertEquals(1L, app.count("SELECT count(*) FROM idempotency_keys WHERE key = $1 AND scope = $2", ckey, "user:" + c.id() + ":/checkouts/" + ck + "/confirm"));
        String dkey = "j7a-" + UUID.randomUUID();
        UUID other = app.request(c.id(), 9_000, 9_000, 48, 7);
        Res dep = app.call("POST", "/v1/bookings/" + other + "/deposit", c.token(), Json.obj(), "idempotency-key", dkey);
        Res depAgain = app.call("POST", "/v1/bookings/" + other + "/deposit", c.token(), Json.obj(), "idempotency-key", dkey);
        assertEquals(200, depAgain.status(), depAgain.toString());
        assertEquals(dep.body(), depAgain.body());
    }

    @Test
    void checkoutListsPageNewestFirst() throws Exception {
        Customer c = app.customer();
        UUID id = app.request(c.id(), 15_000, 0, 48, 7);
        UUID a = newCheckout(c, id, 15_000, 15_000);
        UUID b = newCheckout(c, id, 15_000, 15_000);
        Res page = app.call("GET", "/v1/checkouts?limit=1", c.token(), null);
        assertEquals(200, page.status());
        assertEquals(b.toString(), Json.at(((List<?>) page.body()).get(0), "id"));
        String cursor = page.headers().get("x-next-cursor").get(0);
        Res next = app.call("GET", "/v1/checkouts?limit=1&cursor=" + cursor, c.token(), null);
        assertEquals(a.toString(), Json.at(((List<?>) next.body()).get(0), "id"));
        assertEquals("invalid_status", app.call("GET", "/v1/checkouts?status=nope", c.token(), null).code());
        assertEquals("invalid_limit", app.call("GET", "/v1/checkouts?limit=0", c.token(), null).code());
        assertEquals("invalid_cursor", app.call("GET", "/v1/checkouts?cursor=zz", c.token(), null).code());
        Sql.on(app.db, "UPDATE checkouts SET expires_at = now() - interval '1 minute' WHERE id = $1", a).update();
        app.call("GET", "/v1/checkouts", c.token(), null);
        assertEquals("expired", app.checkout(a)[0], "the customer list closes lapsed intents");

        assertEquals(403, app.call("GET", "/v1/admin/checkouts", c.token(), null).status());
        String staff = app.staffToken("consultant");
        Res admin = app.call("GET", "/v1/admin/checkouts?status=expired", staff, null);
        assertEquals(200, admin.status(), admin.toString());
        Object row = ((List<?>) admin.body()).stream().filter(x -> a.toString().equals(Json.at(x, "id"))).findFirst().orElseThrow();
        assertEquals(c.id().toString(), Json.at(row, "user_id"));
        assertEquals(15_000L, Json.at(row, "amount"));
    }

    @Test
    void adminPaymentMethodSwitch() throws Exception {
        String admin = app.staffToken("admin");
        Res list = app.call("GET", "/v1/admin/payment-methods", admin, null);
        assertEquals(200, list.status(), list.toString());
        assertEquals(10, ((List<?>) list.body()).size());
        assertEquals(Json.obj("code", "card", "flow", "billing", "enabled", true, "configured", true, "gateway", null), ((List<?>) list.body()).get(0),
                "dev mode serves every method; no Toss card names no gateway");
        assertEquals(403, app.call("GET", "/v1/admin/payment-methods", app.staffToken("consultant"), null).status());
        Res empty = app.call("PUT", "/v1/admin/payment-methods", admin, Json.obj("enabled", List.of()));
        assertEquals("payment_methods_empty", empty.code());
        Res unknown = app.call("PUT", "/v1/admin/payment-methods", admin, Json.obj("enabled", List.of("card", "cash")));
        assertEquals("invalid_payment_method", unknown.code());
        Res extra = app.call("PUT", "/v1/admin/payment-methods", admin, Json.obj("enabled", List.of("card"), "x", 1L));
        assertEquals(422, extra.status());
        try {
            Res saved = app.call("PUT", "/v1/admin/payment-methods", admin, Json.obj("enabled", List.of("transfer", "card", "card")));
            assertEquals(200, saved.status(), saved.toString());
            assertEquals("[\"card\",\"transfer\"]", app.db.sql("SELECT value::text FROM settings WHERE key = 'payment_methods'").query(String.class).single()
                    .replace(" ", ""), "catalogue order, no duplicates");
            Customer c = app.customer();
            UUID id = app.request(c.id(), 10_000, 0, 48, 7);
            Res off = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", id.toString(), "method", "kakaopay"));
            assertEquals("payment_method_disabled", off.code());
            assertEquals(0L, app.count("SELECT count(*) FROM checkouts WHERE booking_id = $1", id), "no row for a refused method");
        } finally {
            app.db.sql("DELETE FROM settings WHERE key = 'payment_methods'").update();
        }
    }

    /** A balance paid partly with points earns completion cashback on the cash only, as every other completion does. */
    @Test
    void aBalancePaidWithPointsEarnsCashbackOnTheCashOnly() throws Exception {
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ('points_policy', $1) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                Sql.jsonb(Json.obj("enabled", true, "earn_bps", 1000L, "welcome_points", 0L, "referral_points", 0L, "expiry_days", 365L, "notify_days", 30L,
                        "max_use_bps", 10000L))).update();
        try {
            Customer c = app.customer();
            UUID id = app.request(c.id(), 100_000, 0, 48, 7);
            // A quote paid in two parts: 30,000 deposit paid, visit done, 70,000 balance due.
            Sql.on(app.db, "UPDATE bookings SET status = 3, deposit = 30000, paid_amount = 30000, balance_paid = FALSE, completed_at = now() WHERE id = $1", id)
                    .update();
            PointsRoutes.grant(app.db, c.id(), "grant", 10_000, "seed:" + id);
            Res intent = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "balance", "booking_id", id.toString(), "method", "card", "points", 10_000L));
            assertEquals(200, intent.status(), intent.toString());
            assertEquals(60_000L, intent.at("amount"));
            UUID ck = UUID.fromString((String) intent.at("id"));
            Res done = confirm(c, ck, "dev:card");
            assertEquals(200, done.status(), done.toString());
            assertEquals(true, app.booking(id)[2], "the balance is paid");
            assertEquals(10_000L, PointsRoutes.netSpent(app.db, id));
            // 10% of the 90,000 cash (30,000 deposit + 60,000 card), never of the 10,000 points.
            assertEquals(9_000L, app.count("SELECT COALESCE(SUM(amount), 0)::bigint FROM points_ledger WHERE booking_id = $1 AND kind = 'earn'", id));
        } finally {
            app.db.sql("DELETE FROM settings WHERE key = 'points_policy'").update();
        }
    }
}
