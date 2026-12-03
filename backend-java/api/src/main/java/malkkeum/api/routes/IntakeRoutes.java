package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The customer intake link (기재사항, M2.2), behind {@code feature.intake_link}. Staff issue a link for one booking
 * ({@code https://DOMAIN/intake#<token>}, 7 days; a new link replaces the old one); the customer opens the public page
 * with no account and fills in or confirms the address (juso search through the server), house details, visit
 * preferences, depositor, notes and an encrypted door code, after the PIPA notice and the contract consent. The token
 * travels in POST bodies only, never in a URL the server or a proxy logs. Java only: the Rust reference has no such routes.
 */
@RestController
public class IntakeRoutes {
    static final Duration LINK_TTL = Duration.ofDays(7);
    private static final int LIST_LIMIT = 100;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final AddressRoutes address;

    public IntakeRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, AddressRoutes address) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.address = address;
    }

    /** The booking behind a link, as the page and its gate read it. */
    record Linked(UUID id, UUID userId, String number, String serviceCode, LocalDate visitDate, short startHour, short status, Instant expiresAt,
            Instant submittedAt, Object address, String districtCode, BigDecimal area, String houseState, String timeSlot, String depositor,
            Object notes, boolean codeSet, Long contractId, Object answers, String stage) {}

    private static final String LINKED = """
            SELECT id, user_id, number, service_code, visit_date, start_hour, status, intake_expires_at, intake_submitted_at, address, district_code,
                   area_pyeong_customer, house_state, time_slot, depositor_name, visit_notes, access_code_enc IS NOT NULL, contract_id, intake_answers, stage
              FROM bookings""";

    private static Linked map(ResultSet rs, int n) throws SQLException {
        return new Linked(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class),
                rs.getShort(6), rs.getShort(7), BookingRow.ts(rs, 8), BookingRow.ts(rs, 9), BookingRow.json(rs, 10), rs.getString(11), rs.getBigDecimal(12),
                rs.getString(13), rs.getString(14), rs.getString(15), BookingRow.json(rs, 16), rs.getBoolean(17), BookingRow.int8(rs, 18),
                BookingRow.json(rs, 19), rs.getString(20));
    }

    record Contract(long id, String title, UUID uploadId, String file) {}

    /** The booking's own contract, else the newest active one; null when the office keeps none (then only the PIPA notice). */
    private static Contract contract(JdbcClient c, Long bookingContract) {
        return Sql.on(c, """
                SELECT k.id, k.title, k.upload_id, u.file FROM contracts k LEFT JOIN uploads u ON u.id = k.upload_id
                 WHERE ($1::bigint IS NOT NULL AND k.id = $1) OR ($1::bigint IS NULL AND k.active)
                 ORDER BY k.created_at DESC, k.id DESC LIMIT 1""", bookingContract)
                .query((rs, n) -> new Contract(rs.getLong(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4))).optional().orElse(null);
    }

    private void requireOn() {
        if (!Features.on(db, Features.INTAKE_LINK)) throw ApiError.notFound();
    }

    /** The booking a token opens (404 for an unknown, malformed or replaced token); {@code lock} holds it to commit. */
    private static Linked byToken(JdbcClient c, String token, boolean lock) {
        if (!Intake.wellFormed(token)) throw ApiError.notFound();
        return Sql.on(c, LINKED + " WHERE intake_token_hash = $1" + (lock ? " FOR UPDATE" : ""), Intake.hash(token)).query(IntakeRoutes::map)
                .optional().orElseThrow(ApiError::notFound);
    }

    private static String closed(Linked b) {
        return Intake.closedReason(b.status(), b.visitDate(), b.expiresAt(), Instant.now(), RustTime.todayKst());
    }

    private static String iso(Instant t) { return t == null ? null : t.toString(); }

    private static OffsetDateTime odt(Instant t) { return OffsetDateTime.ofInstant(t, ZoneOffset.UTC); }

    // ------------------------------------------------------------------ public page (no account)

    record TokenOnly(@Req String token) {}

    record Search(@Req String token, String q, Long page) {}

    /** What the page shows. A booking past the gate shows no personal details to whoever still holds the link. */
    private Map<String, Object> pageView(Linked b, boolean editable) {
        Map<String, Object> v = Json.obj("number", b.number(), "service_code", b.serviceCode(), "visit_date", String.valueOf(b.visitDate()),
                "start_hour", (long) b.startHour(), "editable", editable, "submitted_at", iso(b.submittedAt()), "pipa_version", Intake.PIPA_VERSION);
        if (!editable) return v;
        Contract k = contract(db, b.contractId());
        v.put("expires_at", iso(b.expiresAt()));
        v.put("address", Json.obj("road_address", Json.str(b.address(), "road_address"), "detail", Json.str(b.address(), "detail"),
                "zip_code", Json.str(b.address(), "zip_code")));
        v.put("area_pyeong", b.area() == null ? null : b.area().doubleValue());
        v.put("house_state", b.houseState());
        v.put("time_slot", b.timeSlot());
        v.put("preferred_date", Json.str(b.answers(), "preferred_date"));
        v.put("depositor_name", b.depositor());
        v.put("parking", Json.str(b.notes(), "parking"));
        v.put("request", Json.str(b.notes(), "other"));
        v.put("entry_code_set", b.codeSet());
        v.put("contract", k == null ? null : Json.obj("id", k.id(), "title", k.title(),
                "image_url", Intake.contractImage(cfg.dataKey(), k.file(), Instant.now().getEpochSecond())));
        return v;
    }

    @PostMapping("/v1/public/intake")
    public ResponseEntity<byte[]> view(HttpServletRequest req) {
        requireOn();
        Linked b = byToken(db, StaffRoutes.strict(req, TokenOnly.class).token(), false);
        String why = closed(b);
        if ("intake_expired".equals(why)) throw ApiError.conflict(why);
        return Http.json(200, pageView(b, why == null));
    }

    /** 도로명주소 search for the page: the same proxy as the app's, limited per booking (no account behind the link). */
    @PostMapping("/v1/public/intake/address-search")
    public ResponseEntity<byte[]> addressSearch(HttpServletRequest req) {
        requireOn();
        Search s = StaffRoutes.strict(req, Search.class);
        Linked b = byToken(db, s.token(), false);
        String why = closed(b);
        if (why != null) throw ApiError.conflict(why);
        return Http.json(200, address.lookup(b.id(), s.q() == null ? "" : s.q(), s.page(), true));
    }

    /**
     * Saves the page. The gate is checked again under the row lock; the contract shown must still be the one that applies
     * (409 contract_changed, the page reloads) and be agreed to. Every submit before the gate closes replaces the last.
     */
    @PostMapping("/v1/public/intake/submit")
    public ResponseEntity<byte[]> submit(HttpServletRequest req) {
        requireOn();
        Intake.Submit s = StaffRoutes.strict(req, Intake.Submit.class);
        if (!Intake.wellFormed(s.token())) throw ApiError.notFound();
        Intake.Checked c = Intake.check(s, RustTime.todayKst());
        return Http.json(200, pageView(save(() -> byToken(db, s.token(), true), s, c, "intake_link"), true));
    }

    /** The gate under the row lock, the contract check, the write, and the booking as it now reads (still locked). */
    private Linked save(Supplier<Linked> lockRow, Intake.Submit s, Intake.Checked c, String via) {
        return tx.execute(st -> {
            Linked b = lockRow.get();
            String why = closed(b);
            if (why != null) throw ApiError.conflict(why);
            Contract k = contract(db, b.contractId());
            if (k != null && !Objects.equals(s.contractId(), k.id())) throw ApiError.conflict("contract_changed");
            if (k != null && !Boolean.TRUE.equals(s.contractAgreed())) throw ApiError.badRequest("contract_consent_required");
            write(b, c, k, via);
            return lockRow.get();
        });
    }

    // ------------------------------------------------------------------ customer app (M6.2, feature.app_intake)

    /**
     * The signed-in customer's own booking while an office link for it is out: the app shows the same form inside the
     * booking. Switch off, no link, someone else's booking or an unknown id: the same 404.
     */
    private Linked owned(UUID id, UUID user, boolean lock) {
        if (!Features.on(db, Features.INTAKE_LINK) || !Features.on(db, Features.APP_INTAKE)) throw ApiError.notFound();
        return Sql.on(db, LINKED + " WHERE id = $1 AND user_id = $2 AND intake_token_hash IS NOT NULL" + (lock ? " FOR UPDATE" : ""), id, user)
                .query(IntakeRoutes::map).optional().orElseThrow(ApiError::notFound);
    }

    /** The form for the booking screen; an expired or revoked link shows nothing (404), a closed one reads only. */
    @GetMapping("/v1/bookings/{id}/intake")
    public ResponseEntity<byte[]> appView(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        Linked b = owned(BookingRoutes.path(idText), a.id(), false);
        String why = closed(b);
        if ("intake_expired".equals(why)) throw ApiError.notFound();
        return Http.json(200, pageView(b, why == null));
    }

    /** Saves the form from the app: the link page's body without its token, the same checks and consent snapshot. */
    @PostMapping("/v1/bookings/{id}/intake")
    public ResponseEntity<byte[]> appSubmit(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = BookingRoutes.path(idText);
        owned(id, a.id(), false);
        Intake.Submit s = StaffRoutes.strict(req, Intake.Submit.class);
        Intake.Checked c = Intake.check(s, RustTime.todayKst());
        return Http.json(200, pageView(save(() -> owned(id, a.id(), true), s, c, "app"), true));
    }

    private void write(Linked b, Intake.Checked c, Contract k, String via) {
        Instant now = Instant.now();
        String enc = c.entryCode() == null || c.entryCode().isEmpty() ? c.entryCode() : Crypto.encrypt(cfg.dataKey(), Crypto.Aad.ACCESS_CODE, c.entryCode());
        // Road, detail and zip go into the booking's address; its district code stays (prices and matching use it), so a
        // juso district that differs is kept apart for the office to look at.
        Map<String, Object> addr = new TreeMap<>(Json.obj("road_address", c.road()));
        if (c.detail() != null) addr.put("detail", c.detail());
        if (c.zip() != null) addr.put("zip_code", c.zip());
        String otherDistrict = c.district() != null && !c.district().equals(b.districtCode()) ? c.district() : null;
        // A typed road drops the old zip and legal-dong codes and is flagged, so the office checks its district by hand.
        String storedRoad = Json.str(b.address(), "road_address");
        boolean dropCodes = Intake.typedNewRoad(storedRoad, c);
        boolean unverified = Intake.addressUnverified(storedRoad, c, Boolean.TRUE.equals(Json.at(b.answers(), "address_unverified")));
        Map<String, Object> answers = Json.obj("preferred_date", c.preferredDate() == null ? null : c.preferredDate().toString(),
                "juso_district_code", otherDistrict, "pipa_version", Intake.PIPA_VERSION);
        if (unverified) answers.put("address_unverified", true);
        Map<String, Object> snapshot = Json.obj("pipa_version", Intake.PIPA_VERSION, "pipa_agreed_at", now.toString(),
                "contract", k == null ? null : Json.obj("id", k.id(), "title", k.title(), "upload_id", k.uploadId() == null ? null : k.uploadId().toString(),
                        "file", k.file()),
                "contract_agreed_at", k == null ? null : now.toString(), "via", via);
        @SuppressWarnings("unchecked")
        Map<String, Object> current = b.notes() instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        String stage = Intake.nextStage(b.stage());
        Sql.on(db, """
                UPDATE bookings SET address = CASE WHEN $15::boolean THEN address - 'zip_code' ELSE address END || $2,
                       legal_dong_code = CASE WHEN $15::boolean THEN NULL ELSE COALESCE($3::text, legal_dong_code) END,
                       area_pyeong_customer = COALESCE($4::numeric, area_pyeong_customer), house_state = COALESCE($5::text, house_state),
                       time_slot = COALESCE($6::text, time_slot),
                       depositor_name = CASE WHEN $7::text IS NULL THEN depositor_name ELSE NULLIF($7::text, '') END,
                       visit_notes = $8, access_code_enc = CASE WHEN $9::text IS NULL THEN access_code_enc ELSE NULLIF($9::text, '') END,
                       contract_id = COALESCE(contract_id, $10::bigint),
                       contract_agreed_at = CASE WHEN $10::bigint IS NULL THEN contract_agreed_at ELSE $11::timestamptz END,
                       contract_snapshot = $12, intake_answers = $13, intake_submitted_at = $11::timestamptz, stage = $14::text,
                       version = version + 1, updated_at = now()
                 WHERE id = $1""",
                b.id(), Sql.jsonb(addr), c.legalDong(), c.area(), c.houseState(), c.timeSlot(), c.depositor(),
                Sql.jsonb(Intake.notes(current, c.parking(), c.request())), enc, k == null ? null : k.id(), odt(now), Sql.jsonb(snapshot),
                Sql.jsonb(answers), stage, dropCodes).update();
        if (!Objects.equals(stage, b.stage())) {
            BookingEvents.append(db, b.id(), "stage", b.stage(), stage, "customer", b.userId(), null, Json.obj("via", via));
        }
    }

    // ------------------------------------------------------------------ console

    private String linkBase() {
        String base = cfg.publicBaseUrl();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    /**
     * A new link for the booking (the old one stops working), only while the page could still change it. The token is
     * shown once, here; the server keeps only its hash.
     */
    @PostMapping("/v1/admin/bookings/{id}/intake-link")
    public ResponseEntity<byte[]> issue(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        requireOn();
        String token = Intake.newToken();
        Instant expires = Instant.now().plus(LINK_TTL);
        tx.executeWithoutResult(s -> {
            record Gate(short status, LocalDate visit) {}
            Gate g = Sql.on(db, "SELECT status, visit_date FROM bookings WHERE id = $1 FOR UPDATE", id)
                    .query((rs, n) -> new Gate(rs.getShort(1), rs.getObject(2, LocalDate.class))).optional().orElseThrow(ApiError::notFound);
            String why = Intake.closedReason(g.status(), g.visit(), expires, Instant.now(), RustTime.todayKst());
            if (why != null) throw ApiError.conflict(why);
            Sql.on(db, "UPDATE bookings SET intake_token_hash = $2, intake_expires_at = $3, updated_at = now() WHERE id = $1",
                    id, Intake.hash(token), odt(expires)).update();
            Ops.audit(db, "staff", st.id(), "intake.link_issued", id.toString(), Json.obj("expires_at", expires.toString()));
        });
        return Http.json(200, Json.obj("url", linkBase() + "/intake#" + token, "expires_at", expires.toString()));
    }

    /** Stops the link at once (a wrong number texted, a customer who asks). */
    @DeleteMapping("/v1/admin/bookings/{id}/intake-link")
    public ResponseEntity<byte[]> revoke(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        requireOn();
        int n = Sql.on(db, "UPDATE bookings SET intake_token_hash = NULL, intake_expires_at = NULL, updated_at = now() WHERE id = $1", id).update();
        if (n == 0) throw ApiError.notFound();
        Ops.audit(db, "staff", st.id(), "intake.link_revoked", id.toString(), Json.obj());
        return ResponseEntity.status(204).build();
    }

    /**
     * The link state and what the customer sent, for the booking detail. {@code enabled} false: the console hides the card.
     * The door code stays sealed (its reveal has its own audited route); reading a submission is recorded (PIPA 제29조).
     */
    @GetMapping("/v1/admin/bookings/{id}/intake")
    public ResponseEntity<byte[]> staffView(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        if (!Features.on(db, Features.INTAKE_LINK)) return Http.json(200, Json.obj("enabled", false));
        Map<String, Object> v = Sql.on(db, """
                SELECT intake_token_hash IS NOT NULL, intake_expires_at, intake_submitted_at, area_pyeong_customer, house_state, time_slot,
                       depositor_name, legal_dong_code, intake_answers, contract_snapshot, access_code_enc IS NOT NULL, status, visit_date
                  FROM bookings WHERE id = $1""", id).query((rs, n) -> {
            Instant expires = BookingRow.ts(rs, 2);
            boolean active = rs.getBoolean(1) && expires != null && Instant.now().isBefore(expires);
            BigDecimal area = rs.getBigDecimal(4);
            // Whether a new link could be issued now: the page's gate with a fresh expiry.
            boolean canIssue = Intake.closedReason(rs.getShort(12), rs.getObject(13, LocalDate.class), Instant.now().plus(LINK_TTL), Instant.now(),
                    RustTime.todayKst()) == null;
            return Json.obj("enabled", true, "link_active", active, "expires_at", active ? iso(expires) : null, "can_issue", canIssue,
                    "submitted_at", iso(BookingRow.ts(rs, 3)), "area_pyeong", area == null ? null : area.doubleValue(), "house_state", rs.getString(5),
                    "time_slot", rs.getString(6), "depositor_name", rs.getString(7), "legal_dong_code", rs.getString(8),
                    "answers", BookingRow.json(rs, 9), "contract_snapshot", BookingRow.json(rs, 10), "entry_code_set", rs.getBoolean(11));
        }).optional().orElseThrow(ApiError::notFound);
        if (v.get("submitted_at") != null) {
            Ops.audit(db, "staff", st.id(), "customer.pii_view", id.toString(), Json.obj("fields", List.of("depositor_name"), "via", "intake"));
        }
        return Http.json(200, v);
    }

    /** {@code ?state=submitted} (newest first) or {@code pending} (a live link, nothing sent yet): the console's 기재사항 list. */
    @GetMapping("/v1/admin/intake")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.staff(req);
        String state = Query.parse(req.getQueryString()).opt("state").orElse("submitted");
        if (!List.of("submitted", "pending").contains(state)) throw ApiError.badRequest("invalid_state");
        if (!Features.on(db, Features.INTAKE_LINK)) return Http.json(200, Json.obj("enabled", false, "items", List.of()));
        String where = state.equals("submitted") ? "intake_submitted_at IS NOT NULL ORDER BY intake_submitted_at DESC"
                : "intake_submitted_at IS NULL AND intake_token_hash IS NOT NULL AND intake_expires_at > now() ORDER BY intake_expires_at";
        List<Object> items = Sql.on(db, "SELECT id, number, service_code, visit_date, start_hour, status, intake_submitted_at, intake_expires_at FROM bookings WHERE "
                + where + " LIMIT $1", LIST_LIMIT).query((rs, n) -> (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "number", rs.getString(2),
                        "service_code", rs.getString(3), "visit_date", String.valueOf(rs.getObject(4, LocalDate.class)), "start_hour", (long) rs.getShort(5),
                        "status", (long) rs.getShort(6), "submitted_at", iso(BookingRow.ts(rs, 7)), "expires_at", iso(BookingRow.ts(rs, 8)))).list();
        return Http.json(200, Json.obj("enabled", true, "items", items));
    }
}
