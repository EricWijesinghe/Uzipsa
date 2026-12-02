package malkkeum.api.routes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.growth.Growth;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public SEO pages rendered per request from live data: service x district landing pages under `/c/{service}/{district}`,
 * their share images, `sitemap.xml`, `robots.txt`, the notices RSS feed and the Search Console / Search Advisor
 * verification files. Korean first, English summary second. rust: seo.rs.
 */
@RestController
public class Seo {
    private static final String DEFAULT_COLOR = "#187A8F";
    private static final String CACHE_CONTROL = "public, max-age=600";
    private static final String HTML = "text/html; charset=utf-8";
    private static final int DESCRIPTION_CHARS = 150;
    private static final int FAQ_LIMIT = 10;
    private static final long REVIEW_SNIPPETS = 3;
    private static final int SNIPPET_CHARS = 200;
    private static final long NOTICE_ITEMS = 50;
    /** Keyword pages: service code, Korean search term, English name. */
    static final String[][] KEYWORDS = {
        {"move_in", "입주청소", "Move-in cleaning"}, {"move_out", "이사청소", "Move-out cleaning"}, {"studio", "원룸청소", "Studio cleaning"},
        {"kitchen", "주방청소", "Kitchen cleaning"}, {"bathroom", "욕실청소", "Bathroom cleaning"}, {"whole_home", "집전체청소", "Whole-home cleaning"},
        {"window", "창문청소", "Window cleaning"}, {"mattress", "매트리스청소", "Mattress cleaning"}, {"aircon", "에어컨청소", "Air conditioner cleaning"},
        {"sofa", "소파청소", "Sofa cleaning"}, {"disinfection", "방역소독", "Pest control and disinfection"},
    };
    /** Seoul districts: legal-dong code (what partners and bookings store), Korean and English names. */
    /** The Seoul district table (code, Korean name, English name), for the demo data. */
    public static String[][] seoulDistricts() { return SEOUL_DISTRICTS; }

    static final String[][] SEOUL_DISTRICTS = {
        {"11680", "강남구", "Gangnam-gu"}, {"11650", "서초구", "Seocho-gu"}, {"11710", "송파구", "Songpa-gu"}, {"11740", "강동구", "Gangdong-gu"},
        {"11440", "마포구", "Mapo-gu"}, {"11560", "영등포구", "Yeongdeungpo-gu"}, {"11170", "용산구", "Yongsan-gu"}, {"11200", "성동구", "Seongdong-gu"},
        {"11215", "광진구", "Gwangjin-gu"}, {"11590", "동작구", "Dongjak-gu"}, {"11620", "관악구", "Gwanak-gu"}, {"11500", "강서구", "Gangseo-gu"},
        {"11470", "양천구", "Yangcheon-gu"}, {"11530", "구로구", "Guro-gu"}, {"11545", "금천구", "Geumcheon-gu"}, {"11410", "서대문구", "Seodaemun-gu"},
        {"11380", "은평구", "Eunpyeong-gu"}, {"11110", "종로구", "Jongno-gu"}, {"11140", "중구", "Jung-gu"}, {"11230", "동대문구", "Dongdaemun-gu"},
        {"11260", "중랑구", "Jungnang-gu"}, {"11290", "성북구", "Seongbuk-gu"}, {"11305", "강북구", "Gangbuk-gu"}, {"11320", "도봉구", "Dobong-gu"},
        {"11350", "노원구", "Nowon-gu"},
    };
    private static final String[][] COMPANY_LABELS = {{"legal_name", "상호"}, {"ceo", "대표자"}, {"registration_no", "사업자등록번호"},
        {"mail_order_no", "통신판매업 신고번호"}, {"address", "주소"}, {"hosting_provider", "호스팅 제공자"}};
    /** Static website pages listed next to the generated /c/ pages. */
    private static final List<String> STATIC_PAGES = List.of("/", "/partners.html", "/privacy.html", "/terms.html", "/location-terms.html",
            "/delete-account.html");
    private static final String PAGE_STYLE = "<style>body{margin:0;font:16px/1.6 system-ui,'Pretendard',sans-serif;color:#1d2433;background:#fff}"
            + "header,footer,main{max-width:720px;margin:0 auto;padding:16px}header a{font-weight:700;color:inherit;text-decoration:none}"
            + "h1{font-size:1.6rem;margin:8px 0}h2{font-size:1.1rem;margin:24px 0 8px}.price{font-size:1.4rem;font-weight:700}"
            + ".cta{display:inline-block;padding:14px 20px;border-radius:12px;background:#2f6fed;color:#fff;font-weight:700;text-decoration:none}"
            + "details{border-top:1px solid #e5e8ef;padding:10px 0}summary{cursor:pointer;font-weight:600}footer{font-size:.85rem;color:#5b6375}"
            + "@media (prefers-color-scheme:dark){body{background:#0b1022;color:#e8ecf5}footer{color:#9aa3b8}}</style>\n</head>\n";

