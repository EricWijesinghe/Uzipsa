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
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.partner.Partner;
import malkkeum.domain.peak.Peak;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Booking rules shared by the booking routes, waitlist offers and (later) checkouts: request validation, server-side
 * pricing, the paid-booking insert. Callers own the transaction. rust: routes/booking_core.rs (the parts without a
 * payment step: deposit, balance and job completion belong to the money and partner slices).
 */
public final class BookingCore {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(BookingCore.class);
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

    /** Partner offers and staff alert once a paid booking exists. rust: booking_core.rs::after_booking_created. */
    public static void afterBookingCreated(malkkeum.api.realtime.Notify notify, UUID id, String number) {
        Refunds.bestEffort("notify", () -> notify.notify(malkkeum.api.realtime.Recipient.STAFF, "booking.created", "새 예약", number,
                Json.obj("booking_id", id.toString())));
    }

    /** Whether a counted slot has a free seat. */
    public static boolean hasSeat(Util.SlotCount c) {
        try {
            Schedule.checkCapacity(c.used(), c.capacity());
            return true;
        } catch (malkkeum.domain.DomainError e) {
            return false;
        }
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
    public static List<Integer> countsFromRow(Short[] stored) { return countsFromRow(stored == null ? null : java.util.Arrays.asList(stored)); }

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
        return completeJob(db, tx, cfg, b, pro, member, c, notify, chat, () -> {});
    }

    /** {@link #completeJob} with {@code alsoInTx} run inside the completion transaction (the team app's progress row and event). */
    public static Completed completeJob(JdbcClient db, TransactionTemplate tx, Config cfg, BookingRow b, UUID pro, UUID member, CompletionBody c,
            Notify notify, ChatRoutes chat, Runnable alsoInTx) {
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
        boolean waits = (b.answers() != null || b.splitPay()) && !b.balancePaid();
        LocalDate payoutOn = waits ? null : Partner.payoutDate(today);
        String state = waits ? "waiting_balance" : "pending";
        Notify.Queued done = tx.execute(s -> {
            int moved = Sql.on(db, "UPDATE bookings SET status = %d, completed_at = now(), updated_at = now() WHERE id = $1 AND pro_id = $2 AND status = %d"
                    .formatted(BookingStatus.COMPLETED.asI16(), BookingStatus.TEAM_ASSIGNED.asI16()), b.id(), pro).update();
            if (moved == 0) throw ApiError.conflict("job_not_active");
            alsoInTx.run();
            if (overrideReason != null) Ops.audit(db, "pro", pro, "check_in.override", b.id().toString(), Json.obj("reason", overrideReason));
            Sql.on(db, "INSERT INTO completion_reports (booking_id, before_photos, after_photos, checklist, submitted_by) VALUES ($1,$2,$3,$4,$5)",
                    b.id(), report.get(0).toArray(String[]::new), report.get(1).toArray(String[]::new), Sql.jsonb(c.checklist()),
                    member != null ? member : pro).update();
            Sql.on(db, "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, payout_date, state) VALUES ($1,$2,$3,$4,$5,$6,$7)",
                    pro, b.id(), p.gross().value(), p.fee().value(), p.net().value(), payoutOn, state).update();
            GrowthRoutes.rewardOnPaidCompletion(db, b.id());
            PointsRoutes.onCompleted(db, b.id());
            return notify.enqueue(Recipient.user(b.userId()), "booking.completed", "청소가 끝났어요", "전후 사진을 확인하고 후기를 남겨 주세요",
                    Json.obj("booking_id", b.id().toString(), "status", 3L));
        });
        if (b.threadId() != null) Util.bestEffort("chat", () -> chat.postSystem(b.threadId(), "job_completed", Json.obj()));
        notify.deliver(done, Instant.now());
        requestBalance(notify, chat, b);
        return new Completed(p.net().value(), payoutOn);
    }

