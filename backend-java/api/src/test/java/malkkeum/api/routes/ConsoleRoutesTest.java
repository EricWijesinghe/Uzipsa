package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.routes.Domains.Alias;
import malkkeum.api.routes.Domains.Model;
import malkkeum.api.routes.Domains.Retired;
import org.junit.jupiter.api.Test;

/** Ports of the domains.rs, app_links.rs, client_errors.rs and analytics.rs unit tests (the console halves). */
class ConsoleRoutesTest {
    private static Instant t(long s) { return Instant.ofEpochSecond(s); }

    @Test
    void firstRecordSetsCurrentAndAMoveKeepsTheOldOneOnce() {
        Model d = Domains.withCurrent(Model.empty(), "a.co.kr", t(1));
        assertEquals("a.co.kr", d.current());
        assertTrue(d.aliases().isEmpty());
        assertEquals(d, Domains.withCurrent(d, "a.co.kr", t(2)), "same host changes nothing");
        TreeMap<String, Boolean> ticked = new TreeMap<>(Map.of("pg_site_url", true));
        Model moved = Domains.withCurrent(new Model(d.current(), d.aliases(), d.retired(), ticked), "b.co.kr", t(3));
        assertEquals("b.co.kr", moved.current());
        assertEquals(List.of(new Alias("a.co.kr", t(3))), moved.aliases());
        assertTrue(moved.checklist().isEmpty(), "a new move starts a new checklist");
        assertEquals(1, Domains.withCurrent(moved, "b.co.kr", t(4)).aliases().size());
        assertEquals(List.of("b.co.kr"), Domains.withCurrent(moved, "a.co.kr", t(5)).aliases().stream().map(Alias::host).toList(), "moving back drops it");
    }

    @Test
    void aMoveBackNeverListsTheFailedHost() {
        Model d = Domains.withCurrent(Domains.withCurrent(Model.empty(), "a.co.kr", t(1)), "b.co.kr", t(2));
        Model back = Domains.afterRollback(d, "a.co.kr", "b.co.kr", t(3));
        assertEquals("a.co.kr", back.current());
        assertTrue(back.aliases().isEmpty());
        assertEquals(back, Domains.afterRollback(back, "a.co.kr", "b.co.kr", t(4)), "a restart after the move back changes nothing");
        assertEquals(Domains.withCurrent(d, "c.co.kr", t(5)), Domains.afterRollback(d, "c.co.kr", "x.co.kr", t(5)));
    }

    @Test
    void retireMovesAnAliasAndRefusesAnythingElse() {
        Model d = Domains.withCurrent(Domains.withCurrent(Model.empty(), "a.co.kr", t(1)), "b.co.kr", t(2));
        assertNull(Domains.withoutAlias(d, "b.co.kr", t(3)), "current is not an alias");
        assertNull(Domains.withoutAlias(d, "c.co.kr", t(3)));
        Model r = Domains.withoutAlias(d, "a.co.kr", t(3));
        assertTrue(r.aliases().isEmpty());
        assertEquals(List.of(new Retired("a.co.kr", t(3))), r.retired());
    }

    @Test
    void domainsDocumentShowsTheHostSplit() {
        Map<String, String> env = Map.of("WORK_HOST", "work.shop.co.kr", "EDGE_SPLIT", "console");
        assertEquals(Map.of("work_host", "work.shop.co.kr", "split", "console"), Domains.edgeJson(malkkeum.api.security.Edge.from(env::get)));
        Map<String, Object> off = Domains.edgeJson(malkkeum.api.security.Edge.from(k -> null));
        assertNull(off.get("work_host"));
        assertEquals("off", off.get("split"));
    }

    @Test
    void checklistValuesFollowTheNewDomainAndListOldHostsForAppLinks() {
        Map<String, String> items = Domains.checklistItems("new.co.kr", List.of(new Alias("old.co.kr", t(1)))).stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        assertEquals("https://new.co.kr/v1/webhooks/tosspayments", items.get("toss_payments_webhook"));
        assertEquals("https://new.co.kr/v1/webhooks/toss", items.get("toss_payouts_webhook"));
        assertEquals("https://new.co.kr/auth/naver/callback", items.get("naver_callback"));
        assertEquals("API_BASE=https://new.co.kr\nAPP_LINK_DOMAIN=new.co.kr,old.co.kr", items.get("github_store_vars"));
        assertEquals("old.co.kr, www.new.co.kr", items.get("dns_keep_old"));
        assertEquals("https://new.co.kr/v1/auth/apple/notifications", items.get("apple_notifications"));
        assertTrue(items.get("app_store_urls").startsWith("https://new.co.kr/\n"));
        assertEquals("work.new.co.kr", items.get("work_host_dns"));
        assertEquals(18, items.size());
    }

