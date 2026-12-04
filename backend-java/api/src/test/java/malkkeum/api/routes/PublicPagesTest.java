package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.domain.Serde;
import malkkeum.domain.cancelpolicy.CancelPolicy;
import org.junit.jupiter.api.Test;

/** Ports of the unit tests in setup/brand.rs, seller.rs, seller/live.rs, seo.rs, app_links.rs and domains.rs. */
class PublicPagesTest {
    private static final String BASE = "https://shop.example";
    private static final String PNG = "/files/0123456789abcdef0123456789abcdef.png";

    private static Object j(String json) { return SerdeJson.parse(json); }

    @Test
    void brandAssetsAreAbsolutePublicUrlsOfSetSlotsOnly() {
        Map<String, Object> a = Brand.assets("http://127.0.0.1:8080", j("{\"logo_url\":\"" + PNG + "\",\"brand_assets\":{\"og_1200\":\"" + PNG + "\"}}"));
        assertEquals("http://127.0.0.1:8080/v1" + PNG, a.get("logo"));
        assertEquals("http://127.0.0.1:8080/v1" + PNG, a.get("og_1200"));
        assertNull(a.get("icon_192"));
        assertEquals("https://cdn.example/l.png", Brand.assets(BASE, j("{\"logo_url\":\"https://cdn.example/l.png\"}")).get("logo"));
        assertTrue(Brand.isBrandFile(j("{\"logo_url\":\"" + PNG + "\"}"), "0123456789abcdef0123456789abcdef.png"));
        assertFalse(Brand.isBrandFile(j("{}"), "0123456789abcdef0123456789abcdef.png"));
    }

    @Test
    void manifestsFollowTheProfileAndFallBackToBuiltInIcons() {
        Map<String, Object> plain = Brand.manifest("customer", j("{}"));
        assertEquals(Brand.DEFAULT_NAME, plain.get("name"));
        assertEquals(Brand.DEFAULT_COLOR, plain.get("theme_color"));
        assertEquals("/app/icons/Icon-192.png", Json.at(((List<?>) plain.get("icons")).get(0), "src"));
        assertEquals("maskable", Json.at(((List<?>) plain.get("icons")).get(2), "purpose"));
        Object b = j("{\"name\":\"반짝\",\"short_name\":\"반짝\",\"primary_color\":\"#112233\",\"tagline\":\"깨끗하게\",\"brand_assets\":{\"icon_192\":\""
                + PNG + "\",\"maskable_512\":\"" + PNG + "\"}}");
        Map<String, Object> c = Brand.manifest("console", b);
        assertEquals("반짝 관리자", c.get("name"));
        assertEquals("/v1" + PNG, Json.at(((List<?>) c.get("icons")).get(0), "src"));
        assertEquals("/admin/icons/Icon-512.png", Json.at(((List<?>) c.get("icons")).get(1), "src"));
        assertEquals("깨끗하게", Brand.manifest("site", b).get("description"));
        assertNull(Brand.manifest("partner", b));
        assertEquals("가나다라마바사아자차카타", Brand.shortOf(j("{\"name\":\"가나다라마바사아자차카타파하\"}")));
    }

    private static Object configured() {
        return j("{\"name\":\"다해\",\"support_phone\":\" 02-123-4567 \",\"support_email\":\"help@example.com\",\"company\":{\"legal_name\":\"주식회사 <다해>\","
                + "\"ceo\":\"홍길동\",\"registration_no\":\"123-45-67890\",\"address\":\"서울 \\\"중구\\\" & 기타\"}}");
    }

    @Test
    void sellerFragmentsAreEscapedAndPendingNeverBracketed() {
        assertEquals("주식회사 &lt;다해&gt;", SellerRoutes.fragment(configured(), "legal_name"));
        assertEquals("서울 &quot;중구&quot; &amp; 기타", SellerRoutes.fragment(configured(), "address"));
        String footer = SellerRoutes.fragment(configured(), null);
        assertTrue(footer.contains("<span>사업자등록번호 123-45-67890</span>"), footer);
        assertTrue(footer.contains("<span>통신판매업 신고 준비 중</span>"), footer);
        assertTrue(footer.contains("bizCommPop.do?wrkr_no=1234567890"), footer);
        assertEquals("<span>사업자 정보는 준비 중이에요. 고객센터로 문의해 주세요.</span>", SellerRoutes.fragment(j("{}"), null));
        assertEquals("<a href=\"tel:021234567\">02-123-4567</a>", SellerRoutes.fragment(configured(), "support_phone"));
        assertEquals("<a href=\"mailto:help@example.com\">help@example.com</a>", SellerRoutes.fragment(configured(), "support_email"));
        assertEquals(SellerRoutes.PENDING, SellerRoutes.fragment(j("{}"), "ceo"));
        assertNull(SellerRoutes.fragment(configured(), "company.ceo"));
        assertTrue(SellerRoutes.fragment(j("{}"), "bizcheck").startsWith("<a href=\"https://www.ftc.go.kr/bizCommPop.do\" "));
    }