    /** Records a successful charge or payment. {@code idem} must be unique per payment. */
    public static void recordPayment(JdbcClient tx, UUID booking, long amount, String kind, String provider, String txId, String idem) {
        Sql.on(tx, "INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key) VALUES ($1,$2,$3,'paid',$4,$5,$6)",
                booking, amount, kind, provider, txId, idem).update();
    }

    static OffsetDateTime utc(Instant t) { return t == null ? null : OffsetDateTime.ofInstant(t, ZoneOffset.UTC); }

    // ---- payment-request money steps (rust: routes/booking_core.rs) ----

    /** The quote card the customer tapped to pay its deposit: all three fields, or none (apps before v1.4). */
    @JsonNaming(SnakeCaseStrategy.class)
    public record SeenQuote(Long expectedDeposit, Long expectedFinalPrice, UUID expectedQuoteMessageId) {
        public static final SeenQuote NONE = new SeenQuote(null, null, null);

        /** All or nothing: a partial card binding is a client bug, not an old client. */
        public void validate() {
            int given = (expectedDeposit != null ? 1 : 0) + (expectedFinalPrice != null ? 1 : 0) + (expectedQuoteMessageId != null ? 1 : 0);
            if (given != 0 && given != 3) throw ApiError.badRequest("invalid_request");
        }

        /** As serde writes it into the checkout draft. */
        public Map<String, Object> json() {
            return Json.obj("expected_deposit", expectedDeposit, "expected_final_price", expectedFinalPrice,
                    "expected_quote_message_id", expectedQuoteMessageId == null ? null : expectedQuoteMessageId.toString());
        }

        /** serde_json::from_value of a stored card (absent and null fields are None). */
        public static SeenQuote of(Object v) {
            if (!(v instanceof Map<?, ?>)) throw ApiError.internal("seen quote is not an object", null);
            Object d = Json.at(v, "expected_deposit");
            Object f = Json.at(v, "expected_final_price");
            Object m = Json.at(v, "expected_quote_message_id");
            if ((d != null && !(d instanceof Long)) || (f != null && !(f instanceof Long)) || (m != null && !(m instanceof String))) {
                throw ApiError.internal("seen quote does not decode", null);
            }
            UUID id = m == null ? null : RustTime.parseUuid((String) m).orElseThrow(() -> ApiError.internal("seen quote id does not decode", null));
            return new SeenQuote((Long) d, (Long) f, id);
        }
    }

    /** The deposit body of POST /checkouts and /bookings/{id}/deposit: the three card fields (all Option). */
    @JsonNaming(SnakeCaseStrategy.class)
    public record SeenBody(Long expectedDeposit, Long expectedFinalPrice, UUID expectedQuoteMessageId) {
        SeenQuote seen() { return new SeenQuote(expectedDeposit, expectedFinalPrice, expectedQuoteMessageId); }
    }

    /**
     * Locks the booking row and checks the card the customer tapped is still the current quote: same deposit, same price,
     * and no newer quote message. A mismatch is 409 price_changed with the current values. Returns the locked current card.
     */
    public static SeenQuote checkSeenQuote(JdbcClient db, UUID id, SeenQuote seen) {
        SeenQuote current = currentQuote(db, id);
        if (seen.expectedDeposit() == null) {
            LOG.warn("deposit without expected_deposit booking_id={}", id);
        } else if (!seen.equals(current)) {
            UUID latest = current.expectedQuoteMessageId();
            throw ApiError.priceChanged(Json.obj("current", current.expectedDeposit(), "final_price", current.expectedFinalPrice(),
                    "quote_message_id", latest == null ? null : latest.toString()));
        }
        return current;
    }