    private final JdbcClient db;
    private final Config cfg;

    public Seo(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    /** A Search Console / Search Advisor token: 1..=128 of ASCII letters, digits, '-' and '_'. rust: seo.rs::is_verification_token. */
    public static boolean isVerificationToken(String s) {
        return !s.isEmpty() && s.length() <= 128 && s.chars().allMatch(c -> c < 128 && (Character.isLetterOrDigit(c) || c == '-' || c == '_'));
    }

    public static String escapeHtml(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    /** Thousands separators, then the currency suffix: 45000 → "45,000원". */
    public static String krw(long n) {
        String digits = Long.toString(n);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (digits.length() - i) % 3 == 0) out.append(',');
            out.append(digits.charAt(i));
        }
        return out.append('원').toString();
    }

    /** Lowest and highest list price for the JSON-LD offer (schema data, not shown text); null for quote services. */
    static long[] priceRange(Catalog.Pricing p) {
        return switch (p) {
            case Catalog.Pricing.Fixed f -> new long[] {f.price().value(), f.price().value()};
            case Catalog.Pricing.Unit u -> range(u.units());
            case Catalog.Pricing.Counts c -> range(c.units());
            case Catalog.Pricing.Quote q -> null;
        };
    }

    private static long[] range(List<Catalog.UnitOption> units) {
        if (units.isEmpty()) return null;
        long lo = units.stream().mapToLong(u -> u.price().value()).min().getAsLong();
        long hi = units.stream().mapToLong(u -> u.price().value()).max().getAsLong();
        return new long[] {lo, hi};
    }

    /** Korean option names for unit and counts services: UNIT_NAMES.ko in website/assets/site.js. */
    private static final Map<String, String> UNIT_NAMES = Map.ofEntries(Map.entry("mattress", "1개"), Map.entry("wall", "벽걸이"),
            Map.entry("stand", "스탠드"), Map.entry("two_in_one", "2in1"), Map.entry("ceiling", "천장형"), Map.entry("seat_1_2", "1~2인용"),
            Map.entry("seat_3", "3인용"), Map.entry("seat_4_plus", "4인용 이상"), Map.entry("l_shape", "L자"), Map.entry("window_small", "작은 창"),
            Map.entry("window_large", "큰 창"), Map.entry("pest", "해충 방역"), Map.entry("mite_bedbug", "진드기·빈대"), Map.entry("sanitize", "살균·소독"),
            Map.entry("sick_house", "새집증후군"));

    static String unitName(String key) {
        String n = key.startsWith("count_") ? key.substring("count_".length()) : "";
        if (!n.isEmpty() && n.chars().allMatch(c -> c >= '0' && c <= '9')) return n + "곳";
        return UNIT_NAMES.getOrDefault(key, "");
    }

    /**
     * Fixed list prices as the website shows them ("1곳 39,000원 · 2곳 52,000원"), never a range or "from" wording;
     * null for quote services, which get no page.
     */
    static String priceText(Catalog.Pricing p) {
        return switch (p) {
            case Catalog.Pricing.Fixed f -> krw(f.price().value());
            case Catalog.Pricing.Unit u -> optionPrices(u.units());
            case Catalog.Pricing.Counts c -> optionPrices(c.units());
            case Catalog.Pricing.Quote q -> null;
        };
    }