    @Test
    void brandFragmentsFallBackAndBecomePublicPaths() {
        Object b = j("{\"name\":\"반짝<b>\",\"name_en\":\"Shine & Co\",\"primary_color\":\"#112233\"}");
        assertEquals("반짝&lt;b&gt;", SellerRoutes.brandFragment(BASE, b, "name"));
        assertEquals("Shine &amp; Co", SellerRoutes.brandFragment(BASE, b, "name_en"));
        assertEquals(Brand.DEFAULT_COLOR, SellerRoutes.brandFragment(BASE, j("{\"primary_color\":\"red;}\"}"), "primary_color"));
        assertEquals("", SellerRoutes.brandFragment(BASE, j("{}"), "logo_img"));
        assertEquals("https://shop.example/assets/og-image.png", SellerRoutes.brandFragment(BASE + "/", j("{}"), "og_image"));
        assertEquals("help@shop.kr", SellerRoutes.brandFragment(BASE, j("{\"support_email\":\"help@shop.kr\"}"), "privacy_email"));
        Object files = j("{\"logo_url\":\"/files/a.png\",\"brand_assets\":{\"favicon_32\":\"/files/f.png\"}}");
        assertEquals("<img src=\"https://shop.example/v1/files/a.png\" alt=\"\">", SellerRoutes.brandFragment(BASE, files, "logo_img"));
        assertEquals("/v1/files/f.png", SellerRoutes.brandFragment(BASE, files, "favicon"));
        assertEquals("<meta name=\"google-site-verification\" content=\"g1\">\n<meta name=\"naver-site-verification\" content=\"n&amp;2\">",
                SellerRoutes.brandFragment(BASE, j("{\"google_site_verification\":\"g1\",\"naver_site_verification\":\"n&2\"}"), "verify_meta"));
        assertNull(SellerRoutes.brandFragment(BASE, b, "password"));
        assertEquals("&#123;&#123;env \"DATA_KEY\"&#125;&#125;", SellerRoutes.defuse("{{env \"DATA_KEY\"}}"));
    }

    @Test
    void buttonFillFollowsTheBrandColourUntilSetApart() {
        Function<String, String[]> fill = json -> new String[] {SellerRoutes.brandFragment(BASE, j(json), "fill_color"),
            SellerRoutes.brandFragment(BASE, j(json), "fill_label")};
        assertArrayEquals(new String[] {Brand.DEFAULT_COLOR, "#FFFFFF"}, fill.apply("{}"));
        // Only the 대표색 saved: buttons as today, the 대표색 with white text even on a light colour.
        assertArrayEquals(new String[] {"#00BCD4", "#FFFFFF"}, fill.apply("{\"primary_color\":\"#00BCD4\"}"));
        assertArrayEquals(new String[] {"#2F6BE3", "#FFFFFF"}, fill.apply("{\"primary_color\":\"#1F4FD1\",\"fill_color\":\"#2F6BE3\"}"));
        assertArrayEquals(new String[] {"#00BCD4", SellerRoutes.LABEL_INK}, fill.apply("{\"primary_color\":\"#1F4FD1\",\"fill_color\":\"#00BCD4\"}"));
        assertArrayEquals(new String[] {"#1F4FD1", "#FFFFFF"}, fill.apply("{\"primary_color\":\"#1F4FD1\",\"fill_color\":\"red;}\"}"));
        assertEquals(4.9, SellerRoutes.contrast("#2F6BE3", "#FFFFFF"), 0.1);
    }

