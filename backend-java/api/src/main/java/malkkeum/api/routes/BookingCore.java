package malkkeum.api.routes;

import org.springframework.transaction.support.TransactionTemplate;
import malkkeum.domain.partner.Partner;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.api.uploads.Uploads;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.realtime.Notify;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Config;
import java.util.Optional;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Crypto;
import malkkeum.domain.CodeError;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.coupon.Coupon;
import malkkeum.domain.growth.Growth;
import malkkeum.domain.household.Household;
import malkkeum.domain.peak.Peak;
import malkkeum.domain.pricing.Pricing;
import malkkeum.domain.quote.Quote;
import malkkeum.domain.schedule.Schedule;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Booking rules shared by the booking routes, waitlist offers and (later) checkouts: request validation, server-side
 * pricing, the paid-booking insert. Callers own the transaction. rust: routes/booking_core.rs (the parts without a
 * payment step: deposit, balance and job completion belong to the money and partner slices).
 */
public final class BookingCore {
    static final int CHECKLIST_ITEMS = 4;
    static final int MAX_REPORT_PHOTOS = 20;
    static final int MAX_OVERRIDE_REASON_CHARS = 200;

    private BookingCore() {}

    /** A booking request without any payment details. {@code visitNotes} and {@code household} stay raw JSON (null when absent). */
    @JsonNaming(SnakeCaseStrategy.class)
    public record BookingBody(@Req String serviceCode, Long unitIndex, @Body.Default @JsonDeserialize(using = Serde.DefaultList.class) List<Integer> counts,
            @Req UUID addressId, @Req LocalDate visitDate, @Req int startHour, UUID couponId, Quote.QuoteAnswers answers, @Body.Default JsonNode visitNotes,
            @Body.Default JsonNode household) {
        public BookingBody {
            counts = counts == null ? List.of() : List.copyOf(counts);
            for (int c : counts) Text.u8("counts", c);
            Text.u8("start_hour", startHour);
            if (unitIndex != null && unitIndex < 0) throw new IllegalArgumentException("unit_index");
            if (visitNotes != null && visitNotes.isNull()) visitNotes = null;
            if (household != null && household.isNull()) household = null;
        }

        /** unit_index as the domain takes it (usize; values past i32 cannot name an option). */
        public Integer unit() { return unitIndex == null ? null : (int) Math.min(unitIndex, Integer.MAX_VALUE); }

        /** serde's Serialize of the request, as the waitlist stores it. */
        public Map<String, Object> json() {
            return Json.obj("service_code", serviceCode, "unit_index", unitIndex, "counts", counts.stream().map(Integer::longValue).toList(),
                    "address_id", addressId.toString(), "visit_date", visitDate.toString(), "start_hour", (long) startHour,
                    "coupon_id", couponId == null ? null : couponId.toString(),
                    "answers", answers == null ? null : SerdeJson.parse(Serde.MAPPER.writeValueAsString(answers)),
                    "visit_notes", visitNotes == null ? null : SerdeJson.parse(visitNotes.toString()),
                    "household", household == null ? null : SerdeJson.parse(household.toString()));
        }
    }

    /** Request facts that do not depend on payment: catalogue entry, address snapshot, notes. */
    public record Prepared(Catalog.Service service, String districtCode, Map<String, Object> snapshot, Map<String, Object> notes, Object household) {}

    /** {@code Json<BookingBody>}. */
    public static BookingBody body(HttpServletRequest req) {
        Body.Parsed p = Body.struct(req, BookingBody.class);
        BookingBody b = Body.bind(p.node(), BookingBody.class);
        p.end();
        return b;
    }

    /** Validates the household payload and returns its stored (trimmed) form. */
    public static Object checkedHousehold(Object v) {
        Household h;
        try {
            h = Serde.read(SerdeJson.write(v), Household.class);
        } catch (RuntimeException e) {
            throw ApiError.badRequest("invalid_household");
        }
        try {
            h = h.validated();
        } catch (CodeError e) {
            throw ApiError.badRequest(e.code());
        }
        return SerdeJson.parse(Serde.MAPPER.writeValueAsString(h));
    }

