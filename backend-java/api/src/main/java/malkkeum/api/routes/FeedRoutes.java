package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.domain.Serde;
import malkkeum.domain.feed.Feed;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Personalized home feed for guests, from device context only (district code, unfinished draft).
 * rust: routes/feed.rs::guest_feed (my_feed, the signed-in variant, lands with the customer phase).
 */
@RestController
public class FeedRoutes {
    /** Cached district counts, per district and week. Cleared whole when it grows past this many entries. */
    private static final int CACHE_MAX = 512;
    private static final int CODE_MAX = 32;
    private static final Map<String, Long> CACHE = new HashMap<>();

    private final JdbcClient db;

    public FeedRoutes(JdbcClient db) { this.db = db; }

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
}