    @Test
    void ldJsonCannotCloseItsElement() {
        String html = SellerRoutes.ldJson(BASE, j("{\"name\":\"</script><b>{{env \\\"X\\\"}}\",\"support_phone\":\"02-1\"}"));
        String inner = html.substring("<script type=\"application/ld+json\">".length(), html.length() - "</script>".length());
        assertFalse(inner.contains("</") || inner.contains("{{"), inner);
        Object v = SerdeJson.parse(inner);
        Object local = ((List<?>) Json.at(v, "@graph")).get(1);
        assertEquals("</script><b>{{env \"X\"}}", Json.at(local, "name"));
        assertEquals("https://shop.example/assets/icon-512.png", Json.at(local, "logo"));
        assertEquals("02-1", Json.at(local, "telephone"));
    }

    @Test
    void cancelRowsAndLegalTextFollowTheStoredValues() {
        CancelPolicy p = Serde.read("{\"tiers\":[{\"min_days\":3,\"percent\":0},{\"min_days\":1,\"percent\":30},{\"min_days\":0,\"percent\":null}],"
                + "\"min_fee\":10000,\"reschedule_min_days\":2}", CancelPolicy.class);
        assertEquals("<li>방문일 3일 전까지 취소: 전액 환불</li><li>방문일 1일 전까지 취소: 결제 금액의 30% 취소 수수료 (최소 10,000원)</li>"
                + "<li>방문 당일 취소: 앱에서 취소 불가, 상담팀 확인 후 처리</li>", SellerRoutes.cancelRows(p));
        assertEquals("", SellerRoutes.legalHtml(j("{\"ko\":\"약관\"}"), j("{\"text\":{\"ko\":\"  \"}}")));
        String html = SellerRoutes.legalHtml(j("{\"ko\":\"이용약관\"}"), j("{\"text\":{\"ko\":\"제1조 <목적>\\n줄바꿈\\n\\n제2조\"}}"));
        assertEquals("\n    <h1>이용약관</h1>\n    <p>제1조 &lt;목적&gt;<br>줄바꿈</p>\n    <p>제2조</p>\n", html);
    }

    @Test
    void seoTextHelpers() {
        assertEquals("45,000원", Seo.krw(45_000));
        assertEquals("1,234,567원", Seo.krw(1_234_567));
        assertEquals("900원", Seo.krw(900));
        assertEquals("방문 견적", Seo.priceText(null));
        assertEquals("30,000원부터", Seo.priceText(30_000L));
        assertEquals("4.2", Seo.fmt1(4.25), "Rust {:.1} rounds an exact tie to even");
        assertEquals("4.3", Seo.fmt1(4.35), "4.35 is just below the tie in binary");
        assertEquals("4.5", Seo.fmt1(4.45), "4.45 is just above the tie in binary");
        assertEquals("5.0", Seo.fmt1(5));
        assertEquals("User-agent: *\nAllow: /\nDisallow: /admin/\nDisallow: /app/\nDisallow: /v1/\n\nUser-agent: Yeti\nAllow: /\nDisallow: /admin/\n"
                + "Disallow: /app/\nDisallow: /v1/\n\nSitemap: https://shop.example/sitemap.xml\n", Seo.robotsTxt(BASE));
        java.util.TreeMap<String, String> entries = new java.util.TreeMap<>();
        entries.put("/", null);
        entries.put("/c/a&b/1", "2026-12-04");
        String sitemap = Seo.sitemapXml(BASE, entries);
        assertTrue(sitemap.contains("<url><loc>https://shop.example/c/a&amp;b/1</loc><lastmod>2026-12-04</lastmod></url>"), sitemap);
        assertTrue(sitemap.contains("<url><loc>https://shop.example/</loc></url>"), sitemap);
        String rss = Seo.rssXml(BASE, "다해", List.of(new Seo.Notice("id-1", "<공지>", "본문", Instant.parse("2026-01-05T09:00:00Z"))));
        assertTrue(rss.contains("<title>&lt;공지&gt;</title>"), rss);
        assertTrue(rss.contains("<pubDate>Mon, 5 Jan 2026 09:00:00 +0000</pubDate>"), rss);
        assertTrue(Seo.ogSvg("a<b", "#fff", "t", "p").contains(">a&lt;b</text>"));
        assertEquals("abc", Seo.localized(j("{\"en\":\" abc \"}")));
        assertEquals("", Seo.localized(j("3")));
    }

