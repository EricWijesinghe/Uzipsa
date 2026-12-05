package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.routes.Seo.BrandFacts;
import malkkeum.api.routes.Seo.Place;
import malkkeum.api.routes.Seo.SeoService;
import malkkeum.domain.Serde;
import malkkeum.domain.catalog.Catalog;
import org.junit.jupiter.api.Test;

/** The keyword pages without a database: what a search engine reads on each page, the sitemap and the IndexNow rules. */
class SeoPagesTest {
    private static final String BASE = "https://uzipsa.example";
    private static final Pattern LD = Pattern.compile("<script type=\"application/ld\\+json\">(.*?)</script>", Pattern.DOTALL);
    /** Toss-era promises the consultation flow must never make. */
    private static final List<String> FORBIDDEN = List.of("추가 금액이 발생하지 않", "1분 만에 예약", "1분 예약", "현장 확인 후 견적");

    private static final Object BUSINESS = SerdeJson.parse("""
            {"name":"우집사","name_en":"Uzipsa","support_phone":"062-123-4567","company":{"address":"광주광역시 북구 첨단과기로 1"},
             "app_store_url":"https://apps.apple.com/kr/app/id1","play_store_url":"http://not-https.example","google_site_verification":"gTok"}""");
    private static final BrandFacts BRAND = BrandFacts.from(BASE, BUSINESS);
    private static final SeoService MOVE_IN = new SeoService("move_in", "입주청소", "Move-in cleaning", 180_000L, "새 집 입주 전 구석구석", "", "2026-12-01");
    private static final SeoService QUOTE = new SeoService("disinfection", "방역소독", "Pest control and disinfection", null, "", "", "2026-11-20");
    private static final List<SeoService> ALL = List.of(MOVE_IN, QUOTE);
    private static final List<Place> PLACES = List.of(new Place("gwangju", "광주"), new Place("jeonnam", "전남"));

    private static Seo.ServicePage page(SeoService svc, Place place) {
        return new Seo.ServicePage(BASE, BRAND, svc, place, PLACES, ALL, List.<String[]>of(new String[] {"주차는요?", "건물에 주차해요."}), 0, 0.0, List.of(),
                Seo.verificationTokens(BUSINESS), Seo.stores(BUSINESS));
    }

    /** The page's JSON-LD, parsed (a parse failure fails the test). */
    private static Object ld(String html) {
        Matcher m = LD.matcher(html);
        assertTrue(m.find(), "no JSON-LD");
        return SerdeJson.parse(m.group(1));
    }

    private static Object node(Object ld, String type) {
        for (Object n : (List<?>) Json.at(ld, "@graph")) if (type.equals(Json.str(n, "@type"))) return n;
        throw new AssertionError("no " + type + " node in " + SerdeJson.write(ld));
    }

    private static void noForbidden(String html) {
        for (String f : FORBIDDEN) assertFalse(html.contains(f), "page says " + f);
        assertEquals(html.split("</head>", -1).length - 1, html.split("<html ", -1).length - 1, "one </head> per page");
    }

