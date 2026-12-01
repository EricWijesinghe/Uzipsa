package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The office side of the worker pool (M3.3, feature.team_app): staff read the pool and the leaders' asks; the admin adds
 * and removes pool workers and sets each one's base day wage; staff approve an ask into day offers or decline it. One
 * DODA pool (the pros row of kind pool, made with the first worker); the leader pays the crew.
 */
@RestController
public class WorkerRoutes {
    static final int MAX_NAME = 40;
    // shortcut: lists stop at 300 rows (DODA's pool is far smaller); page them if a pool or the open asks ever outgrow it.
    static final int MAX_LIST = 300;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Notify notify;

    public WorkerRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, Notify notify) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
        this.notify = notify;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record NewWorker(@Req String name, @Req String phone, Long baseDayWage) {}

    /** A null wage clears it (days offered then carry no wage). */
    @JsonNaming(SnakeCaseStrategy.class)
    record Wage(Long baseDayWage) {}

    /** Approve with the workers to offer (default: the proposed one), or decline. */
    @JsonNaming(SnakeCaseStrategy.class)
    record Decide(@Req boolean approve, List<UUID> memberIds) {}

    /** An ask as read under its row lock. */
    record Ask(UUID leader, LocalDate day, UUID member, int headcount, String status) {}

    private void enabled() {
        if (!Features.on(db, Features.TEAM_APP)) throw ApiError.notFound();
    }

    static long pathLong(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }

    /** 0 to {@link CrewDays#MAX_WAGE} won, or null. */
    static Long wage(Long w) {
        if (w != null && (w < 0 || w > CrewDays.MAX_WAGE)) throw ApiError.badRequest("wage_out_of_range");
        return w;
    }

    /** The pool row, made on first use (one per install: partial unique index pros_one_pool). */
    private UUID pool() {
        Sql.on(db, """
                INSERT INTO pros (kind, status, name, team_name) VALUES ('pool', 'verified', 'DODA 인력풀', 'DODA 인력풀')
                ON CONFLICT (kind) WHERE kind = 'pool' DO NOTHING""").update();
        return Sql.on(db, "SELECT id FROM pros WHERE kind = 'pool'").query(UUID.class).single();
    }

    /** Pool workers not removed, with phone and base day wage. */
    @GetMapping("/v1/admin/workers")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.staff(req);
        enabled();
        List<Object> out = Sql.on(db, """
                SELECT m.id, m.name, m.phone, m.invite_status, m.base_day_wage FROM team_members m JOIN pros p ON p.id = m.pro_id AND p.kind = 'pool'
                 WHERE m.invite_status <> 'removed' ORDER BY m.name, m.id LIMIT""" + " " + MAX_LIST)
                .query((rs, n) -> (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "name", rs.getString(2), "phone", rs.getString(3),
                        "status", rs.getString(4), "base_day_wage", rs.getObject(5) == null ? null : rs.getLong(5))).list();
        return Http.json(200, Json.obj("workers", out));
    }

    @PostMapping("/v1/admin/workers")
    public ResponseEntity<byte[]> add(HttpServletRequest req) {
        Auth.Caller st = guard.admin(req);
        enabled();
        NewWorker body = StaffRoutes.strict(req, NewWorker.class);
        String name = CrewRoutes.text(body.name(), MAX_NAME, "name_too_long");
        if (name == null) throw ApiError.badRequest("name_required");
        String phone = AuthRoutes.phone(body.phone());
        Long w = wage(body.baseDayWage());
        // A worker taken out of the pool comes back on the same row (UNIQUE (pro_id, phone)) with the new name and wage.
        UUID id = tx.execute(s -> Sql.on(db, """
                INSERT INTO team_members (pro_id, name, phone, role, invite_status, base_day_wage) VALUES ($1, $2, $3, 'member', 'active', $4)
                ON CONFLICT (pro_id, phone) DO UPDATE SET name = EXCLUDED.name, invite_status = 'active', base_day_wage = EXCLUDED.base_day_wage
                 WHERE team_members.invite_status = 'removed'
                RETURNING id""", pool(), name, phone, w).query(UUID.class).optional().orElseThrow(() -> ApiError.conflict("worker_exists")));
        Ops.audit(db, "staff", st.id(), "worker.add", id.toString(), Json.obj("base_day_wage", w));
        return Http.json(201, Json.obj("id", id.toString()));
    }

    /** Sets the base day wage. Days offered from now on carry it; coming days offered while no wage was set get it too. */
    @PutMapping("/v1/admin/workers/{id}/wage")
    public ResponseEntity<byte[]> setWage(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        enabled();
        UUID id = AuthRoutes.pathUuid(idText);
        Long w = wage(StaffRoutes.strict(req, Wage.class).baseDayWage());
        if (!CrewDays.activeWorker(db, id)) throw ApiError.notFound();
        long filled = tx.execute(s -> {
            Sql.on(db, "UPDATE team_members SET base_day_wage = $2 WHERE id = $1", id, w).update();
            long n = w == null ? 0 : Sql.on(db, "UPDATE crew_days SET wage = $2, updated_at = now() WHERE member_id = $1 AND wage IS NULL AND work_date >= $3",
                    id, w, RustTime.todayKst()).update();
            Ops.audit(db, "staff", st.id(), "worker.wage", id.toString(), Json.obj("base_day_wage", w));
            return n;
        });
        return Http.json(200, Json.obj("id", id.toString(), "base_day_wage", w, "days_filled", filled));
    }

    /** Takes the worker out of the pool: sign-in ends (guard.worker), coming days and open proposals naming them go. */
    @PostMapping("/v1/admin/workers/{id}/remove")
    public ResponseEntity<byte[]> remove(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        enabled();
        UUID id = AuthRoutes.pathUuid(idText);
        if (!Guard.isWorker(db, id)) throw ApiError.notFound();
        List<Object[]> gone = tx.execute(s -> {
            Sql.on(db, "UPDATE team_members SET invite_status = 'removed' WHERE id = $1", id).update();
            List<Object[]> days = Sql.on(db, "DELETE FROM crew_days WHERE member_id = $1 AND work_date >= $2 RETURNING pro_id, work_date", id, RustTime.todayKst())
                    .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class)}).list();
            Sql.on(db, "UPDATE crew_requests SET status = 'cancelled', decided_by = $2, decided_at = now() WHERE member_id = $1 AND status = 'open'", id, st.id()).update();
            Ops.audit(db, "staff", st.id(), "worker.remove", id.toString(), Json.obj("days", (long) days.size()));
            return days;
        });
        Set<LocalDate> dates = new LinkedHashSet<>();
        for (Object[] d : gone) {
            dates.add((LocalDate) d[1]);
            notify.send(Recipient.pro((UUID) d[0]), "crew.day.cancelled", Json.obj("date", d[1].toString(), "member_id", id.toString()));
        }
        for (LocalDate d : dates) notify.send(Recipient.STAFF, "assign.changed", Json.obj("date", d.toString()));
        return Http.json(200, Json.obj("id", id.toString(), "days_removed", (long) gone.size()));
    }

    /** {@code ?status=open} (default; or approved, declined, cancelled): leaders' asks, by day. */
    @GetMapping("/v1/admin/crew-requests")
    public ResponseEntity<byte[]> requests(HttpServletRequest req) {
        guard.staff(req);
        enabled();
        String status = Query.parse(req.getQueryString()).opt("status").orElse("open");
        if (!List.of("open", "approved", "declined", "cancelled").contains(status)) throw ApiError.badRequest("status");
        List<Object> out = Sql.on(db, """
                SELECT q.id, q.work_date, q.pro_id, COALESCE(NULLIF(p.team_name, ''), p.name), q.member_id, m.name, q.headcount, q.note, q.status, q.created_at
                  FROM crew_requests q JOIN pros p ON p.id = q.pro_id LEFT JOIN team_members m ON m.id = q.member_id
                 WHERE q.status = $1 ORDER BY q.work_date, q.id LIMIT""" + " " + MAX_LIST, status)
                .query((rs, n) -> (Object) Json.obj("id", rs.getLong(1), "date", rs.getObject(2, LocalDate.class).toString(),
                        "leader_id", rs.getObject(3, UUID.class).toString(), "leader_name", rs.getString(4),
                        "member_id", rs.getObject(5) == null ? null : rs.getObject(5).toString(), "member_name", rs.getString(6),
                        "headcount", (long) rs.getShort(7), "note", rs.getString(8), "status", rs.getString(9),
                        "created_at", RustTime.tsKey(rs.getTimestamp(10).toInstant()))).list();
        return Http.json(200, Json.obj("requests", out));
    }

    /**
     * Answers an open ask. Approve offers the day to each listed worker (or the proposed one) for the ask's leader, all or
     * nothing: 409 worker_taken when one already works for another leader that day, worker_day_off on their day off.
     * More workers than asked for is 400 headcount; past days 409 day_past.
     */
    @PostMapping("/v1/admin/crew-requests/{id}/decide")
    public ResponseEntity<byte[]> decide(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        enabled();
        long id = pathLong(idText);
        Decide body = StaffRoutes.strict(req, Decide.class);
        Answer out = tx.execute(s -> {
            Ask q = Sql.on(db, "SELECT pro_id, work_date, member_id, headcount, status FROM crew_requests WHERE id = $1 FOR UPDATE", id)
                    .query((rs, n) -> new Ask(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getObject(3, UUID.class), rs.getShort(4),
                            rs.getString(5))).optional().orElseThrow(ApiError::notFound);
            if (!"open".equals(q.status())) throw ApiError.conflict("request_closed");
            List<UUID> members = body.approve() ? chosen(q, body.memberIds()) : List.of();
            if (body.approve() && q.day().isBefore(RustTime.todayKst())) throw ApiError.conflict("day_past");
            if (body.approve() && !Guard.isTeamLeader(db, q.leader())) throw ApiError.conflict("leader_unknown");
            for (UUID m : members) {
                if (!CrewDays.activeWorker(db, m)) throw ApiError.badRequest("worker_unknown");
                UUID taken = CrewDays.takenBy(db, m, q.day());
                if (taken != null && !taken.equals(q.leader())) throw ApiError.conflict("worker_taken");
                CrewDays.offer(db, m, q.leader(), q.day());
            }
            String status = body.approve() ? "approved" : "declined";
            Sql.on(db, "UPDATE crew_requests SET status = $2, decided_by = $3, decided_at = now() WHERE id = $1", id, status, st.id()).update();
            Ops.audit(db, "staff", st.id(), "crew_request." + (body.approve() ? "approve" : "decline"), Long.toString(id),
                    Json.obj("members", members.stream().map(UUID::toString).toList()));
            return new Answer(q.leader(), q.day(), status, members);
        });
        for (UUID m : out.members()) CrewDays.announceOffer(notify, m, out.day());
        java.util.Map<String, Object> data = Json.obj("id", id, "date", out.day().toString(), "status", out.status());
        notify.notify(Recipient.pro(out.leader()), "crew.request.decided", out.members().isEmpty() ? "인력 요청 반려" : "인력 요청 승인",
                out.day() + " 인력 요청이 " + (out.members().isEmpty() ? "반려" : "승인") + "되었어요.", data);
        notify.send(Recipient.STAFF, "assign.changed", Json.obj("date", out.day().toString()));
        return Http.json(200, Json.obj("id", id, "status", out.status(), "offered", (long) out.members().size()));
    }

    /** What an answer did, for the messages after commit. */
    record Answer(UUID leader, LocalDate day, String status, List<UUID> members) {}

    /** The workers to offer: the listed ones (distinct, at most the headcount), else the proposed one; 400 member_required with none. */
    static List<UUID> chosen(Ask q, List<UUID> listed) {
        List<UUID> out = listed == null ? new ArrayList<>() : new ArrayList<>(new LinkedHashSet<>(listed));
        if (out.isEmpty() && q.member() != null) out.add(q.member());
        if (out.isEmpty()) throw ApiError.badRequest("member_required");
        if (out.size() > q.headcount()) throw ApiError.badRequest("headcount");
        return out;
    }
}
