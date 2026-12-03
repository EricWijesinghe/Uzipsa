package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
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
 * x07/x07a 쿠폰: coupon kinds and the moment each is given (migration 9951). 가입하면: when sign-up completes (the
 * welcome pack moment, MeRoutes); 후기를 남기면: after the customer's first review is saved (BookingRoutes); 배너에서 받기:
 * the customer claims it (POST /v1/me/coupon-kinds/{id}/claim); 직접 주기: the admin names phones or all customers. A kind
 * that is off, or past its last day, gives nothing. Every given coupon is an ordinary coupons row with kind_id, one per
 * customer per kind, so the list counts given and used from there. Java only: the Rust reference has no such routes.
 */
@RestController
public class CouponKindRoutes {
    static final Set<String> MOMENTS = Set.of("signup", "review", "banner", "manual");
    static final int MAX_NAME_CHARS = 60;
    static final long MAX_AMOUNT = 10_000_000;
    static final int MAX_VALID_DAYS = 3650;

    /** The KST end of expires_on, or valid_days (default COUPON_LIFETIME_DAYS) from now. */
    private static final String EXPIRY = "CASE WHEN k.expires_on IS NOT NULL THEN ((k.expires_on + 1)::timestamp AT TIME ZONE 'Asia/Seoul') "
            + "ELSE now() + make_interval(days => COALESCE(k.valid_days, " + malkkeum.domain.coupon.Coupon.COUPON_LIFETIME_DAYS + ")::int) END";
    private static final String LIVE = "k.active AND (k.expires_on IS NULL OR k.expires_on >= " + Util.KST_TODAY + ")";
    private static final String GIVE = "INSERT INTO coupons (user_id, name, amount, service_code, campaign, issued_at, expires_at, kind_id) SELECT %s, k.name, k.amount, "
            + "k.service_code, 'kind.' || k.moment, now(), " + EXPIRY + ", k.id FROM coupon_kinds k %s AND " + LIVE
            + " ON CONFLICT (user_id, kind_id) WHERE kind_id IS NOT NULL DO NOTHING";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;