    @Test
    void regionPageCarriesTheKeywordsPriceStepsAndStructuredData() {
        String html = Seo.renderServicePage(page(MOVE_IN, PLACES.get(0)));
        assertTrue(html.contains("<title>광주 입주청소 가격·비용 상담 예약 | 우집사</title>"), html);
        assertTrue(html.contains("<h1>광주 입주청소</h1>") && html.contains("아파트·원룸·빌라 입주청소"), html);
        assertTrue(html.contains("<p class=\"price\">180,000원부터</p>") && html.contains("상담 예약 순서"), html);
        assertTrue(html.contains("<link rel=\"canonical\" href=\"https://uzipsa.example/c/move_in/gwangju\">"), html);
        assertTrue(html.contains("<meta name=\"google-site-verification\" content=\"gTok\">"), html);
        assertTrue(html.contains("href=\"https://apps.apple.com/kr/app/id1\">App Store</a>") && !html.contains("not-https"), "https store links only");
        assertTrue(html.contains("<a href=\"https://uzipsa.example/c/disinfection/gwangju\">광주 방역소독</a>"), "links the other services in the region");
        assertTrue(html.contains("utm_campaign=move_in_gwangju"), html);
        assertFalse(html.contains("hreflang"), "a region page has no English twin");
        assertTrue(html.contains("/c/move_in/gwangju/og.svg"), "the region card when no share image was uploaded");
        noForbidden(html);
        Object ld = ld(html);
        Object business = node(ld, "HomeAndConstructionBusiness");
        assertEquals("우집사", Json.str(business, "name"));
        assertEquals(2, ((List<?>) Json.at(business, "areaServed")).size());
        Object service = node(ld, "Service");
        assertEquals("광주", Json.str(service, "areaServed", "name"));
        assertEquals("AggregateOffer", Json.str(service, "offers", "@type"));
        assertEquals(180_000L, Json.at(service, "offers", "lowPrice"));
        List<?> faq = (List<?>) Json.at(node(ld, "FAQPage"), "mainEntity");
        assertEquals(7, faq.size(), "price, booking, regions, the 3 guide questions, then the owner's");
        assertEquals("광주 입주청소 가격은 180,000원부터예요. 집 크기와 상태를 확인한 뒤 상담에서 최종 금액을 안내해요.", Json.str(faq.get(0), "acceptedAnswer", "text"));
        assertEquals("입주청소는 언제 하는 게 좋나요?", Json.str(faq.get(3), "name"));
        assertEquals("주차는요?", Json.str(faq.get(6), "name"), "the owner's questions come last");
    }

    @Test
    void everyServicePageCarriesItsGuideWithTheSearchedPhrases() {
        // The long-tail phrases people search, each on the page that answers it (keywords.md keeps the map).
        String[][] phrases = {{"move_in", "입주청소 가격", "아파트 입주청소", "입주청소 비용"}, {"move_out", "이사청소 비용", "아파트 이사청소"},
            {"studio", "원룸 청소 업체"}, {"whole_home", "청소대행", "집청소 업체", "거주청소"}, {"bathroom", "화장실 청소", "욕실 청소"},
            {"kitchen", "주방 청소 업체"}, {"window", "유리창 청소"}, {"mattress", "매트리스 청소 업체", "진드기"},
            {"aircon", "에어컨 청소 비용", "벽걸이", "천장형"}, {"sofa", "소파 얼룩 제거"}, {"disinfection", "해충 방역", "새집증후군", "빈대"}};
        for (String[] row : phrases) {
            String[] kw = Arrays.stream(Seo.KEYWORDS).filter(k -> k[0].equals(row[0])).findFirst().orElseThrow();
            SeoService s = new SeoService(row[0], kw[1], kw[2], null, "", "", "2026-12-05");
            String html = Seo.renderServicePage(page(s, null));
            for (int i = 1; i < row.length; i++) assertTrue(html.contains(row[i]), row[0] + " lacks " + row[i]);
            List<?> faq = (List<?>) Json.at(node(ld(html), "FAQPage"), "mainEntity");
            assertTrue(faq.size() >= 6, row[0] + ": price, booking, regions, at least 2 guide questions, the owner's");
            noForbidden(html);
            String en = SeoEnglish.renderService(BASE, BUSINESS, BRAND, s, ALL, PLACES, List.of(), List.of());
            assertTrue(en.contains("<p>" + SeoGuide.intro(SeoGuide.EN, row[0]) + "</p>"), en);
            assertEquals(4, ((List<?>) Json.at(node(ld(en), "FAQPage"), "mainEntity")).size(), row[0] + " English: price, booking, 2 guide questions");
        }
        assertEquals(Seo.KEYWORDS.length, SeoGuide.KO.length, "every keyword service has a Korean guide");
        assertEquals(Seo.KEYWORDS.length, SeoGuide.EN.length, "and an English one");
        assertEquals("", SeoGuide.intro(SeoGuide.KO, "cafe"), "a console-only service has no guide");
    }

