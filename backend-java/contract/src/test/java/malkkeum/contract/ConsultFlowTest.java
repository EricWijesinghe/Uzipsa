package malkkeum.contract;

import static malkkeum.contract.Bk.capacity;
import static malkkeum.contract.Bk.chooseCoupon;
import static malkkeum.contract.Bk.couponHolder;
import static malkkeum.contract.Bk.request;
import static malkkeum.contract.Bk.requestId;
import static malkkeum.contract.Bk.send;
import static malkkeum.contract.Bk.sendOk;
import static malkkeum.contract.Bk.slotBody;
import static malkkeum.contract.Bk.weekdayIn;
import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * tests/consult_flow.rs ported (consult-first, the default): a request charges nothing and holds no seat; the payment
 * request sets the price, visit slot and deadline and holds the seat; the customer may put a coupon on it; unpaid
 * requests expire, unpriced ones close and paid visits complete through the server's own minute job. Paid states are
 * written as the deposit route writes them (that route belongs to the money slice). Settings the Rust tests change
 * through PUT /v1/admin/settings/business are written to their reg.* rows, which both servers read on every use.
 */
class ConsultFlowTest {
    final Target app = Target.underTest();
    String desk;

    @BeforeEach
    void fresh() {
        assumeTrue(Bk.enabled(), "CONTRACT_DATABASE_URL, CONTRACT_JWT_SECRET and CONTRACT_DATA_KEY not set");
        Bk.reset();
        desk = Bk.desk();
    }

    @Test
    void everyServiceStartsAsAFreeConsultationThatHoldsNoSeat() {
        Bk.Customer a = Bk.customer(app, "010-7100-0001");
        Bk.Customer b = Bk.customer(app, "010-7100-0002");
        LocalDate visit = weekdayIn(5);
        capacity(9, 1);
        Common.Res first = request(app, a, visit);
        assertEquals(200, first.status(), first.toString());
        assertEquals(0, first.body().get("status").asInt(), "consultation, not paid");
        assertTrue(first.body().get("final_price").isNull());
        assertEquals(0, first.body().get("paid_amount").asLong());
        assertEquals(45_000, first.body().get("estimate").asLong(), "the catalogue price is only an estimate");
        assertTrue(first.body().get("pay_due_at").isNull());
        UUID firstId = UUID.fromString(first.str("id"));
        assertTrue(Bk.payments(firstId).isEmpty(), "nothing charged at request");
        assertEquals(List.of("consultation_received"), Bk.systemCodes(firstId));
        assertEquals(200, request(app, b, visit).status(), "an unpriced request holds no seat");
        Common.Res sofa = call(app, "POST", "/v1/bookings", a.token(), Map.of("service_code", "sofa", "address_id", a.address().toString(),
                "visit_date", visit.toString(), "start_hour", 13, "counts", List.of(1, 0, 0, 1)));
        assertEquals(200, sofa.status(), sofa.toString());
        assertEquals(0, sofa.body().get("status").asInt());
        long est = sofa.body().get("estimate").asLong();
        assertTrue(est > 0 && est <= 178_000, "catalogue estimate: " + sofa);
        assertEquals("[1,0,0,1]", sofa.body().get("unit_counts").toString());
        Common.Res whole = call(app, "POST", "/v1/bookings", b.token(), Map.of("service_code", "whole_home", "address_id", b.address().toString(),
                "visit_date", visit.toString(), "start_hour", 8));
        assertEquals(200, whole.status(), whole.toString());
        assertTrue(whole.body().get("estimate").isNull());
        Common.Res mv = call(app, "POST", "/v1/bookings", b.token(), Map.of("service_code", "move_out", "address_id", b.address().toString(),
                "visit_date", visit.toString(), "start_hour", 8));
        assertEquals(400, mv.status(), mv.toString());
        assertEquals("answers_required", mv.code());
    }

    @Test
    void openRequestsPerCustomerAreCappedByTheOwnerSetting() {
        Bk.Customer c = Bk.customer(app, "010-7100-0003");
        LocalDate visit = weekdayIn(6);
        UUID[] ids = new UUID[3];
        for (int i = 0; i < 3; i++) ids[i] = requestId(app, c, visit);
        sendOk(app, desk, ids[0], 45_000, visit, 10);
        Common.Res r = request(app, c, visit);
        assertEquals(List.of(409, "too_many_open_requests"), List.of(r.status(), r.code()), "default cap 3");
        Bk.setting("max_open_quote_requests", "4");
        requestId(app, c, visit);
        assertEquals(200, call(app, "POST", "/v1/bookings/" + ids[1] + "/cancel", c.token(), Map.of()).status());
        requestId(app, c, visit);
        r = request(app, c, visit);
        assertEquals(List.of(409, "too_many_open_requests"), List.of(r.status(), r.code()));
    }

