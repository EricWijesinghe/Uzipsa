package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.RateLimit;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import malkkeum.domain.finance.Finance.Cell;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Leads (M2.6, migration 9151, behind feature.leads). The public site posts call-back, text-estimate, commercial,
 * blind (curtain/blind interest) and internet-bundle requests without signing in, 20 per hour per IPv4 address or IPv6
 * /64; a cleaning lead with a size gets the price matrix estimate. Staff work one shared pool: status, who has it, a
 * note and the booking it became; blind and internet leads, with their own 제3자 제공 consent, go to the outside
 * partner as a CSV (plan Q4: no partner logins).
 */
@RestController
public class LeadRoutes {
    static final List<String> PUBLIC_KINDS = List.of("callback", "text_estimate", "commercial", "blind", "internet");
    static final List<String> KINDS = List.of("callback", "text_estimate", "commercial", "blind", "survey", "internet");
    static final List<String> STATUSES = List.of("new", "contacted", "handed_off", "converted", "closed");
    /** Kinds handed to an outside partner (plan Q4): they need the separate 제3자 제공 consent. */
    static final List<String> HANDOFF_KINDS = List.of("blind", "internet");
    /** Kinds about cleaning: only these get a price matrix estimate. */
    static final List<String> PRICED_KINDS = List.of("callback", "text_estimate", "commercial");
    static final int PER_IP_PER_HOUR = 20;
    static final Duration IP_WINDOW = Duration.ofHours(1);
    static final String IP_KEY_PREFIX = "lead_ip:";
    static final int LIST_LIMIT = 200;
    static final int EXPORT_LIMIT = 5000;
    static final int NAME_MAX = 40;
    static final int ADDRESS_MAX = 200;
    static final int TEXT_MAX = 1000;

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Notify notify;

    public LeadRoutes(JdbcClient db, Config cfg, Guard guard, Notify notify) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.notify = notify;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record LeadForm(@Req String kind, @Req String phone, String name, Integer areaPyeong, String regionCode, String service,
                    String houseState, String housing, List<String> addons, String address, String preferredDate, String message,
                    String source, @Req boolean consent, Boolean thirdPartyConsent) {}

    /**
     * A form that passed every check: the normalized phone, trimmed name, the answers kept in {@code payload}, whether
     * the partner hand-off was agreed, and the matrix question when the kind is priced and a size was given.
     */
    record Checked(String kind, String phone, String name, Map<String, Object> payload, boolean thirdParty, PriceMatrix.Ask ask) {}

    private void requireOn() {
        if (!Features.on(db, Features.LEADS)) throw ApiError.notFound();
    }

    /** Trimmed text, null when blank; 400 {@code code} when longer than {@code max} characters. */
    static String text(String raw, int max, String code) {
        if (raw == null || raw.isBlank()) return null;
        String t = raw.strip();
        if (t.codePointCount(0, t.length()) > max) throw ApiError.badRequest(code);
        return t;
    }

    static Checked check(LeadForm f) {
        if (!PUBLIC_KINDS.contains(f.kind())) throw ApiError.badRequest("invalid_kind");
        String phone = Auth.normalizePhone(f.phone()).orElseThrow(() -> ApiError.badRequest("invalid_phone"));
        if (!f.consent()) throw ApiError.badRequest("consent_required");
        boolean thirdParty = HANDOFF_KINDS.contains(f.kind());
        if (thirdParty && !Boolean.TRUE.equals(f.thirdPartyConsent())) throw ApiError.badRequest("third_party_consent_required");
        if (f.areaPyeong() == null && f.addons() != null && !f.addons().isEmpty()) throw ApiError.badRequest("invalid_area");
        // The same checks with or without a size: nothing unchecked lands in payload.
        PriceMatrix.Ask ask = new PriceMatrix.Ask(null, f.regionCode(), null, service(f), f.areaPyeong() == null ? 1 : f.areaPyeong(),
                f.houseState(), f.housing(), f.addons());
        PriceMatrix.check(ask);
        Map<String, Object> p = new LinkedHashMap<>();
        put(p, "area_pyeong", f.areaPyeong());
        put(p, "region_code", f.regionCode());
        put(p, "service", f.service());
        put(p, "house_state", f.houseState());
        put(p, "housing", f.housing());
        put(p, "address", text(f.address(), ADDRESS_MAX, "address_too_long"));
        put(p, "message", text(f.message(), TEXT_MAX, "message_too_long"));
        put(p, "source", text(f.source(), NAME_MAX, "invalid_source"));
        String date = text(f.preferredDate(), 10, "invalid_date");
        if (date != null) {
            try {
                put(p, "preferred_date", LocalDate.parse(date).toString());
            } catch (DateTimeParseException e) {
                throw ApiError.badRequest("invalid_date");
            }
        }
        boolean priced = PRICED_KINDS.contains(f.kind()) && f.areaPyeong() != null;
        return new Checked(f.kind(), phone, text(f.name(), NAME_MAX, "name_too_long"), p, thirdParty, priced ? ask : null);
    }

