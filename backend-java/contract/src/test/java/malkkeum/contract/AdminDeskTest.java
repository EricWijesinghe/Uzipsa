package malkkeum.contract;

import static malkkeum.contract.Bk.coupon;
import static malkkeum.contract.Bk.couponHolder;
import static malkkeum.contract.Bk.paidBooking;
import static malkkeum.contract.Bk.payments;
import static malkkeum.contract.Bk.requestId;
import static malkkeum.contract.Bk.sendOk;
import static malkkeum.contract.Bk.systemCodes;
import static malkkeum.contract.Bk.weekdayIn;
import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * routes/admin.rs through HTTP: the console booking list by consult stage, status changes, staff cancel with its replay,
 * the detail (PII audit row, estimate breakdown), quotes, the chat inbox and the admin thread routes, the dashboard and
 * /metrics. rust: tests/consult_flow.rs (the_console_list_filters_by_consult_stage,
 * staff_complete_a_paid_visit_and_cashback_counts_the_coupon_as_settled, the late staff cancel of
 * cancelling_keeps_the_policy_and_returns_the_coupon_on_a_full_refund), tests/privacy.rs (the PII view audit),
 * tests/platform.rs (metrics from a loopback peer) and tests/cancel_refund.rs (the staff cancel's replay key).
 */
class AdminDeskTest {
    final Target app = Target.underTest();
    String desk;

    @BeforeEach
    void fresh() {
        assumeTrue(Bk.enabled(), "CONTRACT_DATABASE_URL, CONTRACT_JWT_SECRET and CONTRACT_DATA_KEY not set");
        Bk.reset();
        desk = Bk.desk();
    }

    private static List<String> ids(JsonNode rows) {
        List<String> out = new ArrayList<>();
        rows.forEach(r -> out.add(r.get("id").asString()));
        return out;
    }

    @Test
    void theConsoleListFiltersByConsultStage() {
        Bk.Customer c = Bk.customer(app, "010-7100-0042");
        UUID asked = requestId(app, c, weekdayIn(6));
        UUID priced = requestId(app, c, weekdayIn(6));
        sendOk(app, desk, priced, 45_000, weekdayIn(7), 10);
        UUID paid = paidBooking(app, desk, c, weekdayIn(7), null);
        for (Object[] want : new Object[][] {{"consult", asked}, {"requested", priced}, {"paid", paid}}) {
            Common.Res rows = call(app, "GET", "/v1/admin/bookings?stage=" + want[0], desk, null);
            assertEquals(200, rows.status(), rows.toString());
            assertEquals(List.of(want[1].toString()), ids(rows.body()), want[0] + ": " + rows);
        }
        Common.Res all = call(app, "GET", "/v1/admin/bookings", desk, null);
        assertEquals(List.of(200, 3), List.of(all.status(), ids(all.body()).size()), all.toString());
        // The paid-visits calendar also counts a finished visit; a finished visit is no longer "paid".
        Common.exec("UPDATE bookings SET status = 3 WHERE id = $1", paid);
        Common.Res visits = call(app, "GET", "/v1/admin/bookings?stage=visits", desk, null);
        assertEquals(List.of(paid.toString()), ids(visits.body()), visits.toString());
        assertEquals(0, call(app, "GET", "/v1/admin/bookings?stage=paid", desk, null).body().size());
        Common.Res bad = call(app, "GET", "/v1/admin/bookings?stage=assigned", desk, null);
        assertEquals(List.of(400, "invalid_stage"), List.of(bad.status(), String.valueOf(bad.code())));
        // Keyset paging over (visit_date, start_hour, id), earliest first, and the other filters.
        Common.Res page = call(app, "GET", "/v1/admin/bookings?limit=2", desk, null);
        assertEquals(2, page.body().size());
        assertEquals(400, call(app, "GET", "/v1/admin/bookings?status=x", desk, null).status());
        assertEquals("invalid_cursor", call(app, "GET", "/v1/admin/bookings?cursor=junk", desk, null).code());
        assertEquals("invalid_limit", call(app, "GET", "/v1/admin/bookings?limit=0", desk, null).code());
        String number = Common.one("SELECT number FROM bookings WHERE id = $1", asked);
        assertEquals(List.of(asked.toString()), ids(call(app, "GET", "/v1/admin/bookings?q=" + number, desk, null).body()), "search by number");
        assertEquals(0, call(app, "GET", "/v1/admin/bookings?q=no-such-booking", desk, null).body().size());
        assertEquals(401, call(app, "GET", "/v1/admin/bookings", null, null).status());
    }

    @Test
    void staffCompleteAPaidVisitAndCashbackCountsTheCouponAsSettled() {
        Common.exec("INSERT INTO settings (key, value) VALUES ('points_policy', $1::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                "{\"enabled\":true,\"earn_bps\":1000,\"welcome_points\":0,\"referral_points\":0,\"expiry_days\":365,\"notify_days\":30,\"max_use_bps\":10000}");
        try {
            Bk.Customer c = Bk.customer(app, "010-7100-0019");
            UUID cp = coupon(c.user(), 5_000);
            UUID id = paidBooking(app, desk, c, weekdayIn(7), cp);
            Common.Res done = call(app, "POST", "/v1/admin/bookings/" + id + "/status", desk, Map.of("status", 3));
            assertEquals(200, done.status(), "confirmed -> completed without a partner: " + done);
            assertEquals(3, done.body().get("status").asInt());
            List<String> codes = systemCodes(id);
            assertEquals("job_completed", codes.get(codes.size() - 1));
            long earned = Common.count("SELECT COALESCE(SUM(amount), 0)::bigint FROM points_ledger WHERE booking_id = $1 AND kind = 'earn'", id);
            assertEquals(4_000, earned, "10% of the 40,000 paid: the coupon share is not owed; booking (status, paid, final, list, discount): "
                    + Common.rows("SELECT status, paid_amount, final_price, list_price, discount FROM bookings WHERE id = $1", id));
        } finally {
            Common.exec("DELETE FROM settings WHERE key = 'points_policy'");
        }
    }

    @Test
    void statusChangesFollowTheDeskRules() {
        Bk.Customer c = Bk.customer(app, "010-7100-0051");
        UUID open = requestId(app, c, weekdayIn(6));
        String uri = "/v1/admin/bookings/" + open + "/status";
        assertEquals(List.of(400, "use_cancel"), List.of(call(app, "POST", uri, desk, Map.of("status", -1)).status(),
                call(app, "POST", uri, desk, Map.of("status", -1)).code()));
        assertEquals("invalid_status", call(app, "POST", uri, desk, Map.of("status", 9)).code());
        assertEquals(List.of(409, "deposit_required"), List.of(call(app, "POST", uri, desk, Map.of("status", 1)).status(),
                call(app, "POST", uri, desk, Map.of("status", 1)).code()));
        assertEquals(422, call(app, "POST", uri, desk, Map.of()).status());
        assertEquals(404, call(app, "POST", "/v1/admin/bookings/" + UUID.randomUUID() + "/status", desk, Map.of("status", 1)).status());
        UUID paid = paidBooking(app, desk, c, weekdayIn(7), null);
        String paidUri = "/v1/admin/bookings/" + paid + "/status";
        assertEquals("team_required", call(app, "POST", paidUri, desk, Map.of("status", 2, "team_name", "  ")).code());
        Common.Res assigned = call(app, "POST", paidUri, desk, Map.of("status", 2, "team_name", " 깨끗팀 "));
        assertEquals(200, assigned.status(), assigned.toString());
        assertEquals("깨끗팀", assigned.body().get("team_name").asString(), "trimmed");
        assertEquals("status_changed", systemCodes(paid).get(systemCodes(paid).size() - 1));
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'booking.status' AND target = $1", paid.toString()));
        // Back to confirmed clears the team.
        Common.Res back = call(app, "POST", paidUri, desk, Map.of("status", 1));
        assertEquals(200, back.status(), back.toString());
        assertTrue(back.body().get("team_name").isNull());
    }

    @Test
    void aLateStaffCancelRefundsPartAndKeepsTheCouponWithAReplayKey() {
        Bk.Customer c = Bk.customer(app, "010-7100-0061");
        UUID cp = coupon(c.user(), 5_000);
        UUID late = paidBooking(app, desk, c, weekdayIn(7), cp);
        Common.exec("UPDATE bookings SET visit_date = $2 WHERE id = $1", late, Bk.todayKst().plusDays(1));
        String admin = Bk.admin();
        String uri = "/v1/admin/bookings/" + late + "/cancel";
        assertEquals(422, call(app, "POST", uri, admin, Map.of("refund_amount", 20_000, "junk", 1)).status(), "deny_unknown_fields");
        assertEquals("invalid_amount", call(app, "POST", uri, admin, Map.of("refund_amount", -1)).code());
        String key = "desk-" + UUID.randomUUID();
        String body = "{\"refund_amount\":20000}";
        String[] h = {"authorization", "Bearer " + admin, "x-step-up", Common.stepupFor(admin), "content-type", "application/json", "idempotency-key", key};
        Target.Response first = app.send("POST", uri, body, h);
        assertEquals(200, first.status(), new String(first.body(), StandardCharsets.UTF_8));
        assertEquals(List.of(List.of("full", 40_000L, 20_000L, "partially_refunded")), payments(late));
        assertEquals(late, couponHolder(cp), "a fee keeps the coupon used");
        Target.Response again = app.send("POST", uri, body, h);
        assertEquals(200, again.status());
        assertEquals("true", again.header("idempotent-replayed"));
        assertEquals(new String(first.body(), StandardCharsets.UTF_8), new String(again.body(), StandardCharsets.UTF_8));
        assertEquals(1, Common.count("SELECT count(*) FROM idempotency_keys WHERE key = $1 AND scope LIKE $2", key, "%:/bookings/" + late + "/cancel"),
                "scoped below the /v1/admin nest");
        Common.Res closed = call(app, "POST", uri, admin, Map.of());
        assertEquals(409, closed.status(), "a cancelled booking cannot be cancelled again: " + closed);
    }

    @Test
    void theDetailRecordsThePiiViewAndShowsTheEstimate() {
        Bk.Customer c = Bk.customer(app, "010-7100-0071");
        UUID id = requestId(app, c, weekdayIn(6));
        Common.Res d = call(app, "GET", "/v1/admin/bookings/" + id, desk, null);
        assertEquals(200, d.status(), d.toString());
        assertEquals(id.toString(), d.body().get("booking").get("id").asString());
        assertEquals(c.user().toString(), d.body().get("customer").get("id").asString());
        assertTrue(d.body().get("payments").isArray());
        assertTrue(d.body().has("estimate_breakdown"));
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'customer.pii_view' AND target = $1", id.toString()));
        UUID unknown = UUID.randomUUID();
        assertEquals(404, call(app, "GET", "/v1/admin/bookings/" + unknown, desk, null).status());
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'customer.pii_view' AND target = $1", unknown.toString()),
                "the read is recorded before the booking is loaded, as in Rust");
        Common.Res quotes = call(app, "GET", "/v1/admin/bookings/" + id + "/quotes", desk, null);
        assertEquals(List.of(200, 0), List.of(quotes.status(), quotes.body().size()));
    }

    @Test
    void theInboxAndTheAdminThreadRoutes() {
        Bk.Customer c = Bk.customer(app, "010-7100-0081");
        UUID id = requestId(app, c, weekdayIn(6));
        sendOk(app, desk, id, 45_000, weekdayIn(7), 10);
        Common.Res inbox = call(app, "GET", "/v1/admin/threads", desk, null);
        assertEquals(200, inbox.status(), inbox.toString());
        JsonNode row = inbox.body().get(0);
        assertEquals("customer", row.get("audience").asString());
        assertEquals(Common.digits("010-7100-0081"), Common.digits(row.get("customer_phone").asString()));
        assertEquals(0, call(app, "GET", "/v1/admin/threads?audience=partner", desk, null).body().size());
        assertEquals("invalid_audience", call(app, "GET", "/v1/admin/threads?audience=nope", desk, null).code());
        String thread = row.get("id").asString();
        Common.Res msgs = call(app, "GET", "/v1/admin/threads/" + thread + "/messages", desk, null);
        assertEquals(200, msgs.status(), msgs.toString());
        assertTrue(msgs.body().size() >= 1);
        Common.Res sent = call(app, "POST", "/v1/admin/threads/" + thread + "/messages", desk, Map.of("kind", "text", "text", "안녕하세요"));
        assertEquals(200, sent.status(), sent.toString());
        assertEquals("staff", sent.body().get("sender").asString());
        Common.exec("UPDATE chat_threads SET unread_staff = 2 WHERE id = $1::uuid", thread);
        assertEquals(200, call(app, "POST", "/v1/admin/threads/" + thread + "/read", desk, null).status());
        assertEquals(0, Common.count("SELECT unread_staff::bigint FROM chat_threads WHERE id = $1::uuid", thread));
    }

    @Test
    void theDashboardAndMetrics() {
        Common.Res dash = call(app, "GET", "/v1/admin/dashboard", desk, null);
        assertEquals(200, dash.status(), dash.toString());
        for (String k : List.of("today_jobs", "open_quotes", "unassigned", "unread_threads", "revenue_30d", "bookings_30d", "by_service", "average_rating",
                "referrals_invited", "referrals_rewarded", "flow")) {
            assertTrue(dash.body().has(k), k + ": " + dash);
        }
        assertEquals(401, call(app, "GET", "/v1/admin/dashboard", null, null).status());
        // The suite runs on the servers' host: a loopback peer may scrape when no METRICS_TOKEN is set.
        Target.Response m = app.send("GET", "/metrics", null);
        assumeTrue(m.status() != 401, "the server has a METRICS_TOKEN");
        assertEquals(200, m.status());
        assertEquals("text/plain; version=0.0.4; charset=utf-8", m.header("content-type"));
        String text = new String(m.body(), StandardCharsets.UTF_8);
        assertTrue(text.contains("malkkeum_http_requests_total{method=\"GET\",route=\"/v1/admin/dashboard\",status=\"200\"}"), text);
        assertFalse(text.contains("/v1/admin/bookings/" + UUID.randomUUID()));
        Target.Response bad = app.send("GET", "/metrics", null, "authorization", "Bearer nope");
        assertEquals(200, bad.status(), "without a token configured only the peer counts");
    }

    /** The first Saturday at least {@code ahead} days out, in KST. */
    private static java.time.LocalDate saturdayFrom(int ahead) {
        java.time.LocalDate d = Bk.todayKst().plusDays(ahead);
        while (d.getDayOfWeek() != java.time.DayOfWeek.SATURDAY) d = d.plusDays(1);
        return d;
    }

    /** A weekend move-out consultation; its breakdown on the desk carries the peak and totals the quoted estimate. */
    private void weekendBreakdownMatches(String phone, int ahead, boolean rate) {
        // A quote service is booked only while consult-first is on.
        Bk.setting("consult_first", "true");
        Bk.Customer c = Bk.customer(app, phone);
        Map<String, Object> body = new java.util.HashMap<>(Map.of("service_code", "move_out", "address_id", c.address().toString(),
                "visit_date", saturdayFrom(ahead).toString(), "start_hour", 8, "visit_notes", Map.of()));
        body.put("answers", Common.JSON.readValue(QuoteChatTest.MOVE_ANSWERS, Map.class));
        Common.Res booked = call(app, "POST", "/v1/bookings", c.token(), body);
        assertEquals(200, booked.status(), "quote request: " + booked);
        long estimate = booked.body().get("estimate").asLong();
        Common.Res detail = call(app, "GET", "/v1/admin/bookings/" + booked.str("id"), Bk.admin(), null);
        assertEquals(200, detail.status(), "booking detail: " + detail);
        JsonNode breakdown = detail.body().get("estimate_breakdown");
        if (rate) assertTrue(breakdown.path("peak_bps").asLong(0) > 0, "weekend rate missing: " + breakdown);
        assertTrue(breakdown.path("peak").asLong(0) > 0, "weekend peak line missing: " + breakdown);
        assertEquals(estimate, breakdown.path("total").asLong(-1), "breakdown must equal the quoted estimate: " + breakdown);
    }

    /** rust: tests/booking_breakdown.rs. */
    @Test
    void weekendBookingBreakdownTotalEqualsItsEstimate() { weekendBreakdownMatches("010-5400-0042", 3, true); }

    /** rust: tests/quote_desk_estimate.rs. */
    @Test
    void breakdownIncludesTheSlotPeakSoItMatchesTheBookingTotal() { weekendBreakdownMatches("010-5400-0043", 1, false); }

    /** rust: tests/ops_alerts.rs::dashboard_and_status_page_show_the_flow_figures. */
    @Test
    void dashboardAndStatusPageShowTheFlowFigures() {
        UUID u = (UUID) Common.one("INSERT INTO users (phone, name) VALUES ('01080000006', 'kpi') RETURNING id");
        UUID id = (UUID) Common.one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount)
                VALUES ('DASH-1', $1, 'studio', '{}'::jsonb, '11680', '2026-03-15', 10, 2, 50000, 50000, 0) RETURNING id""", u);
        Common.exec("UPDATE bookings SET accepted_at = created_at + interval '3 hours' WHERE id = $1", id);
        String admin = Bk.admin();
        Common.Res dash = call(app, "GET", "/v1/admin/dashboard", admin, null);
        assertEquals(200, dash.status(), dash.toString());
        assertEquals(3.0, dash.body().get("flow").get("median_hours_to_assign").asDouble(), dash.toString());
        assertEquals(0, dash.body().get("flow").get("unassigned_over_24h").asLong());
        assertTrue(dash.body().get("flow").get("no_show_by_service").isArray());
        Common.Res status = call(app, "GET", "/v1/admin/ops/status", admin, null);
        assertEquals(200, status.status(), status.toString());
        assertEquals(3.0, status.body().get("flow").get("median_hours_to_assign").asDouble(), status.toString());
        assertEquals(0, status.body().get("flow").get("unassigned_over_24h").asLong());
    }
}
