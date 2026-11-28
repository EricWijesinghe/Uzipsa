package malkkeum.contract;

import static malkkeum.contract.PartnerWorld.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.contract.Common.Res;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The Rust integration tests for the partner, partner jobs, site, member, member approval, growth (review reports),
 * tip and quality routes, ported over HTTP: tests/quality.rs (the offer gate through accept and the partner card),
 * partner_count_units.rs, review_reports.rs, waitlist_tips.rs (tips), flows.rs (member and approval flows), jobs.rs
 * (accept and assign overlaps), safety.rs (entry code, check-in/out, completion override) and scheduling_guards.rs (the
 * pro's reschedule answer). What the Rust tests made with POST /v1/bookings and the review route is seeded in SQL by
 * {@link PartnerWorld}; the assertions are the Rust ones. Runs against CONTRACT_BASE_URL (point it at either server).
 */
class PartnerSuiteTest {
    private final Target app = Target.underTest();
    private final String pro = token(P1, "pro");
    private final String admin = token(ADMIN, "staff_admin");
    private final String consultant = token(CONSULTANT, "staff_consultant");
    private static final String PHOTO_PATH = "/files/" + PHOTO;

    @BeforeEach
    void seed() {
        assumeTrue(Common.enabled(), "CONTRACT_DATABASE_URL and CONTRACT_JWT_SECRET not set");
        PartnerWorld.reset();
        Common.exec("DELETE FROM payouts");
        PartnerWorld.seed();
    }

    private Res call(String method, String uri, String token, Object body) { return Common.call(app, method, uri, token, body); }

    private static void ok(Res r) { assertEquals(200, r.status(), r.toString()); }

    private static void refused(Res r, int status, String code) {
        assertEquals(status, r.status(), r.toString());
        assertEquals(code, r.code(), r.toString());
    }

    private static int nextBooking = 500;

    /** An open (confirmed, unassigned) studio booking for U1 on {@code visit} at {@code hour}. */
    private static UUID openBooking(LocalDate visit, int hour) {
        UUID id = id(nextBooking++);
        booking(id, "B-T" + id.getLeastSignificantBits(), U1, "studio", visit, hour, 1, null, null, 50_000L, null, 50_000, null, null, null);
        return id;
    }

    /** A new customer with one completed booking with P1 (review_reports.rs::customer_who_booked). */
    private static String customerWhoBooked() {
        UUID user = UUID.randomUUID();
        Common.exec("INSERT INTO users (id, phone, name, locale) VALUES ($1, $2, '고객', 'ko')", user, "0105" + String.format("%07d", nextBooking));
        UUID b = id(nextBooking++);
        booking(b, "B-C" + b.getLeastSignificantBits(), user, "studio", today().minusDays(4), 9, 3, P1, T1, 50_000L, 50_000L, 50_000, null, null, null);
        return token(user, "customer");
    }

    private static String throwawayCustomer() {
        UUID user = UUID.randomUUID();
        Common.exec("INSERT INTO users (id, phone, name, locale) VALUES ($1, $2, '고객', 'ko')", user, "0106" + String.format("%07d", nextBooking++));
        return token(user, "customer");
    }

    private static long audits(String action) { return Common.count("SELECT count(*) FROM audit_log WHERE action = $1", action); }

    private static List<Object> slot(UUID id) {
        return Common.rows("SELECT visit_date::text, start_hour::int, reschedule::text FROM bookings WHERE id = $1", id).get(0);
    }

    private static Map<String, Object> report(String override) {
        Map<String, Object> m = new java.util.HashMap<>(Map.of("before_photos", List.of(PHOTO_PATH), "after_photos", List.of(PHOTO_PATH),
                "checklist", List.of(true, true, true, true)));
        if (override != null) m.put("check_in_override", override);
        return m;
    }

    // ------------------------------------------------------------------ quality.rs

    private static UUID publishRequiredModule() {
        UUID m = UUID.randomUUID();
        Common.exec("INSERT INTO training_modules (id, title, body, checklist, quiz, required, published) VALUES ($1, '{\"ko\": \"안전 교육\"}', '{}', '[]', '{}', TRUE, TRUE)", m);
        return m;
    }

    @Test
    void requiredModuleDoesNotBlockWhileGateIsOffAndBlocksOnceOn() {
        UUID module = publishRequiredModule();
        ok(call("POST", "/v1/partner/jobs/" + B_OPEN + "/accept", pro, null));
        Common.exec("INSERT INTO settings (key, value) VALUES ('reg.training_gate_enabled', 'true'::jsonb)");
        refused(call("POST", "/v1/partner/jobs/" + B_COUNTS + "/accept", pro, null), 409, "training_required");
        assertNull(Common.one("SELECT pro_id FROM bookings WHERE id = $1", B_COUNTS), "the refused job stays open");
        Common.exec("INSERT INTO training_progress (pro_id, module_id, completed_at) VALUES ($1, $2, now())", P1, module);
        ok(call("POST", "/v1/partner/jobs/" + B_COUNTS + "/accept", pro, null));
    }

    @Test
    void pausedPartnerCannotAcceptAndSeesItsCard() {
        String paused = token(P3, "pro");
        refused(call("POST", "/v1/partner/jobs/" + B_OPEN + "/accept", paused, null), 409, "quality_paused");
        Res card = call("GET", "/v1/partner/quality", paused, null);
        ok(card);
        assertEquals(50, card.body().get("score").asInt());
        assertEquals("paused", card.str("status"));
        assertTrue(card.body().get("components").isObject(), card.toString());
        assertTrue(card.body().get("tips").isArray(), card.toString());
        Res none = call("GET", "/v1/partner/quality", pro, null);
        ok(none);
        assertTrue(none.body().get("score").isNull() && none.body().get("status").isNull() && none.body().get("components").isNull(), none.toString());
        assertEquals(0, none.body().get("tips").size());
    }

    // ------------------------------------------------------------------ partner_count_units.rs

    private static List<String> catalogueKeys(String service) {
        List<String> keys = new ArrayList<>();
        for (List<Object> r : Common.rows("SELECT u->>'label_key' FROM services, jsonb_array_elements(pricing->'units') u WHERE code = $1", service)) {
            keys.add((String) r.get(0));
        }
        return keys;
    }

    @Test
    void feedRowsAndJobsCarryCountsAndTheOwnerCatalogueOptions() {
        Common.exec("UPDATE services SET pricing = jsonb_set(pricing, '{units}', pricing->'units' || "
                + "'[{\"label_key\":\"opt_1\",\"label\":\"특수 창문\",\"minutes\":30,\"price\":10000}]'::jsonb) WHERE code = 'window'");
        List<String> keys = catalogueKeys("window");
        Res feed = call("GET", "/v1/partner/jobs?kind=direct", pro, null);
        ok(feed);
        JsonNode counted = null, plain = null;
        for (JsonNode r : feed.body()) {
            if (r.path("id").asString("").equals(B_COUNTS.toString())) counted = r;
            if (r.path("id").asString("").equals(B_OPEN.toString())) plain = r;
        }
        assertNotNull(counted, feed.toString());
        assertNotNull(plain, feed.toString());
        assertEquals("[2,1,0]", counted.get("unit_counts").toString());
        assertEquals(keys.size(), counted.get("count_units").size(), counted.toString());
        assertTrue(plain.get("count_units").isNull(), plain.toString());

        ok(call("POST", "/v1/partner/jobs/" + B_COUNTS + "/accept", pro, null));
        Res job = call("GET", "/v1/partner/jobs/" + B_COUNTS, pro, null);
        ok(job);
        JsonNode units = job.body().path("booking").path("count_units");
        assertEquals(keys.size(), units.size(), job.toString());
        assertEquals(keys.get(0), units.get(0).get("label_key").asString());
        assertTrue(units.get(0).get("label").isNull(), units.toString());
        JsonNode last = units.get(keys.size() - 1);
        assertEquals("opt_1", last.get("label_key").asString());
        assertEquals("특수 창문", last.get("label").asString());

        ok(call("POST", "/v1/partner/jobs/" + B_OPEN + "/accept", pro, null));
        Res plainJob = call("GET", "/v1/partner/jobs/" + B_OPEN, pro, null);
        ok(plainJob);
        assertTrue(plainJob.body().path("booking").get("count_units").isNull(), plainJob.toString());
    }

    // ------------------------------------------------------------------ review_reports.rs

    private static List<Object> reviewState(UUID booking) {
        return Common.rows("SELECT hidden, report_pending FROM reviews WHERE booking_id = $1", booking).get(0);
    }

    private List<String> publicReviewIds() {
        Res proof = call("GET", "/v1/public/proof", null, null);
        ok(proof);
        List<String> ids = new ArrayList<>();
        for (JsonNode r : proof.body().get("reviews")) ids.add(r.path("booking_id").asString(""));
        return ids;
    }

    @Test
    void reportsAreValidatedOncePerUserAndQueueAtTheThreshold() {
        String uri = "/v1/reviews/" + B_DONE + "/report";
        Map<String, Object> spam = Map.of("reason", "spam", "note", "");
        String author = token(U1, "customer");
        assertEquals(400, call("POST", uri, author, spam).status(), "own review cannot be reported");
        assertEquals(400, call("POST", uri, author, Map.of("reason", "rude", "note", "")).status(), "unknown reason");
        String reporter = customerWhoBooked();
        assertEquals(400, call("POST", uri, reporter, Map.of("reason", "other", "note", "가".repeat(301))).status(), "note is at most 300 characters");
        assertEquals(404, call("POST", "/v1/reviews/" + UUID.randomUUID() + "/report", reporter, spam).status(), "unknown review");
        ok(call("POST", uri, reporter, spam));
        refused(call("POST", uri, reporter, spam), 409, "already_reported");
        assertTrue(publicReviewIds().contains(B_DONE.toString()), "one report of three does not hide");
        call("POST", uri, customerWhoBooked(), Map.of("reason", "offensive", "note", ""));
        ok(call("POST", uri, customerWhoBooked(), Map.of("reason", "personal_info", "note", "전화번호 포함")));
        assertEquals(List.of(false, true), reviewState(B_DONE), "three distinct reports queue it for staff, it stays visible");
        assertTrue(publicReviewIds().contains(B_DONE.toString()), "reports never hide on their own");

        Res q = call("GET", "/v1/admin/reviews/reports", consultant, null);
        ok(q);
        JsonNode item = q.body().get(0);
        assertEquals(B_DONE.toString(), item.get("booking_id").asString());
        assertEquals(3, item.get("reports").size(), item.toString());
        assertFalse(item.get("reports").get(0).has("reporter_id"), "reporter identity stays hidden");
        String decision = "/v1/admin/reviews/" + B_DONE + "/decision";
        assertEquals(403, call("PUT", decision, consultant, Map.of("action", "keep")).status(), "only the admin decides");
        ok(call("PUT", decision, admin, Map.of("action", "keep")));
        assertTrue(publicReviewIds().contains(B_DONE.toString()), "keep shows it again");
        Res after = call("GET", "/v1/admin/reviews/reports", admin, null);
        assertEquals(0, after.body().size(), "keep clears the queue");
        assertEquals(0, Common.count("SELECT count(*) FROM review_reports WHERE booking_id = $1", B_DONE), "keep clears the reports");
        ok(call("PUT", decision, admin, Map.of("action", "delete")));
        assertEquals(404, call("PUT", decision, admin, Map.of("action", "hide")).status(), "deleted review is gone");
    }

    @Test
    void authorBlockIsAdminOnlyAndMarksTheAuthor() {
        String uri = "/v1/admin/reviews/" + B_DONE + "/author";
        assertEquals(403, call("PUT", uri, consultant, Map.of("blocked", true)).status());
        Res r = call("PUT", uri, admin, Map.of("blocked", true));
        ok(r);
        assertTrue(r.body().get("blocked").asBoolean());
        assertEquals(true, Common.one("SELECT review_blocked FROM users WHERE id = $1", U1));
        ok(call("PUT", uri, admin, Map.of("blocked", false)));
        assertEquals(false, Common.one("SELECT review_blocked FROM users WHERE id = $1", U1));
        assertEquals(404, call("PUT", "/v1/admin/reviews/" + B_OPEN + "/author", admin, Map.of("blocked", true)).status(), "no review");
        assertEquals(2, audits("review.author_block"));
    }

    @Test
    void reportsFromAccountsWithoutACompletedBookingOnlyQueueTheReview() {
        String uri = "/v1/reviews/" + B_DONE + "/report";
        for (int i = 0; i < 3; i++) ok(call("POST", uri, throwawayCustomer(), Map.of("reason", "spam", "note", Integer.toString(i))));
        assertEquals(List.of(false, true), reviewState(B_DONE), "three throwaway accounts cannot hide it, staff decide");
        assertTrue(publicReviewIds().contains(B_DONE.toString()));
    }

    @Test
    void theProAndItsTeamCannotHideAReviewByReporting() {
        String uri = "/v1/reviews/" + B_DONE + "/report";
        assertEquals(403, call("POST", uri, pro, Map.of("reason", "spam", "note", "")).status(), "a partner token is not a customer");
        String member = customerWhoBooked();
        String owner = customerWhoBooked();
        Common.exec("INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, 'Member', (SELECT phone FROM users WHERE id = $2), 'member', 'active')",
                P1, UUID.fromString(Common.payload(member).get("sub").asString()));
        Common.exec("UPDATE users SET phone = (SELECT phone FROM pros WHERE id = $1) WHERE id = $2", P1, UUID.fromString(Common.payload(owner).get("sub").asString()));
        for (String who : List.of(member, owner, customerWhoBooked())) ok(call("POST", uri, who, Map.of("reason", "offensive", "note", "")));
        assertEquals(List.of(false, true), reviewState(B_DONE), "one real customer plus the pro's own people: queued, not hidden");
        for (int i = 0; i < 2; i++) call("POST", uri, customerWhoBooked(), Map.of("reason", "offensive", "note", ""));
        assertEquals(List.of(false, true), reviewState(B_DONE), "reaching the threshold queues it, never hides it");
    }

    // ------------------------------------------------------------------ waitlist_tips.rs

    @Test
    void tipIsRefusedBeforeTheJobIsCompleted() {
        Res r = call("POST", "/v1/bookings/" + B_OPEN + "/tip", token(U1, "customer"), Map.of("amount", 5000, "payment_method_id", CARD_OK.toString()));
        assertNotEquals(200, r.status(), "tips need a completed job: " + r);
        assertEquals(0, Common.count("SELECT count(*) FROM booking_tips"), "nothing charged or recorded");
    }

    @Test
    void tipIsRefusedOnceTheSettlementIsInAPayoutBatch() {
        UUID payout = UUID.randomUUID();
        Common.exec("INSERT INTO payouts (id, pro_id, payout_date, amount, items, provider, state, bank, holder, account_enc, account_last4) "
                + "VALUES ($1, $2, '2026-03-10', 80000, 1, 'toss', 'requested', '국민은행', '홍길동', 'enc', '6789')", payout, P1);
        Common.exec("UPDATE settlements SET payout_id = $1 WHERE booking_id = $2", payout, B_DONE);
        Res r = call("POST", "/v1/bookings/" + B_DONE + "/tip", token(U1, "customer"), Map.of("amount", 5000, "payment_method_id", CARD_OK.toString()));
        assertEquals(409, r.status(), "a settlement in a payout batch takes no tip: " + r);
        assertEquals(0, Common.count("SELECT count(*) FROM booking_tips"), "nothing charged or recorded");
    }

    // ------------------------------------------------------------------ flows.rs (member, approval)

    @Test
    void memberSeesOnlyTheAssignedJobAndCanCompleteIt() {
        String m = token(M1, "member");
        ok(call("GET", "/v1/member/me", m, null));
        Res list = call("GET", "/v1/member/jobs?from=" + today() + "&to=" + today().plusDays(30), m, null);
        ok(list);
        List<String> ids = new ArrayList<>();
        for (JsonNode r : list.body()) ids.add(r.path("id").asString(""));
        assertEquals(List.of(B_TODAY.toString()), ids);
        assertEquals(404, call("GET", "/v1/member/jobs/" + B_TODAY2, m, null).status(), "other jobs are invisible to the member");
        Res detail = call("GET", "/v1/member/jobs/" + B_TODAY, m, null);
        ok(detail);
        assertFalse(detail.body().has("payout"), "members never see payouts");
        assertTrue(detail.body().path("booking").path("address").isObject(), "full address once assigned");
        ok(call("POST", "/v1/member/jobs/" + B_TODAY + "/check-in", m, null));
        Map<String, Object> done = Map.of("before_photos", List.of("/files/" + PHOTO_M), "after_photos", List.of("/files/" + PHOTO_M),
                "checklist", List.of(true, true, true, true));
        Res r = call("POST", "/v1/member/jobs/" + B_TODAY + "/complete", m, done);
        ok(r);
        assertFalse(r.body().has("net"), "no payout in the member response");
        assertEquals(3, ((Number) Common.one("SELECT status FROM bookings WHERE id = $1", B_TODAY)).intValue(), "job completed");
        ok(call("POST", "/v1/member/jobs/" + B_TODAY + "/complete", m, done));
        assertEquals(403, call("GET", "/v1/partner/me", m, null).status(), "owner-only routes stay closed to members");
    }

    private String invite(String phone) {
        Res team = call("POST", "/v1/partner/team", pro, Map.of("name", "김팀원", "phone", phone));
        ok(team);
        return team.str("id");
    }

    @Test
    void newMemberWaitsForOwnerApprovalBeforeAssignment() {
        String memberId = invite("010-5000-0303");
        assertEquals("pending_approval", Common.one("SELECT invite_status FROM team_members WHERE id = $1", UUID.fromString(memberId)));
        String assign = "/v1/partner/jobs/" + B_FUTURE + "/assign";
        assertNotEquals(200, call("POST", assign, pro, Map.of("member_id", memberId)).status(), "an unapproved member cannot be assigned");
        String m = token(UUID.fromString(memberId), "member");
        Res me = call("GET", "/v1/member/me", m, null);
        ok(me);
        assertFalse(me.body().get("approved").asBoolean());
        Res list = call("GET", "/v1/member/jobs?from=" + today() + "&to=" + today().plusDays(30), m, null);
        ok(list);
        assertEquals("[]", list.body().toString());
        Res pending = call("GET", "/v1/admin/team-members/pending", admin, null);
        ok(pending);
        List<String> pendingIds = new ArrayList<>();
        for (JsonNode r : pending.body()) pendingIds.add(r.get("id").asString());
        assertEquals(List.of(M2.toString(), memberId), pendingIds, pending.toString());
        ok(call("POST", "/v1/admin/team-members/" + memberId + "/approve", admin, null));
        ok(call("POST", assign, pro, Map.of("member_id", memberId)));
        Res detail = call("GET", "/v1/member/jobs/" + B_FUTURE, m, null);
        ok(detail);
        assertFalse(detail.body().path("booking").path("address").isNull(), "an approved member sees the address");
    }

    @Test
    void reinvitedMemberLosesAccessToAssignedJobsUntilReapproved() {
        String m = token(M1, "member");
        ok(call("GET", "/v1/member/jobs/" + B_TODAY, m, null));
        assertEquals(M1.toString(), invite("010-3333-0001"));
        ok(call("GET", "/v1/member/jobs/" + B_TODAY, m, null));
        ok(call("DELETE", "/v1/partner/team/" + M1, pro, null));
        assertEquals(M1.toString(), invite("010-3333-0001"));
        assertEquals("pending_approval", Common.one("SELECT invite_status FROM team_members WHERE id = $1", M1));
        assertEquals(403, call("GET", "/v1/member/jobs/" + B_TODAY, m, null).status());
        Res list = call("GET", "/v1/member/jobs?from=" + today() + "&to=" + today().plusDays(30), m, null);
        ok(list);
        assertEquals("[]", list.body().toString());
        assertEquals(403, call("POST", "/v1/member/jobs/" + B_TODAY + "/check-in", m, null).status(), "an unapproved member cannot check in");
    }

    @Test
    void onlyThePlatformAdminApprovesAndTheApprovalIsAudited() {
        String uri = "/v1/admin/team-members/" + M2 + "/approve";
        assertEquals(403, call("POST", uri, pro, null).status(), "the team lead cannot approve their own invitee");
        assertEquals(403, call("POST", uri, consultant, null).status(), "consultants cannot approve");
        assertEquals(401, call("POST", uri, null, null).status());
        ok(call("POST", uri, admin, null));
        assertEquals(404, call("POST", uri, admin, null).status(), "approving twice is not a second approval");
        assertEquals(404, call("POST", "/v1/admin/team-members/" + M1 + "/approve", admin, null).status(), "an active member");
        assertEquals(400, call("POST", "/v1/admin/team-members/not-a-uuid/approve", admin, null).status());
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'team_member.approve' AND actor_id = $1", ADMIN));
    }

    // ------------------------------------------------------------------ jobs.rs (overlaps)

    @Test
    void aProCannotAcceptAJobThatOverlapsOneAlreadyAccepted() {
        UUID second = openBooking(today().plusDays(3), 9);
        ok(call("POST", "/v1/partner/jobs/" + B_OPEN + "/accept", pro, null));
        refused(call("POST", "/v1/partner/jobs/" + second + "/accept", pro, null), 409, "schedule_overlap");
        assertNull(Common.one("SELECT pro_id FROM bookings WHERE id = $1", second), "the rejected job stays open");
        UUID afternoon = openBooking(today().plusDays(3), 13);
        ok(call("POST", "/v1/partner/jobs/" + afternoon + "/accept", pro, null));
    }

    @Test
    void aJobAnotherProAlreadyTookReportsAlreadyTaken() {
        ok(call("POST", "/v1/partner/jobs/" + B_OPEN + "/accept", pro, null));
        Common.exec("UPDATE pros SET phone = '01022220002' WHERE id = $1", P2);
        refused(call("POST", "/v1/partner/jobs/" + B_OPEN + "/accept", token(P2, "pro"), null), 409, "already_taken");
    }

    @Test
    void teamAssignRefusesAMemberWhoseJobOverlaps() {
        Common.exec("UPDATE bookings SET start_hour = 22 WHERE id = $1", B_TODAY2);
        refused(call("POST", "/v1/partner/jobs/" + B_TODAY2 + "/assign", pro, Map.of("member_id", M1.toString())), 409, "schedule_overlap");
        Common.exec("UPDATE bookings SET start_hour = 23 WHERE id = $1", B_TODAY2);
        ok(call("POST", "/v1/partner/jobs/" + B_TODAY2 + "/assign", pro, Map.of("member_id", M1.toString())));
    }

    // ------------------------------------------------------------------ safety.rs

    @Test
    void entryCodeIsRevealedOnlyToTheAssignedPartnerOnTheVisitDay() {
        refused(call("GET", "/v1/partner/jobs/" + B_FUTURE + "/entry-code", pro, null), 409, "entry_code_not_today");
        assertEquals(404, call("GET", "/v1/partner/jobs/" + B_TODAY + "/entry-code", token(P3, "pro"), null).status(), "unassigned partner");
        Res r = call("GET", "/v1/partner/jobs/" + B_TODAY + "/entry-code", pro, null);
        ok(r);
        assertEquals("1234#", r.str("entry_code"));
        assertEquals(1, audits("entry_code.reveal"), "reveal is audited");
        for (String staff : List.of(consultant, admin)) {
            Res s = call("GET", "/v1/admin/bookings/" + B_TODAY + "/entry-code", staff, null);
            assertTrue(s.status() == 404 || s.status() == 403, s.toString());
            assertTrue(s.body().path("entry_code").isMissingNode() || s.body().path("entry_code").isNull(), s.toString());
        }
        assertEquals(1, audits("entry_code.reveal"), "only the partner's reveal");
    }

    @Test
    void checkInAndOutAreVisitDayOnly() {
        refused(call("POST", "/v1/partner/jobs/" + B_FUTURE + "/check-in", pro, null), 409, "not_visit_day");
        refused(call("POST", "/v1/partner/jobs/" + B_TODAY2 + "/check-out", pro, null), 409, "not_checked_in");
        ok(call("POST", "/v1/partner/jobs/" + B_TODAY2 + "/check-in", pro, null));
        ok(call("POST", "/v1/partner/jobs/" + B_TODAY2 + "/check-out", pro, null));
        assertEquals(1L, Common.count("SELECT count(*) FROM bookings WHERE id = $1 AND checked_in_at IS NOT NULL AND checked_out_at IS NOT NULL", B_TODAY2));
        // rust: safety.rs::check_in_and_out_are_visit_day_only_and_visible_to_staff: staff see both stamps on the desk.
        Res detail = call("GET", "/v1/admin/bookings/" + B_TODAY2, consultant, null);
        ok(detail);
        assertTrue(detail.body().path("booking").path("checked_in_at").isString() && detail.body().path("booking").path("checked_out_at").isString(),
                detail.toString());
    }

    @Test
    void completionNeedsACheckInOrAnOwnerReasonThatIsAudited() {
        String url = "/v1/partner/jobs/" + B_TODAY2 + "/complete";
        refused(call("POST", url, pro, report(null)), 409, "not_checked_in");
        refused(call("POST", url, pro, report("   ")), 409, "not_checked_in");
        ok(call("POST", url, pro, report("Arrival not recorded in the app; confirmed by phone")));
        List<Object> row = Common.rows("SELECT actor_role, actor_id, data->>'reason' FROM audit_log WHERE action = 'check_in.override' AND target = $1",
                B_TODAY2.toString()).get(0);
        assertEquals(List.of("pro", P1, "Arrival not recorded in the app; confirmed by phone"), row);
        assertEquals(1, audits("check_in.override"), "the override is recorded once");
    }

    @Test
    void memberCannotOverrideAMissedCheckIn() {
        Map<String, Object> body = Map.of("before_photos", List.of("/files/" + PHOTO_M), "after_photos", List.of("/files/" + PHOTO_M),
                "checklist", List.of(true, true, true, true), "check_in_override", "Forgot to check in");
        refused(call("POST", "/v1/member/jobs/" + B_TODAY + "/complete", token(M1, "member"), body), 409, "not_checked_in");
        assertEquals(0, audits("check_in.override"), "a refused override writes nothing");
    }

    @Test
    void overrideOnACheckedInJobIsNotAudited() {
        ok(call("POST", "/v1/partner/jobs/" + B_TODAY2 + "/check-in", pro, null));
        ok(call("POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", pro, report("Not needed, already arrived")));
        assertEquals(0, audits("check_in.override"), "no override is needed once the arrival is recorded");
    }

    @Test
    void memberChecksInAndOutOnAnAssignedJobOnly() {
        UUID stranger = UUID.randomUUID();
        Common.exec("INSERT INTO team_members (id, pro_id, name, phone, role, invite_status) VALUES ($1, $2, 'Member', '01054000122', 'member', 'active')", stranger, P1);
        assertEquals(404, call("POST", "/v1/member/jobs/" + B_TODAY + "/check-in", token(stranger, "member"), null).status());
        ok(call("POST", "/v1/member/jobs/" + B_TODAY + "/check-in", token(M1, "member"), null));
        ok(call("POST", "/v1/member/jobs/" + B_TODAY + "/check-out", token(M1, "member"), null));
    }

    @Test
    void checkOutOnACancelledBookingIsRefused() {
        ok(call("POST", "/v1/partner/jobs/" + B_TODAY2 + "/check-in", pro, null));
        Common.exec("UPDATE bookings SET status = -1 WHERE id = $1", B_TODAY2);
        refused(call("POST", "/v1/partner/jobs/" + B_TODAY2 + "/check-out", pro, null), 409, "booking_closed");
    }

    // ------------------------------------------------------------------ scheduling_guards.rs (the pro's answer)

    private Res answer(UUID id, boolean accept, String requestedAt) {
        return call("POST", "/v1/partner/jobs/" + id + "/reschedule", pro, Map.of("accept", accept, "requested_at", requestedAt));
    }

    private String shownRequest(UUID id) {
        Res job = call("GET", "/v1/partner/jobs/" + id, pro, null);
        ok(job);
        return job.body().path("booking").path("reschedule").path("requested_at").asString();
    }

    @Test
    void proAssignedRescheduleMovesTheJobOnlyWhenTheProConfirms() {
        ok(answer(B_RESCHED, true, shownRequest(B_RESCHED)));
        List<Object> s = slot(B_RESCHED);
        assertEquals(List.of(today().plusDays(7).toString(), 13), s.subList(0, 2), "confirmation moves the job");
        assertNull(s.get(2), "confirmation clears the request");
    }

    @Test
    void declinedRescheduleKeepsTheOriginalSlot() {
        ok(answer(B_RESCHED, false, shownRequest(B_RESCHED)));
        List<Object> s = slot(B_RESCHED);
        assertEquals(List.of(today().plusDays(6).toString(), 9), s.subList(0, 2), "a declined change never moves the job");
        assertNull(s.get(2), "a declined request is cleared");
    }

    @Test
    void confirmingARescheduleIntoAnotherJobIsRefused() {
        Common.exec("UPDATE bookings SET visit_date = $1, start_hour = 13 WHERE id = $2", today().plusDays(7), B_FUTURE);
        refused(answer(B_RESCHED, true, shownRequest(B_RESCHED)), 409, "schedule_overlap");
        List<Object> s = slot(B_RESCHED);
        assertEquals(List.of(today().plusDays(6).toString(), 9), s.subList(0, 2), "a refused confirmation leaves the job where it was");
        assertNotNull(s.get(2), "the request stays open for the pro to decline");
    }

    @Test
    void confirmingIsRefusedWhenTheRequestChangedSinceTheProSawIt() {
        String seen = shownRequest(B_RESCHED);
        Common.exec("UPDATE bookings SET reschedule = jsonb_set(reschedule, '{requested_at}', '\"2026-01-03T00:00:00Z\"') WHERE id = $1", B_RESCHED);
        for (boolean accepting : new boolean[] {true, false}) {
            refused(answer(B_RESCHED, accepting, seen), 409, "reschedule_changed");
            List<Object> s = slot(B_RESCHED);
            assertEquals(List.of(today().plusDays(6).toString(), 9), s.subList(0, 2), "the job stays where it was");
            assertNotNull(s.get(2), "the new request stays open");
        }
        ok(answer(B_RESCHED, true, shownRequest(B_RESCHED)));
        assertEquals(today().plusDays(7).toString(), slot(B_RESCHED).get(0), "the request the pro saw is the one applied");
    }
}
