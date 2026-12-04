package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Design v1.9 money gaps: k08d 정책대로 자동 환불 (off: a customer's cancel waits for an admin), x07/x07a coupon kinds and
 * their giving moments, x03 결제 요청 만료 and the x03a monthly tax table with its CSV. Each refuses a consultant.
 */
class MoneyGapsAppTest {
    private static final long PRICE = 110_000;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        app.db.sql("DELETE FROM settings WHERE key = 'cancel_policy'").update();
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    private static String number() { return "MG" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L); }

    /** A confirmed booking {@code days} out, paid in full. */
    private static UUID paid(Customer c, int days) {
        UUID id = Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, paid_amount)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, 1, $5, $5, $5) RETURNING id""", number(), c.id(), MoneyApp.SERVICE,
                LocalDate.now(KST).plusDays(days), PRICE).query(UUID.class).single();
        Sql.on(app.db, "INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key) VALUES ($1, $2, 'full', 'paid', 'tosspayments', $3, $4)",
                id, PRICE, "mg-" + id, id + ":full").update();
        return id;
    }

    // ---------------------------------------------------------------- k08d

    @Test
    void withAutomaticRefundOffACustomerCancelWaitsAsOneRefundRequestAndOnlyAnAdminSetsTheSwitch() throws Exception {
        Staff admin = app.staff("admin");
        assertEquals(403, app.call("PUT", "/v1/admin/cancel-policy/auto-refund", app.staffToken("consultant"), Map.of("on", true)).status());
        Res off = app.call("PUT", "/v1/admin/cancel-policy/auto-refund", admin.token(), Map.of("on", false));
        assertEquals(200, off.status(), off.toString());
        assertEquals(false, app.call("GET", "/v1/admin/cancel-policy/auto-refund", admin.token(), null).at("on"));
        try {
            Customer c = app.customer();
            UUID b = paid(c, 7);
            Res cancel = app.call("POST", "/v1/bookings/" + b + "/cancel", c.token(), Map.of("accepted_fee", 0L));
            assertEquals(200, cancel.status(), cancel.toString());
            assertEquals(-1, app.booking(b)[0], "cancelled");
            assertEquals(0L, app.count("SELECT COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1", b), "no money moved");
            Object[] request = Sql.on(app.db, "SELECT amount, requested_by FROM refund_requests WHERE booking_id = $1 AND state = 'pending'", b)
                    .query((rs, n) -> new Object[] {rs.getObject(1), rs.getObject(2, UUID.class)}).single();
            assertEquals(null, request[0], "all of it, by the policy (a free cancel)");
            assertEquals(c.id(), request[1]);
            assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'cancel_policy.auto_refund' AND actor_id = $1", admin.id()));
        } finally {
            Features.set(app.db, Features.AUTO_REFUND, true);
        }
    }

    // ---------------------------------------------------------------- x07 / x07a

    private static Map<String, Object> kind(String name, String moment) {
        Map<String, Object> k = new HashMap<>();
        k.put("name", name);
        k.put("amount", 5_000);
        k.put("moment", moment);
        return k;
    }

    private static String create(Staff admin, Map<String, Object> body) throws Exception {
        Res r = app.call("POST", "/v1/admin/coupon-kinds", admin.token(), body);
        assertEquals(200, r.status(), r.toString());
        return (String) r.at("id");
    }

    private static long given(UUID user, String kind) {
        return app.count("SELECT count(*) FROM coupons WHERE user_id = $1 AND kind_id = $2::uuid", user, kind);
    }

    @Test
    void couponKindsAreGivenAtSignUpAfterAReviewFromABannerAndByHandEachOncePerCustomer() throws Exception {
        Staff admin = app.staff("admin");
        assertEquals(403, app.call("GET", "/v1/admin/coupon-kinds", app.staffToken("consultant"), null).status());
        assertEquals(403, app.call("POST", "/v1/admin/coupon-kinds", app.staffToken("consultant"), kind("x", "manual")).status());
        String signup = create(admin, kind("가입 축하 쿠폰", "signup"));
        String review = create(admin, kind("후기 감사 쿠폰", "review"));
        Map<String, Object> bannerBody = kind("첫 청소 쿠폰", "banner");
        bannerBody.put("valid_days", 60);
        String banner = create(admin, bannerBody);

        // 가입하면: when the name is first saved (sign-up completes).
        Customer c = app.customer();
        assertEquals(200, app.call("PATCH", "/v1/me", c.token(), Map.of("name", "김고객")).status());
        assertEquals(1, given(c.id(), signup));
        // 후기를 남기면: after the first review.
        UUID done = Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, paid_amount)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, 3, 1000, 1000) RETURNING id""", number(), c.id(), MoneyApp.SERVICE,
                LocalDate.now(KST).minusDays(1)).query(UUID.class).single();
        Res reviewed = app.call("POST", "/v1/bookings/" + done + "/review", c.token(), Map.of("rating", 5, "body", "좋아요"));
        assertEquals(200, reviewed.status(), reviewed.toString());
        assertEquals(1, given(c.id(), review));
        // 배너에서 받기: once.
        assertEquals(true, app.call("POST", "/v1/me/coupon-kinds/" + banner + "/claim", c.token(), null).at("claimed"));
        assertEquals(false, app.call("POST", "/v1/me/coupon-kinds/" + banner + "/claim", c.token(), null).at("claimed"));
        assertEquals(404, app.call("POST", "/v1/me/coupon-kinds/" + review + "/claim", c.token(), null).status(), "only a banner kind is claimed");
        assertEquals(1, given(c.id(), banner));
        // The console links a banner to the kind as coupon/<id> (the id has '-'); a scheme stays refused.
        Map<String, Object> content = new HashMap<>(Map.of("kind", "banner", "title", Map.of("ko", "첫 청소"), "body", Map.of(),
                "link", "coupon/" + banner, "sort_order", 0, "active", true));
        Res linked = app.call("POST", "/v1/admin/content", admin.token(), content);
        assertEquals(200, linked.status(), linked.toString());
        content.put("link", "javascript:alert(1)");
        assertEquals(400, app.call("POST", "/v1/admin/content", admin.token(), content).status());
        // 직접 주기: to a phone, then the same phone again gives nothing new.
        String phone = Sql.on(app.db, "SELECT phone FROM users WHERE id = $1", c.id()).query(String.class).single();
        Map<String, Object> manualBody = kind("웰컴 쿠폰팩", "manual");
        manualBody.put("phones", List.of(phone));
        Res manual = app.call("POST", "/v1/admin/coupon-kinds", admin.token(), manualBody);
        assertEquals(1L, ((Number) manual.at("issued")).longValue(), manual.toString());
        String manualId = (String) manual.at("id");
        manualBody.put("active", false);
        Res again = app.call("PUT", "/v1/admin/coupon-kinds/" + manualId, admin.token(), manualBody);
        assertEquals(List.of(200, 0L), List.of(again.status(), ((Number) again.at("issued")).longValue()), "a kind that is off gives nothing");

        Res list = app.call("GET", "/v1/admin/coupon-kinds", admin.token(), null);
        Map<?, ?> row = ((List<?>) list.body()).stream().map(Map.class::cast).filter(m -> manualId.equals(m.get("id"))).findFirst().orElseThrow();
        assertEquals(List.of(1L, 0L, false), List.of(((Number) row.get("given")).longValue(), ((Number) row.get("used")).longValue(), row.get("active")));
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'coupon_kind.create' AND target = $1", manualId));
    }

    @Test
    void aCouponKindNeedsANameAnAmountAKnownMomentAndOneExpiryNotPast() throws Exception {
        Staff admin = app.staff("admin");
        Map<String, Object> past = kind("지난 쿠폰", "manual");
        past.put("expires_on", LocalDate.now(KST).minusDays(1).toString());
        Map<String, Object> both = kind("둘 다", "manual");
        both.put("expires_on", LocalDate.now(KST).plusDays(10).toString());
        both.put("valid_days", 10);
        Map<String, Object> zero = kind("영원", "manual");
        zero.put("amount", 0);
        for (Map<String, Object> bad : List.of(past, both, zero, kind(" ", "manual"), kind("때", "birthday"))) {
            Res r = app.call("POST", "/v1/admin/coupon-kinds", admin.token(), bad);
            assertEquals(List.of(400, "invalid_coupon"), List.of(r.status(), String.valueOf(r.code())), bad.toString());
        }
    }

    // ---------------------------------------------------------------- x03 / x03a

    @Test
    void lapsedPaymentRequestsAreCountedForThePeriod() throws Exception {
        Staff admin = app.staff("admin");
        assertEquals(403, app.call("GET", "/v1/admin/finance/expired-requests", app.staffToken("consultant"), null).status());
        long before = ((Number) app.call("GET", "/v1/admin/finance/expired-requests?period=month", admin.token(), null).at("count")).longValue();
        Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, pay_due_at, cancelled_at)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, -1, 50000, now() - interval '1 hour', now())""", number(), app.customer().id(),
                MoneyApp.SERVICE, LocalDate.now(KST).plusDays(3)).update();
        long after = ((Number) app.call("GET", "/v1/admin/finance/expired-requests?period=month", admin.token(), null).at("count")).longValue();
        assertEquals(before + 1, after);
    }

    @Test
    void theTaxTableHasTwelveMonthsWithVatATenthOfSupplyAndItsCsvNeedsAStepUp() throws Exception {
        Staff admin = app.staff("admin");
        assertEquals(403, app.call("GET", "/v1/admin/finance/tax-months", app.staffToken("consultant"), null).status());
        Res before = app.call("GET", "/v1/admin/finance/tax-months", admin.token(), null);
        assertEquals(200, before.status(), before.toString());
        List<?> months = (List<?>) before.at("months");
        assertEquals(12, months.size());
        String thisMonth = LocalDate.now(KST).toString().substring(0, 7);
        Map<?, ?> first = (Map<?, ?>) months.get(0);
        assertEquals(thisMonth, first.get("month"), "newest first");
        paid(app.customer(), 10);
        Map<?, ?> now = (Map<?, ?>) ((List<?>) app.call("GET", "/v1/admin/finance/tax-months", admin.token(), null).at("months")).get(0);
        long taxable = ((Number) now.get("taxable")).longValue();
        assertEquals(PRICE, taxable - ((Number) first.get("taxable")).longValue(), "a paid booking adds its amount");
        assertEquals(taxable / 11, ((Number) now.get("vat")).longValue());
        assertEquals(taxable - taxable / 11, ((Number) now.get("supply")).longValue());

        String csv = "/v1/admin/finance/export/tax-months?month=" + thisMonth;
        assertEquals("stepup_required", app.call("GET", csv, admin.token(), null).code());
        assertEquals(400, app.call("GET", "/v1/admin/finance/export/tax-months?month=2026-13", admin.token(), null, "x-step-up", admin.stepup()).status());
        java.net.http.HttpResponse<String> file = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(app.base + csv))
                .header("authorization", "Bearer " + admin.token()).header("x-step-up", admin.stepup()).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(200, file.statusCode(), file.body());
        assertTrue(file.body().contains("과세매출(부가세포함)") && file.body().contains(thisMonth), file.body());
        assertNotNull(file.headers().firstValue("content-disposition").orElse(null));
    }
}
