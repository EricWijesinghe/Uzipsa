package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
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
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The office assignment board (배정, feature.team_app, off by default: 404 until the developer turns it on). One day at
 * a time: paid bookings against DODA team leaders (pros of kind crew), bulk assign or unassign, a swap of two leaders'
 * day, and pool workers given to a leader for the day (crew_days). Every booking change writes booking_events in the
 * same transaction; after commit the staff consoles refetch and the leaders and workers concerned get a live event.
 * Started, finished and cancelled jobs and marketplace partners' jobs never move. Java only.
 */
@RestController
public class AssignRoutes {
    static final int MAX_BULK = 200;
    static final short PAID = 1;
    static final short ASSIGNED = 2;
    private static final String LIVE_LEADER = "kind = 'crew' AND status = 'verified' AND deleted_at IS NULL";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Notify notify;

    public AssignRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, Notify notify) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
        this.notify = notify;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Item(@Req UUID id, @Req int version) {}

    /** No {@code leader_id} (or null) unassigns. */
    @JsonNaming(SnakeCaseStrategy.class)
    record Bulk(@Req List<Item> items, UUID leaderId) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record Swap(@Req String date, @Req UUID leaderA, @Req UUID leaderB) {}

    /** No {@code leader_id} (or null) takes the worker off that day. */
    @JsonNaming(SnakeCaseStrategy.class)
    record CrewDay(@Req String date, @Req UUID memberId, UUID leaderId) {}

    /** A booking as read under its row lock. */
    record Locked(UUID id, short status, UUID proId, String proKind, int version, boolean started, String teamName, LocalDate visit) {}

    /** One leader change done in the transaction, for the live events after commit. */
    record Moved(UUID booking, UUID from, UUID to, LocalDate visit) {}

    /** Whether the board may move a job: paid or assigned, nobody checked in yet. */
    static boolean movable(short status, boolean started) { return !started && (status == PAID || status == ASSIGNED); }

    /**
     * Status after a leader change: a paid booking is team assigned once it has a leader and paid again without one,
     * unless a free-text team from before the team app still holds it.
     */
    static short statusAfter(short status, UUID leader, String teamName) {
        if (leader != null) return status == PAID ? ASSIGNED : status;
        boolean freeTextTeam = teamName != null && !teamName.isBlank();
        return status == ASSIGNED && !freeTextTeam ? PAID : status;
    }

    private void enabled() {
        if (!Features.on(db, Features.TEAM_APP)) throw ApiError.notFound();
    }

    private static LocalDate date(String text) { return RustTime.parseNaiveDate(text).orElseThrow(Body::invalid); }

    private void requireLeader(UUID leader) {
        boolean live = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM pros WHERE id = $1 AND " + LIVE_LEADER + ")", leader).query(Boolean.class).single();
        if (!live) throw ApiError.badRequest("leader_unknown");
    }

    /** "서울 강남구 테헤란로 1" -> "서울 강남구": the board shows the area, not the address. */
    static String area(String road) {
        if (road == null) return "";
        String[] w = road.trim().split("\\s+");
        return w.length < 2 ? w[0] : w[0] + " " + w[1];
    }

    /** {@code ?date=YYYY-MM-DD}: leaders, the day's paid jobs (unassigned or a leader's), and the pool's workers. */
    @GetMapping("/v1/admin/assign/board")
    public ResponseEntity<byte[]> board(HttpServletRequest req) {
        guard.staff(req);
        enabled();
        LocalDate day = RustTime.parseNaiveDate(Query.parse(req.getQueryString()).req("date")).orElseThrow(Query::bad);
        // A leader suspended after being given jobs stays on the board (live false) so the jobs can be moved off.
        List<Object> leaders = Sql.on(db, """
                SELECT id, name, team_name, (status = 'verified' AND deleted_at IS NULL) FROM pros
                 WHERE kind = 'crew' AND ((status = 'verified' AND deleted_at IS NULL)
                       OR id IN (SELECT pro_id FROM bookings WHERE visit_date = $1 AND status >= 1 AND pro_id IS NOT NULL))
                 ORDER BY team_name NULLS LAST, name, id""", day)
                .query((rs, n) -> (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "name", rs.getString(2),
                        "team_name", rs.getString(3), "live", rs.getBoolean(4))).list();
        List<Object> jobs = Sql.on(db, """
                SELECT b.id, b.number, b.service_code, b.start_hour, b.minutes, b.status, b.pro_id, b.team_name, b.version,
                       b.checked_in_at IS NOT NULL, b.address->>'road_address', COALESCE(u.name, ''), b.progress
                  FROM bookings b LEFT JOIN users u ON u.id = b.user_id LEFT JOIN pros p ON p.id = b.pro_id
                 WHERE b.visit_date = $1 AND b.status >= 1 AND (b.pro_id IS NULL OR p.kind = 'crew')
                 ORDER BY b.start_hour, b.number""", day)
                .query((rs, n) -> {
                    short status = rs.getShort(6);
                    boolean started = rs.getBoolean(10);
                    UUID pro = rs.getObject(7, UUID.class);
                    return (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "number", rs.getString(2), "service_code", rs.getString(3),
                            "start_hour", (long) rs.getShort(4), "minutes", rs.getObject(5) == null ? null : rs.getLong(5), "status", (long) status,
                            "leader_id", pro == null ? null : pro.toString(), "team_name", rs.getString(8), "version", (long) rs.getInt(9),
                            "started", started, "movable", movable(status, started), "area", area(rs.getString(11)),
                            "customer_name", Auth.maskName(rs.getString(12)), "progress", rs.getString(13));
                }).list();
        List<Object> workers = Sql.on(db, """
                SELECT m.id, m.name, c.pro_id, c.status FROM team_members m JOIN pros p ON p.id = m.pro_id AND p.kind = 'pool'
                  LEFT JOIN crew_days c ON c.member_id = m.id AND c.work_date = $1
                 WHERE m.invite_status = 'active' ORDER BY m.name, m.id""", day)
                .query((rs, n) -> {
                    UUID pro = rs.getObject(3, UUID.class);
                    return (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "name", rs.getString(2),
                            "leader_id", pro == null ? null : pro.toString(), "day_status", rs.getString(4));
                }).list();
        return Http.json(200, Json.obj("date", day.toString(), "leaders", leaders, "jobs", jobs, "workers", workers));
    }

    /** Locks the bookings in the database's id order (the swap locks the same way), so two board edits cannot deadlock. */
    private List<Locked> lock(String where, Object... args) {
        return Sql.on(db, """
                SELECT b.id, b.status, b.pro_id, (SELECT kind FROM pros WHERE id = b.pro_id), b.version, b.checked_in_at IS NOT NULL, b.team_name, b.visit_date
                  FROM bookings b WHERE""" + " " + where + " ORDER BY b.id FOR UPDATE OF b", args)
                .query((rs, n) -> new Locked(rs.getObject(1, UUID.class), rs.getShort(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getInt(5),
                        rs.getBoolean(6), rs.getString(7), rs.getObject(8, LocalDate.class))).list();
    }

    /** Moves one locked booking to {@code to} (null: no leader) and logs the change; the version bump is the 9141 trigger's. */
    private Moved move(Locked b, UUID to, UUID staff, Map<String, Object> data) {
        short status = statusAfter(b.status(), to, b.teamName());
        Sql.on(db, "UPDATE bookings SET pro_id = $2, status = $3, updated_at = now() WHERE id = $1", b.id(), to, status).update();
        BookingEvents.append(db, b.id(), "assign", b.proId() == null ? null : b.proId().toString(), to == null ? null : to.toString(), "staff", staff, null, data);
        if (status != b.status()) BookingEvents.append(db, b.id(), "status", Short.toString(b.status()), Short.toString(status), "staff", staff, null, data);
        return new Moved(b.id(), b.proId(), to, b.visit());
    }

    /** Staff consoles refetch; each leader that lost or got a job hears about it. */
    private void announce(List<Moved> moved, Set<LocalDate> days) {
        for (Moved m : moved) {
            Map<String, Object> data = Json.obj("booking_id", m.booking().toString(), "visit_date", m.visit().toString());
            if (m.from() != null) notify.send(Recipient.pro(m.from()), "job.unassigned", data);
            if (m.to() != null) {
                Util.bestEffort("assign: leader", () -> notify.liveOrPush(Recipient.pro(m.to()), "job.assigned", "새 현장이 배정됐어요", m.visit().toString(), data));
            }
        }
        for (LocalDate d : days) notify.send(Recipient.STAFF, "assign.changed", Json.obj("date", d.toString()));
    }

    /**
     * Gives the listed bookings to one leader, or takes their leader away, all or nothing. Each item carries the version
     * the board showed: a booking changed since answers 409 booking_changed and nothing is saved.
     */
    @PostMapping("/v1/admin/assign")
    public ResponseEntity<byte[]> assign(HttpServletRequest req) {
        Auth.Caller st = guard.staff(req);
        enabled();
        Bulk body = StaffRoutes.strict(req, Bulk.class);
        if (body.items().isEmpty() || body.items().size() > MAX_BULK) throw ApiError.badRequest("batch_size");
        Map<UUID, Integer> want = new HashMap<>();
        for (Item i : body.items()) if (want.put(i.id(), i.version()) != null) throw ApiError.badRequest("duplicate_booking");
        UUID leader = body.leaderId();
        if (leader != null) requireLeader(leader);
        List<Moved> moved = tx.execute(s -> {
            List<Locked> rows = lock("b.id = ANY($1)", new SqlArrayValue("uuid", want.keySet().toArray()));
            if (rows.size() != want.size()) throw ApiError.notFound();
            List<Moved> out = new java.util.ArrayList<>();
            for (Locked b : rows) {
                if (b.version() != want.get(b.id())) throw ApiError.conflict("booking_changed");
                boolean partnerJob = b.proId() != null && !"crew".equals(b.proKind());
                if (!movable(b.status(), b.started()) || partnerJob) throw ApiError.conflict("booking_not_assignable");
                if (java.util.Objects.equals(b.proId(), leader)) continue;
                out.add(move(b, leader, st.id(), Json.obj("via", "board")));
            }
            Ops.audit(db, "staff", st.id(), "booking.assign", leader == null ? "none" : leader.toString(),
                    Json.obj("bookings", out.stream().map(m -> m.booking().toString()).toList()));
            return out;
        });
        Set<LocalDate> days = new LinkedHashSet<>();
        moved.forEach(m -> days.add(m.visit()));
        announce(moved, days);
        return Http.json(200, Json.obj("changed", (long) moved.size()));
    }

    /**
     * Exchanges two leaders' day: every job of one that has not started goes to the other and back, and so do the
     * workers given to them that day. With nothing on one side it is a plain hand-over. Past days are history: 409 day_past.
     */
    @PostMapping("/v1/admin/assign/swap")
    public ResponseEntity<byte[]> swap(HttpServletRequest req) {
        Auth.Caller st = guard.staff(req);
        enabled();
        Swap body = StaffRoutes.strict(req, Swap.class);
        LocalDate day = date(body.date());
        UUID a = body.leaderA();
        UUID b = body.leaderB();
        if (a.equals(b)) throw ApiError.badRequest("same_leader");
        if (day.isBefore(RustTime.todayKst())) throw ApiError.conflict("day_past");
        requireLeader(a);
        requireLeader(b);
        Object[] out = tx.execute(s -> {
            List<Moved> moved = new java.util.ArrayList<>();
            for (Locked row : lock("b.visit_date = $1 AND b.pro_id IN ($2, $3)", day, a, b)) {
                if (!movable(row.status(), row.started())) continue;
                moved.add(move(row, row.proId().equals(a) ? b : a, st.id(), Json.obj("via", "swap")));
            }
            List<UUID> workers = Sql.on(db, """
                    UPDATE crew_days SET pro_id = CASE WHEN pro_id = $2 THEN $3 ELSE $2 END, updated_at = now()
                     WHERE work_date = $1 AND pro_id IN ($2, $3) RETURNING member_id""", day, a, b).query(UUID.class).list();
            Ops.audit(db, "staff", st.id(), "booking.assign_swap", day.toString(),
                    Json.obj("leaders", List.of(a.toString(), b.toString()), "jobs", (long) moved.size(), "workers", (long) workers.size()));
            return new Object[] {moved, workers};
        });
        @SuppressWarnings("unchecked")
        List<Moved> moved = (List<Moved>) out[0];
        @SuppressWarnings("unchecked")
        List<UUID> workers = (List<UUID>) out[1];
        announce(moved, Set.of(day));
        // Same event as a leader change on the crew-days route: the worker's answer stands, the leader is new.
        for (UUID m : workers) notify.send(Recipient.member(m), "crew.day.offered", Json.obj("date", day.toString()));
        return Http.json(200, Json.obj("jobs", (long) moved.size(), "workers", (long) workers.size()));
    }

    /**
     * Gives a pool worker to a leader for one day from today on, or takes the worker off it. A changed leader keeps the
     * worker's answer, except a rejection, which becomes a fresh offer.
     */
    @PutMapping("/v1/admin/assign/crew-days")
    public ResponseEntity<byte[]> crewDay(HttpServletRequest req) {
        Auth.Caller st = guard.staff(req);
        enabled();
        CrewDay body = StaffRoutes.strict(req, CrewDay.class);
        LocalDate day = date(body.date());
        if (day.isBefore(RustTime.todayKst())) throw ApiError.conflict("day_past");
        boolean poolWorker = Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM team_members m JOIN pros p ON p.id = m.pro_id
                                WHERE m.id = $1 AND p.kind = 'pool' AND m.invite_status = 'active')""", body.memberId()).query(Boolean.class).single();
        if (!poolWorker) throw ApiError.badRequest("worker_unknown");
        UUID leader = body.leaderId();
        Map<String, Object> answer = Json.obj("date", day.toString(), "member_id", body.memberId().toString(), "leader_id", leader == null ? null : leader.toString());
        if (leader == null) {
            int gone = Sql.on(db, "DELETE FROM crew_days WHERE member_id = $1 AND work_date = $2", body.memberId(), day).update();
            if (gone == 0) return Http.json(200, answer); // no day to cancel: no audit row, no message to the worker
        } else {
            requireLeader(leader);
            Sql.on(db, """
                    INSERT INTO crew_days (member_id, pro_id, work_date) VALUES ($1, $2, $3)
                    ON CONFLICT (member_id, work_date) DO UPDATE SET pro_id = EXCLUDED.pro_id, updated_at = now(),
                       status = CASE WHEN crew_days.status = 'rejected' THEN 'pending' ELSE crew_days.status END,
                       reject_reason = CASE WHEN crew_days.status = 'rejected' THEN NULL ELSE crew_days.reject_reason END,
                       decided_at = CASE WHEN crew_days.status = 'rejected' THEN NULL ELSE crew_days.decided_at END""",
                    body.memberId(), leader, day).update();
        }
        Ops.audit(db, "staff", st.id(), "crew_day.assign", body.memberId().toString(),
                Json.obj("date", day.toString(), "leader", leader == null ? null : leader.toString()));
        notify.send(Recipient.member(body.memberId()), leader == null ? "crew.day.cancelled" : "crew.day.offered", Json.obj("date", day.toString()));
        notify.send(Recipient.STAFF, "assign.changed", Json.obj("date", day.toString()));
        return Http.json(200, answer);
    }
}