    @Test
    void paymentRequestSetsPriceSlotAndDeadlineAndTakesTheSeat() {
        Bk.Customer a = Bk.customer(app, "010-7100-0004");
        Bk.Customer b = Bk.customer(app, "010-7100-0005");
        LocalDate wish = weekdayIn(5);
        LocalDate visit = weekdayIn(8);
        capacity(7, 1);
        UUID first = requestId(app, a, wish);
        UUID second = requestId(app, b, wish);
        for (int[] h : new int[][] {{6, 0}, {21, 0}, {20, 1}}) {
            Common.Res r = send(app, desk, first, slotBody(50_000, visit, h[0]));
            assertEquals(h[1] == 1, r.status() == 200, "hour " + h[0] + ": " + r);
        }
        Common.Res r = send(app, desk, first, Map.of("final_price", 50_000, "visit_date", visit.toString()));
        assertEquals(List.of(400, "invalid_slot"), List.of(r.status(), r.code()), "date without an hour");
        r = send(app, desk, first, slotBody(50_000, Bk.todayKst(), 9));
        assertEquals(List.of(422, "date_out_of_range"), List.of(r.status(), r.code()), "not today");
        Instant before = Instant.now();
        JsonNode body = sendOk(app, desk, first, 50_000, visit, 7).body().get("body");
        assertEquals(List.of(50_000L, 50_000L, 0L), List.of(body.get("final_price").asLong(), body.get("deposit").asLong(), body.get("balance").asLong()));
        assertTrue(body.get("full").asBoolean());
        assertEquals(List.of(visit.toString(), 7), List.of(body.get("visit_date").asString(), body.get("start_hour").asInt()));
        JsonNode row = Bk.booking(app, a, first).body();
        assertEquals(List.of(visit.toString(), 7), List.of(row.get("visit_date").asString(), row.get("start_hour").asInt()));
        assertEquals(50_000, row.get("deposit").asLong(), "the whole price is due at once");
        Instant due = Instant.parse(row.get("pay_due_at").asString());
        // The JVM clock can trail the database's by a timer tick (Windows), so the upper bound allows a second.
        Instant after = Instant.now();
        assertTrue(!due.isBefore(before.plusSeconds(48 * 3600 - 5)) && !due.isAfter(after.plusSeconds(48 * 3600 + 1)),
                due + " not within 48 h of [" + before + ", " + after + "]");
        assertEquals(body.get("pay_due_at"), row.get("pay_due_at"));
        r = send(app, desk, second, slotBody(50_000, visit, 7));
        assertEquals(List.of(409, "slot_full"), List.of(r.status(), r.code()));
        sendOk(app, desk, second, 50_000, visit, 8);
        sendOk(app, desk, first, 55_000, visit, 7);
        Bk.setting("visit_hour_start", "9");
        Bk.setting("payment_request_hours", "24");
        r = send(app, desk, second, slotBody(50_000, visit, 8));
        assertEquals(List.of(400, "invalid_slot"), List.of(r.status(), r.code()));
        sendOk(app, desk, second, 50_000, visit, 9);
        Instant due2 = Instant.parse(Bk.booking(app, b, second).body().get("pay_due_at").asString());
        assertTrue(!due2.isAfter(Instant.now().plusSeconds(24 * 3600 + 5)), "24 hour window: " + due2);
        // GET /v1/config is cached 30 s in each server: a suite that switched consult-first off a moment ago may still show.
        Common.Res cfg = call(app, "GET", "/v1/config", null, null);
        for (long until = System.nanoTime() + 35_000_000_000L; !cfg.body().path("booking").path("consult_first").asBoolean() && System.nanoTime() < until;) {
            sleep(500);
            cfg = call(app, "GET", "/v1/config", null, null);
        }
        assertEquals(200, cfg.status());
        assertTrue(cfg.body().path("booking").path("consult_first").asBoolean(), cfg.toString());
        assertTrue(cfg.body().path("booking").path("payment_request_hours").isIntegralNumber(), cfg.toString());
    }

