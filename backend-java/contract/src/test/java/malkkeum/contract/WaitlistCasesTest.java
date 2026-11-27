package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * With consult-first switched off (reg.consult_first = false): fixed services are paid at booking on the dev card;
 * tests/waitlist_tips.rs (the waitlist part), tests/safety.rs (cases), tests/cancel_policy.rs (household, reasons) and
 * the booking routes of routes/bookings.rs (list paging, detail, notes and the entry code, review guards, reschedule).
 */
class WaitlistCasesTest {
    final Target app = Target.underTest();
    static final String PHOTO_FILE = "0123456789abcdef0123456789abcdef.jpg";

    @BeforeEach
    void fresh() {
        assumeTrue(Bk.enabled(), "CONTRACT_DATABASE_URL, CONTRACT_JWT_SECRET and CONTRACT_DATA_KEY not set");
        Bk.reset();
        Bk.setting("consult_first", "false");
    }

    static Map<String, Object> studio(Bk.Customer c, LocalDate visit) {
        return new HashMap<>(Map.of("service_code", "studio", "address_id", c.address().toString(), "visit_date", visit.toString(), "start_hour", 9,
                "visit_notes", Map.of(), "payment_method_id", c.card().toString()));
    }

    /** A paid studio booking {@code days} out at 9 (book() in tests/common). */
    UUID book(Bk.Customer c, int days) {
        Common.Res r = call(app, "POST", "/v1/bookings", c.token(), studio(c, Bk.todayKst().plusDays(days)));
        assertEquals(200, r.status(), "book: " + r);
        assertEquals(1, r.body().get("status").asInt(), "paid at booking: " + r);
        return UUID.fromString(r.str("id"));
    }

    @Test
    void joinIsRefusedWhileTheSlotHasRoomAndACancelledSeatIsOfferedThenAccepted() {
        Bk.capacity(9, 1);
        Bk.Customer first = Bk.customer(app, "010-5400-0002");
        Bk.Customer second = Bk.customer(app, "010-5400-0003");
        LocalDate visit = Bk.todayKst().plusDays(20);
        Common.Res r = call(app, "POST", "/v1/waitlist", second.token(), studio(second, visit));
        assertEquals(List.of(409, "slot_available"), List.of(r.status(), r.code()), "an open seat is booked directly, not queued");
        UUID firstBooking = book(first, 20);
        assertEquals(List.of(List.of("full", 45_000L, 0L, "paid")), Bk.payments(firstBooking));
        Common.Res joined = call(app, "POST", "/v1/waitlist", second.token(), studio(second, visit));
        assertEquals(200, joined.status(), "full slot takes a waitlist entry: " + joined);
        assertEquals("waiting", joined.str("status"));
        r = call(app, "POST", "/v1/waitlist", second.token(), studio(second, visit));
        assertEquals(List.of(409, "already_waiting"), List.of(r.status(), r.code()));
        Common.Res cancelled = call(app, "POST", "/v1/bookings/" + firstBooking + "/cancel", first.token(), null);
        assertEquals(200, cancelled.status(), "cancel frees the seat: " + cancelled);
        assertEquals(List.of(List.of("full", 45_000L, 45_000L, "refunded")), Bk.payments(firstBooking));
        JsonNode mine = call(app, "GET", "/v1/waitlist", second.token(), null).body();
        assertEquals("offered", mine.path(0).path("status").asString(), mine.toString());
        assertTrue(mine.path(0).path("offer_expires_at").isString());
        assertEquals(1L, Common.count("SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = 'waitlist.offer'", second.user()));
        Common.Res accepted = call(app, "POST", "/v1/waitlist/" + joined.str("id") + "/accept", second.token(), Map.of("payment_method_id", second.card().toString()));
        assertEquals(200, accepted.status(), "accept creates the booking: " + accepted);
        assertTrue(accepted.body().get("booking_id").isString());
        r = call(app, "POST", "/v1/waitlist/" + joined.str("id") + "/accept", second.token(), Map.of());
        assertEquals(List.of(409, "offer_not_open"), List.of(r.status(), r.code()));
        assertEquals(404, call(app, "DELETE", "/v1/waitlist/" + joined.str("id"), second.token(), null).status());
    }