    /** Validates the request against the catalogue, the customer's address and the calendar. */
    public static Prepared prepare(JdbcClient db, UUID user, BookingBody b) {
        Catalog.Service service = CatalogRoutes.loadService(db, b.serviceCode());
        record Addr(String kind, String label, String road, String detail, String district, short size, String household) {}
        Addr addr = Sql.on(db, """
                SELECT kind, label, road_address, detail, district_code, size_pyeong, household FROM addresses WHERE id = $1 AND user_id = $2 AND deleted_at IS NULL""",
                b.addressId(), user)
                .query((rs, n) -> new Addr(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getShort(6), rs.getString(7)))
                .optional().orElseThrow(() -> ApiError.badRequest("address_required"));
        service.checkAddressSize(addr.size() & 0xFFFF);
        Schedule.checkDate(RustTime.todayKst(), b.visitDate());
        Schedule.checkSlot(service.isQuote(), b.startHour());
        Map<String, Object> snapshot = Json.obj("kind", addr.kind(), "label", addr.label(), "road_address", addr.road(), "detail", addr.detail(),
                "district_code", addr.district(), "size_pyeong", (long) addr.size());
        Map<String, Object> notes;
        if (b.visitNotes() == null) {
            notes = new TreeMap<>();
        } else {
            notes = Util.sanitizeNotes(SerdeJson.parse(b.visitNotes().toString()));
            if (notes == null) throw ApiError.badRequest("invalid_notes");
        }
        Object household = b.household() != null ? checkedHousehold(SerdeJson.parse(b.household().toString())) : SerdeJson.parse(addr.household());
        return new Prepared(service, addr.district(), snapshot, notes, household);
    }

    /** Loads a coupon owned by the customer; {@code lock} holds the row until the transaction ends. */
    public static Coupon loadCoupon(JdbcClient tx, UUID user, UUID id, boolean lock) {
        return Sql.on(tx, "SELECT amount, service_code, issued_at, expires_at, used_booking_id FROM coupons WHERE id = $1 AND user_id = $2" + (lock ? " FOR UPDATE" : ""),
                id, user)
                .query((rs, n) -> new Coupon(new Won(rs.getLong(1)), rs.getString(2), rs.getObject(3, OffsetDateTime.class).toInstant(),
                        rs.getObject(4, OffsetDateTime.class).toInstant(), rs.getObject(5) != null))
                .optional().orElseThrow(ApiError::notFound);
    }

    /** Peak surcharge rate for a fixed or subscription visit; zero when the owner turned peak off for these visits. */
    public static long fixedPeakBps(JdbcClient db, LocalDate date, int startHour) {
        Peak.PeakConfig config = CatalogRoutes.loadPeakConfig(db);
        if (!config.applyToFixed()) return 0;
        Instant start = Peak.kstToUtc(date, startHour).orElseThrow(() -> ApiError.badRequest("invalid_slot"));
        return Peak.peakSurcharge(config, start).bps();
    }

    /** Server-side price for the chosen unit, optional coupon, and the first-booking welcome offer. */
    public static Pricing.PriceBreakdown priceFor(JdbcClient tx, UUID user, Prepared prep, BookingBody b, boolean lock) {
        Coupon coupon = b.couponId() == null ? null : loadCoupon(tx, user, b.couponId(), lock);
        long peak = fixedPeakBps(tx, b.visitDate(), b.startHour());
        Pricing.PriceBreakdown price = Pricing.priceBookingWith(prep.service(), b.unit(), b.counts(), coupon, peak, Instant.now());
        Growth.WelcomeOffer offer = GrowthRoutes.loadSetting(tx, GrowthRoutes.WELCOME_KEY, Growth.WelcomeOffer.class, Growth.WelcomeOffer.defaults());
        if (!offer.enabled() || coupon != null) return price;
        // Per-customer lock held to commit: two first bookings at once can't both get the welcome price.
        Sql.on(tx, "SELECT pg_advisory_xact_lock(hashtext($1))", "welcome-user:" + user).query(String.class).optional();
        long prior = Sql.on(tx, "SELECT count(*) FROM bookings WHERE user_id = $1", user).query(Long.class).single();
        if (!Growth.welcomeApplies(offer, prior, false)) return price;
        return Growth.applyWelcome(price, offer);
    }

    /** The total the customer was shown, when sent: the server's price must still be it, else 409 price_changed. */
    public static void checkExpectedTotal(Long expected, Pricing.PriceBreakdown price) {
        if (expected != null && expected != price.total().value()) throw ApiError.conflict("price_changed");
    }

    /** Takes the per-slot lock for the rest of the transaction and fails when the slot is full. */
    public static void lockSlot(JdbcClient tx, LocalDate date, int hour, UUID except) {
        Util.SlotCount c = Util.lockAndCountSlot(tx, date, hour, except);
        Schedule.checkCapacity(c.used(), c.capacity());
    }

    public static String nextNumber(JdbcClient tx) {
        return tx.sql("SELECT 'BK' || to_char(" + Util.KST_TODAY + ", 'YYMM') || '-' || lpad(nextval('booking_number_seq')::text, 5, '0')")
                .query(String.class).single();
    }

