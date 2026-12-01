package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Hub;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M3.2 team progress: steps land once whatever the retries (client op id, Idempotency-Key, parallel repeats), move only
 * forward (409 with the current state), memo edits are refused on a version the office moved past, the row and its
 * event commit together and go live after the commit, and the sync replays events after a cursor or asks for a reset.
 */
class TeamProgressAppTest {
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

    private static String phone() { return "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L); }

    private static UUID leader() {
        return Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, 'crew', 'verified') RETURNING id", phone()).query(UUID.class).single();
    }

    private static String token(UUID leader) { return Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), leader, Auth.Role.PRO); }

    private static LocalDate today() { return LocalDate.now(SEOUL); }

    private static UUID job(UUID leader, LocalDate visit) {
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, pro_id)
                VALUES ($1, $2, $3, '{"road_address":"서울 강남구 테헤란로 1","detail":"101동 101호"}'::jsonb, '11680', $4, 9, 2, 100000, 100000, $5) RETURNING id""",
                "TP" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), app.customer().id(), MoneyApp.SERVICE, visit, leader)
                .query(UUID.class).single();
    }

    private static Res post(String token, UUID job, String step, Object body, String... headers) throws Exception {
        return app.call("POST", "/v1/team/jobs/" + job + "/" + step, token, body, headers);
    }

    private static Map<String, Object> op(String id) { return Json.obj("client_op_id", id); }

    private static String newOp() { return UUID.randomUUID().toString(); }

    private static long events(UUID job, String kind) {
        return Sql.on(app.db, "SELECT count(*) FROM booking_events WHERE booking_id = $1 AND kind = $2", job, kind).query(Long.class).single();
    }

    private static String progress(UUID job) {
        return Sql.on(app.db, "SELECT progress FROM bookings WHERE id = $1", job).query(String.class).optional().orElse(null);
    }

    @Test
    void aRepeatedStepLandsOnce() throws Exception {
        UUID leader = leader();
        String t = token(leader);
        UUID job = job(leader, today());
        String opId = newOp();

        Res first = post(t, job, "arrive", op(opId));
        assertEquals(200, first.status(), first.toString());
        assertEquals("arrived", first.at("progress"));
        assertEquals(false, first.at("replayed"));
        long seq = ((Number) first.at("seq")).longValue();
        assertTrue(seq > 0);
        assertNotNull(Sql.on(app.db, "SELECT checked_in_at FROM bookings WHERE id = $1", job).query(Object.class).single());

        // The outbox retried after a lost answer: same op, no header. Nothing new is written.
        Res again = post(t, job, "arrive", op(opId));
        assertEquals(200, again.status(), again.toString());
        assertEquals(true, again.at("replayed"));
        assertEquals(seq, ((Number) again.at("seq")).longValue());
        assertEquals(1, events(job, "progress"));

        // With the Idempotency-Key the stored answer itself comes back.
        String keyed = newOp();
        Res start = post(t, job, "start", op(keyed), "idempotency-key", keyed);
        assertEquals(200, start.status(), start.toString());
        Res replayed = post(t, job, "start", op(keyed), "idempotency-key", keyed);
        assertEquals(200, replayed.status());
        assertEquals(List.of("true"), replayed.headers().get("idempotent-replayed"));
        assertEquals(2, events(job, "progress"));
    }

    @Test
    void aStepTheJobPassedIsAConflictWithTheCurrentState() throws Exception {
        UUID leader = leader();
        String t = token(leader);
        UUID job = job(leader, today());
        assertEquals(200, post(t, job, "start", op(newOp())).status());

        Res stale = post(t, job, "arrive", op(newOp()));
        assertEquals(409, stale.status(), stale.toString());
        assertEquals("progress_stale", stale.at("error", "code"));
        assertEquals("started", stale.at("error", "progress"));
        assertEquals("started", progress(job));
        assertEquals(1, events(job, "progress"));

        UUID tomorrow = job(leader, today().plusDays(1));
        Res early = post(t, tomorrow, "arrive", op(newOp()));
        assertEquals(409, early.status());
        assertEquals("not_visit_day", early.at("error", "code"));

        Res bad = post(t, job, "start", Json.obj("client_op_id", newOp(), "at", "2001-01-01T00:00:00Z"));
        assertEquals(400, bad.status());
        assertEquals("invalid_at", bad.at("error", "code"));
    }

    @Test
    void theCheckInTimeIsTheServersNotThePhones() throws Exception {
        UUID leader = leader();
        UUID job = job(leader, today());
        Instant tapped = Instant.now().minus(Duration.ofHours(2));
        assumeTrue(LocalDate.ofInstant(tapped, SEOUL).equals(today()), "two hours ago is still the visit day");
        Instant before = Instant.now().minusSeconds(5);

        assertEquals(200, post(token(leader), job, "arrive", Json.obj("client_op_id", newOp(), "at", tapped.toString())).status());
        Instant checkedIn = Sql.on(app.db, "SELECT checked_in_at FROM bookings WHERE id = $1", job)
                .query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
        assertFalse(checkedIn.isBefore(before), "an arrival sent late cannot backdate the on-time score or the no-show scan");
        assertEquals(tapped.toString(), Sql.on(app.db, "SELECT data->>'client_at' FROM booking_events WHERE booking_id = $1 AND kind = 'progress'", job)
                .query(String.class).single(), "the leader's own time stays in the event");
    }

    @Test
    void aDemoCrewNeverReachesARealJob() throws Exception {
        UUID demo = Sql.on(app.db, "INSERT INTO pros (phone, kind, status, demo) VALUES ($1, 'crew', 'verified', true) RETURNING id", phone())
                .query(UUID.class).single();
        String t = token(demo);
        long cursor = ((Number) app.call("GET", "/v1/team/sync", t, null).at("cursor")).longValue();
        UUID real = job(demo, today()); // a real booking wrongly pointing at the demo crew

        assertEquals(404, post(t, real, "arrive", op(newOp())).status());
        assertEquals(404, post(t, real, "notes", Json.obj("client_op_id", newOp(), "base_version", 0, "memo", "x")).status());
        assertEquals(0, events(real, "progress"));
        BookingEvents.append(app.db, real, "status", "1", "2", "staff", null, null, Json.obj());
        Res sync = app.call("GET", "/v1/team/sync?since=" + cursor, t, null);
        assertEquals(200, sync.status(), sync.toString());
        assertEquals(List.of(), sync.at("events"));
        assertEquals(List.of(), sync.at("jobs"));
    }

    @Test
    void parallelRepeatsOfOneStepWriteOneEvent() throws Exception {
        UUID leader = leader();
        String t = token(leader);
        UUID job = job(leader, today());
        String opId = newOp();
        List<Integer> codes = Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    codes.add(post(t, job, "arrive", op(opId)).status());
                } catch (Exception e) {
                    codes.add(-1);
                }
            }));
        }
        for (Thread th : threads) th.join();
        assertEquals(List.of(200, 200, 200, 200), codes);
        assertEquals(1, events(job, "progress"));
    }

    @Test
    void otherCrewsJobsAndTheSwitchHideTheRoutes() throws Exception {
        UUID leader = leader();
        UUID job = job(leader(), today());
        assertEquals(404, post(token(leader), job, "arrive", op(newOp())).status());
        Features.set(app.db, Features.TEAM_APP, false);
        UUID own = job(leader, today());
        assertEquals(404, post(token(leader), own, "arrive", op(newOp())).status());
        assertEquals(404, app.call("GET", "/v1/team/sync?since=1", token(leader), null).status());
        assertEquals(403, post(app.customer().token(), own, "arrive", op(newOp())).status());
    }

    @Test
    void completionRunsTheSharedRulesAndLogsTheStepWithIt() throws Exception {
        UUID leader = leader();
        String t = token(leader);
        UUID job = job(leader, today());
        assertEquals(200, post(t, job, "arrive", op(newOp())).status());
        List<String> photos = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String file = UUID.randomUUID().toString().replace("-", "") + ".jpg";
            Sql.on(app.db, "INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ('pro', $1, $2, 10)", leader, file).update();
            photos.add("/v1/files/" + file);
        }
        String opId = newOp();
        Map<String, Object> body = Json.obj("client_op_id", opId, "before_photos", List.of(photos.get(0)), "after_photos", List.of(photos.get(1)),
                "checklist", List.of(true, true, true, true));

        Res incomplete = post(t, job, "complete", Json.obj("client_op_id", newOp(), "before_photos", List.of(), "after_photos", List.of(),
                "checklist", List.of(true, true, true, true)));
        assertEquals(400, incomplete.status());
        assertEquals("arrived", progress(job), "a refused completion leaves the progress alone");

        Res done = post(t, job, "complete", body);
        assertEquals(200, done.status(), done.toString());
        assertEquals("done", done.at("progress"));
        assertEquals(3L, ((Number) done.at("status")).longValue());
        assertEquals(1L, Sql.on(app.db, "SELECT count(*) FROM settlements WHERE booking_id = $1", job).query(Long.class).single());
        assertEquals(2, events(job, "progress"));

        Res again = post(t, job, "complete", body);
        assertEquals(200, again.status(), again.toString());
        assertEquals(true, again.at("replayed"));
        assertEquals(2, events(job, "progress"));
        assertEquals(409, post(t, job, "complete", Json.obj("client_op_id", newOp(), "before_photos", List.of(photos.get(0)),
                "after_photos", List.of(photos.get(1)), "checklist", List.of(true, true, true, true))).status());
    }

    @Test
    void aMemoOnAVersionTheOfficeMovedPastIsRefused() throws Exception {
        UUID leader = leader();
        String t = token(leader);
        UUID job = job(leader, today());
        long version = ((Number) app.call("GET", "/v1/team/jobs/" + job, t, null).at("version")).longValue();
        String opId = newOp();
        Map<String, Object> memo = Json.obj("client_op_id", opId, "base_version", version, "memo", "주차는 지하 2층");
        assertEquals(200, post(t, job, "notes", memo).status());
        assertEquals("주차는 지하 2층", app.call("GET", "/v1/team/jobs/" + job, t, null).at("team_memo"));
        // The leader's own steps are not edits: the next memo on the same version still lands.
        assertEquals(200, post(t, job, "arrive", op(newOp())).status());
        assertEquals(200, post(t, job, "notes", Json.obj("client_op_id", newOp(), "base_version", version, "memo", "현관 비번 문자 확인")).status());

        Sql.on(app.db, "UPDATE bookings SET start_hour = 13 WHERE id = $1", job).update(); // the office moved the slot
        Res stale = post(t, job, "notes", Json.obj("client_op_id", newOp(), "base_version", version, "memo", "늦은 메모"));
        assertEquals(409, stale.status(), stale.toString());
        assertEquals("booking_changed", stale.at("error", "code"));
        assertEquals(version + 1, ((Number) stale.at("error", "version")).longValue());
        assertEquals("현관 비번 문자 확인", Sql.on(app.db, "SELECT team_memo FROM bookings WHERE id = $1", job).query(String.class).single());
        // A late retry of the first memo is a replay, not a conflict.
        Res replay = post(t, job, "notes", memo);
        assertEquals(200, replay.status());
        assertEquals(true, replay.at("replayed"));
    }

    @Test
    void stepsGoLiveToTheLeaderAndTheOfficeAfterTheCommit() throws Exception {
        UUID leader = leader();
        UUID job = job(leader, today());
        Hub hub = app.bean(Hub.class);
        List<Hub.Event> seen = Collections.synchronizedList(new ArrayList<>());
        Consumer<Hub.Event> sub = e -> {
            if ("job.progress".equals(e.kind())) seen.add(e);
        };
        hub.subscribe(sub);
        try {
            assertEquals(200, post(token(leader), job, "arrive", op(newOp())).status());
        } finally {
            hub.unsubscribe(sub);
        }
        assertTrue(seen.stream().anyMatch(e -> e.to().equals(Recipient.pro(leader))), seen.toString());
        assertTrue(seen.stream().anyMatch(e -> e.to().equals(Recipient.STAFF)), seen.toString());
        Map<?, ?> data = (Map<?, ?>) seen.get(0).data();
        assertEquals(job.toString(), data.get("booking_id"));
        assertEquals("arrived", data.get("step"));
    }

    @Test
    void pushesGoOutOnlyWhileNoSocketIsOpen() {
        UUID leader = leader();
        Hub hub = app.bean(Hub.class);
        Notify notify = app.bean(Notify.class);
        String sql = "SELECT count(*) FROM notifications WHERE owner_role = 'pro' AND owner_id = $1";
        Object socket = new Object();
        hub.join(socket, new Auth.Caller(leader, Auth.Role.PRO));
        try {
            notify.liveOrPush(Recipient.pro(leader), "job.assigned", "새 현장이 배정됐어요", "2026-12-10", Json.obj("booking_id", UUID.randomUUID().toString()));
        } finally {
            hub.leave(socket);
        }
        assertEquals(0L, Sql.on(app.db, sql, leader).query(Long.class).single(), "live socket: event only, no inbox row or push");
        notify.liveOrPush(Recipient.pro(leader), "job.assigned", "새 현장이 배정됐어요", "2026-12-10", Json.obj("booking_id", UUID.randomUUID().toString()));
        assertEquals(1L, Sql.on(app.db, sql, leader).query(Long.class).single(), "socket closed: inbox row and push");
    }

    @Test
    void syncMovesTheCursorToTheHeadWhenNoneOfTheEventsAreTheLeaders() throws Exception {
        UUID leader = leader();
        String t = token(leader);
        long cursor = ((Number) app.call("GET", "/v1/team/sync", t, null).at("cursor")).longValue();
        UUID others = job(leader(), today());
        long last = BookingEvents.append(app.db, others, "status", "1", "2", "staff", null, null, Json.obj());

        Res quiet = app.call("GET", "/v1/team/sync?since=" + cursor, t, null);
        assertEquals(200, quiet.status(), quiet.toString());
        assertEquals(false, quiet.at("reset"));
        assertEquals(List.of(), quiet.at("events"));
        assertTrue(((Number) quiet.at("cursor")).longValue() >= last, "the next tick starts after the install's events, not before them");
    }

    @Test
    void syncReplaysAfterTheCursorAndResetsPastTheWindow() throws Exception {
        UUID leader = leader();
        String t = token(leader);
        UUID job = job(leader, today());
        UUID moved = job(leader, today());

        Res first = app.call("GET", "/v1/team/sync", t, null);
        assertEquals(200, first.status(), first.toString());
        assertEquals(true, first.at("reset"));
        long cursor = ((Number) first.at("cursor")).longValue();

        assertEquals(200, post(t, job, "arrive", op(newOp())).status());
        UUID other = leader();
        Sql.on(app.db, "UPDATE bookings SET pro_id = $2 WHERE id = $1", moved, other).update();
        BookingEvents.append(app.db, moved, "assign", leader.toString(), other.toString(), "staff", null, null, Json.obj());

        Res next = app.call("GET", "/v1/team/sync?since=" + cursor, t, null);
        assertEquals(200, next.status(), next.toString());
        assertEquals(false, next.at("reset"));
        List<?> events = (List<?>) next.at("events");
        assertTrue(events.stream().anyMatch(e -> job.toString().equals(((Map<?, ?>) e).get("booking_id")) && "arrived".equals(((Map<?, ?>) e).get("to"))),
                events.toString());
        List<?> jobs = (List<?>) next.at("jobs");
        Map<?, ?> view = (Map<?, ?>) jobs.stream().filter(j -> job.toString().equals(((Map<?, ?>) j).get("id"))).findFirst().orElseThrow();
        assertEquals("arrived", view.get("progress"));
        assertFalse(view.containsKey("pro_id"));
        assertEquals(List.of(moved.toString()), next.at("removed"));
        assertTrue(events.stream().noneMatch(e -> other.toString().equals(((Map<?, ?>) e).get("to"))), "other leaders' ids stay hidden");
        long after = ((Number) next.at("cursor")).longValue();
        assertTrue(after > cursor);

        // A phone that stayed away past the replay window refetches its jobs instead.
        Sql.on(app.db, "UPDATE booking_events SET at = now() - interval '25 hours' WHERE booking_id = $1", job).update();
        long firstOwn = Sql.on(app.db, "SELECT min(id) FROM booking_events WHERE booking_id = $1", job).query(Long.class).single();
        Res expired = app.call("GET", "/v1/team/sync?since=" + (firstOwn - 1), t, null);
        assertEquals(true, expired.at("reset"));
        // A cursor ahead of every event (a restored database) resets instead of stalling.
        long head = ((Number) expired.at("cursor")).longValue();
        assertEquals(true, app.call("GET", "/v1/team/sync?since=" + (head + 1_000), t, null).at("reset"));
        assertEquals(400, app.call("GET", "/v1/team/sync?since=-1", t, null).status());
    }
}
