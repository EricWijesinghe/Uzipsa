package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.growth.Growth;
import malkkeum.domain.peak.Peak;
import malkkeum.domain.quote.Quote;
import malkkeum.domain.schedule.Schedule;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Public catalogue and content: services, slot availability, estimate preview, notices/FAQ/banners. rust: routes/catalog.rs. */
@RestController
public class CatalogRoutes {
    static final String SERVICE_COLS = "code, pricing, needs_preparation, max_pyeong, content";
    private static final long U32_MAX = 0xFFFF_FFFFL;
    private static final int U8_MAX = 255;

    private final JdbcClient db;

    public CatalogRoutes(JdbcClient db) { this.db = db; }

    /** One services row: the domain service plus its display content (raw JSON). */
    record ServiceRow(Catalog.Service service, Object content) {}

    static ServiceRow serviceRow(ResultSet rs) throws SQLException {
        int maxPyeong = rs.getInt("max_pyeong");
        Integer max = rs.wasNull() || maxPyeong < 0 ? null : maxPyeong; // u16::try_from(i16)
        Catalog.Pricing pricing;
        try {
            pricing = Serde.read(rs.getString("pricing"), Catalog.Pricing.class);
        } catch (RuntimeException e) {
            throw ApiError.internal("services.pricing does not decode: " + e.getMessage(), e);
        }
        return new ServiceRow(new Catalog.Service(rs.getString("code"), pricing, rs.getBoolean("needs_preparation"), max),
                SerdeJson.parse(rs.getString("content")));
    }

    /** An active service by code; 404 when there is none. rust: catalog.rs::load_service. */
    static Catalog.Service loadService(JdbcClient db, String code) {
        return Sql.on(db, "SELECT " + SERVICE_COLS + " FROM services WHERE code = $1 AND active", code).query((rs, n) -> serviceRow(rs))
                .optional().orElseThrow(ApiError::notFound).service();
    }

    /** The owner's quote formula (settings `quote_formula`), else the defaults. */
    static Quote.QuoteFormula loadFormula(JdbcClient db) {
        return setting(db, "quote_formula", Quote.QuoteFormula.class).orElseGet(Quote.QuoteFormula::defaults);
    }

    /** Owner peak-pricing config (settings `peak_pricing`), defaults until saved; validated before use. */
    static Peak.PeakConfig loadPeakConfig(JdbcClient db) {
        Peak.PeakConfig c = setting(db, "peak_pricing", Peak.PeakConfig.class).orElseGet(Peak.PeakConfig::defaults);
        c.validate();
        return c;
    }

    /** sqlx `Json<T>` of a settings row: a row that does not decode is a 500. */
    private static <T> Optional<T> setting(JdbcClient db, String key, Class<T> type) {
        Optional<String> raw = Sql.on(db, "SELECT value FROM settings WHERE key = $1", key).query(String.class).optional();
        try {
            return raw.map(r -> Serde.read(r, type));
        } catch (RuntimeException e) {
            throw ApiError.internal("settings." + key + " does not decode: " + e.getMessage(), e);
        }
    }

    /** Peak rate (bps) of a KST visit slot under the owner's config, the rate a booking is priced with. */
    static long slotPeakBps(JdbcClient db, LocalDate visitDate, int startHour) {
        Instant start = (startHour < 0 ? Optional.<Instant>empty() : Peak.kstToUtc(visitDate, startHour))
                .orElseThrow(() -> ApiError.badRequest("invalid_slot"));
        return Peak.peakSurcharge(loadPeakConfig(db), start).bps();
    }

    /** Catalog prices for the answers' aircon add-ons (empty without any). */
    static List<Quote.AddonLine> addonLines(JdbcClient db, Quote.QuoteAnswers a) {
        if (a.acAddons().isEmpty()) return List.of();
        Catalog.Service aircon;
        try {
            aircon = loadService(db, "aircon");
        } catch (ApiError e) {
            throw DomainError.invalidUnit();
        }
        return Quote.resolveAcAddons(aircon, a.acAddons());
    }

    /** rust: catalog.rs::list_services — the service fields flattened next to `content`. */
    @GetMapping("/v1/services")
    public ResponseEntity<byte[]> listServices() {
        List<ServiceRow> rows = db.sql("SELECT " + SERVICE_COLS + " FROM services WHERE active ORDER BY sort_order").query((rs, n) -> serviceRow(rs)).list();
        List<Object> out = new ArrayList<>(rows.size());
        for (ServiceRow r : rows) {
            @SuppressWarnings("unchecked")
            Map<String, Object> dto = (Map<String, Object>) SerdeJson.parse(Serde.MAPPER.writeValueAsString(r.service()));
            dto.put("content", r.content());
            out.add(dto);
        }
        return Http.json(200, out);
    }

