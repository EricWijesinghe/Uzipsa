package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The smaller console cases. rust: tests/catalog_gaps.rs (demo_load_refuses_over_real_bookings,
 * demo_clear_needs_the_owner_step_up; the booking is written with SQL), tests/public_limits.rs, and the member approval
 * step of tests/jobs.rs (completion_by_the_owner_and_by_a_team_member, whose partner flow is another slice's: the
 * waiting member is written with SQL).
 */
class ConsoleMiscContractTest extends OpsConsoleSuite {
    /** INGEST_PER_MIN in ratelimit.rs. */
    private static final int INGEST_PER_MIN = 120;

    @Test
    void demoLoadRefusesOverRealBookings() {
        // sqlx::test's fresh database has no demo data; a loaded one answers demo_already_loaded first.
        String o = owner();
        assertEquals(200, Common.callOwner(app, "POST", "/v1/admin/demo/clear", o, stepupOf(o), null).status());
        String user = Common.login(app, "010-5550-0101", "customer")[1];
        UUID booking = Common.one("INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status) "
                + "VALUES ('MK-REAL-1', $1::uuid, 'studio', '{}'::jsonb, '11680', $2, 9, 1) RETURNING id", user, LocalDate.now(ZoneOffset.ofHours(9)).plusDays(3));
        try {
            assertEquals(403, call(app, "POST", "/v1/admin/demo/load", staff("staff_admin"), null).status(), "demo data is the developer's");
            Common.Res b = Common.callOwner(app, "POST", "/v1/admin/demo/load", o, stepupOf(o), null);
            assertEquals("409 demo_real_data", b.status() + " " + b.code(), b.toString());
        } finally {
            Common.exec("SET session_replication_role = replica");
            Common.exec("DELETE FROM bookings WHERE id = $1", booking);
            Common.exec("SET session_replication_role = DEFAULT");
        }
    }

    @Test
    void demoClearNeedsTheOwnerStepUp() {
        String token = owner();
        assertEquals(403, Common.callOwner(app, "POST", "/v1/admin/demo/clear", token, null, null).status(), "no step-up");
        assertEquals(403, Common.callOwner(app, "POST", "/v1/admin/demo/clear", token, "000000", null).status(), "an old-style code");
        Common.Res b = Common.callOwner(app, "POST", "/v1/admin/demo/clear", token, stepupOf(token), null);
        assertEquals(200, b.status(), "owner step-up: " + b);
    }

    @Test
    void aWaitingMemberIsListedAndApprovedOnce() {
        UUID pro = Common.one("INSERT INTO pros (phone, team_name) VALUES ('01056000105', '김팀') RETURNING id");
        UUID member = Common.one("INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '김팀원', '01056000106', 'member', "
                + "'pending_approval') RETURNING id", pro);
        String admin = staff("staff_admin");
        Common.Res list = call(app, "GET", "/v1/admin/team-members/pending", admin, null);
        assertEquals(200, list.status(), list.toString());
        assertEquals(1, list.body().size());
        assertEquals(member.toString(), list.body().path(0).path("id").asString(null));
        assertEquals("김팀", list.body().path(0).path("team_name").asString(null));
        assertEquals(403, call(app, "POST", "/v1/admin/team-members/" + member + "/approve", staff("staff_consultant"), null).status());
        Common.Res b = call(app, "POST", "/v1/admin/team-members/" + member + "/approve", admin, null);
        assertEquals(200, b.status(), b.toString());
        assertEquals("active", Common.one("SELECT invite_status FROM team_members WHERE id = $1", member));
        assertEquals(1L, Common.count("SELECT count(*) FROM audit_log WHERE action = 'team_member.approve' AND target = $1", member.toString()));
        assertEquals(404, call(app, "POST", "/v1/admin/team-members/" + member + "/approve", admin, null).status(), "approved once");
        assertEquals(0, call(app, "GET", "/v1/admin/team-members/pending", admin, null).body().size());
    }

    @Test
    void oversizedErrorReportsAreRefusedBeforeParsing() {
        Common.Res b = call(app, "POST", "/v1/client-errors", null, Map.of("app", "customer", "version", "1.0.0", "message", "x".repeat(100 * 1024)));
        assertEquals(413, b.status(), b.toString());
    }

    @Test
    void aNormalErrorReportIsNotCutByTheBodyCap() {
        Common.Res b = call(app, "POST", "/v1/client-errors", null,
                Map.of("app", "customer", "version", "1.0.0", "message", "boom", "stack", "at main (app.dart:1)\n".repeat(150)));
        assertNotEquals(413, b.status(), "a 4 KB stack must fit");
    }

    /**
     * Uses up this address's ingest budget for a minute, so it runs only when asked for (CONTRACT_INGEST_BUDGET=1), and
     * first waits out the minute so ingest requests of earlier tests have left the window.
     */
    @Test
    void analyticsIngestRefusesRequestsPastItsPerIpBudget() throws InterruptedException {
        assumeTrue("1".equals(env("CONTRACT_INGEST_BUDGET")), "CONTRACT_INGEST_BUDGET not set");
        Thread.sleep(61_000);
        for (int i = 0; i < INGEST_PER_MIN; i++) {
            assertNotEquals(429, call(app, "POST", "/v1/events", null, Map.of()).status(), "request " + i + " is inside the budget");
        }
        Common.Res b = call(app, "POST", "/v1/events", null, Map.of());
        assertEquals("429 rate_limited", b.status() + " " + b.code(), b.toString());
    }
}