    /**
     * The quote as it stands (deposit, price, latest quote card in the customer chat), for a payment the office binds
     * to it (a deposit link or a manual deposit confirm). Locks the booking row inside a transaction.
     */
    public static SeenQuote currentQuote(JdbcClient db, UUID id) {
        Long[] dp = Sql.on(db, "SELECT deposit, final_price FROM bookings WHERE id = $1 FOR UPDATE", id)
                .query((rs, n) -> new Long[] {rs.getObject(1, Long.class), rs.getObject(2, Long.class)}).single();
        Optional<UUID> latest = Sql.on(db, """
                SELECT m.id FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
                         WHERE t.booking_id = $1 AND t.audience = 'customer' AND m.kind = 'quote' ORDER BY m.created_at DESC, m.id DESC LIMIT 1""", id)
                .query(UUID.class).optional();
        return new SeenQuote(dp[0], dp[1], latest.orElse(null));
    }

    /**
     * Toss checkouts are for bookings this server collects through Toss: never one paid offline (payment_mode, M2.4),
     * imported, or still owned by an old company system before its cutover (409 {@code offline_booking}).
     */
    public static void requireTossPayable(JdbcClient db, UUID id) {
        boolean ok = Sql.on(db, "SELECT b.payment_mode = 'toss' AND " + malkkeum.api.jobs.Automation.allowed("b") + " FROM bookings b WHERE b.id = $1", id)
                .query(Boolean.class).optional().orElse(true);
        if (!ok) throw ApiError.conflict("offline_booking");
    }

    /**
     * Amount due on a payment request while it is open: the whole price less the chosen coupon (consult-first), or the
     * deposit of a quote paid in two parts. A request past its pay_due_at, or whose visit has started, is no longer payable.
     */
    public static long depositDue(BookingRow b) {
        if (b.finalPrice() == null || b.deposit() == null) throw ApiError.conflict("quote_not_sent");
        if (b.statusEnum() != BookingStatus.CONSULTATION) throw ApiError.conflict("already_confirmed");
        Instant now = Instant.now();
        boolean started = Peak.kstToUtc(b.visitDate(), b.startHour()).map(start -> !start.isAfter(now)).orElse(true);
        if (started || (b.payDueAt() != null && !b.payDueAt().isAfter(now))) throw ApiError.conflict("payment_request_expired");
        return b.deposit();
    }

    /** Hours a Toss virtual account stays open for a deposit: website/pay/toss.html asks for {@code validHours: 24}. */
    static final long VIRTUAL_ACCOUNT_HOURS = 24;

    /**
     * A virtual account for a payment request must close before the request does. Otherwise a deposit can land after the
     * minute pass cancelled the request, and a deposited virtual account cannot be refunded without the customer's own
     * account (Toss refundReceiveAccount), so the money would stay stuck. The account opens up to the checkout's
     * lifetime after the checkout, so that time counts too. {@code payDueAt} null: the visit start bounds it.
     */
    static void checkVirtualAccountWindow(String method, Instant payDueAt, Instant visitStart, Instant now) {
        if (!"virtual_account".equals(method)) return;
        Instant closes = now.plus(Duration.ofHours(VIRTUAL_ACCOUNT_HOURS)).plus(Duration.ofMinutes(CheckoutRoutes.CHECKOUT_TTL_MIN));
        Instant end = payDueAt == null ? visitStart : visitStart == null || payDueAt.isBefore(visitStart) ? payDueAt : visitStart;
        if (end == null || !closes.isBefore(end)) throw ApiError.conflict("virtual_account_too_late");
    }

    static void checkVirtualAccountWindow(String method, BookingRow b) {
        checkVirtualAccountWindow(method, b.payDueAt(), Peak.kstToUtc(b.visitDate(), b.startHour()).orElse(null), Instant.now());
    }

    /** True when paying the open amount settles the booking: nothing is left to collect after the visit. */
    public static boolean paysInFull(BookingRow b) {
        return b.finalPrice() != null && b.deposit() != null && b.deposit() + b.discount() >= b.finalPrice();
    }

