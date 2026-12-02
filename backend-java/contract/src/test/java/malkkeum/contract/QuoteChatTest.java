package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callKeyed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Quote card in chat (consult-first off, as common::app runs): staff send-quote posts a card copied from the booking row,
 * the customer pays the server-computed 10% deposit once (bound to the card they tapped), and a free-window cancel
 * refunds it. rust: tests/quote_chat.rs (every case but a_settle_read_before_the_payment_landed_returns_the_same_booking_
 * and_never_refunds, which calls checkouts::settle directly: CheckoutsDevAppTest).
 */
class QuoteChatTest {
    static final String MOVE_ANSWERS = """
            {"cleaning_type":"standard","luggage":"empty","building":"apartment","layout":"two_rooms",
             "duplex":false,"bathrooms":1,"balconies":1,"elevator":true,"floor_3_or_higher":true}""";
    final Target app = Target.underTest();
    String desk;

    @BeforeEach
    void fresh() {
        assumeTrue(Bk.enabled(), "CONTRACT_DATABASE_URL, CONTRACT_JWT_SECRET and CONTRACT_DATA_KEY not set");
        Bk.reset();
        Bk.setting("consult_first", "false");
        desk = Bk.desk();
    }

    record Quoted(UUID id, long estimate) {}

    /**
     * A move-out request {@code days} out at 8, priced before pay-now: these cases cover the deposit card such a request
     * still gets after the switch went off (a new quote request is refused then). rust: quote_chat.rs::quote_booking.
     */
    static Quoted quoteBooking(Target app, Bk.Customer c, int days) {
        Bk.setting("consult_first", "true");
        Map<String, Object> body = new HashMap<>(Map.of("service_code", "move_out", "address_id", c.address().toString(),
                "visit_date", Bk.todayKst().plusDays(days).toString(), "start_hour", 8, "visit_notes", Map.of()));
        body.put("answers", Common.JSON.readValue(MOVE_ANSWERS, Map.class));
        Common.Res b = call(app, "POST", "/v1/bookings", c.token(), body);
        assertEquals(200, b.status(), "quote request: " + b);
        assertEquals(0, b.body().get("status").asInt(), "consultation until the deposit: " + b);
        Bk.setting("consult_first", "false");
        Quoted q = new Quoted(UUID.fromString(b.str("id")), b.body().get("estimate").asLong());
        Common.exec("UPDATE bookings SET final_price = $2 WHERE id = $1", q.id(), q.estimate());
        return q;
    }

    static Common.Res sendQuote(Target app, String token, UUID id, Object body) {
        return call(app, "POST", "/v1/admin/bookings/" + id + "/send-quote", token, body);
    }

    static List<Long> charged(UUID id) {
        List<Object> r = Common.rows("SELECT COALESCE(SUM(amount), 0)::bigint, COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1", id)
                .get(0);
        return List.of(((Number) r.get(0)).longValue(), ((Number) r.get(1)).longValue());
    }

    static Map<String, Object> seen(Bk.Customer c, long deposit, long price, JsonNode card) {
        return Map.of("payment_method_id", c.card().toString(), "expected_deposit", deposit, "expected_final_price", price,
                "expected_quote_message_id", card.get("id").asString());
    }

    static short status(UUID id) { return ((Number) Common.one("SELECT status FROM bookings WHERE id = $1", id)).shortValue(); }

    /** common::verified_pro: (token, pro id). */
    static String[] pro(Target app, String phone) {
        String[] login = Common.login(app, phone, "partner");
        Common.exec("UPDATE pros SET status = 'verified' WHERE id = $1", UUID.fromString(login[1]));
        return login;
    }

    /** A staff row of {@code role} (admin or consultant) and an access token naming {@code tokenRole}. */
    static String[] staff(String role, String tokenRole) {
        UUID id = UUID.randomUUID();
        Common.exec("INSERT INTO staff (id, email, name, password_hash, role) VALUES ($1, $2, 'Desk', 'x', $3)", id, id + "@test.local", role);
        return new String[] {Common.issueAccess(id, tokenRole, 0), id.toString()};
    }

