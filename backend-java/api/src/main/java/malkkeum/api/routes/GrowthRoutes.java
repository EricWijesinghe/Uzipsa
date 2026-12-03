package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.OffsetDateTime;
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
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.Automation;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Guard;
import malkkeum.api.security.RateLimit;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.api.uploads.Uploads;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import malkkeum.domain.booking.Booking;
import malkkeum.domain.coupon.Coupon;
import malkkeum.domain.growth.Growth;
import malkkeum.domain.points.Points;
import org.springframework.http.MediaType;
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
 * Growth: welcome and referral offers, referral codes and rewards, review moderation and reports, and the public
 * social-proof numbers. rust: routes/growth.rs.
 */
@RestController
public class GrowthRoutes {
    static final String WELCOME_KEY = "welcome_offer";
    static final String WELCOME_PACK_KEY = "welcome_pack";
    static final String REFERRAL_KEY = "referral_offer";
    private static final long RECENT_REVIEWS = 3;
    private static final int PROOF_BODY_CHARS = 120;
    private static final int REVIEW_BODY_CHARS = 1000;
    private static final double RATING_SCALE = 10.0;

    private static final int CODE_LEN = 6;
    /** 32 symbols (no 0/O, 1/I) so a byte modulo 32 is unbiased. */
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int MAX_PHOTOS = 5;
    private static final long REVIEW_LIST_LIMIT = 200;
    private static final List<String> REPORT_REASONS = List.of("spam", "offensive", "personal_info", "other");
    private static final int REPORT_NOTE_CHARS = 300;
    private static final long REPORTS_PER_WINDOW = 10;
    /** One per process, as AppState.review_reports. */
    private static final RateLimit.UserLimiter REVIEW_REPORTS = new RateLimit.UserLimiter();

    private final JdbcClient db;
    private final Guard guard;
    private final Config cfg;

    public GrowthRoutes(JdbcClient db, Guard guard, Config cfg) {
        this.db = db;
        this.guard = guard;
        this.cfg = cfg;
    }