    private static String service(LeadForm f) { return f.service() == null ? PriceMatrix.DEFAULT_SERVICE : f.service(); }

    private static void put(Map<String, Object> m, String k, Object v) {
        if (v != null) m.put(k, v);
    }

    /** Public: {@code {id, estimate: {total, low, high} | null}}. Off, 404; over the hourly budget, 429. */
    @PostMapping("/v1/leads")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        requireOn();
        // An IPv4 address or the IPv6 /64, so rotating addresses inside one network does not reset the budget.
        var addr = guard.ip(req).toCanonical();
        String ip = addr.isV4() ? addr.toString() : RateLimit.networkOf(addr);
        if (RateLimit.windowHits(db, IP_KEY_PREFIX + ip, IP_WINDOW) > PER_IP_PER_HOUR) throw ApiError.rateLimited();
        LeadForm f = StaffRoutes.strict(req, LeadForm.class);
        Checked c = check(f);
        Long source = c.payload().get("source") instanceof String s
                ? Sql.on(db, "SELECT id FROM inflow_sources WHERE name = $1 AND active", s).query(Long.class).optional().orElse(null) : null;
        PriceMatrix.Ask ask = c.ask();
        PriceMatrix.Quote q = ask == null ? null : PriceMatrix.quote(db, new PriceMatrix.Ask(ask.brandId(), ask.regionCode(), source, ask.service(),
                ask.pyeong(), ask.condition(), ask.housing(), ask.addons())).orElse(null);
        List<Object> options = q == null ? List.of() : q.addons().stream().map(a -> (Object) a.json()).toList();
        UUID id = Sql.on(db, """
                INSERT INTO leads (kind, phone, name, payload, options, estimate, inflow_source_id, ip_hash, third_party_at)
                VALUES ($1, $2, $3, $4, $5, $6, $7, $8, CASE WHEN $9 THEN now() END) RETURNING id""",
                c.kind(), c.phone(), c.name(), Sql.jsonb(c.payload()), Sql.jsonb(options), q == null ? null : q.total(), source,
                Crypto.secretDigest(cfg.dataKey(), IP_KEY_PREFIX + ip), c.thirdParty()).query(UUID.class).single();
        notify.send(Recipient.STAFF, "lead.created", Json.obj("lead_id", id.toString(), "kind", c.kind()));
        Object estimate = q == null ? null : Json.obj("total", q.total(), "low", q.low(), "high", q.high());
        return Http.json(201, Json.obj("id", id.toString(), "estimate", estimate));
    }

    private static final String COLS = """
            l.id, l.kind, l.phone, l.name, l.payload::text, l.options::text, l.estimate, l.status, l.assigned_to, s.name, l.handled_by,
            l.note, l.booking_id, l.created_at, l.updated_at
              FROM leads l LEFT JOIN staff s ON s.id = l.assigned_to""";

    private static String uuid(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        UUID u = rs.getObject(i, UUID.class);
        return u == null ? null : u.toString();
    }

    private static Map<String, Object> row(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", uuid(rs, 1));
        m.put("kind", rs.getString(2));
        m.put("phone", rs.getString(3));
        m.put("name", rs.getString(4));
        m.put("payload", SerdeJson.parse(rs.getString(5)));
        m.put("options", SerdeJson.parse(rs.getString(6)));
        m.put("estimate", rs.getObject(7) == null ? null : rs.getLong(7));
        m.put("status", rs.getString(8));
        m.put("assigned_to", uuid(rs, 9));
        m.put("assigned_name", rs.getString(10));
        m.put("handled_by", uuid(rs, 11));
        m.put("note", rs.getString(12));
        m.put("booking_id", uuid(rs, 13));
        m.put("created_at", rs.getObject(14, OffsetDateTime.class).toInstant().toString());
        m.put("updated_at", rs.getObject(15, OffsetDateTime.class).toInstant().toString());
        return m;
    }

    private Map<String, Object> load(UUID id) {
        return Sql.on(db, "SELECT " + COLS + " WHERE l.id = $1", id).query((rs, n) -> row(rs)).optional().orElseThrow(ApiError::notFound);
    }

    /** {@code ?status= &kind= &assigned=me|none &phone=<digits>}. New leads first, newest first, at most 200. */
    @GetMapping("/v1/admin/leads")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        Auth.Caller a = guard.staff(req);
        requireOn();
        Query q = Query.parse(req.getQueryString());
        String status = q.opt("status").orElse(null);
        String kind = q.opt("kind").orElse(null);
        String assigned = q.opt("assigned").orElse(null);
        String phone = q.opt("phone").map(p -> p.replaceAll("\\D", "")).filter(p -> !p.isEmpty()).orElse(null);
        if (status != null && !STATUSES.contains(status)) throw ApiError.badRequest("invalid_status");
        if (kind != null && !KINDS.contains(kind)) throw ApiError.badRequest("invalid_kind");
        if (assigned != null && !List.of("me", "none").contains(assigned)) throw ApiError.badRequest("invalid_assigned");
        List<Object> rows = Sql.on(db, "SELECT " + COLS + " " + """
                 WHERE ($1::text IS NULL OR l.status = $1) AND ($2::text IS NULL OR l.kind = $2)
                   AND ($3::text IS NULL OR ($3 = 'none' AND l.assigned_to IS NULL) OR ($3 = 'me' AND l.assigned_to = $4))
                   AND ($5::text IS NULL OR l.phone LIKE '%' || $5 || '%')
                 ORDER BY (l.status = 'new') DESC, l.created_at DESC LIMIT $6""", status, kind, assigned, a.id(), phone, LIST_LIMIT)
                .query((rs, n) -> (Object) row(rs)).list();
        return Http.json(200, Json.obj("items", rows));
    }

    /**
     * Fields left out stay as they are; {@code assigned_to} is a staff id, {@code "me"} or {@code ""} (nobody), {@code note}
     * {@code ""} clears it. A booking link without a status marks the lead converted.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    record LeadUpdate(String status, String assignedTo, String note, String bookingId) {}

    @PutMapping("/v1/admin/leads/{id}")
    public ResponseEntity<byte[]> update(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.staff(req);
        requireOn();
        UUID id = AuthRoutes.pathUuid(idText);
        LeadUpdate u = StaffRoutes.strict(req, LeadUpdate.class);
        Map<String, Object> cur = load(id);
        String status = u.status() == null ? (u.bookingId() != null ? "converted" : (String) cur.get("status")) : u.status();
        if (!STATUSES.contains(status)) throw ApiError.badRequest("invalid_status");
        UUID assigned = assignee(u.assignedTo(), cur, a);
        String note = u.note() == null ? (String) cur.get("note") : text(u.note(), TEXT_MAX, "note_too_long");
        UUID booking = u.bookingId() == null ? (cur.get("booking_id") == null ? null : UUID.fromString((String) cur.get("booking_id")))
                : AuthRoutes.pathUuid(u.bookingId());
        if (u.bookingId() != null && Sql.on(db, "SELECT count(*) FROM bookings WHERE id = $1", booking).query(Long.class).single() == 0) {
            throw ApiError.badRequest("invalid_booking");
        }
        Sql.on(db, """
                UPDATE leads SET status = $2, assigned_to = $3, note = $4, booking_id = $5, handled_by = $6, updated_at = now() WHERE id = $1""",
                id, status, assigned, note, booking, a.id()).update();
        Ops.audit(db, "staff", a.id(), "lead.update", id.toString(),
                Json.obj("status", status, "assigned_to", assigned == null ? null : assigned.toString(), "booking_id", booking == null ? null : booking.toString()));
        notify.send(Recipient.STAFF, "lead.updated", Json.obj("lead_id", id.toString()));
        return Http.json(200, load(id));
    }

    private UUID assignee(String raw, Map<String, Object> cur, Auth.Caller a) {
        if (raw == null) return cur.get("assigned_to") == null ? null : UUID.fromString((String) cur.get("assigned_to"));
        if (raw.isEmpty()) return null;
        if (raw.equals("me")) return a.id();
        UUID who = AuthRoutes.pathUuid(raw);
        if (Sql.on(db, "SELECT count(*) FROM staff WHERE id = $1", who).query(Long.class).single() == 0) throw ApiError.badRequest("invalid_staff");
        return who;
    }

    static final List<String> CSV_HEADER = List.of("접수", "종류", "상태", "이름", "전화", "주소", "평수", "희망일", "요청 사항", "견적");

    /**
     * Step-up. {@code ?kind=} (required) {@code &status=}: the CSV handed to the outside partner (blind seller, internet
     * counselor), oldest first, at most 5000 rows. Written to the audit log with the row count. Staff export only the
     * hand-off kinds (plan 2.2: no staff exports, Q4: the partner hand-off); a hand-off row without the customer's
     * 제3자 제공 consent is never in the file.
     */
    @GetMapping("/v1/admin/leads/export")
    public void export(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = guard.staff(req);
        requireOn();
        Query q = Query.parse(req.getQueryString());
        String kind = q.opt("kind").orElseThrow(() -> ApiError.badRequest("invalid_kind"));
        String status = q.opt("status").orElse(null);
        if (!KINDS.contains(kind)) throw ApiError.badRequest("invalid_kind");
        if (status != null && !STATUSES.contains(status)) throw ApiError.badRequest("invalid_status");
        if (a.role() != Auth.Role.STAFF_ADMIN && !HANDOFF_KINDS.contains(kind)) throw ApiError.forbidden();
        StepUp.requireStaffStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        List<List<Cell>> rows = new ArrayList<>();
        rows.add(CSV_HEADER.stream().map(h -> (Cell) new Cell.Text(h)).toList());
        rows.addAll(Sql.on(db, """
                SELECT to_char(created_at AT TIME ZONE 'Asia/Seoul', 'YYYY-MM-DD HH24:MI'), kind, status, COALESCE(name, ''), phone,
                       COALESCE(payload->>'address', ''), COALESCE(payload->>'area_pyeong', ''), COALESCE(payload->>'preferred_date', ''),
                       COALESCE(payload->>'message', ''), estimate
                  FROM leads WHERE kind = $1 AND ($2::text IS NULL OR status = $2) AND (NOT $4 OR third_party_at IS NOT NULL)
                 ORDER BY created_at LIMIT $3""", kind, status, EXPORT_LIMIT, HANDOFF_KINDS.contains(kind))
                .query((rs, n) -> {
                    List<Cell> r = new ArrayList<>();
                    for (int i = 1; i <= 9; i++) r.add(new Cell.Text(rs.getString(i)));
                    r.add(rs.getObject(10) == null ? new Cell.Text("") : new Cell.Number(rs.getLong(10)));
                    return r;
                }).list());
        Ops.audit(db, "staff", a.id(), "lead.export", kind, Json.obj("status", status, "rows", rows.size() - 1));
        CsvOut.download(res, "leads-" + kind, out -> out.rows(rows));
    }
}
