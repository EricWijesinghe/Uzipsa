package malkkeum.api.routes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.domain.Serde;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.growth.Growth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public SEO pages rendered per request from live data: one page per active service under `/c/{service}` and one per
 * service x region under `/c/{service}/{region}` (the console's regions, else the business address's province), their
 * share images, `sitemap.xml`, `robots.txt`, the notices RSS feed and the Search Console / Search Advisor / IndexNow
 * key files. No page depends on partners: the office's own services and regions decide. rust: seo.rs.
 */
@RestController
public class Seo {
    private static final Logger LOG = LoggerFactory.getLogger(Seo.class);
    private static final String DEFAULT_COLOR = "#187A8F";
    /** The site's built-in share card (website/assets), for pages without a region card or an uploaded one. */
    static final String DEFAULT_OG = "/assets/og-image.png";
    private static final String CACHE_CONTROL = "public, max-age=600";
    static final String HTML = "text/html; charset=utf-8";
    private static final int DESCRIPTION_CHARS = 150;
    static final int FAQ_LIMIT = 10;
    private static final long REVIEW_SNIPPETS = 3;
    private static final int SNIPPET_CHARS = 200;
    private static final long NOTICE_ITEMS = 50;
    /** Keyword pages: service code, Korean search term, English name. A service not listed uses its console name. */
    static final String[][] KEYWORDS = {
        {"move_in", "입주청소", "Move-in cleaning"}, {"move_out", "이사청소", "Move-out cleaning"}, {"studio", "원룸청소", "Studio cleaning"},
        {"kitchen", "주방청소", "Kitchen cleaning"}, {"bathroom", "욕실청소", "Bathroom cleaning"}, {"whole_home", "집전체청소", "Whole-home cleaning"},
        {"window", "창문청소", "Window cleaning"}, {"mattress", "매트리스청소", "Mattress cleaning"}, {"aircon", "에어컨청소", "Air conditioner cleaning"},
        {"sofa", "소파청소", "Sofa cleaning"}, {"disinfection", "방역소독", "Pest control and disinfection"},
    };
    /** Provinces and metropolitan cities: page code, short name (what people search), long-form prefix (전라남도). */
    static final String[][] PROVINCES = {
        {"seoul", "서울", "서울"}, {"busan", "부산", "부산"}, {"daegu", "대구", "대구"}, {"incheon", "인천", "인천"}, {"gwangju", "광주", "광주"},
        {"daejeon", "대전", "대전"}, {"ulsan", "울산", "울산"}, {"sejong", "세종", "세종"}, {"gyeonggi", "경기", "경기"}, {"gangwon", "강원", "강원"},
        {"chungbuk", "충북", "충청북"}, {"chungnam", "충남", "충청남"}, {"jeonbuk", "전북", "전라북"}, {"jeonnam", "전남", "전라남"},
        {"gyeongbuk", "경북", "경상북"}, {"gyeongnam", "경남", "경상남"}, {"jeju", "제주", "제주"},
    };
    /** The Seoul district table (code, Korean name, English name), for the demo data and address names. */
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
    /** Static website pages listed next to the generated pages. */
    private static final List<String> STATIC_PAGES = List.of("/", "/partners.html", "/privacy.html", "/terms.html", "/location-terms.html",
            "/delete-account.html");
    /** The consultation-first flow (consult_first), as the customer goes through it. */
    private static final String STEPS_KO = "<section><h2>상담 예약 순서</h2><ol><li>앱이나 웹에서 원하는 청소와 날짜로 상담을 요청해요.</li>"
            + "<li>담당자가 채팅이나 전화로 집 상태와 일정을 확인해요.</li><li>금액과 방문 시간을 안내받고 결제하면 예약이 확정돼요.</li>"
            + "<li>전문 팀이 방문해 청소하고 전후 사진으로 확인해요.</li></ol></section>\n";
    static final String PAGE_STYLE = "<style>body{margin:0;font:16px/1.6 system-ui,'Pretendard',sans-serif;color:#1d2433;background:#fff}"
            + "header,footer,main{max-width:720px;margin:0 auto;padding:16px}header a{font-weight:700;color:inherit;text-decoration:none}"
            + "h1{font-size:1.6rem;margin:8px 0}h2{font-size:1.1rem;margin:24px 0 8px}.price{font-size:1.4rem;font-weight:700}"
            + ".cta{display:inline-block;padding:14px 20px;border-radius:12px;background:#2f6fed;color:#fff;font-weight:700;text-decoration:none}"
            + "details{border-top:1px solid #e5e8ef;padding:10px 0}summary{cursor:pointer;font-weight:600}footer{font-size:.85rem;color:#5b6375}"
            + "@media (prefers-color-scheme:dark){body{background:#0b1022;color:#e8ecf5}a{color:#8fb3ff}footer{color:#9aa3b8}}</style>\n";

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

