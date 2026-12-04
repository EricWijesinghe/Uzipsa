package malkkeum.api.routes;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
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
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A booking as the customer and console routes return it. rust: routes/bookings.rs (BOOKING_COLS, BookingRow, load_booking, owned). */
public record BookingRow(UUID id, String number, UUID userId, String serviceCode, Short unitIndex, List<Short> unitCounts, Object address,
        String districtCode, LocalDate visitDate, short startHour, Integer minutes, short status, Object answers, Long estimate, Long finalPrice,
        Long deposit, Long listPrice, long discount, long paidAmount, boolean balancePaid, UUID couponId, String teamName, UUID proId,
        Object visitNotes, Object household, Object reschedule, Instant cancelledAt, Instant completedAt, Instant createdAt, Instant updatedAt,
        Instant checkedInAt, Instant checkedOutAt, Instant payDueAt, boolean entryCodeSet, UUID threadId, Object photos, boolean reviewed,
        Short depositPercent) {

    public static final String BOOKING_COLS = """
            b.id, b.number, b.user_id, b.service_code, b.unit_index, b.unit_counts, b.address, b.district_code, b.visit_date, b.start_hour, b.minutes, b.status,
                b.answers, b.estimate, b.final_price, b.deposit, b.list_price, b.discount, b.paid_amount, b.balance_paid, b.coupon_id, b.team_name, b.pro_id,
                b.visit_notes, b.household, b.reschedule, b.cancelled_at, b.completed_at, b.created_at, b.updated_at, b.checked_in_at, b.checked_out_at,
                b.pay_due_at, (b.access_code_enc IS NOT NULL) AS entry_code_set,
                (SELECT t.id FROM chat_threads t WHERE t.booking_id = b.id AND t.audience = 'customer') AS thread_id,
                (SELECT jsonb_build_object('before', c.before_photos, 'after', c.after_photos) FROM completion_reports c WHERE c.booking_id = b.id) AS photos,
                EXISTS (SELECT 1 FROM reviews r WHERE r.booking_id = b.id) AS reviewed, b.deposit_percent""";

    /** Sent with deposit_mode percent: the deposit now, the 잔금 after the work (a coupon comes off the 잔금 first). */
    public boolean splitPay() { return depositPercent != null; }

    public BookingStatus statusEnum() {
        return BookingStatus.fromI16(status).orElseThrow(() -> ApiError.internal("bad status", null));
    }

    /** Reads one row selected with {@link #BOOKING_COLS} (columns by position). */
    public static BookingRow map(ResultSet rs, int n) throws SQLException {
        return new BookingRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), short2(rs, 5),
                shorts(rs.getArray(6)), json(rs, 7), rs.getString(8), rs.getObject(9, LocalDate.class), rs.getShort(10), int4(rs, 11), rs.getShort(12),
                json(rs, 13), int8(rs, 14), int8(rs, 15), int8(rs, 16), int8(rs, 17), rs.getLong(18), rs.getLong(19), rs.getBoolean(20),
                rs.getObject(21, UUID.class), rs.getString(22), rs.getObject(23, UUID.class), json(rs, 24), json(rs, 25), json(rs, 26), ts(rs, 27),
                ts(rs, 28), ts(rs, 29), ts(rs, 30), ts(rs, 31), ts(rs, 32), ts(rs, 33), rs.getBoolean(34), rs.getObject(35, UUID.class), json(rs, 36),
                rs.getBoolean(37), short2(rs, 38));
    }

    static Short short2(ResultSet rs, int i) throws SQLException {
        short v = rs.getShort(i);
        return rs.wasNull() ? null : v;
    }

    static Integer int4(ResultSet rs, int i) throws SQLException {
        int v = rs.getInt(i);
        return rs.wasNull() ? null : v;
    }

    static Long int8(ResultSet rs, int i) throws SQLException {
        long v = rs.getLong(i);
        return rs.wasNull() ? null : v;
    }

    static Instant ts(ResultSet rs, int i) throws SQLException {
        OffsetDateTime t = rs.getObject(i, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static Object json(ResultSet rs, int i) throws SQLException {
        String s = rs.getString(i);
        return s == null ? null : SerdeJson.parse(s);
    }

    static List<Short> shorts(Array a) throws SQLException {
        if (a == null) return null;
        List<Short> out = new ArrayList<>();
        for (Object o : (Object[]) a.getArray()) out.add(((Number) o).shortValue());
        return out;
    }

    private static String str(Object o) { return o == null ? null : o.toString(); }

    /** The serde form of the row (sorted keys, as every response is written). */
    public Map<String, Object> json() {
        Map<String, Object> m = new TreeMap<>();
        m.put("id", id.toString());
        m.put("number", number);
        m.put("user_id", userId.toString());
        m.put("service_code", serviceCode);
        m.put("unit_index", unitIndex == null ? null : (long) unitIndex);
        m.put("unit_counts", unitCounts == null ? null : unitCounts.stream().map(Short::longValue).toList());
        m.put("address", address);
        m.put("district_code", districtCode);
        m.put("visit_date", visitDate.toString());
        m.put("start_hour", (long) startHour);
        m.put("minutes", minutes == null ? null : (long) minutes);
        m.put("status", (long) status);
        m.put("answers", answers);
        m.put("estimate", estimate);
        m.put("final_price", finalPrice);
        m.put("deposit", deposit);
        m.put("list_price", listPrice);
        m.put("discount", discount);
        m.put("paid_amount", paidAmount);
        m.put("balance_paid", balancePaid);
        m.put("coupon_id", str(couponId));
        m.put("team_name", teamName);
        m.put("pro_id", str(proId));
        m.put("visit_notes", visitNotes);
        m.put("household", household);
        m.put("reschedule", reschedule);
        m.put("cancelled_at", str(cancelledAt));
        m.put("completed_at", str(completedAt));
        m.put("created_at", createdAt.toString());
        m.put("updated_at", updatedAt.toString());
        m.put("checked_in_at", str(checkedInAt));
        m.put("checked_out_at", str(checkedOutAt));
        m.put("pay_due_at", str(payDueAt));
        m.put("entry_code_set", entryCodeSet);
        m.put("thread_id", str(threadId));
        m.put("photos", photos);
        m.put("reviewed", reviewed);
        return m;
    }

    public static Optional<BookingRow> find(JdbcClient db, UUID id) {
        return Sql.on(db, "SELECT " + BOOKING_COLS + " FROM bookings b WHERE b.id = $1", id).query(BookingRow::map).optional();
    }

    public static BookingRow load(JdbcClient db, UUID id) { return find(db, id).orElseThrow(ApiError::notFound); }

    /** The customer's own booking; anyone else gets 404, not 403. An imported booking is staff-only (see {@link #NOT_IMPORTED}). */
    public static BookingRow owned(JdbcClient db, UUID user, UUID id) {
        BookingRow b = load(db, id);
        if (!b.userId().equals(user) || Sql.on(db, "SELECT EXISTS (SELECT 1 FROM import_rows ir WHERE ir.dst_table = 'bookings' AND ir.dst_id = $1::uuid::text)", id).query(Boolean.class).single()) throw ApiError.notFound();
        return b;
    }

    /**
     * SQL condition on booking {@code b}: not brought in by the import. Imported bookings stay out of the customer's
     * reach until the old systems are shut down: the old office still runs them, and a reused phone number is no proof
     * that today's account holder is that customer.
     */
    public static final String NOT_IMPORTED = "NOT EXISTS (SELECT 1 FROM import_rows ir WHERE ir.dst_table = 'bookings' AND ir.dst_id = b.id::text)";
}
