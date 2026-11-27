package malkkeum.api.routes;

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

    /** Records a successful charge or payment. {@code idem} must be unique per payment. */
    public static void recordPayment(JdbcClient tx, UUID booking, long amount, String kind, String provider, String txId, String idem) {
        Sql.on(tx, "INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key) VALUES ($1,$2,$3,'paid',$4,$5,$6)",
                booking, amount, kind, provider, txId, idem).update();
    }

    static OffsetDateTime utc(Instant t) { return t == null ? null : OffsetDateTime.ofInstant(t, ZoneOffset.UTC); }
}