    /** Inserts a confirmed booking whose full price is paid, and marks its coupon used. Returns the booking number. */
    public static String insertPaid(JdbcClient tx, byte[] key, UUID id, UUID user, Prepared prep, BookingBody b, Pricing.PriceBreakdown price) {
        String number = nextNumber(tx);
        Map<String, Object> notes = new TreeMap<>(prep.notes());
        String accessCode = Safety.takeEntry(notes);
        String enc = accessCode == null ? null : Crypto.encrypt(key, Crypto.Aad.ACCESS_CODE, accessCode);
        Sql.on(tx, """
                INSERT INTO bookings (id, number, user_id, service_code, unit_index, address, district_code, visit_date, start_hour, minutes, status, list_price, discount, paid_amount, coupon_id, visit_notes, access_code_enc, household, unit_counts)
                         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,1,$11,$12,$13,$14,$15,$16,$17,$18)""",
                id, number, user, prep.service().code(), b.unitIndex() == null ? null : (short) (long) b.unitIndex(), Sql.jsonb(prep.snapshot()),
                prep.districtCode(), b.visitDate(), (short) b.startHour(), (int) price.minutes(), price.listPrice().value(),
                price.totalDiscount().value(), price.total().value(), b.couponId(), Sql.jsonb(notes), enc, Sql.jsonb(prep.household()),
                storedCounts(prep.service(), b)).update();
        if (b.couponId() != null) Sql.on(tx, "UPDATE coupons SET used_booking_id = $2 WHERE id = $1", b.couponId(), id).update();
        return number;
    }

    /** The per-option counts to store: only counts services keep them. */
    public static short[] storedCounts(Catalog.Service service, BookingBody b) {
        if (!(service.pricing() instanceof Catalog.Pricing.Counts)) return null;
        List<Integer> counts = service.countsFor(b.unit(), b.counts());
        short[] out = new short[counts.size()];
        for (int i = 0; i < out.length; i++) out[i] = counts.get(i).shortValue();
        return out;
    }

    /** Counts read from a stored row (null means none); a value past u8 becomes 255, which pricing rejects. */
    public static List<Integer> countsFromRow(List<Short> stored) {
        if (stored == null) return List.of();
        List<Integer> out = new ArrayList<>();
        for (short c : stored) out.add(c < 0 || c > Text.U8_MAX ? (int) Text.U8_MAX : (int) c);
        return out;
    }

    /** Completion report as both partner apps send it. check_in_override: owner only, why there is no recorded arrival. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record CompletionBody(@Req List<String> beforePhotos, @Req List<String> afterPhotos, @Req List<Boolean> checklist, @Body.Default String checkInOverride) {}

    /** What a completion settled: the team's net, and when it is paid out (null while a quote's balance is open). */
    public record Completed(long net, LocalDate payoutDate) {}

    /** Pros must have a verified phone before they take, quote or finish jobs. */
    public static void requirePhone(JdbcClient db, UUID pro) {
        boolean has = Sql.on(db, "SELECT phone IS NOT NULL FROM pros WHERE id = $1", pro).query(Boolean.class).single();
        if (!has) throw ApiError.conflict("phone_required");
    }

    /** A completion that already landed: the first result, no second write. */
    static Optional<Completed> settledOnce(JdbcClient db, UUID booking, UUID pro) {
        return Sql.on(db, "SELECT net, payout_date FROM settlements WHERE booking_id = $1 AND pro_id = $2", booking, pro)
                .query((rs, n) -> new Completed(rs.getLong(1), rs.getObject(2, LocalDate.class))).optional();
    }

    /** The owner's reason for completing without an arrival, or null when the arrival is recorded. */
    static String checkInGate(BookingRow b, UUID member, CompletionBody c) {
        if (b.checkedInAt() != null) return null;
        String reason = c.checkInOverride() == null ? null : RustStr.trim(c.checkInOverride());
        if (member != null || reason == null || reason.isEmpty()) throw ApiError.conflict("not_checked_in");
        if (reason.codePointCount(0, reason.length()) > MAX_OVERRIDE_REASON_CHARS) throw ApiError.badRequest("override_reason_too_long");
        return reason;
    }

