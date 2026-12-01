package malkkeum.api.routes;

import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Replayable;
import malkkeum.domain.Req;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Team app writes and the sync cursor (M3.2, behind feature.team_app). A leader's arrive, start and complete steps and
 * memo edits may come from an offline outbox, late and more than once: each carries a client op id (also sent as the
 * Idempotency-Key), lands once, and a repeat answers 200 with the current state. Steps only move forward; a step the
 * job already passed is 409 progress_stale with the current state, and a memo edit naming an old version is 409
 * booking_changed. The booking row and its booking_events row commit in one transaction and the live event goes out
 * after the commit. GET /v1/team/sync hands the app every event after its cursor with fresh job views.
 */
@RestController
public class TeamProgressRoutes {
    /** A queued step may be this old when it finally reaches the server (a phone offline over a weekend is not). */
    static final Duration AT_PAST = Duration.ofHours(48);
    /** ... and a phone clock this far ahead. */
    static final Duration AT_FUTURE = Duration.ofMinutes(5);
    /** A cursor older than this gets a reset (refetch the jobs) instead of a replay. */
    static final Duration REPLAY_WINDOW = Duration.ofHours(24);
    /** An arrival that reaches the server later than this (from the outbox) no longer tells the customer the crew is at the door. */
    static final Duration ARRIVAL_NOTICE_WINDOW = Duration.ofMinutes(30);
    static final int SYNC_PAGE = 200;
    /**
     * Event ids are taken before commit, so a low id can commit after a higher one was synced. Each sync re-reads this
     * many ids below the cursor; the app applies job views idempotently, so a repeat costs nothing.
     */
    static final int LATE_COMMIT_OVERLAP = 100;
    static final int OP_ID_MAX = 100;
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);

    /** The field steps in order. A step may follow any earlier one (a forgotten start does not block the completion). */
    enum Step {
        ARRIVED("arrived"), STARTED("started"), DONE("done");

        final String value;

        Step(String value) { this.value = value; }

        static int rank(String progress) {
            if (progress == null) return -1;
            for (Step s : values()) if (s.value.equals(progress)) return s.ordinal();
            throw ApiError.internal("unknown progress " + progress, null);
        }
    }

    /** Null when {@code step} may go on a job in {@code status} at {@code progress}, else the 409 code. */
    static String refusal(Step step, short status, String progress) {
        if (status != BookingStatus.TEAM_ASSIGNED.asI16()) return "booking_closed";
        if (Step.rank(progress) >= step.ordinal()) return "progress_stale";
        return null;
    }

    /** The client's time of the step: absent is now; outside now-48 h .. now+5 min is 400 invalid_at. */
    static Instant clientAt(String raw, Instant now) {
        if (raw == null) return now;
        Instant at = RustTime.parseRfc3339(raw).orElseThrow(() -> ApiError.badRequest("invalid_at"));
        if (at.isBefore(now.minus(AT_PAST)) || at.isAfter(now.plus(AT_FUTURE))) throw ApiError.badRequest("invalid_at");
        return at;
    }

    static String opId(String raw) {
        String op = raw == null ? "" : RustStr.trim(raw);
        if (op.isEmpty() || op.length() > OP_ID_MAX) throw ApiError.badRequest("invalid_client_op_id");
        return op;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record StepBody(@Req String clientOpId, @Body.Default String at) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record CompleteBody(@Req String clientOpId, @Body.Default String at, @Req List<String> beforePhotos, @Req List<String> afterPhotos,
            @Req List<Boolean> checklist, @Body.Default String checkInOverride) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record MemoBody(@Req String clientOpId, @Req long baseVersion, @Req String memo) {}

    /** The locked job as a step sees it. */
    record Job(UUID id, UUID proId, UUID userId, String number, short status, String progress, int version, LocalDate visit) {
        Map<String, Object> state() {
            return Json.obj("booking_id", id.toString(), "status", (long) status, "progress", progress, "version", (long) version);
        }
    }

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Notify notify;
    private final ChatRoutes chat;
    private final TeamRoutes team;

    public TeamProgressRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Notify notify, ChatRoutes chat, TeamRoutes team) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.notify = notify;
        this.chat = chat;
        this.team = team;
    }

    private Auth.Caller leader(HttpServletRequest req) {
        Auth.Caller a = guard.teamLeader(req);
        if (!Features.on(db, Features.TEAM_APP)) throw ApiError.notFound();
        return a;
    }

    /** The job, locked when called inside a transaction; 404 when it does not exist. */
    private Job lock(UUID id) {
        return Sql.on(db, "SELECT id, pro_id, user_id, number, status, progress, version, visit_date FROM bookings WHERE id = $1 FOR UPDATE", id)
                .query((rs, n) -> new Job(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4),
                        rs.getShort(5), rs.getString(6), rs.getInt(7), rs.getObject(8, LocalDate.class)))
                .optional().orElseThrow(ApiError::notFound);
    }

    /** The event id an op already wrote on this job by this leader, if it did. */
    private Optional<Long> applied(UUID booking, UUID leader, String op) {
        return Sql.on(db, "SELECT id FROM booking_events WHERE client_op_id = $1 AND booking_id = $2 AND actor_id = $3", op, booking, leader)
                .query(Long.class).optional();
    }

    private static Map<String, Object> answer(Job j, long seq, boolean replayed) {
        Map<String, Object> out = j.state();
        out.put("seq", seq);
        out.put("replayed", replayed);
        return out;
    }

    /** A repeat of an applied op: the job as it is now. Anyone else's job is 404, not 409. */
    private Optional<Map<String, Object>> replay(Job j, UUID leader, String op) {
        Optional<Long> seq = applied(j.id(), leader, op);
        if (seq.isPresent()) return Optional.of(answer(j, seq.get(), true));
        if (!leader.equals(j.proId()) || !TeamRoutes.sameScope(db, j.id(), leader)) throw ApiError.notFound();
        return Optional.empty();
    }

    @PostMapping("/v1/team/jobs/{id}/arrive")
    @Replayable(nest = "/v1")
    public ResponseEntity<byte[]> arrive(HttpServletRequest req, @PathVariable("id") String idText) {
        return step(req, idText, Step.ARRIVED);
    }

    @PostMapping("/v1/team/jobs/{id}/start")
    @Replayable(nest = "/v1")
    public ResponseEntity<byte[]> start(HttpServletRequest req, @PathVariable("id") String idText) {
        return step(req, idText, Step.STARTED);
    }

    private ResponseEntity<byte[]> step(HttpServletRequest req, String idText, Step step) {
        Auth.Caller a = leader(req);
        UUID id = AuthRoutes.pathUuid(idText);
        StepBody body = GrowthRoutes.body(req, StepBody.class);
        String op = opId(body.clientOpId());
        Instant at = clientAt(body.at(), Instant.now());
        Object[] out = tx.execute(s -> {
            Job j = lock(id);
            Optional<Map<String, Object>> again = replay(j, a.id(), op);
            if (again.isPresent()) return new Object[] {again.get(), null};
            String why = refusal(step, j.status(), j.progress());
            if (why == null && !LocalDate.ofInstant(at, KST).equals(j.visit())) why = "not_visit_day";
            if (why != null) throw ApiError.conflict(why, j.state());
            // Arrived on site, also when the start comes first: the completion's check-in gate reads checked_in_at. It is the
            // server's time, as for the partner check-in: the on-time score and the no-show scan read it, so the phone's
            // clock cannot backdate it (the leader's own time stays in the event as client_at).
            Sql.on(db, "UPDATE bookings SET progress = $2, checked_in_at = COALESCE(checked_in_at, now()), updated_at = now() WHERE id = $1",
                    id, step.value).update();
            long seq = BookingEvents.append(db, id, "progress", j.progress(), step.value, "pro", a.id(), op, Json.obj("client_at", at.toString()));
            Job now = new Job(j.id(), j.proId(), j.userId(), j.number(), j.status(), step.value, j.version(), j.visit());
            return new Object[] {answer(now, seq, false), now};
        });
        @SuppressWarnings("unchecked")
        Map<String, Object> answer = (Map<String, Object>) out[0];
        if (out[1] instanceof Job j) announce(j, step, (long) answer.get("seq"), at);
        return Http.json(200, answer);
    }

    /** Completion through BookingCore.completeJob (report, settlement, customer notice), with the step in its transaction. */
    @PostMapping("/v1/team/jobs/{id}/complete")
    @Replayable(nest = "/v1")
    public ResponseEntity<byte[]> complete(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = leader(req);
        UUID id = AuthRoutes.pathUuid(idText);
        CompleteBody body = GrowthRoutes.body(req, CompleteBody.class);
        String op = opId(body.clientOpId());
        Instant at = clientAt(body.at(), Instant.now());
        Job j = lock(id);
        Optional<Map<String, Object>> again = replay(j, a.id(), op);
        if (again.isPresent()) return Http.json(200, again.get());
        String why = refusal(Step.DONE, j.status(), j.progress());
        if (why != null) throw ApiError.conflict(why, j.state());
        long[] seq = {0};
        BookingCore.CompletionBody c = new BookingCore.CompletionBody(body.beforePhotos(), body.afterPhotos(), body.checklist(), body.checkInOverride());
        BookingCore.completeJob(db, tx, cfg, BookingRow.load(db, id), a.id(), null, c, notify, chat, () -> {
            // completeJob's status move holds the row lock, so the progress read here is the committed one.
            String before = Sql.on(db, "SELECT progress FROM bookings WHERE id = $1", id).query(String.class).optional().orElse(null);
            if (Step.rank(before) >= Step.DONE.ordinal()) throw ApiError.conflict("progress_stale", j.state());
            Sql.on(db, "UPDATE bookings SET progress = 'done' WHERE id = $1", id).update();
            seq[0] = BookingEvents.append(db, id, "progress", before, Step.DONE.value, "pro", a.id(), op, Json.obj("client_at", at.toString()));
        });
        Job done = lock(id);
        if (seq[0] == 0) {
            // A parallel repeat completed it first (completeJob answered from the settlement): replay, or stale.
            return Http.json(200, replay(done, a.id(), op).orElseThrow(() -> ApiError.conflict("progress_stale", done.state())));
        }
        announce(done, Step.DONE, seq[0], at);
        return Http.json(200, answer(done, seq[0], false));
    }

    /** The crew's memo on a job. It is an edit: a version the office has moved past is 409 booking_changed. */
    @PostMapping("/v1/team/jobs/{id}/notes")
    @Replayable(nest = "/v1")
    public ResponseEntity<byte[]> notes(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = leader(req);
        UUID id = AuthRoutes.pathUuid(idText);
        MemoBody body = GrowthRoutes.body(req, MemoBody.class);
        String op = opId(body.clientOpId());
        if (body.memo().codePointCount(0, body.memo().length()) > PartnerJobsRoutes.MAX_MEMO_CHARS) throw ApiError.badRequest("memo_too_long");
        Object[] out = tx.execute(s -> {
            Job j = lock(id);
            Optional<Map<String, Object>> again = replay(j, a.id(), op);
            if (again.isPresent()) return new Object[] {again.get(), false};
            if (j.version() != body.baseVersion()) throw ApiError.conflict("booking_changed", j.state());
            Sql.on(db, "UPDATE bookings SET team_memo = $2, updated_at = now() WHERE id = $1", id, body.memo()).update();
            long seq = BookingEvents.append(db, id, "message", null, "team_memo", "pro", a.id(), op, Json.obj());
            return new Object[] {answer(j, seq, false), true};
        });
        @SuppressWarnings("unchecked")
        Map<String, Object> answer = (Map<String, Object>) out[0];
        if (Boolean.TRUE.equals(out[1])) {
            Map<String, Object> data = Json.obj("booking_id", id.toString(), "seq", answer.get("seq"));
            notify.send(Recipient.pro(a.id()), "job.updated", data);
            notify.send(Recipient.STAFF, "booking.updated", data);
        }
        return Http.json(200, answer);
    }

    /** After the commit: the leader's other screens and the office board update live; the customer hears of a fresh arrival. */
    private void announce(Job j, Step step, long seq, Instant at) {
        Map<String, Object> data = Json.obj("booking_id", j.id().toString(), "step", step.value, "seq", seq, "version", (long) j.version(),
                "visit_date", j.visit().toString(), "leader_id", j.proId().toString());
        notify.send(Recipient.pro(j.proId()), "job.progress", data);
        notify.send(Recipient.STAFF, "job.progress", data);
        if (step == Step.ARRIVED) {
            // Held by Notify for bookings automation may not touch (imported, not cut over).
            if (arrivalNoticeDue(at, Instant.now())) Util.bestEffort("team arrive: customer", () -> notify.notify(Recipient.user(j.userId()), "booking.arrival", "청소팀이 도착했어요", j.number(),
                    Json.obj("booking_id", j.id().toString())));
            notify.send(Recipient.user(j.userId()), "booking.updated", Json.obj("booking_id", j.id().toString()));
        }
    }

    /** Whether an arrival tapped at {@code at} is still news to the customer (not replayed from the outbox hours later). */
    static boolean arrivalNoticeDue(Instant at, Instant now) {
        return !at.isBefore(now.minus(ARRIVAL_NOTICE_WINDOW));
    }

    /**
     * Events after the cursor for the leader's jobs (and jobs taken from them), with the current view of each job still
     * theirs and the ids of jobs no longer theirs. A first sync, or a cursor past the 24 h replay window, answers
     * reset: the app refetches its job list and continues from {@code cursor}. Only rows every writer has committed
     * are read (9070), and a page holds at most SYNC_PAGE events ({@code more} asks for the next page).
     */
    @GetMapping("/v1/team/sync")
    public ResponseEntity<byte[]> sync(HttpServletRequest req) {
        Auth.Caller a = leader(req);
        long since = Query.parse(req.getQueryString()).optI64("since").orElse(0L);
        if (since < 0) throw ApiError.badRequest("invalid_since");
        String visible = "e.tx_id < pg_snapshot_xmin(pg_current_snapshot())";
        Instant now = Instant.now();
        // Read before the events: every row visible now is in the page below, so the cursor may jump to it.
        long head = Sql.on(db, "SELECT COALESCE((SELECT e.id FROM booking_events e WHERE " + visible + " ORDER BY e.id DESC LIMIT 1), 0)")
                .query(Long.class).single();
        // A cursor ahead of every event (the database was restored from a backup) can never catch up: reset it too.
        boolean expired = since > head || since > 0 && Sql.on(db, "SELECT at FROM booking_events WHERE id > $1 ORDER BY id LIMIT 1", since)
                .query((rs, n) -> rs.getTimestamp(1).toInstant()).optional().map(t -> t.isBefore(now.minus(REPLAY_WINDOW))).orElse(false);
        if (since == 0 || expired) {
            return Http.json(200, Json.obj("reset", true, "cursor", head, "more", false, "events", List.of(), "jobs", List.of(), "removed", List.of()));
        }
        String me = a.id().toString();
        List<Map<String, Object>> rows = Sql.on(db, """
                SELECT e.id, e.booking_id, e.kind, e.to_value, e.at FROM booking_events e JOIN bookings b ON b.id = e.booking_id
                 WHERE e.id > $1 AND\s""" + visible + """
                 AND (b.pro_id = $2 OR (e.kind = 'assign' AND (e.from_value = $3 OR e.to_value = $3)))
                 AND b.demo = (SELECT demo FROM pros WHERE id = $2)
                 ORDER BY e.id LIMIT $4""", Math.max(0, since - LATE_COMMIT_OVERLAP), a.id(), me, SYNC_PAGE + 1)
                .query((rs, n) -> {
                    String kind = rs.getString(3);
                    // Assignment rows name other leaders: the app only needs to know which job to refresh.
                    boolean shown = kind.equals("progress") || kind.equals("status") || kind.equals("stage");
                    return Json.obj("seq", rs.getLong(1), "booking_id", rs.getObject(2, UUID.class).toString(), "kind", kind,
                            "to", shown ? rs.getString(4) : null, "at", rs.getTimestamp(5).toInstant().toString());
                }).list();
        boolean more = rows.size() > SYNC_PAGE;
        List<Map<String, Object>> events = more ? rows.subList(0, SYNC_PAGE) : rows;
        Set<UUID> touched = new LinkedHashSet<>();
        // The last page moves the cursor to the head even when none of the events were this leader's, so the next tick
        // does not rescan the whole install's events since an old cursor (and fall into a reset a day later).
        long cursor = more ? since : Math.max(since, head);
        for (Map<String, Object> e : events) {
            touched.add(UUID.fromString((String) e.get("booking_id")));
            cursor = Math.max(cursor, (long) e.get("seq"));
        }
        List<Map<String, Object>> jobs = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        for (UUID b : touched) {
            Optional<Map<String, Object>> v = team.view(b, now);
            if (v.isPresent() && a.id().equals(v.get().get("pro_id"))) jobs.add(TeamRoutes.withoutPro(v.get()));
            else removed.add(b.toString());
        }
        return Http.json(200, Json.obj("reset", false, "cursor", cursor, "more", more, "events", events, "jobs", jobs, "removed", removed));
    }
}