    @Test
    void casesFileByRoleWithPhotoOwnershipAndAGuardedWorkflow() {
        Bk.Customer c = Bk.customer(app, "010-5400-0004");
        String[] pro = Common.login(app, "010-5400-0105", "partner");
        String[] other = Common.login(app, "010-5400-0106", "partner");
        UUID id = book(c, 10);
        Map<String, Object> damage = Map.of("kind", "damage", "summary", "벽에 흠집", "photos", List.of());
        Common.Res b = call(app, "POST", "/v1/bookings/" + id + "/cases", c.token(), damage);
        assertEquals(List.of(409, "booking_closed"), List.of(b.status(), b.code()), "not yet assigned");
        Common.exec("UPDATE bookings SET status = 2, pro_id = $1 WHERE id = $2", UUID.fromString(pro[1]), id);
        assertEquals(400, call(app, "POST", "/v1/bookings/" + id + "/cases", c.token(), Map.of("kind", "rude", "summary", "x")).status(), "unknown kind");
        String photo = "/files/" + PHOTO_FILE; // relative: own_upload takes it whatever PUBLIC_BASE_URL is
        assertEquals(400, call(app, "POST", "/v1/bookings/" + id + "/cases", c.token(), Map.of("kind", "damage", "summary", "x", "photos", List.of(photo))).status(),
                "a photo the customer did not upload");
        assertEquals(404, call(app, "POST", "/v1/jobs/" + id + "/cases", pro[0], Map.of("kind", "damage", "summary", "x")).status());
        assertEquals(400, call(app, "POST", "/v1/partner/jobs/" + id + "/cases", pro[0], Map.of("kind", "no_show", "summary", "x")).status());
        assertEquals(404, call(app, "POST", "/v1/partner/jobs/" + id + "/cases", other[0], Map.of("kind", "damage", "summary", "x")).status());
        b = call(app, "POST", "/v1/bookings/" + id + "/cases", c.token(), damage);
        assertEquals(200, b.status(), b.toString());
        String caseId = b.str("id");
        Common.exec("INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ('test', $1, $2, 1)", UUID.fromString(pro[1]), PHOTO_FILE);
        assertEquals(200, call(app, "POST", "/v1/partner/jobs/" + id + "/cases", pro[0], Map.of("kind", "safety", "summary", "문 잠김", "photos", List.of(photo))).status());
        String consultant = Bk.desk();
        Common.Res list = call(app, "GET", "/v1/admin/cases?status=open", consultant, null);
        assertEquals(200, list.status());
        assertEquals(2, list.body().size(), list.toString());
        assertTrue(!list.body().get(0).get("overdue").asBoolean());
        assertEquals(409, call(app, "PUT", "/v1/admin/cases/" + caseId, consultant, Map.of("status", "resolved")).status(), "open cannot jump to resolved");
        b = call(app, "PUT", "/v1/admin/cases/" + caseId, consultant, Map.of("status", "investigating", "note", "기사 확인 중"));
        assertEquals(200, b.status(), b.toString());
        assertEquals("investigating", b.body().path("case").path("status").asString());
        assertEquals("기사 확인 중", b.body().path("notes").path(0).path("body").asString());
        assertEquals(id.toString(), b.body().path("booking").path("id").asString());
        assertEquals(200, call(app, "PUT", "/v1/admin/cases/" + caseId, consultant, Map.of("status", "resolved")).status());
        assertEquals(409, call(app, "PUT", "/v1/admin/cases/" + caseId, consultant, Map.of("status", "investigating")).status(), "resolved is final");
        assertEquals(403, call(app, "PUT", "/v1/admin/cases/" + caseId, consultant, Map.of("refund_amount", 1000)).status(), "consultants cannot refund");
        assertEquals(2L, Common.count("SELECT count(*) FROM audit_log WHERE action = 'case.open'"));
        // An admin refunds once against the paid booking; a second refund is refused.
        String admin = Bk.admin();
        Common.Res refund = call(app, "PUT", "/v1/admin/cases/" + caseId, admin, Map.of("refund_amount", 10_000));
        assertEquals(200, refund.status(), refund.toString());
        assertEquals(10_000, refund.body().path("case").path("outcome").path("refund").path("refunded").asLong());
        assertEquals(List.of(List.of("full", 45_000L, 10_000L, "partially_refunded")), Bk.payments(id));
        Common.Res again = call(app, "PUT", "/v1/admin/cases/" + caseId, admin, Map.of("refund_amount", 10_000));
        assertEquals(List.of(409, "refund_already_claimed"), List.of(again.status(), again.code()));
        Common.Res hold = call(app, "PUT", "/v1/admin/cases/" + caseId, admin, Map.of("hold_settlement", true));
        assertEquals(List.of(409, "settlement_state"), List.of(hold.status(), hold.code()), "no settlement yet");
        // Reassign with consult-first off finds no matching partner.
        Common.Res re = call(app, "POST", "/v1/admin/cases/" + caseId + "/reassign", admin, Map.of("coupon_amount", 200_000));
        assertEquals(List.of(400, "invalid_coupon"), List.of(re.status(), re.code()));
        re = call(app, "POST", "/v1/admin/cases/" + caseId + "/reassign", consultant, Map.of("coupon_amount", 1000));
        assertEquals(403, re.status());
        re = call(app, "POST", "/v1/admin/cases/" + caseId + "/reassign", admin, Map.of());
        assertEquals(409, re.status(), re.toString());
    }