    @Test
    void aNewPriceVoidsTheOldCardAndGivesTheCouponBack() {
        Bk.Customer c = Bk.customer(app, "010-7100-0009");
        UUID id = requestId(app, c, weekdayIn(5));
        sendOk(app, desk, id, 50_000, weekdayIn(7), 9);
        UUID cp = Bk.coupon(c.user(), 5_000);
        Common.Res with = chooseCoupon(app, c, id, cp);
        assertEquals(200, with.status(), with.toString());
        assertEquals(List.of(45_000L, 5_000L), List.of(with.body().get("deposit").asLong(), with.body().get("discount").asLong()));
        sendOk(app, desk, id, 60_000, weekdayIn(8), 14);
        JsonNode row = Bk.booking(app, c, id).body();
        assertEquals(List.of(60_000L, 0L, true), List.of(row.get("deposit").asLong(), row.get("discount").asLong(), row.get("coupon_id").isNull()));
        assertNull(couponHolder(cp), "the coupon is back with the customer");
    }

    @Test
    void couponChoiceFollowsTheCouponRulesAndBindsOneRequest() {
        Bk.Customer c = Bk.customer(app, "010-7100-0010");
        Bk.Customer other = Bk.customer(app, "010-7100-0011");
        UUID a = requestId(app, c, weekdayIn(5));
        UUID b = requestId(app, c, weekdayIn(5));
        sendOk(app, desk, a, 45_000, weekdayIn(7), 9);
        sendOk(app, desk, b, 45_000, weekdayIn(7), 10);
        assertEquals(404, chooseCoupon(app, c, a, Bk.coupon(other.user(), 5_000)).status(), "another customer's coupon");
        UUID expired = (UUID) Common.one("INSERT INTO coupons (user_id, name, amount, expires_at) VALUES ($1, 'old', 5000, now() - interval '1 day') RETURNING id", c.user());
        assertEquals("coupon_expired", chooseCoupon(app, c, a, expired).code());
        UUID kitchen = (UUID) Common.one("INSERT INTO coupons (user_id, name, amount, service_code, expires_at) VALUES ($1, 'k', 5000, 'kitchen', now() + interval '1 day') RETURNING id", c.user());
        assertEquals("coupon_wrong_service", chooseCoupon(app, c, a, kitchen).code());
        UUID cp = Bk.coupon(c.user(), 5_000);
        CompletableFuture<Common.Res> fa = CompletableFuture.supplyAsync(() -> chooseCoupon(app, c, a, cp));
        CompletableFuture<Common.Res> fb = CompletableFuture.supplyAsync(() -> chooseCoupon(app, c, b, cp));
        Common.Res ra = fa.join();
        Common.Res rb = fb.join();
        assertEquals(1, (ra.status() == 200 ? 1 : 0) + (rb.status() == 200 ? 1 : 0), ra + " " + rb);
        Common.Res loser = ra.status() == 200 ? rb : ra;
        assertEquals(List.of(409, "coupon_used"), List.of(loser.status(), loser.code()));
        UUID holder = couponHolder(cp);
        assertEquals(200, chooseCoupon(app, c, holder, cp).status());
        Common.Res off = chooseCoupon(app, c, holder, null);
        assertEquals(200, off.status(), off.toString());
        assertEquals(List.of(45_000L, 0L), List.of(off.body().get("deposit").asLong(), off.body().get("discount").asLong()));
        assertNull(couponHolder(cp));
        assertEquals(404, chooseCoupon(app, other, a, null).status());
        // Not priced yet, and not the customer's: the coupon route refuses as Rust does.
        UUID unpriced = requestId(app, c, weekdayIn(5));
        Common.Res r = chooseCoupon(app, c, unpriced, null);
        assertEquals(List.of(409, "quote_not_sent"), List.of(r.status(), r.code()));
    }

    @Test
    void anExpiredRequestCannotTakeACouponOrBeResent() {
        Bk.Customer c = Bk.customer(app, "010-7100-0012");
        Bk.Customer rival = Bk.customer(app, "010-7100-0013");
        LocalDate visit = weekdayIn(7);
        capacity(11, 1);
        UUID id = requestId(app, c, weekdayIn(5));
        JsonNode msg = sendOk(app, desk, id, 45_000, visit, 11).body();
        UUID other = requestId(app, rival, weekdayIn(5));
        Common.Res r = send(app, desk, other, slotBody(45_000, visit, 11));
        assertEquals(List.of(409, "slot_full"), List.of(r.status(), r.code()));
        Common.exec("UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", id);
        // Past the deadline it cannot be paid, even before the pass runs.
        r = pay(c, Bk.booking(app, c, id).body(), msg);
        assertEquals(List.of(409, "payment_request_expired"), List.of(r.status(), r.code()), r.toString());
        assertTrue(Bk.payments(id).isEmpty(), "nothing charged");
        r = chooseCoupon(app, c, id, null);
        assertEquals(List.of(409, "payment_request_expired"), List.of(r.status(), r.code()));
        r = call(app, "POST", "/v1/admin/bookings/" + id + "/resend-quote", desk, null);
        assertEquals(List.of(409, "payment_request_expired"), List.of(r.status(), r.code()));
        sendOk(app, desk, other, 45_000, visit, 11);
    }

