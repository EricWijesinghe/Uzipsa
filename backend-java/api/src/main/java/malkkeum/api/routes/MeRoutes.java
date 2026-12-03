package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.privacy.Privacy;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import malkkeum.domain.coupon.Coupon;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Customer account: profile, phone, addresses, coupons, devices, notifications, consents and the data export. rust:
 * routes/me.rs (the saved-card routes belong to the billing slice) + privacy.rs::{get_consents, put_consents, export}.
 */
@RestController
public class MeRoutes {
    static final List<String> SUPPORTED_LOCALES = List.of("ko", "en");
    static final int MAX_NAME_LEN = 40;
    static final int MAX_ADDRESS_LEN = 200;
    static final int MAX_PUSH_TOKEN = 4096;
    static final String ADDRESS_COLS = "id, kind, label, road_address, detail, district_code, size_pyeong, household";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final AuthRoutes auth;
    private final Privacy privacy;

    public MeRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, AuthRoutes auth, Privacy privacy) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
        this.auth = auth;
        this.privacy = privacy;
    }

    private Map<String, Object> profile(UUID id) {
        return Sql.on(db, """
                SELECT id, phone, phone IS NOT NULL AS phone_verified, identity_verified_at IS NOT NULL AS identity_verified, name, email, locale, created_at,
                                ARRAY(SELECT DISTINCT i.provider FROM user_identities i WHERE i.role = 'customer' AND i.subject_id = users.id ORDER BY 1) AS logins
                         FROM users WHERE id = $1 AND deleted_at IS NULL""", id)
                .query((rs, n) -> {
                    List<Object> logins = new ArrayList<>();
                    for (Object o : (Object[]) rs.getArray(9).getArray()) logins.add(o);
                    return Json.obj("id", rs.getObject(1, UUID.class).toString(), "phone", rs.getString(2), "phone_verified", rs.getBoolean(3),
                            "identity_verified", rs.getBoolean(4), "name", rs.getString(5), "email", rs.getString(6), "locale", rs.getString(7),
                            "created_at", BookingRow.ts(rs, 8).toString(), "logins", logins);
                }).optional().orElseThrow(ApiError::notFound);
    }

    @GetMapping("/v1/me")
    public ResponseEntity<byte[]> profile(HttpServletRequest req) { return Http.json(200, profile(guard.customer(req).id())); }

    @JsonNaming(SnakeCaseStrategy.class)
    record PhoneBind(@Req String phone, @Req String code) {}

    /** Binds a phone number proven by a login code. A number held by another account is a conflict. */
    @PostMapping("/v1/me/phone")
    public ResponseEntity<byte[]> bindPhone(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        PhoneBind b = BookingRoutes.strictBody(req, PhoneBind.class);
        String phone = Auth.normalizePhone(b.phone()).orElseThrow(() -> ApiError.badRequest("invalid_phone"));
        auth.consumeOtp(phone, b.code());
        try {
            Sql.on(db, "UPDATE users SET phone = $2 WHERE id = $1 AND deleted_at IS NULL", a.id(), phone).update();
        } catch (DuplicateKeyException e) {
            throw ApiError.conflict("phone_taken");
        }
        return Http.json(200, profile(a.id()));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ProfilePatch(String name, String email, String locale) {}

    @PatchMapping("/v1/me")
    public ResponseEntity<byte[]> updateProfile(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        ProfilePatch p = BookingRoutes.strictBody(req, ProfilePatch.class);
        if (p.name() != null && Text.charCount(p.name()) > MAX_NAME_LEN) throw ApiError.badRequest("name_too_long");
        if (p.email() != null && !p.email().isEmpty() && !p.email().contains("@")) throw ApiError.badRequest("invalid_email");
        if (p.locale() != null && !SUPPORTED_LOCALES.contains(p.locale())) throw ApiError.badRequest("invalid_locale");
        boolean welcomeFirstTime = p.name() != null && !RustStr.trim(p.name()).isEmpty();
        Sql.on(db, "UPDATE users SET name = COALESCE($2, name), email = COALESCE($3, email), locale = COALESCE($4, locale) WHERE id = $1",
                a.id(), p.name() == null ? null : RustStr.trim(p.name()), p.email(), p.locale()).update();
        if (welcomeFirstTime) issueWelcomePack(a.id());
        return Http.json(200, profile(a.id()));
    }

    /** Spec rule 5: welcome pack once per account, issued when sign-up completes. */
    void issueWelcomePack(UUID user) {
        tx.executeWithoutResult(s -> {
            int claimed = Sql.on(db, "UPDATE users SET welcome_issued = TRUE WHERE id = $1 AND NOT welcome_issued", user).update();
            if (claimed != 1) return;
            Coupon.WelcomePack pack = GrowthRoutes.loadSetting(db, GrowthRoutes.WELCOME_PACK_KEY, Coupon.WelcomePack.class, Coupon.WelcomePack.defaults());
            for (Coupon c : pack.issue(Instant.now())) {
                String name = c.serviceCode() != null ? "welcome_studio" : "welcome_any";
                Sql.on(db, "INSERT INTO coupons (user_id, name, amount, service_code, campaign, issued_at, expires_at) VALUES ($1,$2,$3,$4,'welcome',$5,$6)",
                        user, name, c.amount().value(), c.serviceCode(), BookingCore.utc(c.issuedAt()), BookingCore.utc(c.expiresAt())).update();
            }
            // x07a 가입하면: the console's sign-up coupon kinds, with the pack.
            CouponKindRoutes.give(db, user, "signup");
        });
    }

    /** PIPA: account deletion anonymises personal data; bookings are kept for accounting. */
    @DeleteMapping("/v1/me")
    public ResponseEntity<byte[]> deleteAccount(HttpServletRequest req) {
        privacy.deleteAccount(guard.customer(req).id());
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ addresses

    static Object address(ResultSet rs, int n) throws SQLException {
        return Json.obj("id", rs.getObject(1, UUID.class).toString(), "kind", rs.getString(2), "label", rs.getString(3), "road_address", rs.getString(4),
                "detail", rs.getString(5), "district_code", rs.getString(6), "size_pyeong", (long) rs.getShort(7), "household", BookingRow.json(rs, 8));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record AddressInput(@Req String kind, @Req String label, @Req String roadAddress, @Req String detail, @Req String districtCode, @Req short sizePyeong,
            @Body.Default JsonNode household) {
        AddressInput {
            if (household != null && household.isNull()) household = null;
        }

        /** Checked input, with a typed road completed by its district. */
        AddressInput checked() {
            AddressInput i = new AddressInput(kind, label, AddressRoutes.withDistrict(roadAddress, districtCode), detail, districtCode, sizePyeong, household);
            boolean ok = (i.kind.equals("home") || i.kind.equals("office"))
                    && !RustStr.trim(i.label).isEmpty() && Text.charCount(i.label) <= MAX_NAME_LEN
                    && !RustStr.trim(i.roadAddress).isEmpty() && bytes(i.roadAddress) <= MAX_ADDRESS_LEN
                    && bytes(i.detail) <= MAX_ADDRESS_LEN
                    && bytes(i.districtCode) == 5 && i.districtCode.chars().allMatch(c -> c >= '0' && c <= '9')
                    && AddressRoutes.roadInDistrict(i.roadAddress, i.districtCode)
                    && i.sizePyeong >= 1 && i.sizePyeong <= 500;
            if (!ok) throw ApiError.badRequest("invalid_address");
            return i;
        }

        private static int bytes(String s) { return s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length; }
    }

    @GetMapping("/v1/me/addresses")
    public ResponseEntity<byte[]> listAddresses(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        return Http.json(200, Sql.on(db, "SELECT " + ADDRESS_COLS + " FROM addresses WHERE user_id = $1 AND deleted_at IS NULL ORDER BY created_at", a.id())
                .query(MeRoutes::address).list());
    }

    @PostMapping("/v1/me/addresses")
    public ResponseEntity<byte[]> createAddress(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        AddressInput i = BookingRoutes.strictBody(req, AddressInput.class).checked();
        Object household = BookingCore.checkedHousehold(i.household() == null ? Json.obj() : malkkeum.api.core.SerdeJson.parse(i.household().toString()));
        Object row = Sql.on(db, "INSERT INTO addresses (user_id, kind, label, road_address, detail, district_code, size_pyeong, household) VALUES ($1,$2,$3,$4,$5,$6,$7,$8) RETURNING "
                + ADDRESS_COLS, a.id(), i.kind(), RustStr.trim(i.label()), RustStr.trim(i.roadAddress()), RustStr.trim(i.detail()), i.districtCode(),
                i.sizePyeong(), Sql.jsonb(household)).query(MeRoutes::address).single();
        return Http.json(200, row);
    }

    @PutMapping("/v1/me/addresses/{id}")
    public ResponseEntity<byte[]> updateAddress(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = BookingRoutes.path(idText);
        AddressInput i = BookingRoutes.strictBody(req, AddressInput.class).checked();
        Object household = i.household() == null ? null : BookingCore.checkedHousehold(malkkeum.api.core.SerdeJson.parse(i.household().toString()));
        // Bookings keep an address snapshot, so editing never rewrites history.
        Object row = Sql.on(db, "UPDATE addresses SET kind=$3, label=$4, road_address=$5, detail=$6, district_code=$7, size_pyeong=$8, household=COALESCE($9, household) "
                + "WHERE id=$1 AND user_id=$2 AND deleted_at IS NULL RETURNING " + ADDRESS_COLS, id, a.id(), i.kind(), RustStr.trim(i.label()),
                RustStr.trim(i.roadAddress()), RustStr.trim(i.detail()), i.districtCode(), i.sizePyeong(), Sql.jsonb(household))
                .query(MeRoutes::address).optional().orElseThrow(ApiError::notFound);
        return Http.json(200, row);
    }

    @DeleteMapping("/v1/me/addresses/{id}")
    public ResponseEntity<byte[]> deleteAddress(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = BookingRoutes.path(idText);
        int r = Sql.on(db, "UPDATE addresses SET deleted_at = now() WHERE id = $1 AND user_id = $2 AND deleted_at IS NULL", id, a.id()).update();
        if (r == 0) throw ApiError.notFound();
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ coupons, devices, notifications

    @GetMapping("/v1/me/coupons")
    public ResponseEntity<byte[]> listCoupons(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        return Http.json(200, Sql.on(db, """
                SELECT id, name, amount, service_code, issued_at, expires_at, used_booking_id FROM coupons WHERE user_id = $1 ORDER BY (used_booking_id IS NULL AND expires_at > now()) DESC, expires_at""",
                a.id()).query((rs, n) -> {
                    UUID used = rs.getObject(7, UUID.class);
                    return (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "name", rs.getString(2), "amount", rs.getLong(3),
                            "service_code", rs.getString(4), "issued_at", BookingRow.ts(rs, 5).toString(), "expires_at", BookingRow.ts(rs, 6).toString(),
                            "used_booking_id", used == null ? null : used.toString());
                }).list());
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record PushToken(@Req String token, @Req String platform) {}

    /** Shared by customers, pros and staff. */
    @PostMapping("/v1/me/push-token")
    public ResponseEntity<byte[]> registerPush(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        PushToken p = BookingRoutes.strictBody(req, PushToken.class);
        int len = p.token().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        if (p.token().isEmpty() || len > MAX_PUSH_TOKEN || !List.of("android", "ios", "windows", "web").contains(p.platform())) throw ApiError.badRequest("invalid_push_token");
        String role = a.role().isStaff() ? "staff" : a.role().asStr();
        Sql.on(db, "INSERT INTO push_tokens (token, owner_role, owner_id, platform) VALUES ($1,$2,$3,$4) ON CONFLICT (token) DO UPDATE SET owner_role=$2, owner_id=$3, platform=$4, updated_at=now()",
                p.token(), role, a.id(), p.platform()).update();
        return Http.json(200, Json.obj("ok", true));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record PushTokenRemoval(@Req String token) {}

    /** Sign-out: drops one device token, and only if it belongs to the caller. */
    @DeleteMapping("/v1/me/push-token")
    public ResponseEntity<byte[]> unregisterPush(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        PushTokenRemoval p = BookingRoutes.strictBody(req, PushTokenRemoval.class);
        if (p.token().isEmpty() || p.token().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_PUSH_TOKEN) throw ApiError.badRequest("invalid_push_token");
        Sql.on(db, "DELETE FROM push_tokens WHERE token = $1 AND owner_id = $2", p.token(), a.id()).update();
        return Http.json(200, Json.obj("ok", true));
    }

    record NotificationRow(UUID id, String kind, Object data, Instant readAt, Instant createdAt) {
        Object json() {
            return Json.obj("id", id.toString(), "kind", kind, "data", data, "read_at", readAt == null ? null : readAt.toString(), "created_at", createdAt.toString());
        }
    }

    /** Newest first; keyset cursor over (created_at, id). */
    @GetMapping("/v1/me/notifications")
    public ResponseEntity<byte[]> listNotifications(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        Query q = Query.parse(req.getQueryString());
        long limit = Paging.pageLimit(q);
        Paging.TsId c = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        List<NotificationRow> rows = Sql.on(db, """
                SELECT id, kind, data, read_at, created_at FROM notifications
                         WHERE owner_role = $1 AND owner_id = $2 AND ($3::timestamptz IS NULL OR (created_at, id) < ($3, $4))
                         ORDER BY created_at DESC, id DESC LIMIT $5""", a.role().asStr(), a.id(), BookingCore.utc(c.ts()), c.id(), limit)
                .query((rs, n) -> new NotificationRow(rs.getObject(1, UUID.class), rs.getString(2), BookingRow.json(rs, 3), BookingRow.ts(rs, 4), BookingRow.ts(rs, 5)))
                .list();
        return Paging.paged(rows, limit, NotificationRow::json, r -> Paging.encodeCursor(RustTime.tsKey(r.createdAt()), r.id().toString()));
    }

    @PostMapping("/v1/me/notifications/read")
    public ResponseEntity<byte[]> readNotifications(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        Sql.on(db, "UPDATE notifications SET read_at = now() WHERE owner_role = $1 AND owner_id = $2 AND read_at IS NULL", a.role().asStr(), a.id()).update();
        return Http.json(200, Json.obj("ok", true));
    }

    // ------------------------------------------------------------------ consents and export (privacy.rs)

    @GetMapping("/v1/me/consents")
    public ResponseEntity<byte[]> getConsents(HttpServletRequest req) { return Http.json(200, privacy.consentState(guard.customer(req).id())); }

    @JsonNaming(SnakeCaseStrategy.class)
    record ConsentUpdate(@Req List<Consents.ConsentChange> consents) {}

    @PutMapping("/v1/me/consents")
    public ResponseEntity<byte[]> putConsents(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        ConsentUpdate u = BookingRoutes.strictBody(req, ConsentUpdate.class);
        List<Privacy.Change> changes = u.consents().stream().map(c -> new Privacy.Change(c.kind(), c.granted(), c.version())).toList();
        return Http.json(200, privacy.updateConsents(a.id(), changes));
    }

    @GetMapping("/v1/me/export")
    public ResponseEntity<byte[]> export(HttpServletRequest req) { return Http.json(200, privacy.exportDoc(guard.customer(req).id())); }
}
