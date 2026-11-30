package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.SubscriptionEngine;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Replayable;
import malkkeum.domain.Req;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.pricing.Pricing;
import malkkeum.domain.schedule.Schedule;
import malkkeum.domain.subscription.Subscription;
import malkkeum.domain.subscription.Subscription.Cadence;
import org.springframework.beans.factory.ObjectProvider;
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
 * Regular cleaning subscriptions. Customer: create, manage, skip or move one visit. Partner: the recurring customers
 * they serve (district only). Owner: list, edit or pause, the discount policy and recurring metrics. Visit charging and
 * planning run in {@link SubscriptionEngine}. rust: routes/subscriptions.rs (public_policy is in PolicyRoutes).
 */
@RestController
public class SubscriptionRoutes {
    static final String SUB_COLS = """
            s.id, s.user_id, s.service_code, s.unit_index, s.address_id, s.payment_method_id, s.preferred_pro_id,
                s.cadence_weeks, s.weekday, s.start_hour, s.anchor_date, s.status, s.paused_reason, s.discount_percent,
                s.consecutive_failures, s.created_at, s.cancelled_at, s.unit_counts""";
    static final int LIST_LIMIT = 50;
    static final int ADMIN_LIST_LIMIT = 200;
    static final long METRICS_DEFAULT_DAYS = 29;
    private static final int U8_MAX = 255;

    /**
     * Cancels one of the customer's bookings with the per-visit cancel-fee policy (the `accepted_fee` check included).
     * rust: routes/bookings.rs::cancel_owned, which the bookings slice ports and registers as this bean.
     */
    public interface BookingCanceller {
        void cancelOwned(UUID user, UUID booking, Long acceptedFee, String reason);
    }

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final SubscriptionEngine engine;
    private final ObjectProvider<BookingCanceller> canceller;