    /** take_deposit's pro checks, read without locks, so a PG deposit window never opens for a paused or booked pro. */
    public static void checkDepositPro(JdbcClient db, Config cfg, UUID id) {
        Optional<UUID> pro = Sql.on(db, "SELECT pro_id FROM quotes WHERE booking_id = $1 AND state = 'selected'", id).query(UUID.class).optional();
        if (pro.isEmpty()) return;
        Quality.checkOfferGate(db, cfg, pro.get());
        if (ProSchedule.scheduleClash(db, id, "pro_id", pro.get())) throw ApiError.conflict("schedule_overlap");
    }

    /**
     * Confirms a quoted booking on payment: attaches the chosen pro and rejects the other quotes. {@code seen} and the
     * request's deadline are re-checked under the booking row lock. Returns whether the payment settled the whole price.
     * A phone order still at an office stage before the deposit moves to deposit_confirmed. Inside the caller's transaction.
     */
    public static boolean takeDeposit(JdbcClient db, Config cfg, UUID id, long deposit, SeenQuote seen) {
        Long finalPrice = checkSeenQuote(db, id, seen).expectedFinalPrice();
        Optional<UUID[]> selected = Sql.on(db, "SELECT id, pro_id FROM quotes WHERE booking_id = $1 AND state = 'selected' FOR UPDATE", id)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional();
        short newStatus = (selected.isPresent() ? BookingStatus.TEAM_ASSIGNED : BookingStatus.CONFIRMED).asI16();
        UUID pro = selected.map(q -> q[1]).orElse(null);
        if (pro != null) {
            Quality.checkOfferGate(db, cfg, pro);
            ProSchedule.lockSchedule(db, pro);
        }
        Optional<Boolean> full = Sql.on(db, """
                UPDATE bookings SET status = $2, paid_amount = paid_amount + $3, balance_paid = (paid_amount + $3 + discount >= final_price),
                           pro_id = $4, accepted_at = CASE WHEN $4 IS NULL THEN NULL ELSE now() END, updated_at = now(),
                           stage = CASE WHEN stage IN ('received', 'deposit_guided') THEN 'deposit_confirmed' ELSE stage END
                         WHERE id = $1 AND status =\s""" + BookingStatus.CONSULTATION.asI16()
                + " AND deposit = $3 AND final_price IS NOT DISTINCT FROM $5 AND NOT " + Util.PAY_REQUEST_LAPSED + "\n         RETURNING balance_paid",
                id, newStatus, deposit, uuidParam(pro), finalPrice).query(Boolean.class).optional();
        if (full.isEmpty()) {
            boolean expired = Sql.on(db, "SELECT " + Util.PAY_REQUEST_LAPSED + " FROM bookings WHERE id = $1", id).query(Boolean.class).single();
            throw ApiError.conflict(expired ? "payment_request_expired" : "booking_changed");
        }
        if (pro != null && ProSchedule.scheduleClash(db, id, "pro_id", pro)) throw ApiError.conflict("schedule_overlap");
        Sql.on(db, "UPDATE quotes SET state = 'rejected', updated_at = now(), seen_by_pro = FALSE WHERE booking_id = $1 AND state = 'waiting'", id).update();
        return full.get();
    }