    @Test
    void resendCopiesTheLastCardByteForByte() {
        Bk.Customer c = Bk.customer(app, "010-7100-0014");
        UUID id = requestId(app, c, weekdayIn(5));
        Common.Res r = call(app, "POST", "/v1/admin/bookings/" + id + "/resend-quote", desk, null);
        assertEquals(List.of(409, "no_quote_sent"), List.of(r.status(), r.code()));
        JsonNode sent = sendOk(app, desk, id, 47_000, weekdayIn(7), 9).body();
        Common.Res again = call(app, "POST", "/v1/admin/bookings/" + id + "/resend-quote", desk, null);
        assertEquals(200, again.status(), again.toString());
        assertEquals(sent.get("body"), again.body().get("body"));
        assertTrue(!sent.get("id").equals(again.body().get("id")));
        assertEquals(2L, Common.count("SELECT count(*) FROM audit_log WHERE target = $1 AND action IN ('quote.send', 'quote.resend')", id.toString()));
    }

    @Test
    void twoPaymentRequestsRacingForTheLastSeatGetOneSeat() {
        Bk.Customer a = Bk.customer(app, "010-7100-0021");
        Bk.Customer b = Bk.customer(app, "010-7100-0022");
        LocalDate visit = weekdayIn(7);
        capacity(15, 1);
        UUID ra = requestId(app, a, weekdayIn(5));
        UUID rb = requestId(app, b, weekdayIn(5));
        CompletableFuture<Common.Res> fx = CompletableFuture.supplyAsync(() -> send(app, desk, ra, slotBody(45_000, visit, 15)));
        CompletableFuture<Common.Res> fy = CompletableFuture.supplyAsync(() -> send(app, desk, rb, slotBody(45_000, visit, 15)));
        Common.Res x = fx.join();
        Common.Res y = fy.join();
        assertTrue(List.of(x.status(), y.status()).containsAll(List.of(200, 409)), x + " " + y);
        assertEquals(1L, Common.count("SELECT count(*) FROM bookings WHERE visit_date = $1 AND start_hour = 15 AND final_price IS NOT NULL", visit));
        UUID winner = x.status() == 200 ? ra : rb;
        Common.exec("UPDATE bookings SET pay_due_at = now() - interval '1 second' WHERE id = $1", winner);
        sendOk(app, desk, winner == ra ? rb : ra, 45_000, visit, 15);
    }

    private static boolean available(Target app, LocalDate visit) {
        for (JsonNode s : call(app, "GET", "/v1/slots?date=" + visit, null, null).body()) {
            if (s.get("start_hour").asInt() == 9) return s.get("available").asBoolean();
        }
        throw new AssertionError("no 09 slot");
    }

    @Test
    void theSlotListCountsOnlyPaidBookingsAndPayableRequests() {
        Bk.Customer c = Bk.customer(app, "010-7100-0024");
        LocalDate visit = weekdayIn(7);
        capacity(9, 1);
        requestId(app, c, visit);
        assertTrue(available(app, visit));
        UUID id = requestId(app, c, weekdayIn(5));
        sendOk(app, desk, id, 45_000, visit, 9);
        assertTrue(!available(app, visit), "a payable request holds it");
        Common.exec("UPDATE bookings SET pay_due_at = now() - interval '1 second' WHERE id = $1", id);
        assertTrue(available(app, visit), "an expired one does not");
        Common.exec("UPDATE bookings SET pay_due_at = now() + interval '1 hour' WHERE id = $1", id);
        Bk.markPaid(id);
        assertTrue(!available(app, visit), "a paid booking holds it");
        assertEquals(200, call(app, "POST", "/v1/bookings/" + id + "/cancel", c.token(), Map.of()).status());
        assertTrue(available(app, visit), "a cancelled one does not");
        assertEquals(List.of(List.of("full", 45_000L, 45_000L, "refunded")), Bk.payments(id), "the dev card got its money back");
    }

    @Test
    void anyHourInTheVisitHoursIsValidAndSeatsFollowSlotCapacity() {
        Bk.Customer a = Bk.customer(app, "010-7100-0034");
        Bk.Customer b = Bk.customer(app, "010-7100-0035");
        LocalDate visit = weekdayIn(8);
        UUID first = requestId(app, a, weekdayIn(5));
        UUID second = requestId(app, b, weekdayIn(5));
        sendOk(app, desk, first, 45_000, visit, 16);
        sendOk(app, desk, second, 45_000, visit, 16);
        capacity(17, 1);
        sendOk(app, desk, first, 45_000, visit, 17);
        Common.Res r = send(app, desk, second, slotBody(45_000, visit, 17));
        assertEquals(List.of(409, "slot_full"), List.of(r.status(), r.code()));
    }