    /** Availability for one date; capacity per start hour is set in the console. rust: catalog.rs::slots. */
    @GetMapping("/v1/slots")
    public ResponseEntity<byte[]> slots(HttpServletRequest req) {
        Query q = Query.parse(req.getQueryString());
        LocalDate date = RustTime.parseNaiveDate(q.req("date")).orElseThrow(Query::bad);
        boolean quote = q.optBool("quote").orElse(false);
        List<Integer> hours = quote ? Schedule.QUOTE_SLOTS : Schedule.STANDARD_SLOTS;
        short[] arr = new short[hours.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = hours.get(i).shortValue();
        List<Object> out = Sql.on(db, """
                SELECT h.hour, c.capacity, (SELECT count(*) FROM bookings b WHERE b.visit_date = $1 AND b.start_hour = h.hour AND %s)
                         FROM unnest($2::smallint[]) AS h(hour) LEFT JOIN slot_capacity c ON c.start_hour = h.hour""".formatted(Util.HOLDS_SEAT), date, arr)
                .query((rs, n) -> {
                    int hour = rs.getShort(1);
                    long capRaw = rs.getLong(2);
                    Long capacity = rs.wasNull() ? null : Math.max(capRaw, 0); // u32::try_from(i32).unwrap_or(0)
                    long used = Math.min(rs.getLong(3), U32_MAX);
                    return (Object) Json.obj("start_hour", (long) (hour & U8_MAX), "available", capacity == null || used < capacity,
                            "seats_left", Growth.seatsLeftToShow(capacity, used).orElse(null));
                }).list();
        return Http.json(200, out);
    }

    /** With a slot the preview carries its peak surcharge, so it equals the estimate the booking stores. rust: catalog.rs::estimate. */
    @PostMapping("/v1/quote/estimate")
    public ResponseEntity<byte[]> estimate(HttpServletRequest req) {
        Body.Parsed parsed = Body.struct(req, Quote.QuoteAnswers.class, "visit_date", "start_hour", "service_code");
        JsonNode body = parsed.node();
        Quote.QuoteAnswers answers = Body.bind(body, Quote.QuoteAnswers.class);
        LocalDate visitDate = optDate(body.get("visit_date"));
        Integer startHour = optU8(body.get("start_hour"));
        String code = optString(body.get("service_code"));
        parsed.end();
        if (code == null) throw ApiError.badRequest("service_code_required");
        Quote.QuoteFormula formula = loadFormula(db);
        Quote.QuoteAnswers fixed = Quote.fixedAnswersFor(code, answers);
        List<Quote.AddonLine> lines = addonLines(db, fixed);
        long bps = visitDate != null && startHour != null ? slotPeakBps(db, visitDate, startHour) : 0;
        Quote.Estimate e = formula.estimateWithAddons(fixed, bps, lines);
        return Http.json(200, SerdeJson.parse(Serde.MAPPER.writeValueAsString(e)));
    }

    /** `Option<NaiveDate>`: absent or null is None, else a string chrono parses (anything else is 422). */
    private static LocalDate optDate(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (!n.isString()) throw Body.invalid();
        return RustTime.parseNaiveDate(n.asString()).orElseThrow(Body::invalid);
    }

    private static Integer optU8(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (!n.isIntegralNumber() || !n.canConvertToLong() || n.asLong() < 0 || n.asLong() > U8_MAX) throw Body.invalid();
        return (int) n.asLong();
    }

    private static String optString(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (!n.isString()) throw Body.invalid();
        return n.asString();
    }

    /** Active notices/FAQ/banners of one kind, in the console's order. rust: catalog.rs::content. */
    @GetMapping("/v1/content")
    public ResponseEntity<byte[]> content(HttpServletRequest req) {
        String kind = Query.parse(req.getQueryString()).req("kind");
        List<Object> rows = Sql.on(db, """
                SELECT id, kind, slug, title, body, image_url, link, created_at FROM content_items
                         WHERE kind = $1 AND active AND (starts_at IS NULL OR starts_at <= now()) AND (ends_at IS NULL OR ends_at > now())
                         ORDER BY sort_order, created_at DESC""", kind)
                .query((rs, n) -> (Object) Json.obj("id", rs.getString("id"), "kind", rs.getString("kind"), "slug", rs.getString("slug"),
                        "title", SerdeJson.parse(rs.getString("title")), "body", SerdeJson.parse(rs.getString("body")),
                        "image_url", rs.getString("image_url"), "link", rs.getString("link"),
                        "created_at", instant(rs, "created_at").toString()))
                .list();
        return Http.json(200, rows);
    }

    static Instant instant(ResultSet rs, String col) throws SQLException { return rs.getObject(col, OffsetDateTime.class).toInstant(); }
}
