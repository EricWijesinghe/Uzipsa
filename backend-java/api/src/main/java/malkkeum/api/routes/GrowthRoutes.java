package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.domain.Serde;
import malkkeum.domain.booking.Booking;
import malkkeum.domain.coupon.Coupon;
import malkkeum.domain.growth.Growth;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public social proof and offer terms. rust: routes/growth.rs::{proof, offers, public_reviews} (+ load_setting). */
@RestController
public class GrowthRoutes {
    static final String WELCOME_KEY = "welcome_offer";
    static final String WELCOME_PACK_KEY = "welcome_pack";
    static final String REFERRAL_KEY = "referral_offer";
    private static final long RECENT_REVIEWS = 3;
    private static final int PROOF_BODY_CHARS = 120;
    private static final int REVIEW_BODY_CHARS = 1000;
    private static final double RATING_SCALE = 10.0;

    private final JdbcClient db;

    public GrowthRoutes(JdbcClient db) { this.db = db; }

    /** An owner setting as T, the default when unset; a row that does not decode is a 500. rust: growth.rs::load_setting. */
    static <T> T loadSetting(JdbcClient db, String key, Class<T> type, T fallback) {
        Optional<String> raw = Sql.on(db, "SELECT value FROM settings WHERE key = $1", key).query(String.class).optional();
        if (raw.isEmpty()) return fallback;
        try {
            return Serde.read(raw.get(), type);
        } catch (RuntimeException e) {
            throw ApiError.internal("bad setting " + key, e);
        }
    }

    /** f64::round (half away from zero) to one decimal. */
    static double roundRating(double avg) {
        double x = avg * RATING_SCALE;
        return (x < 0 ? -Math.floor(-x + 0.5) : Math.floor(x + 0.5)) / RATING_SCALE;
    }

    /** Every visible review (any rating), newest first. `limit` 1..=100, `cursor` from X-Next-Cursor. */
    @GetMapping("/v1/public/reviews")
    public ResponseEntity<byte[]> publicReviews(HttpServletRequest req) {
        Query q = Query.parse(req.getQueryString());
        long limit = Paging.pageLimit(q);
        Paging.TsId before = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        record Row(String bookingId, Instant createdAt, long rating, String body, String name) {}
        List<Row> rows = Sql.on(db, """
                SELECT r.booking_id, r.created_at, r.rating, left(r.body, $2), u.name FROM reviews r JOIN users u ON u.id = r.user_id
                         WHERE NOT r.hidden AND ($3::timestamptz IS NULL OR (r.created_at, r.booking_id) < ($3, $4))
                         ORDER BY r.created_at DESC, r.booking_id DESC LIMIT $1""",
                limit, REVIEW_BODY_CHARS, before.ts() == null ? null : OffsetDateTime.ofInstant(before.ts(), java.time.ZoneOffset.UTC), before.id())
                .query((rs, n) -> new Row(rs.getString(1), rs.getObject(2, OffsetDateTime.class).toInstant(), rs.getShort(3),
                        Growth.redactContacts(rs.getString(4)), Growth.maskName(rs.getString(5))))
                .list();
        return Paging.paged(rows, limit,
                r -> Json.obj("booking_id", r.bookingId(), "created_at", r.createdAt().toString(), "rating", r.rating(), "body", r.body(), "name", r.name()),
                r -> Paging.encodeCursor(RustTime.tsKey(r.createdAt()), r.bookingId()));
    }

    /** Public, real numbers only. Counts under MIN_PROOF_COUNT come back null so the apps hide them. */
    @GetMapping("/v1/public/proof")
    public ResponseEntity<byte[]> proof() {
        int completed = Booking.BookingStatus.COMPLETED.asI16();
        Object[] agg = db.sql("""
                SELECT
                           (SELECT count(*) FROM bookings WHERE status = %d AND completed_at >= date_trunc('month', now() AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'Asia/Seoul'),
                           (SELECT count(*) FROM reviews WHERE NOT hidden),
                           (SELECT avg(rating)::float8 FROM reviews WHERE NOT hidden)""".formatted(completed))
                .query((rs, n) -> new Object[] {rs.getLong(1), rs.getLong(2), rs.getObject(3) == null ? null : rs.getDouble(3)}).single();
        long homes = (Long) agg[0];
        long rated = (Long) agg[1];
        Double avg = (Double) agg[2];
        List<Object> reviews = Sql.on(db, """
                SELECT r.booking_id, r.rating, left(r.body, $2), u.name FROM reviews r JOIN users u ON u.id = r.user_id
                         WHERE NOT r.hidden AND r.rating >= 4 AND r.body <> '' ORDER BY r.created_at DESC LIMIT $1""", RECENT_REVIEWS, PROOF_BODY_CHARS)
                .query((rs, n) -> (Object) Json.obj("booking_id", rs.getString(1), "rating", (long) rs.getShort(2),
                        "body", Growth.redactContacts(rs.getString(3)), "name", Growth.maskName(rs.getString(4))))
                .list();
        Object rating = Growth.proofCount(rated).isPresent() && avg != null ? roundRating(avg) : null;
        return Http.json(200, Json.obj("homes_this_month", Growth.proofCount(homes).orElse(null), "rating", rating,
                "review_count", Growth.proofCount(rated).orElse(null), "reviews", reviews));
    }

    /** Public offer terms for guests: welcome offer, sign-up coupons and the referral amount (owner settings only). */
    @GetMapping("/v1/public/offers")
    public ResponseEntity<byte[]> offers() {
        Growth.WelcomeOffer welcome = loadSetting(db, WELCOME_KEY, Growth.WelcomeOffer.class, Growth.WelcomeOffer.defaults());
        Coupon.WelcomePack pack = loadSetting(db, WELCOME_PACK_KEY, Coupon.WelcomePack.class, Coupon.WelcomePack.defaults());
        Growth.ReferralOffer referral = loadSetting(db, REFERRAL_KEY, Growth.ReferralOffer.class, Growth.ReferralOffer.defaults());
        List<Object> coupons = pack.coupons().stream().map(c -> (Object) Json.obj("amount", c.amount().value(), "service_code", c.serviceCode())).toList();
        Map<String, Object> body = Json.obj(
                "welcome", Json.obj("enabled", welcome.enabled(), "kind", SerdeJson.parse(Serde.MAPPER.writeValueAsString(welcome.kind())),
                        "value", welcome.value()),
                "welcome_pack", coupons,
                "referral", Json.obj("enabled", referral.enabled(), "amount", referral.amount()),
                "coupon_days", Coupon.COUPON_LIFETIME_DAYS);
        return ResponseEntity.ok().header("cache-control", "public, max-age=300").contentType(MediaType.APPLICATION_JSON).body(SerdeJson.bytes(body));
    }
}