    @Test
    void appLinkDocumentsNameEveryAppAndTheCallback() {
        List<Object> doc = AppLinks.assetlinksDocument(List.of("AA:BB"), AppLinks.APP_IDS);
        assertEquals(2, doc.size());
        assertEquals("kr.co.dahae.customer", Json.at(doc.get(0), "target", "package_name"));
        assertEquals(List.of("AA:BB"), Json.at(doc.get(1), "target", "sha256_cert_fingerprints"));
        Map<String, Object> aasa = AppLinks.aasaDocument("ABCDE12345", List.of("kr.co.x"));
        assertEquals("{\"applinks\":{\"details\":[{\"appIDs\":[\"ABCDE12345.kr.co.x\"],\"components\":[{\"/\":\"/auth/naver/callback\",\"comment\":\"Naver login\"}]}]},"
                + "\"webcredentials\":{\"apps\":[\"ABCDE12345.kr.co.x\"]}}", SerdeJson.write(aasa));
    }

    @Test
    void consoleAppsJoinTheFilesOnlyForPasskeysAndOnlyWhenSwitchedOn() {
        assertEquals(AppLinks.assetlinksDocument(List.of("AA:BB"), AppLinks.APP_IDS), AppLinks.assetlinksDocument(List.of("AA:BB"), AppLinks.APP_IDS, List.of()));
        List<Object> doc = AppLinks.assetlinksDocument(List.of("AA:BB"), AppLinks.APP_IDS, List.of("CC:DD"));
        assertEquals(4, doc.size());
        assertEquals(List.of("delegate_permission/common.handle_all_urls"), Json.at(doc.get(0), "relation"));
        assertEquals(List.of("AA:BB"), Json.at(doc.get(0), "target", "sha256_cert_fingerprints"));
        assertEquals("kr.co.uzipsa.console", Json.at(doc.get(2), "target", "package_name"));
        assertEquals("kr.co.uzipsa.admin", Json.at(doc.get(3), "target", "package_name"));
        assertEquals(List.of("delegate_permission/common.get_login_creds"), Json.at(doc.get(3), "relation"));
        // Only the console app keys sign for the console apps, never the customer and partner certificates.
        assertEquals(List.of("CC:DD"), Json.at(doc.get(3), "target", "sha256_cert_fingerprints"));
        assertEquals(2, AppLinks.assetlinksDocument(List.of(), AppLinks.APP_IDS, List.of("CC:DD")).size(), "console keys without app links");
        assertEquals(AppLinks.aasaDocument("ABCDE12345", List.of("kr.co.x")), AppLinks.aasaDocument("ABCDE12345", List.of("kr.co.x"), false));
        Map<String, Object> aasa = AppLinks.aasaDocument("ABCDE12345", List.of("kr.co.x"), true);
        assertEquals("{\"applinks\":{\"details\":[{\"appIDs\":[\"ABCDE12345.kr.co.x\"],\"components\":[{\"/\":\"/auth/naver/callback\",\"comment\":\"Naver login\"}]}]},"
                + "\"webcredentials\":{\"apps\":[\"ABCDE12345.kr.co.x\",\"ABCDE12345.kr.co.uzipsa.console\"]}}", SerdeJson.write(aasa));
        // A console id the owner already listed is not named twice.
        assertEquals(List.of("ABCDE12345.kr.co.uzipsa.console"),
                Json.at(AppLinks.aasaDocument("ABCDE12345", List.of("kr.co.uzipsa.console"), true), "webcredentials", "apps"));
        // Autofill (M10.5): the team app joins webcredentials, the Naver callback stays the store apps' own.
        Map<String, Object> autofill = AppLinks.aasaDocument("ABCDE12345", List.of("kr.co.x"), true, true);
        assertEquals(List.of("ABCDE12345.kr.co.x", "ABCDE12345.kr.co.uzipsa.console", "ABCDE12345.kr.co.uzipsa.team"), Json.at(autofill, "webcredentials", "apps"));
        assertEquals(List.of("ABCDE12345.kr.co.x"), Json.at(((List<?>) Json.at(autofill, "applinks", "details")).get(0), "appIDs"));
        assertEquals(aasa, AppLinks.aasaDocument("ABCDE12345", List.of("kr.co.x"), true, false));
    }

