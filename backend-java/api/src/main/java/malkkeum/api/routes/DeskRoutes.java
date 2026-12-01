package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The counselor desk's own routes (M4.3, staff rank, behind feature.call_desk): who is signed in and their keyphones,
 * the pick lists, the phone quote, the booking board, the program heartbeat, and the Centrex password of the caller's
 * own keyphone, every hand-out logged (plan §2.3: own desk only, logged per delivery; admins and the developer never
 * read it back). Shapes are counselor's DTOs in snake_case.
 */
@RestController
public class DeskRoutes {
    static final int TAG_MAX = 20;
    static final int TAGS_MAX = 30;
    static final int USER_AGENT_MAX = 300;

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;

    public DeskRoutes(JdbcClient db, Config cfg, Guard guard) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
    }

    /** Staff rank first (lower ranks get 403 whatever the switch), then the switch: off answers 404 as M4.1 does. */
    Auth.Caller staff(HttpServletRequest req) {
        Auth.Caller a = guard.staff(req);
        if (!Features.on(db, Features.CALL_DESK)) throw ApiError.notFound();
        return a;
    }

    static long pathId(String text) {
        try {
            long id = Long.parseLong(text);
            if (id > 0) return id;
        } catch (NumberFormatException e) {
            // falls through to 404
        }
        throw ApiError.notFound();
    }

    private Object json(String sql, Object... args) { return SerdeJson.parse(Sql.on(db, sql, args).query(String.class).single()); }

    /** The caller's active keyphone {@code id}; any other is 404 (a desk only ever acts on its own seat). */
    static long ownPhone(JdbcClient db, Auth.Caller a, String idText) {
        long id = pathId(idText);
        if (Sql.on(db, "SELECT count(*) FROM desk_phones WHERE id = $1 AND staff_id = $2 AND active", id, a.id()).query(Long.class).single() == 0) {
            throw ApiError.notFound();
        }
        return id;
    }

    // ------------------------------------------------------------------ who and lists

    @GetMapping("/v1/desk/me")
    public ResponseEntity<byte[]> me(HttpServletRequest req) {
        Auth.Caller a = staff(req);
        return Http.json(200, json("""
                SELECT jsonb_build_object('id', s.id, 'login_id', s.email, 'name', s.name, 'role', CASE WHEN s.role = 'admin' THEN 'ADMIN' ELSE 'AGENT' END,
                         'phones', (SELECT COALESCE(jsonb_agg(jsonb_build_object('id', p.id, 'number070', p.number, 'exten', p.exten, 'label', p.label) ORDER BY p.id), '[]'::jsonb)
                                      FROM desk_phones p WHERE p.staff_id = s.id AND p.active))::text
                  FROM staff s WHERE s.id = $1""", a.id()));
    }

    /** Everyone who may have answered a call: active first, then by name (the answered-by picker). */
    @GetMapping("/v1/desk/users")
    public ResponseEntity<byte[]> users(HttpServletRequest req) {
        staff(req);
        return Http.json(200, json("""
                SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'name', name, 'active', active) ORDER BY active DESC, name, id), '[]'::jsonb)::text FROM staff"""));
    }

    @GetMapping("/v1/desk/brands")
    public ResponseEntity<byte[]> brands(HttpServletRequest req) {
        staff(req);
        return Http.json(200, json("SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'name', name) ORDER BY name, id), '[]'::jsonb)::text FROM brands WHERE active"));
    }

    @GetMapping("/v1/desk/regions")
    public ResponseEntity<byte[]> regions(HttpServletRequest req) {
        staff(req);
        return Http.json(200, json("SELECT COALESCE(jsonb_agg(jsonb_build_object('id', code, 'name', name) ORDER BY sort, name), '[]'::jsonb)::text FROM regions WHERE active"));
    }

    @GetMapping("/v1/desk/inflow-sources")
    public ResponseEntity<byte[]> inflowSources(HttpServletRequest req) {
        staff(req);
        return Http.json(200, json("SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'name', name) ORDER BY name, id), '[]'::jsonb)::text FROM inflow_sources WHERE active"));
    }

    private static final String TAGS_SQL = "SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'name', name) ORDER BY sort, id), '[]'::jsonb)::text FROM call_quick_tags";

    @GetMapping("/v1/desk/quick-tags")
    public ResponseEntity<byte[]> quickTags(HttpServletRequest req) {
        staff(req);
        return Http.json(200, json(TAGS_SQL));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record TagsInput(List<String> names) {}

    /** Admins replace the memo quick tags in one go (order = the list's); a name kept keeps its id. */
    @PutMapping("/v1/admin/call-desk/quick-tags")
    public ResponseEntity<byte[]> setQuickTags(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        if (!Features.on(db, Features.CALL_DESK)) throw ApiError.notFound();
        TagsInput in = StaffRoutes.strict(req, TagsInput.class);
        List<String> names = new ArrayList<>();
        for (String raw : in.names() == null ? List.<String>of() : in.names()) {
            String n = raw == null ? "" : raw.strip();
            if (n.isEmpty() || n.codePointCount(0, n.length()) > TAG_MAX) throw ApiError.badRequest("invalid_tag");
            if (!names.contains(n)) names.add(n);
        }
        if (names.size() > TAGS_MAX) throw ApiError.badRequest("too_many_tags");
        Sql.on(db, "DELETE FROM call_quick_tags WHERE NOT (name = ANY($1::text[]))", (Object) names.toArray(String[]::new)).update();
        for (int i = 0; i < names.size(); i++) {
            Sql.on(db, "INSERT INTO call_quick_tags (name, sort) VALUES ($1, $2) ON CONFLICT (name) DO UPDATE SET sort = EXCLUDED.sort", names.get(i), i + 1).update();
        }
        Ops.audit(db, a.role().asStr(), a.id(), "call_desk.quick_tags", "call_quick_tags", Json.obj("count", names.size()));
        return Http.json(200, json(TAGS_SQL));
    }

    // ------------------------------------------------------------------ quote

    static final Map<String, String> CONDITIONS = Map.of("NEW_BUILD", "new", "OCCUPIED", "occupied");
    static final Map<String, String> CONDITION_LABELS = Map.of("NEW_BUILD", "신축 입주", "OCCUPIED", "거주 중 · 이사 청소");
    static final Map<String, String> HOUSING = Map.of("APARTMENT", "apartment", "VILLA", "villa", "DETACHED_HOUSE", "detached", "COMMERCIAL", "commercial");
    static final Map<String, String> HOUSING_LABELS = Map.of("APARTMENT", "아파트", "VILLA", "빌라 · 연립", "DETACHED_HOUSE", "단독주택", "COMMERCIAL", "상가 · 사무실");

    private record Combo(long brandId, String brandName, Long sourceId, String sourceName) {}

    /**
     * Counselor's quote over price_matrix ({@link PriceMatrix}): the breakdown for the chosen brand, region and inflow
     * source, plus the same size and conditions priced for every other brand and source with a row in that region.
     */
    @GetMapping("/v1/desk/quote")
    public ResponseEntity<byte[]> quote(HttpServletRequest req) {
        staff(req);
        Query q = Query.parse(req.getQueryString());
        long brandId = q.optI64("brand_id").orElseThrow(() -> ApiError.badRequest("brand_required"));
        String region = q.opt("region_id").orElseThrow(() -> ApiError.badRequest("region_required"));
        Long sourceId = q.optI64("inflow_source_id").orElse(null);
        int pyeong;
        try {
            pyeong = Integer.parseInt(q.opt("pyeong").orElse(""));
        } catch (NumberFormatException e) {
            throw ApiError.badRequest("invalid_area");
        }
        String condition = q.opt("condition").orElse("");
        String housing = q.opt("housing_type").orElse("");
        if (!CONDITIONS.containsKey(condition)) throw ApiError.badRequest("invalid_condition");
        if (!HOUSING.containsKey(housing)) throw ApiError.badRequest("invalid_housing");
        String brandName = Sql.on(db, "SELECT name FROM brands WHERE id = $1", brandId).query(String.class).optional().orElseThrow(() -> ApiError.badRequest("brand_not_found"));
        String regionName = Sql.on(db, "SELECT name FROM regions WHERE code = $1", region).query(String.class).optional().orElseThrow(() -> ApiError.badRequest("region_not_found"));
        String sourceName = sourceId == null ? null
                : Sql.on(db, "SELECT name FROM inflow_sources WHERE id = $1", sourceId).query(String.class).optional().orElseThrow(() -> ApiError.badRequest("inflow_source_not_found"));
        PriceMatrix.Ask ask = new PriceMatrix.Ask(brandId, region, sourceId, PriceMatrix.DEFAULT_SERVICE, pyeong, CONDITIONS.get(condition), HOUSING.get(housing), List.of());
        Optional<PriceMatrix.Quote> chosen = PriceMatrix.quote(db, ask);
        Object breakdown = chosen.map(r -> Json.obj("brand_id", brandId, "brand_name", brandName, "region_id", region, "region_name", regionName,
                "inflow_source_id", sourceId, "inflow_source_name", sourceName, "price_per_pyeong", r.perPyeong(),
                "tier_max_pyeong", tierMax(r.matrixId(), pyeong), "tier_multiplier", r.tierMultiplier().doubleValue(),
                "tier_price_per_pyeong", r.tierPerPyeong(), "area_amount", r.areaAmount(), "condition", condition,
                "condition_label", CONDITION_LABELS.get(condition), "condition_multiplier", r.condition().doubleValue(), "housing_type", housing,
                "housing_type_label", HOUSING_LABELS.get(housing), "housing_type_multiplier", r.housing().doubleValue(), "total", r.total(),
                "range_min", r.low(), "range_max", r.high())).orElse(null);
        List<Object> matrix = new ArrayList<>();
        for (Combo c : combos(region)) {
            PriceMatrix.quote(db, new PriceMatrix.Ask(c.brandId(), region, c.sourceId(), PriceMatrix.DEFAULT_SERVICE, pyeong, CONDITIONS.get(condition),
                    HOUSING.get(housing), List.of())).ifPresent(r -> matrix.add(Json.obj("brand_id", c.brandId(), "brand_name", c.brandName(),
                    "inflow_source_id", c.sourceId(), "inflow_source_name", c.sourceName(), "price_per_pyeong", r.perPyeong(),
                    "tier_price_per_pyeong", r.tierPerPyeong(), "total", r.total(),
                    "current", c.brandId() == brandId && java.util.Objects.equals(c.sourceId(), sourceId))));
        }
        return Http.json(200, Json.obj("brand_id", brandId, "region_id", region, "inflow_source_id", sourceId, "pyeong", pyeong,
                "condition", condition, "housing_type", housing, "quote", breakdown,
                "unavailable_code", breakdown == null ? "PRICE_POLICY_NOT_FOUND" : null,
                "unavailable_message", breakdown == null ? "이 조합의 가격 정책이 없어요" : null, "matrix", matrix));
    }

    /** The upper size of the band the size fell in, null for the open top band (or no bands). */
    private Integer tierMax(long matrixId, int pyeong) {
        List<Integer> max = Sql.on(db, "SELECT max_pyeong FROM price_tiers WHERE matrix_id = $1 AND max_pyeong >= $2 ORDER BY max_pyeong LIMIT 1", matrixId, pyeong)
                .query(Integer.class).list();
        return max.isEmpty() ? null : max.get(0);
    }

    /** Brand x source pairs with an active row in this region (or region-open), active masters only, by name. */
    private List<Combo> combos(String region) {
        return Sql.on(db, """
                SELECT DISTINCT b.id, b.name, s.id, s.name FROM price_matrix m JOIN brands b ON b.id = m.brand_id AND b.active
                  LEFT JOIN inflow_sources s ON s.id = m.inflow_source_id
                 WHERE m.active AND m.service = $2 AND (m.region_code IS NULL OR m.region_code = $1) AND (m.inflow_source_id IS NULL OR s.active)
                 ORDER BY b.name, b.id, s.name NULLS FIRST""", region, PriceMatrix.DEFAULT_SERVICE)
                .query((rs, n) -> new Combo(rs.getLong(1), rs.getString(2), (Long) rs.getObject(3), rs.getString(4))).list();
    }

    // ------------------------------------------------------------------ booking board

    /** Bookings each staff member took by phone today and this month (Korea calendar); since = the first such booking. */
    @GetMapping("/v1/desk/booking-board")
    public ResponseEntity<byte[]> bookingBoard(HttpServletRequest req) {
        staff(req);
        return Http.json(200, json("""
                WITH d AS (SELECT (now() AT TIME ZONE 'Asia/Seoul')::date AS today),
                     b AS (SELECT created_by_staff AS staff, (created_at AT TIME ZONE 'Asia/Seoul')::date AS day FROM bookings
                            WHERE created_by_staff IS NOT NULL AND status <> -1)
                SELECT jsonb_build_object('today', d.today, 'month_from', date_trunc('month', d.today)::date,
                         'since', (SELECT min(day) FROM b),
                         'agents', CASE WHEN NOT EXISTS (SELECT 1 FROM b) THEN '[]'::jsonb ELSE (
                             SELECT COALESCE(jsonb_agg(jsonb_build_object('user_id', s.id, 'user_name', s.name, 'today', x.today, 'month', x.month)
                                      ORDER BY x.month DESC, x.today DESC, s.name), '[]'::jsonb)
                               FROM staff s CROSS JOIN LATERAL (SELECT count(*) FILTER (WHERE b.day = d.today) AS today,
                                                                       count(*) FILTER (WHERE b.day >= date_trunc('month', d.today)::date) AS month
                                                                  FROM b WHERE b.staff = s.id) x
                              WHERE s.active) END)::text FROM d"""));
    }

    // ------------------------------------------------------------------ program heartbeat and Centrex password

    /** The desk program on this seat is running (every minute; the console shows it offline after three). */
    @PutMapping("/v1/desk/phones/{id}/program")
    public ResponseEntity<byte[]> programUp(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = staff(req);
        long id = ownPhone(db, a, idText);
        Sql.on(db, "UPDATE desk_phones SET program_seen_at = now(), program_connected_at = COALESCE(program_connected_at, now()) WHERE id = $1", id).update();
        return Http.json(200, Json.obj());
    }

    @DeleteMapping("/v1/desk/phones/{id}/program")
    public ResponseEntity<byte[]> programDown(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = staff(req);
        long id = ownPhone(db, a, idText);
        Sql.on(db, "UPDATE desk_phones SET program_seen_at = NULL WHERE id = $1", id).update();
        return Http.json(200, Json.obj());
    }

    /**
     * The Centrex web password of the caller's own keyphone, for the desk program to log the keyphone in (the vendor
     * OCX needs it in plain text). Only the consultant the phone is assigned to gets it: admins and the developer
     * only ever write it (plan 2.3), even on a phone they assigned to themselves. Each hand-out is logged with the
     * asking PC's address and audited. No password set: 409 centrex_password_unset.
     */
    @GetMapping("/v1/desk/phones/{id}/centrex-login")
    public ResponseEntity<byte[]> centrexLogin(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = staff(req);
        if (a.role() != Auth.Role.STAFF_CONSULTANT) throw ApiError.notFound();
        long id = ownPhone(db, a, idText);
        Object[] row = Sql.on(db, "SELECT number, centrex_pass_enc FROM desk_phones WHERE id = $1", id)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2)}).single();
        if (row[1] == null) throw ApiError.conflict("centrex_password_unset");
        String password = Crypto.decrypt(cfg.dataKey(), Crypto.Aad.DESK_PHONE_PASSWORD, (String) row[1])
                .orElseThrow(() -> ApiError.internal("centrex password unreadable", null));
        String agent = req.getHeader("user-agent") == null ? "" : req.getHeader("user-agent");
        if (agent.length() > USER_AGENT_MAX) agent = agent.substring(0, USER_AGENT_MAX);
        Sql.on(db, "INSERT INTO desk_password_deliveries (phone_id, phone_number, staff_id, ip, user_agent) VALUES ($1, $2, $3, $4, $5)",
                id, row[0], a.id(), guard.ip(req).toString(), agent).update();
        Ops.audit(db, a.role().asStr(), a.id(), "call_desk.centrex_password_delivered", Long.toString(id), Map.of());
        return Http.json(200, Json.obj("number070", row[0], "password", password));
    }

    /** {@code ?phone_id=}: the newest 200 hand-outs of Centrex passwords to desks (admin and developer). */
    @GetMapping("/v1/admin/call-desk/password-deliveries")
    public ResponseEntity<byte[]> deliveries(HttpServletRequest req) {
        guard.admin(req);
        if (!Features.on(db, Features.CALL_DESK)) throw ApiError.notFound();
        Long phone = Query.parse(req.getQueryString()).optI64("phone_id").orElse(null);
        return Http.json(200, Json.obj("items", json("""
                SELECT COALESCE(jsonb_agg(x.j ORDER BY x.id DESC), '[]'::jsonb)::text FROM (
                  SELECT d.id, jsonb_build_object('id', d.id, 'phone_id', d.phone_id, 'phone_number', d.phone_number, 'staff_id', d.staff_id,
                           'staff_name', s.name, 'ip', d.ip, 'user_agent', d.user_agent, 'delivered_at', d.delivered_at) AS j
                    FROM desk_password_deliveries d LEFT JOIN staff s ON s.id = d.staff_id
                   WHERE ($1::bigint IS NULL OR d.phone_id = $1) ORDER BY d.id DESC LIMIT 200) x""", phone)));
    }
}
