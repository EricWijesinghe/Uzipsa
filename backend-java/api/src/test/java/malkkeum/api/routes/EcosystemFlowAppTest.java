package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.importer.Importer;
import malkkeum.api.importer.Source;
import malkkeum.api.jobs.Automation;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.StepUp;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * End-to-end flows across the apps on one live server: a phone order from the desk to the leader's payout row, a paid
 * payment request cancelled by the customer and by the desk (two people for the refund), and an import that can no
 * longer be undone once its system is switched over. The rank sweep over route-ranks.tsv is RouteRanksAppTest.
 * SQL stands in only where another person's step has no route here (the quote, the visit day arriving, the balance).
 */
class EcosystemFlowAppTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String STEP = StepUp.STEP_UP_HEADER;
    private static final long PRICE = 300_000;
    private static final long DEPOSIT = 50_000;
    private static final String BRAIN = Source.BRAIN.wire();
    private static final List<String> SWITCHES = List.of(Features.PHONE_ORDERS, Features.INTAKE_LINK, Features.OFFICE_MONEY, Features.TEAM_APP,
            Features.CUTOVER_TOOLS, Features.IMPORT_BRAIN);
    private static MoneyApp app;
    private static FakeToss toss;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        toss = new FakeToss();
        app.providers().withTossApi(toss.base());
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            app.clearToss();
            app.close();
        }
        if (toss != null) toss.close();
    }

    @BeforeEach
    void fresh() {
        toss.reset();
        app.setToss(FakeToss.card(true));
    }

    @AfterEach
    void reset() {
        for (String f : SWITCHES) Features.set(app.db, f, false);
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        app.db.sql("DELETE FROM settings WHERE key IN ('points_policy', 'cancel_policy', 'reg.feature.cutover.brain')").update();
        Sql.on(app.db, "DELETE FROM cutover_steps WHERE source = $1", BRAIN).update();
        CutoverRoutes.invalidate();
    }

    private static String digits() { return Long.toString(ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L)); }

    private static LocalDate today() { return LocalDate.now(SEOUL); }

    private static String str(String sql, Object... args) { return Sql.on(app.db, sql, args).query(String.class).single(); }

    private static Res stepped(Staff s, String method, String path, Object body) throws Exception { return app.call(method, path, s.token(), body, STEP, s.stepup()); }

    /** An upload of the leader's phone, as the app sends its path. */
    private static String upload(UUID pro) {
        String name = UUID.randomUUID().toString().replace("-", "") + ".jpg";
        Sql.on(app.db, "INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ('pro', $1, $2, 10)", pro, name).update();
        return "/files/" + name;
    }

    // ------------------------------------------------------------------ (1) phone order to payout

    /** A verified crew leader (20% fee) with the owner row the assignment names. */
    private static UUID leader() {
        String phone = "010" + digits();
        UUID pro = Sql.on(app.db, "INSERT INTO pros (phone, name, kind, status, fee_bps) VALUES ($1, '박팀장', 'crew', 'verified', 2000) RETURNING id", phone)
                .query(UUID.class).single();
        Sql.on(app.db, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '', $2, 'owner', 'active')", pro, phone).update();
        return pro;
    }

    private static Map<String, Object> intakeForm(String token) {
        return Json.obj("token", token, "road_address", "서울특별시 강남구 테헤란로 152", "detail", "101동 1203호", "zip_code", "06236", "district_code", "11650",
                "legal_dong_code", "1168010100", "area_pyeong", 33.25, "house_state", "occupied", "time_slot", "afternoon", "preferred_date",
                today().plusDays(2).toString(), "depositor_name", "김지은", "parking", "지하 2층", "request", "", "entry_code", "1234#",
                "pipa_version", Intake.PIPA_VERSION, "pipa_agreed", true);
    }

    @Test
    void aPhoneOrderGoesFromTheDeskToTheLeadersPayoutRow() throws Exception {
        for (String f : List.of(Features.PHONE_ORDERS, Features.INTAKE_LINK, Features.OFFICE_MONEY, Features.TEAM_APP)) Features.set(app.db, f, true);
        app.db.sql("UPDATE contracts SET active = false").update();
        Staff desk = app.staff("consultant");
        Staff admin = app.staff("admin");

        // The desk takes the call.
        Res order = app.call("POST", "/v1/admin/phone-orders", desk.token(), Json.obj("phone", "010" + digits(), "name", "김지은", "service_code", MoneyApp.SERVICE,
                "visit_date", today().plusDays(1).toString(), "start_hour", 10L, "road_address", "서울 강남구 테헤란로 1", "detail", "101동 101호",
                "area_pyeong", 32.5, "house_state", "new", "time_slot", "morning", "estimate", PRICE));
        assertEquals(201, order.status(), order.toString());
        UUID b = UUID.fromString((String) order.at("booking", "id"));
        String number = str("SELECT number FROM bookings WHERE id = $1", b);

        // The customer fills the intake link the desk texted.
        Res link = app.call("POST", "/v1/admin/bookings/" + b + "/intake-link", desk.token(), null);
        assertEquals(200, link.status(), link.toString());
        String url = (String) link.at("url");
        String token = url.substring(url.indexOf('#') + 1);
        Res filled = app.call("POST", "/v1/public/intake/submit", null, intakeForm(token));
        assertEquals(200, filled.status(), filled.toString());
        assertEquals("true", str("SELECT (intake_submitted_at IS NOT NULL)::text FROM bookings WHERE id = $1", b));

        // The quote (sent from the counselling screen) and the deposit an admin saw on the bank statement.
        Sql.on(app.db, "UPDATE bookings SET final_price = $2, deposit = $3, pay_due_at = now() + interval '48 hours' WHERE id = $1", b, PRICE, DEPOSIT).update();
        Res deposit = stepped(admin, "POST", "/v1/admin/bookings/" + b + "/deposit-confirm", Json.obj("depositor_name", "김지은"));
        assertEquals(200, deposit.status(), deposit.toString());
        assertEquals("1|50000", str("SELECT status || '|' || paid_amount FROM bookings WHERE id = $1", b));

        // The desk hands it to a team leader; the intake page closes.
        UUID me = leader();
        Res assigned = app.call("POST", "/v1/admin/bookings/" + b + "/status", desk.token(), Json.obj("status", 2L, "pro_id", me.toString()));
        assertEquals(200, assigned.status(), assigned.toString());
        assertEquals(false, app.call("POST", "/v1/public/intake", null, Json.obj("token", token)).at("editable"));

        // The visit day comes; the leader works the job from the team app.
        Sql.on(app.db, "UPDATE bookings SET visit_date = $2 WHERE id = $1", b, today()).update();
        String t = Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), me, Auth.Role.PRO);
        String job = "/v1/team/jobs/" + b;
        Res started = app.call("POST", job + "/start", t, Json.obj("client_op_id", UUID.randomUUID().toString()));
        assertEquals(200, started.status(), started.toString());
        assertEquals("started", started.at("progress"));
        String before = upload(me);
        String after = upload(me);
        assertEquals(1L, app.call("POST", job + "/photos", t, Json.obj("side", "before", "photos", List.of(before))).at("photo_counts", "before"));
        Res photos = app.call("POST", job + "/photos", t, Json.obj("side", "after", "photos", List.of(after)));
        assertEquals(1L, photos.at("photo_counts", "after"), photos.toString());
        assertEquals(1L, photos.at("photo_counts", "before"), "each side indexed once");
        Res signed = app.call("PUT", job + "/inspection", t, Json.obj("photo", upload(me), "signer_name", "김지은"));
        assertEquals(200, signed.status(), signed.toString());
        Res done = app.call("POST", job + "/complete", t, Json.obj("client_op_id", UUID.randomUUID().toString(), "before_photos", List.of(before),
                "after_photos", List.of(after), "checklist", List.of(true, true, true, true)));
        assertEquals(200, done.status(), done.toString());
        assertEquals(3L, ((Number) done.at("status")).longValue());
        assertEquals(1L, app.count("SELECT count(*) FROM settlements WHERE booking_id = $1", b), "completion opens the leader's settlement");

        // The customer pays the rest to the office account; the leader settles the day, the admin locks it.
        Sql.on(app.db, "UPDATE bookings SET paid_amount = final_price, balance_paid = TRUE WHERE id = $1", b).update();
        Res settle = app.call("POST", "/v1/team/settle", t, Json.obj("date", today().toString(),
                "items", List.of(Json.obj("booking_id", b.toString(), "collect", "office"))));
        assertEquals(200, settle.status(), settle.toString());
        assertEquals("office_collected|pending|240000", str("SELECT settle_kind || '|' || state || '|' || net FROM settlements WHERE booking_id = $1", b));
        String payable = "SELECT count(*) FROM settlements WHERE booking_id = $1 AND " + PayoutRoutes.PAYABLE;
        assertEquals(0L, app.count(payable, b), "a team leader's day is paid out only once an admin confirms it");
        Map<String, Object> day = Json.obj("pro_id", me.toString(), "date", today().toString());
        Res locked = stepped(admin, "POST", "/v1/admin/field-settles/approve", day);
        assertEquals(1L, locked.at("rows"), locked.toString());
        assertEquals(1L, app.count(payable, b), "confirmed: the next payout run takes it");

        Res pending = app.call("GET", "/v1/admin/settlements?state=pending", admin.token(), null);
        assertEquals(200, pending.status(), pending.toString());
        assertTrue(((List<?>) pending.body()).stream().anyMatch(r -> number.equals(((Map<?, ?>) r).get("number"))), "the payout list shows the job");
        Res paid = app.call("GET", "/v1/admin/settlements?state=paid", admin.token(), null);
        assertTrue(((List<?>) paid.body()).stream().noneMatch(r -> number.equals(((Map<?, ?>) r).get("number"))), "and only under its own state");
    }

    // ------------------------------------------------------------------ (2) pay now, cancel, refund

    private static final long QUOTE = 80_000;
    private static final long COUPON = 10_000;
    private static final long POINTS = 3_000;
    private static final long CHARGED = QUOTE - COUPON - POINTS;

    private static long points(Customer c) { return (Long) PointsRoutes.snapshot(app.db, c.id(), false).get("balance"); }

    private static long refunded(UUID booking) {
        return app.count("SELECT COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1", booking);
    }

    /** Points on, cancelling free 3+ days ahead, and a customer with points and a coupon. */
    private static Customer customerWithPointsAndCoupon() {
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ('points_policy', $1) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                Sql.jsonb(Json.obj("enabled", true, "earn_bps", 0L, "welcome_points", 0L, "referral_points", 0L, "expiry_days", 365L, "notify_days", 30L,
                        "max_use_bps", 10000L))).update();
        app.db.sql("""
                INSERT INTO settings (key, value) VALUES ('cancel_policy', '{"tiers": [{"min_days": 3, "percent": 0}, {"min_days": -100, "percent": 50}],
                  "min_fee": 0, "reschedule_min_days": 2}'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value""").update();
        Customer c = app.customer();
        PointsRoutes.grant(app.db, c.id(), "grant", POINTS, "flow:" + UUID.randomUUID());
        return c;
    }

    /** The customer picks the coupon on the payment request and pays now with points and the card through Toss. */
    private static UUID paidRequest(Customer c) throws Exception {
        UUID b = app.request(c.id(), QUOTE, 0, 48, 7);
        UUID coupon = Sql.on(app.db, "INSERT INTO coupons (user_id, name, amount, expires_at) VALUES ($1, 'flow', $2, now() + interval '30 days') RETURNING id",
                c.id(), COUPON).query(UUID.class).single();
        Res picked = app.call("POST", "/v1/bookings/" + b + "/coupon", c.token(), Json.obj("coupon_id", coupon.toString()));
        assertEquals(200, picked.status(), picked.toString());
        Res intent = app.call("POST", "/v1/checkouts", c.token(), Json.obj("kind", "deposit", "booking_id", b.toString(), "method", "card",
                "expected_deposit", QUOTE - COUPON, "expected_final_price", QUOTE, "expected_quote_message_id", app.quoteMessage(b), "points", POINTS));
        assertEquals(200, intent.status(), intent.toString());
        assertEquals(CHARGED, intent.at("amount"));
        assertEquals(POINTS, intent.at("points"));
        String ck = (String) intent.at("id");
        Res paid = app.call("POST", "/v1/checkouts/" + ck + "/toss-confirm", null, Json.obj("payment_key", "pk_" + ck.replace("-", ""), "amount", CHARGED));
        assertEquals("paid", paid.at("status"), paid.toString());
        assertEquals(1, app.booking(b)[0], "confirmed");
        assertEquals(0L, points(c), "the points are spent");
        assertEquals(b, Sql.on(app.db, "SELECT used_booking_id FROM coupons WHERE id = $1", coupon).query(UUID.class).single());
        return b;
    }

    private static long couponsInUse(UUID booking) { return app.count("SELECT count(*) FROM coupons WHERE used_booking_id = $1", booking); }

    @Test
    void aCustomerCancellingAPaidRequestGetsTheCardPointsAndCouponBack() throws Exception {
        Customer c = customerWithPointsAndCoupon();
        UUID b = paidRequest(c);
        Res preview = app.call("GET", "/v1/bookings/" + b + "/cancel-preview", c.token(), null);
        assertEquals(0L, preview.at("fee"), preview.toString());
        Res cancel = app.call("POST", "/v1/bookings/" + b + "/cancel", c.token(), Json.obj("accepted_fee", 0L));
        assertEquals(200, cancel.status(), cancel.toString());
        assertEquals(-1, app.booking(b)[0], "cancelled");
        assertEquals(CHARGED, refunded(b));
        assertEquals(1, toss.callsOf("cancel").size(), "one cancel at Toss");
        assertEquals(POINTS, points(c), "the points come back");
        assertEquals(0L, couponsInUse(b), "the coupon is free again");
    }

    @Test
    void aDeskCancelWaitsForASecondPersonBeforeMoneyMoves() throws Exception {
        Customer c = customerWithPointsAndCoupon();
        UUID b = paidRequest(c);
        Staff desk = app.staff("consultant");
        Res cancel = app.call("POST", "/v1/admin/bookings/" + b + "/cancel", desk.token(), Map.of());
        assertEquals(200, cancel.status(), cancel.toString());
        String request = (String) cancel.at("refund_request_id");
        assertNotNull(request, "the refund waits in the queue");
        assertEquals(0L, refunded(b));
        assertTrue(toss.callsOf("cancel").isEmpty(), "no money moved on the desk's word");
        Res queue = app.call("GET", "/v1/admin/refund-requests?state=pending&booking_id=" + b, app.staffToken("admin"), null);
        assertEquals(1, ((List<?>) queue.at("items")).size(), queue.toString());

        String approve = "/v1/admin/refund-requests/" + request + "/approve";
        assertEquals(403, stepped(desk, "POST", approve, null).status(), "a consultant cannot approve");
        // Even made an admin, the person who asked for the refund cannot approve it.
        Sql.on(app.db, "UPDATE staff SET role = 'admin' WHERE id = $1", desk.id()).update();
        Staff promoted = new Staff(desk.id(), Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), desk.id(), Auth.Role.STAFF_ADMIN));
        Res self = stepped(promoted, "POST", approve, null);
        assertEquals(403, self.status(), "two people for every refund");
        assertEquals("forbidden", self.code(), "refused as the requester, not for the step-up");
        Staff admin = app.staff("admin");
        assertEquals("stepup_required", app.call("POST", approve, admin.token(), null).code());
        Res ok = stepped(admin, "POST", approve, null);
        assertEquals(200, ok.status(), ok.toString());
        assertEquals(CHARGED, ((Number) ok.at("refunded")).longValue());
        assertEquals(CHARGED, refunded(b));
        assertEquals(1, toss.callsOf("cancel").size());
        assertEquals(POINTS, points(c), "the points come back with the refund");
        assertEquals(0L, couponsInUse(b), "and the coupon");
        assertEquals("refund_request_closed", stepped(admin, "POST", approve, null).code(), "a second approval refunds nothing");
        assertEquals(1, toss.callsOf("cancel").size());
    }

    // ------------------------------------------------------------------ (4) import, cutover, no undo

    private static Staff developer() {
        Staff dev = app.staff("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", dev.id()).update();
        return dev;
    }

    /** The brain fixture in its own schema of the test database, read over JDBC like the import job's MySQL copy. */
    private static Connection brainSource(String schema) throws Exception {
        TestDb t = TestDb.open("j7a_money").orElseThrow();
        Connection c = Db.connect(Db.target(t.url(), new Config.DbSettings(1, 30_000, 60_000, 500)));
        try (Statement st = c.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            st.execute("CREATE SCHEMA " + schema);
        }
        c.setSchema(schema);
        String sql;
        try (InputStream in = EcosystemFlowAppTest.class.getResourceAsStream("/import/brain.sql")) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String body = sql.lines().filter(l -> !l.startsWith("--")).reduce("", (a, x) -> a + x + "\n");
        try (Statement st = c.createStatement()) {
            for (String s : body.split(";\\s*\n")) if (!s.isBlank()) st.execute(s.trim());
        }
        return c;
    }

    @Test
    void anImportCannotBeUndoneOnceItsSystemIsSwitchedOver() throws Exception {
        Features.set(app.db, Features.IMPORT_BRAIN, true);
        Staff d = developer();
        Staff owner = app.staff("admin");
        String cut = "/v1/admin/cutover/" + BRAIN;
        assertEquals(200, stepped(d, "PUT", cut + "/steps/announce", Json.obj("done", true)).status());
        assertEquals(200, stepped(d, "PUT", cut + "/steps/freeze", Json.obj("done", true)).status());

        // The final import after the freeze (the dump staged by the import job; the dry run, approval and commit as the routes run them).
        Importer importer = new Importer(app.db, app.bean(TransactionTemplate.class));
        String schema = "src_brain_flow";
        UUID batch;
        try (Connection src = brainSource(schema)) {
            batch = importer.stage(Source.BRAIN, src, null, "cd".repeat(32), null, d.id());
            Map<String, Object> view = importer.dryRun(batch, MoneyApp.SERVICE, Map.of(), d.id());
            importer.approve(batch, (String) view.get("report_hash"), d.id());
            assertEquals("committed", importer.commit(batch, Map.of(), d.id()).get("state"));
        } finally {
            app.db.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
        }
        String hash = (String) importer.view(batch).get("report_hash");
        assertTrue(app.count("SELECT count(*) FROM import_log WHERE batch_id = $1 AND dst_table = 'bookings'", batch) > 0, "the import brought bookings");

        Features.set(app.db, Features.CUTOVER_TOOLS, true);
        Res signed = stepped(owner, "POST", cut + "/sign-off", Json.obj("batch_id", batch.toString(), "report_hash", hash));
        assertEquals(200, signed.status(), signed.toString());
        Res flipped = stepped(d, "POST", cut + "/flip", null);
        assertEquals(200, flipped.status(), flipped.toString());

        String revert = "/v1/admin/import/batches/" + batch + "/revert";
        Res refused = stepped(d, "POST", revert, null);
        assertEquals(409, refused.status(), refused.toString());
        assertEquals("import_revert_after_cutover", refused.code());
        assertEquals("committed", importer.view(batch).get("state"), "the refused undo changed nothing");

        // The kill switch goes off first; only then can the developer take the import back.
        Res off = stepped(d, "PUT", "/v1/admin/settings/cutover", Json.obj("values", Json.obj(Automation.cutoverKey(BRAIN), false)));
        assertEquals(200, off.status(), off.toString());
        Res undone = stepped(d, "POST", revert, null);
        assertEquals(200, undone.status(), undone.toString());
        assertEquals("reverted", undone.at("state"));
    }
}
