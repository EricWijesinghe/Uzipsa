package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M3.5: crew stats (leader own, worker own, office per leader), the crew chat between a leader or worker and the office,
 * and office notices by audience. All hidden while feature.team_app is off and refused to anyone outside the crew.
 */
class TeamCommsStatsAppTest {
    private static final String SECRET = MoneyApp.JWT_SECRET;
    private static MoneyApp app;
    /** A day of its own per test, far out, so other tests' bookings never fall in the range. */
    private LocalDate day;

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
    void on() {
        Features.set(app.db, Features.TEAM_APP, true);
        day = LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(ThreadLocalRandom.current().nextInt(400, 3_000));
    }

    private static String token(UUID id, Auth.Role role) { return Auth.issueAccess(SECRET.getBytes(StandardCharsets.UTF_8), id, role); }

    private static String phone() { return "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L); }

    private static UUID pro(String kind) {
        return Sql.on(app.db, "INSERT INTO pros (phone, name, kind, status) VALUES ($1, '박팀장', $2, 'verified') RETURNING id", phone(), kind).query(UUID.class).single();
    }

    private static UUID pool() {
        return Sql.on(app.db, "SELECT id FROM pros WHERE kind = 'pool'").query(UUID.class).optional().orElseGet(() -> pro("pool"));
    }

    private static UUID worker() { return worker("active"); }

    private static UUID worker(String inviteStatus) {
        return Sql.on(app.db, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '이민수', $2, 'member', $3) RETURNING id",
                pool(), phone(), inviteStatus).query(UUID.class).single();
    }

    /** The row version of a crew thread: unchanged means nothing wrote it. */
    private static String version(String thread) {
        return Sql.on(app.db, "SELECT xmin::text FROM chat_threads WHERE id = $1", UUID.fromString(thread)).query(String.class).single();
    }

    /**
     * How many notice notifications one person got for one notice. Counts the inbox rows, stored before the call
     * returns: the outbox row is deleted on a background thread once the push is done, so counting it races.
     */
    private static long pushes(UUID owner, long notice) {
        return Sql.on(app.db, "SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = 'crew.notice' AND (data->'data'->>'notice_id')::bigint = $2",
                owner, notice).query(Long.class).single();
    }