    public SubscriptionRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, SubscriptionEngine engine, ObjectProvider<BookingCanceller> canceller) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
        this.engine = engine;
        this.canceller = canceller;
    }

    record SubView(UUID id, UUID userId, String serviceCode, Short unitIndex, UUID addressId, UUID paymentMethodId, UUID preferredProId, short cadenceWeeks,
            short weekday, short startHour, LocalDate anchorDate, String status, String pausedReason, short discountPercent, int consecutiveFailures,
            Instant createdAt, Instant cancelledAt, Short[] unitCounts) {
        Map<String, Object> json() {
            Map<String, Object> m = new HashMap<>();
            m.put("id", id.toString());
            m.put("user_id", userId.toString());
            m.put("service_code", serviceCode);
            m.put("unit_index", unitIndex == null ? null : (long) unitIndex);
            m.put("address_id", addressId.toString());
            m.put("payment_method_id", paymentMethodId.toString());
            m.put("preferred_pro_id", preferredProId == null ? null : preferredProId.toString());
            m.put("cadence_weeks", (long) cadenceWeeks);
            m.put("weekday", (long) weekday);
            m.put("start_hour", (long) startHour);
            m.put("anchor_date", anchorDate.toString());
            m.put("status", status);
            m.put("paused_reason", pausedReason);
            m.put("discount_percent", (long) discountPercent);
            m.put("consecutive_failures", (long) consecutiveFailures);
            m.put("created_at", createdAt.toString());
            m.put("cancelled_at", cancelledAt == null ? null : cancelledAt.toString());
            m.put("unit_counts", unitCounts == null ? null : java.util.Arrays.stream(unitCounts).map(c -> (Object) (long) c).toList());
            return m;
        }
    }

    static Short[] shorts(Array a) throws SQLException {
        if (a == null) return null;
        Object[] raw = (Object[]) a.getArray();
        Short[] out = new Short[raw.length];
        for (int i = 0; i < raw.length; i++) out[i] = ((Number) raw[i]).shortValue();
        return out;
    }

    static Instant instant(ResultSet rs, int i) throws SQLException {
        OffsetDateTime t = rs.getObject(i, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static SubView subView(ResultSet rs) throws SQLException {
        Object unit = rs.getObject(4);
        return new SubView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), unit == null ? null : ((Number) unit).shortValue(),
                rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class), rs.getShort(8), rs.getShort(9), rs.getShort(10),
                rs.getObject(11, LocalDate.class), rs.getString(12), rs.getString(13), rs.getShort(14), rs.getInt(15), instant(rs, 16), instant(rs, 17),
                shorts(rs.getArray(18)));
    }

    static Subscription.Policy loadPolicy(JdbcClient db) {
        return PolicyRoutes.load(db, PolicyRoutes.SUBSCRIPTION_POLICY_KEY, Subscription.Policy.class, Subscription.Policy.DEFAULT).policy();
    }

    static SubView fetch(JdbcClient db, UUID id) {
        return Sql.on(db, "SELECT " + SUB_COLS + " FROM subscriptions s WHERE s.id = $1", id).query((rs, n) -> subView(rs)).optional()
                .orElseThrow(ApiError::notFound);
    }

    /** The customer's own subscription; anyone else gets 404. */
    static SubView ownedSub(JdbcClient db, UUID user, UUID id) {
        SubView sub = fetch(db, id);
        if (!sub.userId().equals(user)) throw ApiError.notFound();
        return sub;
    }

    /** Subscription plus its visits from one week ago on. */
    static Map<String, Object> view(JdbcClient db, UUID id) {
        SubView sub = fetch(db, id);
        List<Object> visits = Sql.on(db, "SELECT id, visit_date, start_hour, state, booking_id, charge_attempts FROM subscription_visits\n"
                + "         WHERE subscription_id = $1 AND visit_date >= " + Util.KST_TODAY + " - 7 ORDER BY visit_date LIMIT 40", id).query((rs, n) -> {
                    Map<String, Object> v = new HashMap<>();
                    v.put("id", rs.getObject(1, UUID.class).toString());
                    v.put("visit_date", rs.getObject(2, LocalDate.class).toString());
                    v.put("start_hour", (long) rs.getShort(3));
                    v.put("state", rs.getString(4));
                    UUID b = rs.getObject(5, UUID.class);
                    v.put("booking_id", b == null ? null : b.toString());
                    v.put("charge_attempts", (long) rs.getInt(6));
                    return (Object) v;
                }).list();
        Map<String, Object> out = new HashMap<>();
        out.put("subscription", sub.json());
        out.put("visits", visits);
        return out;
    }

    /** A visit is charged the day before it (KST), so anything up to tomorrow is out of the customer's reach. */
    static boolean chargeDue(LocalDate date) { return !date.isAfter(RustTime.todayKst().plusDays(1)); }

    static void checkCard(JdbcClient db, UUID user, UUID method) {
        boolean owned = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM payment_methods WHERE id = $1 AND user_id = $2 AND deleted_at IS NULL)", method, user)
                .query(Boolean.class).single();
        if (!owned) throw ApiError.badRequest("payment_method_required");
    }

    private static UUID path(String text) { return AuthRoutes.pathUuid(text); }

    @GetMapping("/v1/subscriptions")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        List<Object> rows = Sql.on(db, "SELECT " + SUB_COLS + " FROM subscriptions s WHERE s.user_id = $1 ORDER BY s.created_at DESC LIMIT " + LIST_LIMIT, a.id())
                .query((rs, n) -> (Object) subView(rs).json()).list();
        return Http.json(200, rows);
    }

    @GetMapping("/v1/subscriptions/{id}")
    public ResponseEntity<byte[]> detail(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        ownedSub(db, a.id(), id);
        return Http.json(200, view(db, id));
    }

    /** {@code weekday} and {@code start_hour} are u8 in Rust: anything outside 0..=255 is a 422. */
    @JsonNaming(SnakeCaseStrategy.class)
    record CreateSub(@Req String serviceCode, Long unitIndex, @Req UUID addressId, @Req UUID paymentMethodId, @Req long cadenceWeeks, @Req long weekday,
            @Req long startHour, UUID preferredProId) {}

    static int u8(long v) {
        if (v < 0 || v > U8_MAX) throw Body.invalid();
        return (int) v;
    }

    /** usize: a negative index is a 422; a huge one is refused by the catalogue. */
    static Integer usize(Long v) {
        if (v == null) return null;
        if (v < 0) throw Body.invalid();
        return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : v.intValue();
    }

    /** Validates the request like a booking would (address, unit, slot, card), then plans the first visits. */
    @PostMapping("/v1/subscriptions")
    @Replayable(nest = "/v1")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        Body.Parsed p = Body.struct(req, CreateSub.class);
        CreateSub r = Body.bind(p.node(), CreateSub.class);
        int weekdayIndex = u8(r.weekday());
        int startHour = u8(r.startHour());
        Integer unitIndex = usize(r.unitIndex());
        p.end();
        return Http.json(200, create(a.id(), r, weekdayIndex, startHour, unitIndex));
    }

    Map<String, Object> create(UUID user, CreateSub r, int weekdayIndex, int startHour, Integer unitIndex) {
        Cadence cadence = Cadence.fromWeeks(r.cadenceWeeks());
        java.time.DayOfWeek weekday = Subscription.weekdayFromIndex(weekdayIndex);
        LocalDate first = Subscription.firstVisit(RustTime.todayKst().plusDays(1), weekday);
        BookingCore.BookingBody body = new BookingCore.BookingBody(r.serviceCode(), unitIndex == null ? null : (long) unitIndex, List.of(), r.addressId(), first, startHour, null, null, null, null);
        BookingCore.Prepared prep = BookingCore.prepare(db, user, body);
        // Quote services are priced by hand, and counts services are not offered as subscriptions.
        if (prep.service().isQuote() || prep.service().pricing() instanceof Catalog.Pricing.Counts) throw ApiError.badRequest("subscription_not_supported");
        long peak = BookingCore.fixedPeakBps(db, body.visitDate(), body.startHour());
        Pricing.priceBooking(prep.service(), unitIndex, null, peak, Instant.now());
        checkCard(db, user, r.paymentMethodId());
        if (r.preferredProId() != null) {
            boolean exists = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM pros WHERE id = $1 AND kind = 'partner')", r.preferredProId()).query(Boolean.class).single();
            if (!exists) throw ApiError.badRequest("pro_not_found");
        }
        Subscription.Policy policy = loadPolicy(db);
        UUID id = malkkeum.api.core.RequestId.uuidV7();
        Sql.on(db, """
                INSERT INTO subscriptions (id, user_id, service_code, unit_index, address_id, payment_method_id, preferred_pro_id,
                           cadence_weeks, weekday, start_hour, anchor_date, discount_percent)
                         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12)""",
                id, user, r.serviceCode(), unitIndex == null ? null : unitIndex.shortValue(), r.addressId(), r.paymentMethodId(), r.preferredProId(),
                (short) cadence.weeks(), (short) weekdayIndex, (short) startHour, first, (short) policy.discountPercent()).update();
        engine.planSubscription(id);
        Ops.audit(db, "customer", user, "subscription.create", id.toString(), Json.obj("cadence_weeks", cadence.weeks()));
        return view(db, id);
    }

    /** Moves a subscription from {@code from} to {@code to}; anything else is a conflict. */
    static void transition(JdbcClient db, UUID id, String from, String to, String reason) {
        int n = Sql.on(db, """
                UPDATE subscriptions SET status = $3, paused_reason = $4,
                           consecutive_failures = CASE WHEN $3::text = 'active' THEN 0 ELSE consecutive_failures END, updated_at = now()
                         WHERE id = $1 AND status = $2""", id, from, to, reason).update();
        if (n == 0) throw ApiError.conflict("invalid_subscription_state");
    }

    @PostMapping("/v1/subscriptions/{id}/pause")
    public ResponseEntity<byte[]> pause(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        ownedSub(db, a.id(), id);
        transition(db, id, "active", "paused", "customer");
        Ops.audit(db, "customer", a.id(), "subscription.pause", id.toString(), Map.of());
        return Http.json(200, view(db, id));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ResumeBody(UUID paymentMethodId) {}

    @PostMapping("/v1/subscriptions/{id}/resume")
    public ResponseEntity<byte[]> resume(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        ResumeBody body = Body.optional(req, ResumeBody.class);
        ownedSub(db, a.id(), id);
        UUID method = body == null ? null : body.paymentMethodId();
        if (method != null) checkCard(db, a.id(), method);
        int n = Sql.on(db, """
                UPDATE subscriptions SET status = 'active', paused_reason = NULL, consecutive_failures = 0,
                           payment_method_id = COALESCE($2, payment_method_id), updated_at = now()
                         WHERE id = $1 AND status = 'paused'""", id, method).update();
        if (n == 0) throw ApiError.conflict("invalid_subscription_state");
        Ops.audit(db, "customer", a.id(), "subscription.resume", id.toString(), Map.of());
        return Http.json(200, view(db, id));
    }

    /** Ends the subscription: planned visits are cancelled; booked upcoming ones come back as {@code booked_visits}. */
    @PostMapping("/v1/subscriptions/{id}/cancel")
    public ResponseEntity<byte[]> cancel(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        SubView sub = ownedSub(db, a.id(), id);
        if (sub.status().equals("cancelled")) throw ApiError.conflict("invalid_subscription_state");
        tx.executeWithoutResult(s -> {
            Sql.on(db, "UPDATE subscriptions SET status = 'cancelled', paused_reason = NULL, cancelled_at = now(), updated_at = now() WHERE id = $1", id).update();
            Sql.on(db, "UPDATE subscription_visits SET state = 'cancelled', updated_at = now() WHERE subscription_id = $1 AND state = 'planned'", id).update();
        });
        List<Object> booked = Sql.on(db, "SELECT v.booking_id FROM subscription_visits v JOIN bookings b ON b.id = v.booking_id\n"
                + "         WHERE v.subscription_id = $1 AND v.state = 'booked' AND b.status >= 0 AND v.visit_date >= " + Util.KST_TODAY
                + " ORDER BY v.visit_date", id).query((rs, n) -> rs.getObject(1, UUID.class)).list().stream()
                .filter(java.util.Objects::nonNull).map(u -> (Object) u.toString()).toList();
        Ops.audit(db, "customer", a.id(), "subscription.cancel", id.toString(), Map.of());
        Map<String, Object> out = view(db, id);
        out.put("booked_visits", booked);
        return Http.json(200, out);
    }

    record VisitRow(String state, LocalDate visitDate, UUID bookingId) {}

    static VisitRow visitOf(JdbcClient db, UUID sub, UUID visit) {
        return Sql.on(db, "SELECT state, visit_date, booking_id FROM subscription_visits WHERE id = $1 AND subscription_id = $2", visit, sub)
                .query((rs, n) -> new VisitRow(rs.getString(1), rs.getObject(2, LocalDate.class), rs.getObject(3, UUID.class))).optional()
                .orElseThrow(ApiError::notFound);
    }

    static void setVisitState(JdbcClient db, UUID visit, String from, String to) {
        int n = Sql.on(db, "UPDATE subscription_visits SET state = $3, updated_at = now() WHERE id = $1 AND state = $2", visit, from, to).update();
        if (n == 0) throw ApiError.conflict("invalid_visit_state");
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record SkipBody(Long acceptedFee) {}

    /** Skips one visit: a planned one is dropped; a booked one is cancelled with the per-visit cancel-fee policy. */
    @PostMapping("/v1/subscriptions/{id}/visits/{visit}/skip")
    public ResponseEntity<byte[]> skip(HttpServletRequest req, @PathVariable("id") String idText, @PathVariable("visit") String visitText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        UUID visit = path(visitText);
        SkipBody body = Body.optional(req, SkipBody.class);
        ownedSub(db, a.id(), id);
        VisitRow v = visitOf(db, id, visit);
        switch (v.state()) {
            case "planned" -> {
                if (chargeDue(v.visitDate())) throw ApiError.conflict("visit_charge_due");
                setVisitState(db, visit, "planned", "skipped");
            }
            case "booked" -> {
                if (v.bookingId() == null) throw ApiError.internal("booked visit without booking", null);
                BookingCanceller c = canceller.getIfAvailable();
                if (c == null) throw ApiError.internal("booking cancel is not available in this build", null);
                c.cancelOwned(a.id(), v.bookingId(), body == null ? null : body.acceptedFee(), null);
                setVisitState(db, visit, "booked", "skipped");
            }
            default -> throw ApiError.conflict("visit_not_skippable");
        }
        return Http.json(200, view(db, id));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record VisitMove(@Req LocalDate visitDate, @Req long startHour) {}

    /** Moves one planned visit; a booked visit moves through the booking reschedule route. */
    @PostMapping("/v1/subscriptions/{id}/visits/{visit}/reschedule")
    public ResponseEntity<byte[]> rescheduleVisit(HttpServletRequest req, @PathVariable("id") String idText, @PathVariable("visit") String visitText) {
        Auth.Caller a = guard.customer(req);
        UUID id = path(idText);
        UUID visit = path(visitText);
        Body.Parsed p = Body.struct(req, VisitMove.class);
        VisitMove m = Body.bind(p.node(), VisitMove.class);
        int hour = u8(m.startHour());
        p.end();
        ownedSub(db, a.id(), id);
        VisitRow v = visitOf(db, id, visit);
        switch (v.state()) {
            case "planned" -> { }
            case "booked" -> throw ApiError.conflict("use_booking_reschedule");
            default -> throw ApiError.conflict("visit_not_reschedulable");
        }
        if (chargeDue(v.visitDate()) || chargeDue(m.visitDate())) throw ApiError.conflict("visit_charge_due");
        Schedule.checkDate(RustTime.todayKst(), m.visitDate());
        Schedule.checkSlot(false, hour);
        tx.executeWithoutResult(s -> {
            Util.SlotCount uc = Util.lockAndCountSlot(db, m.visitDate(), hour, visit);
            Schedule.checkCapacity(uc.used(), uc.capacity());
            int moved = Sql.on(db, """
                    UPDATE subscription_visits SET visit_date = $3, start_hour = $4, updated_at = now()
                             WHERE id = $1 AND state = 'planned'
                               AND NOT EXISTS (SELECT 1 FROM subscription_visits x WHERE x.subscription_id = $2 AND x.visit_date = $3 AND x.id <> $1)""",
                    visit, id, m.visitDate(), (short) hour).update();
            if (moved == 0) throw ApiError.conflict("visit_exists");
        });
        return Http.json(200, view(db, id));
    }

    /** Recurring customers this partner serves: preferred, or holding a subscription booking. District only. */
    @GetMapping("/v1/partner/subscriptions")
    public ResponseEntity<byte[]> partnerList(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        List<Object> rows = Sql.on(db, """
                SELECT s.id, s.service_code, s.cadence_weeks, s.weekday, s.start_hour, s.status, ad.district_code,
                           (SELECT min(v.visit_date) FROM subscription_visits v
                             WHERE v.subscription_id = s.id AND v.state IN ('planned', 'booked') AND v.visit_date >= %s) AS next_visit_date
                         FROM subscriptions s JOIN addresses ad ON ad.id = s.address_id
                         WHERE s.status <> 'cancelled'
                           AND (s.preferred_pro_id = $1 OR EXISTS (SELECT 1 FROM bookings b WHERE b.subscription_id = s.id AND b.pro_id = $1))
                         ORDER BY next_visit_date NULLS LAST, s.id LIMIT 200""".formatted(Util.KST_TODAY), a.id()).query((rs, n) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("id", rs.getObject(1, UUID.class).toString());
                    m.put("service_code", rs.getString(2));
                    m.put("cadence_weeks", (long) rs.getShort(3));
                    m.put("weekday", (long) rs.getShort(4));
                    m.put("start_hour", (long) rs.getShort(5));
                    m.put("status", rs.getString(6));
                    m.put("district_code", rs.getString(7));
                    LocalDate next = rs.getObject(8, LocalDate.class);
                    m.put("next_visit_date", next == null ? null : next.toString());
                    return (Object) m;
                }).list();
        return Http.json(200, rows);
    }

    @GetMapping("/v1/admin/subscriptions")
    public ResponseEntity<byte[]> adminList(HttpServletRequest req) {
        guard.admin(req);
        Optional<String> status = Query.parse(req.getQueryString()).opt("status");
        List<Object> rows = Sql.on(db, "SELECT " + SUB_COLS + " FROM subscriptions s WHERE ($1::text IS NULL OR s.status = $1) ORDER BY s.created_at DESC LIMIT "
                + ADMIN_LIST_LIMIT, status.orElse(null)).query((rs, n) -> (Object) subView(rs).json()).list();
        return Http.json(200, rows);
    }

    @GetMapping("/v1/admin/subscriptions/{id}")
    public ResponseEntity<byte[]> adminDetail(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.admin(req);
        return Http.json(200, view(db, path(idText)));
    }

    @PostMapping("/v1/admin/subscriptions/{id}/pause")
    public ResponseEntity<byte[]> adminPause(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = path(idText);
        transition(db, id, "active", "paused", "staff");
        Ops.audit(db, "staff", a.id(), "subscription.pause", id.toString(), Map.of());
        return Http.json(200, view(db, id));
    }

    @PostMapping("/v1/admin/subscriptions/{id}/resume")
    public ResponseEntity<byte[]> adminResume(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = path(idText);
        transition(db, id, "paused", "active", null);
        Ops.audit(db, "staff", a.id(), "subscription.resume", id.toString(), Map.of());
        return Http.json(200, view(db, id));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record EditSub(Long cadenceWeeks, Long weekday, Long startHour, UUID preferredProId) {}

    /** Edits on the customer's behalf; planned visits after tomorrow are re-planned on the new schedule. Audited with before and after. */
    @PutMapping("/v1/admin/subscriptions/{id}")
    public ResponseEntity<byte[]> adminEdit(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = path(idText);
        Body.Parsed p = Body.struct(req, EditSub.class);
        EditSub e = Body.bind(p.node(), EditSub.class);
        Integer weekdayIn = e.weekday() == null ? null : u8(e.weekday());
        Integer hourIn = e.startHour() == null ? null : u8(e.startHour());
        p.end();
        SubView before = fetch(db, id);
        if (before.status().equals("cancelled")) throw ApiError.conflict("invalid_subscription_state");
        Cadence cadence = Cadence.fromWeeks(e.cadenceWeeks() != null ? e.cadenceWeeks() : before.cadenceWeeks());
        // `before.weekday as u8` and `start_hour as u8` wrap like Rust's cast.
        int weekdayIndex = weekdayIn != null ? weekdayIn : before.weekday() & U8_MAX;
        java.time.DayOfWeek weekday = Subscription.weekdayFromIndex(weekdayIndex);
        int hour = hourIn != null ? hourIn : before.startHour() & U8_MAX;
        Schedule.checkSlot(false, hour);
        LocalDate anchor = weekdayIndex == before.weekday() ? before.anchorDate() : Subscription.firstVisit(RustTime.todayKst().plusDays(1), weekday);
        tx.executeWithoutResult(s -> {
            Sql.on(db, """
                    UPDATE subscriptions SET cadence_weeks = $2, weekday = $3, start_hour = $4, anchor_date = $5,
                               preferred_pro_id = COALESCE($6, preferred_pro_id), updated_at = now()
                             WHERE id = $1""", id, (short) cadence.weeks(), (short) weekdayIndex, (short) hour, anchor, e.preferredProId()).update();
            Sql.on(db, "DELETE FROM subscription_visits WHERE subscription_id = $1 AND state = 'planned' AND visit_date > " + Util.KST_TODAY + " + 1", id)
                    .update();
        });
        engine.planSubscription(id);
        SubView after = fetch(db, id);
        Map<String, Object> afterJson = new HashMap<>();
        afterJson.put("cadence_weeks", (long) after.cadenceWeeks());
        afterJson.put("weekday", (long) after.weekday());
        afterJson.put("start_hour", (long) after.startHour());
        afterJson.put("preferred_pro_id", after.preferredProId() == null ? null : after.preferredProId().toString());
        Ops.audit(db, "staff", a.id(), "subscription.edit", id.toString(), Json.obj("before",
                Json.obj("cadence_weeks", (long) before.cadenceWeeks(), "weekday", (long) before.weekday(), "start_hour", (long) before.startHour()), "after",
                afterJson));
        return Http.json(200, view(db, id));
    }

    @GetMapping("/v1/admin/subscriptions/policy")
    public ResponseEntity<byte[]> adminPolicy(HttpServletRequest req) {
        guard.admin(req);
        PolicyRoutes.Loaded<Subscription.Policy> p = PolicyRoutes.load(db, PolicyRoutes.SUBSCRIPTION_POLICY_KEY, Subscription.Policy.class,
                Subscription.Policy.DEFAULT);
        return Http.json(200, Json.obj("policy", Map.of("discount_percent", (long) p.policy().discountPercent()), "is_default", p.isDefault()));
    }

    /** {@code discount_percent} is a u8 with a serde default. */
    @JsonNaming(SnakeCaseStrategy.class)
    record PolicyBody(Long discountPercent) {}

    @PutMapping("/v1/admin/subscriptions/policy")
    public ResponseEntity<byte[]> adminSetPolicy(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Body.Parsed parsed = Body.struct(req, PolicyBody.class);
        // serde(default) covers a missing field only: an explicit null is not a u8.
        if (parsed.node().has("discount_percent") && parsed.node().get("discount_percent").isNull()) throw Body.invalid();
        PolicyBody b = Body.bind(parsed.node(), PolicyBody.class);
        int pct = b.discountPercent() == null ? 0 : u8(b.discountPercent());
        parsed.end();
        Subscription.Policy p = new Subscription.Policy(pct);
        p.validate();
        Map<String, Object> value = Map.of("discount_percent", (long) pct);
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = $2", PolicyRoutes.SUBSCRIPTION_POLICY_KEY,
                Sql.jsonb(value)).update();
        Ops.audit(db, "staff", a.id(), "subscription_policy.update", PolicyRoutes.SUBSCRIPTION_POLICY_KEY, value);
        return Http.json(200, Json.obj("policy", value, "is_default", false));
    }

    @GetMapping("/v1/admin/subscriptions/metrics")
    public ResponseEntity<byte[]> adminMetrics(HttpServletRequest req) {
        guard.admin(req);
        Query q = Query.parse(req.getQueryString());
        LocalDate from0 = q.opt("from").map(SubscriptionRoutes::queryDate).orElse(null);
        LocalDate to0 = q.opt("to").map(SubscriptionRoutes::queryDate).orElse(null);
        LocalDate to = to0 != null ? to0 : RustTime.todayKst();
        LocalDate from = from0 != null ? from0 : to.minusDays(METRICS_DEFAULT_DAYS);
        if (from.isAfter(to)) throw ApiError.badRequest("invalid_period");
        return Http.json(200, recurringMetrics(db, from, to));
    }

    /** A NaiveDate query value (chrono FromStr); anything else is a bare 400. */
    static LocalDate queryDate(String s) { return RustTime.parseNaiveDate(s).orElseThrow(Query::bad); }

    /**
     * Recurring revenue over [from, to] (KST dates). MRR and {@code active} are as of now; {@code recognized} is each
     * subscription's monthly amount prorated to its live days in the period. Also the finance summary's recurring block.
     */
    public static Map<String, Object> recurringMetrics(JdbcClient db, LocalDate from, LocalDate to) {
        record Row(String status, String serviceCode, Short unitIndex, Short[] unitCounts, short cadenceWeeks, short discountPercent, LocalDate started,
                LocalDate ended) {}
        List<Row> rows = Sql.on(db, """
                SELECT s.status, s.service_code, s.unit_index, s.unit_counts, s.cadence_weeks, s.discount_percent,
                           (s.created_at AT TIME ZONE 'Asia/Seoul')::date AS started,
                           (s.cancelled_at AT TIME ZONE 'Asia/Seoul')::date AS ended
                         FROM subscriptions s
                         WHERE s.status <> 'cancelled' OR (s.cancelled_at AT TIME ZONE 'Asia/Seoul')::date >= $1""", from).query((rs, n) -> {
                    Object unit = rs.getObject(3);
                    return new Row(rs.getString(1), rs.getString(2), unit == null ? null : ((Number) unit).shortValue(), shorts(rs.getArray(4)), rs.getShort(5),
                            rs.getShort(6), rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class));
                }).list();
        long periodDays = ChronoUnit.DAYS.between(from, to) + 1;
        long mrr = 0;
        long recognized = 0;
        long active = 0;
        long atStart = 0;
        long startedIn = 0;
        long cancelledIn = 0;
        for (Row r : rows) {
            Catalog.Service service = CatalogRoutes.loadService(db, r.serviceCode());
            List<Integer> counts = BookingCore.countsFromRow(r.unitCounts());
            long base = Pricing.priceBookingWith(service, r.unitIndex() == null ? null : r.unitIndex() & 0xFFFF, counts, null, 0, Instant.now()).total().value();
            int pct = r.discountPercent() >= 0 && r.discountPercent() <= U8_MAX ? r.discountPercent() : 0;
            long total = Subscription.visitPrice(base, pct).total();
            long monthly = Subscription.monthlyEquivalent(total, Cadence.fromWeeks(r.cadenceWeeks()));
            recognized += Subscription.prorate(monthly, Subscription.activeDays(r.started(), r.ended(), from, to), periodDays);
            if (r.status().equals("active")) {
                active++;
                mrr += monthly;
            }
            if (r.started().isBefore(from) && (r.ended() == null || !r.ended().isBefore(from))) atStart++;
            if (!r.started().isBefore(from) && !r.started().isAfter(to)) startedIn++;
            if (r.ended() != null && !r.ended().isBefore(from) && !r.ended().isAfter(to)) cancelledIn++;
        }
        Map<String, Object> out = new HashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("active", active);
        out.put("mrr", mrr);
        out.put("recognized", recognized);
        out.put("started", startedIn);
        out.put("cancelled", cancelledIn);
        out.put("active_at_start", atStart);
        out.put("churn_bps", Subscription.churnBps(atStart, cancelledIn).orElse(null));
        return out;
    }
}