    /** An owner setting as T, the default when unset; a row that does not decode is a 500. rust: growth.rs::load_setting. */
    public static <T> T loadSetting(JdbcClient db, String key, Class<T> type, T fallback) {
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
        record Row(String bookingId, Instant createdAt, long rating, String body, String name, String serviceCode) {}
        List<Row> rows = Sql.on(db, """
                SELECT r.booking_id, r.created_at, r.rating, left(r.body, $2), u.name, b.service_code FROM reviews r JOIN users u ON u.id = r.user_id
                         JOIN bookings b ON b.id = r.booking_id
                         WHERE NOT r.hidden AND ($3::timestamptz IS NULL OR (r.created_at, r.booking_id) < ($3, $4))
                         ORDER BY r.created_at DESC, r.booking_id DESC LIMIT $1""",
                limit, REVIEW_BODY_CHARS, before.ts() == null ? null : OffsetDateTime.ofInstant(before.ts(), java.time.ZoneOffset.UTC), before.id())
                .query((rs, n) -> new Row(rs.getString(1), rs.getObject(2, OffsetDateTime.class).toInstant(), rs.getShort(3),
                        Growth.redactContacts(rs.getString(4)), Growth.maskName(rs.getString(5)), rs.getString(6)))
                .list();
        return Paging.paged(rows, limit,
                r -> Json.obj("booking_id", r.bookingId(), "created_at", r.createdAt().toString(), "rating", r.rating(), "body", r.body(), "name", r.name(), "service_code", r.serviceCode()),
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
                SELECT r.booking_id, r.rating, left(r.body, $2), u.name, b.service_code FROM reviews r JOIN users u ON u.id = r.user_id
                         JOIN bookings b ON b.id = r.booking_id
                         WHERE NOT r.hidden AND r.rating >= 4 AND r.body <> '' ORDER BY r.created_at DESC LIMIT $1""", RECENT_REVIEWS, PROOF_BODY_CHARS)
                .query((rs, n) -> (Object) Json.obj("booking_id", rs.getString(1), "rating", (long) rs.getShort(2),
                        "body", Growth.redactContacts(rs.getString(3)), "name", Growth.maskName(rs.getString(4)), "service_code", rs.getString(5)))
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

    // ------------------------------------------------------------------ settings

    /** Stores an owner setting as JSON. rust: growth.rs::save_setting. */
    static void saveSetting(JdbcClient db, String key, Object value) {
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()",
                key, Sql.jsonb(serde(value))).update();
    }

    /** A domain value as serde_json writes it. */
    static Object serde(Object value) { return SerdeJson.parse(Serde.MAPPER.writeValueAsString(value)); }

    // ------------------------------------------------------------------ referrals

    static String newCode() {
        byte[] bytes = Codec.random(CODE_LEN);
        StringBuilder out = new StringBuilder(CODE_LEN);
        for (byte b : bytes) out.append(CODE_ALPHABET.charAt((b & 0xff) % CODE_ALPHABET.length()));
        return out.toString();
    }

    /** Gives the customer a referral code on first use and keeps it stable afterwards. */
    private String ensureCode(UUID user) {
        Optional<Optional<String>> code = Sql.on(db, "UPDATE users SET referral_code = COALESCE(referral_code, $2) WHERE id = $1 RETURNING referral_code", user, newCode())
                .query((rs, n) -> Optional.ofNullable(rs.getString(1))).optional();
        return code.orElseThrow(ApiError::notFound).orElseThrow(() -> ApiError.internal("referral code not set", null));
    }

    @GetMapping("/v1/me/referral")
    public ResponseEntity<byte[]> myReferral(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        String code = ensureCode(a.id());
        Growth.ReferralOffer offer = loadSetting(db, REFERRAL_KEY, Growth.ReferralOffer.class, Growth.ReferralOffer.defaults());
        long[] counts = Sql.on(db, "SELECT count(*), count(*) FILTER (WHERE state = 'rewarded') FROM referrals WHERE referrer_id = $1", a.id())
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
        return Http.json(200, Json.obj("code", code, "enabled", offer.enabled(), "amount", offer.amount(), "invited", counts[0], "rewarded", counts[1]));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ClaimInput(@Req String code) {}

    /** A friend enters a referral code once, before their first booking, with their own phone. */
    @PostMapping("/v1/me/referral/claim")
    public ResponseEntity<byte[]> claimReferral(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        ClaimInput c = body(req, ClaimInput.class);
        if (!loadSetting(db, REFERRAL_KEY, Growth.ReferralOffer.class, Growth.ReferralOffer.defaults()).enabled()) throw ApiError.conflict("referral_disabled");
        String code = asciiUpper(RustStr.trim(c.code()));
        record Who(UUID id, String phone) {}
        Who referrer = Sql.on(db, "SELECT id, phone FROM users WHERE referral_code = $1 AND deleted_at IS NULL", code)
                .query((rs, n) -> new Who(rs.getObject(1, UUID.class), rs.getString(2))).optional()
                .orElseThrow(() -> ApiError.badRequest("invalid_referral_code"));
        record Friend(String phone, long bookings) {}
        Friend friend = Sql.on(db, "SELECT u.phone, (SELECT count(*) FROM bookings b WHERE b.user_id = u.id) FROM users u WHERE u.id = $1", a.id())
                .query((rs, n) -> new Friend(rs.getString(1), rs.getLong(2))).optional().orElseThrow(ApiError::notFound);
        if (referrer.id().equals(a.id())) throw ApiError.badRequest("self_referral");
        try {
            Growth.checkClaim(referrer.phone(), friend.phone(), friend.bookings());
        } catch (Growth.ReferralError e) {
            throw ApiError.badRequest(e.code());
        }
        boolean hashedTaken = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM referrals WHERE referred_phone = $1)",
                Crypto.phoneDigest(cfg.dataKey(), friend.phone())).query(Boolean.class).single();
        if (hashedTaken) throw ApiError.conflict("already_referred");
        int inserted = Sql.on(db, "INSERT INTO referrals (referred_user_id, referrer_id, referred_phone) VALUES ($1,$2,$3) ON CONFLICT DO NOTHING",
                a.id(), referrer.id(), friend.phone()).update();
        if (inserted == 0) throw ApiError.conflict("already_referred");
        return Http.json(200, Json.obj("ok", true));
    }

    /** str::to_ascii_uppercase: only a-z change. */
    static String asciiUpper(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (char ch : s.toCharArray()) out.append(ch >= 'a' && ch <= 'z' ? (char) (ch - ('a' - 'A')) : ch);
        return out.toString();
    }

    /**
     * Pays both sides once a referred friend's booking is paid in full. Call inside the completion transaction; a no-op
     * until the friend's booking is paid, and never twice (row lock + state). rust: growth.rs::reward_on_paid_completion.
     */
    /** The referral reward and the completion points in their own transaction. rust: growth.rs::reward_in_own_tx. */
    public static void rewardInOwnTx(JdbcClient db, org.springframework.transaction.support.TransactionTemplate tx, UUID booking) {
        tx.executeWithoutResult(s -> {
            rewardOnPaidCompletion(db, booking);
            PointsRoutes.onCompleted(db, booking);
        });
    }

    public static void rewardOnPaidCompletion(JdbcClient db, UUID booking) {
        if (!Automation.rewards(db, booking)) return; // phone and imported orders, and old-system ones before cutover, earn no referral reward
        record B(UUID friend, long paid, Long finalPrice, Long listPrice, long discount) {}
        B b = Sql.on(db, "SELECT user_id, paid_amount, final_price, list_price, discount FROM bookings WHERE id = $1", booking)
                .query((rs, n) -> new B(rs.getObject(1, UUID.class), rs.getLong(2), Bookings.i64(rs, "final_price"), Bookings.i64(rs, "list_price"), rs.getLong(5)))
                .single();
        Long owed = Growth.owedAmount(b.finalPrice(), b.listPrice(), b.discount()).orElse(null);
        record R(UUID referrer, String state) {}
        Optional<R> row = Sql.on(db, "SELECT referrer_id, state FROM referrals WHERE referred_user_id = $1 FOR UPDATE", b.friend())
                .query((rs, n) -> new R(rs.getObject(1, UUID.class), rs.getString(2))).optional();
        if (row.isEmpty()) return;
        Growth.ReferralOffer offer = loadSetting(db, REFERRAL_KEY, Growth.ReferralOffer.class, Growth.ReferralOffer.defaults());
        if (!offer.enabled()) return;
        try {
            Growth.checkReward(row.get().state().equals("rewarded"), Growth.paidInFull(b.paid(), owed));
        } catch (Growth.ReferralError e) {
            return; // not eligible yet: nothing is owed, so nothing is paid
        }
        Instant now = Instant.now();
        Instant expires = now.plus(java.time.Duration.ofDays(Coupon.COUPON_LIFETIME_DAYS));
        Points.PointsPolicy points = PointsRoutes.loadPolicy(db);
        UUID friend = b.friend();
        UUID referrer = row.get().referrer();
        if (points.enabled()) {
            for (UUID who : List.of(friend, referrer)) {
                PointsRoutes.grant(db, who, "referral", points.referralPoints(), "referral:" + friend + ":" + who);
            }
        } else {
            for (Object[] c : List.of(new Object[] {friend, "referral_friend"}, new Object[] {referrer, "referral_reward"})) {
                Sql.on(db, "INSERT INTO coupons (user_id, name, amount, campaign, issued_at, expires_at) VALUES ($1,$2,$3,'referral',$4,$5)",
                        c[0], c[1], offer.amount(), Bookings.odt(now), Bookings.odt(expires)).update();
            }
        }
        Sql.on(db, "UPDATE referrals SET state = 'rewarded', rewarded_at = now() WHERE referred_user_id = $1", friend).update();
    }

    /** Review photos: only our own uploads, at most five, owned by the author. Returns the stored paths. rust: growth.rs::check_photos. */
    public static List<String> checkPhotos(JdbcClient db, String base, UUID owner, List<String> photos) {
        Optional<List<String>> paths = Optional.ofNullable(Util.ownUploads(base, photos));
        if (paths.isEmpty() || paths.get().size() > MAX_PHOTOS) throw ApiError.badRequest("invalid_photos");
        if (!Uploads.owned(db, owner, paths.get())) throw ApiError.badRequest("invalid_photos");
        return paths.get();
    }

    // ------------------------------------------------------------------ console

    @GetMapping("/v1/admin/growth")
    public ResponseEntity<byte[]> overview(HttpServletRequest req) {
        guard.staff(req);
        Growth.WelcomeOffer welcome = loadSetting(db, WELCOME_KEY, Growth.WelcomeOffer.class, Growth.WelcomeOffer.defaults());
        Coupon.WelcomePack pack = loadSetting(db, WELCOME_PACK_KEY, Coupon.WelcomePack.class, Coupon.WelcomePack.defaults());
        Growth.ReferralOffer referral = loadSetting(db, REFERRAL_KEY, Growth.ReferralOffer.class, Growth.ReferralOffer.defaults());
        Object[] rated = db.sql("SELECT count(*), avg(rating)::float8 FROM reviews WHERE NOT hidden")
                .query((rs, n) -> new Object[] {rs.getLong(1), rs.getObject(2) == null ? null : rs.getDouble(2)}).single();
        long[] refs = db.sql("SELECT count(*), count(*) FILTER (WHERE state = 'rewarded') FROM referrals")
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
        return Http.json(200, Json.obj("welcome", serde(welcome), "welcome_pack", serde(pack), "referral", serde(referral),
                "rating", rated[1] == null ? null : roundRating((Double) rated[1]), "review_count", rated[0],
                "referrals", Json.obj("invited", refs[0], "rewarded", refs[1])));
    }

    @PutMapping("/v1/admin/growth/welcome")
    public ResponseEntity<byte[]> putWelcome(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Growth.WelcomeOffer o = body(req, Growth.WelcomeOffer.class);
        o.validate();
        saveSetting(db, WELCOME_KEY, o);
        Ops.audit(db, "staff", a.id(), "growth.welcome", WELCOME_KEY, serde(o));
        return Http.json(200, serde(o));
    }

    @PutMapping("/v1/admin/growth/welcome-pack")
    public ResponseEntity<byte[]> putWelcomePack(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Coupon.WelcomePack pack = Body.bind(Body.any(req), Coupon.WelcomePack.class);
        pack.validate();
        List<String> codes = pack.coupons().stream().map(Coupon.WelcomeCoupon::serviceCode).filter(java.util.Objects::nonNull).toList();
        long known = Sql.on(db, "SELECT count(*) FROM services WHERE code = ANY($1)", (Object) codes.toArray(String[]::new)).query(Long.class).single();
        if (known != new java.util.TreeSet<>(codes).size()) throw ApiError.badRequest("invalid_service");
        saveSetting(db, WELCOME_PACK_KEY, pack);
        Ops.audit(db, "staff", a.id(), "growth.welcome_pack", WELCOME_PACK_KEY, serde(pack));
        return Http.json(200, serde(pack));
    }

    @PutMapping("/v1/admin/growth/referral")
    public ResponseEntity<byte[]> putReferral(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Growth.ReferralOffer o = body(req, Growth.ReferralOffer.class);
        o.validate();
        saveSetting(db, REFERRAL_KEY, o);
        Ops.audit(db, "staff", a.id(), "growth.referral", REFERRAL_KEY, serde(o));
        return Http.json(200, serde(o));
    }

    @GetMapping("/v1/admin/reviews")
    public ResponseEntity<byte[]> listReviews(HttpServletRequest req) {
        guard.staff(req);
        List<Object> rows = Sql.on(db, """
                SELECT r.booking_id, b.number, b.service_code, p.name AS pro_name, r.rating, r.body, r.photos, r.hidden, r.created_at, u.name AS customer_name
                         FROM reviews r JOIN bookings b ON b.id = r.booking_id JOIN users u ON u.id = r.user_id LEFT JOIN pros p ON p.id = r.pro_id
                         ORDER BY r.created_at DESC LIMIT $1""", REVIEW_LIST_LIMIT)
                .query((rs, n) -> (Object) Json.obj("booking_id", rs.getObject("booking_id", UUID.class).toString(), "number", rs.getString("number"),
                        "service_code", rs.getString("service_code"), "pro_name", rs.getString("pro_name"), "rating", (long) rs.getShort("rating"),
                        "body", rs.getString("body"), "photos", Bookings.jsonb(rs, "photos"), "hidden", rs.getBoolean("hidden"),
                        "created_at", Bookings.ts(rs, "created_at").toString(), "customer_name", Growth.maskName(rs.getString("customer_name"))))
                .list();
        return Http.json(200, rows);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Moderation(@Req boolean hidden) {}

    @PutMapping("/v1/admin/reviews/{booking_id}")
    public ResponseEntity<byte[]> moderateReview(HttpServletRequest req, @PathVariable("booking_id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID booking = AuthRoutes.pathUuid(idText);
        Moderation m = StaffRoutes.strict(req, Moderation.class);
        if (Sql.on(db, "UPDATE reviews SET hidden = $2 WHERE booking_id = $1", booking, m.hidden()).update() == 0) throw ApiError.notFound();
        Ops.audit(db, "staff", a.id(), "review.moderate", booking.toString(), Json.obj("hidden", m.hidden()));
        return Http.json(200, Json.obj("ok", true, "hidden", m.hidden()));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ReportInput(@Req String reason, @Body.Default String note) {}

    /** A customer reports a review once. Reaching the threshold queues it for a staff decision; it stays visible until then. */
    @PostMapping("/v1/reviews/{booking_id}/report")
    public ResponseEntity<byte[]> reportReview(HttpServletRequest req, @PathVariable("booking_id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID booking = AuthRoutes.pathUuid(idText);
        ReportInput r = defaultedBody(req, ReportInput.class, "note");
        if (!REPORT_REASONS.contains(r.reason())) throw ApiError.badRequest("invalid_report");
        String note = RustStr.trim(r.note() == null ? "" : r.note());
        if (note.codePointCount(0, note.length()) > REPORT_NOTE_CHARS) throw ApiError.badRequest("invalid_report");
        if (!REVIEW_REPORTS.admit(a.id(), REPORTS_PER_WINDOW, System.nanoTime())) throw ApiError.rateLimited();
        UUID author = Sql.on(db, "SELECT user_id FROM reviews WHERE booking_id = $1", booking).query(UUID.class).optional().orElseThrow(ApiError::notFound);
        if (author.equals(a.id())) throw ApiError.badRequest("own_review");
        int inserted = Sql.on(db, "INSERT INTO review_reports (booking_id, reporter_id, reason, note) VALUES ($1,$2,$3,$4) ON CONFLICT DO NOTHING",
                booking, a.id(), r.reason(), note).update();
        if (inserted == 0) throw ApiError.conflict("already_reported");
        long threshold = SettingsRegistry.getInt(db, cfg, "review_report_threshold");
        long reports = Sql.on(db, "SELECT count(*) FROM review_reports WHERE booking_id = $1", booking).query(Long.class).single();
        if (reports >= threshold) Sql.on(db, "UPDATE reviews SET report_pending = TRUE WHERE booking_id = $1", booking).update();
        return Http.json(200, Json.obj("ok", true));
    }

    /** Staff queue: reviews waiting for a decision, with each report's reason and note (not the reporter). */
    @GetMapping("/v1/admin/reviews/reports")
    public ResponseEntity<byte[]> listReports(HttpServletRequest req) {
        guard.staff(req);
        List<Object> rows = Sql.on(db, """
                SELECT r.booking_id, r.rating, r.body, p.name AS pro_name, u.name AS customer_name, r.hidden, u.review_blocked AS author_blocked,
                                (SELECT coalesce(json_agg(json_build_object('reason', x.reason, 'note', x.note, 'created_at', x.created_at) ORDER BY x.created_at), '[]'::json)
                                   FROM review_reports x WHERE x.booking_id = r.booking_id) AS reports
                         FROM reviews r JOIN users u ON u.id = r.user_id LEFT JOIN pros p ON p.id = r.pro_id
                         WHERE r.report_pending ORDER BY r.created_at DESC LIMIT $1""", REVIEW_LIST_LIMIT)
                .query((rs, n) -> (Object) Json.obj("booking_id", rs.getObject("booking_id", UUID.class).toString(), "rating", (long) rs.getShort("rating"),
                        "body", rs.getString("body"), "pro_name", rs.getString("pro_name"), "customer_name", Growth.maskName(rs.getString("customer_name")),
                        "hidden", rs.getBoolean("hidden"), "author_blocked", rs.getBoolean("author_blocked"), "reports", Bookings.jsonb(rs, "reports")))
                .list();
        return Http.json(200, rows);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Decision(@Req String action) {}

    @PutMapping("/v1/admin/reviews/{booking_id}/decision")
    public ResponseEntity<byte[]> decideReview(HttpServletRequest req, @PathVariable("booking_id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID booking = AuthRoutes.pathUuid(idText);
        Decision d = StaffRoutes.strict(req, Decision.class);
        String sql = switch (d.action()) {
            case "keep" -> "UPDATE reviews SET hidden = FALSE, report_pending = FALSE WHERE booking_id = $1";
            case "hide" -> "UPDATE reviews SET hidden = TRUE, report_pending = FALSE WHERE booking_id = $1";
            case "delete" -> "DELETE FROM reviews WHERE booking_id = $1";
            default -> throw ApiError.badRequest("invalid_action");
        };
        if (Sql.on(db, sql, booking).update() == 0) throw ApiError.notFound();
        if (d.action().equals("keep")) Sql.on(db, "DELETE FROM review_reports WHERE booking_id = $1", booking).update();
        Ops.audit(db, "staff", a.id(), "review.decision", booking.toString(), Json.obj("action", d.action()));
        return Http.json(200, Json.obj("ok", true));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record AuthorBlock(@Req boolean blocked) {}

    /** Stops the review author from posting new reviews (applies to every review they wrote). */
    @PutMapping("/v1/admin/reviews/{booking_id}/author")
    public ResponseEntity<byte[]> setAuthorBlock(HttpServletRequest req, @PathVariable("booking_id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID booking = AuthRoutes.pathUuid(idText);
        AuthorBlock b = StaffRoutes.strict(req, AuthorBlock.class);
        int changed = Sql.on(db, "UPDATE users SET review_blocked = $2 WHERE id = (SELECT user_id FROM reviews WHERE booking_id = $1)", booking, b.blocked()).update();
        if (changed == 0) throw ApiError.notFound();
        Ops.audit(db, "staff", a.id(), "review.author_block", booking.toString(), Json.obj("blocked", b.blocked()));
        return Http.json(200, Json.obj("ok", true, "blocked", b.blocked()));
    }

    /** A plain serde-derived struct body (unknown fields ignored). */
    static <T> T body(HttpServletRequest req, Class<T> type) { return defaultedBody(req, type); }

    /**
     * A struct body whose {@code defaulted} fields are {@code #[serde(default)]} non-Option values: absent takes the
     * default, an explicit null is refused (422) as serde refuses it.
     */
    static <T> T defaultedBody(HttpServletRequest req, Class<T> type, String... defaulted) {
        Body.Parsed p = Body.struct(req, type);
        for (String f : defaulted) if (p.node().has(f) && p.node().get(f).isNull()) throw Body.invalid();
        T v = Body.bind(p.node(), type);
        p.end();
        return v;
    }
}
