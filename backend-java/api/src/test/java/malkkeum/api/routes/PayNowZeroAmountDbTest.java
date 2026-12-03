package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.MoneyDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.BookingCore.BookingBody;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M6.3 pay-now with nothing to pay: with the pay_now_discounts switch on, a booking a coupon covers in full is booked
 * and confirmed without a payment method when the app sends expected_total 0; the server's price stays the authority.
 */
class PayNowZeroAmountDbTest {
    private static MoneyDb m;

    @BeforeAll
    static void open() throws Exception {
        Optional<MoneyDb> o = MoneyDb.open("m63_paynow");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        m = o.get();
    }

    @BeforeEach
    void fresh() {
        m.reset();
        m.seedCatalog();
        m.db.sql("DELETE FROM coupons").update();
        m.db.sql("INSERT INTO settings (key, value) VALUES ('reg.consult_first', 'false'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value").update();
        Features.set(m.db, Features.PAY_NOW_DISCOUNTS, true);
    }

    private static Consult consult() { return new Consult(m.db, m.tx, m.cfg, m.notify, null, null, null, null); }

    private static UUID coupon(UUID user, long amount) {
        return Sql.on(m.db, "INSERT INTO coupons (user_id, name, amount, expires_at) VALUES ($1, 'test', $2, now() + interval '30 days') RETURNING id", user, amount)
                .query(UUID.class).single();
    }

    private static BookingBody studio(MoneyDb.Customer c, UUID coupon) {
        return new BookingBody("studio", null, List.of(), c.address(), MoneyDb.kstToday().plusDays(5), 9, coupon, null, null, null);
    }

    @Test
    void aCouponCoveringThePriceBooksAndConfirmsWithoutAMethod() {
        MoneyDb.Customer c = m.customer("010-5100-0001");
        UUID k = coupon(c.user(), 10_000_000);
        UUID id = consult().createCore(c.user(), studio(c, k), null, 0L);
        List<Object> row = Sql.on(m.db, "SELECT status, paid_amount, coupon_id FROM bookings WHERE id = $1", id)
                .query((rs, n) -> List.<Object>of(rs.getInt(1), rs.getLong(2), rs.getObject(3, UUID.class))).single();
        assertEquals(List.of(1, 0L, k), row, "confirmed, nothing paid, the coupon on it");
        assertEquals(id, Sql.on(m.db, "SELECT used_booking_id FROM coupons WHERE id = $1", k).query(UUID.class).single(), "the coupon is used");
        assertEquals(0, m.count("SELECT count(*) FROM payments WHERE booking_id = $1", id), "no charge");
    }

    @Test
    void aPriceAboveZeroIsAPriceChangeAndBooksNothing() {
        MoneyDb.Customer c = m.customer("010-5100-0002");
        UUID k = coupon(c.user(), 1_000);
        ApiError e = assertThrows(ApiError.class, () -> consult().createCore(c.user(), studio(c, k), null, 0L));
        assertEquals("price_changed", e.code());
        assertEquals(0, m.count("SELECT count(*) FROM bookings WHERE user_id = $1", c.user()));
        assertEquals(0, m.count("SELECT count(*) FROM coupons WHERE id = $1 AND used_booking_id IS NOT NULL", k), "the coupon stays free");
    }
}