    public CouponKindRoutes(JdbcClient db, TransactionTemplate tx, Guard guard) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
    }

    /** Gives the customer every live kind of {@code moment} they do not have yet; the number given. */
    static int give(JdbcClient db, UUID user, String moment) {
        return Sql.on(db, GIVE.formatted("$1::uuid", "WHERE k.moment = $2"), user, moment).update();
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record KindInput(@Req String name, @Req long amount, String serviceCode, @Req String moment, String expiresOn, Integer validDays,
                     Boolean active, @JsonDeserialize(using = Serde.DefaultList.class) List<String> phones, boolean allCustomers) {}

    /** The checked kind: trimmed name, a known service or null, one expiry at most; the expiry day may not be past. */
    record Kind(String name, long amount, String serviceCode, String moment, LocalDate expiresOn, Integer validDays, boolean active) {}

    Kind validate(KindInput in, boolean creating) {
        String name = RustStr.trim(in.name());
        LocalDate on;
        try {
            on = in.expiresOn() == null || in.expiresOn().isEmpty() ? null : LocalDate.parse(in.expiresOn());
        } catch (DateTimeParseException e) {
            throw ApiError.badRequest("invalid_coupon");
        }
        boolean bad = name.isEmpty() || name.codePointCount(0, name.length()) > MAX_NAME_CHARS || in.amount() <= 0 || in.amount() > MAX_AMOUNT
                || !MOMENTS.contains(in.moment()) || (on != null && in.validDays() != null)
                || (in.validDays() != null && (in.validDays() < 1 || in.validDays() > MAX_VALID_DAYS))
                || (creating && on != null && on.isBefore(RustTime.todayKst()));
        if (bad) throw ApiError.badRequest("invalid_coupon");
        String svc = in.serviceCode() == null || in.serviceCode().isEmpty() ? null : in.serviceCode();
        if (svc != null && !Sql.on(db, "SELECT EXISTS (SELECT 1 FROM services WHERE code = $1)", svc).query(Boolean.class).single()) {
            throw ApiError.badRequest("invalid_coupon");
        }
        return new Kind(name, in.amount(), svc, in.moment(), on, in.validDays(), in.active() == null || in.active());
    }

    private static KindInput body(HttpServletRequest req) {
        Body.Parsed p = Body.struct(req, KindInput.class);
        KindInput v = Body.bind(p.node(), KindInput.class);
        p.end();
        return v;
    }

    /** 직접 주기: the kind to the named phones or every customer (each once). */
    private int giveTo(UUID kind, KindInput in) {
        List<String> phonesIn = in.phones() == null ? List.of() : in.phones();
        if (phonesIn.isEmpty() && !in.allCustomers()) return 0;
        String[] phones = phonesIn.stream().map(Auth::normalizePhone).flatMap(Optional::stream).toArray(String[]::new);
        return Sql.on(db, GIVE.formatted("u.id", "CROSS JOIN users u WHERE k.id = $1 AND u.deleted_at IS NULL AND ($2 OR u.phone = ANY($3))"),
                kind, in.allCustomers(), phones).update();
    }

    /** x07: every kind, newest first, with how many were given and used. */
    @GetMapping("/v1/admin/coupon-kinds")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        String v = db.sql("""
                SELECT COALESCE(jsonb_agg(jsonb_build_object('id', k.id, 'name', k.name, 'amount', k.amount, 'service_code', k.service_code,
                         'moment', k.moment, 'expires_on', k.expires_on, 'valid_days', k.valid_days, 'active', k.active,
                         'given', (SELECT count(*) FROM coupons c WHERE c.kind_id = k.id),
                         'used', (SELECT count(*) FROM coupons c WHERE c.kind_id = k.id AND c.used_booking_id IS NOT NULL))
                         ORDER BY k.created_at DESC), '[]') FROM coupon_kinds k""").query(String.class).single();
        return Http.json(200, SerdeJson.parse(v));
    }

    /** x07a 만들기: the kind, then (직접 주기) the coupons to the phones or all customers given with it. */
    @PostMapping("/v1/admin/coupon-kinds")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        KindInput in = body(req);
        Kind k = validate(in, true);
        Object[] out = tx.execute(s -> {
            UUID id = Sql.on(db, """
                    INSERT INTO coupon_kinds (name, amount, service_code, moment, expires_on, valid_days, active, created_by)
                    VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING id""", k.name(), k.amount(), k.serviceCode(), k.moment(), k.expiresOn(), k.validDays(),
                    k.active(), a.id()).query(UUID.class).single();
            return new Object[] {id, giveTo(id, in)};
        });
        Ops.audit(db, "staff", a.id(), "coupon_kind.create", out[0].toString(),
                Json.obj("name", k.name(), "amount", k.amount(), "moment", k.moment(), "issued", (long) (int) out[1]));
        return Http.json(200, Json.obj("id", out[0].toString(), "issued", (long) (int) out[1]));
    }

    /** x07a from a row: the kind's new values (coupons already given keep theirs), then any coupons given with it. */
    @PutMapping("/v1/admin/coupon-kinds/{id}")
    public ResponseEntity<byte[]> update(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        KindInput in = body(req);
        Kind k = validate(in, false);
        int issued = tx.execute(s -> {
            int n = Sql.on(db, """
                    UPDATE coupon_kinds SET name = $2, amount = $3, service_code = $4, moment = $5, expires_on = $6, valid_days = $7, active = $8,
                                            updated_at = now() WHERE id = $1""", id, k.name(), k.amount(), k.serviceCode(), k.moment(), k.expiresOn(),
                    k.validDays(), k.active()).update();
            if (n == 0) throw ApiError.notFound();
            return giveTo(id, in);
        });
        Ops.audit(db, "staff", a.id(), "coupon_kind.update", id.toString(),
                Json.obj("name", k.name(), "amount", k.amount(), "moment", k.moment(), "active", k.active(), "issued", (long) issued));
        return Http.json(200, Json.obj("id", id.toString(), "issued", (long) issued));
    }

    /** 배너에서 받기: the signed-in customer takes a live banner kind once; a second claim answers claimed false. */
    @PostMapping("/v1/me/coupon-kinds/{id}/claim")
    public ResponseEntity<byte[]> claim(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = AuthRoutes.pathUuid(idText);
        boolean live = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM coupon_kinds k WHERE k.id = $1 AND k.moment = 'banner' AND " + LIVE + ")", id)
                .query(Boolean.class).single();
        if (!live) throw ApiError.notFound();
        int n = Sql.on(db, GIVE.formatted("$1::uuid", "WHERE k.id = $2"), a.id(), id).update();
        if (n > 0) Ops.audit(db, "customer", a.id(), "coupon_kind.claim", id.toString(), Json.obj());
        return Http.json(200, Json.obj("claimed", n > 0));
    }
}