    /**
     * A uuid parameter that keeps its type when null: the Rust SQL repeats $4 (`CASE WHEN $4 IS NULL`), and a repeated
     * placeholder is a separate untyped JDBC parameter, so a plain null leaves Postgres unable to type it.
     */
    static org.postgresql.util.PGobject uuidParam(UUID v) {
        org.postgresql.util.PGobject o = new org.postgresql.util.PGobject();
        o.setType("uuid");
        try {
            o.setValue(v == null ? null : v.toString());
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    /** Balance due on a completed quote booking, if it is still unpaid. */
    public static long balanceDue(BookingRow b) {
        if (b.finalPrice() == null || b.deposit() == null) throw ApiError.conflict("not_quote_booking");
        if (b.statusEnum() != BookingStatus.COMPLETED || b.balancePaid()) throw ApiError.conflict("balance_not_due");
        // A coupon chosen at payment is part of what was settled, never a balance to collect.
        long balance = b.finalPrice() - b.deposit() - b.discount();
        if (balance <= 0) throw ApiError.conflict("balance_not_due");
        return balance;
    }

    /** Marks the balance paid and releases the pro's settlement. Inside the caller's transaction. */
    public static void takeBalance(JdbcClient db, BookingRow b, long balance) {
        int moved = Sql.on(db, "UPDATE bookings SET balance_paid = TRUE, paid_amount = paid_amount + $2, updated_at = now() WHERE id = $1 AND NOT balance_paid",
                b.id(), balance).update();
        if (moved == 0) throw ApiError.conflict("balance_not_due");
        GrowthRoutes.rewardOnPaidCompletion(db, b.id());
        PointsRoutes.onCompleted(db, b.id());
        LocalDate today = RustTime.todayKst();
        LocalDate completed = b.completedAt() == null ? today : b.completedAt().plus(Duration.ofHours(9)).atOffset(java.time.ZoneOffset.UTC).toLocalDate();
        LocalDate from = today.isAfter(completed) ? today : completed;
        Sql.on(db, "UPDATE settlements SET state = 'pending', payout_date = $2 WHERE booking_id = $1 AND state = 'waiting_balance'",
                b.id(), Partner.payoutDate(from)).update();
    }

    /** The 잔금 still open on a booking sent with deposit_mode percent; 0 for every other booking or once it is paid. */
    public static long splitBalance(BookingRow b) {
        if (!b.splitPay() || b.balancePaid() || b.finalPrice() == null || b.deposit() == null) return 0;
        return Math.max(0, b.finalPrice() - b.deposit() - b.discount());
    }

    /**
     * After the work on a booking sent with deposit_mode percent: the 잔금 card in the customer chat (system line
     * {@code balance_due}, paid through the balance checkout) and the same request as a notice, AlimTalk or SMS.
     * Nothing for a booking paid in full. Best effort: a failure never undoes the completion.
     */
    public static void requestBalance(Notify notify, ChatRoutes chat, BookingRow b) {
        long balance = splitBalance(b);
        if (balance <= 0) return;
        Map<String, Object> params = Json.obj("booking_id", b.id().toString(), "amount", balance);
        if (b.threadId() != null) Refunds.bestEffort("chat", () -> chat.postSystem(b.threadId(), "balance_due", params));
        Refunds.bestEffort("notify", () -> notify.notify(Recipient.user(b.userId()), "booking.balance_due", "잔금 결제 안내",
                DepositRoutes.won(balance) + "원 잔금을 앱 채팅에서 결제해 주세요", Json.obj("booking_id", b.id().toString(), "amount", balance)));
    }

    /** Chat line and staff notice once the 잔금 of a booking sent with deposit_mode percent is paid. */
    public static void afterBalance(Notify notify, ChatRoutes chat, BookingRow b, long amount) {
        if (!b.splitPay()) return;
        if (b.threadId() != null) Refunds.bestEffort("chat", () -> chat.postSystem(b.threadId(), "balance_paid", Json.obj("amount", amount)));
        Refunds.bestEffort("notify", () -> notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", b.id().toString())));
    }

    /** Chat line and notifications after a payment request is paid. {@code b} must be reloaded after the commit. */
    public static void afterDeposit(Notify notify, ChatRoutes chat, BookingRow b, long deposit) {
        boolean full = b.balancePaid();
        if (b.threadId() != null) Refunds.bestEffort("chat", () -> chat.postSystem(b.threadId(), "deposit_paid", Json.obj("amount", deposit, "full", full)));
        if (b.proId() != null) {
            Refunds.bestEffort("notify", () -> notify.notify(Recipient.pro(b.proId()), "quote.selected", "견적이 선택됐어요", b.number(),
                    Json.obj("booking_id", b.id().toString())));
        }
        Refunds.bestEffort("notify", () -> notify.notify(Recipient.STAFF, "booking.deposit_paid", full ? "결제 완료" : "예약금 결제", b.number(),
                Json.obj("booking_id", b.id().toString())));
    }
}
