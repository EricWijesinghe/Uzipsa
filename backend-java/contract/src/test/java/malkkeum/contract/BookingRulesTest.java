package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * tests/cancel_policy.rs, tests/counts_booking.rs, tests/address.rs (staff and the per-user search budget) and the
 * booking parts of tests/privacy.rs (account deletion and finished or open bookings), ported. These Rust tests run with
 * consult-first off (common::app), so each test here writes reg.consult_first = false as the console would.
 */
class BookingRulesTest {
    final Target app = Target.underTest();
    static final String SEARCH = "/v1/address/search?q=%ED%85%8C%ED%97%A4%EB%9E%80%EB%A1%9C";

    @BeforeEach
    void fresh() {
        assumeTrue(Bk.enabled(), "CONTRACT_DATABASE_URL, CONTRACT_JWT_SECRET and CONTRACT_DATA_KEY not set");
        Bk.reset();
        Bk.setting("consult_first", "false");
    }

    private Map<String, Object> booking(Bk.Customer c, String service, int days) {
        Map<String, Object> b = new HashMap<>(Map.of("service_code", service, "address_id", c.address().toString(),
                "visit_date", Bk.todayKst().plusDays(days).toString(), "start_hour", 9, "visit_notes", Map.of(), "payment_method_id", c.card().toString()));
        return b;
    }

    /** A paid studio clean exactly {@code days} KST days ahead (book_kst_days / common::book). */
    private Common.Res book(Bk.Customer c, int days) {
        Common.Res r = call(app, "POST", "/v1/bookings", c.token(), booking(c, "studio", days));
        assertEquals(200, r.status(), "booking: " + r);
        return r;
    }

    private static UUID id(Common.Res r) { return UUID.fromString(r.str("id")); }

    private static void setPolicy(String json) {
        Common.exec("INSERT INTO settings (key, value) VALUES ('cancel_policy', $1::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value", json);
    }

    private static final String FEE_AFTER_TWO_DAYS =
            "{\"tiers\": [{\"min_days\": 3, \"percent\": 0}, {\"min_days\": -100, \"percent\": 50}], \"min_fee\": 0, \"reschedule_min_days\": 2}";

    private static long[] refundedTotal(UUID booking) {
        List<Object> r = Common.rows("SELECT COALESCE(SUM(amount), 0)::bigint, COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1", booking).getFirst();
        return new long[] {((Number) r.get(0)).longValue(), ((Number) r.get(1)).longValue()};
    }

    // ---- tests/cancel_policy.rs

    @Test
    void defaultPolicyClosesSelfServeCancelInsideTwoDays() {
        Bk.Customer c = Bk.customer(app, "010-6000-0001");
        UUID id = id(book(c, 1));
        Common.Res preview = call(app, "GET", "/v1/bookings/" + id + "/cancel-preview", c.token(), null);
        assertEquals(200, preview.status(), preview.toString());
        assertFalse(preview.body().get("can_cancel").asBoolean());
        assertFalse(preview.body().get("reschedule_allowed").asBoolean());
        Common.Res r = call(app, "POST", "/v1/bookings/" + id + "/cancel", c.token(), Map.of());
        assertEquals(List.of(409, "cancellation_window_closed"), List.of(r.status(), r.code()), r.toString());
    }

    @Test
    void farBookingCancelsFreeWithFullRefundAndNoFeeAck() {
        Bk.Customer c = Bk.customer(app, "010-6000-0002");
        setPolicy(FEE_AFTER_TWO_DAYS);
        Common.Res b = book(c, 10);
        UUID id = id(b);
        Common.Res preview = call(app, "GET", "/v1/bookings/" + id + "/cancel-preview", c.token(), null);
        assertEquals(List.of(0L, b.body().get("paid_amount").asLong()), List.of(preview.body().get("fee").asLong(), preview.body().get("refund").asLong()), preview.toString());
        Common.Res r = call(app, "POST", "/v1/bookings/" + id + "/cancel", c.token(), Map.of());
        assertEquals(200, r.status(), r.toString());
        long[] t = refundedTotal(id);
        assertTrue(t[0] > 0 && t[1] == t[0], "full refund: paid=" + t[0] + " refunded=" + t[1]);
    }