    /** The from price with 부터, or 방문 견적 for a quote service: the price is final only after the consultation. */
    static String priceText(Long from) { return from == null ? "방문 견적" : krw(from) + "부터"; }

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

    static String clip(String s, int max) {
        return s.codePoints().limit(max).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    /** JSON for a `<script>` element: `<` is escaped so no value can close the element. */
    static String scriptJson(Object v) { return SerdeJson.write(v).replace("<", "\\u003c"); }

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

    /** One active service as the pages name it: search term, English name, from price (null: 방문 견적), console text, last change. */
    record SeoService(String code, String keyword, String english, Long from, String desc, String descEn, String lastmod) {}

    /** A place a page names: a console region, or the business address's province when the console has none. */
    record Place(String code, String name) {}

    record Review(long rating, String body, String name) {}

    private static String[] keyword(String code) { return Arrays.stream(KEYWORDS).filter(k -> k[0].equals(code)).findFirst().orElse(null); }

    /** The page entry of one services row; null when it has neither a known search term nor a console name. */
    static SeoService seoService(String code, Catalog.Pricing pricing, Object content, String lastmod) {
        String[] kw = keyword(code);
        Object nameV = Json.at(content, "name");
        String keyword = kw != null ? kw[1] : localized(nameV);
        if (keyword.isEmpty()) return null;
        String nameEn = Json.text(nameV, "en");
        Object descV = Json.at(content, "desc");
        if (descV == null) descV = Json.at(content, "description");
        String descEn = Json.text(descV, "en");
        return new SeoService(code, keyword, kw != null ? kw[2] : nameEn != null ? nameEn : keyword, PriceGrid.fromPrice(pricing), localized(descV),
                descEn == null ? "" : descEn, lastmod);
    }

    /** Every active service in the console's order; a row that does not decode is left out (logged), never the page. */
    static List<SeoService> services(JdbcClient db) {
        List<String[]> rows = db.sql("""
                SELECT code, pricing::text, content::text, to_char(updated_at AT TIME ZONE 'UTC', 'YYYY-MM-DD')
                  FROM services WHERE active ORDER BY sort_order, code""")
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)}).list();
        List<SeoService> out = new ArrayList<>();
        for (String[] r : rows) {
            try {
                SeoService s = seoService(r[0], Serde.read(r[1], Catalog.Pricing.class), SerdeJson.parse(r[2]), r[3]);
                if (s != null) out.add(s);
            } catch (RuntimeException e) {
                LOG.warn("seo pages skip a service whose row does not decode code={} error={}", r[0], e.getMessage());
            }
        }
        return out;
    }

    /** The province an address starts with (광주광역시 …, 전라남도 …); null when it names none. */
    static Place addressPlace(String address) {
        if (address == null || address.isBlank()) return null;
        String first = RustStr.trim(address).split("\\s+")[0];
        for (String[] p : PROVINCES) if (first.startsWith(p[1]) || first.startsWith(p[2])) return new Place(p[0], p[1]);
        return null;
    }

    /** The console's active regions in its order, else the business address's province, else none. */
    static List<Place> places(JdbcClient db, Object business) {
        List<Place> rows = db.sql("SELECT code, name FROM regions WHERE active ORDER BY sort, code")
                .query((rs, n) -> new Place(rs.getString(1), RustStr.trim(rs.getString(2)))).list();
        if (!rows.isEmpty()) return rows;
        Place p = addressPlace(Json.text(business, "company", "address"));
        return p == null ? List.of() : List.of(p);
    }

    static SeoService findService(List<SeoService> all, String code) {
        return all.stream().filter(s -> s.code().equals(code)).findFirst().orElseThrow(ApiError::notFound);
    }

    /** The store links the owner saved (https only), as [label, url]. */
    static List<String[]> stores(Object business) {
        List<String[]> out = new ArrayList<>();
        for (String[] f : new String[][] {{"app_store_url", "App Store"}, {"play_store_url", "Google Play"}}) {
            String u = Json.text(business, f[0]);
            if (u != null && u.startsWith("https://")) out.add(new String[] {f[1], u});
        }
        return out;
    }

    private static Map<String, Object> area(String name) { return Json.obj("@type", "AdministrativeArea", "name", name); }

    static List<Object> areas(List<Place> places) { return places.stream().map(p -> (Object) area(p.name())).toList(); }

    /** The business node every page's JSON-LD shares. */
    static Map<String, Object> businessLd(String base, BrandFacts brand, List<Place> places) {
        Map<String, Object> local = Json.obj("@type", "HomeAndConstructionBusiness", "@id", base + "/#business", "name", brand.name(), "url", base);
        if (brand.phone() != null) local.put("telephone", brand.phone());
        if (brand.address() != null) local.put("address", Json.obj("@type", "PostalAddress", "streetAddress", brand.address(), "addressCountry", "KR"));
        if (brand.logo() != null) local.put("image", brand.logo());
        if (!places.isEmpty()) local.put("areaServed", areas(places));
        return local;
    }

    static List<Object> faqLd(List<String[]> faq) {
        return faq.stream().map(qa -> (Object) Json.obj("@type", "Question", "name", qa[0], "acceptedAnswer", Json.obj("@type", "Answer", "text", qa[1])))
                .toList();
    }

    /** Everything one service page (place null) or service x place page shows. */
    record ServicePage(String base, BrandFacts brand, SeoService svc, Place place, List<Place> places, List<SeoService> services,
            List<String[]> faqs, long reviewCount, double reviewAvg, List<Review> reviews, List<String[]> verify, List<String[]> stores) {
        /** The place name and a space, or nothing on the service page. */
        String where() { return place == null ? "" : place.name() + " "; }

        String path() { return "/c/" + svc.code() + (place == null ? "" : "/" + place.code()); }

        String title() { return where() + svc.keyword() + " 가격·비용 상담 예약 | " + brand.name(); }

        String description() {
            return clip(where() + svc.keyword() + " " + priceText(svc.from()) + ". 아파트·원룸 " + svc.keyword()
                    + ", 상담으로 집 상태를 확인하고 금액과 방문 일정을 안내해요.", DESCRIPTION_CHARS);
        }

        String ogUrl() { return brand.og() != null ? brand.og() : place == null ? base + DEFAULT_OG : base + path() + "/og.svg"; }

        String cta() { return base + "/app/?utm_source=seo&utm_medium=organic&utm_campaign=" + svc.code() + (place == null ? "" : "_" + place.code()); }

        /** Generated answers use only the live price, the brand name and the regions; owner FAQ follows. */
        List<String[]> faqItems() {
            String w = where() + svc.keyword();
            List<String[]> out = new ArrayList<>();
            out.add(new String[] {w + " 가격은 얼마인가요?", svc.from() == null
                    ? w + " 가격은 방문 견적으로 안내해요. 집 크기와 상태를 확인한 뒤 상담에서 금액을 알려 드려요."
                    : w + " 가격은 " + krw(svc.from()) + "부터예요. 집 크기와 상태를 확인한 뒤 상담에서 최종 금액을 안내해요."});
            out.add(new String[] {w + " 예약은 어떻게 하나요?", brand.name() + " 앱이나 웹에서 상담을 요청하면 담당자가 금액과 방문 일정을 안내해요."});
            if (!places.isEmpty()) {
                out.add(new String[] {svc.keyword() + " 가능한 지역은 어디인가요?", String.join(", ", places.stream().map(Place::name).toList()) + "에서 이용할 수 있어요."});
            }
            out.addAll(SeoGuide.faq(SeoGuide.KO, svc.code()));
            out.addAll(faqs.stream().limit(FAQ_LIMIT).toList());
            return out;
        }

        Object jsonLd(List<String[]> faq) {
            Map<String, Object> local = businessLd(base, brand, places);
            if (reviewCount > 0) {
                local.put("aggregateRating", Json.obj("@type", "AggregateRating", "ratingValue", fmt1(reviewAvg),
                        "reviewCount", reviewCount, "bestRating", 5L, "worstRating", 1L));
            }
            Map<String, Object> service = Json.obj("@type", "Service", "name", where() + svc.keyword(), "serviceType", svc.keyword(),
                    "url", base + path(), "provider", Json.obj("@id", base + "/#business"));
            if (place != null) service.put("areaServed", area(place.name()));
            else if (!places.isEmpty()) service.put("areaServed", areas(places));
            if (!svc.desc().isEmpty()) service.put("description", svc.desc());
            if (svc.from() != null) service.put("offers", Json.obj("@type", "AggregateOffer", "priceCurrency", "KRW", "lowPrice", svc.from()));
            return Json.obj("@context", "https://schema.org", "@graph", List.of(local, service, Json.obj("@type", "FAQPage", "mainEntity", faqLd(faq))));
        }
    }

    /** `<head>` up to the JSON-LD: title, description, canonical, share tags and the verification metas. */
    static StringBuilder head(String lang, String title, String desc, String canon, String brand, String og, List<String[]> verify) {
        StringBuilder h = new StringBuilder("<!doctype html>\n<html lang=\"" + lang + "\">\n<head>\n<meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">\n"
                + "<title>" + title + "</title>\n<meta name=\"description\" content=\"" + desc + "\">\n<link rel=\"canonical\" href=\"" + canon + "\">\n"
                + "<meta property=\"og:type\" content=\"website\">\n<meta property=\"og:site_name\" content=\"" + brand + "\">\n"
                + "<meta property=\"og:title\" content=\"" + title + "\">\n<meta property=\"og:description\" content=\"" + desc + "\">\n"
                + "<meta property=\"og:url\" content=\"" + canon + "\">\n<meta name=\"twitter:card\" content=\"summary_large_image\">\n");
        String o = escapeHtml(og);
        h.append("<meta property=\"og:image\" content=\"").append(o).append("\">\n<meta name=\"twitter:image\" content=\"").append(o).append("\">\n");
        for (String[] v : verify) h.append("<meta name=\"").append(v[0]).append("\" content=\"").append(escapeHtml(v[1])).append("\">\n");
        return h;
    }

    /** The Korean and English addresses of one page to each other; x-default is the Korean one. */
    static String hreflang(String base, String koPath, String enPath) {
        String ko = escapeHtml(base + koPath);
        return "<link rel=\"alternate\" hreflang=\"ko\" href=\"" + ko + "\">\n<link rel=\"alternate\" hreflang=\"en\" href=\"" + escapeHtml(base + enPath)
                + "\">\n<link rel=\"alternate\" hreflang=\"x-default\" href=\"" + ko + "\">\n";
    }

    static String storesHtml(List<String[]> stores, String label) {
        if (stores.isEmpty()) return "";
        List<String> links = stores.stream().map(s -> "<a href=\"" + escapeHtml(s[1]) + "\">" + s[0] + "</a>").toList();
        return "<p>" + label + ": " + String.join(" · ", links) + "</p>\n";
    }

    /** Full HTML document for one service or service x place page. rust: seo.rs::render_service_page. */
    static String renderServicePage(ServicePage p) {
        String title = escapeHtml(p.title());
        String brand = escapeHtml(p.brand().name());
        String base = escapeHtml(p.base());
        String kw = escapeHtml(p.svc().keyword());
        String w = escapeHtml(p.where());
        List<String[]> faq = p.faqItems();
        StringBuilder h = head("ko", title, escapeHtml(p.description()), escapeHtml(p.base() + p.path()), brand, p.ogUrl(), p.verify());
        if (p.place() == null) h.append(hreflang(p.base(), p.path(), "/en" + p.path()));
        h.append("<script type=\"application/ld+json\">").append(scriptJson(p.jsonLd(faq))).append("</script>\n");
        h.append(PAGE_STYLE);
        h.append("</head>\n<body>\n<header><a href=\"").append(base).append("/\">").append(brand).append("</a></header>\n<main>\n");
        h.append("<h1>").append(w).append(kw).append("</h1>\n");
        if (!p.svc().desc().isEmpty()) h.append("<p>").append(escapeHtml(p.svc().desc())).append("</p>\n");
        h.append("<p>").append(w).append("아파트·원룸·빌라 ").append(kw).append(", ").append(brand).append("에서 상담으로 집 상태를 확인한 뒤 전문 팀이 방문해요.</p>\n");
        String intro = SeoGuide.intro(SeoGuide.KO, p.svc().code());
        if (!intro.isEmpty()) h.append("<p>").append(escapeHtml(intro)).append("</p>\n");
        h.append("<section><h2>가격</h2><p class=\"price\">").append(escapeHtml(priceText(p.svc().from())))
                .append("</p><p>집 크기와 상태에 따라 상담 후 최종 금액을 안내해요.</p></section>\n");
        h.append(STEPS_KO);
        h.append("<p><a class=\"cta\" href=\"").append(escapeHtml(p.cta())).append("\">").append(kw).append(" 상담 예약하기</a></p>\n");
        h.append(storesHtml(p.stores(), "앱 내려받기"));
        if (p.place() == null && !p.places().isEmpty()) {
            h.append("<section><h2>지역별 ").append(kw).append("</h2><ul>\n");
            for (Place pl : p.places()) {
                h.append("<li><a href=\"").append(base).append("/c/").append(escapeHtml(p.svc().code())).append('/').append(escapeHtml(pl.code())).append("\">")
                        .append(escapeHtml(pl.name())).append(' ').append(kw).append("</a></li>\n");
            }
            h.append("</ul></section>\n");
        }
        String at = p.place() == null ? "" : "/" + escapeHtml(p.place().code());
        h.append("<section><h2>다른 청소 서비스</h2><ul>\n");
        for (SeoService o : p.services()) {
            if (o.code().equals(p.svc().code())) continue;
            h.append("<li><a href=\"").append(base).append("/c/").append(escapeHtml(o.code())).append(at).append("\">").append(w).append(escapeHtml(o.keyword()))
                    .append("</a></li>\n");
        }
        h.append("</ul></section>\n");
        h.append(reviewsHtml(p));
        h.append("<section><h2>자주 묻는 질문</h2>\n");
        for (String[] qa : faq) h.append("<details><summary>").append(escapeHtml(qa[0])).append("</summary><p>").append(escapeHtml(qa[1])).append("</p></details>\n");
        h.append("</section>\n</main>\n");
        h.append(footer(p.brand()));
        return h.append("</body>\n</html>\n").toString();
    }

    static String footer(BrandFacts brand) {
        StringBuilder h = new StringBuilder("<footer>\n");
        if (brand.phone() != null) {
            String phone = brand.phone();
            StringBuilder tel = new StringBuilder();
            phone.codePoints().filter(c -> (c >= '0' && c <= '9') || c == '+').forEach(tel::appendCodePoint);
            h.append("<p>고객센터 <a href=\"tel:").append(escapeHtml(tel.toString())).append("\">").append(escapeHtml(phone)).append("</a></p>\n");
        }
        for (String[] lv : brand.company()) h.append("<p>").append(lv[0]).append(": ").append(escapeHtml(lv[1])).append("</p>\n");
        return h.append("</footer>\n").toString();
    }

    private static String reviewsHtml(ServicePage p) {
        if (p.reviewCount() == 0) return "<section><h2>후기</h2><p>첫 후기를 기다리고 있어요.</p></section>\n";
        StringBuilder h = new StringBuilder("<section><h2>후기</h2><p>평점 " + fmt1(p.reviewAvg())
                + " (" + p.reviewCount() + "건)</p><ul>\n");
        for (Review r : p.reviews()) h.append("<li>★").append(r.rating()).append(' ').append(escapeHtml(r.body())).append(" · ").append(escapeHtml(r.name())).append("</li>\n");
        return h.append("</ul></section>\n").toString();
    }

    /** Links to every service page, for the home page (seller-info field seo_links): crawlable without JavaScript. */
    static String seoLinks(List<SeoService> services) {
        StringBuilder h = new StringBuilder();
        for (SeoService s : services) h.append("<li><a href=\"/c/").append(escapeHtml(s.code())).append("\">").append(escapeHtml(s.keyword())).append("</a></li>");
        return h.toString();
    }

    /** Every public page with its last change (null: not tracked), by path. The home pages change with the newest service. */
    static TreeMap<String, String> sitemapEntries(List<SeoService> services, List<Place> places) {
        TreeMap<String, String> out = new TreeMap<>();
        for (String p : STATIC_PAGES) out.put(p, null);
        String newest = services.stream().map(SeoService::lastmod).max(String::compareTo).orElse(null);
        out.put("/", newest);
        out.put("/en/", newest);
        for (SeoService s : services) {
            out.put("/c/" + s.code(), s.lastmod());
            out.put("/en/c/" + s.code(), s.lastmod());
            for (Place pl : places) out.put("/c/" + s.code() + "/" + pl.code(), s.lastmod());
        }
        return out;
    }

    static String sitemapXml(String base, Map<String, String> entries) {
        StringBuilder s = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
        entries.forEach((p, lastmod) -> {
            s.append("  <url><loc>").append(escapeHtml(base + p)).append("</loc>");
            if (lastmod != null) s.append("<lastmod>").append(lastmod).append("</lastmod>");
            s.append("</url>\n");
        });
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

    /** 1200x630 share card: brand colour, place and service, price. */
    static String ogSvg(String brand, String color, String title, String price) {
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1200\" height=\"630\" viewBox=\"0 0 1200 630\">\n"
                + "<rect width=\"1200\" height=\"630\" fill=\"" + escapeHtml(color) + "\"/>\n"
                + "<text x=\"80\" y=\"120\" font-family=\"sans-serif\" font-size=\"36\" fill=\"#ffffff\" opacity=\"0.85\">" + escapeHtml(brand) + "</text>\n"
                + "<text x=\"80\" y=\"330\" font-family=\"sans-serif\" font-size=\"84\" font-weight=\"700\" fill=\"#ffffff\">" + escapeHtml(title) + "</text>\n"
                + "<text x=\"80\" y=\"440\" font-family=\"sans-serif\" font-size=\"48\" fill=\"#ffffff\">" + escapeHtml(price) + "</text>\n</svg>\n";
    }

    String baseUrl() { return Brand.stripTrailingSlashes(cfg.publicBaseUrl()); }

    static ResponseEntity<String> typed(String body, String contentType) {
        return ResponseEntity.ok().header("content-type", contentType).header("cache-control", CACHE_CONTROL).body(body);
    }

    private static Place findPlace(List<Place> places, String code) {
        return places.stream().filter(p -> p.code().equals(code)).findFirst().orElseThrow(ApiError::notFound);
    }

    @GetMapping("/c/{service}/{district}/og.svg")
    public ResponseEntity<String> ogImage(@PathVariable String service, @PathVariable String district) {
        Object business = Business.value(db);
        BrandFacts brand = BrandFacts.from(baseUrl(), business);
        if (brand == null) throw ApiError.notFound();
        SeoService svc = findService(services(db), service);
        Place place = findPlace(places(db, business), district);
        return typed(ogSvg(brand.name(), brand.color(), place.name() + " " + svc.keyword(), priceText(svc.from())), "image/svg+xml");
    }

    @GetMapping("/c/{service}")
    public ResponseEntity<String> servicePage(@PathVariable String service) { return page(service, null); }

    @GetMapping("/c/{service}/{district}")
    public ResponseEntity<String> placePage(@PathVariable String service, @PathVariable String district) { return page(service, district); }

    private ResponseEntity<String> page(String service, String placeCode) {
        String base = baseUrl();
        Object business = Business.value(db);
        BrandFacts brand = BrandFacts.from(base, business);
        if (brand == null) throw ApiError.notFound();
        List<SeoService> all = services(db);
        SeoService svc = findService(all, service);
        List<Place> places = places(db, business);
        Place place = placeCode == null ? null : findPlace(places, placeCode);
        // Reviews of the service anywhere: a region is a set of districts, and one region's few reviews would say little.
        Object[] agg = Sql.on(db, """
                SELECT count(*), avg(r.rating)::float8 FROM reviews r JOIN bookings b ON b.id = r.booking_id
                         WHERE NOT r.hidden AND b.service_code = $1""", service)
                .query((rs, n) -> new Object[] {rs.getLong(1), rs.getObject(2) == null ? 0.0 : rs.getDouble(2)}).single();
        List<Review> reviews = Sql.on(db, """
                SELECT r.rating, left(r.body, $2), u.name FROM reviews r JOIN bookings b ON b.id = r.booking_id JOIN users u ON u.id = r.user_id
                         WHERE NOT r.hidden AND r.body <> '' AND b.service_code = $1
                         ORDER BY r.created_at DESC LIMIT $3""", service, SNIPPET_CHARS, REVIEW_SNIPPETS)
                .query((rs, n) -> new Review(rs.getShort(1), Growth.redactContacts(rs.getString(2)), Growth.maskName(rs.getString(3)))).list();
        ServicePage page = new ServicePage(base, brand, svc, place, places, all, ownerFaqs(), (Long) agg[0], (Double) agg[1], reviews,
                verificationTokens(business), stores(business));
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

    /** The sitemap as served; IndexNow pings when it changes. */
    static String sitemapOf(JdbcClient db, String base) { return sitemapXml(base, sitemapEntries(services(db), places(db, Business.value(db)))); }

    @GetMapping("/sitemap.xml")
    public ResponseEntity<String> sitemap() { return typed(sitemapOf(db, baseUrl()), "application/xml; charset=utf-8"); }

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
     * `googleTOKEN.html` / `naverTOKEN.html`, where TOKEN is the configured verification value, and the IndexNow key file
     * `KEY.txt`; anything else is 404. The catch-all also shapes every other one-segment 404 (ApiError with request_id,
     * plus `allow: GET,HEAD`).
     */
    @GetMapping("/{file}")
    public ResponseEntity<String> verificationFile(@PathVariable String file) {
        if (file.endsWith(".txt")) {
            String key = IndexNow.key(db);
            if (key != null && file.equals(key + ".txt")) return ResponseEntity.ok().header("content-type", "text/plain; charset=utf-8").body(key);
            throw ApiError.notFound();
        }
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
