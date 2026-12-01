package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Console side of the field flow (M3.4, feature.team_app): every staff member sees a job's field state and the leaders'
 * daily settles; an admin corrects a 추가금 and, with the password again, confirms (locks) or reopens a leader's day.
 */
@RestController
public class FieldOfficeRoutes {
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Notify notify;

    public FieldOfficeRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Notify notify) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.notify = notify;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ExtraIn(@Req long amount, String note) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record DayIn(@Req UUID proId, @Req String date) {}

    @GetMapping("/v1/admin/bookings/{id}/field")
    public ResponseEntity<byte[]> field(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.staff(req);
        TeamField.enabled(db);
        UUID id = BookingRoutes.path(idText);
        BookingRow.load(db, id);
        return Http.json(200, TeamField.view(db, id));
    }

    /** The admin's correction of a 추가금 (any time before the day is confirmed), audited. */
    @PutMapping("/v1/admin/bookings/{id}/extra")
    public ResponseEntity<byte[]> extra(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        TeamField.enabled(db);
        UUID id = BookingRoutes.path(idText);
        ExtraIn in = BookingRoutes.strictBody(req, ExtraIn.class);
        TeamField.checkExtra(in.amount());
        String note = TeamField.note(in.note(), TeamField.MAX_NOTE_CHARS, "invalid_note");
        if (TeamField.approved(db, id)) throw ApiError.conflict("settle_locked");
        UUID pro = tx.execute(s -> {
            Object[] b = Sql.on(db, "SELECT extra_amount, pro_id FROM bookings WHERE id = $1 FOR UPDATE", id)
                    .query((rs, n) -> new Object[] {rs.getLong(1), rs.getObject(2, UUID.class)}).optional().orElseThrow(ApiError::notFound);
            Sql.on(db, "UPDATE bookings SET extra_amount = $2, extra_note = $3, updated_at = now() WHERE id = $1", id, in.amount(), note).update();
            TeamField.unsettle(db, id);
            BookingEvents.append(db, id, "money", String.valueOf(b[0]), String.valueOf(in.amount()), "staff", a.id(), null,
                    Json.obj("extra", in.amount(), "note", note));
            Ops.audit(db, "staff", a.id(), "booking.extra_correct", id.toString(), Json.obj("from", b[0], "to", in.amount()));
            return (UUID) b[1];
        });
        if (pro != null) notify.send(Recipient.pro(pro), "job.updated", Json.obj("booking_id", id.toString()));
        return Http.json(200, TeamField.view(db, id));
    }

    /** {@code ?date=YYYY-MM-DD} (default today, KST): each crew leader's jobs that day with their settle, and the totals. */
    @GetMapping("/v1/admin/field-settles")
    public ResponseEntity<byte[]> settles(HttpServletRequest req) {
        guard.staff(req);
        TeamField.enabled(db);
        String text = Query.parse(req.getQueryString()).opt("date").orElse(null);
        LocalDate d = text == null ? RustTime.todayKst() : TeamSettleRoutes.date(text);
        List<Object[]> leaders = Sql.on(db, """
                SELECT DISTINCT p.id, COALESCE(NULLIF(btrim(p.team_name), ''), NULLIF(btrim(p.name), ''), '') FROM settlements st
                  JOIN bookings b ON b.id = st.booking_id JOIN pros p ON p.id = st.pro_id
                 WHERE b.visit_date = $1 AND p.kind = 'crew' ORDER BY 2, 1""", d)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).list();
        List<Object> out = new ArrayList<>();
        for (Object[] l : leaders) {
            List<Map<String, Object>> rows = TeamSettleRoutes.dayRows(db, (UUID) l[0], d);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pro_id", l[0].toString());
            m.put("name", l[1]);
            m.put("items", rows);
            m.put("totals", TeamSettleRoutes.totals(rows));
            m.put("settled", rows.stream().filter(r -> r.get("settled_at") != null).count());
            m.put("approved", rows.stream().filter(r -> r.get("approved_at") != null).count());
            out.add(m);
        }
        return Http.json(200, Json.obj("date", d.toString(), "leaders", out));
    }

    /** Admin, password again: locks every settled job of the leader's day. */
    @PostMapping("/v1/admin/field-settles/approve")
    public ResponseEntity<byte[]> approve(HttpServletRequest req) {
        return decide(req, true);
    }

    /** Admin, password again: reopens the leader's confirmed day so it can be settled again (never once paid out). */
    @PostMapping("/v1/admin/field-settles/undo")
    public ResponseEntity<byte[]> undo(HttpServletRequest req) {
        return decide(req, false);
    }

    private ResponseEntity<byte[]> decide(HttpServletRequest req, boolean approve) {
        Auth.Caller a = guard.admin(req);
        TeamField.enabled(db);
        DayIn in = BookingRoutes.strictBody(req, DayIn.class);
        LocalDate d = TeamSettleRoutes.date(in.date());
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        String sql = approve
                ? """
                  UPDATE settlements st SET settle_approved_by = $3, settle_approved_at = now() FROM bookings b
                   WHERE b.id = st.booking_id AND st.pro_id = $1 AND b.visit_date = $2 AND st.settled_at IS NOT NULL AND st.settle_approved_at IS NULL"""
                : """
                  UPDATE settlements st SET settle_approved_by = NULL, settle_approved_at = NULL FROM bookings b
                   WHERE b.id = st.booking_id AND st.pro_id = $1 AND b.visit_date = $2 AND st.settle_approved_at IS NOT NULL
                     AND st.payout_id IS NULL AND st.state <> 'paid'""";
        int n = Sql.on(db, sql, in.proId(), d, a.id()).update();
        if (n == 0) throw ApiError.conflict(approve ? "nothing_to_approve" : "nothing_to_undo");
        Ops.audit(db, "staff", a.id(), approve ? "field_settle.approve" : "field_settle.undo", in.proId().toString(), Json.obj("date", d.toString(), "rows", (long) n));
        notify.send(Recipient.pro(in.proId()), "settle.updated", Json.obj("date", d.toString()));
        notify.send(Recipient.STAFF, "settle.updated", Json.obj("pro_id", in.proId().toString(), "date", d.toString()));
        return Http.json(200, Json.obj("ok", true, "rows", (long) n));
    }
}