    @Test
    void feeMustBeAcceptedAndRefundIsPaidMinusFee() {
        Bk.Customer c = Bk.customer(app, "010-6000-0003");
        setPolicy(FEE_AFTER_TWO_DAYS);
        UUID id = id(book(c, 1));
        long paid = refundedTotal(id)[0];
        long fee = paid / 2;
        Common.Res preview = call(app, "GET", "/v1/bookings/" + id + "/cancel-preview", c.token(), null);
        assertEquals(fee, preview.body().get("fee").asLong(), preview.toString());
        assertEquals(50, preview.body().get("percent").asLong(), preview.toString());
        Common.Res r = call(app, "POST", "/v1/bookings/" + id + "/cancel", c.token(), Map.of());
        assertEquals(List.of(409, "fee_changed"), List.of(r.status(), r.code()), r.toString());
        assertEquals(0L, refundedTotal(id)[1]);
        r = call(app, "POST", "/v1/bookings/" + id + "/cancel", c.token(), Map.of("accepted_fee", fee));
        assertEquals(200, r.status(), r.toString());
        long[] t = refundedTotal(id);
        assertEquals(t[0] - fee, t[1], "refund is what remains after the fee");
    }

    @Test
    void householdIsCopiedFromAddressAndEditablePerBooking() {
        Bk.Customer c = Bk.customer(app, "010-6000-0004");
        Map<String, Object> address = Map.of("kind", "home", "label", "집", "road_address", "서울특별시 강남구 테헤란로 1", "detail", "", "district_code", "11680",
                "size_pyeong", 8, "household", Map.of("pets", List.of(Map.of("kind", "cat", "count", 2)), "allergies", "향수", "floor", 12, "elevator", true));
        Common.Res saved = call(app, "PUT", "/v1/me/addresses/" + c.address(), c.token(), address);
        assertEquals(200, saved.status(), saved.toString());
        assertEquals(2, saved.body().path("household").path("pets").path(0).path("count").asInt());
        Common.Res b = book(c, 10);
        assertEquals("향수", b.body().path("household").path("allergies").asString(), b.toString());
        UUID id = id(b);
        Common.Res bad = call(app, "PUT", "/v1/bookings/" + id + "/household", c.token(), Map.of("pets", List.of(Map.of("kind", "lizard", "count", 1))));
        assertEquals(400, bad.status(), bad.toString());
        Common.Res edited = call(app, "PUT", "/v1/bookings/" + id + "/household", c.token(), Map.of("parking", "지하 주차장", "pets", List.of()));
        assertEquals(200, edited.status(), edited.toString());
        assertEquals("지하 주차장", edited.body().path("household").path("parking").asString());
        assertEquals("[]", edited.body().path("household").path("pets").toString());
    }

    @Test
    void publicPolicyReportsDefaultUntilOwnerSaves() {
        Common.Res p = call(app, "GET", "/v1/policy/cancellation", null, null);
        assertEquals(200, p.status());
        assertTrue(p.body().get("is_default").asBoolean());
        assertEquals(2, p.body().path("policy").path("tiers").path(0).path("min_days").asInt());
        setPolicy(FEE_AFTER_TWO_DAYS);
        assertFalse(call(app, "GET", "/v1/policy/cancellation", null, null).body().get("is_default").asBoolean());
    }

    @Test
    void cancelReasonIsAuditedAndUnknownReasonsAreRefused() {
        Bk.Customer c = Bk.customer(app, "010-6000-0010");
        setPolicy(FEE_AFTER_TWO_DAYS);
        UUID id = id(book(c, 10));
        Common.Res r = call(app, "POST", "/v1/bookings/" + id + "/cancel", c.token(), Map.of("reason", "not-a-reason"));
        assertEquals(400, r.status(), r.toString());
        r = call(app, "POST", "/v1/bookings/" + id + "/cancel", c.token(), Map.of("reason", "price"));
        assertEquals(200, r.status(), r.toString());
        String stored = (String) Common.one("SELECT data->>'reason' FROM audit_log WHERE action = 'booking.cancel' AND target = $1", id.toString());
        assertEquals("price", stored);
    }

