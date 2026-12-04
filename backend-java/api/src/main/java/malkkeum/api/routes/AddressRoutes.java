package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.Providers;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 도로명주소 검색 (business.juso.go.kr) proxy for signed-in customers and partners, plus the address rules the saved
 * addresses use. rust: routes/address.rs::search (SearchGate), address.rs (with_district, road_in_district, clean_keyword,
 * parse, search).
 */
@RestController
public class AddressRoutes {
    public static final String JUSO_API = "https://business.juso.go.kr/addrlink/addrLinkApi.do";
    static final int PAGE_SIZE = 10;
    static final long MAX_PAGE = 100;
    static final int MIN_CHARS = 2;
    static final int MAX_CHARS = 100;
    static final String FORBIDDEN_CHARS = "'\";%\\<>`";
    static final List<String> FORBIDDEN_WORDS = List.of("select", "insert", "update", "delete", "drop", "alter", "union", "truncate", "exec", "create");
    static final int SEARCH_PER_MIN = 30;
    static final long CACHE_TTL_NANOS = Duration.ofSeconds(300).toNanos();
    static final int CACHE_MAX = 500;
    private static final long MINUTE_NANOS = Duration.ofMinutes(1).toNanos();
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);

    private final Guard guard;
    private final Providers providers;
    private final JdbcClient db;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();
    private final Map<UUID, Deque<Long>> perUser = new ConcurrentHashMap<>();
    private final Map<String, Object[]> cache = new LinkedHashMap<>();
    /** Tests point the search at a local fake. */
    String base = JUSO_API;

    public AddressRoutes(Guard guard, Providers providers, JdbcClient db) {
        this.guard = guard;
        this.providers = providers;
        this.db = db;
    }

    // ------------------------------------------------------------------ address rules (address.rs)

    static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder w = new StringBuilder();
        s.codePoints().forEach(c -> {
            if (RustStr.isWhitespace(c)) {
                if (!w.isEmpty()) out.add(w.toString());
                w.setLength(0);
            } else {
                w.appendCodePoint(c);
            }
        });
        if (!w.isEmpty()) out.add(w.toString());
        return out;
    }

    /**
     * 시·도 part of a 시군구 code (its first two digits) and the province page code it belongs to (Seo.PROVINCES).
     * 42 and 45 are 강원 and 전북 before they became 51 and 52; rows saved under the old codes keep working. Seoul (11)
     * is left out: its 25 codes are checked by name, so a made-up 11xxx code is refused.
     */
    static final String[][] PROVINCE_CODES = {
        {"26", "busan"}, {"27", "daegu"}, {"28", "incheon"}, {"29", "gwangju"}, {"30", "daejeon"}, {"31", "ulsan"},
        {"36", "sejong"}, {"41", "gyeonggi"}, {"42", "gangwon"}, {"51", "gangwon"}, {"43", "chungbuk"}, {"44", "chungnam"},
        {"45", "jeonbuk"}, {"52", "jeonbuk"}, {"46", "jeonnam"}, {"47", "gyeongbuk"}, {"48", "gyeongnam"}, {"50", "jeju"},
    };

    static String districtName(String code) {
        for (String[] d : Seo.SEOUL_DISTRICTS) if (d[0].equals(code)) return d[1];
        return null;
    }

    static String provinceOf(String code) {
        for (String[] p : PROVINCE_CODES) if (code.startsWith(p[0])) return p[1];
        return null;
    }

    /**
     * Whether road lies in the district code (the 시군구 code juso.go.kr gives, the first five digits of admCd). A Seoul
     * district's Korean name must be a whole word of the address (rows saved before nationwide addresses). Elsewhere
     * the address must start with the code's 시·도 and then name a 시, 군 or 구 (세종 has none).
     * shortcut: outside Seoul the 시·군·구 word is not matched against the code (no nationwide name table to go stale);
     * add one if a wrong 시·군·구 code within the right 시·도 ever matters.
     */
    public static boolean roadInDistrict(String road, String code) {
        List<String> w = words(road);
        String seoul = districtName(code);
        if (seoul != null) return w.contains(seoul);
        String province = provinceOf(code);
        Seo.Place place = Seo.addressPlace(road);
        if (province == null || place == null || !place.code().equals(province)) return false;
        return province.equals("sejong") || w.size() > 1 && "시군구".indexOf(w.get(1).charAt(w.get(1).length() - 1)) >= 0;
    }

    /** Whether a district code is in the console's service regions: a region's legal-dong prefix covers all or part of it. None set: no limit. */
    static boolean inServiceArea(String code, List<String> prefixes) {
        return prefixes.isEmpty() || prefixes.stream().anyMatch(p -> code.startsWith(p) || p.startsWith(code));
    }

    /** A typed road with no Seoul district in it gets the chosen one in front; a road naming any district is only trimmed. */
    public static String withDistrict(String road, String code) {
        String r = RustStr.trim(road);
        boolean named = words(r).stream().anyMatch(w -> java.util.Arrays.stream(Seo.SEOUL_DISTRICTS).anyMatch(d -> d[1].equals(w)));
        String name = districtName(code);
        return name != null && !named && !r.isEmpty() ? "서울특별시 " + name + " " + r : r;
    }

    /** Collapses whitespace, then rejects keywords the provider refuses. Null when invalid. */
    static String cleanKeyword(String raw) {
        String q = String.join(" ", words(raw));
        int len = q.codePointCount(0, q.length());
        if (len < MIN_CHARS || len > MAX_CHARS || q.codePoints().anyMatch(Character::isISOControl)) return null;
        if (q.chars().anyMatch(c -> FORBIDDEN_CHARS.indexOf(c) >= 0) || q.contains("--")) return null;
        for (String w : q.split(" ")) {
            if (FORBIDDEN_WORDS.contains(asciiLower(w))) return null;
        }
        return q;
    }

    private static String asciiLower(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) b.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        return b.toString();
    }

    private static String text(Object v) { return v instanceof String s ? RustStr.trim(s) : ""; }

    /**
     * The provider's JSON as hits; any errorCode other than "0" is an upstream failure (null). {@code legalDong} adds the
     * full 10-digit admCd as {@code legal_dong_code} (intake page only; the customer search keeps the Rust shape).
     */
    static List<Object> parse(Object v, boolean legalDong) {
        Object root = Json.at(v, "results") instanceof Map<?, ?> ? Json.at(v, "results") : v;
        Object code = Json.at(root, "common", "errorCode");
        if (!"0".equals(code)) return null;
        List<Object> out = new ArrayList<>();
        if (Json.at(root, "juso") instanceof List<?> items) {
            for (Object j : items) {
                String adm = text(Json.at(j, "admCd"));
                Map<String, Object> hit = Json.obj("road_address", text(Json.at(j, "roadAddr")), "jibun_address", text(Json.at(j, "jibunAddr")),
                        "zip_code", text(Json.at(j, "zipNo")), "building_name", text(Json.at(j, "bdNm")),
                        "district_code", adm.codePoints().limit(5).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString());
                if (legalDong) hit.put("legal_dong_code", adm);
                out.add(hit);
            }
        }
        return out;
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    List<Object> search(String key, String keyword, long page, boolean legalDong) {
        URI uri = URI.create(base + "?confmKey=" + enc(key) + "&currentPage=" + page + "&countPerPage=" + PAGE_SIZE + "&keyword=" + enc(keyword) + "&resultType=json");
        HttpResponse<String> resp;
        try {
            resp = http.send(HttpRequest.newBuilder(uri).timeout(HTTP_TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw ApiError.unavailable("provider_unreachable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiError.unavailable("provider_unreachable");
        }
        if (resp.statusCode() / 100 != 2) throw ApiError.unavailable("provider_unreachable");
        List<Object> hits;
        try {
            hits = parse(SerdeJson.parse(resp.body()), legalDong);
        } catch (RuntimeException e) {
            hits = null;
        }
        if (hits == null) throw ApiError.unavailable("provider_unreachable");
        return hits;
    }

    // ------------------------------------------------------------------ route

    /** ratelimit::UserLimiter: at most {@code max} calls per user in a sliding minute. */
    boolean admit(UUID user, int max, long now) {
        Deque<Long> q = perUser.computeIfAbsent(user, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() >= MINUTE_NANOS) q.pollFirst();
            if (q.size() >= max) return false;
            q.addLast(now);
            return true;
        }
    }

    @GetMapping("/v1/address/search")
    public ResponseEntity<byte[]> search(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        Query query = Query.parse(req.getQueryString());
        String q = query.opt("q").orElse("");
        Long pageArg = query.optI64("page").orElse(null);
        if (pageArg != null && (pageArg < 0 || pageArg > 0xFFFF_FFFFL || query.opt("page").get().startsWith("-"))) throw Query.bad();
        if (a.role() != Auth.Role.CUSTOMER && a.role() != Auth.Role.PRO) throw ApiError.forbidden();
        return Http.json(200, withArea(lookup(a.id(), q, pageArg, false)));
    }

    /** The hits with {@code in_service_area} added, as copies: the cached body stays as the provider gave it. */
    @SuppressWarnings("unchecked")
    Map<String, Object> withArea(Object body) {
        List<String> prefixes = db.sql("SELECT d.dong_prefix FROM region_dongs d JOIN regions r ON r.code = d.region_code WHERE r.active")
                .query(String.class).list();
        List<Object> hits = new ArrayList<>();
        for (Object h : (List<Object>) Json.at(body, "results")) {
            Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) h);
            m.put("in_service_area", inServiceArea(text(m.get("district_code")), prefixes));
            hits.add(m);
        }
        return Json.obj("results", hits, "page", Json.at(body, "page"));
    }

    /**
     * Limit, key, keyword and page checks, then the cached provider call. {@code limiter} is the signed-in user, or the
     * booking behind an intake link (no account there); {@code legalDong} is the intake page's variant (cached apart).
     */
    Object lookup(UUID limiter, String q, Long pageArg, boolean legalDong) {
        long now = System.nanoTime();
        if (!admit(limiter, SEARCH_PER_MIN, now)) throw ApiError.rateLimited();
        String key = providers.integ().jusoConfmKey().orElseThrow(() -> ApiError.unavailable("provider_not_configured"));
        String keyword = cleanKeyword(q);
        if (keyword == null) throw ApiError.badRequest("invalid_query");
        long page = pageArg == null ? 1 : pageArg;
        if (page < 1 || page > MAX_PAGE) throw ApiError.badRequest("invalid_page");
        String cacheKey = (legalDong ? "intake\u0000" : "") + keyword + "\u0000" + page;
        synchronized (cache) {
            Object[] hit = cache.get(cacheKey);
            if (hit != null && now - (Long) hit[0] < CACHE_TTL_NANOS) return hit[1];
        }
        Map<String, Object> body = Json.obj("results", search(key, keyword, page, legalDong), "page", page);
        synchronized (cache) {
            cache.values().removeIf(v -> now - (Long) v[0] >= CACHE_TTL_NANOS);
            if (cache.size() < CACHE_MAX) cache.put(cacheKey, new Object[] {now, body});
        }
        return body;
    }
}
