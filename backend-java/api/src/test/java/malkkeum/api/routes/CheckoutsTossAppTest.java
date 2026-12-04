package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.ProviderError;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.TossPayments;
import malkkeum.api.integrations.TossPaymentsTest;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.security.Crypto;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Checkouts against a fake Toss Payments API with the app in production mode, on a migrated scratch database. Ports of
 * tests/toss_payments.rs (intent, capture once with the stored amount, unclear confirms looked up, an early app confirm,
 * refused checkouts and keys, the virtual-account callback and its reversal, the reconciler settling an unconfirmed
 * order, saved-card charges on the billing MID and a lost charge answer, a lost or refused refund, console cancels via
 * webhooks, the daily diff per MID and a failing leg, a refund of a charge Toss never made) and tests/checkout_recon.rs
 * (the daily pull and the stale sweep), on payment-request (deposit) checkouts.
 */
class CheckoutsTossAppTest {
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

    private static Res checkout(Customer c, UUID booking, long amount, String method) throws Exception {
        return app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", booking.toString(), "method", method,
                "expected_deposit", amount, "expected_final_price", amount, "expected_quote_message_id", app.quoteMessage(booking)));
    }

    /** A customer, an open payment request of {@code amount} and its checkout. Returns {customer, booking, checkout}. */
    private static Object[] world(long amount, String method) throws Exception {
        Customer c = app.customer();
        UUID booking = app.request(c.id(), amount, 0, 48, 7);
        Res r = checkout(c, booking, amount, method);
        assertEquals(200, r.status(), r.toString());
        return new Object[] {c, booking, UUID.fromString((String) r.at("id"))};
    }

    private static Res tossConfirm(UUID id, String key, long amount) throws Exception {
        return app.call("POST", "/v1/checkouts/" + id + "/toss-confirm", null, Json.obj("payment_key", key, "amount", amount));
    }

    private static Res webhook(Object body, String signature) throws Exception {
        if (signature == null) return app.call("POST", "/v1/webhooks/tosspayments", null, body);
        return app.call("POST", "/v1/webhooks/tosspayments", null, body, "tosspayments-webhook-signature", signature,
                "tosspayments-webhook-transmission-time", "1800000000");
    }

    private static Object[] payment(UUID booking) {
        return Sql.on(app.db, "SELECT provider, provider_tx_id, refunded_amount, status, id FROM payments WHERE booking_id = $1", booking)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getObject(5, UUID.class)}).single();
    }

    @Test
    void tossIntentNamesTheGatewayAndItsClientKey() throws Exception {
        Customer c = app.customer();
        UUID booking = app.request(c.id(), 20_000, 0, 48, 7);
        for (String method : List.of("kakaopay", "transfer")) {
            Res r = checkout(c, booking, 20_000, method);
            assertEquals(200, r.status(), r.toString());
            assertEquals("tosspayments", r.at("gateway"));
            assertEquals(FakeToss.WINDOW_CK, r.at("channel_key"), "every method starts from the one client key");
            assertFalse(((Map<?, ?>) r.body()).containsKey("store_id"), "no PortOne fields");
        }
        app.setToss(FakeToss.card(false));
        Res off = checkout(c, booking, 20_000, "card");
        assertEquals(400, off.status());
        assertEquals("payment_method_disabled", off.code(), "사용 off: no gateway takes the payment");
        app.clearToss();
        assertEquals("payment_method_disabled", checkout(c, booking, 20_000, "card").code(), "production without a card");
        assertEquals(2L, app.count("SELECT count(*) FROM checkouts WHERE booking_id = $1", booking), "no row for a refused intent");
    }

    @Test
    void tossConfirmCapturesWithTheStoredAmountOnce() throws Exception {
        Object[] w = world(30_000, "card");
        Customer c = (Customer) w[0];
        UUID id = (UUID) w[2];
        Res wrong = tossConfirm(id, "pk_1", 31_000);
        assertEquals("amount_mismatch", wrong.code());
        assertTrue(toss.calls.isEmpty(), "a tampered amount never reaches Toss");
        Res done = tossConfirm(id, "pk_1", 30_000);
        assertEquals(Json.obj("status", "paid"), done.body(), "only the status goes back");
        List<FakeToss.Call> confirms = toss.callsOf("confirm");
        assertEquals(1, confirms.size());
        assertEquals(FakeToss.WINDOW_SK, confirms.get(0).secret(), "the window MID confirms");
        assertEquals(Json.obj("paymentKey", "pk_1", "orderId", id.toString(), "amount", 30_000L), confirms.get(0).body());
        Object[] ck = app.checkout(id);
        assertEquals("paid", ck[0]);
        UUID booking = (UUID) ck[1];
        assertEquals("tosspayments", payment(booking)[0]);
        assertEquals(id.toString(), payment(booking)[1]);
        assertEquals("paid", tossConfirm(id, "pk_1", 30_000).at("status"), "a reload re-posts harmlessly");
        Res appConfirm = app.call("POST", "/v1/checkouts/" + id + "/confirm", c.token(), Json.obj("payment_id", id.toString()));
        assertEquals(booking.toString(), appConfirm.at("booking_id"), appConfirm.toString());
        assertEquals(1, toss.callsOf("confirm").size(), "never captured twice");
    }

    @Test
    void anUnclearConfirmIsLookedUpBeforeItFails() throws Exception {
        UUID id = (UUID) world(10_000, "card")[2];
        toss.paid(id.toString(), 10_000);
        assertEquals("paid", tossConfirm(id, "pk_dup", 10_000).at("status"), "already processed: the lookup shows it paid");

        id = (UUID) world(10_000, "card")[2];
        toss.push("confirm", 500, Json.obj("code", "FAILED_INTERNAL_SYSTEM_PROCESSING"));
        toss.paid(id.toString(), 10_000);
        assertEquals("paid", tossConfirm(id, "pk_500", 10_000).at("status"), "a 500 whose payment went through anyway");

        for (Object[] sc : new Object[][] {{400, "ALREADY_COMPLETED_PAYMENT"}, {400, "DUPLICATED_REQUEST"}, {403, "FORBIDDEN_CONSECUTIVE_REQUEST"}}) {
            id = (UUID) world(10_000, "card")[2];
            toss.push("confirm", (Integer) sc[0], Json.obj("code", sc[1]));
            toss.paid(id.toString(), 10_000);
            assertEquals("paid", tossConfirm(id, "pk_again", 10_000).at("status"), (String) sc[1]);
        }
        id = (UUID) world(10_000, "card")[2];
        toss.push("confirm", 400, Json.obj("code", "ALREADY_PROCESSED_PAYMENT"));
        toss.paid(id.toString(), 10_000);
        toss.set(id.toString(), "status", "READY");
        Res ready = tossConfirm(id, "pk_ready", 10_000);
        assertEquals(503, ready.status(), "unclear, not a decline: " + ready);
        assertEquals("pending", app.checkout(id)[0]);

        id = (UUID) world(10_000, "card")[2];
        toss.push("confirm", 403, Json.obj("code", "REJECT_CARD_COMPANY"));
        Res no = tossConfirm(id, "pk_no", 10_000);
        assertEquals(402, no.status(), no.toString());
        assertEquals("pending", app.checkout(id)[0], "a decline leaves the checkout open");
    }

    @Test
    void anEarlyAppConfirmIsPendingNotDeclined() throws Exception {
        Object[] w = world(12_000, "card");
        Customer c = (Customer) w[0];
        UUID id = (UUID) w[2];
        Object body = Json.obj("payment_id", id.toString());
        Res unknown = app.call("POST", "/v1/checkouts/" + id + "/confirm", c.token(), body);
        assertEquals(409, unknown.status());
        assertEquals("payment_pending", unknown.code(), "unknown order");
        toss.paid(id.toString(), 12_000);
        toss.set(id.toString(), "status", "IN_PROGRESS");
        assertEquals("payment_pending", app.call("POST", "/v1/checkouts/" + id + "/confirm", c.token(), body).code(), "authenticated");
        assertEquals("pending", app.checkout(id)[0]);
        toss.set(id.toString(), "status", "DONE");
        assertEquals("paid", app.call("POST", "/v1/checkouts/" + id + "/confirm", c.token(), body).at("status"));
    }

    @Test
    void tossConfirmRefusesAPortoneCheckoutAndBadKeys() throws Exception {
        UUID id = (UUID) world(8_000, "transfer")[2];
        Sql.on(app.db, "UPDATE checkouts SET gateway = 'portone' WHERE id = $1", id).update();
        assertEquals("payment_not_for_checkout", tossConfirm(id, "pk_x", 8_000).code());
        assertEquals("invalid_input", tossConfirm(id, "pk x", 8_000).code());
        assertEquals(404, tossConfirm(UUID.randomUUID(), "pk_x", 8_000).status());
        assertTrue(toss.calls.isEmpty());
    }

    @Test
    void virtualAccountWaitsForTheDepositCallback() throws Exception {
        UUID id = (UUID) world(25_000, "virtual_account")[2];
        toss.confirmAs.put(id.toString(), Json.obj("status", "WAITING_FOR_DEPOSIT", "method", "가상계좌", "virtualAccount",
                Json.obj("bankCode", "88", "accountNumber", "X12345678", "dueDate", "2026-11-20T00:00:00+09:00")));
        Res r = tossConfirm(id, "pk_va", 25_000);
        assertEquals("awaiting_deposit", r.at("status"), r.toString());
        Object va = SerdeJson.parse(app.db.sql("SELECT virtual_account::text FROM checkouts WHERE id = ?").param(id).query(String.class).single());
        assertEquals("SHINHAN", Json.at(va, "bank"));
        assertEquals("X12345678", Json.at(va, "accountNumber"));
        assertEquals(Brand.brandName(app.db), Json.at(va, "remitteeName"), "Toss names no holder: the brand is shown");

        toss.set(id.toString(), "status", "DONE");
        Object callback = Json.obj("createdAt", "2026-11-18T10:00:00.000000", "secret", "s", "status", "DONE", "transactionKey", "t1", "orderId", id.toString());
        assertEquals(200, webhook(callback, null).status());
        assertEquals("paid", app.checkout(id)[0], "the re-read DONE settles it");

        toss.set(id.toString(), "status", "WAITING_FOR_DEPOSIT");
        Object reversed = Json.obj("createdAt", "2026-11-18T11:00:00.000000", "secret", "s", "status", "WAITING_FOR_DEPOSIT", "transactionKey", "t2",
                "orderId", id.toString());
        assertEquals(200, webhook(reversed, null).status());
        assertEquals(200, webhook(reversed, null).status(), "a repeat is harmless");
        UUID booking = (UUID) app.checkout(id)[1];
        assertEquals(1L, app.count("SELECT count(*) FROM cases WHERE booking_id = $1 AND kind = 'payment_dispute'", booking), "one case per order");
        assertEquals("deposit_reversed", app.db.sql("SELECT last_error FROM ops_health WHERE integration = 'payment_stuck'").query(String.class).single());
    }

    @Test
    void theReconcilerSettlesADoneOrderWeNeverConfirmed() throws Exception {
        UUID id = (UUID) world(14_000, "card")[2];
        toss.paid(id.toString(), 14_000);
        Sql.on(app.db, "UPDATE checkouts SET created_at = now() - interval '5 minutes' WHERE id = $1", id).update();
        app.bean(CheckoutRecon.class).reconcilePass();
        assertEquals("paid", app.checkout(id)[0]);
        assertTrue(toss.callsOf("order").stream().allMatch(c -> c.secret().equals(FakeToss.WINDOW_SK)), "looked up on the window MID");
    }

    @Test
    void aWrongAmountAtTossIsRefundedThere() throws Exception {
        Object[] w = world(18_000, "card");
        Customer c = (Customer) w[0];
        UUID id = (UUID) w[2];
        toss.paid(id.toString(), 19_000);
        Res r = app.call("POST", "/v1/checkouts/" + id + "/confirm", c.token(), Json.obj("payment_id", id.toString()));
        assertEquals(400, r.status(), r.toString());
        assertEquals("amount_mismatch", r.code());
        assertEquals("failed", app.checkout(id)[0], "the money is back, the checkout failed");
        List<FakeToss.Call> cancels = toss.callsOf("cancel");
        assertEquals(1, cancels.size());
        assertEquals(19_000L, Json.at(cancels.get(0).body(), "cancelAmount"), "what Toss took, not what we asked");
        assertEquals(19_000L, Json.at(cancels.get(0).body(), "refundableAmount"));
        assertEquals(0, app.booking((UUID) w[1])[0]);
    }

    @Test
    void webhooksSettleAndFlagConsoleCancelsOnce() throws Exception {
        UUID id = (UUID) world(22_000, "card")[2];
        toss.paid(id.toString(), 22_000);
        Object done = Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "createdAt", "x", "data", Json.obj("orderId", id.toString(), "status", "DONE"));
        assertEquals(200, webhook(done, null).status());
        UUID booking = (UUID) app.checkout(id)[1];
        UUID paymentId = (UUID) payment(booking)[4];
        Sql.on(app.db, "INSERT INTO tax_invoice_requests (checkout_id, business_number, company_name, representative, email, state) VALUES ($1, '1234567890', 'c', 'r', 'e@example.com', 'requested')",
                id).update();
        Sql.on(app.db, "UPDATE tax_invoice_requests SET payment_id = $2 WHERE checkout_id = $1", id, paymentId).update();

        toss.set(id.toString(), "balanceAmount", 12_000L);
        toss.set(id.toString(), "status", "PARTIAL_CANCELED");
        Object partial = Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "data", Json.obj("orderId", id.toString(), "status", "PARTIAL_CANCELED"));
        assertEquals(200, webhook(partial, null).status());
        assertEquals(200, webhook(partial, null).status());
        assertEquals("partially_refunded", payment(booking)[3]);
        assertEquals(10_000L, payment(booking)[2]);
        assertEquals(1L, app.count("SELECT count(*) FROM disputes WHERE payment_id = $1 AND kind = 'Transaction.PartialCancelled'", paymentId));

        toss.set(id.toString(), "balanceAmount", 0L);
        toss.set(id.toString(), "status", "CANCELED");
        Object cancelled = Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "data", Json.obj("orderId", id.toString(), "status", "CANCELED"));
        assertEquals(200, webhook(cancelled, null).status());
        assertEquals(200, webhook(cancelled, null).status(), "a replay changes nothing");
        assertEquals("refunded", payment(booking)[3]);
        assertEquals(22_000L, payment(booking)[2], "recorded as refunded in full");
        assertEquals(2L, app.count("SELECT count(*) FROM disputes WHERE payment_id = $1", paymentId), "one dispute per cumulative amount");
        List<String> cases = Sql.on(app.db, "SELECT summary FROM cases WHERE booking_id = $1 AND kind = 'payment_dispute'", booking).query(String.class).list();
        assertEquals(2, cases.size());
        assertTrue(cases.get(0).contains("Toss Payments"), cases.get(0));
        assertEquals("cancelled", app.db.sql("SELECT state FROM tax_invoice_requests WHERE checkout_id = ?").param(id).query(String.class).single(),
                "a full console cancel cancels the queued tax invoice request");

        // A cancel we recorded ourselves is not flagged.
        UUID other = (UUID) world(9_000, "card")[2];
        toss.paid(other.toString(), 9_000);
        assertEquals(200, webhook(Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "data", Json.obj("orderId", other.toString(), "status", "DONE")), null).status());
        UUID otherBooking = (UUID) app.checkout(other)[1];
        Sql.on(app.db, "UPDATE payments SET refunded_amount = 9000, status = 'refunded' WHERE booking_id = $1", otherBooking).update();
        toss.set(other.toString(), "balanceAmount", 0L);
        assertEquals(200, webhook(Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "data", Json.obj("orderId", other.toString(), "status", "CANCELED")), null)
                .status());
        assertEquals(0L, app.count("SELECT count(*) FROM disputes WHERE payment_id = (SELECT id FROM payments WHERE booking_id = $1)", otherBooking));

        Res unknown = webhook(Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "data", Json.obj("orderId", "nobody-1", "status", "DONE")), null);
        assertEquals(200, unknown.status(), "an unknown order is acknowledged");
    }

    @Test
    void signedWebhooksVerifyWhenTheSecurityKeyAndHeaderArePresent() throws Exception {
        UUID id = (UUID) world(7_000, "card")[2];
        toss.paid(id.toString(), 7_000);
        Map<String, Object> done = Json.obj("eventType", "PAYMENT_STATUS_CHANGED", "data", Json.obj("orderId", id.toString(), "status", "DONE"));
        Res bad = webhook(done, "v1:bogus");
        assertEquals(401, bad.status(), "a bad signature is refused");
        assertEquals("bad_signature", app.db.sql("SELECT last_error FROM ops_health WHERE integration = 'tosspayments_webhook'").query(String.class).single());
        String body = SerdeJson.write(done);
        String sig = TossPaymentsTest.sign(FakeToss.SECURITY_KEY, "1800000000", body.getBytes(StandardCharsets.UTF_8));
        Res good = app.call("POST", "/v1/webhooks/tosspayments", null, body, "tosspayments-webhook-signature", sig, "tosspayments-webhook-transmission-time",
                "1800000000");
        assertEquals(200, good.status(), good.toString());
        assertEquals("paid", app.checkout(id)[0]);
        app.clearToss();
        assertEquals(503, webhook(done, null).status(), "production without a Toss card");
        Res payout = app.call("POST", "/v1/webhooks/toss", null, Json.obj("eventType", "payout.changed"));
        assertEquals(503, payout.status(), "no payout key in production");
        assertEquals("provider_not_configured", payout.code());
    }

    private static UUID savedCard(UUID user, String billingKey, String customerKey) {
        Crypto.SealedBillingKey sealed = Crypto.sealBillingKey(app.cfg.dataKey(), billingKey);
        toss.billingKeys.put(billingKey, customerKey);
        return Sql.on(app.db, """
                INSERT INTO payment_methods (user_id, provider, billing_key, billing_key_digest, display_name, gateway, customer_key)
                VALUES ($1, 'card', $2, $3, 'toss card', 'tosspayments', $4) RETURNING id""", user, sealed.sealed(), sealed.digest(), customerKey)
                .query(UUID.class).single();
    }

    @Test
    void savedCardsPayARequestOnTheBillingMid() throws Exception {
        Customer c = app.customer();
        UUID booking = app.request(c.id(), 40_000, 0, 48, 7);
        UUID card = savedCard(c.id(), "bk_test_" + c.id().toString().replace("-", ""), UUID.randomUUID().toString());
        Res paid = app.call("POST", "/v1/bookings/" + booking + "/deposit", c.token(),
                Json.obj("payment_method_id", card.toString(), "expected_deposit", 40_000L, "expected_final_price", 40_000L, "expected_quote_message_id", app.quoteMessage(booking)));
        assertEquals(200, paid.status(), paid.toString());
        assertEquals(1L, paid.at("status"));
        assertEquals(1L, app.count("SELECT count(*) FROM notifications WHERE owner_role = 'customer' AND owner_id = $1 AND kind = 'payment.receipt'", c.id()),
                "a saved-card payment tells the customer like a Toss window payment");
        List<FakeToss.Call> charges = toss.callsOf("charge");
        assertEquals(1, charges.size());
        assertEquals(FakeToss.BILLING_SK, charges.get(0).secret());
        Object[] p = payment(booking);
        assertEquals("tosspayments_billing", p[0]);
        assertEquals(Json.at(charges.get(0).body(), "orderId"), p[1]);
        assertTrue(((String) p[1]).startsWith("full-"), "a payment request paid in full is recorded as kind full");
        assertEquals(Brand.shortBrand(app.db) + " 청소", Json.at(charges.get(0).body(), "orderName"));
    }

    @Test
    void aLostChargeAnswerIsLookedUpNeverChargedTwice() throws Exception {
        Customer c = app.customer();
        UUID booking = app.request(c.id(), 40_000, 0, 48, 7);
        UUID card = savedCard(c.id(), "bk_lost_" + c.id().toString().replace("-", ""), UUID.randomUUID().toString());
        toss.loseNextChargeAnswer = true;
        Res paid = app.call("POST", "/v1/bookings/" + booking + "/deposit", c.token(), Json.obj("payment_method_id", card.toString()));
        assertEquals(200, paid.status(), paid.toString());
        assertEquals("tosspayments_billing", payment(booking)[0]);
        List<FakeToss.Call> lookups = toss.callsOf("order");
        assertEquals(1, lookups.size(), "looked up once");
        assertEquals(FakeToss.BILLING_SK, lookups.get(0).secret(), "on the billing MID");
        assertEquals(1, toss.callsOf("charge").size(), "never charged twice");

        // A declined card: 402 with the decline, nothing recorded, the request still open.
        Customer d = app.customer();
        UUID open = app.request(d.id(), 40_000, 0, 48, 7);
        UUID declined = savedCard(d.id(), "bk_no_" + d.id().toString().replace("-", ""), UUID.randomUUID().toString());
        toss.push("charge", 403, Json.obj("code", "REJECT_CARD_COMPANY"));
        Res no = app.call("POST", "/v1/bookings/" + open + "/deposit", d.token(), Json.obj("payment_method_id", declined.toString()));
        assertEquals(402, no.status(), no.toString());
        assertEquals(0, app.booking(open)[0]);
    }

    @Test
    void aRefundWhoseAnswerWasLostIsRecordedAndAMovedBalanceIsRefused() {
        Providers p = app.providers();
        String run = UUID.randomUUID().toString().substring(0, 8);
        String landed = "order-landed-" + run;
        String moved = "order-moved-" + run;
        toss.paid(landed, 10_000);
        toss.set(landed, "balanceAmount", 7_000L);
        toss.paid(moved, 10_000);
        toss.set(moved, "balanceAmount", 5_000L);
        p.refundChecked("tosspayments", landed, 3_000, 10_000);
        try {
            p.refundChecked("tosspayments", moved, 3_000, 10_000);
            throw new AssertionError("a moved balance must be refused");
        } catch (ProviderError e) {
            assertTrue(e.is(ProviderError.Kind.DECLINED) && e.detail().equals(TossPayments.BALANCE_MOVED), e.getMessage());
        }
        assertTrue(toss.callsOf("cancel").isEmpty(), "neither sent a second cancel");

        // Queued, the refusal parks the refund for staff instead of retrying.
        UUID qid = Sql.on(app.db, "INSERT INTO refund_queue (provider, tx_id, amount, cancellable, next_at) VALUES ('tosspayments', $1, 3000, 10000, now()) RETURNING id", moved)
                .query(UUID.class).single();
        Refunds refunds = app.bean(Refunds.class);
        assertEquals(Refunds.Refund.PENDING, refunds.retryRefund(new Refunds.QueuedRefund(qid, "tosspayments", moved, 3_000, 10_000, 0, null)));
        assertEquals(1L, app.count("SELECT count(*) FROM refund_queue WHERE id = $1 AND review_required", qid));
        assertTrue(app.count("SELECT count(*) FROM cases WHERE summary LIKE 'A refund was refused by the payment gateway%'") >= 1);
    }

    @Test
    void aRefundOfAChargeTossNeverMadeStopsRetrying() {
        app.db.sql("DELETE FROM ops_health WHERE integration = 'payment_stuck'").update();
        String tx = "full-never-" + UUID.randomUUID().toString().substring(0, 8);
        UUID qid = Sql.on(app.db, "INSERT INTO refund_queue (provider, tx_id, amount, cancellable, attempts, next_at) VALUES ('tosspayments_billing', $1, 5000, 5000, 2, now()) RETURNING id",
                tx).query(UUID.class).single();
        Refunds refunds = app.bean(Refunds.class);
        assertEquals(Refunds.Refund.PENDING, refunds.retryRefund(new Refunds.QueuedRefund(qid, "tosspayments_billing", tx, 5_000, 5_000, 1, null)),
                "earlier tries still retry: the charge may land late");
        assertEquals(Refunds.Refund.DONE, refunds.retryRefund(new Refunds.QueuedRefund(qid, "tosspayments_billing", tx, 5_000, 5_000, 2, null)));
        assertTrue(toss.callsOf("cancel").isEmpty());
        assertTrue(app.db.sql("SELECT last_error FROM ops_health WHERE integration = 'payment_stuck'").query(String.class).optional().isEmpty(),
                "no stuck-refund alert for a charge that never happened");
    }

    // ------------------------------------------------------------------ daily diff and stale sweep (checkout_recon.rs)

    private static final Instant RUN_AT = Instant.parse("2026-11-15T18:00:00Z");
    private static final Instant TOO_EARLY = Instant.parse("2026-11-15T17:00:00Z");
    private static final Instant NOON_KST_ON_DAY = Instant.parse("2026-11-15T03:00:00Z");

    private static void diffDay(boolean billing) {
        Map<String, Object> card = FakeToss.card(true);
        if (!billing) {
            card.remove("billing_client_key");
            card.remove("billing_secret_key");
        }
        app.setToss(card);
        app.db.sql("DELETE FROM ops_failures WHERE integration = 'payment_mismatch'").update();
        app.db.sql("DELETE FROM settings WHERE key = 'payment_diff'").update();
        app.db.sql("DELETE FROM checkouts WHERE created_at BETWEEN '2026-11-14' AND '2026-11-19' AND result_booking_id IS NULL").update();
        java.util.function.BiFunction<String, Object[], Object> tx = (order, sa) -> Json.obj("orderId", order, "status", sa[0], "amount", sa[1],
                "transactionAt", "2026-11-15T12:00:00+09:00", "transactionKey", "t-" + order);
        toss.transactions = List.of(tx.apply("pay-matched", new Object[] {"DONE", 9000L}), tx.apply("pay-ghost", new Object[] {"DONE", 7000L}),
                tx.apply("pay-amount", new Object[] {"DONE", 8000L}), tx.apply("pay-dropped", new Object[] {"ABORTED", 6000L}));
    }

    private static void insertCheckout(UUID user, String payment, String status, long amount, Instant created) {
        Sql.on(app.db, """
                INSERT INTO checkouts (user_id, kind, method, amount, status, provider_payment_id, expires_at, created_at, gateway)
                         VALUES ($1, 'booking', 'card', $2, $3, $4, now() + interval '1 day', $5, 'tosspayments')""",
                user, amount, status, payment, OffsetDateTime.ofInstant(created, ZoneOffset.UTC)).update();
    }

    private static List<String> loggedCodes() {
        return app.db.sql("SELECT code FROM ops_failures WHERE integration = 'payment_mismatch' ORDER BY code").query(String.class).list();
    }

    @Test
    void dailyPullLogsEachDisagreementOnceAndRunsOnceADay() {
        diffDay(false);
        Customer c = app.customer();
        insertCheckout(c.id(), "pay-matched", "paid", 9000, NOON_KST_ON_DAY);
        insertCheckout(c.id(), "pay-amount", "paid", 7500, NOON_KST_ON_DAY);
        insertCheckout(c.id(), "pay-lost", "paid", 4000, NOON_KST_ON_DAY);
        CheckoutRecon recon = app.bean(CheckoutRecon.class);
        assertEquals(3, recon.paymentDiffAt(RUN_AT), "amount, missing locally, missing at Toss; matched and dropped stay quiet");
        assertEquals(List.of("amount_differs", "missing_at_provider", "missing_locally"), loggedCodes());
        assertEquals(0, recon.paymentDiffAt(RUN_AT), "the day is already reconciled");
        assertEquals(3, loggedCodes().size(), "no duplicate rows");
    }

    @Test
    void dailyPullWaitsForTheSettleHour() {
        diffDay(false);
        Customer c = app.customer();
        insertCheckout(c.id(), "pay-lost", "paid", 4000, NOON_KST_ON_DAY);
        CheckoutRecon recon = app.bean(CheckoutRecon.class);
        assertEquals(0, recon.paymentDiffAt(TOO_EARLY), "02:00 KST is too early");
        assertTrue(loggedCodes().isEmpty());
        assertEquals(4, recon.paymentDiffAt(RUN_AT), "three received Toss rows, one local row");
    }

    @Test
    void aCleanDayLogsNothing() {
        diffDay(false);
        Customer c = app.customer();
        insertCheckout(c.id(), "pay-matched", "paid", 9000, NOON_KST_ON_DAY);
        insertCheckout(c.id(), "pay-ghost", "paid", 7000, NOON_KST_ON_DAY);
        insertCheckout(c.id(), "pay-amount", "paid", 8000, NOON_KST_ON_DAY);
        Sql.on(app.db, "INSERT INTO checkouts (user_id, kind, method, amount, status, provider_payment_id, expires_at, created_at, gateway) VALUES ($1, 'booking', 'card', 5000, 'paid', 'po-legacy', now(), $2, 'portone')",
                c.id(), OffsetDateTime.ofInstant(NOON_KST_ON_DAY, ZoneOffset.UTC)).update();
        assertEquals(0, app.bean(CheckoutRecon.class).paymentDiffAt(RUN_AT));
        assertTrue(loggedCodes().isEmpty());
    }

    @Test
    void theDailyDiffRunsPerGateway() {
        diffDay(true);
        Customer c = app.customer();
        Instant noon = Instant.parse("2026-11-17T03:00:00Z");
        insertCheckout(c.id(), "ck-listed", "paid", 9000, noon);
        insertCheckout(c.id(), "ck-lost", "paid", 4000, noon);
        UUID demo = Sql.on(app.db, """
                INSERT INTO checkouts (user_id, kind, method, amount, status, provider_payment_id, expires_at, created_at, gateway)
                VALUES ($1, 'booking', 'card', 7000, 'paid', 'demo_pay_1', now() + interval '1 day', $2, 'tosspayments') RETURNING id""",
                c.id(), OffsetDateTime.ofInstant(noon, ZoneOffset.UTC)).query(UUID.class).single();
        Sql.on(app.db, "INSERT INTO demo_rows (tbl, row_key) VALUES ('checkouts', $1)", demo.toString()).update();
        toss.transactions = List.of(
                Json.obj("orderId", "ck-listed", "status", "DONE", "amount", 9000L, "transactionAt", "2026-11-17T12:00:00+09:00", "transactionKey", "t1"),
                Json.obj("orderId", "ck-ghost", "status", "DONE", "amount", 1000L, "transactionAt", "2026-11-17T13:00:00+09:00", "transactionKey", "t2"));
        int found = app.bean(CheckoutRecon.class).paymentDiffAt(Instant.parse("2026-11-18T00:00:00Z"));
        assertEquals(List.of("missing_at_provider", "missing_locally"), loggedCodes(), "one row per difference");
        assertEquals(2, found);
        List<FakeToss.Call> listed = toss.callsOf("transactions");
        assertEquals(List.of(FakeToss.WINDOW_SK, FakeToss.BILLING_SK), listed.stream().map(FakeToss.Call::secret).toList(), "one pull per MID");
        assertTrue(listed.get(0).path().contains("startDate=2026-11-16T23%3A00%3A00"), "KST wall time: " + listed.get(0).path());
    }

    @Test
    void aFailingDiffLegKeepsTheOtherLegs() {
        diffDay(true);
        toss.transactions = List.of();
        toss.push("transactions", 500, Json.obj("code", "FAILED_INTERNAL_SYSTEM_PROCESSING"));
        toss.billingTransactions = List.of(Json.obj("orderId", "full-ghost", "status", "DONE", "amount", 1000L, "transactionAt", "2026-11-17T13:00:00+09:00",
                "transactionKey", "t9"));
        assertEquals(1, app.bean(CheckoutRecon.class).paymentDiffAt(Instant.parse("2026-11-18T00:00:00Z")), "the pass survives a failing leg");
        assertEquals(List.of("diff_leg_failed", "missing_locally"), loggedCodes());
        Object state = SerdeJson.parse(app.db.sql("SELECT value::text FROM settings WHERE key = 'payment_diff'").query(String.class).single());
        assertNull(Json.at(state, "done_day"), "the day is tried again");
        assertTrue(Json.at(state, "attempted_at") instanceof String);
    }

    @Test
    void staleSweepCoversOnlyUnfinishedCheckoutsInsideItsWindow() {
        app.db.sql("DELETE FROM ops_health WHERE integration = 'payment_stuck'").update();
        String run = UUID.randomUUID().toString().substring(0, 8);
        for (String order : List.of("stale_paid", "ancient_paid", "fresh_paid", "stale_settled", "stale_failed")) toss.paid(order + run, 9000);
        toss.set("stale_failed" + run, "status", "ABORTED");
        Customer c = app.customer();
        Instant twoDays = Instant.now().minusSeconds(2 * 86_400);
        // Rows earlier runs left on this scratch database are not this sweep's subject.
        app.db.sql("UPDATE checkouts SET reconciled_at = now() WHERE reconciled_at IS NULL OR reconciled_at < now()").update();
        insertCheckout(c.id(), "stale_paid" + run, "pending", 9000, twoDays);
        insertCheckout(c.id(), "stale_failed" + run, "awaiting_deposit", 9000, twoDays);
        insertCheckout(c.id(), "ancient_paid" + run, "pending", 9000, Instant.now().minusSeconds(40 * 86_400));
        insertCheckout(c.id(), "fresh_paid" + run, "pending", 9000, Instant.now());
        insertCheckout(c.id(), "stale_settled" + run, "paid", 9000, twoDays);
        assertEquals(2, app.bean(CheckoutRecon.class).reconcileStale(), "only the two-day-old unfinished checkouts inside the 30 day window");
        java.util.function.Function<String, Boolean> claimed = order -> app.db.sql("SELECT reconciled_at IS NOT NULL FROM checkouts WHERE provider_payment_id = ?")
                .param(order + run).query(Boolean.class).single();
        assertTrue(claimed.apply("stale_paid"));
        assertTrue(claimed.apply("stale_failed"), "checked, though not paid");
        assertFalse(claimed.apply("ancient_paid"), "older than the window is left alone");
        assertFalse(claimed.apply("fresh_paid"), "under 24 h is the open sweep's job");
        assertFalse(claimed.apply("stale_settled"), "already settled checkouts are not re-polled");
        assertEquals("paid_unfulfilled_after_day",
                app.db.sql("SELECT last_error FROM ops_health WHERE integration = 'payment_stuck' AND last_fail_at IS NOT NULL").query(String.class).single());
    }
}
