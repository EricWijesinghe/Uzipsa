package malkkeum.api.routes;

import malkkeum.api.uploads.Uploads;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.BookingCore.BookingBody;
import malkkeum.api.routes.BookingCore.Prepared;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Replayable;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import malkkeum.domain.Text;
import malkkeum.domain.booking.Booking;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.cancelpolicy.CancelPolicy;
import malkkeum.domain.pricing.Pricing;
import malkkeum.domain.schedule.Schedule;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Customer booking routes without payment: create (a consultation in the consult-first flow), list, detail, price
 * preview, cancel and its preview, household, notes, the payment request's coupon, reschedule and review. rust:
 * routes/bookings.rs (routes), booking_core.rs::price_preview, consult.rs::apply_coupon. Deposit and balance are the
 * money slice's.
 */
@RestController
public class BookingRoutes {
    static final List<String> CANCEL_REASONS = List.of("schedule", "provider", "price", "other");
    static final int MAX_NOTE = 300;
    /** The customer's 방문 요청사항 (one text in the app, design c13b). */
    static final int MAX_VISIT_NOTE = 500;
    static final int MAX_REVIEW_CHARS = 1000;
    static final int MAX_REVIEW_PHOTOS = 5;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Notify notify;
    private final ChatRoutes chat;
    private final Consult consult;
    private final Bookings bookings;

