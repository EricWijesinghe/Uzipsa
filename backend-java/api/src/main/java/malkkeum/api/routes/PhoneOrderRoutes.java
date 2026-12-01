package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import malkkeum.domain.schedule.Schedule;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * M2.1 phone orders (feature.phone_orders, off by default; off, every route here answers 404). Staff book a phone call:
 * the customer is found by phone or created as a guest (9100) who has never signed in, and the booking starts as a
 * consultation (status 0, stage received, channel phone) with the office's brand, inflow source, tags and a first note.
 * Any booking takes office notes (9101), tags, brand and source afterwards. Admins keep the brand, source and tag lists.
 * Phone orders carry an empty district code, so the partner marketplace never offers them. Java only.
 */
@RestController
public class PhoneOrderRoutes {
    static final int MAX_NAME = 50;
    static final int MAX_ROAD = 200;
    static final int MAX_DETAIL = 100;
    static final int MAX_NOTE = 2000;
    static final int MAX_TAGS = 20;
    static final int MAX_LIST_NAME = 40;
    static final double MAX_PYEONG = 1000;
    static final long MAX_ESTIMATE = 50_000_000;
    static final Set<String> HOUSE_STATES = Set.of("new", "old", "occupied");
    static final Set<String> TIME_SLOTS = Set.of("morning", "afternoon", "between", "any");
    /** List kind in the path -> its table. */
    static final Map<String, String> LISTS = Map.of("brands", "brands", "sources", "inflow_sources", "tags", "tags");

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;

