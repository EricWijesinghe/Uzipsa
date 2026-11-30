package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.Noshow;
import malkkeum.api.jobs.SubscriptionEngine;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPattern;

/**
 * M1.3 roles: crew leaders and pool workers never reach a partner or member route (every mounted route is tried), the
 * team routes serve only verified crew leaders and pool workers, the leader's job view opens the customer's details
 * only inside the visit window and the door code only on the visit day, and partner matching skips crew and pool rows.
 */
class TeamRolesAppTest {
    private static final String SECRET = MoneyApp.JWT_SECRET;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            Features.set(app.db, Features.TEAM_APP, false);
            app.close();
        }
    }

    @BeforeEach
    void on() { Features.set(app.db, Features.TEAM_APP, true); }

    private static String token(UUID id, Auth.Role role) { return Auth.issueAccess(SECRET.getBytes(StandardCharsets.UTF_8), id, role); }

    private static String phone() { return "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L); }

    private static UUID pro(String kind, String status) {
        return Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, $2, $3) RETURNING id", phone(), kind, status).query(UUID.class).single();
    }

    /** The single pool row (one per install), made on first use. */
    private static UUID pool() {
        return Sql.on(app.db, "SELECT id FROM pros WHERE kind = 'pool'").query(UUID.class).optional().orElseGet(() -> pro("pool", "verified"));
    }

    private static UUID member(UUID team) {
        return Sql.on(app.db, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '이민수', $2, 'member', 'active') RETURNING id",
                team, phone()).query(UUID.class).single();
    }

    private static UUID job(UUID user, UUID pro, LocalDate visit, int status) {
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, pro_id, access_code_enc)
                VALUES ($1, $2, $3, '{"road_address":"서울 강남구 테헤란로 1","detail":"101동 101호"}'::jsonb, '11680', $4, 9, $5, 100000, 100000, $6, $7) RETURNING id""",
                "TR" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE, visit, (short) status, pro,
                Crypto.encrypt(app.cfg.dataKey(), Crypto.Aad.ACCESS_CODE, "1234#")).query(UUID.class).single();
    }

    private static LocalDate today() { return LocalDate.now(SEOUL); }

    private static Customer customer() {
        Customer c = app.customer();
        Sql.on(app.db, "UPDATE users SET name = '김지은' WHERE id = $1", c.id()).update();
        return c;
    }

    /** Every mounted route under {@code prefix}, with path variables filled in, as (method, path). */
    private static List<String[]> routes(String prefix) {
        RequestMappingHandlerMapping mapping = app.ctx.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        List<String[]> out = new ArrayList<>();
        for (RequestMappingInfo info : mapping.getHandlerMethods().keySet()) {
            if (info.getPathPatternsCondition() == null) continue;
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            for (PathPattern p : info.getPathPatternsCondition().getPatterns()) {
                String path = p.getPatternString();
                if (!path.startsWith(prefix)) continue;
                String filled = path.replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
                if (methods.isEmpty()) out.add(new String[] {"GET", filled});
                for (RequestMethod m : methods) out.add(new String[] {m.name(), filled});
            }
        }
        return out;
    }

    private static void allForbidden(String prefix, String token) throws Exception {
        List<String[]> routes = routes(prefix);
        assertTrue(routes.size() > 5, prefix + " routes found: " + routes.size());
        for (String[] r : routes) {
            Res res = app.call(r[0], r[1], token, r[0].equals("GET") || r[0].equals("DELETE") ? null : "{}");
            assertEquals(403, res.status(), r[0] + " " + r[1] + " -> " + res);
        }
    }

    @Test
    void crewLeaderIsRefusedOnEveryPartnerRoute() throws Exception {
        allForbidden("/v1/partner", token(pro("crew", "verified"), Auth.Role.PRO));
        allForbidden("/v1/partner", token(pool(), Auth.Role.PRO));
        // A marketplace partner keeps its routes.
        assertEquals(200, app.call("GET", "/v1/partner/me", token(pro("partner", "verified"), Auth.Role.PRO), null).status());
    }

    @Test
    void poolWorkerIsRefusedOnEveryMemberRouteIncludingCompletion() throws Exception {
        String worker = token(member(pool()), Auth.Role.MEMBER);
        allForbidden("/v1/member", worker);
        assertEquals(403, app.call("POST", "/v1/member/jobs/" + UUID.randomUUID() + "/complete", worker, "{}").status());
        // A partner's own team member keeps the member routes.
        assertEquals(200, app.call("GET", "/v1/member/me", token(member(pro("partner", "verified")), Auth.Role.MEMBER), null).status());
    }

    @Test
    void teamRoutesServeOnlyVerifiedCrewLeaders() throws Exception {
        String path = "/v1/team/jobs?from=" + today() + "&to=" + today().plusDays(7);
        assertEquals(200, app.call("GET", path, token(pro("crew", "verified"), Auth.Role.PRO), null).status());
        assertEquals(403, app.call("GET", path, token(pro("crew", "pending"), Auth.Role.PRO), null).status());
        assertEquals(403, app.call("GET", path, token(pro("crew", "suspended"), Auth.Role.PRO), null).status());
        assertEquals(403, app.call("GET", path, token(pro("partner", "verified"), Auth.Role.PRO), null).status());
        assertEquals(403, app.call("GET", path, token(member(pool()), Auth.Role.MEMBER), null).status());
        assertEquals(403, app.call("GET", path, customer().token(), null).status());
        assertEquals(403, app.call("GET", path, app.staffToken("admin"), null).status());
        assertEquals(401, app.call("GET", path, null, null).status());
    }

    @Test
    void teamRoutesAreHiddenWhileTheSwitchIsOff() throws Exception {
        Features.set(app.db, Features.TEAM_APP, false);
        String leader = token(pro("crew", "verified"), Auth.Role.PRO);
        assertEquals(404, app.call("GET", "/v1/team/jobs?from=" + today() + "&to=" + today(), leader, null).status());
        assertEquals(404, app.call("GET", "/v1/team/worker/me", token(member(pool()), Auth.Role.MEMBER), null).status());
    }

    @Test
    void leaderSeesTheCustomerOnlyInsideTheVisitWindow() throws Exception {
        UUID leader = pro("crew", "verified");
        String t = token(leader, Auth.Role.PRO);
        Customer c = customer();
        String phone = Sql.on(app.db, "SELECT phone FROM users WHERE id = $1", c.id()).query(String.class).single();
        UUID todayJob = job(c.id(), leader, today(), 2);
        UUID laterJob = job(c.id(), leader, today().plusDays(10), 2);
        UUID cancelled = job(c.id(), leader, today(), -1);
        UUID doneLongAgo = job(c.id(), leader, today(), 3);
        Sql.on(app.db, "UPDATE bookings SET completed_at = now() - interval '3 hours' WHERE id = $1", doneLongAgo).update();
        UUID doneJustNow = job(c.id(), leader, today(), 3);
        Sql.on(app.db, "UPDATE bookings SET completed_at = now() - interval '1 hour' WHERE id = $1", doneJustNow).update();

        Res open = app.call("GET", "/v1/team/jobs/" + todayJob, t, null);
        assertEquals(200, open.status(), open.toString());
        assertEquals(true, open.at("customer_open"));
        assertEquals("김지은", open.at("customer_name"));
        assertEquals(phone, open.at("customer_phone"));
        assertEquals("101동 101호", open.at("address", "detail"));
        assertEquals(true, open.at("entry_code_set"));
        assertFalse(open.body().toString().contains("1234#"), "the door code is never part of the job view");
        assertNull(open.at("final_price"), "payment shows as status only");

        for (UUID closed : List.of(laterJob, cancelled, doneLongAgo)) {
            Res r = app.call("GET", "/v1/team/jobs/" + closed, t, null);
            assertEquals(200, r.status(), r.toString());
            assertEquals(false, r.at("customer_open"), closed.toString());
            assertEquals("김*은", r.at("customer_name"));
            assertNull(r.at("customer_phone"));
            assertNull(r.at("address"));
            assertEquals("11680", r.at("district_code"));
        }
        assertEquals(true, app.call("GET", "/v1/team/jobs/" + doneJustNow, t, null).at("customer_open"));

        // The list applies the same rule row by row and holds only this crew's jobs.
        UUID otherCrew = job(c.id(), pro("crew", "verified"), today(), 2);
        Res list = app.call("GET", "/v1/team/jobs?from=" + today() + "&to=" + today().plusDays(10), t, null);
        assertEquals(200, list.status());
        List<?> rows = (List<?>) list.body();
        assertEquals(5, rows.size());
        for (Object row : rows) {
            boolean isOpen = Boolean.TRUE.equals(Json.at(row, "customer_open"));
            assertEquals(isOpen ? phone : null, Json.at(row, "customer_phone"));
            assertFalse(otherCrew.toString().equals(Json.at(row, "id")));
        }
        assertEquals(404, app.call("GET", "/v1/team/jobs/" + otherCrew, t, null).status());
    }

    @Test
    void doorCodeOnlyOnTheVisitDayAndAudited() throws Exception {
        UUID leader = pro("crew", "verified");
        String t = token(leader, Auth.Role.PRO);
        Customer c = customer();
        UUID todayJob = job(c.id(), leader, today(), 2);
        UUID laterJob = job(c.id(), leader, today().plusDays(3), 2);
        Res r = app.call("GET", "/v1/team/jobs/" + todayJob + "/entry-code", t, null);
        assertEquals(200, r.status(), r.toString());
        assertEquals("1234#", r.at("entry_code"));
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'pii.reveal' AND actor_id = $1 AND target = $2", leader, todayJob.toString()));
        Res later = app.call("GET", "/v1/team/jobs/" + laterJob + "/entry-code", t, null);
        assertEquals(409, later.status());
        assertEquals("entry_code_not_today", later.code());
        UUID otherCrew = job(c.id(), pro("crew", "verified"), today(), 2);
        assertEquals(404, app.call("GET", "/v1/team/jobs/" + otherCrew + "/entry-code", t, null).status());
        assertEquals(403, app.call("GET", "/v1/team/jobs/" + todayJob + "/entry-code", token(pro("partner", "verified"), Auth.Role.PRO), null).status());
    }

    @Test
    void workerSeesOnlyTheirOwnRecord() throws Exception {
        UUID w = member(pool());
        Res me = app.call("GET", "/v1/team/worker/me", token(w, Auth.Role.MEMBER), null);
        assertEquals(200, me.status(), me.toString());
        assertEquals(w.toString(), me.at("id"));
        assertEquals("이민수", me.at("name"));
        assertEquals(403, app.call("GET", "/v1/team/worker/me", token(member(pro("partner", "verified")), Auth.Role.MEMBER), null).status());
        assertEquals(403, app.call("GET", "/v1/team/worker/me", token(pro("crew", "verified"), Auth.Role.PRO), null).status());
    }

    @Test
    void capabilitiesFollowTheLiveRole() throws Exception {
        Res leader = app.call("GET", "/v1/me/capabilities", token(pro("crew", "verified"), Auth.Role.PRO), null);
        assertEquals("team_leader", leader.at("actor"));
        assertEquals("own", leader.at("capabilities", "job_progress", "level"));
        assertNull(leader.at("capabilities", "integration_keys"));
        Res worker = app.call("GET", "/v1/me/capabilities", token(member(pool()), Auth.Role.MEMBER), null);
        assertEquals("worker", worker.at("actor"));
        assertEquals("own", worker.at("capabilities", "crew", "level"));
        Res partner = app.call("GET", "/v1/me/capabilities", token(pro("partner", "verified"), Auth.Role.PRO), null);
        assertEquals("partner", partner.at("actor"));
        assertEquals(Map.of(), partner.at("capabilities"));
        Res admin = app.call("GET", "/v1/me/capabilities", app.staffToken("admin"), null);
        assertEquals("admin", admin.at("actor"));
        assertEquals(true, admin.at("capabilities", "manual_refund", "second_approver"));
        assertEquals("staff", app.call("GET", "/v1/me/capabilities", app.staffToken("consultant"), null).at("actor"));
        assertEquals("customer", app.call("GET", "/v1/me/capabilities", customer().token(), null).at("actor"));
        // The same live rule as the guards: a suspended leader, a removed worker and the pool row itself get nothing.
        UUID removed = member(pool());
        Sql.on(app.db, "UPDATE team_members SET invite_status = 'removed' WHERE id = $1", removed).update();
        for (String token : List.of(token(pro("crew", "suspended"), Auth.Role.PRO), token(pool(), Auth.Role.PRO), token(removed, Auth.Role.MEMBER))) {
            Res none = app.call("GET", "/v1/me/capabilities", token, null);
            assertEquals("none", none.at("actor"));
            assertEquals(Map.of(), none.at("capabilities"));
        }
    }

    /** The feed, the no-show reassignment and the subscription engine share one match rule; only partners pass it. */
    @Test
    void partnerMatchingSkipsCrewAndPool() {
        Customer c = customer();
        UUID partner = pro("partner", "verified");
        UUID booking = job(c.id(), partner, today().plusDays(5), 1); // the match rule reads the visit, not the assignee
        int weekday = today().plusDays(5).getDayOfWeek().getValue() - 1;
        UUID crew = pro("crew", "verified");
        for (UUID p : List.of(partner, crew, pool())) {
            Sql.on(app.db, """
                    INSERT INTO partner_prefs (pro_id, services, districts, weekdays, day_parts) VALUES ($1, ARRAY[$2], ARRAY['11680'], ARRAY[$3::smallint], ARRAY['morning'])
                    ON CONFLICT (pro_id) DO UPDATE SET services = EXCLUDED.services, districts = EXCLUDED.districts, weekdays = EXCLUDED.weekdays, day_parts = EXCLUDED.day_parts""",
                    p, MoneyApp.SERVICE, weekday).update();
        }
        for (String rule : List.of(Noshow.VISIBLE, PartnerJobsRoutes.VISIBLE, SubscriptionEngine.VISIBLE)) {
            List<UUID> matched = Sql.on(app.db, "SELECT p.id FROM bookings b, pros p JOIN partner_prefs pp ON pp.pro_id = p.id WHERE b.id = $1 AND " + rule, booking)
                    .query(UUID.class).list();
            assertTrue(matched.contains(partner), rule);
            assertFalse(matched.contains(crew), rule);
            assertFalse(matched.contains(pool()), rule);
        }
    }

    /** Approving a team leader needs a step-up (it opens customers' details to them); a partner's approval does not. */
    @Test
    void teamLeaderStatusNeedsAStepUp() throws Exception {
        MoneyApp.Staff admin = app.staff("admin");
        UUID crew = pro("crew", "pending");
        String path = "/v1/admin/pros/" + crew + "/status";
        Res refused = app.call("POST", path, admin.token(), Map.of("status", "suspended"));
        assertEquals(403, refused.status());
        assertEquals("stepup_required", refused.code());
        assertEquals(200, app.call("POST", path, admin.token(), Map.of("status", "suspended"), "x-step-up", admin.stepup()).status());
        assertEquals(200, app.call("POST", "/v1/admin/pros/" + pro("partner", "pending") + "/status", admin.token(), Map.of("status", "suspended")).status());
        assertEquals("suspended", Sql.on(app.db, "SELECT status FROM pros WHERE id = $1", crew).query(String.class).single());
    }

    /** A district only a crew or the pool covers gets no coverage page; a partner opens it. */
    @Test
    void coveragePagesCountPartnersOnly() {
        String service = "svc" + ThreadLocalRandom.current().nextLong(1_000_000L, 9_999_999L);
        UUID partner = pro("partner", "verified");
        for (UUID p : List.of(pro("crew", "verified"), pool(), partner)) {
            assertFalse(Seo.covered(app.db, service, "11680"), p.toString());
            Sql.on(app.db, """
                    INSERT INTO partner_prefs (pro_id, services, districts, weekdays, day_parts) VALUES ($1, ARRAY[$2], ARRAY['11680'], ARRAY[0::smallint], ARRAY['morning'])
                    ON CONFLICT (pro_id) DO UPDATE SET services = EXCLUDED.services, districts = EXCLUDED.districts""", p, service).update();
        }
        assertTrue(Seo.covered(app.db, service, "11680"));
    }
}