    private static String optionPrices(List<Catalog.UnitOption> units) {
        if (units.isEmpty()) return null;
        return String.join(" · ", units.stream().map(u -> (unitName(u.labelKey()) + " " + krw(u.price().value())).strip()).toList());
    }

    /** Text of a localized JSON value: a plain string, or `{ "ko": .., "en": .. }` (Korean first). */
    static String localized(Object v) {
        if (v instanceof String s) return RustStr.trim(s);
        for (String k : new String[] {"ko", "en"}) {
            String s = Json.str(v, k);
            if (s != null) return RustStr.trim(s);
        }
        return "";
    }

    /** Rust `{:.1}`: the exact binary value rounded to one decimal, ties to even. */
    static String fmt1(double d) { return new java.math.BigDecimal(d).setScale(1, java.math.RoundingMode.HALF_EVEN).toPlainString(); }

    private static String clip(String s, int max) {
        return s.codePoints().limit(max).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    /** JSON for a `<script>` element: `<` is escaped so no value can close the element. */
    private static String scriptJson(Object v) { return SerdeJson.write(v).replace("<", "\\u003c"); }

    /** Business facts from the `business` setting; null without a name (no page then). */
    record BrandFacts(String name, String phone, String address, String logo, String og, String color, List<String[]> company) {
        static BrandFacts from(String base, Object v) {
            String name = Json.text(v, "name");
            if (name == null) return null;
            List<String[]> company = new ArrayList<>();
            for (String[] kl : COMPANY_LABELS) {
                String t = Json.text(v, "company", kl[0]);
                if (t != null) company.add(new String[] {kl[1], t});
            }
            String logo = Json.text(v, "logo_url");
            String og = Json.str(v, "brand_assets", "og_1200");
            String color = Json.text(v, "primary_color");
            return new BrandFacts(name, Json.text(v, "support_phone"), Json.text(v, "company", "address"),
                    logo == null ? null : Brand.publicUrl(base, logo), og == null ? null : Brand.publicUrl(base, og),
                    color != null && SellerRoutes.isHexColor(color) ? color : DEFAULT_COLOR, company);
        }
    }

    record Review(long rating, String body, String name) {}

    /** Everything one service x district page shows. */
    /** Pay-now: the price shown is what is charged, and nothing is added after payment. rust: seo.rs::NO_EXTRA_CHARGE. */
    static final String NO_EXTRA_CHARGE = "표시된 금액이 최종 결제 금액이며, 결제 후 추가 금액이 발생하지 않습니다.";

    record ServicePage(String base, BrandFacts brand, String service, String keyword, String english, String districtCode, String district,
            String districtEn, long[] price, String priceLine, List<String[]> faqs, long reviewCount, double reviewAvg, List<Review> reviews, List<String[]> verify) {
        String path() { return "/c/" + service + "/" + districtCode; }

        String title() { return district + " " + keyword + " 가격·후기·예약 | " + brand.name(); }

        String description() {
            return clip(district + " " + keyword + " 가격 " + priceLine + ". 검증된 전문가 배정, 앱에서 바로 예약하세요.", DESCRIPTION_CHARS);
        }

        String ogUrl() { return brand.og() != null ? brand.og() : base + path() + "/og.svg"; }

        String cta() { return base + "/app/?utm_source=seo&utm_medium=organic&utm_campaign=" + service + "_" + districtCode; }

        /** Generated answers use only the live price and the brand name; owner FAQ follows. */
        List<String[]> faqItems() {
            List<String[]> out = new ArrayList<>();
            out.add(new String[] {district + " " + keyword + " 가격은 얼마인가요?",
                district + " " + keyword + " 가격은 " + priceLine + "입니다. " + NO_EXTRA_CHARGE});
            out.add(new String[] {district + " " + keyword + " 예약은 어떻게 하나요?", brand.name() + " 앱에서 날짜와 시간을 고르면 바로 예약할 수 있어요."});
            out.addAll(faqs.stream().limit(FAQ_LIMIT).toList());
            return out;
        }

        Object jsonLd(List<String[]> faq) {
            String businessId = base + "/#business";
            Map<String, Object> local = Json.obj("@type", "LocalBusiness", "@id", businessId, "name", brand.name(), "url", base);
            if (brand.phone() != null) local.put("telephone", brand.phone());
            if (brand.address() != null) local.put("address", Json.obj("@type", "PostalAddress", "streetAddress", brand.address(), "addressCountry", "KR"));
            if (brand.logo() != null) local.put("image", brand.logo());
            if (reviewCount > 0) {
                local.put("aggregateRating", Json.obj("@type", "AggregateRating", "ratingValue", fmt1(reviewAvg),
                        "reviewCount", reviewCount, "bestRating", 5L, "worstRating", 1L));
            }
            Map<String, Object> svc = Json.obj("@type", "Service", "name", district + " " + keyword, "serviceType", keyword,
                    "areaServed", Json.obj("@type", "AdministrativeArea", "name", "서울특별시 " + district), "provider", Json.obj("@id", businessId));
            if (price != null) {
                svc.put("offers", price[0] == price[1] ? Json.obj("@type", "Offer", "priceCurrency", "KRW", "price", price[0])
                        : Json.obj("@type", "AggregateOffer", "priceCurrency", "KRW", "lowPrice", price[0], "highPrice", price[1]));
            }
            List<Object> questions = faq.stream().map(qa -> (Object) Json.obj("@type", "Question", "name", qa[0],
                    "acceptedAnswer", Json.obj("@type", "Answer", "text", qa[1]))).toList();
            return Json.obj("@context", "https://schema.org", "@graph", List.of(local, svc, Json.obj("@type", "FAQPage", "mainEntity", questions)));
        }
    }

    /** Full HTML document for one service x district page. rust: seo.rs::render_service_page. */
    static String renderServicePage(ServicePage p) {
        String title = escapeHtml(p.title());
        String desc = escapeHtml(p.description());
        String canon = escapeHtml(p.base() + p.path());
        String brand = escapeHtml(p.brand().name());
        List<String[]> faq = p.faqItems();
        StringBuilder h = new StringBuilder("<!doctype html>\n<html lang=\"ko\">\n<head>\n<meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">\n"
                + "<title>" + title + "</title>\n<meta name=\"description\" content=\"" + desc + "\">\n<link rel=\"canonical\" href=\"" + canon + "\">\n"
                + "<meta property=\"og:type\" content=\"website\">\n<meta property=\"og:site_name\" content=\"" + brand + "\">\n"
                + "<meta property=\"og:title\" content=\"" + title + "\">\n<meta property=\"og:description\" content=\"" + desc + "\">\n"
                + "<meta property=\"og:url\" content=\"" + canon + "\">\n<meta name=\"twitter:card\" content=\"summary_large_image\">\n");
        String og = escapeHtml(p.ogUrl());
        h.append("<meta property=\"og:image\" content=\"").append(og).append("\">\n<meta name=\"twitter:image\" content=\"").append(og).append("\">\n");
        for (String[] v : p.verify()) h.append("<meta name=\"").append(v[0]).append("\" content=\"").append(escapeHtml(v[1])).append("\">\n");
        h.append("<script type=\"application/ld+json\">").append(scriptJson(p.jsonLd(faq))).append("</script>\n");
        h.append(PAGE_STYLE);
        h.append("</head>\n<body>\n<header><a href=\"").append(escapeHtml(p.base())).append("/\">").append(brand).append("</a></header>\n<main>\n");
        h.append("<h1>").append(escapeHtml(p.district())).append(' ').append(escapeHtml(p.keyword())).append("</h1>\n<p lang=\"en\">")
                .append(escapeHtml(p.english())).append(" in ").append(escapeHtml(p.districtEn())).append(", Seoul. Vetted cleaners from ")
                .append(brand).append(".</p>\n");
        h.append("<section><h2>가격</h2><p class=\"price\">").append(escapeHtml(p.priceLine())).append("</p><p>").append(NO_EXTRA_CHARGE)
                .append("</p></section>\n");
        h.append("<p><a class=\"cta\" href=\"").append(escapeHtml(p.cta())).append("\">앱에서 ").append(escapeHtml(p.keyword())).append(" 예약하기</a></p>\n");
        h.append(reviewsHtml(p));
        h.append("<section><h2>자주 묻는 질문</h2>\n");
        for (String[] qa : faq) h.append("<details><summary>").append(escapeHtml(qa[0])).append("</summary><p>").append(escapeHtml(qa[1])).append("</p></details>\n");
        h.append("</section>\n</main>\n<footer>\n");
        if (p.brand().phone() != null) {
            String phone = p.brand().phone();
            StringBuilder tel = new StringBuilder();
            phone.codePoints().filter(c -> (c >= '0' && c <= '9') || c == '+').forEach(tel::appendCodePoint);
            h.append("<p>고객센터 <a href=\"tel:").append(escapeHtml(tel.toString())).append("\">").append(escapeHtml(phone)).append("</a></p>\n");
        }
        for (String[] lv : p.brand().company()) h.append("<p>").append(lv[0]).append(": ").append(escapeHtml(lv[1])).append("</p>\n");
        h.append("</footer>\n</body>\n</html>\n");
        return h.toString();
    }

    private static String reviewsHtml(ServicePage p) {
        if (p.reviewCount() == 0) return "<section><h2>후기</h2><p>첫 후기를 기다리고 있어요.</p></section>\n";
        StringBuilder h = new StringBuilder("<section><h2>후기</h2><p>평점 " + fmt1(p.reviewAvg())
                + " (" + p.reviewCount() + "건)</p><ul>\n");
        for (Review r : p.reviews()) h.append("<li>★").append(r.rating()).append(' ').append(escapeHtml(r.body())).append(" · ").append(escapeHtml(r.name())).append("</li>\n");
        return h.append("</ul></section>\n").toString();
    }

    static String sitemapXml(String base, List<String> paths) {
        StringBuilder s = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
        for (String p : paths) s.append("  <url><loc>").append(escapeHtml(base + p)).append("</loc></url>\n");
        return s.append("</urlset>\n").toString();
    }

    static String robotsTxt(String base) {
        String rules = "Allow: /\nDisallow: /admin/\nDisallow: /app/\nDisallow: /v1/\n";
        return "User-agent: *\n" + rules + "\nUser-agent: Yeti\n" + rules + "\nSitemap: " + base + "/sitemap.xml\n";
    }

    record Notice(String id, String title, String body, Instant at) {}

    static String rssXml(String base, String brand, List<Notice> items) {
        StringBuilder s = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<rss version=\"2.0\">\n<channel>\n<title>" + escapeHtml(brand + " 공지")
                + "</title>\n<link>" + escapeHtml(base) + "/</link>\n<description>" + escapeHtml(brand + " 공지사항") + "</description>\n");
        for (Notice n : items) {
            s.append("<item>\n<title>").append(escapeHtml(n.title())).append("</title>\n<link>").append(escapeHtml(base)).append("/</link>\n<guid isPermaLink=\"false\">")
                    .append(n.id()).append("</guid>\n<pubDate>").append(RustTime.rfc2822(n.at())).append("</pubDate>\n<description>")
                    .append(escapeHtml(n.body())).append("</description>\n</item>\n");
        }
        return s.append("</channel>\n</rss>\n").toString();
    }

