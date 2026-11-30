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
 * feature.developer_guard (M0.2): off keeps the old rules; on moves developer settings to the owner with a step-up,
 * queues a consultant's refund for an admin (approve with a step-up, once; or reject), and keeps admin accounts and
 * admin codes with the developer. Runs against the fake Toss API like CancelRefundTossAppTest.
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
            Features.set(app.db, Features.DEVELOPER_GUARD, false);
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
        Features.set(app.db, Features.DEVELOPER_GUARD, true);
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
        assertEquals(200, post("/v1/admin/refund-requests/" + request + "/reject", admin.token(), null).status());
        assertEquals("rejected", state(request));
        assertEquals("refund_request_closed", post("/v1/admin/refund-requests/" + request + "/approve", admin.token(), null, "x-step-up", admin.stepup()).code());
        assertEquals(0, refunded(id));
        assertTrue(toss.callsOf("cancel").isEmpty());
    }

    @Test
    void withTheGuardOffAConsultantStillRefundsAndAnAdminAlwaysDoes() throws Exception {
        UUID byAdmin = book(app.customer());
        assertEquals(200, post("/v1/admin/bookings/" + byAdmin + "/cancel", admin.token(), Map.of()).status());
        assertEquals(PRICE, refunded(byAdmin), "an admin's cancel refunds at once under the guard");

        Features.set(app.db, Features.DEVELOPER_GUARD, false);
        UUID id = book(app.customer());
        Res r = post("/v1/admin/bookings/" + id + "/cancel", app.staffToken("consultant"), Map.of());
        assertEquals(200, r.status(), r.toString());
        assertEquals(PRICE, refunded(id), "the old rule while the switch is off");
        assertEquals(0, app.count("SELECT count(*) FROM refund_requests WHERE booking_id = $1", id));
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
        for (Object c : (List<?>) setup.at("integrations")) assertEquals(false, Json.at(c, "can_test"), "admins run no tests under the guard");

        // Maintenance is the developer's; the alert thresholds of the same group stay with the admins.
        assertEquals(403, app.call("PUT", "/v1/admin/settings/ops", admin.token(), Json.obj("values", Json.obj("maintenance_on", false)),
                "x-step-up", admin.stepup()).status());
        assertEquals(200, app.call("PUT", "/v1/admin/settings/ops", admin.token(), Json.obj("values", Json.obj("disk_low_pct", 10L))).status());
    }

    @Test
    void onlyTheDeveloperSwitchesFeatures() throws Exception {
        Res view = app.call("GET", "/v1/admin/features", admin.token(), null);
        assertEquals(true, view.at("features", "developer_guard"));
        assertEquals(false, view.at("viewer_is_developer"));
        assertEquals(true, app.call("GET", "/v1/admin/features", owner.token(), null).at("viewer_is_developer"));
        String path = "/v1/admin/features/" + Features.DEVELOPER_GUARD;
        assertEquals(403, app.call("PUT", path, admin.token(), Json.obj("on", false), "x-step-up", admin.stepup()).status());
        assertEquals(404, app.call("PUT", "/v1/admin/features/nope", owner.token(), Json.obj("on", true), "x-step-up", owner.stepup()).status());
        Res off = app.call("PUT", path, owner.token(), Json.obj("on", false), "x-step-up", owner.stepup());
        assertEquals(200, off.status(), off.toString());
        assertFalse(Features.on(app.db, Features.DEVELOPER_GUARD));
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
    }
}
