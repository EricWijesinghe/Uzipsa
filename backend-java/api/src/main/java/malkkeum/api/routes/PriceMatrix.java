package malkkeum.api.routes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The phone-quote estimator over {@code price_matrix} (migration 9151): counselor's QuoteCalculator with brain's
 * fixed-price add-ons. The size-band price per pyeong is rounded to whole won before it is multiplied by the size, so
 * the amount equals what a counselor says ("평당 22,000원 × 8평"); condition and housing multipliers apply after, then
 * the add-ons. The ± range (−5 % / +8 %, counselor's quote.range-*) is worked out from the rounded total.
 */
public final class PriceMatrix {
    static final BigDecimal RANGE_LOW = new BigDecimal("0.05");
    static final BigDecimal RANGE_HIGH = new BigDecimal("0.08");
    static final int MAX_PYEONG = 1000;
    static final int MAX_ADDONS = 20;
    static final String DEFAULT_SERVICE = "move_in";
    static final List<String> CONDITIONS = List.of("new", "old", "occupied");
    static final List<String> HOUSING = List.of("apartment", "villa", "detached", "commercial");

    private PriceMatrix() {}

    record Tier(Integer maxPyeong, BigDecimal multiplier) {}

    /** One addon as the quote used it, kept on a lead so a later price change does not rewrite it. */
    record Addon(String code, String name, long price) {
        Map<String, Object> json() { return Json.obj("code", code, "name", name, "price", price); }
    }

    record Quote(long matrixId, long perPyeong, BigDecimal tierMultiplier, long tierPerPyeong, int pyeong, long areaAmount,
                 BigDecimal condition, BigDecimal housing, List<Addon> addons, long total, long low, long high) {
        Map<String, Object> json() {
            return Json.obj("matrix_id", matrixId, "price_per_pyeong", perPyeong, "tier_multiplier", tierMultiplier.toPlainString(),
                    "tier_price_per_pyeong", tierPerPyeong, "pyeong", pyeong, "area_amount", areaAmount,
                    "condition_multiplier", condition.toPlainString(), "housing_multiplier", housing.toPlainString(),
                    "addons", addons.stream().map(Addon::json).toList(), "total", total, "low", low, "high", high);
        }
    }

    /** What to price. Null dimensions match only rows that leave them open; null condition/housing count as 1.000. */
    record Ask(Long brandId, String regionCode, Long sourceId, String service, int pyeong, String condition, String housing, List<String> addons) {}

    /** The first band (ascending, open band last) whose inclusive upper bound covers the size; none covers it: 1.000. */
    static BigDecimal tierFor(List<Tier> tiers, int pyeong) {
        List<Tier> sorted = new ArrayList<>(tiers);
        sorted.sort((a, b) -> a.maxPyeong() == null ? 1 : b.maxPyeong() == null ? -1 : Integer.compare(a.maxPyeong(), b.maxPyeong()));
        for (Tier t : sorted) if (t.maxPyeong() == null || pyeong <= t.maxPyeong()) return t.multiplier();
        return BigDecimal.ONE;
    }

    static Quote compute(long matrixId, long perPyeong, List<Tier> tiers, int pyeong, BigDecimal condition, BigDecimal housing, List<Addon> addons) {
        BigDecimal tier = tierFor(tiers, pyeong);
        long tierPerPyeong = won(BigDecimal.valueOf(perPyeong).multiply(tier));
        long area = Math.multiplyExact(tierPerPyeong, pyeong);
        long extras = addons.stream().mapToLong(Addon::price).sum();
        long total = Math.addExact(won(BigDecimal.valueOf(area).multiply(condition).multiply(housing)), extras);
        return new Quote(matrixId, perPyeong, tier, tierPerPyeong, pyeong, area, condition, housing, addons, total,
                won(BigDecimal.valueOf(total).multiply(BigDecimal.ONE.subtract(RANGE_LOW))),
                won(BigDecimal.valueOf(total).multiply(BigDecimal.ONE.add(RANGE_HIGH))));
    }

    static long won(BigDecimal amount) { return amount.setScale(0, RoundingMode.HALF_UP).longValueExact(); }

    /** 400 with a code when a field of the ask is out of range; the matrix lookup itself never fails. */
    static void check(Ask ask) {
        if (ask.pyeong() < 1 || ask.pyeong() > MAX_PYEONG) throw ApiError.badRequest("invalid_area");
        if (ask.service() == null || !ask.service().matches("^[a-z0-9_]{1,40}$")) throw ApiError.badRequest("invalid_service");
        if (ask.regionCode() != null && !ask.regionCode().matches("^[a-z0-9_-]{1,40}$")) throw ApiError.badRequest("invalid_region");
        if (ask.condition() != null && !CONDITIONS.contains(ask.condition())) throw ApiError.badRequest("invalid_condition");
        if (ask.housing() != null && !HOUSING.contains(ask.housing())) throw ApiError.badRequest("invalid_housing");
        if (ask.addons() != null && ask.addons().size() > MAX_ADDONS) throw ApiError.badRequest("invalid_addons");
    }

    /** The active add-ons asked for, in the order asked; an unknown or switched-off code is 400 unknown_addon. */
    static List<Addon> addons(JdbcClient db, List<String> codes) {
        if (codes == null || codes.isEmpty()) return List.of();
        List<Addon> out = new ArrayList<>();
        for (String code : codes.stream().distinct().toList()) {
            out.add(Sql.on(db, "SELECT code, name, price FROM price_addons WHERE code = $1 AND active", code)
                    .query((rs, n) -> new Addon(rs.getString(1), rs.getString(2), rs.getLong(3))).optional()
                    .orElseThrow(() -> ApiError.badRequest("unknown_addon")));
        }
        return out;
    }

    static BigDecimal adjustment(JdbcClient db, String kind, String code) {
        if (code == null) return BigDecimal.ONE;
        return Sql.on(db, "SELECT multiplier FROM price_adjustments WHERE kind = $1 AND code = $2", kind, code)
                .query(BigDecimal.class).optional().orElse(BigDecimal.ONE);
    }

    static List<Tier> tiers(JdbcClient db, long matrixId) {
        return Sql.on(db, "SELECT max_pyeong, multiplier FROM price_tiers WHERE matrix_id = $1 ORDER BY max_pyeong NULLS LAST", matrixId)
                .query((rs, n) -> new Tier((Integer) rs.getObject(1), rs.getBigDecimal(2))).list();
    }

    /** The quote from the most specific active row (region, then brand, then source), or empty when no row matches. */
    static Optional<Quote> quote(JdbcClient db, Ask ask) {
        check(ask);
        List<Addon> extras = addons(db, ask.addons());
        Optional<long[]> row = Sql.on(db, """
                SELECT id, price_per_pyeong FROM price_matrix
                 WHERE active AND service = $4
                   AND (brand_id IS NULL OR brand_id = $1::bigint)
                   AND (region_code IS NULL OR region_code = $2::text)
                   AND (inflow_source_id IS NULL OR inflow_source_id = $3::bigint)
                 ORDER BY (region_code IS NOT NULL) DESC, (brand_id IS NOT NULL) DESC, (inflow_source_id IS NOT NULL) DESC
                 LIMIT 1""", ask.brandId(), ask.regionCode(), ask.sourceId(), ask.service())
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).optional();
        return row.map(r -> compute(r[0], r[1], tiers(db, r[0]), ask.pyeong(), adjustment(db, "condition", ask.condition()),
                adjustment(db, "housing", ask.housing()), extras));
    }
}
