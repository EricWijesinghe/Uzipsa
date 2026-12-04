package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Differential check: the same request to the server under test and to CONTRACT_REFERENCE_URL must give the same
 * status, the same contract headers and the same body bytes (x-request-id excluded). Both servers need the same
 * DATA_KEY and PUBLIC_BASE_URL and freshly migrated databases for /v1/config to match.
 */
class ParityTest {
    /** Headers that are part of the contract (connection with its one recorded difference). Date and server noise are not. */
    private static final List<String> HEADERS = List.of("content-type", "content-length", "cache-control", "vary", "allow", "connection",
            "x-brand-version", "access-control-allow-origin", "access-control-allow-methods", "access-control-allow-headers",
            "access-control-expose-headers", "x-next-cursor");
    /** routes/config.rs CACHE_TTL (30 s) and a second of slack. */
    private static final long CONFIG_CACHE_MILLIS = 31_000;

    record Case(String method, String path, String body, String[] headers) {
        @Override public String toString() { return method + " " + path; }
    }

    static Stream<Case> cases() {
        String[] none = {};
        String[] json = {"content-type", "application/json"};
        String[] preflight = {"origin", "https://evil.example", "access-control-request-method", "GET"};
        return Stream.of(
                new Case("GET", "/health", null, none),
                new Case("HEAD", "/health", null, none),
                new Case("GET", "/ready", null, none),
                new Case("GET", "/v1/config", null, none),
                new Case("GET", "/v1/definitely-not-a-route", null, none),
                new Case("GET", "/health/", null, none),
                new Case("POST", "/health", "{}", json),
                new Case("DELETE", "/v1/config", null, none),
                new Case("PUT", "/ready", "{}", json),
                new Case("OPTIONS", "/v1/config", null, preflight),
                new Case("OPTIONS", "/no/such/path", null, preflight),
                new Case("GET", "/nope", null, none),
                new Case("HEAD", "/nope", null, none),
                new Case("GET", "/v1", null, none),
                new Case("GET", "/no/such/path", null, none),
                new Case("GET", "/health?x=1", null, none),
                new Case("TRACE", "/health", null, none),
                new Case("GET", "/v1%2Fconfig", null, none),
                new Case("GET", "/health;jsessionid=1", null, none),
                new Case("GET", "/v1/config;x=1", null, none),
                // matchit matches literal segments raw: a percent-encoded alias is not the route.
                new Case("GET", "/v1/%63onfig", null, none),
                new Case("POST", "/v1/%63onfig", "{}", json),
                new Case("TRACE", "/v1/%63onfig", null, none),
                new Case("OPTIONS", "/v1/%63onfig", null, preflight),
                new Case("GET", "/%68ealth", null, none),
                new Case("POST", "/%68ealth", "{}", json),
                new Case("GET", "/v1/%63hat/threads", null, none),
                new Case("POST", "/v1/booking%73", "{}", json),
                new Case("GET", "/health", null, new String[] {"x-large", "a".repeat(20 * 1024)}));
    }

