package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Guard;
import malkkeum.domain.Serde;
import malkkeum.domain.feed.Feed;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Personalized home feed. Guests get cards from device context only (district code, unfinished draft); a signed-in
 * customer also gets their own history, saved home and marketing consent. rust: routes/feed.rs (guest_feed, my_feed).
 */
@RestController
public class FeedRoutes {
    /** Cached district counts, per district and week. Cleared whole when it grows past this many entries. */
    private static final int CACHE_MAX = 512;
    private static final int CODE_MAX = 32;
    private static final Map<String, Long> CACHE = new HashMap<>();

    private final JdbcClient db;
    private final Guard guard;

    public FeedRoutes(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    /** Device-supplied codes are matched only as plain identifiers, never interpolated. */
    static String codeOrNone(String raw) {
        if (raw == null) return null;
        String s = RustStr.trim(raw);
        boolean ok = !s.isEmpty() && s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= CODE_MAX
                && s.chars().allMatch(c -> RustStr.isAsciiAlphanumeric((char) c) || c == '_');
        return ok ? s : null;
    }

    /** The last complete KST week as [from, to). */
    static LocalDate[] previousWeekKst(LocalDate today) {
        LocalDate monday = today.minusDays(today.getDayOfWeek().getValue() - 1L);
        return new LocalDate[] {monday.minusDays(7), monday};
    }

    /** Distinct customers who booked in a district during the last complete KST week; cached per district and week. */
    private long districtBookings(String code) {
        LocalDate[] week = previousWeekKst(RustTime.todayKst());
        String key = code + "\n" + week[0];
        synchronized (CACHE) {
            Long n = CACHE.get(key);
            if (n != null) return n;
        }
        long homes = Sql.on(db, """
                SELECT count(DISTINCT user_id) FROM bookings WHERE district_code = $1 AND status >= 0
                           AND created_at >= ($2::date::timestamp AT TIME ZONE 'Asia/Seoul') AND created_at < ($3::date::timestamp AT TIME ZONE 'Asia/Seoul')""",
                code, week[0], week[1]).query(Long.class).single();
        synchronized (CACHE) {
            if (CACHE.size() >= CACHE_MAX) CACHE.clear();
            CACHE.put(key, homes);
        }
        return homes;
    }

    @GetMapping("/v1/feed")
    public ResponseEntity<byte[]> guestFeed(HttpServletRequest req) {
        Query q = Query.parse(req.getQueryString());
        String district = codeOrNone(q.opt("district").orElse(null));
        String draft = codeOrNone(q.opt("draft").orElse(null));
        Feed.District d = district == null ? null : new Feed.District(district, districtBookings(district));
        Feed.FeedFacts facts = new Feed.FeedFacts(RustTime.todayKst(), List.of(), 0, null, draft, d, false);
        Object cards = SerdeJson.parse(Serde.MAPPER.writeValueAsString(Feed.rank(facts)));
        return Http.json(200, Json.obj("cards", cards));
    }

    @GetMapping("/v1/me/feed")
    public ResponseEntity<byte[]> myFeed(HttpServletRequest req) {
        UUID user = guard.customer(req).id();
        Query q = Query.parse(req.getQueryString());
        List<Feed.LastClean> last = Sql.on(db, """
                SELECT DISTINCT ON (b.service_code) b.service_code, (b.completed_at AT TIME ZONE 'Asia/Seoul')::date, b.pro_id, r.rating
                         FROM bookings b LEFT JOIN reviews r ON r.booking_id = b.id
                         WHERE b.user_id = $1 AND b.status = 3 AND b.completed_at IS NOT NULL
                         ORDER BY b.service_code, b.completed_at DESC""", user)
                .query((rs, n) -> {
                    UUID pro = rs.getObject(3, UUID.class);
                    short rating = rs.getShort(4);
                    return new Feed.LastClean(rs.getString(1), rs.getObject(2, LocalDate.class), pro == null ? null : pro.toString(),
                            rs.wasNull() ? null : rating);
                }).list();
        long recent = Sql.on(db, "SELECT count(*) FROM bookings WHERE user_id = $1 AND status >= 0 AND created_at >= now() - interval '90 days'", user)
                .query(Long.class).single();
        List<Integer> sizes = Sql.on(db, """
                SELECT size_pyeong FROM addresses WHERE user_id = $1 AND deleted_at IS NULL ORDER BY (kind = 'home') DESC, created_at DESC LIMIT 1""", user)
                .query((rs, n) -> {
                    short v = rs.getShort(1);
                    return rs.wasNull() || v < 0 ? null : (int) v; // u16::try_from: a negative size is no fact
                }).list();
        Integer size = sizes.isEmpty() ? null : sizes.get(0);
        // Same rule as every advertising send: current policy version and granted.
        boolean marketing = Consents.marketingAllowed(db, user);
        String district = codeOrNone(q.opt("district").orElse(null));
        String draft = codeOrNone(q.opt("draft").orElse(null));
        Feed.District d = district == null ? null : new Feed.District(district, districtBookings(district));
        Feed.FeedFacts facts = new Feed.FeedFacts(RustTime.todayKst(), last, recent, size, draft, d, marketing);
        Object cards = SerdeJson.parse(Serde.MAPPER.writeValueAsString(Feed.rank(facts)));
        return Http.json(200, Json.obj("cards", cards));
    }
}