    /** The report's photos as stored names (before, after) when complete: 1..=20 on each side, ours, every item ticked. */
    static List<List<String>> checkedReport(JdbcClient db, Config cfg, UUID pro, UUID member, CompletionBody c) {
        Optional<List<String>> before = Optional.ofNullable(Util.ownUploads(cfg.publicBaseUrl(), c.beforePhotos()));
        Optional<List<String>> after = Optional.ofNullable(Util.ownUploads(cfg.publicBaseUrl(), c.afterPhotos()));
        if (before.isEmpty() || after.isEmpty()) throw ApiError.badRequest("completion_incomplete");
        boolean photosOk = inRange(before.get().size()) && inRange(after.get().size());
        if (!photosOk || c.checklist().size() != CHECKLIST_ITEMS || !c.checklist().stream().allMatch(Boolean.TRUE::equals)) {
            throw ApiError.badRequest("completion_incomplete");
        }
        for (List<String> photos : List.of(before.get(), after.get())) {
            boolean owned = member != null ? Uploads.owned(db, member, photos) : Uploads.ownedByTeam(db, pro, photos);
            if (!owned) throw ApiError.badRequest("completion_incomplete");
        }
        return List.of(before.get(), after.get());
    }

    private static boolean inRange(int n) { return n >= 1 && n <= MAX_REPORT_PHOTOS; }

    /**
     * Completes an assigned job: phone gate, report checks, status move, completion report, the settlement for the owner
     * {@code pro}, rewards, points and the customer's notification. A repeat after a lost response writes nothing.
     */
    public static Completed completeJob(JdbcClient db, TransactionTemplate tx, Config cfg, BookingRow b, UUID pro, UUID member, CompletionBody c,
            Notify notify, ChatRoutes chat) {
        requirePhone(db, pro);
        List<List<String>> report = checkedReport(db, cfg, pro, member, c);
        Optional<Completed> once = settledOnce(db, b.id(), pro);
        if (once.isPresent()) return once.get();
        LocalDate today = RustTime.todayKst();
        if (b.visitDate().isAfter(today)) throw ApiError.conflict("job_not_started");
        String overrideReason = checkInGate(b, member, c);
        Long gross = b.finalPrice() != null ? b.finalPrice() : b.listPrice();
        if (gross == null) throw ApiError.conflict("job_unpriced");
        int feeBps = Sql.on(db, "SELECT fee_bps FROM pros WHERE id = $1", pro).query(Integer.class).single();
        Partner.Payout p = Partner.payout(new Won(gross), feeBps);
        boolean waits = b.answers() != null && !b.balancePaid();
        LocalDate payoutOn = waits ? null : Partner.payoutDate(today);
        String state = waits ? "waiting_balance" : "pending";
        Notify.Queued done = tx.execute(s -> {
            int moved = Sql.on(db, "UPDATE bookings SET status = %d, completed_at = now(), updated_at = now() WHERE id = $1 AND pro_id = $2 AND status = %d"
                    .formatted(BookingStatus.COMPLETED.asI16(), BookingStatus.TEAM_ASSIGNED.asI16()), b.id(), pro).update();
            if (moved == 0) throw ApiError.conflict("job_not_active");
            if (overrideReason != null) Ops.audit(db, "pro", pro, "check_in.override", b.id().toString(), Json.obj("reason", overrideReason));
            Sql.on(db, "INSERT INTO completion_reports (booking_id, before_photos, after_photos, checklist, submitted_by) VALUES ($1,$2,$3,$4,$5)",
                    b.id(), report.get(0).toArray(String[]::new), report.get(1).toArray(String[]::new), Sql.jsonb(c.checklist()),
                    member != null ? member : pro).update();
            Sql.on(db, "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, payout_date, state) VALUES ($1,$2,$3,$4,$5,$6,$7)",
                    pro, b.id(), p.gross().value(), p.fee().value(), p.net().value(), payoutOn, state).update();
            GrowthRoutes.rewardOnPaidCompletion(db, b.id());
            PointsLedger.onCompleted(db, b.id());
            return notify.enqueue(Recipient.user(b.userId()), "booking.completed", "청소가 끝났어요", "전후 사진을 확인하고 후기를 남겨 주세요",
                    Json.obj("booking_id", b.id().toString(), "status", 3L));
        });
        if (b.threadId() != null) Util.bestEffort("chat", () -> chat.postSystem(b.threadId(), "job_completed", Json.obj()));
        notify.deliver(done, Instant.now());
        return new Completed(p.net().value(), payoutOn);
    }

    /** Records a successful charge or payment. {@code idem} must be unique per payment. */
    public static void recordPayment(JdbcClient tx, UUID booking, long amount, String kind, String provider, String txId, String idem) {
        Sql.on(tx, "INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key) VALUES ($1,$2,$3,'paid',$4,$5,$6)",
                booking, amount, kind, provider, txId, idem).update();
    }

    static OffsetDateTime utc(Instant t) { return t == null ? null : OffsetDateTime.ofInstant(t, ZoneOffset.UTC); }
}