    /** Phase 3: the read-only public surface, against one seeded database. */
    static Stream<Case> publicSurface() {
        String[] none = {};
        String[] json = {"content-type", "application/json"};
        String day = java.time.LocalDate.now(java.time.ZoneOffset.ofHours(9)).plusDays(3).toString();
        String answers = "\"cleaning_type\":\"standard\",\"luggage\":\"empty\",\"building\":\"apartment\",\"layout\":\"two_rooms\","
                + "\"duplex\":false,\"bathrooms\":2,\"balconies\":1,\"elevator\":false,\"floor_3_or_higher\":true";
        List<Case> cases = new java.util.ArrayList<>();
        for (String path : List.of("/v1/setup", "/v1/brand", "/v1/brand/manifest/site", "/v1/brand/manifest/customer", "/v1/brand/manifest/console",
                "/v1/brand/manifest/partner", "/v1/services", "/v1/slots?date=" + day, "/v1/slots?date=" + day + "&quote=true", "/v1/slots",
                "/v1/slots?date=x", "/v1/slots?date=2026-1-5", "/v1/slots?date=" + day + "&quote=1", "/v1/slots?date=" + day + "&date=" + day,
                "/v1/content?kind=notice", "/v1/content?kind=banner", "/v1/content?kind=faq", "/v1/content?kind=legal", "/v1/content",
                "/v1/feed", "/v1/feed?district=11680&draft=move_in", "/v1/feed?district=bad!&draft=%20studio%20",
                "/v1/public/proof", "/v1/public/offers", "/v1/public/reviews", "/v1/public/reviews?limit=2", "/v1/public/reviews?limit=0",
                "/v1/public/reviews?limit=x", "/v1/public/reviews?cursor=bad", "/v1/public/seller-info", "/v1/policy/cancellation",
                "/v1/policy/subscription", "/v1/features", "/v1/service-groups", "/v1/payments/methods", "/v1/payments/methods?gateways=tosspayments",
                "/v1/payments/methods?gateways=portone,%20tosspayments", "/v1/receipt-options", "/c/move_in/11680", "/c/move_in/11680/og.svg", "/c/move_in", "/c/nope", "/c/move_in/seoul", "/c/move_in/seoul/og.svg",
                "/c/nope/11680", "/c/move_in/99999", "/c/aircon/11110", "/sitemap.xml", "/robots.txt", "/notices.xml", "/googlegTok_1.html",
                "/navernTok-2.html", "/googlex.html", "/x.txt", "/.well-known/assetlinks.json", "/.well-known/apple-app-site-association",
                "/internal/tls-ask?domain=old.example.com", "/internal/tls-ask?domain=WWW.old.example.com.", "/internal/tls-ask?domain=shop.example.com",
                "/internal/tls-ask?domain=www.next.example.com", "/internal/tls-ask", "/v1/openapi.json")) {
            cases.add(new Case("GET", path, null, none));
        }
        for (String f : List.of("legal_name", "ceo", "registration_no", "mail_order_no", "address", "privacy_officer", "hosting_provider", "support_phone",
                "support_email", "bizcheck", "name", "name_en", "short_name", "base_url", "primary_color", "fill_color", "fill_label", "logo_img", "favicon", "apple_icon", "og_image",
                "ld_json", "cancel_policy", "upload_orphan_days", "uses_portone", "uses_toss", "uses_solapi", "uses_fcm", "uses_backup", "uses_juso",
                "legal_terms", "legal_privacy", "legal_location", "tagline", "tagline_en", "privacy_email", "verify_meta", "seo_links", "password", "payment_terms")) {
            cases.add(new Case("GET", "/v1/public/seller-info?field=" + f, null, none));
        }
        cases.add(new Case("HEAD", "/v1/brand", null, none));
        String admin = System.getenv("CONTRACT_ADMIN_TOKEN");
        if (admin != null && !admin.isBlank()) cases.add(new Case("GET", "/v1/openapi.json", null, new String[] {"authorization", "Bearer " + admin}));
        cases.add(new Case("GET", "/v1/openapi.json", null, new String[] {"authorization", "Bearer nope"}));
        String est = "/v1/quote/estimate";
        for (String body : List.of("{" + answers + ",\"service_code\":\"move_in\"}", "{" + answers + "}",
                "{" + answers + ",\"service_code\":\"whole_home\",\"visit_date\":\"" + day + "\",\"start_hour\":13}",
                "{" + answers + ",\"service_code\":\"move_in\",\"ac_addons\":[{\"unit\":\"wall\",\"count\":2}]}",
                "{" + answers + ",\"service_code\":\"move_in\",\"ac_addons\":[{\"unit\":\"nope\",\"count\":1}]}",
                "{" + answers + ",\"service_code\":\"move_in\",\"start_hour\":300}", "{" + answers + ",\"service_code\":\"move_in\",\"visit_date\":\"x\"}",
                "{" + answers + ",\"service_code\":\"move_in\",\"visit_date\":\"" + day + "\",\"start_hour\":30}",
                "{" + answers.replace("2,", "\"2\",") + ",\"service_code\":\"move_in\"}", "{" + answers + ",\"bathrooms\":99,\"service_code\":\"x\"}",
                "{", "", "[]", "{" + answers + ",\"service_code\":\"move_in\"} x")) {
            cases.add(new Case("POST", est, body, json));
        }
        // serde_json's body rules: repeated keys, text after the value, its limits, -0 and null for a default Vec.
        String moveIn = "{" + answers + ",\"service_code\":\"move_in\"";
        String deep127 = "[".repeat(126) + "]".repeat(126);
        for (String more : List.of(",\"zz\":1,\"zz\":2", ",\"zz\":{\"a\":1,\"a\":2}", ",\"bathrooms\":2", ",\"service_code\":\"move_in\"",
                ",\"ac_addons\":[{\"unit\":\"wall\",\"unit\":\"wall\",\"count\":1}]", ",\"ac_addons\":[{\"unit\":\"wall\",\"count\":1,\"x\":1,\"x\":2}]",
                ",\"zz\":" + deep127, ",\"zz\":[" + deep127 + "]", ",\"zz\":1e400", ",\"zz\":-1e400", ",\"zz\":1" + "0".repeat(400), ",\"zz\":1e-400",
                ",\"zz\":\"\\ud800\"", ",\"zz\":\"\\udc00\\ud800\"", ",\"zz\":\"\\ud83d\\ude00\"", ",\"\\ud800\":1", ",\"zz\":\"\u0001\"",
                ",\"bathrooms\":-0", ",\"start_hour\":-0", ",\"start_hour\":-0.0", ",\"ac_addons\":null", ",\"home_type\":null", ",\"visit_date\":null")) {
            cases.add(new Case("POST", est, moveIn + more + "}", json));
        }
        cases.add(new Case("POST", est, "{" + answers + ",\"service_code\":\"\\ud800\"}", json));
        for (String tail : List.of(" {}", " 1", " []", "}", "{}", " \r\n\t", " \"x\"")) cases.add(new Case("POST", est, moveIn + "}" + tail, json));
        for (String body : List.of("{\"bathrooms\":1} {}", "[", "1", "\"\\ud800\"", "1e400", "\uFEFF" + moveIn + "}", "  ")) {
            cases.add(new Case("POST", est, body, json));
        }
        // A former domain: links are signed under it and it is an allowed origin.
        String[] oldHost = {"host", "old.example.com"};
        cases.add(new Case("GET", "/v1/brand", null, oldHost));
        cases.add(new Case("HEAD", "/v1/brand", null, oldHost));
        cases.add(new Case("GET", "/v1/content?kind=notice", null, oldHost));
        cases.add(new Case("GET", "/v1/brand", null, new String[] {"host", "evil.example"}));
        cases.add(new Case("GET", "/v1/brand", null, new String[] {"origin", "https://old.example.com"}));
        cases.add(new Case("OPTIONS", "/v1/brand", null, new String[] {"origin", "https://old.example.com", "access-control-request-method", "GET"}));
        cases.add(new Case("POST", est, "{" + answers + ",\"service_code\":\"move_in\"}", none));
        cases.add(new Case("POST", est, "{" + answers + ",\"service_code\":\"move_in\"}", new String[] {"content-type", "text/plain"}));
        return cases.stream();
    }

