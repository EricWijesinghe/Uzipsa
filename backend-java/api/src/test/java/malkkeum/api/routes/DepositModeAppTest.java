package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Owner setting deposit_mode (운영 규칙) through the whole app in dev mode: full (the default) asks for the whole price;
 * percent asks for deposit_percent now and the 잔금 after the work, with a coupon off the 잔금 first, points on the 잔금
 * only, the cancel policy on what was paid, the 잔금 card after completion and the finance split by payment kind.
 */
class DepositModeAppTest {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final long PRICE = 300_000;
    private static MoneyApp app;
    private static MoneyApp.Staff admin;
    private static String consultant;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        admin = app.staff("admin");
        consultant = app.staffToken("consultant");
        // Free 3+ days ahead, half of what was paid after that.
        app.db.sql("""
                INSERT INTO settings (key, value) VALUES ('cancel_policy', '{"tiers": [{"min_days": 3, "percent": 0}, {"min_days": -100, "percent": 50}],
                  "min_fee": 0, "reschedule_min_days": 2}'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value""").update();
    }

    @AfterEach
    void fullAgain() {
        if (app != null) app.db.sql("DELETE FROM settings WHERE key IN ('reg.deposit_mode', 'reg.deposit_percent')").update();
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    private static Res setMode(String mode, long percent) throws Exception {
        return app.call("PUT", "/v1/admin/settings/business", admin.token(), Json.obj("values", Json.obj("deposit_mode", mode, "deposit_percent", percent)));
    }

    /** An open consultation request (status 0, not priced yet) with its customer chat, visit {@code days} out at 10:00. */
    private static UUID consultation(UUID user, int days) {
        String number = "DM" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L);
        UUID id = Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 10, 0) RETURNING id""",
                number, user, MoneyApp.SERVICE, LocalDate.now(KST).plusDays(days)).query(UUID.class).single();
        Sql.on(app.db, "INSERT INTO chat_threads (audience, user_id, booking_id, topic) VALUES ('customer', $1, $2, 'booking')", user, id).update();
        return id;
    }

    private static Map<?, ?> sendQuote(UUID booking) throws Exception {
        Res r = app.call("POST", "/v1/admin/bookings/" + booking + "/send-quote", consultant, Json.obj("final_price", PRICE));
        assertEquals(200, r.status(), r.toString());
        return (Map<?, ?>) r.at("body");
    }

    private static Short percentOf(UUID booking) {
        return Sql.on(app.db, "SELECT deposit_percent FROM bookings WHERE id = $1", booking).query((rs, n) -> Optional.ofNullable(BookingRow.short2(rs, 1))).single().orElse(null);
    }

    private static long[] money(UUID booking) {
        return Sql.on(app.db, "SELECT deposit, discount, paid_amount FROM bookings WHERE id = $1", booking)
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)}).single();
    }

    private static List<String> payments(UUID booking) {
        return Sql.on(app.db, "SELECT kind || ':' || amount || ':' || refunded_amount FROM payments WHERE booking_id = $1 ORDER BY created_at", booking)
                .query(String.class).list();
    }

    /** System lines of the customer chat, oldest first, as {@code code} or {@code code:amount}. */
    private static List<String> systemLines(UUID booking) {
        return Sql.on(app.db, """
                SELECT m.body->>'code' || COALESCE(':' || (m.body->'params'->>'amount'), '') FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
                 WHERE t.booking_id = $1 AND m.kind = 'system' ORDER BY m.created_at, m.id""", booking).query(String.class).list();
    }

    private static Res payDeposit(Customer c, UUID booking, long due, Long points) throws Exception {
        Map<String, Object> body = Json.obj("kind", "deposit", "booking_id", booking.toString(), "method", "card", "expected_deposit", due,
                "expected_final_price", PRICE, "expected_quote_message_id", app.quoteMessage(booking));
        if (points != null) body.put("points", points);
        Res intent = app.call("POST", "/v1/checkouts", c.token(), body);
        if (intent.status() != 200) return intent;
        assertEquals(due, intent.at("amount"));
        return app.call("POST", "/v1/checkouts/" + intent.at("id") + "/confirm", c.token(), Json.obj("payment_id", "dev:card"));
    }

    private static UUID coupon(Customer c, long amount) {
        return Sql.on(app.db, "INSERT INTO coupons (user_id, name, amount, expires_at) VALUES ($1, 'dm', $2, now() + interval '30 days') RETURNING id",
                c.id(), amount).query(UUID.class).single();
    }

    private static Res pickCoupon(Customer c, UUID booking, UUID coupon) throws Exception {
        return app.call("POST", "/v1/bookings/" + booking + "/coupon", c.token(), Json.obj("coupon_id", coupon == null ? null : coupon.toString()));
    }

    @Test
    void theSettingIsFullByDefaultAndTakesOnlyItsWordsAndAShareFrom1To100() throws Exception {
        Res group = app.call("GET", "/v1/admin/settings/business", admin.token(), null);
        assertEquals(200, group.status(), group.toString());
        Map<String, Map<?, ?>> items = new java.util.HashMap<>();
        for (Object i : (List<?>) group.at("items")) items.put((String) ((Map<?, ?>) i).get("key"), (Map<?, ?>) i);
        assertEquals("full", items.get("deposit_mode").get("value"));
        assertEquals(List.of("full", "percent"), items.get("deposit_mode").get("choices"));
        assertEquals(10L, items.get("deposit_percent").get("value"));
        assertEquals(1L, items.get("deposit_percent").get("min"));
        assertEquals(100L, items.get("deposit_percent").get("max"));
        assertEquals("invalid_choice", setMode("half", 10).code());
        assertEquals("out_of_range", setMode("percent", 0).code());
        assertEquals("out_of_range", setMode("percent", 101).code());
        assertEquals(200, setMode("percent", 20).status());
    }

    @Test
    void fullModeAsksForTheWholePriceAsToday() throws Exception {
        Customer c = app.customer();
        UUID b = consultation(c.id(), 7);
        Map<?, ?> card = sendQuote(b);
        assertEquals(PRICE, card.get("deposit"));
        assertEquals(0L, card.get("balance"));
        assertEquals(true, card.get("full"));
        assertNull(percentOf(b));
        UUID cp = coupon(c, 20_000);
        assertEquals(200, pickCoupon(c, b, cp).status());
        assertEquals(PRICE - 20_000, money(b)[0], "the coupon comes off the one payment");
        assertEquals("paid", payDeposit(c, b, PRICE - 20_000, null).at("status"));
        assertEquals(List.of("full:280000:0"), payments(b));
        assertEquals(true, app.booking(b)[2], "nothing to collect after the work");
    }

    @Test
    void percentModeTakesTheDepositNowAndAsksForTheBalanceAfterTheWork() throws Exception {
        assertEquals(200, setMode("percent", 10).status());
        Customer c = app.customer();
        UUID b = consultation(c.id(), 7);
        Map<?, ?> card = sendQuote(b);
        assertEquals(30_000L, card.get("deposit"));
        assertEquals(270_000L, card.get("balance"));
        assertEquals(false, card.get("full"));
        assertEquals((short) 10, percentOf(b));

        Res paid = payDeposit(c, b, 30_000, null);
        assertEquals("paid", paid.at("status"), paid.toString());
        Object[] row = app.booking(b);
        assertEquals(1, row[0], "confirmed by the deposit");
        assertEquals(30_000L, row[1]);
        assertEquals(false, row[2], "the 잔금 is still open");
        assertEquals(List.of("deposit:30000:0"), payments(b));
        assertTrue(systemLines(b).contains("deposit_paid:30000"), systemLines(b).toString());
        Res early = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "balance", "booking_id", b.toString(), "method", "card"));
        assertEquals("balance_not_due", early.code(), "no 잔금 before the work is done");

        // The visit was yesterday and had no partner: the next-day pass completes it and the 잔금 request goes out.
        Sql.on(app.db, "UPDATE bookings SET visit_date = $2 WHERE id = $1", b, LocalDate.now(KST).minusDays(1)).update();
        assertTrue(app.bean(Consult.class).autoCompleteVisits() >= 1);
        assertEquals(3, app.booking(b)[0]);
        assertTrue(systemLines(b).contains("balance_due:270000"), systemLines(b).toString());
        assertEquals(1L, app.count("SELECT count(*) FROM notifications WHERE owner_role = 'customer' AND owner_id = $1 AND kind = 'booking.balance_due'", c.id()));
        Object params = SerdeJson.parse(Sql.on(app.db, """
                SELECT m.body->'params' FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id WHERE t.booking_id = $1 AND m.body->>'code' = 'balance_due'""", b)
                .query(String.class).single());
        assertEquals(b.toString(), Json.at(params, "booking_id"), "the card knows which booking to pay");

        Res intent = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "balance", "booking_id", b.toString(), "method", "card"));
        assertEquals(270_000L, intent.at("amount"), intent.toString());
        Res done = app.call("POST", "/v1/checkouts/" + intent.at("id") + "/confirm", c.token(), Json.obj("payment_id", "dev:card"));
        assertEquals("paid", done.at("status"), done.toString());
        row = app.booking(b);
        assertEquals(PRICE, row[1]);
        assertEquals(true, row[2]);
        assertEquals(List.of("deposit:30000:0", "balance:270000:0"), payments(b));
        List<String> lines = systemLines(b);
        assertEquals("balance_paid:270000", lines.get(lines.size() - 1));

        String today = LocalDate.now(KST).toString();
        Res summary = app.call("GET", "/v1/admin/finance/summary?period=custom&from=" + today + "&to=" + today, admin.token(), null);
        assertEquals(200, summary.status(), summary.toString());
        Map<String, Long> kinds = new java.util.HashMap<>();
        for (Object k : (List<?>) summary.at("payment_kinds")) kinds.put((String) ((Map<?, ?>) k).get("kind"), (Long) ((Map<?, ?>) k).get("amount"));
        assertTrue(kinds.get("deposit") >= 30_000 && kinds.get("balance") >= 270_000, kinds.toString());
    }

    @Test
    void inPercentModeACouponComesOffTheBalanceFirst() throws Exception {
        assertEquals(200, setMode("percent", 10).status());
        Customer c = app.customer();
        UUID b = consultation(c.id(), 7);
        sendQuote(b);
        // The owner changes the share after the request was sent: the request keeps the share it was sent with.
        assertEquals(200, setMode("percent", 50).status());
        assertEquals(200, pickCoupon(c, b, coupon(c, 20_000)).status());
        assertEquals(30_000L, money(b)[0], "the deposit stays, the 잔금 drops to 250,000");
        assertEquals(200, pickCoupon(c, b, coupon(c, 280_000)).status());
        assertEquals(20_000L, money(b)[0], "only the part larger than the 잔금 lowers the deposit");
        assertEquals(200, pickCoupon(c, b, coupon(c, 20_000)).status());
        assertEquals(200, pickCoupon(c, b, null).status());
        assertEquals(30_000L, money(b)[0], "no coupon: the deposit again");
        assertEquals(200, pickCoupon(c, b, coupon(c, 20_000)).status());
        assertEquals("paid", payDeposit(c, b, 30_000, null).at("status"));
        Sql.on(app.db, "UPDATE bookings SET visit_date = $2 WHERE id = $1", b, LocalDate.now(KST).minusDays(1)).update();
        app.bean(Consult.class).autoCompleteVisits();
        assertTrue(systemLines(b).contains("balance_due:250000"), systemLines(b).toString());
    }

    @Test
    void inPercentModePointsPayTheBalanceOnly() throws Exception {
        assertEquals(200, setMode("percent", 10).status());
        Customer c = app.customer();
        UUID b = consultation(c.id(), 7);
        sendQuote(b);
        assertEquals("points_balance_only", payDeposit(c, b, 30_000, 1_000L).code());
    }

    @Test
    void cancellingAfterTheDepositAppliesThePolicyToWhatWasPaid() throws Exception {
        assertEquals(200, setMode("percent", 10).status());
        Customer c = app.customer();
        UUID soon = consultation(c.id(), 1);
        sendQuote(soon);
        assertEquals("paid", payDeposit(c, soon, 30_000, null).at("status"));
        Res preview = app.call("GET", "/v1/bookings/" + soon + "/cancel-preview", c.token(), null);
        assertEquals(30_000L, preview.at("paid"), preview.toString());
        assertEquals(15_000L, preview.at("fee"), "half of the deposit, not of the price");
        assertEquals(15_000L, preview.at("refund"));
        Res cancel = app.call("POST", "/v1/bookings/" + soon + "/cancel", c.token(), Json.obj("accepted_fee", 15_000L));
        assertEquals(200, cancel.status(), cancel.toString());
        assertEquals(List.of("deposit:30000:15000"), payments(soon));

        UUID later = consultation(c.id(), 7);
        sendQuote(later);
        assertEquals("paid", payDeposit(c, later, 30_000, null).at("status"));
        Res free = app.call("POST", "/v1/bookings/" + later + "/cancel", c.token(), Json.obj("accepted_fee", 0L));
        assertEquals(200, free.status(), free.toString());
        assertEquals(List.of("deposit:30000:30000"), payments(later), "the whole deposit back, nothing more");
        assertEquals(-1, app.booking(later)[0]);
    }

    @Test
    void termsArticle4FollowsTheMode() throws Exception {
        assertEquals(SellerRoutes.paymentTerms(false, 10), sellerText("payment_terms"), "today's text while the mode is full");
        assertEquals(200, setMode("percent", 15).status());
        assertTrue(sellerText("payment_terms").contains("확정 금액의 15%를 예약금으로"));
    }

    private static String sellerText(String field) throws Exception {
        var res = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(app.base + "/v1/public/seller-info?field=" + field)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res.statusCode());
        return res.body();
    }
}
