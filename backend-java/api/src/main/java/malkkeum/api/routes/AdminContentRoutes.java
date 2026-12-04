package malkkeum.api.routes;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.StepUp;
import malkkeum.api.uploads.Uploads;
import malkkeum.domain.CodeError;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import malkkeum.domain.cancelpolicy.CancelPolicy;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.coupon.Coupon;
import malkkeum.domain.peak.Peak;
import malkkeum.domain.quality.Quality;
import malkkeum.domain.quote.Quote;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Console content: services, slot capacity, quote formula, peak pricing, quality thresholds, cancel policy, coupons,
 * content items, customers, partners and settlements. rust: routes/admin_content.rs (the staff routes are in
 * StaffRoutes; payouts belong to the payout routes).
 */
@RestController
public class AdminContentRoutes {
    static final long LIST_LIMIT = 200;
    static final List<String> CONTENT_KINDS = List.of("notice", "tip", "faq", "banner", "legal", "news");
    static final List<String> PRO_STATUSES = List.of("pending", "verified", "suspended");
    static final int MAX_FEE_BPS = 5_000;
    static final long FULL_BPS = 10_000;
    static final int MAX_HOUR = 24;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Notify notify;

    public AdminContentRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Notify notify) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.notify = notify;
    }

    private static Object json(Object domainValue) { return SerdeJson.parse(Serde.MAPPER.writeValueAsString(domainValue)); }

    private static <T> T body(HttpServletRequest req, Class<T> type) {
        Body.Parsed p = Body.struct(req, type);
        T v = Body.bind(p.node(), type);
        p.end();
        return v;
    }

    private ResponseEntity<byte[]> passthrough(String sql, Object... args) {
        return Http.json(200, SerdeJson.parse(Sql.on(db, sql, args).query(String.class).single()));
    }

    // ------------------------------------------------------------------ services

    @GetMapping("/v1/admin/services")
    public ResponseEntity<byte[]> listServices(HttpServletRequest req) {
        guard.staff(req);
        return passthrough("SELECT COALESCE(jsonb_agg(to_jsonb(x) ORDER BY x.sort_order), '[]') FROM (SELECT code, pricing, needs_preparation, max_pyeong, content, active, sort_order FROM services) x");
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ServiceUpdate(@Req Catalog.Pricing pricing, @Req boolean needsPreparation, Short maxPyeong, @JsonProperty(required = true) JsonNode content,
                         @Req boolean active, @Req int sortOrder) {}

    /** Prices must be positive and every unit complete; content must be a JSON object. */
    static boolean validService(Catalog.Pricing pricing, JsonNode content) {
        boolean prices = switch (pricing) {
            case Catalog.Pricing.Fixed f -> validPriceAndMinutes(f.price().value(), f.minutes());
            case Catalog.Pricing.Unit u -> validUnits(u.units());
            case Catalog.Pricing.Counts c -> validUnits(c.units()) && (c.maxEach() == null || (c.maxEach() >= 1 && c.maxEach() <= Catalog.MAX_COUNT))
                    && c.multiDiscountBps() >= 0 && c.multiDiscountBps() <= FULL_BPS;
            case Catalog.Pricing.Quote q -> true;
        };
        return prices && content != null && content.isObject();
    }

    /** Bounded so that counts totals cannot overflow money or minutes. */
    static boolean validPriceAndMinutes(long price, long minutes) {
        return price >= 1 && price <= Catalog.MAX_UNIT_PRICE && minutes >= 1 && minutes <= Catalog.MAX_UNIT_MINUTES;
    }

    static boolean validUnits(List<Catalog.UnitOption> units) {
        return !units.isEmpty() && units.stream().allMatch(x -> validPriceAndMinutes(x.price().value(), x.minutes()));
    }

    /** Lowercase ASCII, starts with a letter, 2 to 40 characters: the key bookings and prices refer to. */
    static boolean validServiceCode(String code) {
        return code.length() >= 2 && code.length() <= 40 && code.charAt(0) >= 'a' && code.charAt(0) <= 'z'
                && code.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_');
    }

    private static Object contentValue(JsonNode n) { return SerdeJson.parse(n.toString()); }

    /** Content as sent, its {@code icon} (a bundled key or the office's own picture) checked and kept in stored form; "" clears it. */
    private Map<String, Object> serviceContent(JsonNode content) {
        @SuppressWarnings("unchecked")
        Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) contentValue(content));
        Object icon = m.get("icon");
        if (icon == null || "".equals(icon)) m.remove("icon");
        else if (icon instanceof String v) m.put("icon", ServiceIcons.stored(db, cfg, v));
        else throw ApiError.badRequest("icon_unknown");
        return m;
    }

    /** A new service row. An existing code is refused, never overwritten; archiving is a PUT with active false. */
    @PostMapping("/v1/admin/services")
    public ResponseEntity<byte[]> createService(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        // serde flatten: `code` beside the ServiceUpdate fields, both bound from the one body.
        Body.Parsed p = Body.struct(req, ServiceUpdate.class, "code");
        JsonNode codeNode = p.node().get("code");
        if (codeNode == null || !codeNode.isString()) throw Body.invalid();
        ServiceUpdate u = Body.bind(p.node(), ServiceUpdate.class);
        p.end();
        String code = codeNode.asString();
        if (!validServiceCode(code) || !validService(u.pricing(), u.content())) throw ApiError.badRequest("invalid_service");
        Map<String, Object> content = serviceContent(u.content());
        int n = Sql.on(db, """
                INSERT INTO services (code, pricing, needs_preparation, max_pyeong, content, active, sort_order)
                 VALUES ($1, $2, $3, $4, $5, $6, $7) ON CONFLICT (code) DO NOTHING""",
                code, Sql.jsonb(json(u.pricing())), u.needsPreparation(), u.maxPyeong(), Sql.jsonb(content), u.active(), u.sortOrder()).update();
        if (n == 0) throw ApiError.conflict("service_exists");
        Ops.audit(db, "staff", a.id(), "service.create", code, Json.obj("pricing", json(u.pricing()), "icon", content.get("icon")));
        SellerRoutes.invalidateFragments();
        return Http.json(200, Json.obj("ok", true));
    }

    @PutMapping("/v1/admin/services/{code}")
    public ResponseEntity<byte[]> updateService(HttpServletRequest req, @PathVariable("code") String code) {
        Auth.Caller a = guard.admin(req);
        ServiceUpdate u = body(req, ServiceUpdate.class);
        if (!validService(u.pricing(), u.content())) throw ApiError.badRequest("invalid_service");
        Map<String, Object> content = serviceContent(u.content());
        int n = Sql.on(db, "UPDATE services SET pricing=$2, needs_preparation=$3, max_pyeong=$4, content=$5, active=$6, sort_order=$7, updated_at=now() WHERE code=$1",
                code, Sql.jsonb(json(u.pricing())), u.needsPreparation(), u.maxPyeong(), Sql.jsonb(content), u.active(), u.sortOrder()).update();
        if (n == 0) throw ApiError.notFound();
        Ops.audit(db, "staff", a.id(), "service.update", code, Json.obj("pricing", json(u.pricing()), "icon", content.get("icon")));
        SellerRoutes.invalidateFragments();
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ slot capacity

    @GetMapping("/v1/admin/slot-capacity")
    public ResponseEntity<byte[]> getCapacity(HttpServletRequest req) {
        guard.staff(req);
        List<Object> rows = db.sql("SELECT start_hour, capacity FROM slot_capacity ORDER BY start_hour")
                .query((rs, n) -> {
                    List<Object> row = new ArrayList<>();
                    row.add((long) rs.getShort(1));
                    int cap = rs.getInt(2);
                    row.add(rs.wasNull() ? null : (Object) (long) cap);
                    return (Object) row;
                }).list();
        return Http.json(200, rows);
    }

    /** {@code Vec<(i16, Option<i32>)>}: each element a two-item array; any other shape is 422. */
    static List<long[]> capacityRows(Object v) {
        if (!(v instanceof List<?> l)) throw Body.invalid();
        List<long[]> out = new ArrayList<>();
        for (Object item : l) {
            if (!(item instanceof List<?> pair) || pair.size() != 2 || !(pair.get(0) instanceof Long h) || h < Short.MIN_VALUE || h > Short.MAX_VALUE) {
                throw Body.invalid();
            }
            Object cap = pair.get(1);
            if (cap != null && (!(cap instanceof Long c) || c < Integer.MIN_VALUE || c > Integer.MAX_VALUE)) throw Body.invalid();
            out.add(cap == null ? new long[] {h} : new long[] {h, (Long) cap});
        }
        return out;
    }

    @PutMapping("/v1/admin/slot-capacity")
    public ResponseEntity<byte[]> putCapacity(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        List<long[]> rows = capacityRows(Body.sequence(req));
        List<Object> audited = new ArrayList<>();
        for (long[] r : rows) {
            Integer cap = r.length > 1 ? (int) r[1] : null;
            if (r[0] < 0 || r[0] >= MAX_HOUR || (cap != null && cap < 0)) throw ApiError.badRequest("invalid_capacity");
            Sql.on(db, "INSERT INTO slot_capacity (start_hour, capacity) VALUES ($1,$2) ON CONFLICT (start_hour) DO UPDATE SET capacity = $2",
                    (short) r[0], cap).update();
            List<Object> row = new ArrayList<>();
            row.add(r[0]);
            row.add(cap == null ? null : (Object) (long) cap);
            audited.add(row);
        }
        Ops.audit(db, "staff", a.id(), "capacity.update", "slots", audited);
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ formula, peak pricing, quality, cancel policy

    @GetMapping("/v1/admin/quote-formula")
    public ResponseEntity<byte[]> getFormula(HttpServletRequest req) {
        guard.staff(req);
        return Http.json(200, json(CatalogRoutes.loadFormula(db)));
    }

    @PutMapping("/v1/admin/quote-formula")
    public ResponseEntity<byte[]> putFormula(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Quote.QuoteFormula f = body(req, Quote.QuoteFormula.class);
        if (f.vatBps() < 0 || f.depositBps() <= 0 || f.depositBps() > FULL_BPS || f.acAddonDiscountBps() < 0 || f.acAddonDiscountBps() > FULL_BPS
                || f.baseStudio().value() <= 0) {
            throw ApiError.badRequest("invalid_formula");
        }
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('quote_formula', $1) ON CONFLICT (key) DO UPDATE SET value = $1, updated_at = now()",
                Sql.jsonb(json(f))).update();
        Ops.audit(db, "staff", a.id(), "formula.update", "quote_formula", json(f));
        return Http.json(200, Json.obj("ok", true));
    }

    @GetMapping("/v1/admin/peak-pricing")
    public ResponseEntity<byte[]> getPeakPricing(HttpServletRequest req) {
        guard.staff(req);
        return Http.json(200, json(CatalogRoutes.loadPeakConfig(db)));
    }

    /** apply_to_fixed must be sent explicitly: a client that omits it would otherwise flip the owner's scope silently. */
    @PutMapping("/v1/admin/peak-pricing")
    public ResponseEntity<byte[]> putPeakPricing(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Object body = Body.value(req);
        if (!(Json.at(body, "apply_to_fixed") instanceof Boolean)) throw ApiError.badRequest("apply_to_fixed_required");
        Peak.PeakConfig p;
        try {
            p = Serde.read(Serde.parse(SerdeJson.write(body)), Peak.PeakConfig.class);
        } catch (RuntimeException e) {
            throw ApiError.badRequest("invalid_peak_config");
        }
        p.validate();
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('peak_pricing', $1) ON CONFLICT (key) DO UPDATE SET value = $1, updated_at = now()",
                Sql.jsonb(json(p))).update();
        Ops.audit(db, "staff", a.id(), "peak_pricing.update", "peak_pricing", json(p));
        return Http.json(200, Json.obj("ok", true));
    }

    @GetMapping("/v1/admin/quality-thresholds")
    public ResponseEntity<byte[]> getQualityThresholds(HttpServletRequest req) {
        guard.staff(req);
        int[] t = db.sql("SELECT warning_below, pause_below FROM quality_settings WHERE id = 1").query((rs, n) -> new int[] {rs.getShort(1), rs.getShort(2)}).single();
        // as u8, as the Rust handler casts the smallint columns.
        return Http.json(200, Json.obj("warning_below", (long) (t[0] & 0xff), "pause_below", (long) (t[1] & 0xff)));
    }

    /** Changing thresholds re-evaluates auto-pause on the next quality recompute. */
    @PutMapping("/v1/admin/quality-thresholds")
    public ResponseEntity<byte[]> putQualityThresholds(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Quality.QualityThresholds t = body(req, Quality.QualityThresholds.class);
        t.validate();
        Sql.on(db, "UPDATE quality_settings SET warning_below = $1, pause_below = $2 WHERE id = 1", (short) t.warningBelow(), (short) t.pauseBelow()).update();
        Ops.audit(db, "staff", a.id(), "quality_thresholds.update", "quality_settings", json(t));
        return Http.json(200, Json.obj("ok", true));
    }

    /** Validated (shape and monotonic penalties) before it replaces the built-in default. */
    @PutMapping("/v1/admin/cancel-policy")
    public ResponseEntity<byte[]> putCancelPolicy(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        CancelPolicy p = body(req, CancelPolicy.class);
        try {
            p.validate();
        } catch (CodeError e) {
            throw ApiError.badRequest(e.code());
        }
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('cancel_policy', $1) ON CONFLICT (key) DO UPDATE SET value = $1, updated_at = now()",
                Sql.jsonb(json(p))).update();
        SellerRoutes.invalidateFragments();
        Ops.audit(db, "staff", a.id(), "cancel_policy.update", "cancel_policy", json(p));
        return Http.json(200, Json.obj("ok", true));
    }

    /** k08d 정책대로 자동 환불 (feature.auto_refund, off by default: a customer's cancel then waits for an admin's refund). */
    @JsonNaming(SnakeCaseStrategy.class)
    record AutoRefund(@Req boolean on) {}

    @GetMapping("/v1/admin/cancel-policy/auto-refund")
    public ResponseEntity<byte[]> getAutoRefund(HttpServletRequest req) {
        guard.admin(req);
        return Http.json(200, Json.obj("on", Features.on(db, Features.AUTO_REFUND)));
    }

    @PutMapping("/v1/admin/cancel-policy/auto-refund")
    public ResponseEntity<byte[]> putAutoRefund(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        AutoRefund r = body(req, AutoRefund.class);
        Features.set(db, Features.AUTO_REFUND, r.on());
        Ops.audit(db, "staff", a.id(), "cancel_policy.auto_refund", Features.AUTO_REFUND, Json.obj("on", r.on()));
        return Http.json(200, Json.obj("on", r.on()));
    }

    // ------------------------------------------------------------------ coupons

    @JsonNaming(SnakeCaseStrategy.class)
    record IssueCoupons(@Req String name, @Req long amount, String serviceCode, String campaign,
                        @tools.jackson.databind.annotation.JsonDeserialize(using = Serde.DefaultList.class) List<String> phones, boolean allCustomers) {}

    @PostMapping("/v1/admin/coupons")
    public ResponseEntity<byte[]> issueCoupons(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        IssueCoupons c = body(req, IssueCoupons.class);
        List<String> phonesIn = c.phones() == null ? List.of() : c.phones();
        if (c.amount() <= 0 || RustStr.trim(c.name()).isEmpty() || (phonesIn.isEmpty() && !c.allCustomers())) throw ApiError.badRequest("invalid_coupon");
        String[] phones = phonesIn.stream().map(Auth::normalizePhone).flatMap(Optional::stream).toArray(String[]::new);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        long issued = Sql.on(db, """
                INSERT INTO coupons (user_id, name, amount, service_code, campaign, issued_at, expires_at)
                 SELECT id, $1, $2, $3, $4, $5, $6 FROM users WHERE deleted_at IS NULL AND ($7 OR phone = ANY($8))""",
                RustStr.trim(c.name()), c.amount(), c.serviceCode(), c.campaign(), Timestamp.from(now),
                Timestamp.from(now.plus(Coupon.COUPON_LIFETIME_DAYS, ChronoUnit.DAYS)), c.allCustomers(), phones).update();
        Ops.audit(db, "staff", a.id(), "coupon.issue", c.name(), Json.obj("amount", c.amount(), "count", issued));
        return Http.json(200, Json.obj("issued", issued));
    }

    // ------------------------------------------------------------------ content items

    @GetMapping("/v1/admin/content")
    public ResponseEntity<byte[]> listContent(HttpServletRequest req) {
        guard.staff(req);
        String kind = Query.parse(req.getQueryString()).opt("kind").orElse(null);
        return passthrough("SELECT COALESCE(jsonb_agg(to_jsonb(c) ORDER BY c.kind, c.sort_order), '[]') FROM content_items c WHERE $1::text IS NULL OR c.kind = $1", kind);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ContentInput(@Req String kind, String slug, @JsonProperty(required = true) JsonNode title, @JsonProperty(required = true) JsonNode body,
                        String imageUrl, String link, @Req int sortOrder, Instant startsAt, Instant endsAt, @Req boolean active) {
        /** Our uploads are stored as plain /files/<name> paths, never as expiring signed links. */
        String storedImage(String base) {
            if (imageUrl == null) return null;
            String own = Util.ownUpload(base, Domains.formerBases, imageUrl);
            return own != null ? own : imageUrl;
        }
    }

    private void validate(ContentInput c) {
        String base = cfg.publicBaseUrl();
        // Links and images end up in customer apps: allow only https or in-app routes, and our own uploads.
        // '-' lets an in-app route carry an id, e.g. coupon/<coupon kind id> (배너에서 받기).
        boolean safeLink = c.link() == null || c.link().startsWith("https://")
                || c.link().chars().allMatch(ch -> ch < 128 && (Character.isLetterOrDigit(ch) || ch == '_' || ch == '/' || ch == '-'));
        boolean safeImage = c.imageUrl() == null || c.imageUrl().startsWith("https://") || Util.ownUpload(base, Domains.formerBases, c.imageUrl()) != null;
        boolean ok = CONTENT_KINDS.contains(c.kind()) && c.title().isObject() && c.body().isObject() && safeLink && safeImage;
        if (!ok) throw ApiError.badRequest("invalid_content");
        // A stored image must be a real upload (any uploader: staff may pick any photo).
        String path = c.storedImage(base);
        if (path != null && path.startsWith("/files/") && !Uploads.owned(db, null, List.of(path))) throw ApiError.badRequest("invalid_content");
    }

    private static Timestamp ts(Instant t) { return t == null ? null : Timestamp.from(t); }

    @PostMapping("/v1/admin/content")
    public ResponseEntity<byte[]> createContent(HttpServletRequest req) {
        Auth.Caller st = guard.admin(req);
        ContentInput c = body(req, ContentInput.class);
        validate(c);
        UUID id = Sql.on(db, "INSERT INTO content_items (kind, slug, title, body, image_url, link, sort_order, starts_at, ends_at, active) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10) RETURNING id",
                c.kind(), c.slug(), Sql.jsonb(contentValue(c.title())), Sql.jsonb(contentValue(c.body())), c.storedImage(cfg.publicBaseUrl()), c.link(),
                c.sortOrder(), ts(c.startsAt()), ts(c.endsAt()), c.active()).query(UUID.class).single();
        SellerRoutes.invalidateFragments();
        Ops.audit(db, "staff", st.id(), "content.create", id.toString(), Json.obj("kind", c.kind()));
        return Http.json(200, Json.obj("id", id.toString()));
    }

    @PutMapping("/v1/admin/content/{id}")
    public ResponseEntity<byte[]> updateContent(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        ContentInput c = body(req, ContentInput.class);
        validate(c);
        Sql.on(db, "UPDATE content_items SET kind=$2, slug=$3, title=$4, body=$5, image_url=$6, link=$7, sort_order=$8, starts_at=$9, ends_at=$10, active=$11 WHERE id=$1",
                id, c.kind(), c.slug(), Sql.jsonb(contentValue(c.title())), Sql.jsonb(contentValue(c.body())), c.storedImage(cfg.publicBaseUrl()), c.link(),
                c.sortOrder(), ts(c.startsAt()), ts(c.endsAt()), c.active()).update();
        SellerRoutes.invalidateFragments();
        Ops.audit(db, "staff", st.id(), "content.update", id.toString(), Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    @DeleteMapping("/v1/admin/content/{id}")
    public ResponseEntity<byte[]> deleteContent(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Sql.on(db, "DELETE FROM content_items WHERE id = $1", id).update();
        SellerRoutes.invalidateFragments();
        Ops.audit(db, "staff", st.id(), "content.delete", id.toString(), Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ customers and partners

    @GetMapping("/v1/admin/customers")
    public ResponseEntity<byte[]> customers(HttpServletRequest req) {
        Auth.Caller st = guard.admin(req);
        String like = Query.parse(req.getQueryString()).opt("q").map(x -> "%" + x.replace("%", "").replace("_", "") + "%").orElse(null);
        Ops.audit(db, "staff", st.id(), "customer.pii_list", "users", Json.obj("searched", like != null));
        return passthrough("""
                SELECT COALESCE(jsonb_agg(x), '[]') FROM (SELECT u.id, u.name, u.phone, u.created_at, (SELECT count(*) FROM bookings b WHERE b.user_id = u.id) AS bookings
                 FROM users u WHERE u.deleted_at IS NULL AND ($1::text IS NULL OR u.phone LIKE $1 OR u.name ILIKE $1) ORDER BY u.created_at DESC LIMIT $2) x""",
                like, LIST_LIMIT);
    }

    @GetMapping("/v1/admin/pros")
    public ResponseEntity<byte[]> listPros(HttpServletRequest req) {
        guard.staff(req);
        return passthrough("""
                SELECT COALESCE(jsonb_agg(x), '[]') FROM (SELECT p.id, p.name, p.team_name, p.phone, p.status, p.kind, p.fee_bps, p.created_at,
                   (SELECT count(*) FROM bookings b WHERE b.pro_id = p.id AND b.status = 3) AS completed,
                   (SELECT count(*) FROM bookings b WHERE b.pro_id = p.id AND b.status = -1) AS cancelled,
                   (SELECT round(avg(rating)::numeric, 2) FROM reviews r WHERE r.pro_id = p.id AND NOT r.hidden) AS rating,
                   (SELECT q.score FROM partner_quality q WHERE q.pro_id = p.id) AS quality_score,
                   (SELECT q.status FROM partner_quality q WHERE q.pro_id = p.id) AS quality_status
                 FROM pros p ORDER BY p.status, p.created_at DESC LIMIT $1) x""", LIST_LIMIT);
    }

    /** Score, status, components and tips for one partner. Read-only for staff. rust: quality.rs::read. */
    @GetMapping("/v1/admin/pros/{id}/quality")
    public ResponseEntity<byte[]> proQuality(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.staff(req);
        return Http.json(200, malkkeum.api.routes.Quality.read(db, AuthRoutes.pathUuid(idText)));
    }

    /** {@code #[serde(deny_unknown_fields)]}. */
    @JsonNaming(SnakeCaseStrategy.class)
    record ProStatus(@Req String status, Integer feeBps, Map<String, Boolean> checklist) {}

    /** Verifying needs every checklist item ticked. The checklist, the status and the audit row commit together. */
    @PostMapping("/v1/admin/pros/{id}/status")
    public ResponseEntity<byte[]> setProStatus(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        ProStatus p = StaffRoutes.strict(req, ProStatus.class);
        if (!PRO_STATUSES.contains(p.status()) || (p.feeBps() != null && (p.feeBps() < 0 || p.feeBps() > MAX_FEE_BPS))) throw ApiError.badRequest("invalid_status");
        Map<String, Boolean> list = p.checklist() == null ? null : new java.util.TreeMap<>(p.checklist());
        if (list != null) ProVerificationRoutes.validateChecklist(list);
        if (p.status().equals("verified") && (list == null || !ProVerificationRoutes.checklistComplete(list))) throw ApiError.badRequest("checklist_incomplete");
        // A DODA team leader (or the pool row) sees customers' details once verified, so its status change needs a step-up.
        String kind = Guard.proKind(db, id);
        if (kind != null && !Guard.PARTNER.equals(kind)) StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        tx.executeWithoutResult(s -> {
            int n = Sql.on(db, "UPDATE pros SET status = $2, fee_bps = COALESCE($3, fee_bps) WHERE id = $1", id, p.status(), p.feeBps()).update();
            if (n == 0) throw ApiError.notFound();
            if (list != null) ProVerificationRoutes.recordChecklist(db, id, a.id(), list);
            Ops.audit(db, "staff", a.id(), "pro.status", id.toString(), Json.obj("status", p.status(), "fee_bps", p.feeBps() == null ? null : (long) p.feeBps(),
                    "checklist", list));
        });
        notify.notify(Recipient.pro(id), "pro.status", "계정 상태", p.status(), Json.obj("status", p.status()));
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ settlements

    @GetMapping("/v1/admin/settlements")
    public ResponseEntity<byte[]> listSettlements(HttpServletRequest req) {
        guard.admin(req);
        String state = Query.parse(req.getQueryString()).opt("state").orElse(null);
        return passthrough("""
                SELECT COALESCE(jsonb_agg(x), '[]') FROM (SELECT st.*, p.name AS pro_name, p.team_name, b.number FROM settlements st JOIN pros p ON p.id = st.pro_id JOIN bookings b ON b.id = st.booking_id
                 WHERE $1::text IS NULL OR st.state = $1 ORDER BY st.payout_date NULLS LAST, st.created_at LIMIT $2) x""", state, LIST_LIMIT);
    }

    /** {@code #[serde(deny_unknown_fields)]}. */
    record Hold(@Req boolean hold) {}

    @PostMapping("/v1/admin/settlements/{id}/hold")
    public ResponseEntity<byte[]> holdSettlement(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Hold h = StaffRoutes.strict(req, Hold.class);
        String from = h.hold() ? "pending" : "held";
        String to = h.hold() ? "held" : "pending";
        int n = Sql.on(db, "UPDATE settlements SET state = $3 WHERE id = $1 AND state = $2 AND payout_id IS NULL", id, from, to).update();
        if (n == 0) throw ApiError.conflict("settlement_state");
        Ops.audit(db, "staff", a.id(), "settlement.hold", id.toString(), Json.obj("hold", h.hold()));
        return Http.json(200, Json.obj("ok", true));
    }
}
