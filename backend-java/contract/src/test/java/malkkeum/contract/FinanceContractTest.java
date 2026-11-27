package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.exec;
import static malkkeum.contract.Common.one;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** rust: tests/finance.rs — summary, partner, service, series and CSV figures match hand-computed seed rows. */
class FinanceContractTest extends PayoutSuite {
    static final String PERIOD = "/v1/admin/finance/summary?period=custom&from=2026-03-01&to=2026-03-31";

    static UUID insertBooking(UUID user, String number, long finalPrice, long discount, int status, String created) {
        // Common binds placeholders by position, so a value used twice is passed twice, in text order.
        return one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount, cancelled_at, created_at)
                VALUES ($1, $2, 'studio', '{}'::jsonb, '11680', '2026-03-15', 10, $3::smallint, $4, $5, $6,
                        CASE WHEN $7::smallint = -1 THEN $8::timestamptz + interval '1 day' END, $9::timestamptz)
                RETURNING id""", number, user, (short) status, finalPrice, finalPrice, discount, (short) status, created, created);
    }

    static void insertPayment(UUID booking, long amount, long refunded, String status, String key, String created) {
        exec("""
                INSERT INTO payments (booking_id, amount, kind, status, refunded_amount, provider, idempotency_key, created_at)
                VALUES ($1, $2, 'full', $3, $4, 'fake', $5, $6::timestamptz)""", booking, amount, status, refunded, key, created);
    }

    static void insertSettlement(UUID pro, UUID booking, long gross, long fee, String state, String payout, String paidAt, String created) {
        exec("""
                INSERT INTO settlements (pro_id, booking_id, gross, fee, net, payout_date, state, paid_at, created_at)
                VALUES ($1, $2, $3, $4, $5, $6::date, $7, $8::timestamptz, $9::timestamptz)""", pro, booking, gross, fee, gross - fee, payout, state, paidAt, created);
    }

    /** Three March bookings plus one out-of-period booking, with payments, settlements and checkouts. Returns the pro. */
    static UUID seedMarch() {
        UUID user = one("INSERT INTO users (phone, name) VALUES ('01070000001', 'fin') RETURNING id");
        UUID pro = one("INSERT INTO pros (phone, name, team_name, status) VALUES ('01070000101', 'pro', 'team', 'verified') RETURNING id");
        UUID b1 = insertBooking(user, "BKF-1", 100_000, 10_000, 3, "2026-03-05T10:00:00+09");
        insertPayment(b1, 90_000, 0, "paid", "fin-1", "2026-03-05T10:00:00+09");
        insertSettlement(pro, b1, 100_000, 20_000, "paid", "2026-03-11", "2026-03-11T12:00:00+09", "2026-03-06T09:00:00+09");
        UUID b2 = insertBooking(user, "BKF-2", 50_000, 0, -1, "2026-03-08T10:00:00+09");
        insertPayment(b2, 50_000, 50_000, "refunded", "fin-2", "2026-03-08T10:00:00+09");
        UUID b3 = insertBooking(user, "BKF-3", 200_000, 0, 3, "2026-03-20T10:00:00+09");
        insertPayment(b3, 200_000, 0, "paid", "fin-3", "2026-03-20T10:00:00+09");
        insertSettlement(pro, b3, 200_000, 40_000, "pending", "2026-03-25", null, "2026-03-21T09:00:00+09");
        UUID old = insertBooking(user, "BKF-0", 999_000, 0, 3, "2026-02-27T10:00:00+09");
        insertPayment(old, 999_000, 0, "paid", "fin-0", "2026-02-27T10:00:00+09");
        Object[][] checkouts = {{"ck-1", "card", 90_000L, "paid"}, {"ck-2", "kakaopay", 200_000L, "paid"}, {"ck-3", "card", 50_000L, "failed"}};
        for (Object[] c : checkouts) {
            exec("""
                    INSERT INTO checkouts (user_id, kind, method, amount, status, expires_at, created_at, provider_payment_id)
                    VALUES ($1, 'booking', $2, $3, $4, now() + interval '1 day', '2026-03-10T10:00:00+09', $5)""", user, c[1], c[2], c[3], c[0]);
        }
        return pro;
    }

    private String csv(String uri, String token) {
        Target.Response r = rawStaff(app, "GET", uri, token);
        assertEquals(200, r.status(), r.text());
        return r.text();
    }

    @Test
    void summaryMatchesTheSeededMarchNumbers() {
        seedMarch();
        Common.Res s = call(app, "GET", PERIOD, adminToken(), null);
        assertEquals(200, s.status(), s.toString());
        var b = s.body();
        assertEquals(3, b.get("bookings").asLong());
        assertEquals(1, b.get("cancelled").asLong());
        assertEquals(3_333, b.get("cancellation_bps").asLong());
        assertEquals(150_000, b.get("avg_order_value").asLong(), "(100k + 200k) / 2 active");
        assertEquals(10_000, b.get("discount").asLong());
        assertEquals(340_000, b.get("gross").asLong());
        assertEquals(50_000, b.get("refunds").asLong());
        assertEquals(290_000, b.get("net_revenue").asLong());
        assertEquals(60_000, b.get("platform_fee").asLong());
        assertEquals(6_000, b.get("vat_estimate").asLong());
        assertEquals(80_000, b.get("payouts").get("paid").asLong());
        assertEquals(160_000, b.get("payouts").get("pending").asLong());
        assertEquals(0, b.get("payouts").get("held").asLong());
        assertEquals("platform_fee_10pct_estimate", b.get("vat_basis").asString());
        var methods = b.get("payment_methods");
        assertEquals(2, methods.size(), "failed checkout is excluded: " + b);
        assertEquals("kakaopay", methods.get(0).get("method").asString());
        assertEquals(200_000, methods.get(0).get("amount").asLong());
        assertEquals("card", methods.get(1).get("method").asString());
        assertEquals(90_000, methods.get(1).get("amount").asLong());
    }

    @Test
    void partnerTableAndServiceTableAgreeWithTheSummary() {
        seedMarch();
        String token = adminToken();
        var p = call(app, "GET", "/v1/admin/finance/partners?period=custom&from=2026-03-01&to=2026-03-31", token, null).body().get(0);
        assertEquals("pro", p.get("name").asString());
        assertEquals(2, p.get("jobs").asLong());
        assertEquals(300_000, p.get("settled_gross").asLong());
        assertEquals(60_000, p.get("fee").asLong());
        assertEquals(240_000, p.get("net").asLong());
        assertEquals(80_000, p.get("paid").asLong());
        assertEquals(160_000, p.get("pending").asLong());
        var services = call(app, "GET", "/v1/admin/finance/services?period=custom&from=2026-03-01&to=2026-03-31", token, null).body();
        assertEquals("studio", services.get(0).get("service_code").asString());
        assertEquals(340_000, services.get(0).get("gross").asLong());
        assertEquals(290_000, services.get(0).get("net_revenue").asLong());
    }

    @Test
    void seriesShapesAndGrainValidation() {
        seedMarch();
        String token = adminToken();
        Common.Res days = call(app, "GET", "/v1/admin/finance/series?grain=day&days=30", token, null);
        assertEquals(200, days.status(), days.toString());
        assertEquals(30, days.body().size());
        assertEquals(12, call(app, "GET", "/v1/admin/finance/series?grain=week", token, null).body().size());
        assertEquals(12, call(app, "GET", "/v1/admin/finance/series?grain=month", token, null).body().size());
        assertEquals(400, call(app, "GET", "/v1/admin/finance/series?grain=year", token, null).status());
    }

    @Test
    void exportsAreBomCsvWithGuardedCellsAndAdminOnly() {
        seedMarch();
        String token = adminToken();
        String uri = "/v1/admin/finance/export/monthly?period=custom&from=2026-03-01&to=2026-03-31";
        Target.Response resp = rawStaff(app, "GET", uri, token);
        assertEquals(200, resp.status());
        assertEquals("text/csv; charset=utf-8", resp.header("content-type"));
        String text = resp.text();
        assertTrue(text.startsWith("﻿"), "BOM first");
        List<String> lines = text.substring(1).lines().toList();
        assertEquals(11, lines.get(0).split(",").length);
        assertEquals("2026-03,3,1,340000,50000,290000,60000,6000,80000,160000,0", lines.get(1));
        assertTrue(lines.get(lines.size() - 1).startsWith("합계,"));
        // A consultant (staff, not owner) may not export, and the summary carries payouts so it is admin-only too.
        String consultant = Common.issueAccess(UUID.randomUUID(), "staff_consultant", 0);
        assertEquals(403, call(app, "GET", uri, consultant, null).status());
        assertEquals(403, call(app, "GET", PERIOD, consultant, null).status());
    }

    @Test
    void consultantCannotReadPayoutSeries() {
        seedMarch();
        String consultant = Common.issueAccess(UUID.randomUUID(), "staff_consultant", 0);
        for (String uri : List.of("/v1/admin/finance/series?grain=week", "/v1/admin/finance/partners?period=custom&from=2026-03-01&to=2026-03-31",
                "/v1/admin/finance/services?period=custom&from=2026-03-01&to=2026-03-31", "/v1/admin/settlements")) {
            assertEquals(403, call(app, "GET", uri, consultant, null).status(), uri);
        }
    }

    @Test
    void heldSettlementsStayOutOfFeeVatAndSummary() {
        UUID pro = seedMarch();
        UUID user = one("SELECT user_id FROM bookings WHERE number = 'BKF-1'");
        UUID held = insertBooking(user, "BKF-4", 100_000, 0, 3, "2026-03-22T10:00:00+09");
        insertSettlement(pro, held, 100_000, 30_000, "held", "2026-03-25", null, "2026-03-22T12:00:00+09");
        String token = adminToken();
        var s = call(app, "GET", PERIOD, token, null).body();
        assertEquals(60_000, s.get("platform_fee").asLong(), "held fee is not earned yet");
        assertEquals(6_000, s.get("vat_estimate").asLong());
        assertEquals(70_000, s.get("payouts").get("held").asLong());
        String vat = csv("/v1/admin/finance/export/vat?year=2026&quarter=1", token);
        assertTrue(vat.lines().anyMatch(l -> l.equals("플랫폼수수료(과세표준 추정),0,60000")), vat);
        assertTrue(vat.lines().anyMatch(l -> l.equals("부가세 추정(수수료의 10%),0,6000")), vat);
        assertTrue(vat.lines().anyMatch(l -> l.equals("환불액,0,50000")), vat);
    }

    /** /v1/admin/dashboard belongs to admin.rs (another slice); these cases assert once that route is in the build. */
    private void assumeDashboard(String token) {
        assumeTrue(call(app, "GET", "/v1/admin/dashboard", token, null).status() != 404, "GET /v1/admin/dashboard not in this build");
    }

    @Test
    void dashboardRevenueMatchesTheFinanceSummary() {
        UUID user = one("INSERT INTO users (phone, name) VALUES ('01070000002', 'recent') RETURNING id");
        String recent = OffsetDateTime.now(ZoneOffset.UTC).minusDays(1).toString();
        UUID b = insertBooking(user, "BKD-1", 80_000, 0, 3, recent);
        insertPayment(b, 80_000, 10_000, "partially_refunded", "dash-1", recent);
        LocalDate today = LocalDate.now(ZoneOffset.ofHours(9));
        String token = adminToken();
        var s = call(app, "GET", "/v1/admin/finance/summary?period=custom&from=" + today.minusDays(29) + "&to=" + today, token, null).body();
        assertEquals(70_000, s.get("net_revenue").asLong());
        assumeDashboard(token);
        var dash = call(app, "GET", "/v1/admin/dashboard", token, null).body();
        assertEquals(70_000, dash.get("revenue_30d").asLong());
    }

    @Test
    void dashboardRefundDatedByCancelDayCountsInTheWindow() {
        UUID user = one("INSERT INTO users (phone, name) VALUES ('01070000003', 'refund') RETURNING id");
        String paid = OffsetDateTime.now(ZoneOffset.UTC).minusDays(40).toString();
        String cancelled = OffsetDateTime.now(ZoneOffset.UTC).minusDays(1).toString();
        UUID b = insertBooking(user, "BKD-2", 80_000, 0, -1, paid);
        insertPayment(b, 80_000, 80_000, "refunded", "dash-2", paid);
        exec("UPDATE bookings SET cancelled_at = $1::timestamptz WHERE id = $2", cancelled, b);
        LocalDate today = LocalDate.now(ZoneOffset.ofHours(9));
        String token = adminToken();
        var s = call(app, "GET", "/v1/admin/finance/summary?period=custom&from=" + today.minusDays(29) + "&to=" + today, token, null).body();
        assertEquals(-80_000, s.get("net_revenue").asLong());
        assumeDashboard(token);
        assertEquals(-80_000, call(app, "GET", "/v1/admin/dashboard", token, null).body().get("revenue_30d").asLong());
    }

    @Test
    void partnerEarningsShowTheNextPayoutAndHideFromMembers() {
        UUID pro = seedMarch();
        String token = Common.issueAccess(pro, "pro", 0);
        Common.Res e = call(app, "GET", "/v1/partner/earnings?grain=month", token, null);
        assertEquals(200, e.status(), e.toString());
        // Compared as JSON values, as the Rust test does (both servers' sign_json layer writes keys sorted).
        assertEquals(Common.JSON.readTree("{\"date\":\"2026-03-25\",\"amount\":160000,\"count\":1}"), e.body().get("next_payout"));
        assertEquals(160_000, e.body().get("pending_total").asLong());
        assertEquals(80_000, e.body().get("paid_total").asLong());
        assertEquals(12, e.body().get("series").size());
        String member = Common.issueAccess(UUID.randomUUID(), "member", 0);
        assertEquals(403, call(app, "GET", "/v1/partner/earnings", member, null).status());
        assertEquals(200, call(app, "GET", "/v1/partner/earnings", token, null).status());
    }

    @Test
    void settlementsExportUsesKstMonthBoundsAndTotalsMatchRows() {
        UUID user = one("INSERT INTO users (phone, name) VALUES ('01070000002', 'kst') RETURNING id");
        // A name starting with "=" must reach the sheet as a guarded text cell, not a formula.
        UUID pro = one("INSERT INTO pros (phone, name, team_name, status) VALUES ('01070000202', '=1+1', 'team', 'verified') RETURNING id");
        Object[][] cases = {{"BKB-1", "2026-02-28T23:59:59+09", 1_000L, 100L}, {"BKB-2", "2026-03-01T00:00:00+09", 10_000L, 2_000L},
            {"BKB-4", "2026-03-31T14:59:58Z", 30_000L, 6_000L}, {"BKB-3", "2026-03-31T23:59:59+09", 20_000L, 4_000L},
            {"BKB-5", "2026-03-31T15:00:00Z", 1_000L, 100L}, {"BKB-6", "2026-04-01T00:00:00+09", 1_000L, 100L}};
        for (Object[] c : cases) {
            UUID booking = insertBooking(user, (String) c[0], (Long) c[2], 0, 3, (String) c[1]);
            insertSettlement(pro, booking, (Long) c[2], (Long) c[3], "pending", "2026-03-25", null, (String) c[1]);
        }
        String text = csv("/v1/admin/finance/export/settlements?period=custom&from=2026-03-01&to=2026-03-31", adminToken());
        List<String> lines = text.substring(1).lines().toList();
        assertEquals(5, lines.size(), "header, three March rows, total");
        assertTrue(lines.get(1).contains("BKB-2"), "earliest March row first");
        assertTrue(lines.get(3).contains("BKB-3"), "23:59:59 KST row is still March");
        assertTrue(lines.get(1).contains(",'=1+1,team,"), "formula text is guarded");
        for (String outside : List.of("BKB-1,", "BKB-5,", "BKB-6,")) assertFalse(text.contains(outside), outside + " is outside March KST");
        assertEquals("합계,,,,,,,60000,12000,48000,,,", lines.get(4));
    }
}