    @Test
    void cancellingAnUnpaidRequestReturnsTheCouponAndReschedulingIsClosed() {
        Bk.Customer c = Bk.customer(app, "010-7100-0020");
        UUID open = requestId(app, c, weekdayIn(5));
        sendOk(app, desk, open, 45_000, weekdayIn(7), 9);
        UUID cpOpen = Bk.coupon(c.user(), 5_000);
        assertEquals(200, chooseCoupon(app, c, open, cpOpen).status());
        Common.Res r = call(app, "POST", "/v1/bookings/" + open + "/cancel", c.token(), Map.of());
        assertEquals(200, r.status(), r.toString());
        assertNull(couponHolder(cpOpen));
        UUID cp = Bk.coupon(c.user(), 5_000);
        UUID id = Bk.paidBooking(app, desk, c, weekdayIn(10), cp);
        Common.Res preview = call(app, "GET", "/v1/bookings/" + id + "/cancel-preview", c.token(), null);
        assertEquals(200, preview.status());
        assertEquals(List.of(40_000L, 0L), List.of(preview.body().get("refund").asLong(), preview.body().get("fee").asLong()), preview.toString());
        assertTrue(!preview.body().get("reschedule_allowed").asBoolean(), "staff set the slot; the customer asks in the chat");
        r = call(app, "POST", "/v1/bookings/" + id + "/reschedule", c.token(), Map.of("visit_date", weekdayIn(12).toString(), "start_hour", 9));
        assertEquals(List.of(409, "reschedule_closed"), List.of(r.status(), r.code()));
        r = call(app, "POST", "/v1/bookings/" + id + "/cancel", c.token(), Map.of());
        assertEquals(200, r.status(), r.toString());
        assertEquals(List.of(List.of("full", 40_000L, 40_000L, "refunded")), Bk.payments(id));
        assertNull(couponHolder(cp), "a full refund returns the coupon");
        // Inside two days the customer cannot cancel in the app.
        UUID late = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        Common.exec("UPDATE bookings SET visit_date = $1 WHERE id = $2", Bk.todayKst().plusDays(1), late);
        assertEquals(409, call(app, "POST", "/v1/bookings/" + late + "/cancel", c.token(), Map.of()).status());
    }

    @Test
    void theWaitlistIsClosedWhileConsultFirstIsOn() {
        Bk.Customer c = Bk.customer(app, "010-7100-0036");
        LocalDate visit = weekdayIn(7);
        Common.Res r = call(app, "POST", "/v1/waitlist", c.token(), Map.of("service_code", "studio", "address_id", c.address().toString(),
                "visit_date", visit.toString(), "start_hour", 9, "visit_notes", Map.of()));
        assertEquals(List.of(400, "consultation_required"), List.of(r.status(), r.code()));
        // A seat freed at 9 is offered to a waiter for 9 only; while consult-first is on, to nobody.
        UUID atNine = waitAt(c.user(), visit, 9);
        UUID atTen = waitAt(c.user(), visit, 10);
        UUID id = Bk.paidBooking(app, desk, c, visit, null);
        assertEquals(200, call(app, "POST", "/v1/bookings/" + id + "/cancel", c.token(), Map.of()).status());
        assertEquals("waiting", entryStatus(atNine), "no offer while consult-first is on");
        assertEquals("waiting", entryStatus(atTen));
    }

    /** A waiting entry for studio at {@code visit}/{@code hour}, straight in the table (the waitlist route is closed while consult-first is on). */
    private static UUID waitAt(UUID user, LocalDate visit, int hour) {
        return (UUID) Common.one("""
                INSERT INTO waitlist_entries (id, user_id, service_code, visit_date, start_hour, end_hour, body)
                 VALUES (gen_random_uuid(), $1, 'studio', $2, $3, $3 + 1, '{}'::jsonb) RETURNING id""", user, visit, (short) hour);
    }

    private static String entryStatus(UUID id) { return Common.one("SELECT status FROM waitlist_entries WHERE id = $1", id); }