    @Test
    void tlsAskAllowsAliasesTheirWwwFormAndAFreshPendingMove() {
        assertTrue(Domains.validDomain("shop.example.com"));
        assertTrue(Domains.validDomain("xn--3e0b707e.xn--3e0b707e"));
        for (String bad : List.of("example", "Shop.com", "-a.com", "a.local", "a.c0m", "a..com", "")) assertFalse(Domains.validDomain(bad), bad);
        List<String> aliases = List.of("old.example.com");
        assertTrue(Domains.askAllows(aliases, "old.example.com"));
        assertTrue(Domains.askAllows(aliases, "WWW.Old.Example.com."));
        assertFalse(Domains.askAllows(aliases, "new.example.com"));
        assertTrue(Domains.pendingAllows(" next.example.com\n", Duration.ofMinutes(1), "www.next.example.com"));
        assertFalse(Domains.pendingAllows("next.example.com", Duration.ofMinutes(16), "next.example.com"));
        assertEquals(aliases, Domains.aliasesOf(j("{\"current\":\"a.com\",\"aliases\":[{\"host\":\"old.example.com\",\"since\":\"2026-01-01T00:00:00Z\"}]}")));
        assertEquals(List.of(), Domains.aliasesOf(j("{\"aliases\":[{\"host\":\"old.example.com\"}]}")), "an unreadable row counts as empty");
        assertEquals(List.of(), Domains.aliasesOf(null));
    }

    private static Object row(String current, String... aliases) {
        StringBuilder a = new StringBuilder();
        for (String h : aliases) a.append(a.isEmpty() ? "" : ",").append("{\"host\":\"").append(h).append("\",\"since\":\"2026-01-01T00:00:00Z\"}");
        return j("{" + (current == null ? "" : "\"current\":\"" + current + "\",") + "\"aliases\":[" + a + "]}");
    }

    @Test
    void formerDomainsAreTheAliasesAfterTheMoveToTheBaseHost() {
        assertEquals("shop.co.kr", Domains.baseHost("https://Shop.co.kr"));
        assertEquals("shop.co.kr", Domains.baseHost("https://shop.co.kr:8443/x"));
        assertNull(Domains.baseHost("http://127.0.0.1:8080"));
        assertNull(Domains.baseHost("http://localhost:8080"));
        assertNull(Domains.baseHost("not a url"));
        assertEquals(List.of(), Domains.formerHosts(null, "a.co.kr", null), "first record");
        assertEquals(List.of("old.co.kr"), Domains.formerHosts(row("a.co.kr", "old.co.kr"), "a.co.kr", null), "same host changes nothing");
        assertEquals(List.of("a.co.kr"), Domains.formerHosts(row("a.co.kr"), "b.co.kr", null), "a move keeps the old one");
        assertEquals(List.of("a.co.kr"), Domains.formerHosts(row("a.co.kr", "a.co.kr"), "b.co.kr", null), "once");
        assertEquals(List.of("b.co.kr"), Domains.formerHosts(row("b.co.kr", "a.co.kr"), "a.co.kr", null), "moving back drops it as an alias");
        assertEquals(List.of(), Domains.formerHosts(row("b.co.kr", "a.co.kr"), "a.co.kr", "b.co.kr"), "the failed host never becomes one");
        assertEquals(List.of("a.co.kr", "b.co.kr"), Domains.formerHosts(row("b.co.kr", "a.co.kr"), "c.co.kr", "x.co.kr"));
        assertEquals(List.of("old.co.kr"), Domains.formerHosts(row(null, "old.co.kr", "a.co.kr"), "a.co.kr", null), "no current: the host stops being an alias");
        assertEquals(List.of(), Domains.formerHosts(j("{\"current\":1}"), "a.co.kr", null), "an unreadable row counts as empty");
    }

    @Test
    void paymentFlowsAndGatewaysAnAppOpens() {
        assertEquals("billing", PaymentRoutes.flow("card", true));
        assertEquals("checkout", PaymentRoutes.flow("card", false));
        assertEquals("checkout", PaymentRoutes.flow("kakaopay", true));
        assertFalse(PaymentRoutes.opens(java.util.Optional.empty(), "portone"), "Toss only: apps from before Toss are offered nothing");
        assertFalse(PaymentRoutes.opens(java.util.Optional.empty(), "tosspayments"));
        assertTrue(PaymentRoutes.opens(java.util.Optional.of("portone, tosspayments"), "tosspayments"));
        assertEquals(4.3, GrowthRoutes.roundRating(4.25));
        assertEquals(4.0, GrowthRoutes.roundRating(4.04));
    }

    @Test
    void servedSpecCarriesTheBusinessName() {
        Object v = SerdeJson.parse(OpenApi.titled("반짝"));
        assertEquals("반짝 API", Json.at(v, "info", "title"));
        assertTrue(Json.at(v, "paths") instanceof Map<?, ?> m && !m.isEmpty());
    }
}