    @Test
    void theRustServerServesTheSameKoreanGuide() throws java.io.IOException {
        Path rs = Path.of("").toAbsolutePath();
        while (rs != null && !Files.exists(rs.resolve("backend/crates/api/src/seo_guide.rs"))) rs = rs.getParent();
        assertTrue(rs != null, "seo_guide.rs not found above " + Path.of("").toAbsolutePath());
        String rust = Files.readString(rs.resolve("backend/crates/api/src/seo_guide.rs"));
        for (String[] row : SeoGuide.KO) for (String s : row) assertTrue(rust.contains("\"" + s + "\""), "seo_guide.rs lacks: " + s);
        assertEquals(SeoGuide.KO.length, rust.split("\n    \\(\n        \"", -1).length - 1, "same number of services");
    }

    @Test
    void servicePageLinksEveryRegionAndItsEnglishTwin() {
        String html = Seo.renderServicePage(page(MOVE_IN, null));
        assertTrue(html.contains("<title>입주청소 가격·비용 상담 예약 | 우집사</title>"), html);
        assertTrue(html.contains("<link rel=\"alternate\" hreflang=\"ko\" href=\"https://uzipsa.example/c/move_in\">"), html);
        assertTrue(html.contains("<link rel=\"alternate\" hreflang=\"en\" href=\"https://uzipsa.example/en/c/move_in\">"), html);
        assertTrue(html.contains("<link rel=\"alternate\" hreflang=\"x-default\" href=\"https://uzipsa.example/c/move_in\">"), html);
        assertTrue(html.contains("<a href=\"https://uzipsa.example/c/move_in/gwangju\">광주 입주청소</a>"), html);
        assertTrue(html.contains("<a href=\"https://uzipsa.example/c/move_in/jeonnam\">전남 입주청소</a>"), html);
        assertTrue(html.contains(BASE + Seo.DEFAULT_OG), "no region card for a page without a region");
        assertEquals(2, ((List<?>) Json.at(node(ld(html), "Service"), "areaServed")).size());
    }

    @Test
    void quoteServiceSaysVisitQuoteAndOffersNoPrice() {
        String html = Seo.renderServicePage(page(QUOTE, PLACES.get(1)));
        assertTrue(html.contains("<p class=\"price\">방문 견적</p>") && html.contains("전남 방역소독 가격은 방문 견적으로 안내해요."), html);
        assertNull(Json.at(node(ld(html), "Service"), "offers"));
        noForbidden(html);
    }

    @Test
    void ownerTextCannotBreakOutOfThePage() {
        SeoService evil = new SeoService("x", "<b>청소</b>", "X", 1L, "</script><script>alert(1)</script>", "", "2026-01-01");
        String html = Seo.renderServicePage(page(evil, null));
        assertFalse(html.contains("<script>alert"), html);
        ld(html);
    }

    @Test
    void englishPagesNameTheServicesAndPointBackToKorean() {
        String home = SeoEnglish.renderHome(BASE, BUSINESS, BRAND, ALL, PLACES, List.of(), Seo.stores(BUSINESS));
        assertTrue(home.contains("<html lang=\"en\">") && home.contains("<title>Uzipsa - Home and apartment cleaning in Korea, move-in and move-out cleaning</title>"), home);
        assertTrue(home.contains("apartment cleaning in Korea") && home.contains("aircon cleaning") && home.contains("move-in cleaning"), home);
        assertTrue(home.contains("<link rel=\"alternate\" hreflang=\"ko\" href=\"https://uzipsa.example/\">"), home);
        assertTrue(home.contains("<link rel=\"alternate\" hreflang=\"en\" href=\"https://uzipsa.example/en/\">"), home);
        assertTrue(home.contains("<a href=\"https://uzipsa.example/en/c/move_in\">Move-in cleaning</a> · From ₩180,000"), home);
        assertTrue(home.contains("Uzipsa (우집사)") && home.contains("apartments"), home);
        assertEquals("우집사", Json.str(node(ld(home), "HomeAndConstructionBusiness"), "alternateName"));
        String svc = SeoEnglish.renderService(BASE, BUSINESS, BRAND, QUOTE, ALL, PLACES, List.of(), List.of());
        assertTrue(svc.contains("<h1>Pest control and disinfection</h1>") && svc.contains("Price after a consultation"), svc);
        assertTrue(svc.contains("<link rel=\"alternate\" hreflang=\"ko\" href=\"https://uzipsa.example/c/disinfection\">"), svc);
        assertTrue(svc.contains("<link rel=\"canonical\" href=\"https://uzipsa.example/en/c/disinfection\">"), svc);
        node(ld(svc), "FAQPage");
        noForbidden(home + svc);
    }

