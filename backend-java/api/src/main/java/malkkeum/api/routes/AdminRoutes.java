package malkkeum.api.routes;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.ops.OpsStatus;
import malkkeum.api.realtime.Notify;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Replayable;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.quote.Quote;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Console desk: the booking list and detail, status changes, staff cancel, pro quotes, the payment request staff send in
 * the chat (final price, visit slot and deadline, holding the slot's seat until paid or expired) and its byte-for-byte
 * re-send, the chat inbox and the dashboard. The thread message and read routes are ChatRoutes' handlers under a second
 * path, as Rust mounts chat::messages, chat::send and chat::mark_read under /admin. rust: routes/admin.rs.
 */
@RestController
public class AdminRoutes {
    static final long MIN_QUOTE_PRICE = 10_000;
    static final long MAX_QUOTE_PRICE = 50_000_000;
    /** A final price below 30% or above 300% of the estimate is almost always a typo. */
    static final long QUOTE_RATIO_MIN_PCT = 30;
    static final long QUOTE_RATIO_MAX_PCT = 300;
    static final long LIST_LIMIT = 200;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Notify notify;
    private final ChatRoutes chat;
    private final Consult consult;
    private final Bookings bookings;
    private final FinanceRoutes finance;
    private final Config cfg;
    private final DashboardHome home;

    public AdminRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, Notify notify, Consult consult, ChatRoutes chat, Bookings bookings,
            FinanceRoutes finance, Config cfg, DashboardHome home) {
        this.db = db;
        this.home = home;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.notify = notify;
        this.consult = consult;
        this.chat = chat;
        this.bookings = bookings;
        this.finance = finance;
    }

    // ------------------------------------------------------------------ dashboard

    @GetMapping("/v1/admin/dashboard")
    public ResponseEntity<byte[]> dashboard(HttpServletRequest req) {
        Auth.Caller st = guard.staff(req);
        long[] row = db.sql("""
                SELECT
                           (SELECT count(*) FROM bookings WHERE visit_date = (now() AT TIME ZONE 'Asia/Seoul')::date AND status BETWEEN 1 AND 3),
                           (SELECT count(*) FROM bookings WHERE status = 0),
                           (SELECT count(*) FROM bookings WHERE status = 1 AND pro_id IS NULL AND team_name IS NULL),
                           (SELECT count(*) FROM chat_threads WHERE unread_staff > 0),
                           (SELECT count(*) FROM bookings WHERE created_at > now() - interval '30 days')""")
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)}).single();
        Object byService = SerdeJson.parse(db.sql("""
                SELECT COALESCE(jsonb_object_agg(service_code, n), '{}'::jsonb) FROM (SELECT service_code, count(*) n FROM bookings WHERE created_at > now() - interval '30 days' GROUP BY 1) x""")
                .query(String.class).single());
        // rust: growth.rs::dashboard_figures.
        Object[] growth = db.sql("""
                SELECT (SELECT round(avg(rating)::numeric, 1)::float8 FROM reviews WHERE NOT hidden),
                            (SELECT count(*) FROM referrals),
                            (SELECT count(*) FROM referrals WHERE state = 'rewarded')""")
                .query((rs, n) -> new Object[] {rs.getObject(1) == null ? null : rs.getDouble(1), rs.getLong(2), rs.getLong(3)}).single();
        Map<String, Object> out = Json.obj("today_jobs", row[0], "open_quotes", row[1], "unassigned", row[2], "unread_threads", row[3],
                "revenue_30d", finance.netRevenue30d(), "bookings_30d", row[4], "by_service", byService, "average_rating", growth[0],
                "referrals_invited", growth[1], "referrals_rewarded", growth[2]);
        out.put("flow", OpsStatus.flowStatus(db));
        // The screen signing in opens (운영 규칙): the home dashboard, or 상담함 as design v1.9 had it.
        out.put("console_home", SettingsRegistry.getText(db, cfg, "console_home"));
        if (req.getQueryString() != null && "home".equals(Query.parse(req.getQueryString()).opt("view").orElse(null))) out.put("home", home.view(st));
        return Http.json(200, out);
    }

    // ------------------------------------------------------------------ bookings

    /** SQL condition for a consult-first {@code stage}; unknown names are a bad request. */
    static String stageSql(String stage) {
        if (stage == null) return "TRUE";
        return switch (stage) {
            case "consult" -> "b.status = 0 AND b.final_price IS NULL";
            case "requested" -> "b.status = 0 AND b.final_price IS NOT NULL";
            case "paid" -> "b.status IN (1, 2)";
            case "visits" -> "b.status IN (1, 2, 3)";
            default -> throw ApiError.badRequest("invalid_stage");
        };
    }

    /** {@code Option<i16>} from the query string (Rust i16::from_str); anything else is 400. */
    static Short optI16(Query q, String key) {
        Long v = q.optI64(key).orElse(null);
        if (v != null && (v < Short.MIN_VALUE || v > Short.MAX_VALUE)) throw Query.bad();
        return v == null ? null : v.shortValue();
    }

    /** {@code q} as an ILIKE pattern: wildcards the caller typed are dropped, then the text is wrapped in %. */
    static String searchPattern(String q) { return q == null ? null : "%" + q.replace("%", "").replace("_", "") + "%"; }

    /** Earliest visit first; keyset cursor over (visit_date, start_hour, id). */
    @GetMapping("/v1/admin/bookings")
    public ResponseEntity<byte[]> listBookings(HttpServletRequest req) {
        guard.staff(req);
        Query q = Query.parse(req.getQueryString());
        Short status = optI16(q, "status");
        String service = q.opt("service").orElse(null);
        LocalDate from = FinanceRoutes.date(q, "from");
        LocalDate to = FinanceRoutes.date(q, "to");
        String search = searchPattern(q.opt("q").orElse(null));
        String stageName = q.opt("stage").orElse(null);
        // A service area (console 서비스 지역): bookings whose district one of its prefixes covers. Imported bookings carry
        // district_code '' (which every prefix would "cover") and their legal-dong code instead.
        String area = q.opt("area").filter(v -> !v.isBlank()).orElse(null);
        String cursor = q.opt("cursor").orElse(null);
        long limit = Paging.pageLimit(q);
        String stage = stageSql(stageName);
        String[] c = Paging.decodeCursor(cursor, 3);
        LocalDate date = null;
        Short hour = null;
        UUID id = null;
        if (c != null) {
            date = RustTime.parseNaiveDate(c[0]).orElseThrow(() -> ApiError.badRequest("invalid_cursor"));
            try {
                hour = Short.parseShort(c[1]);
            } catch (NumberFormatException e) {
                throw ApiError.badRequest("invalid_cursor");
            }
            id = RustTime.parseUuid(c[2]).orElseThrow(() -> ApiError.badRequest("invalid_cursor"));
        }
        List<BookingRow> rows = Sql.on(db, "SELECT " + BookingRow.BOOKING_COLS + " " + """
                FROM bookings b LEFT JOIN users u ON u.id = b.user_id
                         WHERE ($1::smallint IS NULL OR b.status = $1) AND ($2::text IS NULL OR b.service_code = $2)
                           AND ($3::date IS NULL OR b.visit_date >= $3) AND ($4::date IS NULL OR b.visit_date <= $4)
                           AND ($5::text IS NULL OR b.number ILIKE $5 OR u.phone LIKE $5 OR u.name ILIKE $5 OR b.address->>'road_address' ILIKE $5)
                           AND ($7::date IS NULL OR b.visit_date > $7 OR (b.visit_date = $7 AND (b.start_hour > $8::smallint OR (b.start_hour = $8::smallint AND b.id > $9::uuid))))
                           AND ($10::text IS NULL OR EXISTS (SELECT 1 FROM region_dongs d WHERE d.region_code = $10
                                AND (starts_with(COALESCE(NULLIF(b.district_code, ''), b.legal_dong_code), d.dong_prefix)
                                     OR starts_with(d.dong_prefix, COALESCE(NULLIF(b.district_code, ''), b.legal_dong_code)))))
                           AND\s""" + stage + " ORDER BY b.visit_date, b.start_hour, b.id LIMIT $6",
                status, service, from, to, search, limit, date, hour, id, area).query(BookingRow::map).list();
        return Paging.paged(rows, limit, BookingRow::json, r -> Paging.encodeCursor(r.visitDate().toString(), Short.toString(r.startHour()), r.id().toString()));
    }

    /** Stored quote answers as serde reads them; null when they do not decode (rust: from_value(..).ok()). */
    // shortcut: Serde does not enforce the @Req fields Body checks, so a stored answers object missing one decodes here
    // where serde gives None; stored answers are always written whole. Upgrade if partial answers are ever stored.
    static Quote.QuoteAnswers storedAnswers(Object answers) {
        if (answers == null) return null;
        try {
            return Serde.read(SerdeJson.write(answers), Quote.QuoteAnswers.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    @GetMapping("/v1/admin/bookings/{id}")
    public ResponseEntity<byte[]> bookingDetail(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        // PIPA 제29조 안전조치: every staff read of a customer's contact details leaves a record.
        Ops.audit(db, "staff", st.id(), "customer.pii_view", id.toString(), Json.obj("fields", List.of("phone", "email")));
        BookingRow booking = BookingRow.load(db, id);
        Object customer = SerdeJson.parse(Sql.on(db, "SELECT jsonb_build_object('id', id, 'name', name, 'phone', phone, 'email', email)::text FROM users WHERE id = $1",
                booking.userId()).query(String.class).optional().orElseThrow(ApiError::notFound));
        Object payments = SerdeJson.parse(Sql.on(db, """
                SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'amount', amount, 'kind', kind, 'status', status, 'refunded', refunded_amount, 'at', created_at) ORDER BY created_at), '[]'::jsonb)::text FROM payments WHERE booking_id = $1""",
                id).query(String.class).single());
        Quote.QuoteAnswers a = storedAnswers(booking.answers());
        Object breakdown = null;
        if (a != null) {
            var lines = CatalogRoutes.addonLines(db, a);
            // The booking was priced with its slot's peak surcharge; the breakdown must show the same peak.
            long peakBps = CatalogRoutes.slotPeakBps(db, booking.visitDate(), booking.startHour());
            breakdown = SerdeJson.parse(Serde.MAPPER.writeValueAsString(CatalogRoutes.loadFormula(db).estimateWithAddons(a, peakBps, lines)));
        }
        // M2.4: how the booking is paid and whether the office money actions are switched on (the console shows them only then).
        boolean officeMoney = malkkeum.api.security.Features.on(db, malkkeum.api.security.Features.OFFICE_MONEY);
        Object office = Sql.on(db, "SELECT payment_mode, stage, depositor_name, channel FROM bookings WHERE id = $1", id)
                .query((rs, n) -> Json.obj("payment_mode", rs.getString(1), "stage", rs.getString(2), "depositor_name", rs.getString(3),
                        "channel", rs.getString(4), "enabled", officeMoney)).single();
        return Http.json(200, Json.obj("booking", booking.json(), "customer", customer, "payments", payments, "estimate_breakdown", breakdown,
                "office", office));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record StatusChange(@Req short status, String teamName, UUID proId) {}

    @PostMapping("/v1/admin/bookings/{id}/status")
    public ResponseEntity<byte[]> changeStatus(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        StatusChange c = BookingRoutes.strictBody(req, StatusChange.class);
        BookingRow b = BookingRow.load(db, id);
        BookingStatus to = BookingStatus.fromI16(c.status()).orElseThrow(() -> ApiError.badRequest("invalid_status"));
        if (to == BookingStatus.CANCELLED) throw ApiError.badRequest("use_cancel");
        BookingStatus from = b.statusEnum();
        // Without a partner, staff close a paid visit straight from confirmed (team assignment happens outside the system).
        boolean deskDone = from == BookingStatus.CONFIRMED && to == BookingStatus.COMPLETED && b.proId() == null;
        if (!deskDone) from.transition(to);
        // Deposit confirms quote bookings, and a pro's job completes through the completion check; staff can't shortcut either.
        if (from == BookingStatus.CONSULTATION) throw ApiError.conflict("deposit_required");
        if (to == BookingStatus.COMPLETED && b.proId() != null) throw ApiError.conflict("pro_completes_job");
        UUID crew = crewFor(to, b, c.proId());
        if (to == BookingStatus.TEAM_ASSIGNED && b.proId() == null && crew == null && (c.teamName() == null || RustStr.trim(c.teamName()).isEmpty())) {
            throw ApiError.badRequest("team_required");
        }
        // Plan §3: with feature.team_app on, the free-text team name is read-only.
        String teamName = c.teamName() == null || Features.on(db, Features.TEAM_APP) ? null : RustStr.trim(c.teamName());
        // A named crew leader is assigned the way every other path assigns a pro: owner member, accepted_at, no clash.
        tx.executeWithoutResult(s -> {
            if (crew != null) ProSchedule.lockSchedule(db, crew);
            int moved = Sql.on(db, """
                    UPDATE bookings SET status = $3,
                               team_name = CASE WHEN $3 = 1 THEN NULL ELSE COALESCE($4, team_name) END,
                               pro_id = CASE WHEN $3 = 1 THEN NULL ELSE COALESCE($5::uuid, pro_id) END,
                               assignee_id = CASE WHEN $3 = 1 THEN NULL
                                   WHEN $5::uuid IS NOT NULL THEN (SELECT id FROM team_members WHERE pro_id = $5::uuid AND role = 'owner')
                                   ELSE assignee_id END,
                               accepted_at = CASE WHEN $5::uuid IS NOT NULL THEN now() ELSE accepted_at END,
                               completed_at = CASE WHEN $3 = 3 THEN now() ELSE completed_at END, updated_at = now()
                             WHERE id = $1 AND status = $2
                               AND ($5::uuid IS NULL OR NOT EXISTS (SELECT 1 FROM bookings o WHERE o.pro_id = $5::uuid AND %s))"""
                    .formatted(ProSchedule.clash("bookings")),
                    id, b.status(), c.status(), teamName, crew).update();
            if (moved == 0) {
                boolean overlaps = crew != null && ProSchedule.scheduleClash(db, id, "pro_id", crew);
                throw ApiError.conflict(overlaps ? "schedule_overlap" : "booking_changed");
            }
        });
        Ops.audit(db, "staff", st.id(), "booking.status", id.toString(), Json.obj("from", (long) b.status(), "to", (long) c.status()));
        if (crew != null) {
            BookingEvents.append(db, id, "assign", null, crew.toString(), "staff", st.id(), null, Json.obj());
            notify.notify(Recipient.pro(crew), "job.assigned", "새 현장이 배정됐어요", b.number(), Json.obj("booking_id", id.toString()));
        }
        if (c.status() == 1 && b.proId() != null) crewUnassigned(b, st.id());
        if (to == BookingStatus.COMPLETED) {
            // Rewards, the chat line and the review request, the same as the next-day completion.
            BookingRow done = BookingRow.load(db, id);
            consult.finishVisit(done);
            return Http.json(200, done.json());
        }
        if (b.threadId() != null) {
            // The status is committed: a chat hiccup must not turn it into a 5xx.
            Util.bestEffort("chat", () -> chat.postSystem(b.threadId(), "status_changed", Json.obj("status", (long) c.status())));
        }
        notify.notify(Recipient.user(b.userId()), "booking.status", "예약 상태가 바뀌었어요", b.number(),
                Json.obj("booking_id", id.toString(), "status", (long) c.status()));
        return Http.json(200, BookingRow.load(db, id).json());
    }

    /**
     * The crew leader staff hand a job to. With feature.team_app on, team assigned (status 2) needs a booking pro: a
     * verified crew leader named here, or the pro already on it; the free-text team name no longer counts. Off, a
     * leader cannot be named and the old team-name rule stands. Null when none is named.
     */
    UUID crewFor(BookingStatus to, BookingRow b, UUID named) {
        boolean teamApp = Features.on(db, Features.TEAM_APP);
        if (named != null && (!teamApp || to != BookingStatus.TEAM_ASSIGNED || b.proId() != null || !Guard.isTeamLeader(db, named))) {
            throw ApiError.badRequest("invalid_pro");
        }
        if (teamApp && to == BookingStatus.TEAM_ASSIGNED && b.proId() == null && named == null) throw ApiError.badRequest("pro_required");
        return named;
    }

    /**
     * A status reset to paid took a DODA team leader (pros kind crew) off the job: logged and announced like an unassign
     * on the assignment board, so the leader's app and the board stay right. Marketplace partners are left as before.
     * Java only (Uzipsa team app).
     */
    private void crewUnassigned(BookingRow b, UUID staff) {
        boolean crew = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM pros WHERE id = $1 AND kind = 'crew')", b.proId()).query(Boolean.class).single();
        if (!crew) return;
        Map<String, Object> via = Json.obj("via", "status");
        BookingEvents.append(db, b.id(), "assign", b.proId().toString(), null, "staff", staff, null, via);
        BookingEvents.append(db, b.id(), "status", Short.toString(b.status()), "1", "staff", staff, null, via);
        notify.send(Recipient.pro(b.proId()), "job.unassigned", Json.obj("booking_id", b.id().toString(), "visit_date", b.visitDate().toString()));
        notify.send(Recipient.STAFF, "assign.changed", Json.obj("date", b.visitDate().toString()));
    }

    /** None = full refund; otherwise refund at most this amount (late-cancel fee). serde(deny_unknown_fields). */
    @JsonNaming(SnakeCaseStrategy.class)
    record CancelRequest(Long refundAmount) {}

    /**
     * Staff cancel. Live role, not the token: a deactivated account's token lives on for its TTL. Only an admin refunds
     * here (with the password again under the developer guard); a consultant's cancel leaves the refund as a request.
     */
    @PostMapping("/v1/admin/bookings/{id}/cancel")
    @Replayable(nest = "/v1/admin")
    public ResponseEntity<byte[]> cancel(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        Body.Parsed p = Body.struct(req, CancelRequest.class);
        Body.denyUnknown(p, CancelRequest.class);
        CancelRequest c = Body.bind(p.node(), CancelRequest.class);
        p.end();
        Auth.Role live = Auth.liveStaffRole(db, st.id());
        BookingRow b = BookingRow.load(db, id);
        b.statusEnum().transition(BookingStatus.CANCELLED);
        if (c.refundAmount() != null && c.refundAmount() < 0) throw ApiError.badRequest("invalid_amount");
        if (live != Auth.Role.STAFF_ADMIN) return cancelQueuingRefund(st, b, c.refundAmount());
        StepUp.requireRecentStepup(db, cfg, st, req.getHeader(StepUp.STEP_UP_HEADER));
        bookings.applyCancel(b, c.refundAmount(), new BookingMoney.Actor("staff", st.id()));
        Ops.audit(db, "staff", st.id(), "booking.cancel", id.toString(), Json.obj("refund_amount", c.refundAmount()));
        return Http.json(200, BookingRow.load(db, id).json());
    }

    /**
     * A consultant's cancel: the booking is cancelled with nothing refunded, and what is still paid waits as one pending
     * refund request until an admin approves it (RefundRequestRoutes). The request commits with the cancel. The answer is
     * the booking plus {@code refund_request_id} (null when nothing was paid).
     */
    private ResponseEntity<byte[]> cancelQueuingRefund(Auth.Caller st, BookingRow b, Long refundAmount) {
        UUID request = bookings.applyCancelAs(b, 0L, new BookingMoney.Actor("staff", st.id()), null, () -> {
            UUID queued = RefundRequestRoutes.queue(db, b.id(), refundAmount, st.id());
            // Nothing left to refund (a coupon paid it all): no approval will ever return the coupon, so a full-refund cancel does it now, as an admin's does.
            if (queued == null && refundAmount == null) Sql.on(db, "UPDATE coupons SET used_booking_id = NULL WHERE used_booking_id = $1", b.id()).update();
            return queued;
        });
        Ops.audit(db, "staff", st.id(), "booking.cancel", b.id().toString(),
                Json.obj("refund_amount", refundAmount, "refund_request", request == null ? null : request.toString()));
        if (request != null) notify.send(Recipient.STAFF, "refund_request.created", Json.obj("booking_id", b.id().toString(), "id", request.toString()));
        Map<String, Object> out = BookingRow.load(db, b.id()).json();
        out.put("refund_request_id", request == null ? null : request.toString());
        return Http.json(200, out);
    }

    @GetMapping("/v1/admin/bookings/{id}/quotes")
    public ResponseEntity<byte[]> quotesFor(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        List<Object> rows = Sql.on(db, """
                SELECT q.id, q.pro_id, p.name AS pro_name, p.team_name, (SELECT avg(rating)::float8 FROM reviews r WHERE r.pro_id = p.id AND NOT r.hidden) AS rating, q.amount, q.note, q.state
                         FROM quotes q JOIN pros p ON p.id = q.pro_id WHERE q.booking_id = $1 AND q.state <> 'withdrawn' ORDER BY q.amount""", id)
                .query((rs, n) -> (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "pro_id", rs.getObject(2, UUID.class).toString(),
                        "pro_name", rs.getString(3), "team_name", rs.getString(4), "rating", rs.getObject(5) == null ? null : rs.getDouble(5),
                        "amount", rs.getLong(6), "note", rs.getString(7), "state", rs.getString(8))).list();
        return Http.json(200, rows);
    }

    // ------------------------------------------------------------------ inbox

    /** Staff inbox row: the thread plus the customer's name and phone (empty for partner threads). */
    @GetMapping("/v1/admin/threads")
    public ResponseEntity<byte[]> inbox(HttpServletRequest req) {
        guard.staff(req);
        String aud = Query.parse(req.getQueryString()).opt("audience").orElse("customer");
        if (!aud.equals("customer") && !aud.equals("partner")) throw ApiError.badRequest("invalid_audience");
        List<Object> rows = Sql.on(db, "SELECT " + ChatRoutes.THREAD_COLS + """
                , u.name AS customer_name, u.phone AS customer_phone FROM chat_threads t
                           LEFT JOIN users u ON u.id = t.user_id
                          WHERE t.audience = $1 ORDER BY (t.unread_staff > 0) DESC, t.last_message_at DESC LIMIT $2""", aud, LIST_LIMIT)
                .query((rs, n) -> {
                    Map<String, Object> m = ChatRoutes.ThreadRow.read(rs, n).json();
                    m.put("customer_name", rs.getString("customer_name"));
                    m.put("customer_phone", rs.getString("customer_phone"));
                    return (Object) m;
                }).list();
        return Http.json(200, rows);
    }

    // ------------------------------------------------------------------ payment requests

    @JsonNaming(SnakeCaseStrategy.class)
    record SendQuote(@Req long finalPrice, UUID quoteId, String note, @Body.Default LocalDate visitDate, @Body.Default Integer startHour,
            @Body.Default @JsonProperty("override") boolean overrideRatio) {
        SendQuote {
            if (startHour != null) Text.u8("start_hour", startHour);
        }
    }

    /** Checks the rounded price and its deposit. {@code overrideOk} lifts only the estimate-ratio guard. */
    static void checkQuotePrice(Won price, Won deposit, Long estimate, boolean overrideOk) {
        if (price.value() < MIN_QUOTE_PRICE || price.value() > MAX_QUOTE_PRICE || deposit.value() <= 0) throw ApiError.badRequest("invalid_amount");
        boolean outOfRatio = estimate != null && estimate > 0
                && (price.value() * 100 < estimate * QUOTE_RATIO_MIN_PCT || price.value() * 100 > estimate * QUOTE_RATIO_MAX_PCT);
        if (outOfRatio && !overrideOk) throw ApiError.conflict("quote_override_required");
    }

    @PostMapping("/v1/admin/bookings/{id}/send-quote")
    public ResponseEntity<byte[]> sendQuote(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        SendQuote q = BookingRoutes.strictBody(req, SendQuote.class);
        // Role and active flag from the staff row, not the token: a demoted or deactivated account's token lives on.
        Auth.Role role = Auth.liveStaffRole(db, st.id());
        if (q.overrideRatio() && role != Auth.Role.STAFF_ADMIN) throw ApiError.forbidden();
        if (q.note() != null && Text.charCount(q.note()) > BookingRoutes.MAX_NOTE) throw ApiError.badRequest("note_too_long");
        BookingRow b = BookingRow.load(db, id);
        if (b.statusEnum() != BookingStatus.CONSULTATION) throw ApiError.conflict("not_open_quote");
        boolean on = consult.enabled();
        // Pay-now: staff never put a first price on a quote service. A request priced before the switch went off keeps
        // its flow (new price or resend), so a customer already shown a payment card is not stranded.
        if (!on && b.finalPrice() == null && Sql.on(db, "SELECT EXISTS (SELECT 1 FROM services WHERE code = $1 AND pricing->>'type' = 'quote')", b.serviceCode())
                .query(Boolean.class).single()) throw ApiError.conflict("quote_not_bookable");
        // A request without answers was opened while consult-first was on: it keeps that flow after the switch goes off.
        boolean consultFirst = on || b.answers() == null;
        // Bounded before rounding so the arithmetic below cannot overflow.
        if (q.finalPrice() < 1 || q.finalPrice() > MAX_QUOTE_PRICE) throw ApiError.badRequest("invalid_amount");
        Won price = new Won(q.finalPrice()).round100();
        // Consult-first: the customer pays the whole price at once, so the amount due is the price (less a coupon later);
        // with deposit_mode percent only that share now and the 잔금 after the work.
        Integer percent = consultFirst ? consult.depositPercent() : null;
        Won deposit = !consultFirst ? CatalogRoutes.loadFormula(db).deposit(price) : percent == null ? price : Consult.depositFor(price, percent);
        checkQuotePrice(price, deposit, b.estimate(), q.overrideRatio());
        Consult.Slot slot = consult.requestSlot(b, q.visitDate(), q.startHour(), consultFirst);
        long hours = consult.requestHours();
        if (hours > Integer.MAX_VALUE) throw ApiError.internal("payment_request_hours out of range", null);
        ChatRoutes.MessageRow msg = tx.execute(s -> {
            // Slot lock first, then the row: the request holds its seat from now until paid or expired. Its own earlier send does not count.
            BookingCore.lockSlot(db, slot.date(), slot.hour(), id);
            // A new price voids the coupon put on the old one, and restarts the payment window (never past the visit start).
            Instant payDueAt = Sql.on(db, """
                    UPDATE bookings SET final_price = $2, deposit = $3, visit_date = $4, start_hour = $5, coupon_id = NULL, discount = 0,
                               pay_due_at = LEAST(now() + make_interval(hours => $6), ($4::date + make_interval(hours => $5::int)) AT TIME ZONE 'Asia/Seoul'),
                               deposit_percent = $7, updated_at = now()
                             WHERE id = $1 AND status = 0 RETURNING pay_due_at""",
                    id, price.value(), deposit.value(), slot.date(), (short) slot.hour(), (int) hours, percent == null ? null : percent.shortValue())
                    .query((rs, n) -> BookingRow.ts(rs, 1)).optional().orElse(null);
            // Paid or cancelled since the read above: no quote changes and no card.
            if (payDueAt == null) throw ApiError.conflict("not_open_quote");
            Sql.on(db, "UPDATE coupons SET used_booking_id = NULL WHERE used_booking_id = $1", id).update();
            Sql.on(db, "UPDATE quotes SET state = 'waiting', updated_at = now() WHERE booking_id = $1 AND state = 'selected'", id).update();
            if (q.quoteId() != null) {
                int r = Sql.on(db, "UPDATE quotes SET state = 'selected', updated_at = now() WHERE id = $1 AND booking_id = $2 AND state = 'waiting'",
                        q.quoteId(), id).update();
                if (r == 0) throw ApiError.conflict("quote_unavailable");
            }
            UUID thread = ChatRoutes.bookingThread(db, "customer", b.userId(), id, b.serviceCode());
            // Card rows come from the booking row, never from the request: what the customer sees is what is booked.
            return ChatRoutes.insertMessage(db, thread, "staff", st.id(), "quote", Json.obj(
                    "booking_id", id.toString(), "final_price", price.value(), "deposit", deposit.value(), "balance", price.value() - deposit.value(),
                    "note", q.note(), "service_code", b.serviceCode(), "visit_date", slot.date().toString(), "start_hour", (long) slot.hour(),
                    "estimate", b.estimate(), "answers", b.answers(), "pay_due_at", payDueAt.toString(), "full", deposit.equals(price)));
        });
        chat.broadcastMessage(msg);
        Ops.audit(db, "staff", st.id(), "quote.send", id.toString(), Json.obj("final_price", price.value(),
                "quote_id", q.quoteId() == null ? null : q.quoteId().toString(), "override", q.overrideRatio(), "visit_date", slot.date().toString(),
                "start_hour", (long) slot.hour()));
        return Http.json(200, msg.json());
    }

    /** Re-sends the booking's last quote card byte for byte: the desk cannot change the amount through this action. */
    @PostMapping("/v1/admin/bookings/{id}/resend-quote")
    public ResponseEntity<byte[]> resendQuote(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        BookingRow b = BookingRow.load(db, id);
        if (b.statusEnum() != BookingStatus.CONSULTATION) throw ApiError.conflict("not_open_quote");
        // The same card keeps its deadline: once past, a new price must be sent.
        if (b.payDueAt() != null && !b.payDueAt().isAfter(Instant.now())) throw ApiError.conflict("payment_request_expired");
        Object[] out = tx.execute(s -> {
            UUID thread = ChatRoutes.bookingThread(db, "customer", b.userId(), id, b.serviceCode());
            Object last = Sql.on(db, "SELECT body FROM chat_messages WHERE thread_id = $1 AND kind = 'quote' ORDER BY created_at DESC, id DESC LIMIT 1", thread)
                    .query((rs, n) -> BookingRow.json(rs, 1)).optional().orElseThrow(() -> ApiError.conflict("no_quote_sent"));
            return new Object[] {ChatRoutes.insertMessage(db, thread, "staff", st.id(), "quote", last), last};
        });
        ChatRoutes.MessageRow msg = (ChatRoutes.MessageRow) out[0];
        chat.broadcastMessage(msg);
        Ops.audit(db, "staff", st.id(), "quote.resend", id.toString(), Json.obj("message_id", msg.id().toString(), "final_price", Json.at(out[1], "final_price")));
        return Http.json(200, msg.json());
    }
}
