package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Telephony;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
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
 * The call desk's office side (M4.1, behind feature.call_desk; the console screens are M4.2). Admins register keyphones
 * (070), assign each to a desk and map the 050 numbers; the Centrex password is the developer's alone with a step-up and
 * is never returned. Staff read the call log and keep one memo per call, every earlier text kept and the edit audited.
 * M4.2: staff see the keyphone of their own desk only (plan 2.2) and read the 050 mapping; the log is searchable.
 */
@RestController
public class CallDeskRoutes {
    static final int MEMO_MAX = 2000;
    static final int LABEL_MAX = 40;
    static final int PASSWORD_MAX = 64;
    private static final int TOKEN_BYTES = 24;

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;

    public CallDeskRoutes(JdbcClient db, Config cfg, Guard guard) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
    }

    private void requireOn() {
        if (!Features.on(db, Features.CALL_DESK)) throw ApiError.notFound();
    }

    private static long pathId(String text) {
        try {
            long id = Long.parseLong(text);
            if (id > 0) return id;
        } catch (NumberFormatException e) {
            // falls through to 404
        }
        throw ApiError.notFound();
    }

    /** A JSON array (or object) the statement builds, parsed for the response. */
    private Object json(String sql, Object... args) { return SerdeJson.parse(Sql.on(db, sql, args).query(String.class).single()); }

    // ------------------------------------------------------------------ keyphones

    private static final String PHONE_JSON = """
            jsonb_build_object('id', p.id, 'number', p.number, 'exten', p.exten, 'label', p.label, 'staff_id', p.staff_id, 'staff_name', s.name,
                               'active', p.active, 'password_set', p.centrex_pass_enc IS NOT NULL, 'created_at', p.created_at)""";

    /** Admins: every keyphone; staff: the keyphones of their own desk (plan 2.2). */
    @GetMapping("/v1/admin/call-desk/phones")
    public ResponseEntity<byte[]> phones(HttpServletRequest req) {
        Auth.Caller a = guard.staff(req);
        requireOn();
        return Http.json(200, Json.obj("items", json("SELECT COALESCE(jsonb_agg(" + PHONE_JSON + " ORDER BY p.number), '[]')::text"
                + " FROM desk_phones p LEFT JOIN staff s ON s.id = p.staff_id WHERE $1 OR p.staff_id = $2", a.role() == Auth.Role.STAFF_ADMIN, a.id())));
    }

    /** {@code staff_id}: null keeps, "" clears, else a live staff id. */
    @JsonNaming(SnakeCaseStrategy.class)
    record PhoneInput(String number, String exten, String label, String staffId, Boolean active) {}

    /** A new keyphone and its ring callback token, shown this once (register it with Centrex as ?t=). */
    @PostMapping("/v1/admin/call-desk/phones")
    public ResponseEntity<byte[]> addPhone(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        requireOn();
        PhoneInput in = StaffRoutes.strict(req, PhoneInput.class);
        String number = Telephony.digitsOnly(in.number());
        if (number == null || number.length() < 8 || number.length() > 12) throw ApiError.badRequest("invalid_number");
        String token = Codec.b64url(Codec.random(TOKEN_BYTES));
        Long id = Sql.on(db, """
                INSERT INTO desk_phones (number, exten, label, staff_id, callback_token_hash, active) VALUES ($1, $2::text, $3, $4::uuid, $5, $6)
                ON CONFLICT (number) DO NOTHING RETURNING id""", number, exten(in.exten()), label(in.label()), staff(in.staffId()),
                Codec.sha256Hex(Codec.utf8(token)), in.active() == null || in.active()).query(Long.class).optional()
                .orElseThrow(() -> ApiError.conflict("number_taken"));
        Ops.audit(db, a.role().asStr(), a.id(), "call_desk.phone_add", id.toString(), Json.obj("number", number));
        return Http.json(201, Json.obj("phone", phone(id), "callback_token", token));
    }

    @PutMapping("/v1/admin/call-desk/phones/{id}")
    public ResponseEntity<byte[]> updatePhone(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        requireOn();
        long id = pathId(idText);
        PhoneInput in = StaffRoutes.strict(req, PhoneInput.class);
        if (in.number() != null) throw ApiError.badRequest("number_fixed");
        int n = Sql.on(db, """
                UPDATE desk_phones SET exten = CASE WHEN $2 THEN $3::text ELSE exten END, label = COALESCE($4::text, label),
                       staff_id = CASE WHEN $5 THEN $6::uuid ELSE staff_id END, active = COALESCE($7::boolean, active), updated_at = now()
                 WHERE id = $1""", id, in.exten() != null, exten(in.exten()), in.label() == null ? null : label(in.label()),
                in.staffId() != null, staff(in.staffId()), in.active()).update();
        if (n == 0) throw ApiError.notFound();
        Ops.audit(db, a.role().asStr(), a.id(), "call_desk.phone_update", Long.toString(id),
                Json.obj("staff_id", in.staffId(), "active", in.active()));
        return Http.json(200, phone(id));
    }

    /** A new ring callback token; the old one stops working at once. */
    @PostMapping("/v1/admin/call-desk/phones/{id}/callback-token")
    public ResponseEntity<byte[]> rotateToken(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        requireOn();
        long id = pathId(idText);
        String token = Codec.b64url(Codec.random(TOKEN_BYTES));
        if (Sql.on(db, "UPDATE desk_phones SET callback_token_hash = $2, updated_at = now() WHERE id = $1", id, Codec.sha256Hex(Codec.utf8(token))).update() == 0) {
            throw ApiError.notFound();
        }
        Ops.audit(db, a.role().asStr(), a.id(), "call_desk.callback_token", Long.toString(id), Json.obj());
        return Http.json(200, Json.obj("callback_token", token));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record PasswordInput(@Req String password) {}

    /** The keyphone's Centrex web password: the developer's, write-only, encrypted at rest; "" clears it. */
    @PutMapping("/v1/admin/call-desk/phones/{id}/centrex-password")
    public ResponseEntity<byte[]> setPassword(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.developerRank(req);
        requireOn();
        long id = pathId(idText);
        PasswordInput in = StaffRoutes.strict(req, PasswordInput.class);
        if (in.password().length() > PASSWORD_MAX || in.password().chars().anyMatch(Character::isISOControl)) throw ApiError.badRequest("invalid_password");
        if (Sql.on(db, "SELECT count(*) FROM desk_phones WHERE id = $1", id).query(Long.class).single() == 0) throw ApiError.notFound();
        // The single-use step-up is spent only after the input checks, so a typo does not cost the password prompt.
        guard.developer(req, a);
        String enc = in.password().isEmpty() ? null : Crypto.encrypt(cfg.dataKey(), Crypto.Aad.DESK_PHONE_PASSWORD, in.password());
        Sql.on(db, "UPDATE desk_phones SET centrex_pass_enc = $2::text, updated_at = now() WHERE id = $1", id, enc).update();
        Ops.audit(db, a.role().asStr(), a.id(), "call_desk.centrex_password", Long.toString(id), Json.obj("set", enc != null));
        return Http.json(200, phone(id));
    }

    private Object phone(long id) {
        return json("SELECT " + PHONE_JSON + "::text FROM desk_phones p LEFT JOIN staff s ON s.id = p.staff_id WHERE p.id = $1", id);
    }

    private static String exten(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String t = raw.strip();
        if (!t.matches("[0-9]{1,8}")) throw ApiError.badRequest("invalid_exten");
        return t;
    }

    private static String label(String raw) {
        String t = LeadRoutes.text(raw, LABEL_MAX, "label_too_long");
        return t == null ? "" : t;
    }

    /** null or "" = nobody; else a live staff row. */
    private UUID staff(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        UUID id = Auth.parseUuid(raw).orElseThrow(() -> ApiError.badRequest("invalid_staff"));
        if (Sql.on(db, "SELECT count(*) FROM staff WHERE id = $1 AND active", id).query(Long.class).single() == 0) throw ApiError.badRequest("invalid_staff");
        return id;
    }

    // ------------------------------------------------------------------ 050 numbers

    /** Staff read the mapping (plan 2.2 business settings); with the active brands, sources and regions to pick from. */
    @GetMapping("/v1/admin/call-desk/numbers")
    public ResponseEntity<byte[]> numbers(HttpServletRequest req) {
        guard.staff(req);
        requireOn();
        return Http.json(200, Json.obj("brands", json("SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'name', name) ORDER BY name), '[]')::text FROM brands WHERE active"),
                "sources", json("SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'name', name) ORDER BY name), '[]')::text FROM inflow_sources WHERE active"),
                "regions", json("SELECT COALESCE(jsonb_agg(jsonb_build_object('code', code, 'name', name) ORDER BY sort, code), '[]')::text FROM regions WHERE active"),
                "items", json("""
                SELECT COALESCE(jsonb_agg(jsonb_build_object('number', v.number, 'brand_id', v.brand_id, 'region_code', v.region_code,
                       'district', v.district, 'inflow_source_id', v.inflow_source_id, 'memo', v.memo, 'active', v.active,
                       'mapped', v.brand_id IS NOT NULL AND v.region_code IS NOT NULL AND v.inflow_source_id IS NOT NULL) ORDER BY v.number), '[]')::text
                  FROM virtual_numbers v""")));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record NumberInput(Long brandId, String regionCode, String district, Long inflowSourceId, String memo, Boolean active) {}

    /** Creates or replaces one 050's mapping (a field left out is cleared). Calls already logged keep their names. */
    @PutMapping("/v1/admin/call-desk/numbers/{number}")
    public ResponseEntity<byte[]> putNumber(HttpServletRequest req, @PathVariable("number") String raw) {
        Auth.Caller a = guard.admin(req);
        requireOn();
        String number = Telephony.digitsOnly(raw);
        if (number == null || number.length() < 8 || number.length() > 13) throw ApiError.badRequest("invalid_number");
        NumberInput in = StaffRoutes.strict(req, NumberInput.class);
        check("SELECT count(*) FROM brands WHERE id = $1", in.brandId(), "invalid_brand");
        check("SELECT count(*) FROM regions WHERE code = $1", in.regionCode(), "invalid_region");
        check("SELECT count(*) FROM inflow_sources WHERE id = $1", in.inflowSourceId(), "invalid_source");
        Sql.on(db, """
                INSERT INTO virtual_numbers (number, brand_id, region_code, district, inflow_source_id, memo, active)
                VALUES ($1, $2::bigint, $3::text, $4::text, $5::bigint, $6, $7)
                ON CONFLICT (number) DO UPDATE SET brand_id = EXCLUDED.brand_id, region_code = EXCLUDED.region_code, district = EXCLUDED.district,
                       inflow_source_id = EXCLUDED.inflow_source_id, memo = EXCLUDED.memo, active = EXCLUDED.active, updated_at = now()""",
                number, in.brandId(), in.regionCode(), LeadRoutes.text(in.district(), 30, "district_too_long"), in.inflowSourceId(),
                java.util.Objects.requireNonNullElse(LeadRoutes.text(in.memo(), 200, "memo_too_long"), ""), in.active() == null || in.active()).update();
        Ops.audit(db, a.role().asStr(), a.id(), "call_desk.number", number,
                Json.obj("brand_id", in.brandId(), "region_code", in.regionCode(), "inflow_source_id", in.inflowSourceId()));
        return Http.json(200, Json.obj("number", number));
    }

    private void check(String sql, Object value, String code) {
        if (value != null && Sql.on(db, sql, value).query(Long.class).single() == 0) throw ApiError.badRequest(code);
    }

    // ------------------------------------------------------------------ call log and memos

    private static final String CALL_JSON = """
            jsonb_build_object('id', c.id, 'caller', c.caller, 'virtual_number', c.virtual_number, 'brand_name', c.brand_name,
                               'region_name', c.region_name, 'district', c.district, 'inflow_source_name', c.inflow_source_name, 'status', c.status,
                               'started_at', c.started_at, 'connected_at', c.connected_at, 'ended_at', c.ended_at, 'in_duration_sec', c.in_duration_sec,
                               'answered_phone_id', c.answered_phone_id, 'answered_by', c.answered_by, 'answered_by_name', ab.name, 'memo', m.body,
                               'memo_revision', m.revision)""";
    private static final String CALL_FROM = " FROM calls c LEFT JOIN call_memos m ON m.call_id = c.id LEFT JOIN staff ab ON ab.id = c.answered_by";
    static final int PAGE = 100;

    /**
     * {@code ?caller=} (3+ digits anywhere in the number) {@code &q=} (memo words) {@code &status= &from= &to=} (KST dates)
     * {@code &mine=true} (answered by me or rung on my desk) {@code &before=<id>}; newest first, 100 a page, {@code next} the
     * {@code before} of the next page or null.
     */
    @GetMapping("/v1/admin/calls")
    public ResponseEntity<byte[]> calls(HttpServletRequest req) {
        Auth.Caller a = guard.staff(req);
        requireOn();
        Query q = Query.parse(req.getQueryString());
        String caller = q.opt("caller").map(Telephony::normalizeCaller).orElse(null);
        if (q.opt("caller").isPresent() && (caller == null || caller.length() < 3)) throw ApiError.badRequest("invalid_caller");
        String memo = q.opt("q").map(String::strip).filter(t -> !t.isEmpty()).orElse(null);
        if (memo != null && memo.length() > 50) throw ApiError.badRequest("invalid_query");
        String status = q.opt("status").orElse(null);
        if (status != null && !java.util.List.of("ringing", "answered", "missed", "unknown").contains(status)) throw ApiError.badRequest("invalid_status");
        java.time.LocalDate from = q.opt("from").map(d -> malkkeum.api.core.RustTime.parseNaiveDate(d).orElseThrow(Query::bad)).orElse(null);
        java.time.LocalDate to = q.opt("to").map(d -> malkkeum.api.core.RustTime.parseNaiveDate(d).orElseThrow(Query::bad)).orElse(null);
        long before = q.opt("before").map(CallDeskRoutes::pathId).orElse(Long.MAX_VALUE);
        boolean mine = q.opt("mine").map("true"::equals).orElse(false);
        Object items = json("SELECT COALESCE(jsonb_agg(x.j ORDER BY x.id DESC), '[]')::text FROM (SELECT c.id, " + CALL_JSON + " AS j" + CALL_FROM + " " + """
                 WHERE c.id < $1 AND ($2::text IS NULL OR c.caller LIKE '%' || $2 || '%') AND ($3::text IS NULL OR c.status = $3)
                   AND ($4::text IS NULL OR m.body ILIKE '%' || replace(replace(replace($4, '\\', '\\\\'), '%', '\\%'), '_', '\\_') || '%')
                   AND ($5::date IS NULL OR c.started_at >= ($5::date)::timestamp AT TIME ZONE 'Asia/Seoul')
                   AND ($6::date IS NULL OR c.started_at < ($6::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
                   AND (NOT $7 OR c.answered_by = $8 OR EXISTS (SELECT 1 FROM call_rings r JOIN desk_phones p ON p.id = r.phone_id
                                                              WHERE r.call_id = c.id AND p.staff_id = $8))
                 ORDER BY c.id DESC LIMIT $9) x""", before, caller, status, memo, from, to, mine, a.id(), PAGE);
        List<?> rows = (List<?>) items;
        Object next = rows.size() == PAGE ? Json.at(rows.get(PAGE - 1), "id") : null;
        return Http.json(200, Json.obj("items", rows, "next", next));
    }

    @GetMapping("/v1/admin/calls/{id}")
    public ResponseEntity<byte[]> call(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.staff(req);
        requireOn();
        return Http.json(200, detail(pathId(idText)));
    }

    private Object detail(long id) {
        String text = Sql.on(db, "SELECT (" + CALL_JSON + """
                 || jsonb_build_object(
                    'rings', (SELECT COALESCE(jsonb_agg(jsonb_build_object('phone_id', r.phone_id, 'staff_id', r.staff_id, 'rang_at', r.rang_at,
                              'label', p.label, 'number', p.number, 'staff_name', rs.name) ORDER BY r.rang_at), '[]')
                                FROM call_rings r JOIN desk_phones p ON p.id = r.phone_id LEFT JOIN staff rs ON rs.id = r.staff_id WHERE r.call_id = c.id),
                    'memo_history', (SELECT COALESCE(jsonb_agg(jsonb_build_object('revision', h.revision, 'body', h.body, 'written_by', h.written_by,
                              'written_by_name', w.name, 'written_at', h.written_at) ORDER BY h.revision DESC), '[]')
                                FROM call_memo_revisions h LEFT JOIN staff w ON w.id = h.written_by WHERE h.call_id = c.id)))::text""" + CALL_FROM
                + " WHERE c.id = $1", id).query(String.class).optional()
                .orElseThrow(ApiError::notFound);
        return SerdeJson.parse(text);
    }

    /** {@code brand_id}: null keeps; {@code answered_by}: null keeps, "" clears, else a live staff id. */
    @JsonNaming(SnakeCaseStrategy.class)
    record AttributionInput(Long brandId, String answeredBy) {}

    /** A person's correction of the brand or who answered; marked manual, so a later CDR or ring never overwrites it. */
    @PutMapping("/v1/admin/calls/{id}/attribution")
    public ResponseEntity<byte[]> attribution(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.staff(req);
        requireOn();
        long id = pathId(idText);
        AttributionInput in = StaffRoutes.strict(req, AttributionInput.class);
        check("SELECT count(*) FROM brands WHERE id = $1", in.brandId(), "invalid_brand");
        int n = Sql.on(db, """
                UPDATE calls SET brand_id = CASE WHEN $2::bigint IS NULL THEN brand_id ELSE $2 END,
                       brand_name = CASE WHEN $2::bigint IS NULL THEN brand_name ELSE (SELECT name FROM brands WHERE id = $2) END,
                       brand_source = CASE WHEN $2::bigint IS NULL THEN brand_source ELSE 'manual' END,
                       answered_by = CASE WHEN $3 THEN $4::uuid ELSE answered_by END,
                       answered_by_source = CASE WHEN $3 THEN 'manual' ELSE answered_by_source END
                 WHERE id = $1""", id, in.brandId(), in.answeredBy() != null, staff(in.answeredBy())).update();
        if (n == 0) throw ApiError.notFound();
        Ops.audit(db, a.role().asStr(), a.id(), "call.attribution", Long.toString(id), Json.obj("brand_id", in.brandId(), "answered_by", in.answeredBy()));
        return Http.json(200, detail(id));
    }

    /** {@code revision}: the one the editor started from (0 for none); a newer one answers 409 memo_changed with the current call. */
    @JsonNaming(SnakeCaseStrategy.class)
    record MemoInput(@Req String body, @Req int revision) {}

    @PutMapping("/v1/admin/calls/{id}/memo")
    public ResponseEntity<byte[]> memo(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.staff(req);
        requireOn();
        long id = pathId(idText);
        MemoInput in = StaffRoutes.strict(req, MemoInput.class);
        String body = in.body().strip();
        if (body.codePointCount(0, body.length()) > MEMO_MAX) throw ApiError.badRequest("memo_too_long");
        if (in.revision() < 0 || in.revision() >= 1_000_000) throw ApiError.badRequest("invalid_revision");
        if (Sql.on(db, "SELECT count(*) FROM calls WHERE id = $1", id).query(Long.class).single() == 0) throw ApiError.notFound();
        int next = in.revision() + 1;
        if (!writeMemo(db, id, body, in.revision(), a.id())) throw ApiError.conflict("memo_changed", Json.obj("call", detail(id)));
        Ops.audit(db, a.role().asStr(), a.id(), "call.memo", Long.toString(id), Json.obj("revision", next));
        return Http.json(200, detail(id));
    }

    /**
     * Saves {@code body} as the memo revision after {@code revision} (0 = none yet) and keeps it in the history; false
     * when another save got there first. The revision check is in the statement: two editors starting from the same
     * text cannot both win. Also the counselor desk's memo save (DeskCallRoutes).
     */
    static boolean writeMemo(JdbcClient db, long id, String body, int revision, UUID by) {
        return Sql.on(db, """
                WITH m AS (INSERT INTO call_memos (call_id, body, revision, updated_by)
                           SELECT $1, $2, $3, $4 WHERE $3 = 1 OR EXISTS (SELECT 1 FROM call_memos WHERE call_id = $1)
                           ON CONFLICT (call_id) DO UPDATE SET body = EXCLUDED.body, revision = EXCLUDED.revision, updated_by = EXCLUDED.updated_by,
                                  updated_at = now()
                            WHERE call_memos.revision = $3 - 1
                           RETURNING call_id)
                INSERT INTO call_memo_revisions (call_id, revision, body, written_by) SELECT call_id, $3, $2, $4 FROM m""",
                id, body, revision + 1, by).update() > 0;
    }
}