    @Test
    void aFreedSeatIsOfferedToTheWaiterForItsSlotWhenConsultFirstIsOff() {
        Bk.Customer c = Bk.customer(app, "010-7100-0037");
        LocalDate visit = weekdayIn(7);
        Common.Res r = call(app, "PUT", "/v1/admin/settings/business", Bk.admin(), Map.of("values", Map.of("consult_first", false)));
        assertEquals(200, r.status(), r.toString());
        UUID atNine = waitAt(c.user(), visit, 9);
        UUID atTen = waitAt(c.user(), visit, 10);
        Common.Res b = request(app, c, visit);
        assertEquals(200, b.status(), "direct booking: " + b);
        r = call(app, "POST", "/v1/bookings/" + b.str("id") + "/cancel", c.token(), Map.of());
        assertEquals(200, r.status(), r.toString());
        assertEquals("offered", entryStatus(atNine), "the waiter for the freed slot gets the offer");
        assertEquals("waiting", entryStatus(atTen), "another slot's waiter does not");
    }

    /** rust: paying_while_staff_re_send_charges_at_most_the_current_price. */
    @Test
    void payingWhileStaffReSendChargesAtMostTheCurrentPrice() {
        Bk.Customer c = Bk.customer(app, "010-7100-0023");
        UUID id = requestId(app, c, weekdayIn(5));
        JsonNode msg = sendOk(app, desk, id, 45_000, weekdayIn(7), 9).body();
        JsonNode row = Bk.booking(app, c, id).body();
        CompletableFuture<Common.Res> fp = CompletableFuture.supplyAsync(() -> pay(c, row, msg));
        CompletableFuture<Common.Res> fr = CompletableFuture.supplyAsync(() -> send(app, desk, id, slotBody(50_000, weekdayIn(7), 9)));
        Common.Res p = fp.join();
        Common.Res r = fr.join();
        JsonNode after = Bk.booking(app, c, id).body();
        List<List<Object>> pays = Bk.payments(id);
        if (p.status() == 200 && r.status() == 409) {
            assertEquals("not_open_quote", r.code());
            assertEquals(List.of(1L, 45_000L), List.of(after.get("status").asLong(), after.get("final_price").asLong()));
            assertEquals(List.of(List.of("full", 45_000L, 0L, "paid")), pays);
        } else if (p.status() == 409 && r.status() == 200) {
            assertTrue(List.of("price_changed", "booking_changed").contains(p.code()), p.toString());
            assertEquals(List.of(0L, 50_000L), List.of(after.get("status").asLong(), after.get("final_price").asLong()));
            assertTrue(pays.isEmpty(), pays.toString());
        } else {
            throw new AssertionError("both or neither went through: " + p + " " + r);
        }
    }

    /** rust: consult_flow.rs::pay: the deposit route with the card the customer saw. */
    private Common.Res pay(Bk.Customer c, JsonNode b, JsonNode msg) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("payment_method_id", c.card().toString());
        body.put("expected_deposit", b.get("deposit").isNull() ? null : b.get("deposit").asLong());
        body.put("expected_final_price", b.get("final_price").isNull() ? null : b.get("final_price").asLong());
        body.put("expected_quote_message_id", msg.get("id").asString());
        return call(app, "POST", "/v1/bookings/" + b.get("id").asString() + "/deposit", c.token(), body);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aNoShowJobGoesBackToStaffWhileConsultFirstIsOn() {
        Bk.Customer c = Bk.customer(app, "010-7100-0043");
        UUID id = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        String[] pro = Common.login(app, "010-7100-0044", "partner");
        Common.exec("UPDATE bookings SET status = 2, pro_id = $1 WHERE id = $2", UUID.fromString(pro[1]), id);
        UUID caseId = (UUID) Common.one("""
                INSERT INTO cases (booking_id, kind, source, reporter_role, summary, photos, sla_due_at)
                 VALUES ($1, 'no_show', 'no_show', 'system', 'partner has not checked in', '[]', now() + interval '24 hours') RETURNING id""", id);
        Common.Res r = call(app, "POST", "/v1/admin/cases/" + caseId + "/reassign", desk, Map.of());
        assertEquals(List.of(409, "reassign_by_hand"), List.of(r.status(), r.code()), r.toString());
        assertEquals(UUID.fromString(pro[1]), Common.one("SELECT pro_id FROM bookings WHERE id = $1", id), "the job stays with staff to move by hand");
    }