    @Test
    void sendQuoteWithoutASlotRefusesAKeptVisitThatAlreadyStarted() {
        Bk.Customer c = Bk.customer(app, "010-5400-0009");
        Quoted q = quoteBooking(app, c, 12);
        // The kept slot is today: its visit has begun, so the payment window would already be closed.
        Common.exec("UPDATE bookings SET visit_date = $2 WHERE id = $1", q.id(), Bk.todayKst());
        Common.Res b = sendQuote(app, desk, q.id(), Map.of("final_price", q.estimate()));
        assertNotEquals(200, b.status(), b.toString());
        assertEquals("date_out_of_range", b.code(), b.toString());
        assertNull(Common.one("SELECT pay_due_at FROM bookings WHERE id = $1", q.id()), "no payment window was set");
    }

    @Test
    void quoteCardCarriesTheBookingAndTheDepositIsPaidOnceThenRefunded() {
        Bk.Customer c = Bk.customer(app, "010-5400-0001");
        Quoted q = quoteBooking(app, c, 10);
        LocalDate visit = Bk.todayKst().plusDays(10);
        Common.Res msg = sendQuote(app, desk, q.id(), Map.of("final_price", 350_000));
        assertEquals(200, msg.status(), "send-quote: " + msg);
        assertEquals("quote", msg.str("kind"));
        JsonNode body = msg.body().get("body");
        assertEquals(q.id().toString(), body.get("booking_id").asString());
        assertEquals(350_000, body.get("final_price").asLong());
        assertEquals(35_000, body.get("deposit").asLong(), "round100(10%) of the confirmed price");
        assertEquals(315_000, body.get("balance").asLong());
        assertEquals("move_out", body.get("service_code").asString());
        assertEquals(visit.toString(), body.get("visit_date").asString());
        assertEquals(8, body.get("start_hour").asInt());
        assertEquals(q.estimate(), body.get("estimate").asLong());
        assertEquals("apartment", body.get("answers").get("building").asString());
        assertEquals("two_rooms", body.get("answers").get("layout").asString());

        Map<String, Object> pay = seen(c, 35_000, 350_000, msg.body());
        String uri = "/v1/bookings/" + q.id() + "/deposit";
        Target.Response h1 = Common.rawKeyed(app, "POST", uri, c.token(), pay, "u4-deposit-1");
        assertEquals(200, h1.status(), "deposit: " + h1.text());
        assertNull(h1.header("idempotent-replayed"), "first call is not a replay");
        JsonNode paid = Common.JSON.readTree(h1.body());
        assertEquals(1, paid.get("status").asInt(), "confirmed after the deposit: " + paid);
        assertEquals(35_000, paid.get("paid_amount").asLong());
        // Same key: the stored response is replayed, nothing is charged twice.
        Target.Response h2 = Common.rawKeyed(app, "POST", uri, c.token(), pay, "u4-deposit-1");
        assertEquals(200, h2.status(), "replay: " + h2.text());
        assertEquals("true", h2.header("idempotent-replayed"));
        assertEquals(paid, Common.JSON.readTree(h2.body()), "identical replayed body");
        // A new key is a second attempt: refused.
        Common.Res second = callKeyed(app, "POST", uri, c.token(), pay, "u4-deposit-2");
        assertEquals(List.of(409, "already_confirmed"), List.of(second.status(), String.valueOf(second.code())), "second deposit: " + second);
        assertEquals(List.of(35_000L, 0L), charged(q.id()), "one deposit charge");

        // A paid booking takes no further quote.
        Common.Res b = sendQuote(app, desk, q.id(), Map.of("final_price", 400_000));
        assertEquals(List.of(409, "not_open_quote"), List.of(b.status(), String.valueOf(b.code())), b.toString());

        // 10 days out is inside the free-cancel window: the whole deposit comes back.
        Common.Res cancelled = call(app, "POST", "/v1/bookings/" + q.id() + "/cancel", c.token(), null);
        assertEquals(200, cancelled.status(), cancelled.toString());
        assertEquals(-1, cancelled.body().get("status").asInt());
        assertEquals(List.of(35_000L, 35_000L), charged(q.id()));
    }

