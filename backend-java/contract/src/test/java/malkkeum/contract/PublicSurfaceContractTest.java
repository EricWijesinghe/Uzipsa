package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Phase 3 shapes any conforming server must answer, seeded or not (the wire contract the apps read). */
class PublicSurfaceContractTest {
    private final Target t = Target.underTest();

    private static void envelope(Target.Response r, int status, String code) {
        assertEquals(status, r.status(), r.text());
        assertEquals(code, ((Map<?, ?>) r.object().get("error")).get("code"), r.text());
    }

    @Test
    void brandCarriesItsVersionAndAssets() {
        Target.Response r = t.get("/v1/brand");
        assertEquals(200, r.status());
        assertEquals(16, ((String) r.object().get("version")).length());
        assertTrue(r.object().get("assets") instanceof Map<?, ?>);
        Target.Response m = t.get("/v1/brand/manifest/customer");
        assertEquals("application/manifest+json", m.header("content-type"));
        assertEquals("no-cache", m.header("cache-control"));
        assertEquals("/app/", m.object().get("id"));
        envelope(t.get("/v1/brand/manifest/partner"), 404, "not_found");
    }

    @Test
    void catalogueAndSlotsValidateTheirQuery() {
        assertTrue(t.get("/v1/services").json() instanceof List<?>);
        envelope(t.get("/v1/slots"), 400, "bad_request");
        envelope(t.get("/v1/slots?date=2026-02-30"), 400, "bad_request");
        Object slots = t.get("/v1/slots?date=2099-01-05&quote=true").json();
        assertEquals(2, ((List<?>) slots).size(), "quote services offer the two quote slots");
        envelope(t.get("/v1/content"), 400, "bad_request");
    }

    @Test
    void estimateFollowsTheJsonExtractorRules() {
        String est = "/v1/quote/estimate";
        envelope(t.send("POST", est, "{}"), 415, "unsupported_media_type");
        envelope(t.send("POST", est, "{", "content-type", "application/json"), 400, "bad_request");
        envelope(t.send("POST", est, "{}", "content-type", "application/json"), 422, "invalid_body");
        String answers = "{\"cleaning_type\":\"standard\",\"luggage\":\"empty\",\"building\":\"apartment\",\"layout\":\"studio\",\"duplex\":false,"
                + "\"bathrooms\":1,\"balconies\":0,\"elevator\":true,\"floor_3_or_higher\":false";
        envelope(t.send("POST", est, answers + "}", "content-type", "application/json"), 400, "service_code_required");
        Target.Response ok = t.send("POST", est, answers + ",\"service_code\":\"move_in\"}", "content-type", "application/json");
        assertEquals(200, ok.status(), ok.text());
        assertNotNull(ok.object().get("total"));
    }

    @Test
    void publicPagesAnswerWithTheirTypes() {
        assertEquals("text/plain; charset=utf-8", t.get("/robots.txt").header("content-type"));
        assertEquals("application/xml; charset=utf-8", t.get("/sitemap.xml").header("content-type"));
        assertEquals("public, max-age=600", t.get("/sitemap.xml").header("cache-control"));
        Target.Response seller = t.get("/v1/public/seller-info");
        assertEquals("text/html; charset=utf-8", seller.header("content-type"));
        assertEquals("public, max-age=300", seller.header("cache-control"));
        envelope(t.get("/v1/public/seller-info?field=password"), 404, "not_found");
        assertEquals("public, max-age=60", t.get("/v1/service-groups").header("cache-control"));
        assertEquals("public, max-age=300", t.get("/v1/public/offers").header("cache-control"));
        envelope(t.get("/v1/public/reviews?limit=0"), 400, "invalid_limit");
        envelope(t.get("/v1/public/reviews?cursor=%21"), 400, "invalid_cursor");
        envelope(t.get("/internal/tls-ask?domain=unknown.example.org"), 404, "not_found");
        envelope(t.get("/v1/openapi.json"), 401, "unauthorized");
    }
}
