package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.TossPaymentsTest;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Production mode against the fake Toss API, on a migrated scratch database. Ports of tests/webhooks.rs (the PortOne hook
 * is gone, each console partial cancel opens its own dispute, an unknown event is ignored without a lookup),
 * tests/payments_e2e.rs (a payment of another checkout backs neither and is never refunded, signed events and our own
 * partial refund reported back), tests/cancel_refund.rs (the refund queue: a queued refund names the balance it expects,
 * is asked for once, and a refused one goes to staff), tests/payments.rs and tests/gateways.rs (the methods Toss serves,
 * the admin entries, and a refused checkout leaves no row). The cancel route itself is the bookings slice: the refund the
 * late cancel sends is driven through Refunds here, as booking_core does.
 */
class WebhooksRefundsTossAppTest {
    private static final long TOTAL = 110_000;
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
            app.clearToss();
            app.close();
        }
        if (toss != null) toss.close();
    }

    @BeforeEach
    void fresh() {
        toss.reset();
        app.setToss(FakeToss.card(true));
    }

    private static Map<String, Object> event(String order, String status) {
        return Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "createdAt", "x", "data", Json.obj("orderId", order, "status", status));
    }

    private static int webhook(Object body) throws Exception { return app.call("POST", "/v1/webhooks/tosspayments", null, body).status(); }

    /** POSTs a Toss payment event signed with the 보안 키 the way Toss signs ({body}:{time}, HMAC-SHA256). */
    private static int signedWebhook(String order, String status) throws Exception {
        String body = SerdeJson.write(event(order, status));
        String sig = TossPaymentsTest.sign(FakeToss.SECURITY_KEY, "1800000000", body.getBytes(StandardCharsets.UTF_8));
        return app.call("POST", "/v1/webhooks/tosspayments", null, body, "tosspayments-webhook-signature", sig,
                "tosspayments-webhook-transmission-time", "1800000000").status();
    }

    /** What Toss reports for {@code order}: a payment of TOTAL with {@code cancelled} taken back. */
    private static void setCancelled(String order, long cancelled) {
        toss.paid(order, TOTAL);
        toss.set(order, "balanceAmount", TOTAL - cancelled);
        toss.set(order, "status", cancelled == TOTAL ? "CANCELED" : "PARTIAL_CANCELED");
    }

    /** A paid Toss booking payment on {@code order} with {@code refunded} already given back. Returns {booking, payment}. */
    private static UUID[] paidBooking(String order, long refunded) {
        Customer c = app.customer();
        UUID booking = Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount, created_at)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', '2026-03-15', 10, 1, $4, $4, 0, now()) RETURNING id""",
                "BKW-" + UUID.randomUUID().toString().substring(0, 8), c.id(), MoneyApp.SERVICE, TOTAL).query(UUID.class).single();
        UUID payment = Sql.on(app.db, """
                INSERT INTO payments (booking_id, amount, kind, status, refunded_amount, provider, provider_tx_id, idempotency_key)
                VALUES ($1, $2, 'full', $3, $4, 'tosspayments', $5, $5) RETURNING id""",
                booking, TOTAL, refunded > 0 ? "partially_refunded" : "paid", refunded, order).query(UUID.class).single();
        return new UUID[] {booking, payment};
    }

    private static List<Object> paymentState(UUID payment) {
        return Sql.on(app.db, "SELECT refunded_amount, status FROM payments WHERE id = $1", payment)
                .query((rs, n) -> List.<Object>of(rs.getLong(1), rs.getString(2))).single();
    }

    /** Disputes and payment-dispute cases on a booking. */
    private static List<Long> flags(UUID booking) {
        return List.of(app.count("SELECT count(*) FROM disputes d JOIN payments p ON p.id = d.payment_id WHERE p.booking_id = $1", booking),
                app.count("SELECT count(*) FROM cases WHERE booking_id = $1 AND kind = 'payment_dispute'", booking));
    }

    private static long providerCases() { return app.count("SELECT count(*) FROM cases WHERE kind = 'payment_dispute' AND source = 'provider'"); }

    private static String order() { return "order-" + UUID.randomUUID(); }

    // ------------------------------------------------------------------ webhooks.rs

    @Test
    void thePortoneHookIsGone() throws Exception {
        Res r = app.call("POST", "/v1/webhooks/portone", null, Json.obj("type", "Transaction.Paid", "data", Json.obj("paymentId", "pay_1")));
        assertEquals(404, r.status(), r.toString());
    }

    @Test
    void eachConsolePartialCancelOpensItsOwnDispute() throws Exception {
        String order = order();
        UUID[] bp = paidBooking(order, 0);
        setCancelled(order, 30_000);
        assertEquals(200, webhook(event(order, "PARTIAL_CANCELED")));
        assertEquals(List.of(30_000L, "partially_refunded"), paymentState(bp[1]), "refunded amount follows Toss");
        assertEquals(List.of(1L, 1L), flags(bp[0]), "one dispute and one staff case");
        assertEquals(200, webhook(event(order, "PARTIAL_CANCELED")));
        assertEquals(List.of(1L, 1L), flags(bp[0]), "the replay opens nothing new");
        setCancelled(order, 40_000);
        assertEquals(200, webhook(event(order, "PARTIAL_CANCELED")));
        assertEquals(List.of(40_000L, "partially_refunded"), paymentState(bp[1]));
        assertEquals(List.of(2L, 2L), flags(bp[0]), "the second console refund opens its own dispute and case");
    }

    @Test
    void aFullConsoleCancelRefundsThePaymentAndFlagsItOnce() throws Exception {
        String order = order();
        UUID[] bp = paidBooking(order, 0);
        setCancelled(order, TOTAL);
        assertEquals(200, webhook(event(order, "CANCELED")));
        assertEquals(List.of(TOTAL, "refunded"), paymentState(bp[1]), "full refund follows Toss");
        assertEquals(List.of(1L, 1L), flags(bp[0]));
        assertEquals(200, webhook(event(order, "CANCELED")));
        assertEquals(List.of(1L, 1L), flags(bp[0]), "the replay opens nothing new");
    }

    @Test
    void aCancelWeMadeIsRecordedWithoutAFlag() throws Exception {
        String order = order();
        UUID[] bp = paidBooking(order, 30_000);
        setCancelled(order, 30_000);
        assertEquals(200, webhook(event(order, "PARTIAL_CANCELED")));
        assertEquals(List.of(30_000L, "partially_refunded"), paymentState(bp[1]));
        assertEquals(List.of(0L, 0L), flags(bp[0]), "a refund the app already recorded is not a dispute");
    }

    @Test
    void anUnknownEventIsAcknowledgedAndIgnored() throws Exception {
        assertEquals(200, webhook(Json.obj("eventType", "BILLING_DELETED", "data", Json.obj("billingKey", "k"))));
        assertTrue(toss.calls.isEmpty(), "nothing to look up");
    }

    // ------------------------------------------------------------------ payments_e2e.rs

    /** A customer with an open payment request of {@code amount} and its Toss checkout. Returns {customer, booking, checkout}. */
    private static Object[] requestCheckout(long amount, int days) throws Exception {
        Customer c = app.customer();
        UUID booking = app.request(c.id(), amount, 0, 48, days);
        Res r = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", booking.toString(), "method", "card",
                "expected_deposit", amount, "expected_final_price", amount, "expected_quote_message_id", app.quoteMessage(booking)));
        assertEquals(200, r.status(), r.toString());
        assertEquals("tosspayments", r.at("gateway"), r.toString());
        return new Object[] {c, booking, UUID.fromString((String) r.at("id"))};
    }

    private static Res confirm(Customer c, UUID ck, String paymentId) throws Exception {
        return app.call("POST", "/v1/checkouts/" + ck + "/confirm", c.token(), Json.obj("payment_id", paymentId));
    }

    @Test
    void aPaymentOfAnotherCheckoutBacksNeitherAndIsNeverRefunded() throws Exception {
        Object[] a = requestCheckout(40_000, 10);
        Customer c = (Customer) a[0];
        UUID booking = app.request(c.id(), 40_000, 0, 48, 12);
        Res rb = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", booking.toString(), "method", "card",
                "expected_deposit", 40_000L, "expected_final_price", 40_000L, "expected_quote_message_id", app.quoteMessage(booking)));
        UUID b = UUID.fromString((String) rb.at("id"));
        toss.paid(b.toString(), 40_000);
        UUID ck = (UUID) a[2];
        for (String foreign : List.of(b.toString(), "pay_random_id")) {
            Res r = confirm(c, ck, foreign);
            assertEquals(400, r.status(), r.toString());
            assertEquals("payment_not_for_checkout", r.code());
        }
        assertEquals("pending", app.checkout(ck)[0], "A is not booked with B's payment");
        assertTrue(toss.callsOf("order").isEmpty(), "refused before any lookup");
        assertTrue(toss.callsOf("cancel").isEmpty(), "no provider cancel");
        assertEquals(0L, app.count("SELECT count(*) FROM refund_queue WHERE checkout_id IN ($1, $2)", ck, b), "no refund queued");
        assertEquals(0, app.booking((UUID) a[1])[0], "nothing booked");
    }

    @Test
    void aPaymentThatAlreadyBacksABookingIsNotRefundedByAnotherCheckout() throws Exception {
        Object[] wa = requestCheckout(40_000, 10);
        Customer c = (Customer) wa[0];
        UUID a = (UUID) wa[2];
        UUID bBooking = app.request(c.id(), 40_000, 0, 48, 12);
        Res rb = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", bBooking.toString(), "method", "card",
                "expected_deposit", 40_000L, "expected_final_price", 40_000L, "expected_quote_message_id", app.quoteMessage(bBooking)));
        UUID b = UUID.fromString((String) rb.at("id"));
        long casesBefore = providerCases();
        toss.paid(a.toString(), 40_000);
        Res done = confirm(c, a, a.toString());
        assertEquals("paid", done.at("status"), done.toString());
        toss.orders.remove(a.toString());
        toss.paid(b.toString(), 40_000);
        // Re-keyed to B's order the way an old bind rule allowed.
        Sql.on(app.db, "UPDATE payments SET provider_tx_id = $1 WHERE provider_tx_id = $2", b.toString(), a.toString()).update();
        Sql.on(app.db, "UPDATE checkouts SET provider_payment_id = $1 WHERE provider_payment_id = $2", b.toString(), a.toString()).update();
        // B for another amount takes the mismatch branch; the same amount fails on the payment's unique index.
        for (long bump : new long[] {1000, -1000}) {
            Sql.on(app.db, "UPDATE checkouts SET amount = amount + $2 WHERE id = $1", b, bump).update();
            assertEquals(200, signedWebhook(b.toString(), "DONE"));
            Res r = confirm(c, b, b.toString());
            assertEquals(400, r.status(), bump + ": " + r);
            assertEquals("payment_not_for_checkout", r.code());
        }
        assertTrue(toss.callsOf("cancel").isEmpty(), "no provider cancel");
        assertEquals(0L, app.count("SELECT count(*) FROM refund_queue WHERE checkout_id IN ($1, $2)", a, b), "no refund queued");
        assertEquals("paid", app.checkout(a)[0]);
        assertEquals("pending", app.checkout(b)[0], "B stays as it was");
        UUID aBooking = (UUID) wa[1];
        assertEquals(1L, app.count("SELECT count(*) FROM payments WHERE booking_id = $1 AND status = 'paid' AND refunded_amount = 0", aBooking),
                "A's payment is untouched");
        assertEquals(1L, providerCases() - casesBefore, "one staff case however often B settles");
    }

    @Test
    void tossConfirmSignedWebhookOurPartialRefundAndTheRepeatWebhook() throws Exception {
        Object[] w = requestCheckout(50_000, 2);
        UUID ck = (UUID) w[2];
        Res out = app.call("POST", "/v1/checkouts/" + ck + "/toss-confirm", null, Json.obj("payment_key", "pk_e2e", "amount", 50_000L));
        assertEquals("paid", out.at("status"), out.toString());
        List<FakeToss.Call> confirms = toss.callsOf("confirm");
        assertEquals(1, confirms.size());
        assertEquals(50_000L, Json.at(confirms.get(0).body(), "amount"), "captured with the amount we stored");
        UUID booking = (UUID) w[1];
        assertEquals(200, signedWebhook(ck.toString(), "DONE"));
        assertEquals(1L, app.count("SELECT count(*) FROM payments WHERE booking_id = $1", booking));

        // A late cancel's partial refund, sent the way booking_core sends it: guarded by the balance our books expect.
        long refund = 25_000;
        app.providers().refundChecked("tosspayments", ck.toString(), refund, 50_000);
        Sql.on(app.db, "UPDATE payments SET refunded_amount = $2, status = 'partially_refunded' WHERE booking_id = $1", booking, refund).update();
        List<FakeToss.Call> sent = toss.callsOf("cancel");
        assertEquals(1, sent.size(), "one provider cancel");
        assertEquals(refund, Json.at(sent.get(0).body(), "cancelAmount"));
        assertEquals(50_000L, Json.at(sent.get(0).body(), "refundableAmount"));

        assertEquals(200, signedWebhook(ck.toString(), "PARTIAL_CANCELED"));
        assertEquals(refund, app.count("SELECT refunded_amount FROM payments WHERE booking_id = $1", booking), "the PARTIAL_CANCELED webhook moves no money");
        assertEquals(1, toss.callsOf("cancel").size(), "no second provider cancel");
        assertEquals(0L, app.count("SELECT count(*) FROM disputes d JOIN payments p ON p.id = d.payment_id WHERE p.booking_id = $1", booking),
                "our own refund is not a dispute");
        Res forged = app.call("POST", "/v1/webhooks/tosspayments", null, event(ck.toString(), "CANCELED"), "tosspayments-webhook-signature", "v1:forged",
                "tosspayments-webhook-transmission-time", "1800000000");
        assertEquals(401, forged.status());
    }

    // ------------------------------------------------------------------ the refund queue (cancel_refund.rs)

    @Test
    void aQueuedRefundNamesTheBalanceItExpectsAndIsAskedForOnce() {
        String order = order();
        toss.paid(order, 30_000);
        Refunds refunds = app.bean(Refunds.class);
        assertEquals(Refunds.Refund.DONE, refunds.refundDurably("tosspayments", order, 30_000, null));
        List<FakeToss.Call> sent = toss.callsOf("cancel");
        assertEquals(1, sent.size());
        assertEquals(30_000L, Json.at(sent.get(0).body(), "refundableAmount"), "a queued refund names the balance it expects");
        assertEquals(0L, toss.orders.get(order).get("balanceAmount"));
        assertEquals(Refunds.Refund.DONE, refunds.refundDurably("tosspayments", order, 30_000, null), "already asked: where the first stands");
        assertEquals(1, toss.callsOf("cancel").size(), "never asked twice");
    }

    @Test
    void aRefusedQueuedRefundGoesToStaffInsteadOfRetrying() {
        String order = order();
        toss.paid(order, 30_000);
        toss.set(order, "balanceAmount", 29_000L); // a console cancel moved the balance after the payment was recorded
        String tx = order;
        long casesBefore = providerCases();
        Refunds refunds = app.bean(Refunds.class);
        assertEquals(Refunds.Refund.PENDING, refunds.refundDurably("tosspayments", tx, 30_000, null));
        List<Object> row = Sql.on(app.db, "SELECT attempts, review_required FROM refund_queue WHERE tx_id = $1", tx)
                .query((rs, n) -> List.<Object>of(rs.getInt(1), rs.getBoolean(2))).single();
        assertEquals(List.of(1, true), row, "refused once, then parked for staff");
        assertEquals(1L, providerCases() - casesBefore, "a staff case says why the refund stopped");
        Sql.on(app.db, "UPDATE refund_queue SET next_at = now() WHERE tx_id = $1", tx).update();
        app.bean(CheckoutRecon.class).drainRefunds();
        assertEquals(1, app.count("SELECT attempts::bigint FROM refund_queue WHERE tx_id = $1", tx), "the drain leaves it to staff");
        assertTrue(toss.callsOf("cancel").isEmpty(), "the moved balance is seen on the lookup: no cancel is sent");
    }

    @Test
    void aConfigChangeNeverMovesARow() throws Exception {
        Object[] w = requestCheckout(31_000, 7);
        UUID ck = (UUID) w[2];
        assertEquals(200, app.call("POST", "/v1/checkouts/" + ck + "/toss-confirm", null, Json.obj("payment_key", "pk_sw", "amount", 31_000L)).status());
        // Paid on Toss, then the owner turns 사용 off: the refund still goes to Toss, guarded by the balance.
        app.setToss(FakeToss.card(false));
        assertEquals(Refunds.Refund.DONE, app.bean(Refunds.class).refundDurably("tosspayments", ck.toString(), 31_000, null));
        List<FakeToss.Call> cancels = toss.callsOf("cancel");
        assertEquals(1, cancels.size());
        assertEquals(FakeToss.WINDOW_SK, cancels.get(0).secret());
        assertEquals("/v1/payments/pk_sw/cancel", cancels.get(0).path(), "the paymentKey comes from the lookup");
        assertEquals(31_000L, Json.at(cancels.get(0).body(), "refundableAmount"));
    }

    @Test
    void rowsLeftOnPortoneNeverReachToss() {
        for (Runnable call : List.<Runnable>of(() -> app.providers().payment("portone", "po-1", 1000), () -> app.providers().refund("portone", "po-1", 1000))) {
            try {
                call.run();
                throw new AssertionError("PortOne is not configured in this edition");
            } catch (malkkeum.api.integrations.ProviderError e) {
                assertTrue(e.is(malkkeum.api.integrations.ProviderError.Kind.NOT_CONFIGURED), e.getMessage());
            }
        }
        assertTrue(toss.calls.isEmpty(), "Toss is never asked about PortOne rows");
    }

    /** A Toss saved card of {@code user}, known to the fake. */
    private static UUID savedCard(UUID user) {
        String billingKey = "bk_" + UUID.randomUUID().toString().replace("-", "");
        malkkeum.api.security.Crypto.SealedBillingKey sealed = malkkeum.api.security.Crypto.sealBillingKey(app.cfg.dataKey(), billingKey);
        String customerKey = UUID.randomUUID().toString();
        toss.billingKeys.put(billingKey, customerKey);
        return Sql.on(app.db, """
                INSERT INTO payment_methods (user_id, provider, billing_key, billing_key_digest, display_name, gateway, customer_key)
                VALUES ($1, 'card', $2, $3, 'toss card', 'tosspayments', $4) RETURNING id""", user, sealed.sealed(), sealed.digest(), customerKey)
                .query(UUID.class).single();
    }

    // ------------------------------------------------------------------ consult_flow.rs (paying a payment request with a saved card)

    @Test
    void aFullPaymentWithACouponIsOneFullPaymentAndNoBalance() throws Exception {
        Customer c = app.customer();
        UUID booking = app.request(c.id(), 45_000, 5_000, 48, 9);
        UUID card = savedCard(c.id());
        String msg = app.quoteMessage(booking);
        Res stale = app.call("POST", "/v1/bookings/" + booking + "/deposit", c.token(),
                Json.obj("payment_method_id", card.toString(), "expected_deposit", 45_000L, "expected_final_price", 45_000L, "expected_quote_message_id", msg));
        assertEquals(409, stale.status(), stale.toString());
        assertEquals("price_changed", stale.code(), "paying the card amount without the coupon is a changed price");
        assertEquals(40_000L, stale.at("error", "current"), stale.toString());
        Res paid = app.call("POST", "/v1/bookings/" + booking + "/deposit", c.token(),
                Json.obj("payment_method_id", card.toString(), "expected_deposit", 40_000L, "expected_final_price", 45_000L, "expected_quote_message_id", msg));
        assertEquals(200, paid.status(), paid.toString());
        assertEquals(List.of(1L, 40_000L, true), List.of(paid.at("status"), paid.at("paid_amount"), paid.at("balance_paid")));
        assertEquals(List.of(List.of("full", 40_000L, 0L, "paid")), Sql.on(app.db, "SELECT kind, amount, refunded_amount, status FROM payments WHERE booking_id = $1", booking)
                .query((rs, n) -> List.<Object>of(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4))).list(), "one full payment, not a deposit");
        assertEquals(1, toss.callsOf("charge").size());
        assertEquals(40_000L, Json.at(toss.callsOf("charge").get(0).body(), "amount"));
        Boolean full = Sql.on(app.db, """
                SELECT (m.body->'params'->>'full')::bool FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
                 WHERE t.booking_id = $1 AND m.body->>'code' = 'deposit_paid'""", booking).query(Boolean.class).single();
        assertEquals(Boolean.TRUE, full);
    }

    @Test
    void aRequestCannotBePaidOnceItsVisitHasStarted() throws Exception {
        Customer c = app.customer();
        UUID booking = app.request(c.id(), 45_000, 0, 48, 1);
        UUID card = savedCard(c.id());
        Sql.on(app.db, "UPDATE bookings SET visit_date = visit_date - 2 WHERE id = $1", booking).update();
        Res r = app.call("POST", "/v1/bookings/" + booking + "/deposit", c.token(),
                Json.obj("payment_method_id", card.toString(), "expected_deposit", 45_000L, "expected_final_price", 45_000L, "expected_quote_message_id",
                        app.quoteMessage(booking)));
        assertEquals(409, r.status(), r.toString());
        assertEquals("payment_request_expired", r.code(), "whatever its deadline says");
        assertEquals(0L, app.count("SELECT count(*) FROM payments WHERE booking_id = $1", booking), "nothing charged");
        assertTrue(toss.callsOf("charge").isEmpty());
    }

    // ------------------------------------------------------------------ idempotency_scope.rs (on the money POSTs)

    @Test
    void aRetryWithARefreshedTokenReplaysThePaymentInsteadOfChargingAgain() throws Exception {
        Customer c = app.customer();
        UUID booking = app.request(c.id(), 20_000, 0, 48, 7);
        UUID card = savedCard(c.id());
        Map<String, Object> body = Json.obj("payment_method_id", card.toString(), "expected_deposit", 20_000L, "expected_final_price", 20_000L,
                "expected_quote_message_id", app.quoteMessage(booking));
        String key = "k-refresh-" + UUID.randomUUID();
        Res first = app.call("POST", "/v1/bookings/" + booking + "/deposit", c.token(), body, "idempotency-key", key);
        assertEquals(200, first.status(), first.toString());
        // The reply was lost; meanwhile the app refreshed its access token and the customer taps Pay again.
        String token2 = c.token();
        while (token2.equals(c.token())) {
            Thread.sleep(200);
            token2 = malkkeum.api.security.Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), c.id(), malkkeum.api.security.Auth.Role.CUSTOMER);
        }
        Res again = app.call("POST", "/v1/bookings/" + booking + "/deposit", token2, body, "idempotency-key", key);
        assertEquals(200, again.status(), again.toString());
        assertEquals(first.body(), again.body(), "the same answer comes back");
        assertEquals(1, toss.callsOf("charge").size(), "one charge");
        assertEquals(1L, app.count("SELECT count(*) FROM payments WHERE booking_id = $1", booking));
    }

    @Test
    void anotherUserWithTheSameKeyGetsItsOwnAnswer() throws Exception {
        Customer a = app.customer();
        Customer b = app.customer();
        String uri = "/v1/checkouts/" + UUID.randomUUID() + "/confirm";
        String key = "k-shared-" + UUID.randomUUID();
        assertEquals(404, app.call("POST", uri, a.token(), Json.obj("payment_id", "pay_missing"), "idempotency-key", key).status());
        Res rb = app.call("POST", uri, b.token(), Json.obj("payment_id", "pay_missing"), "idempotency-key", key);
        assertEquals(404, rb.status(), "never A's stored answer, and never key reused: " + rb);
        assertEquals(2L, app.count("SELECT count(DISTINCT scope) FROM idempotency_keys WHERE key = $1", key));
    }

    // ------------------------------------------------------------------ payments.rs and gateways.rs

    private static List<String> offered(String query) throws Exception {
        Res r = app.call("GET", "/v1/payments/methods" + query, null, null);
        assertEquals(200, r.status(), r.toString());
        return ((List<?>) r.body()).stream().map(m -> (String) Json.at(m, "code")).toList();
    }

    private static Object adminEntry(String token, String code) throws Exception {
        Res r = app.call("GET", "/v1/admin/payment-methods", token, null);
        assertEquals(200, r.status(), r.toString());
        return ((List<?>) r.body()).stream().filter(m -> code.equals(Json.at(m, "code"))).findFirst().orElseThrow();
    }

    @Test
    void tossServesEveryEnabledMethodWhileItIsOn() throws Exception {
        String admin = app.staffToken("admin");
        assertEquals(10, offered("?gateways=tosspayments").size(), "the Toss window serves every catalogue method");
        assertTrue(offered("").isEmpty(), "an app that cannot open Toss pages is offered nothing");
        assertTrue(offered("?gateways=portone").isEmpty());
        Object naver = adminEntry(admin, "naverpay");
        assertEquals(List.of(true, "tosspayments"), List.of(Json.at(naver, "configured"), Json.at(naver, "gateway")), naver.toString());
        app.setToss(FakeToss.card(false));
        assertTrue(offered("?gateways=tosspayments").isEmpty(), "사용 off: no gateway takes payments");
        naver = adminEntry(admin, "naverpay");
        assertEquals(List.of(true, false), List.of(Json.at(naver, "enabled"), Json.at(naver, "configured")), "switched on but unserved: " + naver);
    }

    @Test
    void aCheckoutForAnUnservedMethodIsRefusedWithoutARow() throws Exception {
        for (boolean card : new boolean[] {false, true}) {
            if (card) app.setToss(FakeToss.card(false));
            else app.clearToss();
            Customer c = app.customer();
            UUID booking = app.request(c.id(), 10_000, 0, 48, 7);
            Res r = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", booking.toString(), "method", "naverpay",
                    "expected_deposit", 10_000L, "expected_final_price", 10_000L, "expected_quote_message_id", app.quoteMessage(booking)));
            assertEquals(400, r.status(), r.toString());
            assertEquals("payment_method_disabled", r.code());
            assertEquals(0L, app.count("SELECT count(*) FROM checkouts WHERE booking_id = $1", booking), "a refused checkout leaves no pending row");
        }
        app.clearToss();
        assertTrue(offered("?gateways=tosspayments").isEmpty(), "without Toss payment stays unavailable");
    }

    @Test
    void anEmptyMethodListIsRefusedAndThePreviousKept() throws Exception {
        String admin = app.staffToken("admin");
        Res r = app.call("PUT", "/v1/admin/payment-methods", admin, Json.obj("enabled", List.of()));
        assertEquals(400, r.status(), r.toString());
        assertEquals("payment_methods_empty", r.code());
        Res listed = app.call("GET", "/v1/admin/payment-methods", admin, null);
        assertTrue(((List<?>) listed.body()).stream().anyMatch(m -> Boolean.TRUE.equals(Json.at(m, "enabled"))), "previous list kept: " + listed);
    }
}