    /** A job at 09:00 KST on {@code visit}; {@code lateMin} minutes after the start the crew checked in (null: never). */
    private UUID job(UUID leader, LocalDate visit, int status, long price, long extra, Integer lateMin) {
        UUID user = app.customer().id();
        UUID id = Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, extra_amount, pro_id, checked_in_at)
                VALUES ($1, $2, $3, '{"road_address":"서울 강남구 테헤란로 1"}'::jsonb, '11680', $4, 9, $5, $6, $6, $7, $8, $9) RETURNING id""",
                "TS" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE, visit, (short) status, price, extra, leader,
                lateMin == null ? null : visit.atTime(9, 0).atOffset(ZoneOffset.ofHours(9)).plusMinutes(lateMin)).query(UUID.class).single();
        return id;
    }

    private static void review(UUID booking, int rating, boolean hidden) {
        Sql.on(app.db, "INSERT INTO reviews (booking_id, user_id, pro_id, rating, hidden) SELECT id, user_id, pro_id, $2, $3 FROM bookings WHERE id = $1",
                booking, (short) rating, hidden).update();
    }

    private String range() { return "?from=" + day + "&to=" + day.plusDays(6); }

    @Test
    void leaderSeesOwnNumbersAndOfficeSeesEveryLeader() throws Exception {
        UUID lead = pro("crew");
        UUID other = pro("crew");
        review(job(lead, day, 3, 200_000, 30_000, 5), 5, false);
        review(job(lead, day.plusDays(1), 3, 100_000, 0, 40), 3, false);
        review(job(lead, day.plusDays(2), 3, 50_000, 0, null), 1, true); // hidden reviews never count
        job(lead, day.plusDays(2), -1, 999_000, 0, null);
        job(lead, day.plusDays(30), 3, 777_000, 0, 0); // outside the range
        job(other, day, 3, 10_000, 0, 0);

        Res me = app.call("GET", "/v1/team/stats" + range(), token(lead, Auth.Role.PRO), null);
        assertEquals(200, me.status(), me.toString());
        assertEquals(3L, ((Number) me.at("jobs_assigned")).longValue());
        assertEquals(3L, ((Number) me.at("jobs_done")).longValue());
        assertEquals(1L, ((Number) me.at("jobs_cancelled")).longValue());
        assertEquals(380_000L, ((Number) me.at("revenue")).longValue(), "final price plus 추가금 of done jobs in the range");
        assertEquals(4.0, ((Number) me.at("rating_avg")).doubleValue());
        assertEquals(2L, ((Number) me.at("rating_count")).longValue());
        assertEquals(0.5, ((Number) me.at("on_time_rate")).doubleValue());

        Res office = app.call("GET", "/v1/admin/team-stats" + range(), app.staffToken("consultant"), null);
        assertEquals(200, office.status(), office.toString());
        Map<?, ?> mine = leaderRow(office, lead);
        assertEquals(380_000L, ((Number) mine.get("revenue")).longValue());
        assertEquals(10_000L, ((Number) leaderRow(office, other).get("revenue")).longValue());
        assertTrue(((Number) office.at("totals", "revenue")).longValue() >= 390_000L);

        assertEquals(400, app.call("GET", "/v1/team/stats?from=" + day + "&to=" + day.plusDays(90), token(lead, Auth.Role.PRO), null).status());
        assertEquals(403, app.call("GET", "/v1/team/stats" + range(), token(pro("partner"), Auth.Role.PRO), null).status());
        assertEquals(403, app.call("GET", "/v1/admin/team-stats" + range(), token(lead, Auth.Role.PRO), null).status());
        Features.set(app.db, Features.TEAM_APP, false);
        assertEquals(404, app.call("GET", "/v1/team/stats" + range(), token(lead, Auth.Role.PRO), null).status());
        assertEquals(404, app.call("GET", "/v1/admin/team-stats" + range(), app.staffToken("consultant"), null).status());
    }

    private static Map<?, ?> leaderRow(Res office, UUID leader) {
        for (Object o : (List<?>) office.at("leaders")) if (leader.toString().equals(((Map<?, ?>) o).get("id"))) return (Map<?, ?>) o;
        throw new AssertionError("leader not on the office board: " + leader);
    }

    @Test
    void workerSeesOwnDaysAndPay() throws Exception {
        UUID w = worker();
        UUID lead = pro("crew");
        String[] status = {"accepted", "auto_accepted", "rejected", "pending"};
        Long[] wage = {120_000L, null, 120_000L, 120_000L};
        for (int i = 0; i < status.length; i++) {
            Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date, wage, status) VALUES ($1, $2, $3, $4, $5)", w, lead, day.plusDays(i), wage[i], status[i])
                    .update();
        }
        Res r = app.call("GET", "/v1/team/worker/stats" + range(), token(w, Auth.Role.MEMBER), null);
        assertEquals(200, r.status(), r.toString());
        assertEquals(4L, ((Number) r.at("days_offered")).longValue());
        assertEquals(2L, ((Number) r.at("days_accepted")).longValue());
        assertEquals(2L, ((Number) r.at("days_worked")).longValue());
        assertEquals(120_000L, ((Number) r.at("pay")).longValue());
        assertEquals(1L, ((Number) r.at("days_wage_unset")).longValue());
        assertEquals(403, app.call("GET", "/v1/team/worker/stats" + range(), token(lead, Auth.Role.PRO), null).status());
    }

    @Test
    void leaderAndOfficeChatOnTheCrewThread() throws Exception {
        UUID lead = pro("crew");
        String t = token(lead, Auth.Role.PRO);
        Res th = app.call("GET", "/v1/team/chat", t, null);
        assertEquals(200, th.status(), th.toString());
        String id = (String) th.at("id");
        assertEquals("crew", th.at("audience"));
        assertEquals(id, app.call("GET", "/v1/team/chat", t, null).at("id"), "one thread per leader");

        Res sent = app.call("POST", "/v1/team/chat/messages", t, "{\"kind\":\"text\",\"text\":\" 내일 9시 도착 \"}");
        assertEquals(200, sent.status(), sent.toString());
        assertEquals("crew", sent.at("sender"));
        assertEquals("내일 9시 도착", sent.at("body", "text"));

        String staff = app.staffToken("consultant");
        Map<?, ?> row = crewRow(app.call("GET", "/v1/admin/crew-threads", staff, null), id);
        assertEquals("team_leader", row.get("role"));
        assertEquals("박팀장", row.get("person_name"));
        assertEquals(1L, ((Number) row.get("unread_staff")).longValue());

        assertEquals(200, app.call("POST", "/v1/admin/threads/" + id + "/messages", staff, "{\"kind\":\"text\",\"text\":\"확인했어요\"}").status());
        Res msgs = app.call("GET", "/v1/team/chat/messages", t, null);
        List<?> list = (List<?>) msgs.body();
        assertEquals(2, list.size());
        assertEquals("staff", ((Map<?, ?>) list.get(1)).get("sender"));
        assertEquals(1L, ((Number) app.call("GET", "/v1/team/chat", t, null).at("unread_member")).longValue());
        assertEquals(200, app.call("POST", "/v1/team/chat/read", t, "{}").status());
        assertEquals(0L, ((Number) app.call("GET", "/v1/team/chat", t, null).at("unread_member")).longValue());
        // The app polls: reading the thread and marking an already-read thread write nothing (and tell no console).
        String v = version(id);
        assertEquals(200, app.call("POST", "/v1/team/chat/read", t, "{}").status());
        assertEquals(200, app.call("GET", "/v1/team/chat", t, null).status());
        assertEquals(v, version(id));

        // The crew thread is not reachable through the partner/customer chat routes.
        assertEquals(404, app.call("GET", "/v1/chat/threads/" + id + "/messages", t, null).status());
        assertEquals(404, app.call("POST", "/v1/chat/threads/" + id + "/messages", t, "{\"kind\":\"text\",\"text\":\"우회\"}").status());
        assertEquals(404, app.call("POST", "/v1/chat/threads/" + id + "/read", t, "{}").status());
        assertEquals(400, app.call("POST", "/v1/team/chat/messages", t, "{\"kind\":\"text\",\"text\":\"   \"}").status());
    }

    private static Map<?, ?> crewRow(Res list, String thread) {
        assertEquals(200, list.status(), list.toString());
        for (Object o : (List<?>) list.body()) if (thread.equals(((Map<?, ?>) o).get("id"))) return (Map<?, ?>) o;
        throw new AssertionError("crew thread not listed: " + thread);
    }

    @Test
    void workerHasOwnThreadAndOutsidersAreRefused() throws Exception {
        UUID w = worker();
        String t = token(w, Auth.Role.MEMBER);
        String id = (String) app.call("GET", "/v1/team/chat", t, null).at("id");
        assertEquals(200, app.call("POST", "/v1/team/chat/messages", t, "{\"kind\":\"text\",\"text\":\"안녕하세요\"}").status());
        String staff = app.staffToken("consultant");
        Map<?, ?> row = crewRow(app.call("GET", "/v1/admin/crew-threads", staff, null), id);
        assertEquals("worker", row.get("role"));
        assertEquals(w.toString(), row.get("member_id"));
        Res reply = app.call("POST", "/v1/admin/threads/" + id + "/messages", staff, "{\"kind\":\"text\",\"text\":\"네\"}");
        assertEquals(200, reply.status(), "the office reply reaches a worker thread: " + reply);

        assertEquals(403, app.call("GET", "/v1/team/chat", app.customer().token(), null).status());
        assertEquals(403, app.call("GET", "/v1/team/chat", token(pro("partner"), Auth.Role.PRO), null).status());
        assertEquals(403, app.call("GET", "/v1/team/chat", staff, null).status());
        assertEquals(403, app.call("GET", "/v1/admin/crew-threads", t, null).status());
        Features.set(app.db, Features.TEAM_APP, false);
        assertEquals(404, app.call("GET", "/v1/team/chat", t, null).status());
        // The office side of a crew thread follows the switch too.
        assertEquals(404, app.call("GET", "/v1/admin/threads/" + id + "/messages", staff, null).status());
        assertEquals(404, app.call("POST", "/v1/admin/threads/" + id + "/messages", staff, "{\"kind\":\"text\",\"text\":\"네\"}").status());
        assertEquals(404, app.call("POST", "/v1/admin/threads/" + id + "/read", staff, "{}").status());
    }

    private static boolean lists(Res r, String title) {
        assertEquals(200, r.status(), r.toString());
        return ((List<?>) r.body()).stream().anyMatch(o -> title.equals(((Map<?, ?>) o).get("title")));
    }

    @Test
    void noticesReachTheirAudienceOnly() throws Exception {
        String leader = token(pro("crew"), Auth.Role.PRO);
        String worker = token(worker(), Auth.Role.MEMBER);
        String admin = app.staffToken("admin");
        String title = "팀장 공지 " + UUID.randomUUID();
        Map<String, Object> body = notice("leaders", title, true);

        assertEquals(403, app.call("POST", "/v1/admin/crew-notices", app.staffToken("consultant"), body).status(), "consultants read, admins post");
        assertEquals(400, app.call("POST", "/v1/admin/crew-notices", admin, notice("customers", title, false)).status());
        Res made = app.call("POST", "/v1/admin/crew-notices", admin, body);
        assertEquals(200, made.status(), made.toString());
        long id = ((Number) made.at("id")).longValue();

        assertTrue(lists(app.call("GET", "/v1/team/notices", leader, null), title));
        assertFalse(lists(app.call("GET", "/v1/team/notices", worker, null), title));
        assertTrue(lists(app.call("GET", "/v1/admin/crew-notices", app.staffToken("consultant"), null), title));
        // The public content route never lists crew notices, whatever kind is asked for.
        assertFalse(app.call("GET", "/v1/content?kind=notice", null, null).toString().contains(title));

        String off = "{\"audience\":\"all\",\"title\":\"" + title + "\",\"body\":\"본문\",\"pinned\":false,\"active\":false}";
        assertEquals(200, app.call("PUT", "/v1/admin/crew-notices/" + id, admin, off).status());
        assertFalse(lists(app.call("GET", "/v1/team/notices", leader, null), title), "inactive notices are hidden");
        assertEquals(200, app.call("DELETE", "/v1/admin/crew-notices/" + id, admin, null).status());
        assertEquals(404, app.call("DELETE", "/v1/admin/crew-notices/" + id, admin, null).status());
        assertEquals(404, app.call("PUT", "/v1/admin/crew-notices/abc", admin, off).status());
        assertNull(Sql.on(app.db, "SELECT id FROM crew_notices WHERE id = $1", id).query(Long.class).optional().orElse(null));
    }

    @Test
    void demoCrewCountsDemoJobsOnlyGetsNoNoticesAndStaysOffTheOfficeBoard() throws Exception {
        UUID demo = pro("crew");
        Sql.on(app.db, "UPDATE pros SET demo = true WHERE id = $1", demo).update();
        UUID demoJob = job(demo, day, 3, 50_000, 0, 0);
        Sql.on(app.db, "UPDATE bookings SET demo = true WHERE id = $1", demoJob).update();
        job(demo, day, 3, 70_000, 0, 0); // a real booking wrongly on the demo crew never counts for it
        String t = token(demo, Auth.Role.PRO);
        Res me = app.call("GET", "/v1/team/stats" + range(), t, null);
        assertEquals(200, me.status(), me.toString());
        assertEquals(50_000L, ((Number) me.at("revenue")).longValue());

        String title = "전체 공지 " + UUID.randomUUID();
        assertEquals(200, app.call("POST", "/v1/admin/crew-notices", app.staffToken("admin"), notice("all", title, false)).status());
        assertEquals(List.of(), app.call("GET", "/v1/team/notices", t, null).body());

        Res office = app.call("GET", "/v1/admin/team-stats" + range(), app.staffToken("consultant"), null);
        assertTrue(((List<?>) office.at("leaders")).stream().noneMatch(o -> demo.toString().equals(((Map<?, ?>) o).get("id"))));
    }

    @Test
    void noticePushesGoToLiveCrewOnlyAndAgainWhenAHiddenNoticeComesBack() throws Exception {
        UUID live = pro("crew");
        UUID demo = pro("crew");
        Sql.on(app.db, "UPDATE pros SET demo = true WHERE id = $1", demo).update();
        UUID gone = pro("crew");
        Sql.on(app.db, "UPDATE pros SET deleted_at = now() WHERE id = $1", gone).update();
        UUID active = worker();
        UUID pending = worker("pending_approval");
        UUID removed = worker("removed");
        String admin = app.staffToken("admin");
        String title = "전체 공지 " + UUID.randomUUID();

        Res made = app.call("POST", "/v1/admin/crew-notices", admin, notice("all", title, false));
        assertEquals(200, made.status(), made.toString());
        long id = ((Number) made.at("id")).longValue();
        assertEquals(1, pushes(live, id));
        assertEquals(0, pushes(demo, id), "the store-review demo crew gets no company notice");
        assertEquals(0, pushes(gone, id));
        assertEquals(1, pushes(active, id));
        assertEquals(1, pushes(pending, id), "a worker the guard admits (invite pending) reads notices, so gets the push");
        assertEquals(0, pushes(removed, id));
        // A pending worker can read it, as the push says.
        assertTrue(lists(app.call("GET", "/v1/team/notices", token(pending, Auth.Role.MEMBER), null), title));

        String put = "{\"audience\":\"all\",\"title\":\"" + title + "\",\"body\":\"본문\",\"pinned\":false,\"active\":%s}";
        assertEquals(200, app.call("PUT", "/v1/admin/crew-notices/" + id, admin, put.formatted("true")).status());
        assertEquals(1, pushes(live, id), "editing a live notice pushes nothing");
        assertEquals(200, app.call("PUT", "/v1/admin/crew-notices/" + id, admin, put.formatted("false")).status());
        assertEquals(1, pushes(live, id), "hiding pushes nothing");
        assertEquals(200, app.call("PUT", "/v1/admin/crew-notices/" + id, admin, put.formatted("true")).status());
        assertEquals(2, pushes(live, id), "a hidden notice turned back on is announced");
        assertEquals(0, pushes(demo, id));
    }

    private static Map<String, Object> notice(String audience, String title, boolean pinned) {
        return Json.obj("audience", audience, "title", title, "body", "내일 오전 7시 사무실 집합", "pinned", pinned);
    }
}