    /**
     * The minute job on the server under test (booking_lifecycle): an unpaid request past its deadline is cancelled
     * through the cancel path (coupon back, told, audited as the system), an unpriced request closes the day after its
     * wished date, a paid visit without a partner completes the day after, a backlog booking without a deadline stays,
     * and a price sent without a deadline gets one. Run against one server at a time: both servers' jobs share one lock.
     */
    @Test
    void theMinuteJobExpiresClosesAndCompletes() throws InterruptedException {
        Bk.Customer c = Bk.customer(app, "010-7100-0050");
        UUID expiring = requestId(app, c, weekdayIn(5));
        sendOk(app, desk, expiring, 45_000, weekdayIn(7), 11);
        UUID cp = Bk.coupon(c.user(), 5_000);
        assertEquals(200, chooseCoupon(app, c, expiring, cp).status());
        Common.exec("UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", expiring);
        UUID stale = requestId(app, c, weekdayIn(5));
        Common.exec("UPDATE bookings SET visit_date = $1 WHERE id = $2", Bk.todayKst().minusDays(1), stale);
        UUID done = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        Common.exec("UPDATE bookings SET visit_date = $1 WHERE id = $2", Bk.todayKst().minusDays(1), done);
        UUID backlog = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        Common.exec("UPDATE bookings SET pay_due_at = NULL, visit_date = $1 WHERE id = $2", Bk.todayKst().minusDays(90), backlog);
        Bk.Customer d = Bk.customer(app, "010-7100-0051");
        UUID undated = requestId(app, d, weekdayIn(5));
        sendOk(app, desk, undated, 45_000, weekdayIn(7), 10);
        Common.exec("UPDATE bookings SET pay_due_at = NULL WHERE id = $1", undated);
        long deadline = System.nanoTime() + 150_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (status(done) == 3 && status(expiring) == -1 && status(stale) == -1 && Common.one("SELECT pay_due_at FROM bookings WHERE id = $1", undated) != null) break;
            Thread.sleep(2_000);
        }
        assertEquals(-1, status(expiring), "expired through the cancel path");
        assertNull(couponHolder(cp), "the coupon is given back");
        assertEquals("pay_request_expired", Bk.systemCodes(expiring).getLast());
        assertEquals(48L, ((Number) Common.one("""
                SELECT (m.body->'params'->>'hours')::bigint FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
                 WHERE t.booking_id = $1 AND m.body->>'code' = 'pay_request_expired'""", expiring)).longValue());
        assertEquals(2L, Common.count("SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = 'booking.cancelled'", c.user()), "the expired and the closed request");
        assertEquals(1L, Common.count("SELECT count(*) FROM audit_log WHERE action = 'booking.cancel_intent' AND target = $1 AND actor_role = 'system'", expiring.toString()));
        assertEquals(-1, status(stale));
        assertEquals("request_expired", Bk.systemCodes(stale).getLast());
        assertEquals(3, status(done));
        assertEquals("job_completed", Bk.systemCodes(done).getLast());
        assertEquals(1L, Common.count("SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = 'booking.completed'", c.user()));
        assertEquals(1L, Common.count("SELECT count(*) FROM audit_log WHERE action = 'booking.status' AND target = $1 AND actor_role = 'system'", done.toString()));
        assertEquals(1, status(backlog), "the backlog stays with staff");
        assertEquals(0, status(undated), "a request with a fresh deadline stays open");
        assertTrue(Common.one("SELECT pay_due_at FROM bookings WHERE id = $1", undated) != null, "it got a deadline");
        Common.Res review = call(app, "POST", "/v1/bookings/" + done + "/review", c.token(), Map.of("rating", 5, "body", "좋아요"));
        assertEquals(200, review.status(), "the review opens: " + review);
    }

    /** Waits until the server's minute job has cancelled {@code sentinel} (an expired request), then a little longer so the rest of that pass ran. */
    private static void awaitPass(UUID sentinel) throws InterruptedException {
        long deadline = System.nanoTime() + 150_000_000_000L;
        while (System.nanoTime() < deadline && status(sentinel) != -1) Thread.sleep(2_000);
        assertEquals(-1, status(sentinel), "a lifecycle pass ran");
        Thread.sleep(5_000);
    }

    private UUID expiredSentinel(Bk.Customer c) {
        UUID id = requestId(app, c, weekdayIn(5));
        sendOk(app, desk, id, 45_000, weekdayIn(7), 12);
        Common.exec("UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", id);
        return id;
    }

    /**
     * a_request_re_sent_after_its_deadline_is_not_expired and a_paid_visit_completes_the_day_after_unless_cancelled_or_switched_off,
     * through the server's own minute job: a price re-sent after its deadline gets a fresh window and stays; a paid visit
     * does not complete while auto_complete_visits is off, on its visit day, when cancelled or when a partner has it.
     */
    @Test
    void reSentRequestsStayAndCompletionFollowsTheSwitchTheDayAndThePartner() throws InterruptedException {
        Bk.setting("max_open_quote_requests", "50");
        Bk.setting("auto_complete_visits", "false");
        Bk.Customer c = Bk.customer(app, "010-7100-0014");
        UUID resent = requestId(app, c, weekdayIn(5));
        sendOk(app, desk, resent, 45_000, weekdayIn(7), 9);
        Common.exec("UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", resent);
        sendOk(app, desk, resent, 47_000, weekdayIn(7), 9);
        UUID done = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        UUID cancelled = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        UUID partner = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        UUID today = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        assertEquals(200, call(app, "POST", "/v1/bookings/" + cancelled + "/cancel", c.token(), Map.of()).status());
        for (UUID id : List.of(done, cancelled, partner)) Common.exec("UPDATE bookings SET visit_date = $1 WHERE id = $2", Bk.todayKst().minusDays(1), id);
        Common.exec("UPDATE bookings SET visit_date = $1 WHERE id = $2", Bk.todayKst(), today);
        UUID pro = (UUID) Common.one("INSERT INTO pros (name, phone, team_name) VALUES ('p', '01099990001', 't') RETURNING id");
        Common.exec("UPDATE bookings SET pro_id = $2, status = 2 WHERE id = $1", partner, pro);
        awaitPass(expiredSentinel(c));
        assertEquals(0, status(resent), "a fresh window: not expired");
        assertEquals(47_000L, ((Number) Common.one("SELECT final_price FROM bookings WHERE id = $1", resent)).longValue());
        assertEquals(1, status(done), "switched off");
        Bk.setting("auto_complete_visits", "true");
        awaitPass(expiredSentinel(c));
        assertEquals(3, status(done));
        assertTrue(Common.one("SELECT completed_at FROM bookings WHERE id = $1", done) != null);
        assertEquals(-1, status(cancelled), "a cancelled visit stays cancelled");
        assertEquals(2, status(partner), "a partner's job completes through the partner app");
        assertEquals(1, status(today), "not on the visit day");
        assertEquals(0, status(resent));
        assertEquals(1L, Common.count("SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = 'booking.completed'", c.user()));
    }

    /**
     * rust: a_pre_v1_request_with_a_past_visit_is_not_cancelled_by_the_pass, through the server's own minute job: a
     * pre_v1 priced request whose visit is past keeps its own deadline, an unpriced one is not closed; once the deadline
     * passes the priced one is expired as before.
     */
    @Test
    void aPreV1RequestWithAPastVisitIsNotCancelledByThePass() throws InterruptedException {
        Bk.setting("max_open_quote_requests", "50");
        Bk.Customer c = Bk.customer(app, "010-7100-0040");
        UUID priced = requestId(app, c, weekdayIn(5));
        sendOk(app, desk, priced, 45_000, weekdayIn(7), 9);
        UUID unpriced = requestId(app, c, weekdayIn(5));
        for (UUID id : List.of(priced, unpriced)) {
            Common.exec("UPDATE bookings SET pre_v1 = TRUE, visit_date = (now() AT TIME ZONE 'Asia/Seoul')::date - 1, start_hour = 9 WHERE id = $1", id);
        }
        Common.exec("UPDATE bookings SET pay_due_at = now() + interval '48 hours' WHERE id = $1", priced);
        awaitPass(expiredSentinel(c));
        assertEquals(0, status(priced), "the deadline has not passed");
        assertEquals(0, status(unpriced), "pre-V1 requests are not closed");
        Common.exec("UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", priced);
        awaitPass(priced);
        assertEquals(0, status(unpriced));
    }

    /** rust: a_deposit_only_visit_is_not_completed_by_itself, through the server's own minute job. */
    @Test
    void aDepositOnlyVisitIsNotCompletedByItself() throws InterruptedException {
        Bk.setting("max_open_quote_requests", "50");
        Bk.Customer c = Bk.customer(app, "010-7100-0034");
        UUID full = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        UUID depositOnly = Bk.paidBooking(app, desk, c, weekdayIn(7), null);
        // A quote request that paid only its 10% deposit inside its window, visit now past, balance unpaid.
        Common.exec("UPDATE bookings SET visit_date = $2, final_price = 45000, discount = 0, paid_amount = 4500, balance_paid = FALSE WHERE id = $1",
                depositOnly, Bk.todayKst().minusDays(1));
        Common.exec("UPDATE bookings SET visit_date = $2 WHERE id = $1", full, Bk.todayKst().minusDays(1));
        awaitPass(expiredSentinel(c));
        assertEquals(3, status(full), "only the paid-in-full visit");
        assertEquals(1, status(depositOnly), "the unpaid balance stays with staff");
        assertTrue(!Bk.systemCodes(depositOnly).contains("job_completed"));
    }

    private static int status(UUID id) { return ((Number) Common.one("SELECT status FROM bookings WHERE id = $1", id)).intValue(); }
}