    @Test
    void bookingRoutesCoverListDetailNotesHouseholdAndReview() {
        Bk.Customer c = Bk.customer(app, "010-5400-0010");
        Bk.Customer stranger = Bk.customer(app, "010-5400-0011");
        UUID a = book(c, 10);
        UUID b = book(c, 12);
        UUID d = book(c, 14);
        Target.Response page = app.get("/v1/bookings?limit=2", "authorization", "Bearer " + c.token());
        assertEquals(200, page.status());
        List<?> rows = (List<?>) page.json();
        assertEquals(2, rows.size());
        assertEquals(d.toString(), ((Map<?, ?>) rows.get(0)).get("id"), "newest visit date first");
        Target.Response next = app.get("/v1/bookings?limit=2&cursor=" + page.header("x-next-cursor"), "authorization", "Bearer " + c.token());
        assertEquals(a.toString(), ((Map<?, ?>) ((List<?>) next.json()).get(0)).get("id"));
        Common.Res detail = call(app, "GET", "/v1/bookings/" + a, c.token(), null);
        assertEquals(200, detail.status());
        assertEquals(3, detail.body().get("emergency").size());
        assertEquals(404, call(app, "GET", "/v1/bookings/" + a, stranger.token(), null).status(), "someone else's booking is not found");
        Common.Res notes = call(app, "PUT", "/v1/bookings/" + a + "/notes", c.token(), Map.of("entry", " 1234# ", "parking", "B1"));
        assertEquals(200, notes.status(), notes.toString());
        assertTrue(notes.body().get("entry_code_set").asBoolean());
        assertEquals("{\"other\":null,\"parking\":\"B1\"}", notes.body().get("visit_notes").toString(), "the code never sits in the notes");
        assertEquals(List.of(400, "note_too_long"), List.of(call(app, "PUT", "/v1/bookings/" + a + "/notes", c.token(), Map.of("other", "x".repeat(301))).status(),
                call(app, "PUT", "/v1/bookings/" + a + "/notes", c.token(), Map.of("other", "x".repeat(301))).code()));
        Common.Res hh = call(app, "PUT", "/v1/bookings/" + a + "/household", c.token(), Map.of("allergies", " 고양이 ", "floor", 3));
        assertEquals(200, hh.status(), hh.toString());
        assertEquals("고양이", hh.body().path("household").path("allergies").asString());
        Common.Res badHh = call(app, "PUT", "/v1/bookings/" + a + "/household", c.token(), Map.of("floor", 999));
        assertEquals(List.of(400, "invalid_household"), List.of(badHh.status(), badHh.code()));
        Common.Res review = call(app, "POST", "/v1/bookings/" + a + "/review", c.token(), Map.of("rating", 5, "body", "좋아요"));
        assertEquals(List.of(409, "not_completed"), List.of(review.status(), review.code()));
        Common.exec("UPDATE bookings SET status = 3, completed_at = now() WHERE id = $1", b);
        assertEquals(400, call(app, "POST", "/v1/bookings/" + b + "/review", c.token(), Map.of("rating", 6, "body", "x")).status());
        assertEquals(200, call(app, "POST", "/v1/bookings/" + b + "/review", c.token(), Map.of("rating", 5, "body", " 좋아요 ")).status());
        review = call(app, "POST", "/v1/bookings/" + b + "/review", c.token(), Map.of("rating", 4, "body", "다시"));
        assertEquals(List.of(409, "already_reviewed"), List.of(review.status(), review.code()));
        assertEquals("좋아요", Common.one("SELECT body FROM reviews WHERE booking_id = $1", b));
        assertTrue(call(app, "GET", "/v1/bookings/" + b, c.token(), null).body().get("reviewed").asBoolean());
        Common.Res closed = call(app, "PUT", "/v1/bookings/" + b + "/notes", c.token(), Map.of("other", "x"));
        assertEquals(List.of(409, "booking_closed"), List.of(closed.status(), closed.code()));
        // Reschedule without a partner moves the visit at once and says so in the chat when there is one.
        LocalDate to = Bk.weekdayIn(16);
        Common.Res moved = call(app, "POST", "/v1/bookings/" + d + "/reschedule", c.token(), Map.of("visit_date", to.toString(), "start_hour", 13));
        assertEquals(200, moved.status(), moved.toString());
        assertEquals(List.of(to.toString(), 13), List.of(moved.str("visit_date"), moved.body().get("start_hour").asInt()));
        Common.Res reason = call(app, "POST", "/v1/bookings/" + d + "/cancel", c.token(), Map.of("reason", "weather"));
        assertEquals(List.of(400, "invalid cancel reason"), List.of(reason.status(), reason.code()));
        Common.Res cancel = call(app, "POST", "/v1/bookings/" + d + "/cancel", c.token(), Map.of("reason", "schedule"));
        assertEquals(200, cancel.status(), cancel.toString());
        assertEquals(-1, cancel.body().get("status").asInt());
        assertEquals("schedule", Common.one("SELECT data->>'reason' FROM audit_log WHERE action = 'booking.cancel' AND target = $1", d.toString()));
        Common.Res preview = call(app, "POST", "/v1/bookings/price", c.token(), studio(c, Bk.weekdayIn(20)));
        assertEquals(200, preview.status(), preview.toString());
        assertEquals(45_000, preview.body().get("total").asLong());
    }
}
