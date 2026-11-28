package malkkeum.api.routes;

import malkkeum.api.uploads.Uploads;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.Noshow;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.BookingMoney.Actor;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import malkkeum.domain.Text;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Cases: claims, incidents and disputes. Customers and partners file on their own bookings; staff triage, assign,
 * note and settle. Refunds and settlement holds are admin-only. Every move is audited. rust: routes/cases.rs.
 */
@RestController
public class Cases {
    /** First response target. Overdue means open or investigating past this. */
    static final int SLA_HOURS = 24;
    static final int MAX_TEXT = 2000;
    static final int MAX_PHOTOS = 5;
    /** Largest apology coupon a reassign can issue (KRW). */
    static final long MAX_APOLOGY_COUPON = 100_000;
    static final String INSERT_CASE_SQL = """
            INSERT INTO cases (booking_id, kind, source, reporter_role, reporter_id, summary, photos, sla_due_at)
                 VALUES ($1, $2, $3, $4, $5, $6, $7, now() + make_interval(hours => $8))""";
    static final String CASE_COLS = """
            c.id, c.booking_id, b.number AS booking_number, c.kind, c.source, c.reporter_role, c.reporter_id, c.status,
                c.assignee_id, c.summary, c.photos, c.outcome, c.sla_due_at, c.created_at, c.resolved_at,
                (c.status IN ('open', 'investigating') AND c.sla_due_at < now()) AS overdue""";

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Notify notify;
    private final Bookings bookings;
    private final Noshow noshow;

