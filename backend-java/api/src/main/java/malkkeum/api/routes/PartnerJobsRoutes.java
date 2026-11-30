package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.i18n.I18n;
import malkkeum.api.jobs.Automation;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.Req;
import malkkeum.domain.Won;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.partner.Partner;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Partner jobs: feed, preview, atomic accept, quotes, schedule, assignment, memo, completion, reschedule replies, and
 * the stale-quote close pass. rust: routes/partner_jobs.rs.
 */
@RestController
public class PartnerJobsRoutes {
    static final long FEED_LIMIT = 100;
    static final long MAX_QUOTE = 50_000_000;
    static final int MAX_NOTE = 500;
    static final int MAX_MEMO_CHARS = 1000;
    static final long MAX_RANGE_DAYS = 62;
    static final long CALL_DAYS_AFTER_VISIT = 3;
    public static final String QUOTE_CLOSE_JOB = "quote_close";
    /** How often waiting quotes on visits that have passed (or were cancelled) are closed. */
    public static final long STALE_QUOTE_PASS_EVERY_SECS = 300;

    /** Same rule as domain partner.is_visible, in SQL for the feed; imported and not-yet-cut-over bookings stay with staff. */
    static final String VISIBLE = """
            p.status = 'verified' AND p.kind = 'partner'
                AND b.service_code = ANY(pp.services) AND b.district_code = ANY(pp.districts)
                AND (EXTRACT(ISODOW FROM b.visit_date)::int - 1)::smallint = ANY(pp.weekdays)
                AND (CASE WHEN b.start_hour < 12 THEN 'morning' ELSE 'afternoon' END) = ANY(pp.day_parts)
                AND NOT (b.visit_date = ANY(pp.days_off))""" + " AND " + Automation.allowed("b");

    /** The booking's counts options in the owner's catalogue order: [{label_key, label}], null for non-counts services. */
    static final String COUNT_UNITS = """
            (SELECT jsonb_agg(jsonb_build_object('label_key', u.v->'label_key', 'label', u.v->'label') ORDER BY u.ord)
                FROM services s, jsonb_array_elements(s.pricing->'units') WITH ORDINALITY AS u(v, ord)
                WHERE s.code = b.service_code AND s.pricing->>'type' = 'counts')""";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final PartnerRoutes partner;
    private final Notify notify;
    private final ChatRoutes chat;