    /** 1200x630 share card: brand colour, district and service, price. */
    static String ogSvg(String brand, String color, String title, String price) {
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1200\" height=\"630\" viewBox=\"0 0 1200 630\">\n"
                + "<rect width=\"1200\" height=\"630\" fill=\"" + escapeHtml(color) + "\"/>\n"
                + "<text x=\"80\" y=\"120\" font-family=\"sans-serif\" font-size=\"36\" fill=\"#ffffff\" opacity=\"0.85\">" + escapeHtml(brand) + "</text>\n"
                + "<text x=\"80\" y=\"330\" font-family=\"sans-serif\" font-size=\"84\" font-weight=\"700\" fill=\"#ffffff\">" + escapeHtml(title) + "</text>\n"
                + "<text x=\"80\" y=\"440\" font-family=\"sans-serif\" font-size=\"48\" fill=\"#ffffff\">" + escapeHtml(price) + "</text>\n</svg>\n";
    }

    private static String[] seoulDistrict(String code) {
        return Arrays.stream(SEOUL_DISTRICTS).filter(d -> d[0].equals(code)).findFirst().orElse(null);
    }

    private static String[] keyword(String code) { return Arrays.stream(KEYWORDS).filter(k -> k[0].equals(code)).findFirst().orElse(null); }