    public Cases(JdbcClient db, Config cfg, Guard guard, Notify notify, Bookings bookings, Noshow noshow) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.notify = notify;
        this.bookings = bookings;
        this.noshow = noshow;
    }

    /** Fields a new case needs. {@code booking} is null only for cases not tied to a job. */
    public record NewCase(UUID booking, String kind, String source, String reporter, UUID reporterId, String summary, Object photos) {
        /** A system case from the payment provider, as the money paths open them. */
        public static NewCase provider(UUID booking, String summary) {
            return new NewCase(booking, "payment_dispute", "provider", "system", null, summary, List.of());
        }
    }

    /** Whether a payment_dispute case with this exact summary is already open. */
    public static boolean disputeOpen(JdbcClient db, String summary) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM cases WHERE kind = 'payment_dispute' AND summary = $1)", summary).query(Boolean.class).single();
    }

    public static UUID insert(JdbcClient db, NewCase c) {
        // A second no-show on a booking is a clean conflict, not a unique violation (500).
        if (c.kind().equals("no_show")) {
            UUID id = insertNoShow(db, c);
            if (id == null) throw ApiError.conflict("case_exists");
            return id;
        }
        return Sql.on(db, INSERT_CASE_SQL + " RETURNING id", c.booking(), c.kind(), c.source(), c.reporter(), c.reporterId(), c.summary(),
                Sql.jsonb(c.photos()), SLA_HOURS).query(UUID.class).single();
    }

    /** Like insert, but null when the booking already has a no-show case. */
    public static UUID insertNoShow(JdbcClient db, NewCase c) {
        return Sql.on(db, INSERT_CASE_SQL + " ON CONFLICT (booking_id) WHERE kind = 'no_show' DO NOTHING RETURNING id", c.booking(), c.kind(), c.source(),
                c.reporter(), c.reporterId(), c.summary(), Sql.jsonb(c.photos()), SLA_HOURS).query(UUID.class).optional().orElse(null);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record NewCaseBody(@Req String kind, @Req String summary, @Body.Default @JsonDeserialize(using = Serde.DefaultList.class) List<String> photos) {
        NewCaseBody { photos = photos == null ? List.of() : photos; }
    }

    /** Known kind for this reporter, bounded text, bounded photos. */
    static void validate(NewCaseBody body, String reporter) {
        int len = Text.charCount(RustStr.trim(body.summary()));
        if (!Safety.mayFile(reporter, body.kind()) || len == 0 || len > MAX_TEXT || body.photos().size() > MAX_PHOTOS) throw ApiError.badRequest("invalid_case");
    }

    static boolean jobIsOpenToClaims(BookingStatus status) { return status == BookingStatus.TEAM_ASSIGNED || status == BookingStatus.COMPLETED; }

    @PostMapping("/v1/bookings/{id}/cases")
    public ResponseEntity<byte[]> customerOpen(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = BookingRoutes.path(idText);
        NewCaseBody b = BookingRoutes.strictBody(req, NewCaseBody.class);
        validate(b, "customer");
        BookingRow booking = BookingRow.owned(db, a.id(), id);
        if (!jobIsOpenToClaims(booking.statusEnum())) throw ApiError.conflict("booking_closed");
        Object photos = ownUploadList(a.id(), b.photos(), false);
        UUID c = insert(db, new NewCase(id, b.kind(), "manual", "customer", a.id(), RustStr.trim(b.summary()), photos));
        Ops.audit(db, "customer", a.id(), "case.open", c.toString(), Json.obj("booking_id", id.toString(), "kind", b.kind()));
        notify.send(Recipient.STAFF, "case.opened", Json.obj("case_id", c.toString()));
        return Http.json(200, Json.obj("id", c.toString()));
    }

    @PostMapping("/v1/partner/jobs/{id}/cases")
    public ResponseEntity<byte[]> partnerOpen(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = BookingRoutes.path(idText);
        NewCaseBody b = BookingRoutes.strictBody(req, NewCaseBody.class);
        validate(b, "partner");
        BookingRow booking = BookingRow.load(db, id);
        if (!a.id().equals(booking.proId())) throw ApiError.notFound();
        if (!jobIsOpenToClaims(booking.statusEnum())) throw ApiError.conflict("booking_closed");
        Object photos = ownUploadList(a.id(), b.photos(), true);
        UUID c = insert(db, new NewCase(id, b.kind(), "manual", "partner", a.id(), RustStr.trim(b.summary()), photos));
        Ops.audit(db, "pro", a.id(), "case.open", c.toString(), Json.obj("booking_id", id.toString(), "kind", b.kind()));
        notify.send(Recipient.STAFF, "case.opened", Json.obj("case_id", c.toString()));
        return Http.json(200, Json.obj("id", c.toString()));
    }

    /** Photos must be this reporter's own uploads (a partner also gets their team's). */
    Object ownUploadList(UUID owner, List<String> urls, boolean team) {
        if (urls.isEmpty()) return List.of();
        List<String> stored = Util.ownUploads(cfg.publicBaseUrl(), urls);
        if (stored == null) throw ApiError.badRequest("invalid_photo");
        boolean ours = team ? Uploads.ownedByTeam(db, owner, stored) : Uploads.owned(db, owner, stored);
        if (!ours) throw ApiError.badRequest("invalid_photo");
        return stored;
    }

    record CaseRow(Map<String, Object> json, UUID bookingId, String status, Object outcome) {}

    static CaseRow caseRow(ResultSet rs, int n) throws SQLException {
        UUID booking = rs.getObject(2, UUID.class);
        UUID reporter = rs.getObject(7, UUID.class);
        UUID assignee = rs.getObject(9, UUID.class);
        Instant resolved = BookingRow.ts(rs, 15);
        Object outcome = BookingRow.json(rs, 12);
        Map<String, Object> m = Json.obj("id", rs.getObject(1, UUID.class).toString(), "booking_id", booking == null ? null : booking.toString(),
                "booking_number", rs.getString(3), "kind", rs.getString(4), "source", rs.getString(5), "reporter_role", rs.getString(6),
                "reporter_id", reporter == null ? null : reporter.toString(), "status", rs.getString(8),
                "assignee_id", assignee == null ? null : assignee.toString(), "summary", rs.getString(10), "photos", BookingRow.json(rs, 11),
                "outcome", outcome, "sla_due_at", BookingRow.ts(rs, 13).toString(), "created_at", BookingRow.ts(rs, 14).toString(),
                "resolved_at", resolved == null ? null : resolved.toString(), "overdue", rs.getBoolean(16));
        return new CaseRow(m, booking, rs.getString(8), outcome);
    }

    /** Queue order: open work first, then the earliest SLA deadline. */
    @GetMapping("/v1/admin/cases")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.staff(req);
        String status = Query.parse(req.getQueryString()).opt("status").orElse(null);
        List<Object> rows = Sql.on(db, "SELECT " + CASE_COLS + " " + """
                 FROM cases c LEFT JOIN bookings b ON b.id = c.booking_id
                         WHERE ($1::text IS NULL OR c.status = $1)
                         ORDER BY (c.status IN ('open', 'investigating')) DESC, c.sla_due_at LIMIT 200""", status)
                .query((rs, n) -> (Object) caseRow(rs, n).json()).list();
        return Http.json(200, rows);
    }

    CaseRow loadCase(UUID id) {
        return Sql.on(db, "SELECT " + CASE_COLS + " FROM cases c LEFT JOIN bookings b ON b.id = c.booking_id WHERE c.id = $1", id)
                .query(Cases::caseRow).optional().orElseThrow(ApiError::notFound);
    }

    /** Case, internal notes and the job (with check-in/out times, which only staff see). */
    Map<String, Object> caseView(UUID id) {
        CaseRow c = loadCase(id);
        Object notes = malkkeum.api.core.SerdeJson.parse(Sql.on(db, """
                SELECT COALESCE(jsonb_agg(jsonb_build_object('id', n.id, 'author', st.name, 'body', n.body, 'created_at', n.created_at) ORDER BY n.created_at), '[]')
                         FROM case_notes n LEFT JOIN staff st ON st.id = n.author_id WHERE n.case_id = $1""", id).query(String.class).single());
        Object booking = c.bookingId() == null ? null : BookingRow.load(db, c.bookingId()).json();
        return Json.obj("case", c.json(), "notes", notes, "booking", booking);
    }

    @GetMapping("/v1/admin/cases/{id}")
    public ResponseEntity<byte[]> detail(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.staff(req);
        return Http.json(200, caseView(BookingRoutes.path(idText)));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record CaseUpdate(String status, UUID assigneeId, String note, Long refundAmount, Boolean holdSettlement) {}

    /** Status, assignee, note, refund and hold in one request. Money moves first, then the case row under a status guard. */
    @PutMapping("/v1/admin/cases/{id}")
    public ResponseEntity<byte[]> update(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        CaseUpdate u = BookingRoutes.strictBody(req, CaseUpdate.class);
        CaseRow c = loadCase(id);
        boolean money = u.refundAmount() != null || u.holdSettlement() != null;
        // Money moves on the role stored now, not the token claim (a demoted account's token lives on).
        if (money && (st.role() != Auth.Role.STAFF_ADMIN || Auth.liveStaffRole(db, st.id()) != Auth.Role.STAFF_ADMIN)) throw ApiError.forbidden();
        if (u.status() != null && !u.status().equals(c.status()) && !Safety.canMove(c.status(), u.status())) throw ApiError.conflict("case_move_invalid");
        if (u.note() != null && RustStr.trim(u.note()).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_TEXT) throw ApiError.badRequest("invalid_note");
        @SuppressWarnings("unchecked")
        Map<String, Object> outcome = c.outcome() instanceof Map<?, ?> m ? new TreeMap<>((Map<String, Object>) m) : new TreeMap<>();
        if (u.refundAmount() != null) {
            UUID booking = c.bookingId();
            if (booking == null) throw ApiError.badRequest("case_has_no_booking");
            long amount = u.refundAmount();
            if (amount <= 0) throw ApiError.badRequest("invalid_refund");
            // Claim first: the row is written as pending before any money moves; a retry sees pending/done and stops here.
            UUID key = RequestId.uuidV7();
            int claimed = Sql.on(db, """
                    UPDATE cases SET outcome = jsonb_set(COALESCE(outcome, '{}'), '{refund}', $2), updated_at = now() WHERE id = $1 AND outcome->'refund' IS NULL""",
                    id, Sql.jsonb(Json.obj("status", "pending", "key", key.toString(), "requested", amount))).update();
            if (claimed == 0) throw ApiError.conflict("refund_already_claimed");
            long refunded;
            try {
                refunded = bookings.refundAll(booking, amount, new Actor("staff", st.id()));
            } catch (ApiError e) {
                if (e.status() == 409 && e.code().equals("settlement_in_transfer")) {
                    // Refused before any money moved: release the claim so staff can refund once Toss settles the batch.
                    Sql.on(db, "UPDATE cases SET outcome = outcome - 'refund', updated_at = now() WHERE id = $1 AND outcome->'refund'->>'key' = $2",
                            id, key.toString()).update();
                    throw e;
                }
                Ops.audit(db, "staff", st.id(), "case.refund_failed", id.toString(), Json.obj("key", key.toString(), "requested", amount));
                throw e;
            } catch (RuntimeException e) {
                Ops.audit(db, "staff", st.id(), "case.refund_failed", id.toString(), Json.obj("key", key.toString(), "requested", amount));
                throw e;
            }
            outcome.put("refund", Json.obj("status", "done", "key", key.toString(), "requested", amount, "refunded", refunded));
            Ops.audit(db, "staff", st.id(), "case.refund", id.toString(), Json.obj("requested", amount, "refunded", refunded));
        }
        if (u.holdSettlement() != null) {
            UUID booking = c.bookingId();
            if (booking == null) throw ApiError.badRequest("case_has_no_booking");
            boolean hold = u.holdSettlement();
            String from = hold ? "pending" : "held";
            String to = hold ? "held" : "pending";
            int moved = Sql.on(db, "UPDATE settlements SET state = $3 WHERE booking_id = $1 AND state = $2 AND payout_id IS NULL", booking, from, to).update();
            if (moved == 0) throw ApiError.conflict("settlement_state");
            outcome.put("hold", hold);
            Ops.audit(db, "staff", st.id(), "settlement.hold", booking.toString(), Json.obj("hold", hold, "case_id", id.toString()));
        }
        int moved = Sql.on(db, """
                UPDATE cases SET status = COALESCE($3, status), assignee_id = COALESCE($4, assignee_id), outcome = $5, updated_at = now(),
                           resolved_at = CASE WHEN $3 IN ('resolved', 'rejected') THEN now() ELSE resolved_at END
                         WHERE id = $1 AND status = $2""", id, c.status(), u.status(), u.assigneeId(), Sql.jsonb(outcome)).update();
        if (moved == 0) throw ApiError.conflict("case_changed");
        String note = u.note() == null ? null : RustStr.trim(u.note());
        if (note != null && !note.isEmpty()) {
            Sql.on(db, "INSERT INTO case_notes (case_id, author_id, body) VALUES ($1, $2, $3)", id, st.id(), note).update();
        }
        Ops.audit(db, "staff", st.id(), "case.update", id.toString(), Json.obj("status", u.status(),
                "assignee_id", u.assigneeId() == null ? null : u.assigneeId().toString()));
        return Http.json(200, caseView(id));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ReassignBody(Long couponAmount) {}

    /** Moves the job to another partner and tells everyone. The case moves open -> investigating. */
    @PostMapping("/v1/admin/cases/{id}/reassign")
    public ResponseEntity<byte[]> reassign(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        ReassignBody b = BookingRoutes.strictBody(req, ReassignBody.class);
        CaseRow c = loadCase(id);
        UUID booking = c.bookingId();
        if (booking == null) throw ApiError.badRequest("case_has_no_booking");
        long coupon = b.couponAmount() == null ? 0 : b.couponAmount();
        if (coupon != 0 && st.role() != Auth.Role.STAFF_ADMIN) throw ApiError.forbidden();
        if (coupon < 0 || coupon > MAX_APOLOGY_COUPON) throw ApiError.badRequest("invalid_coupon");
        UUID next = noshow.reassign(booking, coupon);
        String to = c.status().equals("open") ? "investigating" : c.status();
        Sql.on(db, """
                UPDATE cases SET status = $2, outcome = COALESCE(outcome, '{}') || jsonb_build_object('reassigned_to', $3::text, 'apology_coupon', $4::bigint), updated_at = now()
                         WHERE id = $1""", id, to, next.toString(), coupon).update();
        Ops.audit(db, "staff", st.id(), "booking.reassign", booking.toString(), Json.obj("case_id", id.toString(), "to_pro", next.toString(), "coupon", coupon));
        return Http.json(200, caseView(id));
    }
}