    @Test
    void englishHomeHasTheDownloadBlockWithABadgePerConsoleStoreLink() {
        Object both = SerdeJson.parse("""
                {"name":"우집사","name_en":"Uzipsa","app_store_url":"https://apps.apple.com/kr/app/id1?a=1&b=2","play_store_url":"https://play.google.com/store/apps/details?id=kr.co.uzipsa.customer",
                 "brand_assets":{"apple_180":"/media/brand/apple.png"}}""");
        String home = SeoEnglish.renderHome(BASE, both, BrandFacts.from(BASE, both), ALL, PLACES, List.of(), Seo.stores(both));
        assertTrue(home.contains("<link rel=\"stylesheet\" href=\"https://uzipsa.example/assets/download.css?v=1\">"), home);
        assertTrue(home.contains("<section id=\"download\" class=\"dl has-store\" aria-labelledby=\"dl-title\">"), home);
        assertTrue(home.contains("<a class=\"store-badge\" href=\"https://apps.apple.com/kr/app/id1?a=1&amp;b=2\" aria-label=\"Download on the App Store\">"), home);
        assertTrue(home.contains("<small>Download on the</small><b>App Store</b>"), home);
        assertTrue(home.contains("<a class=\"store-badge\" href=\"https://play.google.com/store/apps/details?id=kr.co.uzipsa.customer\" aria-label=\"Get it on Google Play\">"), home);
        assertTrue(home.contains("<small>GET IT ON</small><b>Google Play</b>") && home.contains("fill=\"#4285F4\""), home);
        assertTrue(home.contains("<span>Book on the web, no app needed</span>") && home.contains("<b>Welcome coupon</b>"), home);
        assertTrue(home.contains("<source type=\"image/webp\" srcset=\"https://uzipsa.example/assets/app-home-en.webp\">"), home);
        assertTrue(home.contains("<img class=\"dl-appicon\" src=\"/media/brand/apple.png\""), home);
        assertTrue(home.contains("id=\"dl-qr\"") && home.contains("<script type=\"module\" src=\"https://uzipsa.example/assets/dl-qr.js\"></script>"), home);
        assertFalse(home.contains("Get the app:"), "the plain store links are gone");

        // The fixture's Play link is not https: only the App Store badge.
        String one = SeoEnglish.renderHome(BASE, BUSINESS, BRAND, ALL, PLACES, List.of(), Seo.stores(BUSINESS));
        assertTrue(one.contains("aria-label=\"Download on the App Store\"") && !one.contains("Google Play"), one);
        assertTrue(one.contains("src=\"/assets/icon-192.png\""), "the default icon until the console has one");

        Object none = SerdeJson.parse("{\"name\":\"우집사\",\"name_en\":\"Uzipsa\"}");
        String bare = SeoEnglish.renderHome(BASE, none, BrandFacts.from(BASE, none), ALL, PLACES, List.of(), Seo.stores(none));
        assertTrue(bare.contains("<section id=\"download\" class=\"dl\"") && bare.contains("Book on the web, no app needed"), bare);
        assertFalse(bare.contains("store-badge") || bare.contains("dl-qr") || bare.contains("dl-stores"), "no store link: no badges and no scan code");
    }

    @Test
    void sitemapListsEveryPageWithItsLastChange() {
        TreeMap<String, String> e = Seo.sitemapEntries(ALL, PLACES);
        assertEquals("2026-12-01", e.get("/"), "the home changes with the newest service");
        assertEquals("2026-12-01", e.get("/en/"));
        assertEquals("2026-11-20", e.get("/c/disinfection/jeonnam"));
        assertEquals("2026-12-01", e.get("/en/c/move_in"));
        assertTrue(e.containsKey("/c/move_in") && e.containsKey("/privacy.html") && e.get("/privacy.html") == null);
        assertEquals(7 + 2 * (2 + PLACES.size()), e.size(), "6 static pages and /en/, then per service: ko, en and each region");
        String xml = Seo.sitemapXml(BASE, e);
        assertTrue(xml.contains("<url><loc>https://uzipsa.example/c/move_in/gwangju</loc><lastmod>2026-12-01</lastmod></url>"), xml);
        assertEquals(List.of(), Seo.sitemapEntries(List.of(), List.of()).keySet().stream().filter(p -> p.startsWith("/c/")).toList());
    }

