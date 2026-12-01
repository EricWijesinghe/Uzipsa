package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Hub;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M2.5 assignment board: hidden while feature.team_app is off, staff only, bulk assign and unassign all or nothing with
 * a version check, booking_events for every change, started and partner jobs never move, the swap of two leaders' day,
 * and pool workers given to a leader for a day.
 */
class AssignAppTest {
    private static final String SECRET = MoneyApp.JWT_SECRET;
    private static MoneyApp app;
    private String staff;
    /** A day of its own per test, far out, so rows of other tests on the shared database never show on this board. */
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
        staff = app.staffToken("consultant");
        day = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(ThreadLocalRandom.current().nextInt(400, 3_000));
    }

    private static String phone() { return "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L); }

    private static UUID pro(String kind, String status) {
        return Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, $2, $3) RETURNING id", phone(), kind, status).query(UUID.class).single();
    }

    private static UUID leader() { return pro("crew", "verified"); }

    private static UUID pool() {
        return Sql.on(app.db, "SELECT id FROM pros WHERE kind = 'pool'").query(UUID.class).optional().orElseGet(() -> pro("pool", "verified"));
    }

    private static UUID member(UUID team) {
        return Sql.on(app.db, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '이민수', $2, 'member', 'active') RETURNING id",
                team, phone()).query(UUID.class).single();
    }

    private UUID job(UUID pro, int status) {
        UUID user = app.customer().id();
        Sql.on(app.db, "UPDATE users SET name = '김지은' WHERE id = $1", user).update();
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, pro_id)
                VALUES ($1, $2, $3, '{"road_address":"서울 강남구 테헤란로 1","detail":"101동 101호"}'::jsonb, '11680', $4, 9, $5, 100000, 100000, $6) RETURNING id""",
                "AS" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE, day, (short) status, pro)
                .query(UUID.class).single();
    }

    private static Object[] row(UUID booking) {
        return Sql.on(app.db, "SELECT status, pro_id, version FROM bookings WHERE id = $1", booking)
                .query((rs, n) -> new Object[] {(int) rs.getShort(1), rs.getObject(2, UUID.class), rs.getInt(3)}).single();
    }

    private static List<String> events(UUID booking) {
        return Sql.on(app.db, "SELECT kind || ':' || COALESCE(from_value, '-') || '>' || COALESCE(to_value, '-') || ':' || actor_role FROM booking_events WHERE booking_id = $1 ORDER BY id",
                booking).query(String.class).list();
    }

    private static Map<String, Object> item(UUID id, int version) { return Json.obj("id", id.toString(), "version", (long) version); }

    private Res assign(UUID leader, Map<?, ?>... items) throws Exception {
        return app.call("POST", "/v1/admin/assign", staff, Json.obj("items", List.of(items), "leader_id", leader == null ? null : leader.toString()));
    }

    interface ThrowingRun { void run() throws Exception; }

    private static String to(Recipient r) { return r.id() == null ? "staff" : r.kind().name().toLowerCase() + ":" + r.id(); }

    /** Live events sent while {@code run} runs, as "kind>recipient" (the hub delivers on this node synchronously). */
    private static List<String> live(ThrowingRun run) throws Exception {
        List<String> got = new CopyOnWriteArrayList<>();
        Consumer<Hub.Event> s = e -> {
            if (e != Hub.RESYNC && e != Hub.DRAIN) got.add(e.kind() + ">" + to(e.to()));
        };
        Hub hub = app.bean(Hub.class);
        hub.subscribe(s);
        try {
            run.run();
        } finally {
            hub.unsubscribe(s);
        }
        return got;
    }

    private static long audits(UUID member) {
        return Sql.on(app.db, "SELECT count(*) FROM audit_log WHERE action = 'crew_day.assign' AND target = $1", member.toString()).query(Long.class).single();
    }

    private Res board() throws Exception { return app.call("GET", "/v1/admin/assign/board?date=" + day, staff, null); }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> find(Res board, String list, UUID id) {
        for (Object o : (List<Object>) board.at(list)) if (id.toString().equals(Json.str(o, "id"))) return (Map<String, Object>) o;
        return null;
    }

    @Test
    void hiddenWhileTheSwitchIsOffAndStaffOnly() throws Exception {
        String body = "{\"date\":\"" + day + "\",\"member_id\":\"" + UUID.randomUUID() + "\"}";
        assertEquals(403, app.call("GET", "/v1/admin/assign/board?date=" + day, app.customer().token(), null).status());
        assertEquals(403, app.call("GET", "/v1/admin/assign/board?date=" + day,
                Auth.issueAccess(SECRET.getBytes(StandardCharsets.UTF_8), leader(), Auth.Role.PRO), null).status());
        assertEquals(401, app.call("GET", "/v1/admin/assign/board?date=" + day, null, null).status());
        assertEquals(200, board().status());
        Features.set(app.db, Features.TEAM_APP, false);
        assertEquals(404, board().status());
        assertEquals(404, assign(leader(), item(UUID.randomUUID(), 0)).status());
        assertEquals(404, app.call("POST", "/v1/admin/assign/swap", staff, Json.obj("date", day.toString(), "leader_a", leader().toString(),
                "leader_b", leader().toString())).status());
        assertEquals(404, app.call("PUT", "/v1/admin/assign/crew-days", staff, body).status());
    }

    @Test
    void boardShowsTheDaysPaidJobsWithAreaAndMaskedNameButNotPartnerOrCancelledJobs() throws Exception {
        UUID lead = leader();
        UUID open = job(null, 1);
        UUID mine = job(lead, 2);
        UUID partner = job(pro("partner", "verified"), 2);
        UUID cancelled = job(null, -1);
        UUID consult = job(null, 0);
        Res b = board();
        assertEquals(200, b.status(), b.toString());
        Map<String, Object> o = find(b, "jobs", open);
        assertEquals("서울 강남구", o.get("area"));
        assertEquals("김*은", o.get("customer_name"));
        assertEquals(true, o.get("movable"));
        assertNull(o.get("leader_id"));
        assertEquals(lead.toString(), find(b, "jobs", mine).get("leader_id"));
        for (UUID hidden : List.of(partner, cancelled, consult)) assertNull(find(b, "jobs", hidden), hidden.toString());
        assertFalse(b.toString().contains("테헤란로"), "no address on the board");
        assertEquals(true, find(b, "leaders", lead).get("live"));
        assertEquals(400, app.call("GET", "/v1/admin/assign/board?date=nope", staff, null).status());
    }

    @Test
    void bulkAssignAndUnassignWriteEventsAndMoveTheStatus() throws Exception {
        UUID lead = leader();
        UUID a = job(null, 1);
        UUID b = job(null, 1);
        Res r = assign(lead, item(a, 0), item(b, 0));
        assertEquals(200, r.status(), r.toString());
        assertEquals(2L, ((Number) r.at("changed")).longValue());
        assertEquals(2, row(a)[0]);
        assertEquals(lead, row(a)[1]);
        assertEquals(1, row(a)[2]);
        assertEquals(List.of("assign:->" + lead + ":staff", "status:1>2:staff"), events(a));
        assertEquals(lead.toString(), find(board(), "jobs", b).get("leader_id"));

        // Assigning to the leader it already has changes nothing.
        assertEquals(0L, ((Number) assign(lead, item(a, 1)).at("changed")).longValue());
        assertEquals(1, row(a)[2]);

        UUID other = leader();
        assertEquals(200, assign(other, item(a, 1)).status());
        assertEquals(List.of("assign:->" + lead + ":staff", "status:1>2:staff", "assign:" + lead + ">" + other + ":staff"), events(a));

        assertEquals(200, assign(null, item(a, 2)).status());
        assertEquals(1, row(a)[0]);
        assertNull(row(a)[1]);
        assertEquals("status:2>1:staff", events(a).get(events(a).size() - 1));
    }

    @Test
    void aStaleVersionSavesNothing() throws Exception {
        UUID lead = leader();
        UUID fresh = job(null, 1);
        UUID stale = job(null, 1);
        Sql.on(app.db, "UPDATE bookings SET version = 3 WHERE id = $1", stale).update();
        Res r = assign(lead, item(fresh, 0), item(stale, 0));
        assertEquals(409, r.status(), r.toString());
        assertEquals("booking_changed", r.code());
        assertNull(row(fresh)[1]);
        assertTrue(events(fresh).isEmpty());
    }

    @Test
    void startedDoneAndPartnerJobsNeverMoveAndOnlyLiveLeadersTakeJobs() throws Exception {
        UUID lead = leader();
        UUID started = job(lead, 2);
        Sql.on(app.db, "UPDATE bookings SET checked_in_at = now() WHERE id = $1", started).update();
        UUID done = job(lead, 3);
        UUID partner = job(pro("partner", "verified"), 2);
        for (UUID b : List.of(started, done, partner)) {
            Res r = assign(leader(), item(b, 0));
            assertEquals(409, r.status(), r.toString());
            assertEquals("booking_not_assignable", r.code());
        }
        UUID open = job(null, 1);
        for (UUID notLive : List.of(pro("crew", "suspended"), pro("partner", "verified"), UUID.randomUUID())) {
            assertEquals("leader_unknown", assign(notLive, item(open, 0)).code());
        }
        assertEquals(404, assign(lead, item(UUID.randomUUID(), 0)).status());
        assertEquals("duplicate_booking", assign(lead, item(open, 0), item(open, 0)).code());
        assertNull(row(open)[1]);
    }

    @Test
    void swapExchangesTwoLeadersDayButLeavesStartedJobs() throws Exception {
        UUID a = leader();
        UUID b = leader();
        UUID aJob = job(a, 2);
        UUID aStarted = job(a, 2);
        Sql.on(app.db, "UPDATE bookings SET checked_in_at = now() WHERE id = $1", aStarted).update();
        UUID bJob = job(b, 2);
        UUID wa = member(pool());
        UUID wb = member(pool());
        assertEquals(200, app.call("PUT", "/v1/admin/assign/crew-days", staff, Json.obj("date", day.toString(), "member_id", wa.toString(), "leader_id", a.toString())).status());
        assertEquals(200, app.call("PUT", "/v1/admin/assign/crew-days", staff, Json.obj("date", day.toString(), "member_id", wb.toString(), "leader_id", b.toString())).status());

        Res r = app.call("POST", "/v1/admin/assign/swap", staff, Json.obj("date", day.toString(), "leader_a", a.toString(), "leader_b", b.toString()));
        assertEquals(200, r.status(), r.toString());
        assertEquals(2L, ((Number) r.at("jobs")).longValue());
        assertEquals(2L, ((Number) r.at("workers")).longValue());
        assertEquals(b, row(aJob)[1]);
        assertEquals(a, row(bJob)[1]);
        assertEquals(a, row(aStarted)[1]);
        assertEquals("assign:" + a + ">" + b + ":staff", events(aJob).get(0));
        Res after = board();
        assertEquals(b.toString(), find(after, "workers", wa).get("leader_id"));
        assertEquals(a.toString(), find(after, "workers", wb).get("leader_id"));

        assertEquals("same_leader", app.call("POST", "/v1/admin/assign/swap", staff,
                Json.obj("date", day.toString(), "leader_a", a.toString(), "leader_b", a.toString())).code());
    }

    @Test
    void workerDaysGoToLeadersFromTodayOn() throws Exception {
        UUID a = leader();
        UUID b = leader();
        UUID w = member(pool());
        String path = "/v1/admin/assign/crew-days";
        assertEquals(200, app.call("PUT", path, staff, Json.obj("date", day.toString(), "member_id", w.toString(), "leader_id", a.toString())).status());
        assertEquals("pending", Json.str(find(board(), "workers", w), "day_status"));

        // A rejected day given to another leader is a fresh offer.
        Sql.on(app.db, "UPDATE crew_days SET status = 'rejected', reject_reason = 'busy', decided_at = now() WHERE member_id = $1", w).update();
        assertEquals(200, app.call("PUT", path, staff, Json.obj("date", day.toString(), "member_id", w.toString(), "leader_id", b.toString())).status());
        Object[] cd = Sql.on(app.db, "SELECT pro_id, status, reject_reason FROM crew_days WHERE member_id = $1 AND work_date = $2", w, day)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)}).single();
        assertEquals(b, cd[0]);
        assertEquals("pending", cd[1]);
        assertNull(cd[2]);

        assertEquals(200, app.call("PUT", path, staff, Json.obj("date", day.toString(), "member_id", w.toString(), "leader_id", null)).status());
        assertNull(find(board(), "workers", w).get("leader_id"));

        String yesterday = LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(1).toString();
        assertEquals("day_past", app.call("PUT", path, staff, Json.obj("date", yesterday, "member_id", w.toString(), "leader_id", a.toString())).code());
        UUID partnerMember = member(pro("partner", "verified"));
        assertEquals("worker_unknown", app.call("PUT", path, staff, Json.obj("date", day.toString(), "member_id", partnerMember.toString(), "leader_id", a.toString())).code());
        assertEquals("leader_unknown", app.call("PUT", path, staff, Json.obj("date", day.toString(), "member_id", w.toString(), "leader_id", pro("crew", "pending").toString())).code());
    }

    @Test
    void assignAndUnassignTellTheLeadersAndRefreshTheBoards() throws Exception {
        UUID lead = leader();
        UUID other = leader();
        UUID a = job(null, 1);
        String refresh = "assign.changed>staff";
        assertEquals(List.of("job.assigned>" + to(Recipient.pro(lead)), refresh), live(() -> assertEquals(200, assign(lead, item(a, 0)).status())));
        assertEquals(List.of("job.unassigned>" + to(Recipient.pro(lead)), "job.assigned>" + to(Recipient.pro(other)), refresh),
                live(() -> assertEquals(200, assign(other, item(a, 1)).status())));
        assertEquals(List.of("job.unassigned>" + to(Recipient.pro(other)), refresh), live(() -> assertEquals(200, assign(null, item(a, 2)).status())));
        // Nothing changed: no leader hears anything.
        assertTrue(live(() -> assertEquals(200, assign(null, item(a, 3)).status())).isEmpty());
    }

    @Test
    void twoBoardsOnTheSameVersionTheSecondGets409() throws Exception {
        UUID a = job(null, 1);
        assertEquals(200, assign(leader(), item(a, 0)).status());
        Res second = assign(leader(), item(a, 0));
        assertEquals(409, second.status(), second.toString());
        assertEquals("booking_changed", second.code());
    }

    @Test
    void anyWriterThatMovesABookingBumpsItsVersion() throws Exception {
        UUID a = job(null, 1);
        // A customer reschedule (another code path) after the board loaded: the board's version is stale.
        Sql.on(app.db, "UPDATE bookings SET visit_date = visit_date + 1 WHERE id = $1", a).update();
        assertEquals(1, row(a)[2]);
        assertEquals("booking_changed", assign(leader(), item(a, 0)).code());
        Sql.on(app.db, "UPDATE bookings SET start_hour = 10 WHERE id = $1", a).update();
        assertEquals(2, row(a)[2]);
        // Edits that do not move the job leave the version alone.
        Sql.on(app.db, "UPDATE bookings SET updated_at = now() WHERE id = $1", a).update();
        assertEquals(2, row(a)[2]);
    }

    @Test
    void aStatusResetToPaidUnassignsTheLeaderWithEventsAndTellsThem() throws Exception {
        UUID lead = leader();
        UUID a = job(lead, 2);
        List<String> got = live(() -> {
            Res r = app.call("POST", "/v1/admin/bookings/" + a + "/status", staff, Json.obj("status", 1L));
            assertEquals(200, r.status(), r.toString());
        });
        assertTrue(got.contains("job.unassigned>" + to(Recipient.pro(lead))), got.toString());
        assertTrue(got.contains("assign.changed>staff"), got.toString());
        assertEquals(List.of("assign:" + lead + ">-:staff", "status:2>1:staff"), events(a));
        assertNull(row(a)[1]);
        assertEquals(1, row(a)[2]);

        // A marketplace partner's job is left as before: no booking events.
        UUID partnerJob = job(pro("partner", "verified"), 2);
        assertEquals(200, app.call("POST", "/v1/admin/bookings/" + partnerJob + "/status", staff, Json.obj("status", 1L)).status());
        assertTrue(events(partnerJob).isEmpty());
    }

    @Test
    void swapRefusesPastDaysAndTellsEveryMovedWorker() throws Exception {
        UUID a = leader();
        UUID b = leader();
        String yesterday = LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(1).toString();
        Res past = app.call("POST", "/v1/admin/assign/swap", staff, Json.obj("date", yesterday, "leader_a", a.toString(), "leader_b", b.toString()));
        assertEquals(409, past.status(), past.toString());
        assertEquals("day_past", past.code());

        UUID wa = member(pool());
        UUID wb = member(pool());
        String path = "/v1/admin/assign/crew-days";
        assertEquals(200, app.call("PUT", path, staff, Json.obj("date", day.toString(), "member_id", wa.toString(), "leader_id", a.toString())).status());
        assertEquals(200, app.call("PUT", path, staff, Json.obj("date", day.toString(), "member_id", wb.toString(), "leader_id", b.toString())).status());
        List<String> got = live(() -> assertEquals(200, app.call("POST", "/v1/admin/assign/swap", staff,
                Json.obj("date", day.toString(), "leader_a", a.toString(), "leader_b", b.toString())).status()));
        assertTrue(got.contains("crew.day.offered>" + to(Recipient.member(wa))), got.toString());
        assertTrue(got.contains("crew.day.offered>" + to(Recipient.member(wb))), got.toString());
        assertTrue(got.contains("assign.changed>staff"), got.toString());
    }

    @Test
    void workerDayEventsAndNoCancelWhenThereWasNoDay() throws Exception {
        UUID a = leader();
        UUID w = member(pool());
        String path = "/v1/admin/assign/crew-days";
        Map<String, Object> give = Json.obj("date", day.toString(), "member_id", w.toString(), "leader_id", a.toString());
        Map<String, Object> take = Json.obj("date", day.toString(), "member_id", w.toString(), "leader_id", null);
        assertEquals(List.of("crew.day.offered>" + to(Recipient.member(w)), "assign.changed>staff"),
                live(() -> assertEquals(200, app.call("PUT", path, staff, give).status())));
        assertEquals(List.of("crew.day.cancelled>" + to(Recipient.member(w)), "assign.changed>staff"),
                live(() -> assertEquals(200, app.call("PUT", path, staff, take).status())));

        long before = audits(w);
        List<String> again = live(() -> {
            Res r = app.call("PUT", path, staff, take);
            assertEquals(200, r.status(), r.toString());
            assertNull(r.at("leader_id"));
        });
        assertTrue(again.isEmpty(), again.toString());
        assertEquals(before, audits(w));
    }
}