    @Test
    void appLinkHostsStayWithinTheThreeAStoreBuildTakes() {
        List<Alias> aliases = List.of(new Alias("a.kr", t(1)), new Alias("b.kr", t(1)), new Alias("c.kr", t(1)));
        String vars = Domains.checklistItems("new.kr", aliases).stream().filter(e -> e.getKey().equals("github_store_vars")).findFirst().orElseThrow().getValue();
        assertEquals("API_BASE=https://new.kr\nAPP_LINK_DOMAIN=new.kr,c.kr,b.kr", vars);
    }

    @Test
    void theRowRoundTripsInSerdeForm() {
        Model m = Domains.parse(SerdeJson.parse("{\"current\":\"a.kr\",\"aliases\":[{\"host\":\"b.kr\",\"since\":\"2026-01-01T00:00:00Z\"}],\"checklist\":{\"pg_site_url\":true}}"));
        assertEquals("{\"aliases\":[{\"host\":\"b.kr\",\"since\":\"2026-01-01T00:00:00Z\"}],\"checklist\":{\"pg_site_url\":true},\"current\":\"a.kr\",\"retired\":[]}",
                SerdeJson.write(m.toJson()));
        assertEquals(Model.empty(), Domains.parse(SerdeJson.parse("{\"current\":5}")), "unreadable row is empty");
    }

    // ------------------------------------------------------------------ app links

    private static String fingerprint(String b) { return String.join(":", java.util.Collections.nCopies(32, b)); }

    private static AppLinks.LinksInput links(List<String> certs, String team, List<String> android, List<String> ios) {
        return new AppLinks.LinksInput(certs, team, android, ios);
    }

    private static String refused(AppLinks.LinksInput in) {
        try {
            AppLinks.clean(in);
            return "ok";
        } catch (AppLinks.Refused e) {
            return e.getMessage();
        }
    }

    @Test
    void cleanUppercasesTrimsAndDedupesFingerprints() throws Exception {
        String lower = fingerprint("ab");
        assertEquals(List.of(fingerprint("AB")), AppLinks.clean(links(List.of(" " + lower + " ", lower.toUpperCase()), null, null, null)).androidCertSha256());
    }

    @Test
    void cleanRefusesMalformedValues() throws Exception {
        assertEquals("app_link_fingerprint", refused(links(List.of("AA:BB"), null, null, null)));
        assertEquals("app_link_fingerprint", refused(links(List.of(fingerprint("zz")), null, null, null)));
        assertTrue(AppLinks.clean(links(List.of(), "  ", null, null)).appleTeamId().isEmpty(), "blank team id is unset");
        assertEquals("app_link_team_id", refused(links(List.of(), "SHORT", null, null)));
        assertEquals("app_link_team_id", refused(links(List.of(), "ABCDE-1234", null, null)));
        List<String> many = IntStream.rangeClosed(0, 8).mapToObj(i -> fingerprint(String.format("%02X", i))).toList();
        assertEquals("app_link_too_many_certs", refused(links(many, null, null, null)));
        List<List<List<String>>> bad = List.of(List.of(List.of("noDots"), List.of()), List.of(List.of("com.1shop"), List.of()),
                List.of(List.of("com.my-app"), List.of()), List.of(List.of(), List.of("com.a b")), List.of(List.of(), List.of("com.my_app")));
        for (List<List<String>> c : bad) assertEquals("app_link_app_id", refused(links(List.of(), null, c.get(0), c.get(1))));
        assertEquals("app_link_too_many_ids", refused(links(List.of(), null, IntStream.rangeClosed(0, 4).mapToObj(i -> "com.shop.a" + i).toList(), null)));
    }

    @Test
    void customIdsReplaceTheBuiltInOnesAndPreviewShowsBothFiles() throws Exception {
        AppLinks.Links l = AppLinks.clean(links(List.of(), "ABCDE12345", List.of(" com.shop.app ", "com.shop.app", "com.shop.partner"), List.of("com.shop.my-app")));
        assertEquals(List.of("com.shop.app", "com.shop.partner"), l.androidPackages());
        Map<String, Object> p = AppLinks.preview(l, "unsaved");
        assertNull(p.get("assetlinks"));
        assertEquals("{\"applinks\":{\"details\":[{\"appIDs\":[\"ABCDE12345.com.shop.my-app\"],\"components\":[{\"/\":\"/auth/naver/callback\",\"comment\":\"Naver login\"}]}]},"
                + "\"webcredentials\":{\"apps\":[\"ABCDE12345.com.shop.my-app\"]}}", SerdeJson.write(p.get("aasa")));
        Map<String, Object> empty = AppLinks.preview(AppLinks.clean(links(null, null, null, null)), "unsaved");
        assertNull(empty.get("assetlinks"));
        assertNull(empty.get("aasa"));
        assertEquals("unsaved", empty.get("source"));
    }