    @Test
    void anAddressGivesItsProvinceWhenTheConsoleHasNoRegions() {
        assertEquals(new Place("gwangju", "광주"), Seo.addressPlace("광주광역시 북구 첨단과기로 1"));
        assertEquals(new Place("jeonnam", "전남"), Seo.addressPlace(" 전라남도 나주시 빛가람로 1"));
        assertEquals(new Place("jeonnam", "전남"), Seo.addressPlace("전남 순천시"));
        assertEquals(new Place("gyeonggi", "경기"), Seo.addressPlace("경기도 광주시 경충대로 1"), "경기도 광주시 is in 경기");
        assertNull(Seo.addressPlace("Somewhere 1"));
        assertNull(Seo.addressPlace(" "));
        assertNull(Seo.addressPlace(null));
    }

    @Test
    void servicesUseTheSearchTermOrTheConsoleName() {
        Catalog.Pricing fixed = Serde.read("{\"type\":\"fixed\",\"price\":45000,\"minutes\":120}", Catalog.Pricing.class);
        SeoService known = Seo.seoService("move_out", fixed, SerdeJson.parse("{\"name\":{\"ko\":\"이사 청소\",\"en\":\"Moving\"}}"), "2026-12-04");
        assertEquals("이사청소", known.keyword());
        assertEquals("Move-out cleaning", known.english());
        assertEquals(45_000L, known.from());
        SeoService own = Seo.seoService("cafe", fixed, SerdeJson.parse("{\"name\":{\"ko\":\" 카페 청소 \",\"en\":\"Cafe cleaning\"},\"desc\":{\"ko\":\"매장\",\"en\":\"Shops\"}}"),
                "2026-12-04");
        assertEquals(List.of("카페 청소", "Cafe cleaning", "매장", "Shops"), List.of(own.keyword(), own.english(), own.desc(), own.descEn()));
        assertNull(Seo.seoService("nameless", fixed, SerdeJson.parse("{}"), "2026-12-04"), "no term and no name: no page");
        assertEquals("<li><a href=\"/c/move_in\">입주청소</a></li><li><a href=\"/c/disinfection\">방역소독</a></li>", Seo.seoLinks(ALL));
    }

    @Test
    void unknownServiceOrRegionIsNotFound() {
        assertEquals(404, assertThrows(ApiError.class, () -> Seo.findService(ALL, "nope")).status());
        assertEquals(MOVE_IN, Seo.findService(ALL, "move_in"));
    }

    @Test
    void indexNowPingsOnlyAChangeAndAtMostHourly() {
        Instant t = Instant.parse("2026-12-04T00:00:00Z");
        assertTrue(IndexNow.due(new IndexNow.State(null, null, null), "h1", t), "first pass");
        assertFalse(IndexNow.due(new IndexNow.State("k", "h1", t.minusSeconds(86_400)), "h1", t), "nothing changed");
        assertFalse(IndexNow.due(new IndexNow.State("k", "h0", t.minusSeconds(60)), "h1", t), "an attempt a minute ago");
        assertTrue(IndexNow.due(new IndexNow.State("k", "h0", t.minus(IndexNow.MIN_GAP)), "h1", t));
        Map<String, Object> body = IndexNow.body(BASE, "abc", List.of("/", "/c/move_in"));
        assertEquals("uzipsa.example", body.get("host"));
        assertEquals("https://uzipsa.example/abc.txt", body.get("keyLocation"));
        assertEquals(List.of("https://uzipsa.example/", "https://uzipsa.example/c/move_in"), body.get("urlList"));
        assertTrue(IndexNow.newKey().matches("[0-9a-f]{32}"));
        assertEquals(64, IndexNow.sha256("x").length());
    }
}
