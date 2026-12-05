package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The console home (GET /v1/admin/dashboard?view=home): money and health only for an admin, the console_home setting,
 * and the period math on Seoul day boundaries (a fixed day in 2001, where no other test writes rows).
 */
class DashboardHomeAppTest {
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    private static Map<?, ?> home(String token) throws Exception {
        Res r = app.call("GET", "/v1/admin/dashboard?view=home", token, null);
        assertEquals(200, r.status(), r.toString());
        return (Map<?, ?>) r.at("home");
    }

    @Test
    void moneyAndHealthAreForAdminsOnly() throws Exception {
        app.bean(DashboardHome.class).forget();
        Map<?, ?> staff = home(app.staffToken("consultant"));
        Map<?, ?> today = (Map<?, ?>) Json.at(staff, "periods", "today");
        assertNull(today.get("revenue"), staff.toString());
        assertNull(today.get("refunds"));
        assertInstanceOf(Long.class, today.get("consults"), "counts stay for every staff rank");
        assertNull(staff.get("health"));
        for (Object day : (List<?>) staff.get("daily")) assertNull(((Map<?, ?>) day).get("revenue"));
        Map<?, ?> admin = home(app.staffToken("admin"));
        assertInstanceOf(Long.class, Json.at(admin, "periods", "month", "revenue"), admin.toString());
        assertEquals(14, ((List<?>) admin.get("daily")).size());
        // The server version on the strip is the running release, the same one /health reports.
        assertEquals(Lifecycle.APP_VERSION, Json.at(admin, "health", "version"));
        assertEquals(app.call("GET", "/health", null, null).at("version"), Json.at(admin, "health", "version"));
        assertInstanceOf(Boolean.class, Json.at(admin, "health", "sms_configured"));
        // The plain dashboard (the sidebar badge) has no home block.
        Res plain = app.call("GET", "/v1/admin/dashboard", app.staffToken("consultant"), null);
        assertFalse(((Map<?, ?>) plain.body()).containsKey("home"));
    }

    @Test
    void consoleHomeIsTheDashboardUntilTheOwnerPicksTheInbox() throws Exception {
        MoneyApp.Staff admin = app.staff("admin");
        assertEquals("dashboard", app.call("GET", "/v1/admin/dashboard", admin.token(), null).at("console_home"));
        Res bad = app.call("PUT", "/v1/admin/settings/business", admin.token(), Json.obj("values", Json.obj("console_home", "calendar")));
        assertEquals(400, bad.status(), bad.toString());
        assertEquals("invalid_choice", bad.code());
        Res ok = app.call("PUT", "/v1/admin/settings/business", admin.token(), Json.obj("values", Json.obj("console_home", "inbox")));
        assertEquals(200, ok.status(), ok.toString());
        try {
            assertEquals("inbox", app.call("GET", "/v1/admin/dashboard", app.staffToken("consultant"), null).at("console_home"));
        } finally {
            app.db.sql("DELETE FROM settings WHERE key = 'reg.console_home'").update();
        }
    }

    private static UUID user(String createdAt) {
        String phone = "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L);
        return Sql.on(app.db, "INSERT INTO users (phone, created_at) VALUES ($1, $2) RETURNING id", phone, OffsetDateTime.parse(createdAt))
                .query(UUID.class).single();
    }