    private String baseUrl() { return Brand.stripTrailingSlashes(cfg.publicBaseUrl()); }

    private static ResponseEntity<String> typed(String body, String contentType) {
        return ResponseEntity.ok().header("content-type", contentType).header("cache-control", CACHE_CONTROL).body(body);
    }

    @GetMapping("/c/{service}/{district}/og.svg")
    public ResponseEntity<String> ogImage(@PathVariable String service, @PathVariable String district) {
        String[] kw = keyword(service);
        if (kw == null) throw ApiError.notFound();
        String[] d = seoulDistrict(district);
        if (d == null) throw ApiError.notFound();
        BrandFacts brand = BrandFacts.from(baseUrl(), Business.value(db));
        if (brand == null) throw ApiError.notFound();
        String price = priceText(CatalogRoutes.loadService(db, service).pricing());
        if (price == null) throw ApiError.notFound();
        return typed(ogSvg(brand.name(), brand.color(), d[1] + " " + kw[1], price), "image/svg+xml");
    }

    /** Whether a verified marketplace partner takes this service in this district (crew and pool rows never count). */
    static boolean covered(JdbcClient db, String service, String district) {
        return Boolean.TRUE.equals(Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM partner_prefs pp JOIN pros p ON p.id = pp.pro_id
                         WHERE p.status = 'verified' AND p.kind = 'partner' AND $1 = ANY(pp.services) AND $2 = ANY(pp.districts))""", service, district)
                .query(Boolean.class).single());
    }

    @GetMapping("/c/{service}/{district}")
    public ResponseEntity<String> servicePage(@PathVariable String service, @PathVariable String district) {
        String[] kw = keyword(service);
        if (kw == null) throw ApiError.notFound();
        String[] d = seoulDistrict(district);
        if (d == null) throw ApiError.notFound();
        String base = baseUrl();
        Object business = Business.value(db);
        BrandFacts brand = BrandFacts.from(base, business);
        if (brand == null) throw ApiError.notFound();
        Catalog.Service svc = CatalogRoutes.loadService(db, service);
        String priceLine = priceText(svc.pricing());
        if (priceLine == null || !covered(db, service, district)) throw ApiError.notFound();
        Object[] agg = Sql.on(db, """
                SELECT count(*), avg(r.rating)::float8 FROM reviews r JOIN bookings b ON b.id = r.booking_id
                         WHERE NOT r.hidden AND b.service_code = $1 AND b.district_code = $2""", service, district)
                .query((rs, n) -> new Object[] {rs.getLong(1), rs.getObject(2) == null ? 0.0 : rs.getDouble(2)}).single();
        List<Review> reviews = Sql.on(db, """
                SELECT r.rating, left(r.body, $3), u.name FROM reviews r JOIN bookings b ON b.id = r.booking_id JOIN users u ON u.id = r.user_id
                         WHERE NOT r.hidden AND r.body <> '' AND b.service_code = $1 AND b.district_code = $2
                         ORDER BY r.created_at DESC LIMIT $4""", service, district, SNIPPET_CHARS, REVIEW_SNIPPETS)
                .query((rs, n) -> new Review(rs.getShort(1), Growth.redactContacts(rs.getString(2)), Growth.maskName(rs.getString(3)))).list();
        ServicePage page = new ServicePage(base, brand, service, kw[1], kw[2], district, d[1], d[2], priceRange(svc.pricing()), priceLine, ownerFaqs(),
                (Long) agg[0], (Double) agg[1], reviews, verificationTokens(business));
        return typed(renderServicePage(page), HTML);
    }

    /** Search Console / Search Advisor meta tags from the business setting: [meta name, token]. */
    static List<String[]> verificationTokens(Object business) {
        List<String[]> out = new ArrayList<>();
        String g = Json.text(business, "google_site_verification");
        if (g != null) out.add(new String[] {"google-site-verification", g});
        String n = Json.text(business, "naver_site_verification");
        if (n != null) out.add(new String[] {"naver-site-verification", n});
        return out;
    }

    private List<String[]> ownerFaqs() {
        return Sql.on(db, "SELECT title, body FROM content_items WHERE kind = 'faq' AND active ORDER BY sort_order LIMIT $1", (long) FAQ_LIMIT)
                .query((rs, n) -> new String[] {localized(SerdeJson.parse(rs.getString(1))), localized(Json.at(SerdeJson.parse(rs.getString(2)), "text"))})
                .list().stream().filter(qa -> !qa[0].isEmpty() && !qa[1].isEmpty()).toList();
    }

    @GetMapping("/sitemap.xml")
    public ResponseEntity<String> sitemap() {
        List<String> active = db.sql("SELECT code FROM services WHERE active").query(String.class).list();
        TreeSet<String> paths = new TreeSet<>(STATIC_PAGES);
        List<String[]> pairs = db.sql("""
                SELECT DISTINCT sv.svc, ds.dst FROM partner_prefs pp JOIN pros p ON p.id = pp.pro_id
                         CROSS JOIN LATERAL unnest(pp.services) AS sv(svc)
                         CROSS JOIN LATERAL unnest(pp.districts) AS ds(dst)
                         WHERE p.status = 'verified' AND p.kind = 'partner'""").query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).list();
        for (String[] p : pairs) {
            if (keyword(p[0]) != null && seoulDistrict(p[1]) != null && active.contains(p[0])) paths.add("/c/" + p[0] + "/" + p[1]);
        }
        return typed(sitemapXml(baseUrl(), new ArrayList<>(paths)), "application/xml; charset=utf-8");
    }

    @GetMapping("/robots.txt")
    public ResponseEntity<String> robots() { return typed(robotsTxt(baseUrl()), "text/plain; charset=utf-8"); }

    @GetMapping("/notices.xml")
    public ResponseEntity<String> noticesFeed() {
        String brand = Json.text(Business.value(db), "name");
        if (brand == null) throw ApiError.notFound();
        List<Notice> items = Sql.on(db, """
                SELECT id, title, body, created_at FROM content_items
                         WHERE kind = 'notice' AND active AND (starts_at IS NULL OR starts_at <= now()) AND (ends_at IS NULL OR ends_at > now())
                         ORDER BY created_at DESC LIMIT $1""", NOTICE_ITEMS)
                .query((rs, n) -> new Notice(rs.getString(1), localized(SerdeJson.parse(rs.getString(2))),
                        localized(Json.at(SerdeJson.parse(rs.getString(3)), "text")), CatalogRoutes.instant(rs, "created_at")))
                .list();
        return typed(rssXml(baseUrl(), brand, items), "application/rss+xml; charset=utf-8");
    }

    /**
     * `googleTOKEN.html` / `naverTOKEN.html`, where TOKEN is the configured verification value; anything else is 404.
     * The catch-all also shapes every other one-segment 404 (ApiError with request_id, plus `allow: GET,HEAD`).
     */
    @GetMapping("/{file}")
    public ResponseEntity<String> verificationFile(@PathVariable String file) {
        if (!file.endsWith(".html")) throw ApiError.notFound();
        Object business = Business.value(db);
        for (String engine : new String[] {"google", "naver"}) {
            String token = Json.text(business, engine + "_site_verification");
            if (token != null && file.equals(engine + token + ".html")) {
                return ResponseEntity.ok().header("content-type", HTML).body(engine + "-site-verification: " + engine + escapeHtml(token) + ".html\n");
            }
        }
        throw ApiError.notFound();
    }
}
