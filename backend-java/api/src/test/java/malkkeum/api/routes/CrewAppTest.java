package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.CrewJobs;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M3.3 worker pool: hidden while feature.team_app is off; the admin adds workers and sets base wages; offers carry the
 * wage and respect days off; workers answer only their own pending offers; leaders ask, propose, cancel and release; the
 * office approves or declines; removal ends the worker's days; the crew_days job auto-accepts at 23:00 and reminds once.
 */
class CrewAppTest {
    private static MoneyApp app;
    private String admin;
    private String staff;
    /** A day of its own per test, far out, so rows of other tests on the shared database never mix in. */
    private LocalDate day;

    @BeforeAll
    static void boot() throws Exception {
        // dev mode: without a Solapi sender only a dev app queues texts, and the reminder test counts them
        Optional<MoneyApp> m = MoneyApp.boot(true);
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
        admin = app.staffToken("admin");
        staff = app.staffToken("consultant");
        day = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(ThreadLocalRandom.current().nextInt(400, 3_000));
    }

    private static String phone() { return "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L); }

    private static String token(UUID id, Auth.Role role) { return Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), id, role); }

    private static UUID leader() {
        return Sql.on(app.db, "INSERT INTO pros (phone, kind, status, name) VALUES ($1, 'crew', 'verified', '한빛') RETURNING id", phone()).query(UUID.class).single();
    }

    /** A pool worker added through the console, with {@code wage}. */
    private UUID worker(Long wage) throws Exception {
        Res r = app.call("POST", "/v1/admin/workers", admin, Json.obj("name", "이민수", "phone", phone(), "base_day_wage", wage));
        assertEquals(201, r.status(), r.toString());
        return UUID.fromString((String) r.at("id"));
    }

    private Res offer(UUID member, UUID leader) throws Exception {
        return app.call("PUT", "/v1/admin/assign/crew-days", staff, Json.obj("date", day.toString(), "member_id", member.toString(), "leader_id", leader.toString()));
    }

    private static Object[] dayRow(UUID member, LocalDate d) {
        return Sql.on(app.db, "SELECT id, status, wage, reject_reason, pro_id FROM crew_days WHERE member_id = $1 AND work_date = $2", member, d)
                .query((rs, n) -> new Object[] {rs.getLong(1), rs.getString(2), rs.getObject(3) == null ? null : rs.getLong(3), rs.getString(4), rs.getObject(5, UUID.class)})
                .optional().orElse(null);
    }

    private static long num(Object o) { return ((Number) o).longValue(); }

    private static String range(LocalDate d) { return "?from=" + d + "&to=" + d; }

    @Test
    void hiddenWhileTheTeamAppIsOff() throws Exception {
        UUID w = worker(100_000L);
        String lead = token(leader(), Auth.Role.PRO);
        Features.set(app.db, Features.TEAM_APP, false);
        assertEquals(404, app.call("GET", "/v1/admin/workers", staff, null).status());
        assertEquals(404, app.call("GET", "/v1/admin/crew-requests", staff, null).status());
        assertEquals(404, app.call("GET", "/v1/team/crew" + range(day), lead, null).status());
        assertEquals(404, app.call("GET", "/v1/team/worker/days" + range(day), token(w, Auth.Role.MEMBER), null).status());
    }

    @Test
    void theAdminAddsWorkersAndSetsWagesThatOffersCarry() throws Exception {
        assertEquals(403, app.call("POST", "/v1/admin/workers", staff, Json.obj("name", "김", "phone", phone())).status(), "staff only read the pool");
        assertEquals("wage_out_of_range", app.call("POST", "/v1/admin/workers", admin, Json.obj("name", "김", "phone", phone(), "base_day_wage", -1L)).code());
        UUID w = worker(null);
        UUID l = leader();
        assertEquals(200, offer(w, l).status());
        assertNull(dayRow(w, day)[2], "no wage set yet");
        Res set = app.call("PUT", "/v1/admin/workers/" + w + "/wage", admin, Json.obj("base_day_wage", 130_000L));
        assertEquals(200, set.status(), set.toString());
        assertEquals(1L, num(set.at("days_filled")));
        assertEquals(130_000L, dayRow(w, day)[2], "a coming day without a wage gets it");
        assertEquals(403, app.call("PUT", "/v1/admin/workers/" + w + "/wage", staff, Json.obj("base_day_wage", 1L)).status());
        UUID w2 = worker(150_000L);
        assertEquals(200, offer(w2, l).status());
        assertEquals(150_000L, dayRow(w2, day)[2], "a new offer copies the base wage");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pool = (List<Map<String, Object>>) app.call("GET", "/v1/admin/workers", staff, null).at("workers");
        assertTrue(pool.stream().anyMatch(m -> m.get("id").equals(w2.toString()) && m.get("base_day_wage") instanceof Number n && n.longValue() == 150_000L));
    }

    @Test
    void workersAnswerOnlyTheirOwnPendingOffersAndMarkDaysOff() throws Exception {
        UUID w = worker(120_000L);
        UUID other = worker(120_000L);
        UUID l = leader();
        String me = token(w, Auth.Role.MEMBER);
        assertEquals(200, offer(w, l).status());
        long id = (long) dayRow(w, day)[0];
        Res mine = app.call("GET", "/v1/team/worker/days" + range(day), me, null);
        assertEquals(200, mine.status(), mine.toString());
        assertEquals("한빛", ((List<?>) mine.at("days")).isEmpty() ? null : Json.str(((List<?>) mine.at("days")).get(0), "leader_name"));
        assertEquals(404, app.call("POST", "/v1/team/worker/days/" + id + "/accept", token(other, Auth.Role.MEMBER), null).status(), "another worker's day");
        assertEquals(403, app.call("POST", "/v1/team/worker/days/" + id + "/accept", token(l, Auth.Role.PRO), null).status(), "a leader is not a worker");
        assertEquals(200, app.call("POST", "/v1/team/worker/days/" + id + "/accept", me, null).status());
        assertEquals("accepted", dayRow(w, day)[1]);
        assertEquals("day_decided", app.call("POST", "/v1/team/worker/days/" + id + "/reject", me, Json.obj("reason", "x")).code());

        // a rejection with a reason, then a fresh offer from the board
        assertEquals(200, offer(other, l).status());
        long id2 = (long) dayRow(other, day)[0];
        String them = token(other, Auth.Role.MEMBER);
        assertEquals(200, app.call("POST", "/v1/team/worker/days/" + id2 + "/reject", them, Json.obj("reason", "병원 예약")).status());
        assertEquals("병원 예약", dayRow(other, day)[3]);

        // days off: not today, not while a day stands, and an offer on a day off is refused
        String today = LocalDate.now(ZoneId.of("Asia/Seoul")).toString();
        assertEquals("day_too_soon", app.call("PUT", "/v1/team/worker/days-off", me, Json.obj("date", today, "off", true)).code());
        // days off only reach MAX_RANGE_DAYS ahead, so this part uses a near day rather than the far random one
        LocalDate soon = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(ThreadLocalRandom.current().nextLong(2, TeamRoutes.MAX_RANGE_DAYS));
        Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date) VALUES ($1, $2, $3)", w, l, soon).update();
        assertEquals("day_offered", app.call("PUT", "/v1/team/worker/days-off", me, Json.obj("date", soon.toString(), "off", true)).code());
        LocalDate next = soon.plusDays(1);
        assertEquals(200, app.call("PUT", "/v1/team/worker/days-off", me, Json.obj("date", next.toString(), "off", true)).status());
        Res offOffer = app.call("PUT", "/v1/admin/assign/crew-days", staff, Json.obj("date", next.toString(), "member_id", w.toString(), "leader_id", l.toString()));
        assertEquals("worker_day_off", offOffer.code());
        assertEquals(List.of(next.toString()), app.call("GET", "/v1/team/worker/days" + range(next), me, null).at("days_off"));
        assertEquals(200, app.call("PUT", "/v1/team/worker/days-off", me, Json.obj("date", next.toString(), "off", false)).status());
        assertEquals(200, app.call("PUT", "/v1/admin/assign/crew-days", staff, Json.obj("date", next.toString(), "member_id", w.toString(), "leader_id", l.toString())).status());
    }

    @Test
    void aPastPendingDayCannotBeAnswered() throws Exception {
        UUID w = worker(100_000L);
        UUID l = leader();
        LocalDate past = LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(3);
        long id = Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date) VALUES ($1, $2, $3) RETURNING id", w, l, past).query(Long.class).single();
        assertEquals("day_past", app.call("POST", "/v1/team/worker/days/" + id + "/accept", token(w, Auth.Role.MEMBER), null).code());
    }

    @Test
    void leadersAskProposeCancelAndTheOfficeAnswers() throws Exception {
        UUID w = worker(110_000L);
        UUID l = leader();
        UUID otherLeader = leader();
        String lead = token(l, Auth.Role.PRO);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> free = (List<Map<String, Object>>) app.call("GET", "/v1/team/crew/available?date=" + day, lead, null).at("workers");
        assertTrue(free.stream().anyMatch(m -> m.get("id").equals(w.toString())));
        assertEquals(403, app.call("POST", "/v1/team/crew/requests", token(w, Auth.Role.MEMBER), Json.obj("date", day.toString())).status());
        assertEquals("headcount", app.call("POST", "/v1/team/crew/requests", lead, Json.obj("date", day.toString(), "member_id", w.toString(), "headcount", 2)).code());
        Res p = app.call("POST", "/v1/team/crew/requests", lead, Json.obj("date", day.toString(), "member_id", w.toString(), "note", "지난번 함께한 분"));
        assertEquals(201, p.status(), p.toString());
        long proposal = num(p.at("id"));
        assertEquals("request_exists", app.call("POST", "/v1/team/crew/requests", lead, Json.obj("date", day.toString(), "member_id", w.toString())).code());
        assertEquals(404, app.call("POST", "/v1/team/crew/requests/" + proposal + "/cancel", token(otherLeader, Auth.Role.PRO), null).status());

        // the office approves the proposal: the worker gets a pending offer at their wage for that leader
        assertEquals(200, app.call("POST", "/v1/admin/crew-requests/" + proposal + "/decide", staff, Json.obj("approve", true)).status());
        Object[] d = dayRow(w, day);
        assertEquals("pending", d[1]);
        assertEquals(110_000L, d[2]);
        assertEquals(l, d[4]);
        assertEquals("request_closed", app.call("POST", "/v1/admin/crew-requests/" + proposal + "/decide", staff, Json.obj("approve", false)).code());
        assertEquals("request_closed", app.call("POST", "/v1/team/crew/requests/" + proposal + "/cancel", lead, null).code());
        assertFalse(((List<?>) app.call("GET", "/v1/team/crew/available?date=" + day, lead, null).at("workers")).stream()
                .anyMatch(m -> w.toString().equals(Json.str(m, "id"))), "a taken worker is not offered again");

        // another leader cannot propose the taken worker; an office approval for them would be 409 too
        String other = token(otherLeader, Auth.Role.PRO);
        assertEquals("worker_taken", app.call("POST", "/v1/team/crew/requests", other, Json.obj("date", day.toString(), "member_id", w.toString())).code());
        long any = num(app.call("POST", "/v1/team/crew/requests", other, Json.obj("date", day.toString(), "headcount", 2)).at("id"));
        assertEquals("member_required", app.call("POST", "/v1/admin/crew-requests/" + any + "/decide", staff, Json.obj("approve", true)).code());
        assertEquals("worker_taken",
                app.call("POST", "/v1/admin/crew-requests/" + any + "/decide", staff, Json.obj("approve", true, "member_ids", List.of(w.toString()))).code());
        assertEquals(200, app.call("POST", "/v1/admin/crew-requests/" + any + "/decide", staff, Json.obj("approve", false)).status());
        assertEquals("declined", Sql.on(app.db, "SELECT status FROM crew_requests WHERE id = $1", any).query(String.class).single());

        // a plain ask is cancelled by its leader
        long ask = num(app.call("POST", "/v1/team/crew/requests", lead, Json.obj("date", day.toString(), "headcount", 3)).at("id"));
        assertEquals(200, app.call("POST", "/v1/team/crew/requests/" + ask + "/cancel", lead, null).status());

        // the leader's roster shows the worker with phone and wage; release frees the day
        Res crew = app.call("GET", "/v1/team/crew" + range(day), lead, null);
        assertEquals(200, crew.status(), crew.toString());
        Object row = ((List<?>) crew.at("days")).get(0);
        assertNotNull(Json.str(row, "phone"));
        assertEquals(2, ((List<?>) crew.at("requests")).size(), "the proposal and the cancelled ask; the other leader's are not here");
        long dayId = (long) d[0];
        assertEquals(404, app.call("DELETE", "/v1/team/crew/days/" + dayId, other, null).status());
        assertEquals(200, app.call("DELETE", "/v1/team/crew/days/" + dayId, lead, null).status());
        assertNull(dayRow(w, day));
    }

    @Test
    void theStoreReviewDemoCrewNeverSeesThePool() throws Exception {
        worker(100_000L);
        UUID demo = Sql.on(app.db, "INSERT INTO pros (phone, kind, status, name, demo) VALUES ($1, 'crew', 'verified', '데모', true) RETURNING id", phone())
                .query(UUID.class).single();
        String lead = token(demo, Auth.Role.PRO);
        Res free = app.call("GET", "/v1/team/crew/available?date=" + day, lead, null);
        assertEquals(200, free.status(), free.toString());
        assertEquals(List.of(), free.at("workers"));
        assertEquals(403, app.call("POST", "/v1/team/crew/requests", lead, Json.obj("date", day.toString())).status());
    }

    @Test
    void removingAWorkerEndsSignInAndTheirComingDays() throws Exception {
        UUID w = worker(100_000L);
        UUID l = leader();
        assertEquals(200, offer(w, l).status());
        assertEquals(403, app.call("POST", "/v1/admin/workers/" + w + "/remove", staff, null).status());
        Res r = app.call("POST", "/v1/admin/workers/" + w + "/remove", admin, null);
        assertEquals(200, r.status(), r.toString());
        assertEquals(1L, num(r.at("days_removed")));
        assertNull(dayRow(w, day));
        assertEquals(403, app.call("GET", "/v1/team/worker/days" + range(day), token(w, Auth.Role.MEMBER), null).status());
        assertEquals(404, app.call("POST", "/v1/admin/workers/" + w + "/remove", admin, null).status());

        // the console adds the removed worker back: the same row, active, with the new name and wage
        String ph = Sql.on(app.db, "SELECT phone FROM team_members WHERE id = $1", w).query(String.class).single();
        Res back = app.call("POST", "/v1/admin/workers", admin, Json.obj("name", "이민수B", "phone", ph, "base_day_wage", 90_000L));
        assertEquals(201, back.status(), back.toString());
        assertEquals(w.toString(), back.at("id"));
        assertEquals("active|이민수B|90000", Sql.on(app.db, "SELECT invite_status || '|' || name || '|' || base_day_wage FROM team_members WHERE id = $1", w)
                .query(String.class).single());
        assertEquals(200, app.call("GET", "/v1/team/worker/days" + range(day), token(w, Auth.Role.MEMBER), null).status(), "signs in again");
        assertEquals("worker_exists", app.call("POST", "/v1/admin/workers", admin, Json.obj("name", "김", "phone", ph)).code(), "an active worker is not added twice");
    }

    @Test
    void anAnswerAfter23LosesToTheAutoAcceptEvenBeforeTheJobRuns() throws Exception {
        UUID w = worker(100_000L);
        UUID l = leader();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        long id = Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date, offered_at) VALUES ($1, $2, $3, now() - interval '2 days') RETURNING id",
                w, l, today).query(Long.class).single();
        Res r = app.call("POST", "/v1/team/worker/days/" + id + "/reject", token(w, Auth.Role.MEMBER), Json.obj("reason", "늦은 거절"));
        assertEquals(409, r.status(), r.toString());
        assertEquals("day_decided", r.code());
        assertEquals("auto_accepted", dayRow(w, today)[1]);
        assertNull(dayRow(w, today)[3], "the late reason is not kept");
    }

    @Test
    void leadersSeeWorkerPhonesOnlyFromYesterdayAndNotForRemovedWorkers() throws Exception {
        UUID w = worker(100_000L);
        UUID gone = worker(100_000L);
        UUID l = leader();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date, status) VALUES ($1, $3, $4, 'accepted'), ($1, $3, $5, 'accepted'), ($2, $3, $4, 'accepted')",
                w, gone, l, today.minusDays(1), today.minusDays(3)).update();
        assertEquals(200, app.call("POST", "/v1/admin/workers/" + gone + "/remove", admin, null).status());
        Res crew = app.call("GET", "/v1/team/crew?from=" + today.minusDays(3) + "&to=" + today.minusDays(1), token(l, Auth.Role.PRO), null);
        assertEquals(200, crew.status(), crew.toString());
        Map<String, Object> phones = new java.util.HashMap<>();
        for (Object row : (List<?>) crew.at("days")) phones.put(Json.str(row, "member_id") + "@" + Json.str(row, "date"), Json.str(row, "phone"));
        assertNotNull(phones.get(w + "@" + today.minusDays(1)), "yesterday's worker can still be called");
        assertTrue(phones.containsKey(w + "@" + today.minusDays(3)) && phones.get(w + "@" + today.minusDays(3)) == null, "older days hide the phone");
        assertTrue(phones.containsKey(gone + "@" + today.minusDays(1)) && phones.get(gone + "@" + today.minusDays(1)) == null, "a removed worker's phone is hidden");
    }

    @Test
    void daysOffStopAtTheReadableRange() throws Exception {
        String me = token(worker(100_000L), Auth.Role.MEMBER);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        assertEquals("day_too_far", app.call("PUT", "/v1/team/worker/days-off", me, Json.obj("date", today.plusDays(TeamRoutes.MAX_RANGE_DAYS + 1).toString(), "off", true)).code());
        assertEquals(200, app.call("PUT", "/v1/team/worker/days-off", me, Json.obj("date", today.plusDays(TeamRoutes.MAX_RANGE_DAYS).toString(), "off", true)).status());
    }

    @Test
    void theReminderTextsWorkersWithoutPushAndEveryoneWhileSmsWorkerIsOn() throws Exception {
        CrewJobs job = app.bean(CrewJobs.class);
        UUID noPush = worker(100_000L);
        UUID withPush = worker(100_000L);
        UUID l = leader();
        Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date, status) VALUES ($1, $3, $4, 'accepted'), ($2, $3, $4, 'accepted')", noPush, withPush, l, day).update();
        Sql.on(app.db, "INSERT INTO push_tokens (token, owner_role, owner_id, platform) VALUES ($1, 'member', $2, 'android')", "crew-test-" + withPush, withPush).update();
        // the dev app's fake send deletes a sent text at once; keep reminder rows so the counts below do not race it
        app.db.sql("CREATE FUNCTION test_keep_crew_texts() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$").update();
        app.db.sql("CREATE TRIGGER test_keep_crew_texts BEFORE DELETE ON notification_outbox FOR EACH ROW WHEN (OLD.kind = 'crew.day.reminder')"
                + " EXECUTE FUNCTION test_keep_crew_texts()").update();
        try {
            remindAndCount(job, noPush, withPush, l);
        } finally {
            app.db.sql("DROP TRIGGER test_keep_crew_texts ON notification_outbox").update();
            app.db.sql("DROP FUNCTION test_keep_crew_texts()").update();
        }
    }

    private void remindAndCount(CrewJobs job, UUID noPush, UUID withPush, UUID l) {
        job.pass(CrewDays.remindFrom(day).plusSeconds(60));
        assertEquals(1L, texts(noPush), "no push token: the reminder goes by SMS with sms.worker off");
        assertEquals(0L, texts(withPush), "a phone with push gets the push only");
        assertEquals(1L, reminders(withPush));

        LocalDate next = day.plusDays(1);
        Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date, status) VALUES ($1, $2, $3, 'accepted')", withPush, l, next).update();
        Features.set(app.db, Features.SMS_WORKER, true);
        try {
            job.pass(CrewDays.remindFrom(next).plusSeconds(60));
        } finally {
            Features.set(app.db, Features.SMS_WORKER, false);
        }
        assertEquals(1L, texts(withPush), "sms.worker on: texted as well");
    }

    private static long texts(UUID member) {
        return Sql.on(app.db, "SELECT count(*) FROM notification_outbox o JOIN team_members m ON m.phone = o.phone WHERE m.id = $1 AND o.kind = 'crew.day.reminder'", member)
                .query(Long.class).single();
    }

    @Test
    void theJobAutoAcceptsAt23AndRemindsOnceFrom19() throws Exception {
        CrewJobs job = app.bean(CrewJobs.class);
        UUID early = worker(100_000L);
        UUID late = worker(100_000L);
        UUID declined = worker(100_000L);
        UUID l = leader();
        Instant cut = CrewDays.deadline(day);
        Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date, offered_at) VALUES ($1, $3, $4, $5), ($2, $3, $4, $6)",
                early, late, l, day, java.time.OffsetDateTime.ofInstant(cut.minusSeconds(86_400), java.time.ZoneOffset.UTC),
                java.time.OffsetDateTime.ofInstant(cut.plusSeconds(60), java.time.ZoneOffset.UTC)).update();
        Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date, status) VALUES ($1, $2, $3, 'rejected')", declined, l, day).update();
        // the leader's first job is an imported booking: automation may not name it
        UUID user = app.customer().id();
        Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, pro_id, channel)
                VALUES ($1, $2, $3, '{"road_address":"서울 강남구 테헤란로 1"}'::jsonb, '11680', $4, 9, 2, 100000, 100000, $5, 'import')""",
                "CJ" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE, day, l).update();

        // another leader's first job is an app booking: it is named
        UUID named = worker(100_000L);
        UUID l2 = leader();
        Sql.on(app.db, "INSERT INTO crew_days (member_id, pro_id, work_date, status) VALUES ($1, $2, $3, 'accepted')", named, l2, day).update();
        Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, pro_id)
                VALUES ($1, $2, $3, '{"road_address":"서울 마포구 월드컵로 1"}'::jsonb, '11440', $4, 10, 2, 100000, 100000, $5)""",
                "CJ" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE, day, l2).update();

        Features.set(app.db, Features.TEAM_APP, false);
        job.pass(cut.plusSeconds(1));
        assertEquals("pending", dayRow(early, day)[1], "nothing runs while the team app is off");
        Features.set(app.db, Features.TEAM_APP, true);

        Instant evening = CrewDays.remindFrom(day).plusSeconds(1800);
        job.pass(evening.minusSeconds(3600));
        assertEquals(0L, reminders(early), "not before 19:00");
        job.pass(evening);
        assertEquals(1L, reminders(early));
        assertEquals(1L, reminders(late));
        assertEquals(0L, reminders(declined), "a rejected day gets no reminder");
        String body = Sql.on(app.db, "SELECT data->>'body' FROM notifications WHERE owner_role = 'member' AND owner_id = $1 AND kind = 'crew.day.reminder'", early).query(String.class).single();
        assertTrue(body.contains("한빛") && body.contains("23시"), body);
        assertFalse(body.contains("첫 작업"), "an imported booking is not named: " + body);
        String namedBody = Sql.on(app.db, "SELECT data->>'body' FROM notifications WHERE owner_role = 'member' AND owner_id = $1 AND kind = 'crew.day.reminder'", named)
                .query(String.class).single();
        assertTrue(namedBody.contains("첫 작업 10시, 서울 마포구") && !namedBody.contains("23시"), "accepted, app booking named: " + namedBody);
        job.pass(evening.plusSeconds(600));
        assertEquals(1L, reminders(early), "once");

        job.pass(cut.minusSeconds(1));
        assertEquals("pending", dayRow(early, day)[1]);
        job.pass(cut);
        assertEquals("auto_accepted", dayRow(early, day)[1]);
        assertEquals("pending", dayRow(late, day)[1], "offered after 23:00: the worker still answers");
        assertEquals("rejected", dayRow(declined, day)[1]);
    }

    private static long reminders(UUID member) {
        return Sql.on(app.db, "SELECT count(*) FROM notifications WHERE owner_role = 'member' AND owner_id = $1 AND kind = 'crew.day.reminder'", member)
                .query(Long.class).single();
    }
}
