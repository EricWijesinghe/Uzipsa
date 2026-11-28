package malkkeum.domain.pricing;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.catalog.Catalog.Service;
import malkkeum.domain.coupon.Coupon;
import malkkeum.domain.pricing.Pricing.PriceBreakdown;
import org.junit.jupiter.api.Test;

class PricingTest {
    private static final Instant NOW = Instant.parse("2026-11-10T00:00:00Z");

    private static Service byCode(String code) {
        return Catalog.defaultCatalog().stream().filter(s -> s.code().equals(code)).findFirst().orElseThrow();
    }

    private static PriceBreakdown p(long list, long multi, long discount, long total, long minutes) {
        return new PriceBreakdown(new Won(list), new Won(multi), new Won(discount), new Won(total), minutes);
    }

    @Test
    void bathroomWithWelcomeCoupon() {
        Coupon c = Coupon.issue(new Won(5_000), null, NOW);
        assertEquals(p(52_000, 0, 5_000, 47_000, 120), Pricing.priceBooking(byCode("bathroom"), 1, c, 0, NOW));
    }

    @Test
    void peakSurchargeIsAddedToTheListPriceBeforeTheCoupon() {
        // 20% of 52,000 = 10,400 (already a multiple of 100); the 5,000 coupon applies to the surcharged price.
        Coupon c = Coupon.issue(new Won(5_000), null, NOW);
        PriceBreakdown b = Pricing.priceBooking(byCode("bathroom"), 1, c, 2_000, NOW);
        assertEquals(new Won(62_400), b.listPrice());
        assertEquals(new Won(5_000), b.discount());
        assertEquals(new Won(57_400), b.total());
        assertEquals(b.total(), b.listPrice().minus(b.discount()));
    }

    @Test
    void peakSurchargeRoundsToTheHundredWonLikeQuotes() {
        // 11% of 52,000 = 5,720, rounded half-up to the hundred: 5,700.
        assertEquals(new Won(57_700), Pricing.priceBooking(byCode("bathroom"), 1, null, 1_100, NOW).listPrice());
    }

    @Test
    void outOfRangePeakIsRejected() {
        assertEquals(DomainError.outOfRange("peak_bps"), err(() -> Pricing.priceBooking(byCode("bathroom"), 1, null, 10_001, NOW)));
        assertEquals(DomainError.outOfRange("peak_bps"), err(() -> Pricing.priceBooking(byCode("bathroom"), 1, null, -1, NOW)));
    }

    @Test
    void countsExampleAirconTotalAndMinutes() {
        // 2 stand + 1 two_in_one is 417,000 before the discount; 10% off = 41,700, total 375,300.
        PriceBreakdown b = Pricing.priceBookingWith(byCode("aircon"), null, List.of(0, 2, 1, 0), null, 0, NOW);
        assertEquals(p(417_000, 41_700, 0, 375_300, 420), b);
    }

    @Test
    void countsExampleStandTwoWallOne() {
        assertEquals(p(317_000, 31_700, 0, 285_300, 330), Pricing.priceBookingWith(byCode("aircon"), null, List.of(1, 2, 0, 0), null, 0, NOW));
    }

    @Test
    void countsExampleWindowThreeSmallTwoLarge() {
        PriceBreakdown b = Pricing.priceBookingWith(byCode("window"), null, List.of(3, 2), null, 0, NOW);
        assertEquals(new Won(57_000), b.listPrice());
        assertEquals(95, b.minutes());
    }

    @Test
    void countsExampleDisinfectionPestAndSanitize() {
        PriceBreakdown b = Pricing.priceBookingWith(byCode("disinfection"), null, List.of(1, 0, 1, 0), null, 0, NOW);
        assertEquals(p(180_000, 18_000, 0, 162_000, 180), b);
        assertEquals(new Won(18_000), b.totalDiscount());
    }

    @Test
    void legacyMattressUnitIndexPricesOneMattress() {
        PriceBreakdown b = Pricing.priceBooking(byCode("mattress"), 0, null, 0, NOW);
        assertEquals(new Won(59_000), b.listPrice());
        assertEquals(60, b.minutes());
        assertEquals(DomainError.invalidUnit(), err(() -> Pricing.priceBooking(byCode("mattress"), 1, null, 0, NOW)));
    }

    @Test
    void countsMattressTwoPiecesTakeFifteenPercentOff() {
        // 2 x 59,000 = 118,000, -15% = 100,300 (rounded to 100 won).
        assertEquals(p(118_000, 17_700, 0, 100_300, 120), Pricing.priceBookingWith(byCode("mattress"), null, List.of(2), null, 0, NOW));
    }

    @Test
    void countsRejectedOnAUnitService() {
        assertEquals(DomainError.invalidUnit(), err(() -> Pricing.priceBookingWith(byCode("bathroom"), 0, List.of(1, 0, 0, 0), null, 0, NOW)));
    }

    // Java-only.
    @Test
    void breakdownJsonIsSnakeCase() {
        assertEquals(Serde.parse("{\"list_price\":52000,\"multi_discount\":0,\"discount\":5000,\"total\":47000,\"minutes\":120}"),
                Serde.tree(p(52_000, 0, 5_000, 47_000, 120)));
    }
}
