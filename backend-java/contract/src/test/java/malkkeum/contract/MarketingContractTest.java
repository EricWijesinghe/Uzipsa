package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/marketing_db.rs, the HTTP cases — campaigns are admin-only and tests go to the owner phone only, a retried
 * send replays one campaign, the funnel and cohorts, and the event platform allowlist. The job passes of that file are
 * the api module's MarketingDbTest. The funnel's booking is written with SQL (the booking routes are another slice's):
 * a confirmed visit three days out with its paid full payment, which is what POST /v1/bookings leaves behind.
 */
class MarketingContractTest extends OpsConsoleSuite {
    @Test
    void campaignsAreAdminOnlyAndTestsGoToTheOwnerPhoneOnly() {
        assertEquals(403, call(app, "GET", "/v1/admin/campaigns", staff("staff_consultant"), null).status(), "consultants cannot see campaigns");
        String admin = staff("staff_admin");
        assertEquals(400, call(app, "POST", "/v1/admin/campaigns/test", admin, test("010-9999-0000")).status(), "no owner phone set: refused");
        Common.exec("INSERT INTO settings (key, value) VALUES ('ops_alerts', CAST($1 AS jsonb)) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                "{\"rules\":{},\"quiet_start\":22,\"quiet_end\":7,\"alert_phone\":\"01012345678\"}");
        assertEquals(400, call(app, "POST", "/v1/admin/campaigns/test", admin, test("010-9999-0000")).status(), "someone else's number is refused");
        Common.Res b = call(app, "POST", "/v1/admin/campaigns/test", admin, test("010-1234-5678"));
        assertEquals(200, b.status(), "the owner's own phone gets the test: " + b);
    }

    private static Map<String, Object> test(String phone) { return Map.of("phone", phone, "body", "테스트 문구", "optout_number", "080-123-4567"); }

    @Test
    void aRetriedSendReplaysOneScheduledCampaign() {
        String admin = staff("staff_admin");
        Map<String, Object> schedule = new HashMap<>();
        schedule.put("at", null);
        Map<String, Object> body = Map.of("name", "주말 할인", "channel", "push", "title", "주말 할인", "body", "이번 주말 10% 할인", "audience", List.of(),
                "schedule", schedule);
        Common.Res first = send("POST", "/v1/admin/campaigns", admin, stepupOf(admin), "cm-send-1", body);
        assertEquals(200, first.status(), first.toString());
        assertEquals("scheduled", first.str("status"), "create and schedule are one call");
        Common.Res again = send("POST", "/v1/admin/campaigns", admin, stepupOf(admin), "cm-send-1", body);
        assertEquals(200, again.status(), again.toString());
        assertEquals(first.str("id"), again.str("id"), "the retry replays the first campaign");
        assertEquals(1L, Common.count("SELECT count(*) FROM campaigns"), "no second campaign to send twice");
    }

    @Test
    void funnelAndCohortsCountInstallsSignupsAndBookings() {
        String buyer = Common.login(app, "010-5400-0007", "customer")[1];
        Common.login(app, "010-5400-0008", "customer");
        assertEquals(200, call(app, "POST", "/v1/events", null,
                Map.of("anon_id", UUID.randomUUID().toString(), "events", List.of(Map.of("name", "app_open", "platform", "android")))).status());
        assertEquals(200, call(app, "POST", "/v1/events", null,
                Map.of("anon_id", UUID.randomUUID().toString(), "events", List.of(Map.of("name", "quote_view", "screen", "quote")))).status());
        UUID booking = Common.one("INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, paid_amount) "
                + "VALUES ('MK-FUNNEL-1', $1::uuid, 'studio', '{}'::jsonb, '11680', $2, 9, 1, 100000) RETURNING id",
                buyer, LocalDate.now(ZoneOffset.ofHours(9)).plusDays(3));
        Common.exec("INSERT INTO payments (booking_id, amount, kind, status, provider, idempotency_key) VALUES ($1, 100000, 'full', 'paid', 'tosspayments', $2)",
                booking, "funnel-" + booking);
        String token = staff("staff_admin");
        Common.Res funnel = call(app, "GET", "/v1/admin/analytics/funnel?days=30", token, null);
        assertEquals(200, funnel.status(), funnel.toString());
        JsonNode f = funnel.body();
        assertEquals(1, f.path("installs").asInt(), "only installs that sent app_open count");
        assertEquals(2, f.path("signed_up").asInt());
        assertEquals(1, f.path("quoted").asInt());
        assertEquals(1, f.path("booked").asInt());
        assertEquals(1, f.path("paid").asInt());
        assertEquals(0, f.path("repeat_buyers").asInt());
        Common.Res cohorts = call(app, "GET", "/v1/admin/analytics/cohorts?weeks=8", token, null);
        assertEquals(200, cohorts.status(), cohorts.toString());
        long size = 0;
        long w1 = 0;
        for (JsonNode r : cohorts.body()) {
            size += r.path("size").asLong();
            w1 += r.path("w1").asLong();
        }
        assertEquals(2, size, "both signups land in a cohort");
        assertEquals(0, w1, "no booking falls in week 1 after signup");
        Common.exec("SET session_replication_role = replica");
        Common.exec("DELETE FROM payments WHERE booking_id = $1", booking);
        Common.exec("DELETE FROM bookings WHERE id = $1", booking);
        Common.exec("SET session_replication_role = DEFAULT");
    }

    @Test
    void desktopPlatformsAreStoredAndUnknownOnesRejectedByTheDb() {
        String anon = UUID.randomUUID().toString();
        Common.Res r = call(app, "POST", "/v1/events", null, Map.of("anon_id", anon,
                "events", List.of(Map.of("name", "app_open", "platform", "windows"), Map.of("name", "app_open", "platform", "macos"))));
        assertEquals(200, r.status(), r.toString());
        assertEquals(List.of(List.of("macos"), List.of("windows")),
                Common.rows("SELECT platform FROM analytics_events WHERE anon_id = $1::uuid ORDER BY platform", anon));
        assertThrows(IllegalStateException.class,
                () -> Common.exec("INSERT INTO analytics_events (anon_id, name, platform) VALUES ($1::uuid, 'app_open', 'linux')", anon),
                "the DB must reject a platform outside the allowlist");
    }
}
