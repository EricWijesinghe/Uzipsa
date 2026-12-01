package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import malkkeum.api.core.ApiError;
import malkkeum.api.routes.PriceMatrix.Addon;
import malkkeum.api.routes.PriceMatrix.Ask;
import malkkeum.api.routes.PriceMatrix.Quote;
import malkkeum.api.routes.PriceMatrix.Tier;
import org.junit.jupiter.api.Test;

/** The estimator, with counselor's QuoteCalculatorTest cases (same seed multipliers, same won amounts). */
class PriceMatrixTest {
    private static final BigDecimal ONE = BigDecimal.ONE;

    private static Tier tier(Integer max, String m) { return new Tier(max, new BigDecimal(m)); }

    private static Quote quote(long perPyeong, List<Tier> tiers, int pyeong, String cond, String housing, List<Addon> addons) {
        return PriceMatrix.compute(1, perPyeong, tiers, pyeong, new BigDecimal(cond), new BigDecimal(housing), addons);
    }

    @Test
    void plannerExample() {
        Quote q = quote(14000, List.of(tier(30, "1.00"), tier(50, "0.93"), tier(null, "0.87")), 32, "1.000", "1.000", List.of());
        assertEquals(13020, q.tierPerPyeong());
        assertEquals(416640, q.areaAmount());
        assertEquals(416640, q.total());
        assertEquals(395808, q.low());
        assertEquals(449971, q.high());
    }

    @Test
    void upperBoundIsInclusiveAndBandsMayComeInAnyOrder() {
        List<Tier> tiers = List.of(tier(null, "1.000"), tier(10, "2.000"));
        assertEquals(22000, quote(11000, tiers, 8, "1", "1", List.of()).tierPerPyeong());
        assertEquals(176000, quote(11000, tiers, 8, "1", "1", List.of()).total());
        assertEquals(22000, quote(11000, tiers, 10, "1", "1", List.of()).tierPerPyeong());
        assertEquals(11000, quote(11000, tiers, 11, "1", "1", List.of()).tierPerPyeong());
    }

    @Test
    void adjustmentsApplyAfterTheAreaAmount() {
        Quote q = quote(11000, List.of(tier(10, "2.000"), tier(null, "1.000")), 8, "1.150", "1.050", List.of());
        assertEquals(212520, q.total());
        assertEquals(201894, q.low());
        assertEquals(229522, q.high());
    }

    @Test
    void perPyeongPriceIsRoundedBeforeTheSize() {
        Quote q = quote(11001, List.of(tier(null, "0.933")), 8, "1", "1", List.of());
        assertEquals(10264, q.tierPerPyeong());
        assertEquals(82112, q.total(), "rounding only at the end would give 82,111");
    }

    @Test
    void noBandCoveringTheSizeOrNoBandsAtAllPricesAtOne() {
        assertEquals(ONE, PriceMatrix.tierFor(List.of(), 40));
        assertEquals(ONE, PriceMatrix.tierFor(List.of(tier(30, "0.900")), 31));
        assertEquals(new BigDecimal("0.900"), PriceMatrix.tierFor(List.of(tier(30, "0.900")), 30));
    }

    @Test
    void addonsAreAddedAfterTheMultipliersAndTheRangeCoversThem() {
        Quote q = quote(11000, List.of(), 10, "1.150", "1.000", List.of(new Addon("balcony", "베란다", 30000), new Addon("window", "창틀", 20000)));
        assertEquals(110000, q.areaAmount());
        assertEquals(126500 + 50000, q.total());
        assertEquals(167675, q.low());
        assertEquals(190620, q.high());
    }

    @Test
    void askChecksEveryField() {
        assertDoesNotThrow(() -> PriceMatrix.check(new Ask(null, "gwangju", null, "move_in", 32, "occupied", "villa", List.of("a"))));
        assertEquals("invalid_area", code(new Ask(null, null, null, "move_in", 0, null, null, null)));
        assertEquals("invalid_area", code(new Ask(null, null, null, "move_in", 1001, null, null, null)));
        assertEquals("invalid_service", code(new Ask(null, null, null, "Move In", 10, null, null, null)));
        assertEquals("invalid_region", code(new Ask(null, "광주", null, "move_in", 10, null, null, null)));
        assertEquals("invalid_condition", code(new Ask(null, null, null, "move_in", 10, "NEW_BUILD", null, null)));
        assertEquals("invalid_housing", code(new Ask(null, null, null, "move_in", 10, null, "castle", null)));
        assertEquals("invalid_addons", code(new Ask(null, null, null, "move_in", 10, null, null, java.util.Collections.nCopies(21, "a"))));
    }

    @Test
    void aBandImportedAsItsOwnPriceComesBackToTheWon() {
        // brain keeps an absolute price per band; M7 imports it as band / row price at six decimals (migration 9151).
        for (long row : new long[] {9000, 15000, 33333, 120000, 999999}) {
            for (long band = 1000; band <= 300000; band += 997) {
                BigDecimal m = BigDecimal.valueOf(band).divide(BigDecimal.valueOf(row), 6, RoundingMode.HALF_UP);
                assertEquals(band, quote(row, List.of(new Tier(null, m)), 1, "1", "1", List.of()).tierPerPyeong(), row + " -> " + band);
            }
        }
    }

    @Test
    void bandsTakeSixDecimalsTheSharedMultipliersThree() {
        PriceMatrixRoutes.TierInput t = new PriceMatrixRoutes.TierInput(null, new BigDecimal("0.933333"));
        assertDoesNotThrow(() -> PriceMatrixRoutes.check(new PriceMatrixRoutes.RowInput(null, null, null, "move_in", 15000, null, List.of(t))));
        PriceMatrixRoutes.TierInput seven = new PriceMatrixRoutes.TierInput(null, new BigDecimal("0.9333333"));
        assertEquals("invalid_multiplier", assertThrows(ApiError.class,
                () -> PriceMatrixRoutes.check(new PriceMatrixRoutes.RowInput(null, null, null, "move_in", 15000, null, List.of(seven)))).code());
        assertEquals("invalid_multiplier", assertThrows(ApiError.class,
                () -> PriceMatrixRoutes.checkMultiplier(new BigDecimal("1.1505"), PriceMatrixRoutes.ADJUSTMENT_SCALE)).code());
    }

    private static String code(Ask ask) { return assertThrows(ApiError.class, () -> PriceMatrix.check(ask)).code(); }
}