    // ------------------------------------------------------------------ client errors

    private static ClientErrors.Report report(String app, String message) { return new ClientErrors.Report(app, "1.0.0", message, ""); }

    @Test
    void reportsAreValidatedAndCapped() {
        assertEquals("invalid_app", assertThrows(ApiError.class, () -> ClientErrors.clean(report("customer", "boom"))).code());
        for (String app : List.of("web", "windows", "console", "android", "ios", "partner_android", "partner_ios")) ClientErrors.clean(report(app, "boom"));
        assertThrows(ApiError.class, () -> ClientErrors.clean(report("web", "   ")));
        String[] row = ClientErrors.clean(new ClientErrors.Report("web", "1", "x".repeat(1050), "s".repeat(4009)));
        assertEquals(1000, row[2].length());
        assertEquals(4000, row[3].length());
    }

    @Test
    void scrubMasksContactDataAndKeepsTheRest() {
        String[][] cases = {{"01012345678", "[redacted]"}, {"연락처 010 1234 5678", "연락처 [redacted]"}, {"(010) 1234-5678", "([redacted]"},
            {"+82 10 1234 5678", "+[redacted]"}, {"０１０-１２３４-５６７８", "[redacted]"}, {"step 2 of 3", "step 2 of 3"}, {"at foo.js:1234:56", "at foo.js:1234:56"},
            {"2026-11-17T09:34:51.123Z", "2026-11-17T09:34:51.123Z"}, {"BK2611-00012", "BK2611-00012"}, {"XK2611-00012", "XK[redacted]"},
            {"tel:a01012345678", "tel:a[redacted]"}, {"call a@b.co now", "call [redacted] now"}, {"mail kim＠mail．com please", "mail [redacted] please"},
            {"@user", "@user"}, {"x@localhost", "x@localhost"}, {"x\na@b.co\nnext", "x\n[redacted]\nnext"},
            {"#00 abs 0000007a1c3d4e5f virt 00000000001b2c3d", "#00 abs 0000007a1c3d4e5f virt 00000000001b2c3d"}};
        for (String[] c : cases) assertEquals(c[1], ClientErrors.scrub(c[0]), c[0]);
    }

    @Test
    void globalBudgetIsEnforcedPerWindow() {
        long now = System.nanoTime();
        for (int i = 0; i < 60; i++) ClientErrors.admit(now);
        org.junit.jupiter.api.Assertions.assertFalse(ClientErrors.admit(now));
        assertTrue(ClientErrors.admit(now + 61_000_000_000L));
    }

    // ------------------------------------------------------------------ analytics

    private static Analytics.Batch batch(Analytics.Event... events) { return new Analytics.Batch(UUID.randomUUID(), List.of(events)); }

    @Test
    void analyticsAcceptsOnlyAllowlistedEvents() {
        Analytics.validate(batch(new Analytics.Event("app_open", null, "android"), new Analytics.Event("quote_view", "quote_detail", null)));
        Analytics.validate(batch(new Analytics.Event("app_open", null, "windows"), new Analytics.Event("app_open", null, "macos")));
        assertEquals("event_name", assertThrows(ApiError.class, () -> Analytics.validate(batch(new Analytics.Event("email_typed", null, null)))).code());
        assertEquals("screen", assertThrows(ApiError.class, () -> Analytics.validate(batch(new Analytics.Event("app_open", "Hi John 010-1234", null)))).code());
        assertEquals("platform", assertThrows(ApiError.class, () -> Analytics.validate(batch(new Analytics.Event("app_open", null, "windows-phone")))).code());
        assertEquals("batch_size", assertThrows(ApiError.class, () -> Analytics.validate(batch())).code());
        Analytics.Event[] many = IntStream.range(0, 51).mapToObj(i -> new Analytics.Event("app_open", null, null)).toArray(Analytics.Event[]::new);
        assertEquals("batch_size", assertThrows(ApiError.class, () -> Analytics.validate(batch(many))).code());
    }
}