    public PhoneOrderRoutes(JdbcClient db, TransactionTemplate tx, Guard guard) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
    }

    private void enabled() {
        if (!Features.on(db, Features.PHONE_ORDERS)) throw ApiError.notFound();
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record PhoneOrder(@Req String phone, String name, @Req String serviceCode, @Req LocalDate visitDate, @Req int startHour, @Req String roadAddress,
            String detail, Double areaPyeong, String houseState, String timeSlot, Long brandId, Long inflowSourceId,
            @Body.Default @JsonDeserialize(using = Serde.DefaultList.class) List<Long> tagIds, String note, Long estimate) {
        PhoneOrder {
            tagIds = tagIds == null ? List.of() : List.copyOf(tagIds);
        }
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record OfficeFields(Long brandId, Long inflowSourceId, @Body.Default @JsonDeserialize(using = Serde.DefaultList.class) List<Long> tagIds,
            @Req int version) {
        OfficeFields {
            tagIds = tagIds == null ? List.of() : List.copyOf(tagIds);
        }
    }

    record NoteBody(@Req String body) {}

    record ListItem(@Req String name, String color) {}

    record Active(@Req boolean active) {}

    /** Trimmed text of at most {@code max} characters; null or blank gives "" (or 400 {@code code} when required). */
    static String text(String v, int max, boolean required, String code) {
        String t = v == null ? "" : v.strip();
        if ((required && t.isEmpty()) || t.codePointCount(0, t.length()) > max) throw ApiError.badRequest(code);
        return t;
    }

    /** A value from a fixed set, or null when not sent. */
    static String oneOf(String v, Set<String> allowed, String code) {
        if (v == null || v.isBlank()) return null;
        if (!allowed.contains(v)) throw ApiError.badRequest(code);
        return v;
    }

    /** Area in pyeong to one decimal, as bookings.area_pyeong stores it; null when not sent. */
    static BigDecimal pyeong(Double v) {
        if (v == null) return null;
        if (v.isNaN() || v <= 0 || v > MAX_PYEONG) throw ApiError.badRequest("invalid_area");
        BigDecimal p = BigDecimal.valueOf(v).setScale(1, RoundingMode.HALF_UP);
        if (p.signum() <= 0) throw ApiError.badRequest("invalid_area");
        return p;
    }

    /** The office takes same-day calls: today (KST) up to the app's booking horizon. */
    static void checkVisit(LocalDate today, LocalDate visit, int hour) {
        if (visit.isBefore(today) || visit.isAfter(today.plusDays(Schedule.MAX_DAYS_AHEAD))) throw ApiError.badRequest("date_out_of_range");
        if (hour < 0 || hour > 23) throw ApiError.badRequest("invalid_slot");
    }

    /** Distinct tag ids, at most {@link #MAX_TAGS}. */
    static Long[] tagIds(List<Long> ids) {
        Set<Long> distinct = new LinkedHashSet<>(ids);
        if (distinct.size() > MAX_TAGS || distinct.contains(null)) throw ApiError.badRequest("invalid_tags");
        return distinct.toArray(Long[]::new);
    }

    /** Each id names an active row of {@code table}, else 400 {@code code}. Ids already on the booking may be switched off since. */
    private void checkActive(String table, Long[] ids, UUID keepFor, String code) {
        if (ids.length == 0) return;
        String kept = keepFor == null ? "FALSE"
                : switch (table) {
                    case "tags" -> "id IN (SELECT tag_id FROM booking_tags WHERE booking_id = $2)";
                    case "brands" -> "id = (SELECT brand_id FROM bookings WHERE id = $2)";
                    default -> "id = (SELECT inflow_source_id FROM bookings WHERE id = $2)";
                };
        long ok = Sql.on(db, "SELECT count(*) FROM " + table + " WHERE id = ANY($1) AND (active OR " + kept + ")", ids, keepFor).query(Long.class).single();
        if (ok != ids.length) throw ApiError.badRequest(code);
    }

    private static Long[] one(Long id) { return id == null ? new Long[0] : new Long[] {id}; }

    // ------------------------------------------------------------------ lists

    @GetMapping("/v1/admin/office/lists")
    public ResponseEntity<byte[]> lists(HttpServletRequest req) {
        guard.staff(req);
        enabled();
        return Http.json(200, Json.obj(
                "brands", rows("SELECT id, name, NULL AS color, active FROM brands ORDER BY active DESC, name"),
                "sources", rows("SELECT id, name, NULL AS color, active FROM inflow_sources ORDER BY active DESC, name"),
                "tags", rows("SELECT id, name, color, active FROM tags ORDER BY active DESC, name")));
    }

    private List<Map<String, Object>> rows(String sql) {
        return db.sql(sql).query((rs, n) -> Json.obj("id", rs.getLong(1), "name", rs.getString(2), "color", rs.getString(3), "active", rs.getBoolean(4))).list();
    }

    private String table(String kind) {
        String t = LISTS.get(kind);
        if (t == null) throw ApiError.notFound();
        return t;
    }

    @PostMapping("/v1/admin/office/lists/{kind}")
    public ResponseEntity<byte[]> addListItem(HttpServletRequest req, @PathVariable("kind") String kind) {
        Auth.Caller a = guard.admin(req);
        enabled();
        String table = table(kind);
        ListItem b = StaffRoutes.strict(req, ListItem.class);
        String name = text(b.name(), MAX_LIST_NAME, true, "invalid_name");
        String color = b.color() == null ? null : b.color().strip();
        if (color != null && (!table.equals("tags") || !color.matches("^#[0-9A-Fa-f]{6}$"))) throw ApiError.badRequest("invalid_color");
        long id = table.equals("tags")
                ? Sql.on(db, "INSERT INTO tags (name, color) VALUES ($1, COALESCE($2, '#8E8E93')) RETURNING id", name, color).query(Long.class).single()
                : Sql.on(db, "INSERT INTO " + table + " (name) VALUES ($1) RETURNING id", name).query(Long.class).single();
        Ops.audit(db, "staff", a.id(), "office.list_add", kind + ":" + id, Json.obj("name", name));
        return Http.json(201, Json.obj("id", id, "name", name, "color", table.equals("tags") ? (color == null ? "#8E8E93" : color) : null, "active", true));
    }

    /** Rows are switched off, never deleted: old bookings keep their brand, source and tags. */
    @PutMapping("/v1/admin/office/lists/{kind}/{id}")
    public ResponseEntity<byte[]> setListItemActive(HttpServletRequest req, @PathVariable("kind") String kind, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        enabled();
        String table = table(kind);
        long id;
        try {
            id = Long.parseLong(idText);
        } catch (NumberFormatException e) {
            throw ApiError.notFound();
        }
        Active b = StaffRoutes.strict(req, Active.class);
        if (Sql.on(db, "UPDATE " + table + " SET active = $2 WHERE id = $1", id, b.active()).update() == 0) throw ApiError.notFound();
        Ops.audit(db, "staff", a.id(), "office.list_active", kind + ":" + id, Json.obj("active", b.active()));
        return Http.json(200, Json.obj("id", id, "active", b.active()));
    }

    // ------------------------------------------------------------------ phone order

    /**
     * A number as staff type it off a call. "+82 010 ..." keeps its leading zero, which sign-in's normalizer (Rust parity:
     * 8201... is invalid) refuses, so that zero is dropped first; the stored number is still what sign-in produces.
     */
    static Optional<String> typedPhone(String raw) {
        String digits = raw.replaceAll("[^0-9]", "");
        return Auth.normalizePhone(digits.startsWith("820") ? digits.substring(2) : raw);
    }

    @PostMapping("/v1/admin/phone-orders")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Auth.Caller st = guard.staff(req);
        enabled();
        PhoneOrder o = StaffRoutes.strict(req, PhoneOrder.class);
        String phone = typedPhone(o.phone()).orElseThrow(() -> ApiError.badRequest("invalid_phone"));
        String name = text(o.name(), MAX_NAME, false, "invalid_name");
        String road = text(o.roadAddress(), MAX_ROAD, true, "address_required");
        String detail = text(o.detail(), MAX_DETAIL, false, "invalid_address");
        String note = text(o.note(), MAX_NOTE, false, "invalid_note");
        String house = oneOf(o.houseState(), HOUSE_STATES, "invalid_house_state");
        String slot = oneOf(o.timeSlot(), TIME_SLOTS, "invalid_time_slot");
        BigDecimal area = pyeong(o.areaPyeong());
        if (o.estimate() != null && (o.estimate() < 0 || o.estimate() > MAX_ESTIMATE)) throw ApiError.badRequest("invalid_estimate");
        checkVisit(RustTime.todayKst(), o.visitDate(), o.startHour());
        if (!Sql.on(db, "SELECT EXISTS (SELECT 1 FROM services WHERE code = $1 AND active)", o.serviceCode()).query(Boolean.class).single()) {
            throw ApiError.badRequest("invalid_service");
        }
        Long[] tags = tagIds(o.tagIds());
        checkActive("brands", one(o.brandId()), null, "invalid_brand");
        checkActive("inflow_sources", one(o.inflowSourceId()), null, "invalid_source");
        checkActive("tags", tags, null, "invalid_tags");
        Map<String, Object> address = Json.obj("kind", "home", "label", "", "road_address", road, "detail", detail, "district_code", "",
                "size_pyeong", area == null ? null : area.setScale(0, RoundingMode.HALF_UP).longValue());
        UUID id = RequestId.uuidV7();
        Object[] made = tx.execute(s -> {
            // Found by phone, else a guest; a known customer keeps their own name.
            Object[] user = Sql.on(db, """
                    INSERT INTO users (phone, name, guest) VALUES ($1, $2, TRUE)
                    ON CONFLICT (phone) DO UPDATE SET name = CASE WHEN users.name = '' THEN EXCLUDED.name ELSE users.name END
                    RETURNING id, (xmax = 0), guest""", phone, name)
                    .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getBoolean(2), rs.getBoolean(3)}).single();
            String number = BookingCore.nextNumber(db);
            Sql.on(db, """
                    INSERT INTO bookings (id, number, user_id, service_code, address, district_code, visit_date, start_hour, status, estimate, channel,
                               created_by_staff, brand_id, inflow_source_id, area_pyeong, house_state, time_slot, stage)
                         VALUES ($1, $2, $3, $4, $5, '', $6, $7, 0, $8, 'phone', $9, $10, $11, $12, $13, $14, 'received')""",
                    id, number, user[0], o.serviceCode(), Sql.jsonb(address), o.visitDate(), (short) o.startHour(), o.estimate(), st.id(),
                    o.brandId(), o.inflowSourceId(), area, house, slot).update();
            insertTags(id, tags, st.id());
            if (!note.isEmpty()) insertNote(id, st.id(), note);
            BookingEvents.append(db, id, "stage", null, "received", "staff", st.id(), null, Json.obj("channel", "phone"));
            Ops.audit(db, "staff", st.id(), "booking.phone_order", id.toString(), Json.obj("number", number, "new_customer", user[1]));
            return user;
        });
        BookingRow b = BookingRow.load(db, id);
        return Http.json(201, Json.obj("booking", b.json(), "customer", Json.obj("id", made[0].toString(), "new", made[1], "guest", made[2])));
    }

    private void insertTags(UUID booking, Long[] tags, UUID by) {
        if (tags.length == 0) return;
        Sql.on(db, "INSERT INTO booking_tags (booking_id, tag_id, tagged_by) SELECT $1, t, $3 FROM unnest($2::bigint[]) t ON CONFLICT DO NOTHING",
                booking, tags, by).update();
    }

    private void insertNote(UUID booking, UUID staff, String body) {
        Sql.on(db, "INSERT INTO booking_notes (booking_id, staff_id, body) VALUES ($1, $2, $3)", booking, staff, body).update();
    }

    // ------------------------------------------------------------------ office fields of any booking

    @GetMapping("/v1/admin/bookings/{id}/office")
    public ResponseEntity<byte[]> office(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.staff(req);
        enabled();
        return Http.json(200, officeView(BookingRoutes.path(idText)));
    }

    private Map<String, Object> officeView(UUID id) {
        Map<String, Object> v = Sql.on(db, "SELECT brand_id, inflow_source_id, channel, stage, version FROM bookings WHERE id = $1", id)
                .query((rs, n) -> Json.obj("brand_id", rs.getObject(1, Long.class), "inflow_source_id", rs.getObject(2, Long.class),
                        "channel", rs.getString(3), "stage", rs.getString(4), "version", (long) rs.getInt(5)))
                .optional().orElseThrow(ApiError::notFound);
        v.put("tag_ids", Sql.on(db, "SELECT tag_id FROM booking_tags WHERE booking_id = $1 ORDER BY tag_id", id).query(Long.class).list());
        v.put("notes", SerdeJson.parse(Sql.on(db, """
                SELECT COALESCE(jsonb_agg(jsonb_build_object('id', n.id, 'body', n.body, 'staff_name', s.name, 'created_at', n.created_at) ORDER BY n.id DESC), '[]'::jsonb)::text
                  FROM booking_notes n LEFT JOIN staff s ON s.id = n.staff_id WHERE n.booking_id = $1""", id).query(String.class).single()));
        return v;
    }

    /** Brand, source and the whole tag set at once; {@code version} must be the one read, else 409 booking_changed. */
    @PutMapping("/v1/admin/bookings/{id}/office")
    public ResponseEntity<byte[]> setOffice(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        enabled();
        UUID id = BookingRoutes.path(idText);
        OfficeFields f = StaffRoutes.strict(req, OfficeFields.class);
        Long[] tags = tagIds(f.tagIds());
        checkActive("brands", one(f.brandId()), id, "invalid_brand");
        checkActive("inflow_sources", one(f.inflowSourceId()), id, "invalid_source");
        checkActive("tags", tags, id, "invalid_tags");
        tx.executeWithoutResult(s -> {
            int moved = Sql.on(db, """
                    UPDATE bookings SET brand_id = $3, inflow_source_id = $4, version = version + 1, updated_at = now()
                     WHERE id = $1 AND version = $2""", id, f.version(), f.brandId(), f.inflowSourceId()).update();
            if (moved == 0) {
                if (BookingRow.find(db, id).isEmpty()) throw ApiError.notFound();
                throw ApiError.conflict("booking_changed");
            }
            Sql.on(db, "DELETE FROM booking_tags WHERE booking_id = $1 AND NOT (tag_id = ANY($2::bigint[]))", id, tags).update();
            insertTags(id, tags, st.id());
            Ops.audit(db, "staff", st.id(), "booking.office", id.toString(),
                    Json.obj("brand_id", f.brandId(), "inflow_source_id", f.inflowSourceId(), "tag_ids", List.of((Object[]) tags)));
        });
        return Http.json(200, officeView(id));
    }

    @PostMapping("/v1/admin/bookings/{id}/notes")
    public ResponseEntity<byte[]> addNote(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        enabled();
        UUID id = BookingRoutes.path(idText);
        String body = text(StaffRoutes.strict(req, NoteBody.class).body(), MAX_NOTE, true, "invalid_note");
        if (BookingRow.find(db, id).isEmpty()) throw ApiError.notFound();
        insertNote(id, st.id(), body);
        return Http.json(201, officeView(id));
    }
}
