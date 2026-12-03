package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The permanent developer lock: developer settings are the owner's with a step-up, an admin's own cancel asks for the
 * password, and admin accounts and admin codes stay with the developer (an action on another account needs a higher
 * rank). A consultant's refund waits for an admin (approve with a step-up, once; or reject). Runs against the fake Toss
 * API like CancelRefundTossAppTest.
 */
class DeveloperGuardAppTest {
    private static final String PROVIDER = "tosspayments_billing";
    private static final long PRICE = 50_000;
    private static MoneyApp app;
    private static FakeToss toss;
    private Staff owner;
    private Staff admin;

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
            // The owner row is single (partial unique index): leave none behind for the next class.
            app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
            app.clearToss();
            app.close();
        }
        if (toss != null) toss.close();
    }

    @BeforeEach
    void fresh() {
        toss.reset();
        app.setToss(FakeToss.card(true));
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        owner = app.staff("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", owner.id()).update();
        admin = app.staff("admin");
    }

    private static UUID book(Customer c) {
        String order = "dg-" + UUID.randomUUID().toString().replace("-", "");
        UUID id = Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, paid_amount)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, 1, $5, $5, $5) RETURNING id""",
                "DG" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), c.id(), MoneyApp.SERVICE,
                LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(10), PRICE).query(UUID.class).single();
        Sql.on(app.db, "INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key) VALUES ($1, $2, 'full', 'paid', $3, $4, $5)",
                id, PRICE, PROVIDER, order, id + ":full").update();
        toss.paid(order, PRICE);
        return id;
    }

    private static long refunded(UUID booking) {
        return app.count("SELECT COALESCE(SUM(refunded_amount), 0)::bigint FROM payments WHERE booking_id = $1", booking);
    }

    private static String state(String request) {
        return Sql.on(app.db, "SELECT state FROM refund_requests WHERE id = $1", UUID.fromString(request)).query(String.class).single();
    }

    private static Res post(String path, String token, Object body, String... headers) throws Exception {
        return app.call("POST", path, token, body, headers);
    }

    @Test
    void consultantCancelQueuesTheRefundAndOneAdminApprovalPaysItOnce() throws Exception {
        UUID id = book(app.customer());
        Staff consultant = app.staff("consultant");
        Res r = post("/v1/admin/bookings/" + id + "/cancel", consultant.token(), Map.of());
        assertEquals(200, r.status(), r.toString());
        assertEquals(-1L, ((Number) r.at("status")).longValue(), "the booking is cancelled");
        String request = (String) r.at("refund_request_id");
        assertNotNull(request, "what was paid waits as a request");
        assertEquals(0, refunded(id));
        assertTrue(toss.callsOf("cancel").isEmpty(), "a consultant moves no money");

        String path = "/v1/admin/refund-requests/" + request + "/approve";
        assertEquals(403, post(path, consultant.token(), null, "x-step-up", consultant.stepup()).status(), "consultants cannot approve");
        assertEquals("stepup_required", post(path, admin.token(), null).code(), "approval asks for the password again");
        Res ok = post(path, admin.token(), null, "x-step-up", admin.stepup());
        assertEquals(200, ok.status(), ok.toString());
        assertEquals(PRICE, refunded(id));
        assertEquals("approved", state(request));
        assertEquals(PRICE, ((Number) ok.at("refunded")).longValue());
        assertEquals(1, toss.callsOf("cancel").size(), "one provider cancel");
        assertEquals("refund_request_closed", post(path, admin.token(), null, "x-step-up", admin.stepup()).code(), "a second approval refunds nothing");
        assertEquals(1, toss.callsOf("cancel").size());

        Res list = app.call("GET", "/v1/admin/refund-requests?booking_id=" + id, admin.token(), null);
        assertEquals(200, list.status(), list.toString());
        assertEquals(1, ((List<?>) list.at("items")).size());
    }

    @Test
    void aRejectedRequestMovesNoMoney() throws Exception {
        UUID id = book(app.customer());
        Res r = post("/v1/admin/bookings/" + id + "/cancel", app.staffToken("consultant"), Json.obj("refund_amount", 10_000L));
        assertEquals(200, r.status(), r.toString());
        String request = (String) r.at("refund_request_id");
        assertEquals(10_000L, app.count("SELECT amount FROM refund_requests WHERE id = $1", UUID.fromString(request)));
        assertEquals("stepup_required", post("/v1/admin/refund-requests/" + request + "/reject", admin.token(), null).code(), "rejecting asks for the password");
        assertEquals(200, post("/v1/admin/refund-requests/" + request + "/reject", admin.token(), null, "x-step-up", admin.stepup()).status());
        assertEquals("rejected", state(request));
        assertEquals("refund_request_closed", post("/v1/admin/refund-requests/" + request + "/approve", admin.token(), null, "x-step-up", admin.stepup()).code());
        assertEquals(0, refunded(id));
        assertTrue(toss.callsOf("cancel").isEmpty());
    }

    @Test
    void anAdminRefundsAtOnceWithThePasswordAndAConsultantOnlyQueues() throws Exception {
        UUID byAdmin = book(app.customer());
        String path = "/v1/admin/bookings/" + byAdmin + "/cancel";
        assertEquals("stepup_required", post(path, admin.token(), Map.of()).code(), "an admin's own cancel asks for the password");
        assertEquals(200, post(path, admin.token(), Map.of(), "x-step-up", admin.stepup()).status());
        assertEquals(PRICE, refunded(byAdmin), "an admin's cancel refunds at once");

        UUID id = book(app.customer());
        Res r = post("/v1/admin/bookings/" + id + "/cancel", app.staffToken("consultant"), Map.of());
        assertEquals(200, r.status(), r.toString());
        assertEquals(0, refunded(id), "a consultant never refunds");
        assertEquals("pending", state((String) r.at("refund_request_id")));
    }

    @Test
    void approvalReturnsPointsAndTheCouponAsTheCancelWouldAndTellsTheCustomer() throws Exception {
        Customer c = app.customer();
        UUID full = book(c);
        UUID part = book(c);
        UUID coupon = spend(c, full, part);
        String fullReq = (String) post("/v1/admin/bookings/" + full + "/cancel", app.staffToken("consultant"), Map.of()).at("refund_request_id");
        String partReq = (String) post("/v1/admin/bookings/" + part + "/cancel", app.staffToken("consultant"), Json.obj("refund_amount", PRICE / 2))
                .at("refund_request_id");

        assertEquals(200, post("/v1/admin/refund-requests/" + partReq + "/approve", admin.token(), null, "x-step-up", admin.stepup()).status());
        assertEquals(PRICE / 2, refunded(part), "a partial request refunds at most its amount");
        assertEquals(SPENT / 2, pointsBack(part), "points back in proportion");

        Res ok = post("/v1/admin/refund-requests/" + fullReq + "/approve", admin.token(), null, "x-step-up", admin.stepup());
        assertEquals(200, ok.status(), ok.toString());
        assertEquals(PRICE, refunded(full));
        assertEquals(SPENT, pointsBack(full), "every point back on a full refund");
        assertTrue(Sql.on(app.db, "SELECT used_booking_id IS NULL FROM coupons WHERE id = $1", coupon).query(Boolean.class).single(), "the coupon back");
        assertEquals(2, app.count("SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = 'booking.refunded'", c.id()),
                "the customer hears of each refund");
        assertEquals(2, app.count("SELECT count(*) FROM audit_log WHERE action = 'refund_request.approve' AND target IN ($1, $2)", fullReq, partReq));
    }

    /** A booking a coupon paid in full has nothing to refund: a consultant's cancel gives the coupon back, as an admin's does. */
    @Test
    void aConsultantCancelOfACouponOnlyBookingGivesTheCouponBack() throws Exception {
        Customer c = app.customer();
        UUID id = couponOnly(c);
        UUID coupon = couponOn(c, id);
        Res r = post("/v1/admin/bookings/" + id + "/cancel", app.staffToken("consultant"), Map.of());
        assertEquals(200, r.status(), r.toString());
        assertEquals(null, r.at("refund_request_id"), "nothing was paid, so nothing waits for an admin");
        assertTrue(Sql.on(app.db, "SELECT used_booking_id IS NULL FROM coupons WHERE id = $1", coupon).query(Boolean.class).single(), "the coupon back");

        UUID kept = couponOnly(c);
        UUID keptCoupon = couponOn(c, kept);
        Res none = post("/v1/admin/bookings/" + kept + "/cancel", app.staffToken("consultant"), Json.obj("refund_amount", 0L));
        assertEquals(200, none.status(), none.toString());
        assertFalse(Sql.on(app.db, "SELECT used_booking_id IS NULL FROM coupons WHERE id = $1", keptCoupon).query(Boolean.class).single(),
                "a cancel with no refund keeps the coupon used, as an admin's does");
    }

    /** A confirmed booking whose coupon covered the whole price: nothing paid. */
    private static UUID couponOnly(Customer c) {
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, discount, paid_amount)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, 1, $5, $5, $5, 0) RETURNING id""",
                "DG" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), c.id(), MoneyApp.SERVICE,
                LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(10), PRICE).query(UUID.class).single();
    }

    private static UUID couponOn(Customer c, UUID booking) {
        return Sql.on(app.db, """
                INSERT INTO coupons (user_id, name, amount, expires_at, used_booking_id) VALUES ($1, 'dg', $2, now() + interval '30 days', $3) RETURNING id""",
                c.id(), PRICE, booking).query(UUID.class).single();
    }

    private static final long SPENT = 2_000;

    /** {@link #SPENT} points spent on each booking and a coupon used on {@code full}; returns the coupon. */
    private static UUID spend(Customer c, UUID full, UUID part) {
        UUID lot = UUID.randomUUID();
        Sql.on(app.db, """
                INSERT INTO points_ledger (id, user_id, kind, amount, lot_id, expires_at, idempotency_key)
                VALUES ($1, $2, 'grant', $3, $1, now() + interval '365 days', $4)""", lot, c.id(), 2 * SPENT, "dg:grant:" + lot).update();
        for (UUID b : List.of(full, part)) {
            Sql.on(app.db, "INSERT INTO points_ledger (id, user_id, kind, amount, lot_id, booking_id, idempotency_key) VALUES ($1, $2, 'spend', $3, $4, $5, $6)",
                    UUID.randomUUID(), c.id(), -SPENT, lot, b, "dg:spend:" + b).update();
        }
        return Sql.on(app.db, """
                INSERT INTO coupons (user_id, name, amount, expires_at, used_booking_id) VALUES ($1, 'dg', 5000, now() + interval '30 days', $2) RETURNING id""",
                c.id(), full).query(UUID.class).single();
    }

    private static long pointsBack(UUID booking) {
        return app.count("SELECT COALESCE(SUM(amount), 0)::bigint FROM points_ledger WHERE booking_id = $1 AND kind = 'refund'", booking);
    }

    @Test
    void aProviderFailureAfterTheClaimLeavesTheRequestApprovedAndUnpaid() throws Exception {
        UUID id = book(app.customer());
        String request = (String) post("/v1/admin/bookings/" + id + "/cancel", app.staffToken("consultant"), Map.of()).at("refund_request_id");
        toss.push("cancel", 403, Json.obj("code", "REJECT_CARD_COMPANY"));
        String path = "/v1/admin/refund-requests/" + request + "/approve";
        Res failed = post(path, admin.token(), null, "x-step-up", admin.stepup());
        assertTrue(failed.status() >= 400, failed.toString());
        assertEquals("approved", state(request), "not handed back for a blind retry");
        assertEquals(0, app.count("SELECT count(*) FROM refund_requests WHERE id = $1 AND refunded IS NOT NULL", UUID.fromString(request)));
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'refund_request.failed' AND target = $1", request));
        assertEquals("refund_request_closed", post(path, admin.token(), null, "x-step-up", admin.stepup()).code());
        assertEquals(1, toss.callsOf("cancel").size(), "the money was tried once");
        assertEquals(0, refunded(id));
    }

    @Test
    void anAdminCannotDecideTheirOwnRequest() throws Exception {
        UUID id = book(app.customer());
        UUID request = Sql.on(app.db, "INSERT INTO refund_requests (booking_id, amount, requested_by) VALUES ($1, NULL, $2) RETURNING id", id, admin.id())
                .query(UUID.class).single();
        String base = "/v1/admin/refund-requests/" + request;
        assertEquals(403, post(base + "/approve", admin.token(), null, "x-step-up", admin.stepup()).status());
        assertEquals(403, post(base + "/reject", admin.token(), null, "x-step-up", admin.stepup()).status());
        assertEquals("pending", state(request.toString()));
        assertTrue(toss.callsOf("cancel").isEmpty());
    }

    @Test
    void developerSettingsNeedTheOwnerWithAStepUp() throws Exception {
        Map<String, Object> config = Json.obj("flags", Map.of(), "maintenance", Json.obj("on", false, "message", ""));
        assertEquals(403, app.call("PUT", "/v1/admin/config", admin.token(), config, "x-step-up", admin.stepup()).status(), "an admin is not the developer");
        assertEquals("stepup_required", app.call("PUT", "/v1/admin/config", owner.token(), config).code());
        assertEquals(200, app.call("PUT", "/v1/admin/config", owner.token(), config, "x-step-up", owner.stepup()).status());

        assertEquals(403, post("/v1/admin/demo/load", admin.token(), null, "x-step-up", admin.stepup()).status());
        assertEquals(403, app.call("PUT", "/v1/admin/setup/juso", admin.token(), Map.of(), "x-step-up", admin.stepup()).status());
        assertEquals(403, post("/v1/admin/setup/juso/test", admin.token(), null).status());
        Res setup = app.call("GET", "/v1/admin/setup", admin.token(), null);
        assertEquals(200, setup.status(), setup.toString());
        for (Object c : (List<?>) setup.at("integrations")) assertEquals(false, Json.at(c, "can_test"), "admins run no tests");

        // Maintenance is the developer's; the business alerts of the same group stay with the admins.
        assertEquals(403, app.call("PUT", "/v1/admin/settings/ops", admin.token(), Json.obj("values", Json.obj("maintenance_on", false)),
                "x-step-up", admin.stepup()).status());
        assertEquals(200, app.call("PUT", "/v1/admin/settings/ops", admin.token(), Json.obj("values", Json.obj("unassigned_alert_hours", 24L))).status());
        assertEquals(403, app.call("PUT", "/v1/admin/settings/ops", admin.token(), Json.obj("values", Json.obj("disk_low_pct", 10L)),
                "x-step-up", admin.stepup()).status(), "server alerts are the developer's");
        assertEquals(200, app.call("PUT", "/v1/admin/settings/ops", owner.token(), Json.obj("values", Json.obj("maintenance_on", false)),
                "x-step-up", owner.stepup()).status(), "the developer's path");
        // Backup alerts and the cutover switches are the developer's too.
        assertEquals(403, app.call("PUT", "/v1/admin/settings/ops", admin.token(), Json.obj("values", Json.obj("backup_late_hours", 20L)),
                "x-step-up", admin.stepup()).status());
        assertEquals(403, app.call("PUT", "/v1/admin/settings/cutover", admin.token(), Json.obj("values", Json.obj("feature.cutover.brain", false)),
                "x-step-up", admin.stepup()).status());

        // A domain check is a host job: the developer's.
        Map<String, Object> job = Json.obj("kind", "domain-check", "arg", "example.com");
        assertEquals(403, post("/v1/admin/host/jobs", admin.token(), job, "x-step-up", admin.stepup(), "idempotency-key", "dg-" + UUID.randomUUID()).status());
        // A replayable route drops the body of a 403 (as Rust does), so the step-up refusal shows as the status alone.
        assertEquals(403, post("/v1/admin/host/jobs", owner.token(), job, "idempotency-key", "dg-" + UUID.randomUUID()).status());
        assertEquals(202, post("/v1/admin/host/jobs", owner.token(), job, "x-step-up", owner.stepup(), "idempotency-key", "dg-" + UUID.randomUUID()).status());
    }

    @Test
    void theStoreBuildBaselineNeedsTheOwnerWithAStepUp() throws Exception {
        String path = "/v1/admin/setup/store-build/ack";
        Map<String, Object> body = Json.obj("build_url", "https://example.com/builds/1");
        assertEquals(403, post(path, admin.token(), body, "x-step-up", admin.stepup()).status(), "an admin is not the developer");
        assertEquals("invalid_link", post(path, owner.token(), Json.obj("build_url", "http://example.com")).code(), "the input is checked first");
        assertEquals("stepup_required", post(path, owner.token(), body).code());
        Res ok = post(path, owner.token(), body, "x-step-up", owner.stepup());
        assertEquals(200, ok.status(), ok.toString());
        assertEquals("https://example.com/builds/1", ok.at("build_url"));
    }

    @Test
    void aLockedCardTakesTheUnlockAndTheSaveEachWithItsOwnPassword() throws Exception {
        app.db.sql("DELETE FROM integration_settings WHERE section = 'juso'").update();
        try {
            String path = "/v1/admin/setup/juso";
            String first = owner.stepup();
            assertEquals("invalid_input", app.call("PUT", path, owner.token(), List.of(), "x-step-up", first).code());
            assertEquals(400, app.call("PUT", path, owner.token(), Map.of(), "x-step-up", first).status(), "no key: the fields are checked");
            assertEquals(200, app.call("PUT", path, owner.token(), Json.obj("confm_key", "dg-key-1"), "x-step-up", first).status(),
                    "a refused body leaves the step-up unspent");
            assertEquals("card_locked", app.call("PUT", path, owner.token(), Json.obj("confm_key", "dg-key-2"), "x-step-up", owner.stepup()).code());
            String unlock = owner.stepup();
            assertEquals(200, post(path + "/unlock", owner.token(), null, "x-step-up", unlock).status());
            assertEquals("stepup_required", app.call("PUT", path, owner.token(), Json.obj("confm_key", "dg-key-2"), "x-step-up", unlock).code(),
                    "the unlock spent its step-up");
            assertEquals(200, app.call("PUT", path, owner.token(), Json.obj("confm_key", "dg-key-2"), "x-step-up", owner.stepup()).status());
        } finally {
            app.db.sql("DELETE FROM integration_settings WHERE section = 'juso'").update();
        }
    }

    @Test
    void onlyTheDeveloperSwitchesFeaturesAndTheLockIsNoSwitch() throws Exception {
        Res view = app.call("GET", "/v1/admin/features", admin.token(), null);
        assertEquals(null, view.at("features", "developer_guard"), "the lock is not a switch: " + view);
        assertEquals(false, view.at("viewer_is_developer"));
        assertEquals(true, app.call("GET", "/v1/admin/features", owner.token(), null).at("viewer_is_developer"));
        assertEquals(404, app.call("PUT", "/v1/admin/features/developer_guard", owner.token(), Json.obj("on", false), "x-step-up", owner.stepup()).status(),
                "not even the developer turns the lock off");
        String path = "/v1/admin/features/" + Features.LEADS;
        boolean was = Features.on(app.db, Features.LEADS);
        assertEquals(403, app.call("PUT", path, admin.token(), Json.obj("on", !was), "x-step-up", admin.stepup()).status());
        assertEquals(404, app.call("PUT", "/v1/admin/features/nope", owner.token(), Json.obj("on", true), "x-step-up", owner.stepup()).status());
        Res set = app.call("PUT", path, owner.token(), Json.obj("on", was), "x-step-up", owner.stepup());
        assertEquals(200, set.status(), set.toString());
    }

    @Test
    void theFormerConsoleClosesOnlyFromTheDeveloperHostAndReopensFromAny() throws Exception {
        String path = "/v1/admin/features/" + Features.LEGACY_ADMIN_OFF;
        Features.set(app.db, Features.LEGACY_ADMIN_OFF, false);
        try {
            assertEquals(204, app.call("GET", "/internal/legacy-admin", null, null).status(), "served while the switch is off");
            Res elsewhere = app.call("PUT", path, owner.token(), Json.obj("on", true), "x-step-up", owner.stepup(), "x-edge-site", "work");
            assertEquals("dev_host_required", elsewhere.code(), "the developer host is the self-test: " + elsewhere);
            assertFalse(Features.on(app.db, Features.LEGACY_ADMIN_OFF));
            assertEquals(403, app.call("PUT", path, admin.token(), Json.obj("on", true), "x-step-up", admin.stepup(), "x-edge-site", "dev").status(),
                    "an admin never closes it, not even on the developer host");
            Res dev = app.call("PUT", path, owner.token(), Json.obj("on", true), "x-step-up", owner.stepup(), "x-edge-site", "dev");
            assertEquals(200, dev.status(), dev.toString());
            assertEquals(true, dev.at("features", Features.LEGACY_ADMIN_OFF));
            assertEquals(404, app.call("GET", "/internal/legacy-admin", null, null).status(), "closed on every host");
            Res reopen = app.call("PUT", path, owner.token(), Json.obj("on", false), "x-step-up", owner.stepup());
            assertEquals(200, reopen.status(), "reopening needs no developer host: " + reopen);
            assertEquals(204, app.call("GET", "/internal/legacy-admin", null, null).status());
        } finally {
            Features.set(app.db, Features.LEGACY_ADMIN_OFF, false);
        }
    }

    @Test
    void afterTheSelfTestDeveloperCallsComeOnlyThroughTheDeveloperHost() throws Exception {
        String leads = "/v1/admin/features/" + Features.LEADS;
        boolean was = Features.on(app.db, Features.LEADS);
        assertEquals(200, app.call("PUT", leads, owner.token(), Json.obj("on", was), "x-step-up", owner.stepup(), "x-edge-site", "work").status(),
                "before the self-test every host takes developer calls");
        Features.set(app.db, Features.LEGACY_ADMIN_OFF, true);
        try {
            assertEquals(404, app.call("PUT", leads, owner.token(), Json.obj("on", was), "x-step-up", owner.stepup(), "x-edge-site", "work").status());
            assertEquals(404, app.call("PUT", leads, owner.token(), Json.obj("on", was), "x-step-up", owner.stepup()).status(), "no stamp is no developer host");
            assertEquals(403, app.call("PUT", leads, admin.token(), Json.obj("on", was), "x-step-up", admin.stepup(), "x-edge-site", "work").status(),
                    "a lower rank keeps its refusal off the developer host");
            assertEquals(200, app.call("GET", "/v1/admin/features", owner.token(), null, "x-edge-site", "work").status(), "the admin rank stays on every host");
            assertEquals(200, app.call("PUT", leads, owner.token(), Json.obj("on", was), "x-step-up", owner.stepup(), "x-edge-site", "dev").status());
            Res reopen = app.call("PUT", "/v1/admin/features/" + Features.LEGACY_ADMIN_OFF, owner.token(), Json.obj("on", false), "x-step-up", owner.stepup(),
                    "x-edge-site", "work");
            assertEquals(200, reopen.status(), "reopening the former console is the way back from any host: " + reopen);
            assertEquals(200, app.call("PUT", leads, owner.token(), Json.obj("on", was), "x-step-up", owner.stepup(), "x-edge-site", "work").status());
        } finally {
            Features.set(app.db, Features.LEGACY_ADMIN_OFF, false);
        }
    }

    @Test
    void adminAccountsStayWithTheDeveloper() throws Exception {
        Staff other = app.staff("admin");
        String path = "/v1/admin/staff/" + other.id() + "/active";
        assertEquals(403, post(path, admin.token(), Json.obj("active", false), "x-step-up", admin.stepup()).status(), "an admin cannot switch another off");
        assertEquals(200, post(path, owner.token(), Json.obj("active", false), "x-step-up", owner.stepup()).status());
        assertFalse(Sql.on(app.db, "SELECT active FROM staff WHERE id = $1", other.id()).query(Boolean.class).single());
        Staff consultant = app.staff("consultant");
        assertEquals(200, post("/v1/admin/staff/" + consultant.id() + "/active", admin.token(), Json.obj("active", false)).status(),
                "consultants stay with the admins");

        // An admin's code is texted to that admin's own phone, never handed to the caller.
        Res copy = post("/v1/admin/staff/" + admin.id() + "/password-reset", owner.token(), Json.obj("channel", "copy"), "x-step-up", owner.stepup());
        assertEquals("sms_required", copy.code(), copy.toString());

        UUID invited = Sql.on(app.db, """
                INSERT INTO staff (email, name, role, phone, password_hash, active) VALUES ($1, 'dg', 'admin', $2, '', FALSE) RETURNING id""",
                "dg-" + UUID.randomUUID() + "@test.local", "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L)).query(UUID.class).single();
        Res resend = post("/v1/admin/staff/" + invited + "/password-reset", owner.token(), Json.obj("channel", "copy"), "x-step-up", owner.stepup());
        assertEquals("sms_required", resend.code(), "a pending admin invite is resent by text only: " + resend);
    }

    @Test
    void accountActionsNeedAHigherRank() throws Exception {
        Staff other = app.staff("admin");
        Map<String, Object> newAdmin = Json.obj("email", "dg-" + UUID.randomUUID() + "@test.local", "name", "dg", "role", "admin", "password", "correct-horse-1");
        assertEquals(403, post("/v1/admin/staff", admin.token(), newAdmin, "x-step-up", admin.stepup()).status(), "an admin makes no admin");
        Map<String, Object> invite = Json.obj("email", "dg-" + UUID.randomUUID() + "@test.local", "name", "dg", "role", "admin", "phone", "01055551111", "channel", "copy");
        assertEquals(403, post("/v1/admin/staff/invite", admin.token(), invite, "x-step-up", admin.stepup()).status(), "nor invites one");
        assertEquals(403, post("/v1/admin/staff/" + other.id() + "/password-reset", admin.token(), Json.obj("channel", "sms"), "x-step-up", admin.stepup()).status(),
                "nor sends another admin a reset code");
        assertEquals(403, post("/v1/admin/staff/" + owner.id() + "/password-reset", admin.token(), Json.obj("channel", "sms"), "x-step-up", admin.stepup()).status(),
                "nor the developer");
        assertEquals(403, post("/v1/admin/staff/" + owner.id() + "/active", admin.token(), Json.obj("active", false), "x-step-up", admin.stepup()).status());
        assertEquals(403, post("/v1/admin/staff/" + other.id() + "/mfa/reset", admin.token(), null, "x-step-up", admin.stepup()).status());
        assertTrue(Sql.on(app.db, "SELECT active FROM staff WHERE id = $1", other.id()).query(Boolean.class).single());
        // The developer acts on admins; a consultant is below an admin.
        assertEquals(200, post("/v1/admin/staff/" + other.id() + "/mfa/reset", owner.token(), null, "x-step-up", owner.stepup()).status());
        Staff consultant = app.staff("consultant");
        assertEquals(200, post("/v1/admin/staff/" + consultant.id() + "/mfa/reset", owner.token(), null, "x-step-up", owner.stepup()).status());
    }

    @Test
    void theDeveloperRoleMovesOnlyByTransferWithTheTypedEmail() throws Exception {
        Sql.on(app.db, "UPDATE staff SET phone = $2 WHERE id = $1", owner.id(), "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L)).update();
        String email = Sql.on(app.db, "SELECT email FROM staff WHERE id = $1", admin.id()).query(String.class).single();
        assertEquals(403, post("/v1/admin/owner/transfer", admin.token(), Json.obj("to", admin.id().toString(), "confirm", email), "x-step-up", admin.stepup()).status(),
                "an admin cannot make themselves the developer");
        Res wrong = post("/v1/admin/owner/transfer", owner.token(), Json.obj("to", admin.id().toString(), "confirm", "someone@else"), "x-step-up", owner.stepup());
        assertEquals("owner_confirm_mismatch", wrong.code(), wrong.toString());
        assertTrue(Sql.on(app.db, "SELECT is_owner FROM staff WHERE id = $1", owner.id()).query(Boolean.class).single());
        Res ok = post("/v1/admin/owner/transfer", owner.token(), Json.obj("to", admin.id().toString(), "confirm", " " + email.toUpperCase(java.util.Locale.ROOT) + " "),
                "x-step-up", owner.stepup());
        assertEquals(200, ok.status(), ok.toString());
        assertTrue(Sql.on(app.db, "SELECT is_owner FROM staff WHERE id = $1", admin.id()).query(Boolean.class).single());
        assertFalse(Sql.on(app.db, "SELECT is_owner FROM staff WHERE id = $1", owner.id()).query(Boolean.class).single());
    }

    @Test
    void nobodyClaimsTheOwnerRow() throws Exception {
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        Res r = post("/v1/admin/owner/claim", admin.token(), null, "x-step-up", admin.stepup());
        assertEquals("developer_guard_on", r.code(), r.toString());
        assertEquals(0, app.count("SELECT count(*) FROM staff WHERE is_owner"));
    }
}