    public PartnerJobsRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, PartnerRoutes partner, Notify notify, ChatRoutes chat) {
        this.chat = chat;
        this.notify = notify;
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.partner = partner;
    }

    /** Whether the consult-first flow is on (owner setting consult_first). rust: consult.rs::enabled. */
    static boolean consultEnabled(JdbcClient db, Config cfg) { return SettingsRegistry.getFlag(db, cfg, "consult_first"); }

    Object countUnits(UUID id) {
        return Sql.on(db, "SELECT " + COUNT_UNITS + " FROM bookings b WHERE b.id = $1", id).query((rs, n) -> Optional.ofNullable(rs.getString(1)).map(malkkeum.api.core.SerdeJson::parse))
                .single().orElse(null);
    }

    @GetMapping("/v1/partner/jobs")
    public ResponseEntity<byte[]> feed(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        Query q = Query.parse(req.getQueryString());
        String kind = q.req("kind");
        boolean includeClosed = q.optBool("include_closed").orElse(false);
        Optional<String> sort = q.opt("sort");
        if (consultEnabled(db, cfg)) return Http.json(200, List.of());
        int consultation = BookingStatus.CONSULTATION.asI16();
        int confirmed = BookingStatus.CONFIRMED.asI16();
        String kindFilter = switch (kind) {
            case "direct" -> "b.answers IS NULL AND (b.status = %d AND b.pro_id IS NULL AND b.team_name IS NULL OR $2 AND b.status >= %d AND b.visit_date >= %s)"
                    .formatted(confirmed, confirmed, Util.KST_TODAY);
            case "quote" -> "b.answers IS NOT NULL AND (b.status = %d OR $2 AND b.visit_date >= %s)".formatted(consultation, Util.KST_TODAY);
            default -> throw ApiError.badRequest("invalid_kind");
        };
        String order = switch (sort.orElse("")) {
            case "visit" -> "b.visit_date, b.start_hour";
            case "amount" -> "COALESCE(b.list_price, b.estimate) DESC";
            default -> "b.created_at DESC";
        };
        // Only the neighbourhood (dong) part of the road address is exposed before commitment.
        String sql = """
                SELECT b.id, b.service_code, b.unit_index, b.unit_counts, %s AS count_units, b.district_code, split_part(b.address->>'road_address', ' ', 2) AS road_area, b.visit_date, b.start_hour, b.minutes,
                           (b.address->>'size_pyeong')::int AS size_pyeong, b.answers->>'building' AS building, b.answers, b.list_price AS customer_price, b.estimate, p.fee_bps,
                           (SELECT amount FROM quotes q WHERE q.booking_id = b.id AND q.pro_id = p.id AND q.state <> 'withdrawn') AS my_quote,
                           (b.pro_id IS NULL AND b.status IN (%d, %d)) AS is_open, b.created_at
                         FROM bookings b, pros p JOIN partner_prefs pp ON pp.pro_id = p.id
                         WHERE p.id = $1 AND b.visit_date > %s AND %s AND (%s)
                         ORDER BY %s LIMIT $3""".formatted(COUNT_UNITS, consultation, confirmed, Util.KST_TODAY, VISIBLE, kindFilter, order);
        List<Object> rows = Sql.on(db, sql, a.id(), includeClosed, FEED_LIMIT).query((rs, n) -> (Object) Json.obj(
                "id", rs.getObject("id", UUID.class).toString(), "service_code", rs.getString("service_code"), "unit_index", Bookings.i64(rs, "unit_index"),
                "unit_counts", Bookings.shorts(rs, "unit_counts"), "count_units", Bookings.jsonb(rs, "count_units"), "district_code", rs.getString("district_code"),
                "road_area", rs.getString("road_area"), "visit_date", rs.getObject("visit_date", LocalDate.class).toString(), "start_hour", (long) rs.getShort("start_hour"),
                "minutes", Bookings.i64(rs, "minutes"), "size_pyeong", Bookings.i64(rs, "size_pyeong"), "building", rs.getString("building"),
                "answers", Bookings.jsonb(rs, "answers"), "customer_price", Bookings.i64(rs, "customer_price"), "estimate", Bookings.i64(rs, "estimate"),
                "fee_bps", (long) rs.getInt("fee_bps"), "my_quote", Bookings.i64(rs, "my_quote"), "is_open", rs.getBoolean("is_open"),
                "created_at", Bookings.ts(rs, "created_at").toString())).list();
        return Http.json(200, rows);
    }

    /** Before commitment only space facts are returned; after, address, notes and the masked name. */
    @GetMapping("/v1/partner/jobs/{id}")
    public ResponseEntity<byte[]> job(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        BookingRow b = BookingRow.load(db, id);
        int feeBps = Sql.on(db, "SELECT fee_bps FROM pros WHERE id = $1", a.id()).query(Integer.class).single();
        boolean committed = a.id().equals(b.proId());
        // Pros see a job only if it is theirs, or still open and matches their prefs (same rule as the feed).
        boolean openToClaim = b.proId() == null && visibleTo(id, a.id());
        if (!committed && !openToClaim) throw ApiError.notFound();
        Long gross = b.finalPrice() != null ? b.finalPrice() : b.listPrice();
        Object pay = gross == null ? null : GrowthRoutes.serde(Partner.payout(new Won(gross), feeBps));
        Map<String, Object> j = b.json();
        Map<String, Object> view = Json.obj();
        for (String k : List.of("id", "number", "service_code", "unit_index", "unit_counts", "district_code", "visit_date", "start_hour", "minutes",
                "status", "answers", "estimate", "reschedule", "balance_paid")) {
            view.put(k, j.get(k));
        }
        view.put("size_pyeong", Json.at(b.address(), "size_pyeong"));
        view.put("kind", Json.at(b.address(), "kind"));
        view.put("cancelled", b.status() == -1);
        view.put("is_quote", b.answers() != null);
        view.put("count_units", countUnits(id));
        view.put("emergency", Safety.emergencyContacts(db));
        view.put("entry_code_set", b.entryCodeSet());
        view.put("checked_in_at", j.get("checked_in_at"));
        view.put("checked_out_at", j.get("checked_out_at"));
        String name = null;
        Object assignee = null;
        String memo = null;
        if (committed) {
            view.put("address", b.address());
            view.put("visit_notes", b.visitNotes());
            view.put("household", b.household());
            name = Auth.maskName(Sql.on(db, "SELECT name FROM users WHERE id = $1", b.userId()).query(String.class).single());
            assignee = Sql.on(db, "SELECT jsonb_build_object('id', m.id, 'name', m.name) FROM bookings b JOIN team_members m ON m.id = b.assignee_id WHERE b.id = $1", id)
                    .query(String.class).optional().map(malkkeum.api.core.SerdeJson::parse).orElse(null);
            memo = Sql.on(db, "SELECT team_memo FROM bookings WHERE id = $1", id).query(String.class).single();
        }
        // Masked-number calls allowed until 3 days after the visit.
        boolean canCall = committed && ChronoUnit.DAYS.between(b.visitDate(), RustTime.todayKst()) <= CALL_DAYS_AFTER_VISIT && b.status() >= 2;
        return Http.json(200, Json.obj("booking", view, "committed", committed, "payout", pay, "customer_name", name, "assignee", assignee,
                "team_memo", memo, "can_call", canCall));
    }

    /** Consult-first: staff assign every visit by hand, so no job is open to partners. A job already given stays theirs. */
    boolean visibleTo(UUID booking, UUID pro) {
        if (consultEnabled(db, cfg)) return false;
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM bookings b, pros p JOIN partner_prefs pp ON pp.pro_id = p.id WHERE b.id = $1 AND p.id = $2 AND " + VISIBLE + ")",
                booking, pro).query(Boolean.class).single();
    }

    /** Whether the job can still be claimed: confirmed, unassigned, and not waiting for a quote. */
    boolean claimable(UUID job) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM bookings WHERE id = $1 AND pro_id IS NULL AND team_name IS NULL AND status = "
                + BookingStatus.CONFIRMED.asI16() + " AND answers IS NULL)", job).query(Boolean.class).single();
    }

    /** Whether the job is held by this pro in the team-assigned state and the member is on the pro's team. */
    boolean assignable(UUID job, UUID pro, UUID member) {
        return Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM bookings b JOIN team_members m ON m.pro_id = b.pro_id
                           WHERE b.id = $1 AND b.pro_id = $2 AND b.status = %d AND m.id = $3 AND m.invite_status = 'active')"""
                .formatted(BookingStatus.TEAM_ASSIGNED.asI16()), job, pro, member).query(Boolean.class).single();
    }

    /** First-come accept. The UPDATE's WHERE clause is the lock: exactly one pro wins. */
    @PostMapping("/v1/partner/jobs/{id}/accept")
    public ResponseEntity<byte[]> accept(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        BookingCore.requirePhone(db, a.id());
        Quality.checkOfferGate(db, cfg, a.id());
        if (!visibleTo(id, a.id())) throw ApiError.notFound();
        int assigned = BookingStatus.TEAM_ASSIGNED.asI16();
        int confirmed = BookingStatus.CONFIRMED.asI16();
        Notify.Queued queued = tx.execute(s -> {
            ProSchedule.lockSchedule(db, a.id());
            Optional<Object[]> won = Sql.on(db, """
                    UPDATE bookings SET pro_id = $2, status = %d, accepted_at = now(), updated_at = now(),
                               assignee_id = (SELECT id FROM team_members WHERE pro_id = $2 AND role = 'owner')
                             WHERE id = $1 AND pro_id IS NULL AND team_name IS NULL AND status = %d AND answers IS NULL
                               AND NOT EXISTS (SELECT 1 FROM bookings o WHERE o.pro_id = $2 AND %s) AND %s
                             RETURNING user_id, number""".formatted(assigned, confirmed, ProSchedule.clash("bookings"), Automation.allowed("bookings")), id, a.id())
                    .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).optional();
            if (won.isEmpty()) {
                boolean overlaps = claimable(id) && ProSchedule.scheduleClash(db, id, "pro_id", a.id());
                throw ApiError.conflict(overlaps ? "schedule_overlap" : "already_taken");
            }
            // Queued with the claim: after the commit nothing can fail the request.
            return notify.enqueue(Recipient.user((UUID) won.get()[0]), "booking.status", "청소팀이 배정됐어요", (String) won.get()[1],
                    Json.obj("booking_id", id.toString(), "status", 2L));
        });
        notify.deliver(queued, java.time.Instant.now());
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", id.toString()));
        return Http.json(200, Json.obj("ok", true, "booking_id", id.toString()));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record QuoteInput(@Req long amount, @Body.Default String note) {
        String noteText() { return note == null ? "" : note; }

        long validate() {
            if (amount >= 1 && amount <= MAX_QUOTE && noteText().codePointCount(0, noteText().length()) <= MAX_NOTE) return new Won(amount).round100().value();
            throw ApiError.badRequest("invalid_quote");
        }
    }

    @PostMapping("/v1/partner/jobs/{id}/quote")
    public ResponseEntity<byte[]> submitQuote(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        QuoteInput q = GrowthRoutes.defaultedBody(req, QuoteInput.class, "note");
        BookingCore.requirePhone(db, a.id());
        long amount = q.validate();
        if (consultEnabled(db, cfg)) throw ApiError.conflict("request_closed");
        boolean open = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM bookings b, pros p JOIN partner_prefs pp ON pp.pro_id = p.id WHERE b.id = $1 AND p.id = $2 AND b.status = "
                + BookingStatus.CONSULTATION.asI16() + " AND b.answers IS NOT NULL AND " + VISIBLE + ")", id, a.id()).query(Boolean.class).single();
        if (!open) throw ApiError.conflict("request_closed");
        Sql.on(db, "INSERT INTO quotes (booking_id, pro_id, amount, note) VALUES ($1,$2,$3,$4) ON CONFLICT (booking_id, pro_id) DO UPDATE SET amount = $3, note = $4, state = 'waiting', updated_at = now() WHERE quotes.state = 'withdrawn'",
                id, a.id(), amount, RustStr.trim(q.noteText())).update();
        notify.send(Recipient.STAFF, "quote.submitted", Json.obj("booking_id", id.toString()));
        return Http.json(200, Json.obj("ok", true));
    }

    @PutMapping("/v1/partner/jobs/{id}/quote")
    public ResponseEntity<byte[]> editQuote(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        QuoteInput q = GrowthRoutes.defaultedBody(req, QuoteInput.class, "note");
        long amount = q.validate();
        int r = Sql.on(db, "UPDATE quotes SET amount = $3, note = $4, updated_at = now() WHERE booking_id = $1 AND pro_id = $2 AND state = 'waiting'",
                id, a.id(), amount, RustStr.trim(q.noteText())).update();
        if (r == 0) throw ApiError.conflict("quote_locked");
        notify.send(Recipient.STAFF, "quote.submitted", Json.obj("booking_id", id.toString()));
        return Http.json(200, Json.obj("ok", true));
    }

    @DeleteMapping("/v1/partner/jobs/{id}/quote")
    public ResponseEntity<byte[]> withdrawQuote(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        int r = Sql.on(db, "UPDATE quotes SET state = 'withdrawn', updated_at = now() WHERE booking_id = $1 AND pro_id = $2 AND state = 'waiting'", id, a.id()).update();
        if (r == 0) throw ApiError.conflict("quote_locked");
        return Http.json(200, Json.obj("ok", true));
    }

    /** Closes waiting quotes whose visit day has passed or whose booking was cancelled. Runs on a timer, never on a read. */
    public static long closeStaleQuotes(JdbcClient db) {
        return db.sql("UPDATE quotes q SET state = 'closed' FROM bookings b WHERE q.booking_id = b.id AND q.state = 'waiting' AND (b.visit_date <= "
                + Util.KST_TODAY + " OR b.status = " + BookingStatus.CANCELLED.asI16() + ")").update();
    }

    /** Latest activity first; keyset cursor over (updated_at, id). Only the quotes on the page are marked seen. */
    @GetMapping("/v1/partner/quotes")
    public ResponseEntity<byte[]> myQuotes(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        Query q = Query.parse(req.getQueryString());
        long limit = Paging.pageLimit(q);
        Paging.TsId c = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        List<Object> rows = partner.jsonRows("""
                SELECT to_jsonb(x) FROM (SELECT q.id, q.booking_id, q.amount, q.note, q.state, q.seen_by_pro, q.created_at, q.updated_at,
                           b.service_code, b.visit_date, b.start_hour, b.estimate, b.district_code, b.answers FROM quotes q JOIN bookings b ON b.id = q.booking_id
                           WHERE q.pro_id = $1 AND q.state <> 'withdrawn' AND ($2::timestamptz IS NULL OR (q.updated_at, q.id) < ($2, $3))
                           ORDER BY q.updated_at DESC, q.id DESC LIMIT $4) x ORDER BY x.updated_at DESC, x.id DESC""",
                a.id(), Bookings.odt(c.ts()), c.id(), limit);
        UUID[] shown = rows.stream().map(r -> Json.at(r, "id") instanceof String s ? Auth.parseUuid(s).orElse(null) : null)
                .filter(java.util.Objects::nonNull).toArray(UUID[]::new);
        Sql.on(db, "UPDATE quotes SET seen_by_pro = TRUE WHERE pro_id = $1 AND NOT seen_by_pro AND id = ANY($2)", a.id(), shown).update();
        return Paging.paged(rows, limit, r -> r, r -> PartnerRoutes.jsonRowCursor(r, "updated_at", "id"));
    }

    @GetMapping("/v1/partner/schedule")
    public ResponseEntity<byte[]> schedule(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        LocalDate[] m = range(Query.parse(req.getQueryString()));
        if (ChronoUnit.DAYS.between(m[0], m[1]) > MAX_RANGE_DAYS) throw ApiError.badRequest("range_too_large");
        return Http.json(200, Bookings.rows(Sql.on(db, "SELECT " + BookingRow.BOOKING_COLS
                + " FROM bookings b WHERE b.pro_id = $1 AND b.visit_date BETWEEN $2 AND $3 ORDER BY b.visit_date, b.start_hour", a.id(), m[0], m[1])));
    }

    /** {@code Query<Month>} / {@code Query<Range>}: from and to as NaiveDate, both required; anything else is 400. */
    static LocalDate[] range(Query q) {
        String from = q.req("from");
        String to = q.req("to");
        return new LocalDate[] {RustTime.parseNaiveDate(from).orElseThrow(Query::bad), RustTime.parseNaiveDate(to).orElseThrow(Query::bad)};
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Assign(@Req String memberId) {
        /** serde's Uuid: an unparsable id is a data error (422). */
        UUID member() { return RustTime.parseUuid(memberId).orElseThrow(Body::invalid); }
    }

    @PostMapping("/v1/partner/jobs/{id}/assign")
    public ResponseEntity<byte[]> assign(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        UUID member = GrowthRoutes.body(req, Assign.class).member();
        int assigned = BookingStatus.TEAM_ASSIGNED.asI16();
        tx.executeWithoutResult(s -> {
            ProSchedule.lockSchedule(db, a.id());
            int r = Sql.on(db, """
                    UPDATE bookings SET assignee_id = $3, updated_at = now() WHERE id = $1 AND pro_id = $2 AND status = %d
                               AND EXISTS (SELECT 1 FROM team_members m WHERE m.id = $3 AND m.pro_id = $2 AND m.invite_status = 'active')
                               AND NOT EXISTS (SELECT 1 FROM bookings o WHERE o.assignee_id = $3 AND %s)""".formatted(assigned, ProSchedule.clash("bookings")),
                    id, a.id(), member).update();
            if (r == 0) {
                boolean overlaps = assignable(id, a.id(), member) && ProSchedule.scheduleClash(db, id, "assignee_id", member);
                if (overlaps) throw ApiError.conflict("schedule_overlap");
                throw ApiError.notFound();
            }
        });
        String phone = Sql.on(db, "SELECT phone FROM team_members WHERE id = $1", member).query(String.class).single();
        // Member app: in-app notification + push + live event. The SMS stays for members without the app.
        Util.bestEffort("member_assigned", () -> notify.notify(Recipient.member(member), "job.assigned", "새 작업이 배정됐어요",
                "앱에서 일정과 주소를 확인하세요", Json.obj("booking_id", id.toString())));
        String text = I18n.tr(I18n.localeOf(db, Recipient.member(member)), "새 작업이 배정됐어요");
        partner.sendText(phone, "job.assigned", text, "assignment text not queued");
        return Http.json(200, Json.obj("ok", true));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Memo(@Req String memo) {}

    @PutMapping("/v1/partner/jobs/{id}/memo")
    public ResponseEntity<byte[]> memo(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Memo m = GrowthRoutes.body(req, Memo.class);
        if (m.memo().codePointCount(0, m.memo().length()) > MAX_MEMO_CHARS) throw ApiError.badRequest("memo_too_long");
        if (Sql.on(db, "UPDATE bookings SET team_memo = $3 WHERE id = $1 AND pro_id = $2", id, a.id(), m.memo()).update() == 0) throw ApiError.notFound();
        return Http.json(200, Json.obj("ok", true));
    }

    /** The owner's completion; the rules and writes are BookingCore.completeJob, shared with the team member's. */
    @PostMapping("/v1/partner/jobs/{id}/complete")
    public ResponseEntity<byte[]> complete(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        BookingCore.CompletionBody c = GrowthRoutes.body(req, BookingCore.CompletionBody.class);
        BookingRow b = BookingRow.load(db, id);
        if (!a.id().equals(b.proId())) throw ApiError.notFound();
        BookingCore.Completed done = BookingCore.completeJob(db, tx, cfg, b, a.id(), null, c, notify, chat);
        return Http.json(200, Json.obj("ok", true, "payout_date", done.payoutDate() == null ? null : done.payoutDate().toString(), "net", done.net()));
    }

    /** requested_at: reschedule.requested_at of the request the pro's screen showed; a newer request is a 409. */
    @JsonNaming(SnakeCaseStrategy.class)
    record RescheduleReply(@Req boolean accept, @Body.Default String requestedAt) {}

    /** The request's requested_at as the job detail sent it (none on requests from before it was stored). */
    static String requestedAt(Object reschedule) { return Json.at(reschedule, "requested_at") instanceof String s ? s : null; }

    @PostMapping("/v1/partner/jobs/{id}/reschedule")
    public ResponseEntity<byte[]> replyReschedule(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        RescheduleReply r = GrowthRoutes.body(req, RescheduleReply.class);
        BookingRow b = BookingRow.load(db, id);
        Object pending = b.reschedule();
        if (pending == null || !a.id().equals(b.proId())) throw ApiError.notFound();
        if (b.status() < 0 || b.status() > 2) throw ApiError.conflict("booking_closed");
        if (!java.util.Objects.equals(requestedAt(pending), r.requestedAt())) throw ApiError.conflict("reschedule_changed");
        UUID thread = b.threadId();
        if (r.accept()) {
            Object[] slot = confirmReschedule(b, a.id(), pending);
            notify.notify(Recipient.user(b.userId()), "booking.reschedule_confirmed", "변경된 일정이 확정됐어요", b.number(),
                    Json.obj("booking_id", id.toString()));
            if (thread != null) {
                Util.bestEffort("chat", () -> chat.postSystem(thread, "rescheduled", Json.obj("visit_date", slot[0].toString(), "start_hour", slot[1])));
            }
        } else {
            // The job never left its slot, so declining only closes the request the pro saw.
            int closed = Sql.on(db, "UPDATE bookings SET reschedule = NULL WHERE id = $1 AND reschedule->>'requested_at' IS NOT DISTINCT FROM $2", id, r.requestedAt()).update();
            if (closed == 0) throw ApiError.conflict("reschedule_changed");
            UUID ops = ChatRoutes.bookingThread(db, "partner", a.id(), id, b.serviceCode());
            ChatRoutes.MessageRow msg = ChatRoutes.insertMessage(db, ops, "partner", a.id(), "system", Json.obj("code", "reschedule_declined"));
            chat.broadcastMessage(msg);
            if (thread != null) Util.bestEffort("chat", () -> chat.postSystem(thread, "reschedule_declined", Json.obj()));
        }
        return Http.json(200, Json.obj("ok", true));
    }

    /** The slot a pending reschedule asks for; requests made before the slot was held back carry none. */
    static Object[] requestedSlot(Object reschedule) {
        if (!(Json.at(reschedule, "to_date") instanceof String d)) return null;
        Optional<LocalDate> date = RustTime.parseNaiveDate(d);
        Object hour = Json.at(reschedule, "to_hour");
        if (date.isEmpty() || !(hour instanceof Long h) || h < 0 || h > 255) return null;
        return new Object[] {date.get(), h.intValue()};
    }

    /**
     * Moves the job to the request the pro confirmed and returns {visit_date, start_hour}. Locks in the order of the
     * booking paths (slot, then the pro's schedule, then the row). Any refusal rolls back, so the job keeps its slot.
     */
    Object[] confirmReschedule(BookingRow b, UUID pro, Object seen) {
        return tx.execute(s -> {
            Object[] slot = requestedSlot(seen);
            Util.SlotCount count = slot == null ? null : Util.lockAndCountSlot(db, (LocalDate) slot[0], (Integer) slot[1], b.id());
            ProSchedule.lockSchedule(db, pro);
            List<Optional<Object>> live = Sql.on(db, "SELECT reschedule FROM bookings WHERE id = $1 AND pro_id = $2 AND status BETWEEN 0 AND 2 FOR UPDATE", b.id(), pro)
                    .query((rs, n) -> Optional.ofNullable(Bookings.jsonb(rs, "reschedule"))).list();
            if (live.isEmpty()) throw ApiError.conflict("booking_changed");
            if (live.get(0).isEmpty() || !java.util.Objects.equals(requestedAt(live.get(0).get()), requestedAt(seen))) throw ApiError.conflict("reschedule_changed");
            if (slot != null) {
                try {
                    malkkeum.domain.schedule.Schedule.checkDate(RustTime.todayKst(), (LocalDate) slot[0]);
                } catch (RuntimeException e) {
                    throw ApiError.conflict("reschedule_expired");
                }
            }
            if (count != null) malkkeum.domain.schedule.Schedule.checkCapacity(count.used(), count.capacity());
            Object[] moved = Sql.on(db, """
                    UPDATE bookings SET visit_date = COALESCE((reschedule->>'to_date')::date, visit_date),
                               start_hour = COALESCE((reschedule->>'to_hour')::smallint, start_hour), reschedule = NULL, updated_at = now()
                             WHERE id = $1 RETURNING visit_date, start_hour""", b.id())
                    .query((rs, n) -> new Object[] {rs.getObject(1, LocalDate.class), (long) rs.getShort(2)}).single();
            if (ProSchedule.scheduleClash(db, b.id(), "pro_id", pro)) throw ApiError.conflict("schedule_overlap");
            return moved;
        });
    }
}