    private static UUID booking(UUID user, String createdAt, int status) {
        String number = "DH" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L);
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, created_at)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', '2001-04-10', 10, $4::smallint, $5) RETURNING id""",
                number, user, MoneyApp.SERVICE, (short) status, OffsetDateTime.parse(createdAt)).query(UUID.class).single();
    }

    private static void payment(UUID booking, long amount, String createdAt) {
        Sql.on(app.db, """
                INSERT INTO payments (booking_id, amount, kind, status, provider, idempotency_key, created_at)
                VALUES ($1, $2, 'full', 'paid', 'dev', $3, $4)""", booking, amount, "dh-" + UUID.randomUUID(), OffsetDateTime.parse(createdAt)).update();
    }

    private static void payment(UUID booking, long amount, String kind, String provider, String mode, long refunded) {
        Sql.on(app.db, """
                INSERT INTO payments (booking_id, amount, kind, status, provider, provider_mode, refunded_amount, idempotency_key, created_at)
                VALUES ($1, $2, $3, 'paid', $4, $5, $6, $7, '2002-06-12T03:00:00Z')""", booking, amount, kind, provider, mode, refunded, "dh-" + UUID.randomUUID())
                .update();
    }

    @Test
    void revenueLeavesOutTipsAndTossTestPayments() {
        LocalDate today = LocalDate.of(2002, 6, 12);
        UUID b = booking(user("2002-06-12T01:00:00Z"), "2002-06-12T02:00:00Z", 1);
        payment(b, 80_000, "full", "tosspayments", "live", 30_000);
        payment(b, 5_000, "tip", "tosspayments", "live", 0);
        payment(b, 70_000, "full", "tosspayments", "test", 70_000);
        payment(b, 60_000, "full", "tosspayments", null, 0); // made with the keys saved now
        payment(b, 40_000, "full", "tosspayments_billing", null, 0);

        Map<?, ?> live = period(DashboardHome.figures(app.db, today, true, "live", "live"), "today");
        assertEquals(List.of(3L, 180_000L, 30_000L), List.of(live.get("paid"), live.get("revenue"), live.get("refunds")));
        Map<?, ?> testKeys = period(DashboardHome.figures(app.db, today, true, "test", "live"), "today");
        assertEquals(List.of(2L, 120_000L, 30_000L), List.of(testKeys.get("paid"), testKeys.get("revenue"), testKeys.get("refunds")));
    }

    private static Map<?, ?> period(Map<?, ?> home, String name) { return (Map<?, ?>) Json.at(home, "periods", name); }

    @Test
    void periodsFollowSeoulDays() {
        // 2001-03-31 is a Saturday: the week runs from Monday 03-26, the month-to-date has 31 days and February only 28.
        LocalDate today = LocalDate.of(2001, 3, 31);
        UUID u = user("2001-03-30T14:59:59Z"); // 23:59:59 on 03-30 in Seoul: yesterday
        user("2001-03-30T15:00:00Z"); // 00:00 on 03-31 in Seoul: today
        UUID paid = booking(u, "2001-03-30T15:00:00Z", 1);
        payment(paid, 50_000, "2001-03-30T15:30:00Z");
        booking(u, "2001-03-30T14:00:00Z", 0); // yesterday, not paid
        booking(u, "2001-02-28T14:59:59Z", 0); // 02-28 23:59 in Seoul: inside the previous month's 1st to 28th
        booking(u, "2001-03-19T00:00:00Z", 3); // Monday of the week before
        Map<String, Object> home = DashboardHome.figures(app.db, today, true, null, null);

        Map<?, ?> day = period(home, "today");
        assertEquals("2001-03-31", day.get("from"));
        assertEquals(1L, day.get("customers"));
        assertEquals(1L, day.get("consults"));
        assertEquals(1L, day.get("converted"));
        assertEquals(1L, day.get("paid"));
        assertEquals(50_000L, day.get("revenue"));
        Map<?, ?> yday = period(home, "yesterday");
        assertEquals(List.of("2001-03-30", 1L, 1L, 0L, 0L), List.of(yday.get("from"), yday.get("customers"), yday.get("consults"), yday.get("converted"), yday.get("revenue")));

        Map<?, ?> week = period(home, "week");
        assertEquals(List.of("2001-03-26", "2001-03-31", 2L), List.of(week.get("from"), week.get("to"), week.get("consults")));
        Map<?, ?> prevWeek = period(home, "prev_week");
        assertEquals(List.of("2001-03-19", "2001-03-24", 1L, 1L), List.of(prevWeek.get("from"), prevWeek.get("to"), prevWeek.get("consults"), prevWeek.get("converted")));

        Map<?, ?> month = period(home, "month");
        assertEquals(List.of("2001-03-01", 3L, 50_000L), List.of(month.get("from"), month.get("consults"), month.get("revenue")));
        Map<?, ?> prevMonth = period(home, "prev_month");
        assertEquals(List.of("2001-02-01", "2001-02-28", 1L), List.of(prevMonth.get("from"), prevMonth.get("to"), prevMonth.get("consults")));

        List<?> daily = (List<?>) home.get("daily");
        assertEquals(14, daily.size());
        assertEquals("2001-03-18", Json.at(daily.get(0), "date"));
        assertEquals(List.of("2001-03-31", 1L, 1L, 50_000L), List.of(Json.at(daily.get(13), "date"), Json.at(daily.get(13), "consults"),
                Json.at(daily.get(13), "paid"), Json.at(daily.get(13), "revenue")));

        Map<String, Object> staff = DashboardHome.figures(app.db, today, false, null, null);
        assertNull(period(staff, "today").get("revenue"));
        assertEquals(1L, period(staff, "today").get("paid"));
        assertNull(staff.get("health"));
    }
}