    static Map<String, Object> depositCheckout(UUID id, JsonNode card) {
        return Map.of("kind", "deposit", "method", "card", "booking_id", id.toString(), "expected_deposit", card.get("body").get("deposit").asLong(),
                "expected_final_price", card.get("body").get("final_price").asLong(), "expected_quote_message_id", card.get("id").asString());
    }

    @Test
    void aReQuoteAfterTheCardWasShownIsRefusedWithTheNewAmount() {
        Bk.Customer c = Bk.customer(app, "010-5400-0003");
        Quoted q = quoteBooking(app, c, 10);
        JsonNode old = sendQuote(app, desk, q.id(), Map.of("final_price", 350_000)).body();
        // Re-quote while the customer still looks at the 35,000 card.
        JsonNode fresh = sendQuote(app, desk, q.id(), Map.of("final_price", 500_000)).body();

        String uri = "/v1/bookings/" + q.id() + "/deposit";
        Common.Res b = callKeyed(app, "POST", uri, c.token(), seen(c, 35_000, 350_000, old), "u4-stale");
        assertEquals(List.of(409, "price_changed"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        assertEquals(50_000, b.body().get("error").get("current").asLong(), "the amount now due");
        assertEquals(List.of(0L, 0L), charged(q.id()), "nothing charged");

        // The checkout path (Toss window) binds the same way.
        b = call(app, "POST", "/v1/checkouts", c.token(), depositCheckout(q.id(), old));
        assertEquals(List.of(409, "price_changed"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        Common.Res intent = callKeyed(app, "POST", "/v1/checkouts", c.token(), depositCheckout(q.id(), fresh), "u4-ck");
        assertEquals(200, intent.status(), intent.toString());
        assertEquals(50_000, intent.body().get("amount").asLong());
        Common.Res done = callKeyed(app, "POST", "/v1/checkouts/" + intent.str("id") + "/confirm", c.token(), Map.of("payment_id", "dev:paid"), "u4-ck-ok");
        assertEquals(List.of(200, "paid"), List.of(done.status(), String.valueOf(done.str("status"))), done.toString());
        assertEquals(1, status(q.id()), "confirmed by the checkout deposit");
        assertEquals(List.of(50_000L, 0L), charged(q.id()));
    }

    @Test
    void aReQuoteRacingTheDepositChangesTheAmountPriceChangedNoCharge() throws Exception {
        raceDepositAgainst("010-5400-0004", "UPDATE bookings SET final_price = 500000, deposit = 50000 WHERE id = ?");
    }

    @Test
    void aReQuoteRacingTheDepositSameDepositNewPriceIsPriceChangedNoCharge() throws Exception {
        // 350,400 keeps the deposit at 35,000: only the locked final-price check catches it.
        raceDepositAgainst("010-5400-0009", "UPDATE bookings SET final_price = 350400 WHERE id = ?");
    }

    /** Holds the booking row while a deposit for the 350,000 card starts, applies {@code requote} under that lock, releases it. */
    private void raceDepositAgainst(String phone, String requote) throws Exception {
        Bk.Customer c = Bk.customer(app, phone);
        Quoted q = quoteBooking(app, c, 10);
        UUID proId = UUID.fromString(pro(app, "010-5400-0104")[1]);
        UUID quote = (UUID) Common.one("INSERT INTO quotes (booking_id, pro_id, amount) VALUES ($1, $2, 350000) RETURNING id", q.id(), proId);
        Common.Res card = sendQuote(app, desk, q.id(), Map.of("final_price", 350_000, "quote_id", quote.toString()));
        assertEquals(200, card.status(), card.toString());

        Common.Res b;
        try (Connection hold = Common.connect()) {
            hold.setAutoCommit(false);
            try (PreparedStatement ps = hold.prepareStatement("SELECT 1 FROM bookings WHERE id = ? FOR UPDATE")) {
                ps.setObject(1, q.id());
                ps.executeQuery().close();
            }
            CompletableFuture<Common.Res> pay = CompletableFuture.supplyAsync(() -> callKeyed(app, "POST", "/v1/bookings/" + q.id() + "/deposit", c.token(),
                    seen(c, 35_000, 350_000, card.body()), "u4-race"));
            Common.untilLockWaiter();
            // Lock order: booking first, so while it waits the deposit holds no quote lock (no deadlock with send_quote).
            try (Connection probe = Common.connect()) {
                probe.setAutoCommit(false);
                try (PreparedStatement ps = probe.prepareStatement("SELECT 1 FROM quotes WHERE id = ? FOR UPDATE NOWAIT")) {
                    ps.setObject(1, quote);
                    ps.executeQuery().close();
                } catch (SQLException e) {
                    throw new AssertionError("quote row is free", e);
                }
                probe.rollback();
            }
            // The re-quote lands between the deposit's read and its write.
            try (PreparedStatement ps = hold.prepareStatement(requote)) {
                ps.setObject(1, q.id());
                ps.executeUpdate();
            }
            hold.commit();
            b = pay.get();
        }
        assertEquals(List.of(409, "price_changed"), List.of(b.status(), String.valueOf(b.code())), "re-checked under the lock: " + b);
        assertEquals(List.of(0L, 0L), charged(q.id()), "the card is never charged");
        assertEquals(0, status(q.id()), "still a consultation");
    }

    @Test
    void sendQuoteValidatesPriceNoteRatioAndWhoMaySend() {
        Bk.Customer c = Bk.customer(app, "010-5400-0002");
        Quoted q = quoteBooking(app, c, 12);
        for (Object[] p : new Object[][] {{0, "zero"}, {49, "rounds to 0"}, {9_900, "under the minimum"}, {50_000_100, "over the maximum"}}) {
            Common.Res b = sendQuote(app, desk, q.id(), Map.of("final_price", p[0]));
            assertEquals(List.of(400, "invalid_amount"), List.of(b.status(), String.valueOf(b.code())), p[1] + ": " + b);
        }
        Common.Res b = sendQuote(app, desk, q.id(), Map.of("final_price", q.estimate(), "note", "가".repeat(301)));
        assertEquals(List.of(400, "note_too_long"), List.of(b.status(), String.valueOf(b.code())), b.toString());

        // More than 3x the estimate: consultants can't, admins only with override.
        long far = q.estimate() * 4;
        b = sendQuote(app, desk, q.id(), Map.of("final_price", far));
        assertEquals(List.of(409, "quote_override_required"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        assertEquals(403, sendQuote(app, desk, q.id(), Map.of("final_price", far, "override", true)).status(), "consultant override");
        String admin = staff("admin", "staff_admin")[0];
        b = sendQuote(app, admin, q.id(), Map.of("final_price", q.estimate() / 4));
        assertEquals(List.of(409, "quote_override_required"), List.of(b.status(), String.valueOf(b.code())), "under 0.3x: " + b);
        b = sendQuote(app, admin, q.id(), Map.of("final_price", far, "override", true));
        assertEquals(200, b.status(), "admin override: " + b);

        // Not staff: refused.
        assertEquals(403, sendQuote(app, c.token(), q.id(), Map.of("final_price", q.estimate())).status(), "customer token");
        assertEquals(403, sendQuote(app, pro(app, "010-5400-0102")[0], q.id(), Map.of("final_price", q.estimate())).status(), "pro token");

        // A deactivated account's still-valid access token can't send.
        String[] gone = staff("consultant", "staff_consultant");
        Common.exec("UPDATE staff SET active = FALSE WHERE id = $1", UUID.fromString(gone[1]));
        assertEquals(401, sendQuote(app, gone[0], q.id(), Map.of("final_price", q.estimate())).status(), "deactivated staff");

        // A quote id from nowhere rolls the whole send back.
        Object before = Common.one("SELECT final_price FROM bookings WHERE id = $1", q.id());
        long cards = Common.count("SELECT count(*) FROM chat_messages WHERE kind = 'quote'");
        b = sendQuote(app, desk, q.id(), Map.of("final_price", q.estimate(), "quote_id", UUID.randomUUID().toString()));
        assertEquals(List.of(409, "quote_unavailable"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        assertEquals(before, Common.one("SELECT final_price FROM bookings WHERE id = $1", q.id()), "price unchanged");
        assertEquals(cards, Common.count("SELECT count(*) FROM chat_messages WHERE kind = 'quote'"), "no card posted");
    }

    @Test
    void sendQuoteIgnoresCardFieldsInTheRequest() {
        Bk.Customer c = Bk.customer(app, "010-5400-0005");
        Quoted q = quoteBooking(app, c, 12);
        LocalDate visit = Bk.todayKst().plusDays(12);
        long price = (q.estimate() / 100) * 100 + 49;
        // The visit slot is a real input of the payment request: a past date is refused, never copied to the card.
        Common.Res msg = sendQuote(app, desk, q.id(), Map.of("final_price", price, "visit_date", "2000-01-01", "start_hour", 3));
        assertEquals(422, msg.status(), "past slot: " + msg);
        msg = sendQuote(app, desk, q.id(), Map.of("final_price", price, "deposit", 1, "balance", 1, "estimate", 1));
        assertEquals(200, msg.status(), "send-quote: " + msg);
        JsonNode body = msg.body().get("body");
        assertEquals(price - 49, body.get("final_price").asLong(), "rounded to 100 won");
        assertNotEquals(1, body.get("deposit").asLong());
        assertEquals(visit.toString(), body.get("visit_date").asString(), "from the booking, not the request");
        assertEquals(8, body.get("start_hour").asInt());
        assertEquals(q.estimate(), body.get("estimate").asLong());
    }

    @Test
    void aSmallReQuoteOrANewerQuoteMessageIsPriceChanged() {
        Bk.Customer c = Bk.customer(app, "010-5400-0006");
        Quoted q = quoteBooking(app, c, 10);
        JsonNode first = sendQuote(app, desk, q.id(), Map.of("final_price", 350_000)).body();
        // Same deposit (round100 of 10%), different price.
        JsonNode second = sendQuote(app, desk, q.id(), Map.of("final_price", 350_400)).body();
        assertEquals(35_000, second.get("body").get("deposit").asLong());
        String uri = "/v1/bookings/" + q.id() + "/deposit";
        Common.Res b = call(app, "POST", uri, c.token(), seen(c, 35_000, 350_000, first));
        assertEquals(List.of(409, "price_changed"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        assertEquals(List.of(35_000L, 350_400L), List.of(b.body().get("error").get("current").asLong(), b.body().get("error").get("final_price").asLong()));
        assertEquals(second.get("id").asString(), b.body().get("error").get("quote_message_id").asString());

        // Same price again but a newer card (e.g. another pro): the older card's id is refused.
        JsonNode third = sendQuote(app, desk, q.id(), Map.of("final_price", 350_400)).body();
        b = call(app, "POST", uri, c.token(), seen(c, 35_000, 350_400, second));
        assertEquals(List.of(409, "price_changed"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        assertEquals(third.get("id").asString(), b.body().get("error").get("quote_message_id").asString());
        assertEquals(List.of(0L, 0L), charged(q.id()));

        b = call(app, "POST", uri, c.token(), seen(c, 35_000, 350_400, third));
        assertEquals(200, b.status(), "the newest card pays: " + b);
        assertEquals(List.of(35_000L, 0L), charged(q.id()));
    }

    @Test
    void overrideRightsComeFromTheStaffRowNotTheToken() {
        Bk.Customer c = Bk.customer(app, "010-5400-0007");
        Quoted q = quoteBooking(app, c, 10);
        // A consultant row carrying an admin token (e.g. demoted after sign-in).
        String staleAdmin = staff("consultant", "staff_admin")[0];
        assertEquals(403, sendQuote(app, staleAdmin, q.id(), Map.of("final_price", q.estimate() * 4, "override", true)).status(),
                "override checks the staff row's role");
    }

    @Test
    void anOldAppWithoutExpectedFieldsStillPays() {
        Bk.Customer c = Bk.customer(app, "010-5400-0008");
        Quoted q = quoteBooking(app, c, 10);
        assertEquals(200, sendQuote(app, desk, q.id(), Map.of("final_price", 350_000)).status());
        Common.Res b = call(app, "POST", "/v1/bookings/" + q.id() + "/deposit", c.token(), Map.of("payment_method_id", c.card().toString()));
        assertEquals(200, b.status(), b.toString());
        assertEquals(List.of(35_000L, 0L), charged(q.id()));
    }

    @Test
    void aPartialCardBindingIsABadRequest() {
        Bk.Customer c = Bk.customer(app, "010-5400-0010");
        Quoted q = quoteBooking(app, c, 10);
        assertEquals(200, sendQuote(app, desk, q.id(), Map.of("final_price", 350_000)).status());
        Common.Res b = call(app, "POST", "/v1/bookings/" + q.id() + "/deposit", c.token(),
                Map.of("payment_method_id", c.card().toString(), "expected_deposit", 35_000));
        assertEquals(List.of(400, "invalid_request"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        b = call(app, "POST", "/v1/checkouts", c.token(), Map.of("kind", "deposit", "method", "card", "booking_id", q.id().toString(),
                "expected_deposit", 35_000, "expected_final_price", 350_000));
        assertEquals(List.of(400, "invalid_request"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        assertEquals(List.of(0L, 0L), charged(q.id()));
    }

    /** A checkout made for one card, then a re-quote, then the payment settles. {@code bound} false: the app sends no card. */
    private void settleAfterRequote(String phone, long requotePrice, boolean bound) {
        Bk.Customer c = Bk.customer(app, phone);
        Quoted q = quoteBooking(app, c, 10);
        JsonNode card = sendQuote(app, desk, q.id(), Map.of("final_price", 350_000)).body();
        Map<String, Object> ck = bound ? depositCheckout(q.id(), card) : Map.of("kind", "deposit", "method", "card", "booking_id", q.id().toString());
        Common.Res intent = call(app, "POST", "/v1/checkouts", c.token(), ck);
        assertEquals(200, intent.status(), intent.toString());
        String checkout = intent.str("id");

        // The customer is in the PG window; staff re-quote.
        assertEquals(200, sendQuote(app, desk, q.id(), Map.of("final_price", requotePrice)).status());

        Common.Res b = call(app, "POST", "/v1/checkouts/" + checkout + "/confirm", c.token(), Map.of("payment_id", "dev:paid"));
        assertEquals(List.of(409, "price_changed"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        assertEquals(List.of("refunded", "price_changed"), Common.rows("SELECT status, refund_reason FROM checkouts WHERE id = $1", UUID.fromString(checkout)).get(0),
                "the PG payment was refunded");
        assertEquals(0, status(q.id()), "not confirmed");
        assertEquals(List.of(0L, 0L), charged(q.id()), "no payment recorded");
    }

    @Test
    void aCheckoutSettledAfterAReQuoteIsRefunded() { settleAfterRequote("010-5400-0011", 500_000, true); }

    @Test
    void aCheckoutSettledAfterASameDepositReQuoteIsRefunded() {
        // Same 35,000 deposit, so the amount check passes; the stored card binding catches it under lock.
        settleAfterRequote("010-5400-0012", 350_400, true);
    }

    @Test
    void anUnboundCheckoutSettledAfterASameDepositReQuoteIsRefunded() { settleAfterRequote("010-5400-0013", 350_400, false); }

    record Ck(Bk.Customer c, UUID id, String checkout) {}

    /** A deposit checkout bound to the current card. */
    private Ck depositCheckout(String phone) {
        Bk.Customer c = Bk.customer(app, phone);
        Quoted q = quoteBooking(app, c, 10);
        JsonNode card = sendQuote(app, desk, q.id(), Map.of("final_price", 350_000)).body();
        Common.Res intent = call(app, "POST", "/v1/checkouts", c.token(), depositCheckout(q.id(), card));
        assertEquals(200, intent.status(), intent.toString());
        return new Ck(c, q.id(), intent.str("id"));
    }

    private static void assertPaidOnce(UUID id, String checkout) {
        assertEquals("paid", Common.one("SELECT status FROM checkouts WHERE id = $1", UUID.fromString(checkout)), "never refunded");
        assertTrue(status(id) >= 1, "confirmed");
        assertEquals(List.of(35_000L, 0L), charged(id), "one deposit, nothing refunded");
    }

    @Test
    void twoConcurrentConfirmsOfOnePaymentFulfilOnceAndNeverRefund() {
        Ck k = depositCheckout("010-5400-0015");
        String confirm = "/v1/checkouts/" + k.checkout() + "/confirm";
        CompletableFuture<Common.Res> a = CompletableFuture.supplyAsync(() -> call(app, "POST", confirm, k.c().token(), Map.of("payment_id", "dev:paid")));
        CompletableFuture<Common.Res> b = CompletableFuture.supplyAsync(() -> call(app, "POST", confirm, k.c().token(), Map.of("payment_id", "dev:paid")));
        Common.Res r1 = a.join();
        Common.Res r2 = b.join();
        assertEquals(List.of(200, 200), List.of(r1.status(), r2.status()), r1 + " " + r2);
        assertEquals(r1.str("booking_id"), r2.str("booking_id"));
        assertPaidOnce(k.id(), k.checkout());
    }

    @Test
    void aDepositSettledAfterAnotherCheckoutConfirmedTheBookingIsRefundedWithNotice() {
        Ck k = depositCheckout("010-5400-0016");
        // A second checkout for the same booking (customer retried, or two devices).
        Common.Res intent = call(app, "POST", "/v1/checkouts", k.c().token(), Map.of("kind", "deposit", "method", "card", "booking_id", k.id().toString()));
        assertEquals(200, intent.status(), intent.toString());
        String second = intent.str("id");
        assertNotEquals(k.checkout(), second);
        Common.Res b = call(app, "POST", "/v1/checkouts/" + k.checkout() + "/confirm", k.c().token(), Map.of("payment_id", "dev:paid"));
        assertEquals(200, b.status(), b.toString());

        // The other payment (a different Toss order) settles for the already confirmed booking, then retries.
        for (String want : List.of("already_confirmed", "checkout_closed")) {
            b = call(app, "POST", "/v1/checkouts/" + second + "/confirm", k.c().token(), Map.of("payment_id", "dev:card"));
            assertEquals(List.of(409, want), List.of(b.status(), String.valueOf(b.code())), b.toString());
        }
        assertEquals(List.of("refunded", "already_confirmed"), Common.rows("SELECT status, refund_reason FROM checkouts WHERE id = $1", UUID.fromString(second)).get(0));
        assertEquals(1, Common.count("SELECT count(*) FROM notifications WHERE owner_role = 'customer' AND owner_id = $1 AND kind = 'payment.refunded'", k.c().user()),
                "told once, not per retry");
        assertPaidOnce(k.id(), k.checkout());
    }

    @Test
    void aQuoteCardIsStampedWhenWrittenNotWhenItsTransactionBegan() {
        Bk.Customer c = Bk.customer(app, "010-5400-0016");
        Quoted q = quoteBooking(app, c, 10);
        JsonNode card = sendQuote(app, desk, q.id(), Map.of("final_price", 350_000)).body();
        // bookings.updated_at is the send-quote transaction's now(); the card must be later than it.
        assertEquals(Boolean.TRUE, Common.one("SELECT m.created_at > b.updated_at FROM chat_messages m, bookings b WHERE m.id = $1 AND b.id = $2",
                UUID.fromString(card.get("id").asString()), q.id()), "quote message stamped with clock_timestamp()");
    }

    @Test
    void resendRepeatsTheLastQuoteCardUnchangedAndIsAudited() {
        Bk.Customer c = Bk.customer(app, "010-5400-0011");
        Quoted q = quoteBooking(app, c, 10);
        JsonNode first = sendQuote(app, desk, q.id(), Map.of("final_price", 350_000)).body();
        Common.Res again = call(app, "POST", "/v1/admin/bookings/" + q.id() + "/resend-quote", desk, null);
        assertEquals(200, again.status(), "resend-quote: " + again);
        assertEquals("quote", again.str("kind"));
        assertEquals(first.get("body"), again.body().get("body"), "the card is repeated, not recomputed");
        assertNotEquals(first.get("id"), again.body().get("id"));
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'quote.resend' AND target = $1", q.id().toString()));
    }

    @Test
    void resendBeforeAnyQuoteWasSentIsAConflict() {
        Bk.Customer c = Bk.customer(app, "010-5400-0012");
        Quoted q = quoteBooking(app, c, 10);
        assertEquals(409, call(app, "POST", "/v1/admin/bookings/" + q.id() + "/resend-quote", desk, null).status());
    }

    /** rust: pay_now_refuses_a_new_quote_request_and_a_first_price_on_an_open_one. */
    @Test
    void payNowRefusesANewQuoteRequestAndAFirstPriceOnAnOpenOne() {
        Bk.Customer c = Bk.customer(app, "010-5400-0013");
        Map<String, Object> body = new HashMap<>(Map.of("service_code", "move_out", "address_id", c.address().toString(),
                "visit_date", Bk.todayKst().plusDays(10).toString(), "start_hour", 8, "visit_notes", Map.of()));
        body.put("answers", Common.JSON.readValue(MOVE_ANSWERS, Map.class));
        // Pay-now (consult-first off): a quote service has no price yet, so it cannot be booked at all.
        Common.Res b = call(app, "POST", "/v1/bookings", c.token(), body);
        assertEquals(List.of(400, "quote_not_bookable"), List.of(b.status(), String.valueOf(b.code())), b.toString());
        // A request opened while consult-first was on and never priced: staff cannot put a price on it now.
        Bk.setting("consult_first", "true");
        b = call(app, "POST", "/v1/bookings", c.token(), body);
        assertEquals(200, b.status(), "quote request: " + b);
        Bk.setting("consult_first", "false");
        UUID id = UUID.fromString(b.str("id"));
        Common.Res r = sendQuote(app, desk, id, Map.of("final_price", 350_000));
        assertEquals(List.of(409, "quote_not_bookable"), List.of(r.status(), String.valueOf(r.code())), r.toString());
        assertNull(Common.one("SELECT deposit FROM bookings WHERE id = $1", id), "no payment request was made");
        assertEquals(0, Common.count("SELECT count(*) FROM chat_messages WHERE kind = 'quote' AND body->>'booking_id' = $1", id.toString()));
    }
}