    // ---- tests/counts_booking.rs (counts_services_are_not_offered_as_subscriptions belongs to the subscriptions routes)

    private Common.Res bookCounts(Bk.Customer c, String service, List<Integer> counts) {
        Map<String, Object> b = booking(c, service, 10);
        b.put("counts", counts);
        return call(app, "POST", "/v1/bookings", c.token(), b);
    }

    @Test
    void airconCountsBookPriceAndReadBackUnitCounts() {
        Bk.Customer c = Bk.customer(app, "010-5100-0001");
        Common.Res b = bookCounts(c, "aircon", List.of(1, 2, 0, 0));
        assertEquals(200, b.status(), b.toString());
        assertEquals("[1,2,0,0]", b.body().get("unit_counts").toString());
        assertEquals(List.of(285_300L, 330L), List.of(b.body().get("paid_amount").asLong(), b.body().get("minutes").asLong()), b.toString());
        Common.Res read = call(app, "GET", "/v1/bookings/" + b.str("id"), c.token(), null);
        assertEquals(200, read.status());
        assertEquals("[1,2,0,0]", read.body().get("unit_counts").toString());
    }

    @Test
    void disinfectionMultiSelectTakesTenPercentOff() {
        Bk.Customer c = Bk.customer(app, "010-5100-0002");
        Common.Res b = bookCounts(c, "disinfection", List.of(1, 0, 0, 1));
        assertEquals(200, b.status(), b.toString());
        assertEquals(List.of(342_000L, 330L), List.of(b.body().get("paid_amount").asLong(), b.body().get("minutes").asLong()), b.toString());
    }

    @Test
    void disinfectionRefusesAKindTwiceAndCountsMustHaveTheRightLength() {
        Bk.Customer c = Bk.customer(app, "010-5100-0003");
        Common.Res twice = bookCounts(c, "disinfection", List.of(2, 0, 0, 0));
        assertTrue(twice.status() >= 400 && twice.status() < 500, twice.toString());
        Common.Res shortCounts = bookCounts(c, "window", List.of(1));
        assertTrue(shortCounts.status() >= 400 && shortCounts.status() < 500, shortCounts.toString());
    }

    @Test
    void legacyMattressUnitIndexBooksOneMattress() {
        Bk.Customer c = Bk.customer(app, "010-5100-0005");
        Map<String, Object> body = booking(c, "mattress", 10);
        body.put("unit_index", 0);
        Common.Res b = call(app, "POST", "/v1/bookings", c.token(), body);
        assertEquals(200, b.status(), b.toString());
        assertEquals(List.of("[1]", 59_000L), List.of(b.body().get("unit_counts").toString(), b.body().get("paid_amount").asLong()), b.toString());
    }

    // ---- tests/address.rs

    @Test
    void staffTokensCannotSearchAndEachUserGetsThirtySearchesAMinute() {
        Object[] admin = Common.staffToken("staff_admin");
        assertEquals(403, call(app, "GET", SEARCH, (String) admin[0], null).status());
        assertEquals(401, call(app, "GET", SEARCH, null, null).status());
        String token = Common.login(app, "010-5300-0003", "customer")[0];
        for (int i = 0; i < 30; i++) assertEquals(503, call(app, "GET", SEARCH, token, null).status(), "search " + (i + 1));
        Common.Res r = call(app, "GET", SEARCH, token, null);
        assertEquals(429, r.status(), "31st search in the window: " + r);
        String other = Common.login(app, "010-5300-0004", "customer")[0];
        assertEquals(503, call(app, "GET", SEARCH, other, null).status(), "the bucket is per user");
        String partner = Common.login(app, "010-5300-0002", "partner")[0];
        assertEquals(503, call(app, "GET", SEARCH, partner, null).status(), "partners pass auth too");
    }

