package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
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
 * The phone-quote price matrix (M2.6, migration 9151, behind feature.leads): every staff member reads it and quotes
 * from it; admins change rows, size bands, the shared condition/housing multipliers and the add-ons (plan 2.2,
 * business settings: admin ✓, staff read).
 */
@RestController
public class PriceMatrixRoutes {
    static final int MAX_TIERS = 20;
    static final BigDecimal MAX_MULTIPLIER = new BigDecimal("99.999");
    static final long MAX_PER_PYEONG = 10_000_000L;
    static final long MAX_ADDON_PRICE = 100_000_000L;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;

    public PriceMatrixRoutes(JdbcClient db, TransactionTemplate tx, Guard guard) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
    }

    private void requireOn() {
        if (!Features.on(db, Features.LEADS)) throw ApiError.notFound();
    }

    private List<Object> rows() {
        return Sql.on(db, """
                SELECT id, brand_id, region_code, inflow_source_id, service, price_per_pyeong, active FROM price_matrix
                 ORDER BY active DESC, service, region_code NULLS FIRST, brand_id NULLS FIRST, inflow_source_id NULLS FIRST""")
                .query((rs, n) -> (Object) Json.obj("id", rs.getLong(1), "brand_id", rs.getObject(2) == null ? null : rs.getLong(2),
                        "region_code", rs.getString(3), "inflow_source_id", rs.getObject(4) == null ? null : rs.getLong(4),
                        "service", rs.getString(5), "price_per_pyeong", rs.getLong(6), "active", rs.getBoolean(7)))
                .list().stream().map(r -> {
                    @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) r;
                    m.put("tiers", PriceMatrix.tiers(db, (Long) m.get("id")).stream()
                            .map(t -> Json.obj("max_pyeong", t.maxPyeong(), "multiplier", t.multiplier().toPlainString())).toList());
                    return (Object) m;
                }).toList();
    }

    /** Rows with their bands, the shared multipliers, the add-ons, and the brands, sources and regions to pick from. */
    @GetMapping("/v1/admin/price-matrix")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.staff(req);
        requireOn();
        return Http.json(200, Json.obj(
                "items", rows(),
                "adjustments", Sql.on(db, "SELECT kind, code, multiplier FROM price_adjustments ORDER BY kind, multiplier, code")
                        .query((rs, n) -> (Object) Json.obj("kind", rs.getString(1), "code", rs.getString(2), "multiplier", rs.getBigDecimal(3).toPlainString())).list(),
                "addons", Sql.on(db, "SELECT code, name, price, active FROM price_addons ORDER BY active DESC, code")
                        .query((rs, n) -> (Object) Json.obj("code", rs.getString(1), "name", rs.getString(2), "price", rs.getLong(3), "active", rs.getBoolean(4))).list(),
                "brands", named("SELECT id, name FROM brands WHERE active ORDER BY name"),
                "sources", named("SELECT id, name FROM inflow_sources WHERE active ORDER BY name"),
                "regions", Sql.on(db, "SELECT code, name FROM regions WHERE active ORDER BY sort, code")
                        .query((rs, n) -> (Object) Json.obj("code", rs.getString(1), "name", rs.getString(2))).list()));
    }

    private List<Object> named(String sql) {
        return Sql.on(db, sql).query((rs, n) -> (Object) Json.obj("id", rs.getLong(1), "name", rs.getString(2))).list();
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record TierInput(Integer maxPyeong, @Req BigDecimal multiplier) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record RowInput(Long brandId, String regionCode, Long inflowSourceId, @Req String service, @Req long pricePerPyeong, Boolean active,
                    List<TierInput> tiers) {}

    /** Shared condition/housing multipliers keep 3 decimals (NUMERIC(5,3)); size bands 6 (NUMERIC(9,6), migration 9151). */
    static final int ADJUSTMENT_SCALE = 3;
    static final int TIER_SCALE = 6;

    static void checkMultiplier(BigDecimal m, int scale) {
        if (m == null || m.signum() <= 0 || m.compareTo(MAX_MULTIPLIER) > 0 || m.stripTrailingZeros().scale() > scale) {
            throw ApiError.badRequest("invalid_multiplier");
        }
    }

    /** 400 with a code for a row no quote could use: bad service, price, multiplier, or two bands with one upper bound. */
    static void check(RowInput r) {
        if (r.service() == null || !r.service().matches("^[a-z0-9_]{1,40}$")) throw ApiError.badRequest("invalid_service");
        if (r.regionCode() != null && !r.regionCode().matches("^[a-z0-9_-]{1,40}$")) throw ApiError.badRequest("invalid_region");
        if (r.pricePerPyeong() <= 0 || r.pricePerPyeong() > MAX_PER_PYEONG) throw ApiError.badRequest("invalid_price");
        List<TierInput> tiers = r.tiers() == null ? List.of() : r.tiers();
        if (tiers.size() > MAX_TIERS) throw ApiError.badRequest("invalid_tiers");
        Set<Integer> bounds = new HashSet<>();
        for (TierInput t : tiers) {
            checkMultiplier(t.multiplier(), TIER_SCALE);
            if (t.maxPyeong() != null && t.maxPyeong() <= 0) throw ApiError.badRequest("invalid_tiers");
            if (!bounds.add(t.maxPyeong())) throw ApiError.badRequest("invalid_tiers");
        }
    }

    private void saveTiers(long id, RowInput r) {
        Sql.on(db, "DELETE FROM price_tiers WHERE matrix_id = $1", id).update();
        if (r.tiers() == null) return;
        for (TierInput t : r.tiers()) {
            Sql.on(db, "INSERT INTO price_tiers (matrix_id, max_pyeong, multiplier) VALUES ($1, $2, $3)", id, t.maxPyeong(), t.multiplier()).update();
        }
    }

    /** Runs a row write; the same combination twice is 409 price_row_exists, an unknown brand/region/source 400. */
    private long write(java.util.function.Supplier<Long> work) {
        try {
            return tx.execute(s -> work.get());
        } catch (DuplicateKeyException e) {
            throw ApiError.conflict("price_row_exists");
        } catch (DataIntegrityViolationException e) {
            throw ApiError.badRequest("invalid_reference");
        }
    }

    @PostMapping("/v1/admin/price-matrix")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        requireOn();
        RowInput r = StaffRoutes.strict(req, RowInput.class);
        check(r);
        long id = write(() -> {
            long created = Sql.on(db, """
                    INSERT INTO price_matrix (brand_id, region_code, inflow_source_id, service, price_per_pyeong, active)
                    VALUES ($1, $2, $3, $4, $5, $6) RETURNING id""",
                    r.brandId(), r.regionCode(), r.inflowSourceId(), r.service(), r.pricePerPyeong(), r.active() == null || r.active())
                    .query(Long.class).single();
            saveTiers(created, r);
            return created;
        });
        Ops.audit(db, "staff", a.id(), "price_matrix.create", Long.toString(id), Json.obj("price_per_pyeong", r.pricePerPyeong()));
        return Http.json(201, Json.obj("id", id, "items", rows()));
    }

    /** Replaces the row and its bands; {@code active: false} switches it off (rows are never deleted). */
    @PutMapping("/v1/admin/price-matrix/{id}")
    public ResponseEntity<byte[]> update(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        requireOn();
        // Parsed after the role check: a bound long answered 500 to any caller before it was refused.
        long id;
        try {
            id = Long.parseLong(idText);
        } catch (NumberFormatException e) {
            throw ApiError.notFound();
        }
        RowInput r = StaffRoutes.strict(req, RowInput.class);
        check(r);
        write(() -> {
            int n = Sql.on(db, """
                    UPDATE price_matrix SET brand_id = $2, region_code = $3, inflow_source_id = $4, service = $5, price_per_pyeong = $6,
                           active = $7, updated_at = now() WHERE id = $1""",
                    id, r.brandId(), r.regionCode(), r.inflowSourceId(), r.service(), r.pricePerPyeong(), r.active() == null || r.active()).update();
            if (n == 0) throw ApiError.notFound();
            saveTiers(id, r);
            return id;
        });
        Ops.audit(db, "staff", a.id(), "price_matrix.update", Long.toString(id), Json.obj("price_per_pyeong", r.pricePerPyeong(), "active", r.active()));
        return Http.json(200, Json.obj("id", id, "items", rows()));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record AdjustmentInput(@Req String kind, @Req String code, @Req BigDecimal multiplier) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record AddonInput(@Req String code, @Req String name, @Req long price, Boolean active) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record ExtrasInput(List<AdjustmentInput> adjustments, List<AddonInput> addons) {}

    /** Changes the multipliers of existing adjustment rows (an unknown one is 400) and saves add-ons by code. */
    @PutMapping("/v1/admin/price-extras")
    public ResponseEntity<byte[]> extras(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        requireOn();
        ExtrasInput in = StaffRoutes.strict(req, ExtrasInput.class);
        List<AdjustmentInput> adj = in.adjustments() == null ? List.of() : in.adjustments();
        List<AddonInput> addons = in.addons() == null ? List.of() : in.addons();
        adj.forEach(x -> checkMultiplier(x.multiplier(), ADJUSTMENT_SCALE));
        for (AddonInput x : addons) {
            if (x.code() == null || !x.code().matches("^[a-z0-9_]{1,40}$")) throw ApiError.badRequest("invalid_addon");
            if (LeadRoutes.text(x.name(), LeadRoutes.NAME_MAX, "invalid_addon") == null) throw ApiError.badRequest("invalid_addon");
            if (x.price() < 0 || x.price() > MAX_ADDON_PRICE) throw ApiError.badRequest("invalid_price");
        }
        tx.executeWithoutResult(s -> {
            for (AdjustmentInput x : adj) {
                int n = Sql.on(db, "UPDATE price_adjustments SET multiplier = $3, updated_at = now() WHERE kind = $1 AND code = $2",
                        x.kind(), x.code(), x.multiplier()).update();
                if (n == 0) throw ApiError.badRequest("unknown_adjustment");
            }
            for (AddonInput x : addons) {
                Sql.on(db, """
                        INSERT INTO price_addons (code, name, price, active) VALUES ($1, $2, $3, $4)
                        ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, price = EXCLUDED.price, active = EXCLUDED.active, updated_at = now()""",
                        x.code(), x.name().strip(), x.price(), x.active() == null || x.active()).update();
            }
        });
        Ops.audit(db, "staff", a.id(), "price_matrix.extras", "price_extras", Json.obj("adjustments", adj.size(), "addons", addons.size()));
        return list(req);
    }

    /**
     * {@code ?pyeong= &service= &region_code= &brand_id= &source_id= &condition= &housing= &addons=a,b}: the breakdown a
     * counselor reads out as {@code {quote}}, null when no active row matches.
     */
    @GetMapping("/v1/admin/price-matrix/quote")
    public ResponseEntity<byte[]> quote(HttpServletRequest req) {
        guard.staff(req);
        requireOn();
        Query q = Query.parse(req.getQueryString());
        int pyeong;
        try {
            pyeong = Integer.parseInt(q.opt("pyeong").orElse(""));
        } catch (NumberFormatException e) {
            throw ApiError.badRequest("invalid_area");
        }
        List<String> addons = q.opt("addons").filter(s -> !s.isBlank()).map(s -> List.of(s.split(","))).orElse(List.of());
        PriceMatrix.Ask ask = new PriceMatrix.Ask(q.optI64("brand_id").orElse(null), q.opt("region_code").orElse(null),
                q.optI64("source_id").orElse(null), q.opt("service").orElse(PriceMatrix.DEFAULT_SERVICE), pyeong,
                q.opt("condition").orElse(null), q.opt("housing").orElse(null), addons);
        return Http.json(200, Json.obj("quote", PriceMatrix.quote(db, ask).map(PriceMatrix.Quote::json).orElse(null)));
    }
}