    @ParameterizedTest
    @MethodSource("publicSurface")
    void publicSurfaceMatches(Case c) { sameAnswerFromBothServers(c); }

    /** The keyset cursor one server hands out pages the other the same way. */
    @org.junit.jupiter.api.Test
    void reviewCursorsPageAlike() {
        Target ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
        assumeTrue(Common.enabled(), "CONTRACT_DATABASE_URL not set");
        // Other suites empty the reviews table, so two reviews of this test's own make sure there is a second page.
        UUID user = UUID.randomUUID();
        Common.exec("INSERT INTO users (id, phone, name) VALUES ($1, $2, '리뷰어')", user, String.format("0108%07d", Math.floorMod(user.hashCode(), 10_000_000)));
        try {
            for (int i = 0; i < 2; i++) {
                UUID booking = UUID.randomUUID();
                PartnerWorld.booking(booking, "R-" + booking, user, "studio", PartnerWorld.today().minusDays(1), 9, 3, null, null,
                        50_000L, 50_000L, 50_000, null, null, null);
                Common.exec("INSERT INTO reviews (booking_id, user_id, rating, body) VALUES ($1, $2, 5, '깨끗해요')", booking, user);
            }
            String cursor = ref.get("/v1/public/reviews?limit=1").header("x-next-cursor");
            assertNotNull(cursor, "two reviews give a second page");
            sameAnswerFromBothServers(new Case("GET", "/v1/public/reviews?limit=1", null, new String[] {}));
            sameAnswerFromBothServers(new Case("GET", "/v1/public/reviews?limit=1&cursor=" + cursor, null, new String[] {}));
        } finally {
            Common.exec("DELETE FROM reviews WHERE user_id = $1", user);
            Common.exec("DELETE FROM bookings WHERE user_id = $1", user);
            Common.exec("DELETE FROM users WHERE id = $1", user);
        }
    }

    @ParameterizedTest
    @MethodSource("cases")
    void sameAnswerFromBothServers(Case c) {
        Target ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
        Target.Response a = Target.underTest().send(c.method(), c.path(), c.body(), c.headers());
        Target.Response b = ref.send(c.method(), c.path(), c.body(), c.headers());
        // Both servers keep GET /v1/config 30 s in process; a setting another suite wrote through one server (or in SQL)
        // leaves the other's copy stale until it expires, so a differing answer is asked again once both have expired.
        if (c.path().startsWith("/v1/config") && !normalised(a).equals(normalised(b))) {
            try {
                Thread.sleep(CONFIG_CACHE_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            a = Target.underTest().send(c.method(), c.path(), c.body(), c.headers());
            b = ref.send(c.method(), c.path(), c.body(), c.headers());
        }
        assertEquals(b.status(), a.status(), "status");
        Map<String, List<String>> ha = contractHeaders(a);
        Map<String, List<String>> hb = contractHeaders(b);
        if (Target.knownConnectionClose(a, b)) {
            ha.remove("connection");
            hb.remove("connection");
        }
        assertEquals(hb, ha, "headers");
        assertEquals(normalised(b), normalised(a), "body");
    }

    /** The body with this response's own request id replaced, so ApiError envelopes compare equal. */
    private static String normalised(Target.Response r) {
        String id = r.header("x-request-id");
        return id == null ? r.text() : r.text().replace(id, "<request-id>");
    }

    private static Map<String, List<String>> contractHeaders(Target.Response r) {
        Map<String, List<String>> out = new TreeMap<>();
        for (String h : HEADERS) {
            if (r.headers().containsKey(h)) out.put(h, r.headers().get(h));
        }
        return out;
    }
}