    public BookingRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Notify notify, Consult consult, Bookings bookings, ChatRoutes chat) {
        this.chat = chat;
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.notify = notify;
        this.consult = consult;
        this.bookings = bookings;
    }

    static UUID path(String text) { return AuthRoutes.pathUuid(text); }

    /** {@code Option<Uuid>} of a buffered body: absent or null is None, else a string uuid parses (anything else is 422). */
    static UUID optUuid(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (!n.isString()) throw Body.invalid();
        return Auth.parseUuid(n.asString()).orElseThrow(Body::invalid);
    }

    static Long optI64(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (!n.isIntegralNumber() || !n.canConvertToLong()) throw Body.invalid();
        return n.asLong();
    }

    static <T> T strictBody(HttpServletRequest req, Class<T> type) {
        Body.Parsed p = Body.struct(req, type);
        T v = Body.bind(p.node(), type);
        p.end();
        return v;
    }

    /** {@code Json<Value>}: any JSON value under a JSON content type. */
    static Object anyJson(HttpServletRequest req) {
        String ct = req.getHeader("content-type");
        String mime = ct == null ? "" : ct.split(";", 2)[0].strip().toLowerCase(java.util.Locale.ROOT);
        if (!(mime.equals("application/json") || (mime.startsWith("application/") && mime.endsWith("+json")))) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        }
        byte[] raw = Body.bytes(req, Body.JSON_BODY_LIMIT);
        try {
            return SerdeJson.parse(new String(raw, java.nio.charset.StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST);
        }
    }

    private ResponseEntity<byte[]> row(UUID id) { return Http.json(200, BookingRow.load(db, id).json()); }

    @PostMapping("/v1/bookings")
    @Replayable(nest = "/v1")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        Body.Parsed p = Body.struct(req, BookingBody.class, "payment_method_id", "expected_total");
        BookingBody body = Body.bind(p.node(), BookingBody.class);
        UUID method = optUuid(p.node().get("payment_method_id"));
        Long expected = optI64(p.node().get("expected_total"));
        p.end();
        UUID id = consult.createCore(a.id(), body, method, expected);
        return row(id);
    }

    /** Newest visit date first; keyset cursor over (visit_date, start_hour, id). */
    @GetMapping("/v1/bookings")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        Query q = Query.parse(req.getQueryString());
        long limit = Paging.pageLimit(q);
        String[] c = Paging.decodeCursor(q.opt("cursor").orElse(null), 3);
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
        List<BookingRow> rows = Sql.on(db, "SELECT " + BookingRow.BOOKING_COLS + " FROM bookings b WHERE b.user_id = $1 AND " + BookingRow.NOT_IMPORTED + """
                           AND ($2::date IS NULL OR b.visit_date < $2 OR (b.visit_date = $2 AND (b.start_hour > $3 OR (b.start_hour = $3 AND b.id > $4))))
                         ORDER BY b.visit_date DESC, b.start_hour, b.id LIMIT $5""", a.id(), date, hour, id, limit).query(BookingRow::map).list();
        return Paging.paged(rows, limit, BookingRow::json, r -> Paging.encodeCursor(r.visitDate().toString(), Short.toString(r.startHour()), r.id().toString()));
    }

    /** Same rules as pay-now, read-only: nothing is held, stored or charged. rust: booking_core.rs::price_preview. */
    @PostMapping("/v1/bookings/price")
    public ResponseEntity<byte[]> pricePreview(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        BookingBody body = BookingCore.body(req);
        Prepared prep = BookingCore.prepare(db, a.id(), body);
        if (prep.service().isQuote()) throw ApiError.badRequest("quote_not_payable");
        Pricing.PriceBreakdown price = tx.execute(s -> {
            Pricing.PriceBreakdown p = BookingCore.priceFor(db, a.id(), prep, body, false);
            s.setRollbackOnly();
            return p;
        });
        Pricing.PriceBreakdown base = Pricing.priceBookingWith(prep.service(), body.unit(), body.counts(), null, 0, Instant.now());
        return Http.json(200, Json.obj("list_price", price.listPrice().value(), "peak_surcharge", price.listPrice().value() - base.listPrice().value(),
                "multi_discount", price.multiDiscount().value(), "discount", price.discount().value(),
                "welcome", body.couponId() == null && price.discount().value() > 0, "total", price.total().value()));
    }

    @GetMapping("/v1/bookings/{id}")
    public ResponseEntity<byte[]> detail(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        Map<String, Object> view = BookingRow.owned(db, a.id(), id).json();
        view.put("emergency", Safety.emergencyContacts(db));
        return Http.json(200, view);
    }

    /** What cancelling or rescheduling would cost right now. */
    @GetMapping("/v1/bookings/{id}/cancel-preview")
    public ResponseEntity<byte[]> cancelPreview(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        BookingRow b = BookingRow.owned(db, a.id(), id);
        BookingStatus status = b.statusEnum();
        CancelPolicy policy = PolicyRoutes.loadCancelPolicy(db).policy();
        long days = Bookings.daysBefore(b);
        boolean open = !status.isTerminal();
        var quote = Booking.cancelQuote(policy, status, days, b.paidAmount());
        boolean selfReschedule = !consult.enabled();
        Object percent = quote.isPresent() && quote.get().outcome() instanceof CancelPolicy.Outcome.Fee f ? (Object) (long) f.percent() : null;
        return Http.json(200, Json.obj("can_cancel", open && quote.isPresent(), "days_before", days, "percent", percent, "paid", b.paidAmount(),
                "fee", quote.map(CancelPolicy.Quote::fee).orElse(0L), "refund", quote.map(CancelPolicy.Quote::refund).orElse(0L),
                "reschedule_allowed", selfReschedule && open && (status == BookingStatus.CONSULTATION || policy.rescheduleAllowed(days))));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record CancelBody(Long acceptedFee, String reason) {}

    @PostMapping("/v1/bookings/{id}/cancel")
    @Replayable(nest = "/v1")
    public ResponseEntity<byte[]> cancel(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        // Option<Json<CancelBody>>: no content type means no body.
        CancelBody c = req.getHeader("content-type") == null ? new CancelBody(null, null) : strictBody(req, CancelBody.class);
        if (c.reason() != null && !CANCEL_REASONS.contains(c.reason())) throw ApiError.badRequest("invalid cancel reason");
        bookings.cancelOwned(a.id(), id, c.acceptedFee(), c.reason());
        return row(id);
    }

    /** Household is editable until the pro has finished the job, like visit notes. */
    @PutMapping("/v1/bookings/{id}/household")
    public ResponseEntity<byte[]> updateHousehold(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        Object h = anyJson(req);
        BookingRow b = BookingRow.owned(db, a.id(), id);
        Object household = BookingCore.checkedHousehold(h);
        int r = Sql.on(db, "UPDATE bookings SET household = $2, updated_at = now() WHERE id = $1 AND status BETWEEN 0 AND 2", id, Sql.jsonb(household)).update();
        if (r == 0) throw ApiError.conflict("booking_closed");
        if (b.proId() != null) notify.send(Recipient.pro(b.proId()), "job.updated", Json.obj("booking_id", id.toString()));
        return row(id);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record CouponChoice(UUID couponId) {}

    @PostMapping("/v1/bookings/{id}/coupon")
    public ResponseEntity<byte[]> applyCoupon(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        CouponChoice c = strictBody(req, CouponChoice.class);
        return Http.json(200, consult.applyCoupon(a.id(), id, c.couponId()).json());
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Notes(String entry, String parking, String other) {}

    @PutMapping("/v1/bookings/{id}/notes")
    public ResponseEntity<byte[]> updateNotes(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        Notes n = strictBody(req, Notes.class);
        BookingRow b = BookingRow.owned(db, a.id(), id);
        for (String v : new String[] {n.entry(), n.parking(), n.other()}) {
            if (v != null && Text.charCount(v) > MAX_VISIT_NOTE) throw ApiError.badRequest("note_too_long");
        }
        // The door code is stored encrypted and never in visit_notes; a blank entry clears it.
        Map<String, Object> notes = new TreeMap<>(Json.obj("entry", n.entry(), "parking", n.parking(), "other", n.other()));
        String code = Safety.takeEntry(notes);
        String enc = code == null ? null : Crypto.encrypt(cfg.dataKey(), Crypto.Aad.ACCESS_CODE, code);
        int r = Sql.on(db, "UPDATE bookings SET visit_notes = $2, access_code_enc = $3, updated_at = now() WHERE id = $1 AND status BETWEEN 0 AND 2",
                id, Sql.jsonb(notes), enc).update();
        if (r == 0) throw ApiError.conflict("booking_closed");
        if (b.proId() != null) notify.send(Recipient.pro(b.proId()), "job.updated", Json.obj("booking_id", id.toString()));
        return row(id);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Reschedule(@Req LocalDate visitDate, @Req int startHour) {
        Reschedule { Text.u8("start_hour", startHour); }
    }

    /** Free outside the policy window; closed in the consult-first flow (staff set the slot in the payment request). */
    @PostMapping("/v1/bookings/{id}/reschedule")
    public ResponseEntity<byte[]> reschedule(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        Reschedule r = strictBody(req, Reschedule.class);
        BookingRow b = BookingRow.owned(db, a.id(), id);
        BookingStatus status = b.statusEnum();
        CancelPolicy policy = PolicyRoutes.loadCancelPolicy(db).policy();
        boolean selfServe = status == BookingStatus.CONSULTATION || policy.rescheduleAllowed(Bookings.daysBefore(b));
        if (consult.enabled() || status.isTerminal() || !selfServe) throw ApiError.conflict("reschedule_closed");
        Schedule.checkDate(RustTime.todayKst(), r.visitDate());
        Schedule.checkSlot(b.answers() != null, r.startHour());
        tx.executeWithoutResult(s -> {
            // The booking's own current slot does not count against the new one.
            Util.SlotCount c = Util.lockAndCountSlot(db, r.visitDate(), r.startHour(), id);
            Schedule.checkCapacity(c.used(), c.capacity());
            LocalDate visit = r.visitDate();
            short hour = (short) r.startHour();
            Object pending = null;
            if (b.proId() != null) {
                if (ProSchedule.slotClash(db, id, b.proId(), r.visitDate(), (short) r.startHour())) throw ApiError.conflict("schedule_overlap");
                visit = b.visitDate();
                hour = b.startHour();
                pending = Json.obj("from_date", b.visitDate().toString(), "from_hour", (long) b.startHour(), "to_date", r.visitDate().toString(),
                        "to_hour", (long) r.startHour(), "requested_at", Instant.now().toString());
            }
            int moved = Sql.on(db, "UPDATE bookings SET visit_date = $2, start_hour = $3, reschedule = $4, updated_at = now() WHERE id = $1 AND status = $5",
                    id, visit, hour, Sql.jsonb(pending), b.status()).update();
            if (moved == 0) throw ApiError.conflict("booking_changed");
        });
        if (b.proId() != null) {
            notify.notify(Recipient.pro(b.proId()), "job.reschedule_requested", "일정 변경 요청", b.number(), Json.obj("booking_id", id.toString()));
        }
        // A pending request has not moved the visit: the chat says so only once the pro confirms.
        if (b.threadId() != null && b.proId() == null) {
            Util.bestEffort("chat", () -> chat.postSystem(b.threadId(), "rescheduled",
                    Json.obj("visit_date", r.visitDate().toString(), "start_hour", (long) r.startHour())));
        }
        return row(id);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ReviewInput(@Req short rating, @Req String body, @Body.Default @JsonDeserialize(using = Serde.DefaultList.class) List<String> photos) {
        ReviewInput { photos = photos == null ? List.of() : photos; }
    }

    @PostMapping("/v1/bookings/{id}/review")
    @Replayable(nest = "/v1")
    public ResponseEntity<byte[]> review(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        ReviewInput r = strictBody(req, ReviewInput.class);
        BookingRow b = BookingRow.owned(db, a.id(), id);
        if (b.statusEnum() != BookingStatus.COMPLETED) throw ApiError.conflict("not_completed");
        boolean blocked = Sql.on(db, "SELECT review_blocked FROM users WHERE id = $1", a.id()).query(Boolean.class).single();
        if (blocked) throw ApiError.conflict("review_blocked");
        if (r.rating() < 1 || r.rating() > 5 || Text.charCount(r.body()) > MAX_REVIEW_CHARS) throw ApiError.badRequest("invalid_review");
        List<String> photos = checkPhotos(a.id(), r.photos());
        int inserted = Sql.on(db, """
                INSERT INTO reviews (booking_id, user_id, pro_id, rating, body, photos) VALUES ($1,$2,$3,$4,$5,$6) ON CONFLICT (booking_id) DO NOTHING""",
                id, a.id(), b.proId(), r.rating(), malkkeum.api.core.RustStr.trim(r.body()), Sql.jsonb(photos)).update();
        if (inserted == 0) throw ApiError.conflict("already_reviewed");
        // x07a 후기를 남기면: the console's review coupon kinds (each once per customer).
        CouponKindRoutes.give(db, a.id(), "review");
        return Http.json(200, Json.obj("ok", true));
    }

    /** The review's photos as stored upload names: ours, at most five, uploaded by the customer. rust: growth.rs::check_photos. */
    List<String> checkPhotos(UUID owner, List<String> photos) {
        List<String> paths = Util.ownUploads(cfg.publicBaseUrl(), photos);
        if (paths == null || paths.size() > MAX_REVIEW_PHOTOS) throw ApiError.badRequest("invalid_photos");
        if (!Uploads.owned(db, owner, paths)) throw ApiError.badRequest("invalid_photos");
        return paths;
    }
}