    // ---- tests/privacy.rs (bookings)

    @Test
    void deletionPseudonymisesFinishedBookingsAndKeepsAmounts() {
        Bk.Customer c = Bk.customer(app, "010-8100-0011");
        UUID done = id(book(c, 10));
        Common.exec("""
                UPDATE bookings SET status = 3, address = address || '{"kind": "apartment"}'::jsonb,
                       answers = '{"size_pyeong": 24, "note": "door code 1234"}'::jsonb,
                       visit_notes = '{"parking": "B2 visitor spot"}'::jsonb, household = '{"pets": [{"kind": "cat", "count": 2}]}'::jsonb,
                       team_memo = '비밀번호 1234, 강아지 있음'
                 WHERE id = $1""", done);
        String cols = "SELECT (to_jsonb(b) - 'address' - 'answers' - 'visit_notes' - 'household' - 'team_memo')::text FROM bookings b WHERE id = $1";
        String before = Common.one(cols, done);
        Common.Res r = call(app, "DELETE", "/v1/me", c.token(), null);
        assertEquals(200, r.status(), r.toString());
        JsonNode address = Common.JSON.readTree((String) Common.one("SELECT address::text FROM bookings WHERE id = $1", done));
        assertTrue(address.get("road_address") == null && address.get("detail") == null, "street address removed: " + address);
        assertNotNull(address.get("district_code"), "district kept: " + address);
        assertEquals("apartment", address.get("kind").asString(), "dwelling kind kept");
        assertEquals("{}", Common.one("SELECT answers::text FROM bookings WHERE id = $1", done), "answers emptied, not NULL");
        assertEquals("{}", Common.one("SELECT visit_notes::text FROM bookings WHERE id = $1", done));
        assertEquals("{}", Common.one("SELECT household::text FROM bookings WHERE id = $1", done));
        assertEquals("", Common.one("SELECT team_memo FROM bookings WHERE id = $1", done), "the partner's note about the home is cleared");
        assertEquals(Common.JSON.readTree(before), Common.JSON.readTree((String) Common.one(cols, done)), "amounts, dates, service and status unchanged");
    }

    @Test
    void openBookingKeepsItsAddressUntilFinished() {
        Bk.Customer c = Bk.customer(app, "010-8100-0012");
        UUID open = id(book(c, 10));
        Common.Res r = call(app, "DELETE", "/v1/me", c.token(), null);
        assertEquals(200, r.status(), r.toString());
        assertNotNull(Common.one("SELECT address->>'road_address' FROM bookings WHERE id = $1", open), "open booking keeps its address for the visit");
    }

    @Test
    void accountDeletionPseudonymisesOnlyThatCustomersBookings() {
        Bk.Customer earlier = Bk.customer(app, "010-8100-0015");
        UUID earlierDone = id(book(earlier, 10));
        Common.exec("UPDATE bookings SET status = 3 WHERE id = $1", earlierDone);
        assertEquals(200, call(app, "DELETE", "/v1/me", earlier.token(), null).status());
        Common.exec("UPDATE bookings SET visit_notes = '{\"parking\": \"P1\"}'::jsonb WHERE id = $1", earlierDone);
        Bk.Customer later = Bk.customer(app, "010-8100-0016");
        UUID laterDone = id(book(later, 10));
        Common.exec("UPDATE bookings SET status = 3, visit_notes = '{\"parking\": \"P2\"}'::jsonb WHERE id = $1", laterDone);
        assertEquals(200, call(app, "DELETE", "/v1/me", later.token(), null).status());
        assertEquals(Common.JSON.readTree("{\"parking\": \"P1\"}"), Common.JSON.readTree((String) Common.one("SELECT visit_notes::text FROM bookings WHERE id = $1", earlierDone)),
                "another customer's rows are not swept by this deletion");
        assertEquals("{}", Common.one("SELECT visit_notes::text FROM bookings WHERE id = $1", laterDone));
    }
}
