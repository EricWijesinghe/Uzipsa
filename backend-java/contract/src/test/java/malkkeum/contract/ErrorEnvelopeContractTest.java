package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

/** Framework failures use {"error":{"code"}} (contract.rs::error_envelope); CORS as tower-http applies it. */
class ErrorEnvelopeContractTest {
    private static final long BODY_LIMIT = 12L * 1024 * 1024;
    private static final int LARGE_HEADER_BYTES = 20 * 1024;

    private final Target t = Target.underTest();

    private void assertEnvelope(Target.Response r, int status, String code) {
        assertEquals(status, r.status(), r.text());
        assertEquals("application/json", r.header("content-type"));
        assertEquals("{\"error\":{\"code\":\"" + code + "\"}}", r.text());
    }

    @Test
    void unknownRouteIs404Envelope() {
        assertEnvelope(t.get("/v1/definitely-not-a-route"), 404, "not_found");
        assertEnvelope(t.get("/no/such/path"), 404, "not_found");
    }

    @Test
    void parityHooksAreAnOrdinary404() {
        // Plan section 10.3: a normal build has no /__parity/* hooks, so every method gets the plain not_found fallback.
        assertEnvelope(t.send("POST", "/__parity/run/jobs", "{}", "content-type", "application/json"), 404, "not_found");
        assertEnvelope(t.get("/__parity/run/jobs"), 404, "not_found");
        assertEnvelope(t.send("DELETE", "/__parity/state", null), 404, "not_found");
    }

    @Test
    void oneSegmentPathsHitTheVerificationRouteAndGetAnApiError() {
        // `/{file}` (seo.rs) answers every one-segment path: ApiError::NotFound carries the request id.
        Target.Response r = t.get("/nope", "x-request-id", "contract-404");
        assertEquals(404, r.status());
        assertEquals("application/json", r.header("content-type"));
        assertEquals("{\"error\":{\"code\":\"not_found\",\"request_id\":\"contract-404\"}}", r.text());
        assertEquals(404, t.get("/error").status(), "no framework error page at /error");
    }

    @Test
    void containerRejectionsGetTheEnvelopeToo() {
        // An encoded slash stays inside its segment, so `/{file}` answers it with an ApiError (request id included).
        Target.Response slash = t.get("/v1%2Fconfig", "x-request-id", "contract-slash");
        assertEquals(404, slash.status(), slash.text());
        assertEquals("{\"error\":{\"code\":\"not_found\",\"request_id\":\"contract-slash\"}}", slash.text());
        assertEnvelope(t.raw("GET /v1/a|b HTTP/1.1"), 404, "not_found");
        assertEnvelope(t.raw("GET /v1/%7Ba%7D/x HTTP/1.1"), 404, "not_found");
        Target.Response badEscape = t.raw("GET /%E0%A4%A HTTP/1.1");
        assertEnvelope(badEscape, 400, "bad_request");
        assertNotNull(badEscape.header("x-request-id"), "every response carries a request id");
    }

    @Test
    void semicolonIsAnOrdinaryPathCharacter() {
        Target.Response r = t.get("/health;jsessionid=1", "x-request-id", "contract-semicolon");
        assertEquals(404, r.status(), r.text());
        assertEquals("{\"error\":{\"code\":\"not_found\",\"request_id\":\"contract-semicolon\"}}", r.text());
        assertEnvelope(t.get("/v1/config;x=1"), 404, "not_found");
    }

    @Test
    void percentEncodedLiteralSegmentsAreNotTheRoute() {
        // matchit matches literal segments raw, so the feature and maintenance gates see the path that was routed.
        assertEnvelope(t.get("/v1/%63onfig"), 404, "not_found");
        assertEnvelope(t.send("POST", "/v1/%63onfig", "{}", "content-type", "application/json"), 404, "not_found");
        assertEnvelope(t.send("POST", "/v1/booking%73", "{}", "content-type", "application/json"), 404, "not_found");
        assertNull(t.send("OPTIONS", "/v1/%63onfig", null, "origin", "https://evil.example", "access-control-request-method", "GET")
                .header("allow"), "no route, no allow");
        // `/{file}` takes the one-segment alias (decoded, as axum decodes path variables) and answers with an ApiError.
        Target.Response health = t.get("/%68ealth", "x-request-id", "contract-encoded");
        assertEquals(404, health.status(), health.text());
        assertEquals("{\"error\":{\"code\":\"not_found\",\"request_id\":\"contract-encoded\"}}", health.text());
    }

    @Test
    void headersOverEightKibAreAccepted() {
        assertEquals(200, t.get("/health", "x-large", "a".repeat(LARGE_HEADER_BYTES)).status());
    }

    @Test
    void declaredBodyOverTwelveMibIs413WithoutReadingIt() {
        Target.Response huge = t.raw("POST /health HTTP/1.1\r\ncontent-type: application/json\r\ncontent-length: 99999999");
        assertEnvelope(huge, 413, "payload_too_large");
        assertEquals("GET,HEAD", huge.header("allow"), "the route lacks the method: axum's method-not-allowed fallback adds allow");
        assertNull(huge.header("x-brand-version"), "refused outside config enforcement");
        assertEnvelope(t.raw("POST /health HTTP/1.1\r\ncontent-length: " + (BODY_LIMIT + 1)), 413, "payload_too_large");
        Target.Response get = t.raw("GET /health HTTP/1.1\r\ncontent-length: " + (BODY_LIMIT + 1));
        assertEnvelope(get, 413, "payload_too_large");
        assertNull(get.header("allow"), "a method the route has gets no allow");
        // At the limit the body is allowed; the route then refuses the method without reading it.
        assertEnvelope(t.raw("POST /health HTTP/1.1\r\ncontent-length: " + BODY_LIMIT), 405, "method_not_allowed");
    }

    @Test
    void trailingSlashIsNotTheSameRoute() {
        assertEnvelope(t.get("/health/"), 404, "not_found");
    }

    @Test
    void wrongMethodOnAKnownPathIs405Envelope() {
        assertEnvelope(t.send("POST", "/health", "{}", "content-type", "application/json"), 405, "method_not_allowed");
        Target.Response r = t.send("DELETE", "/v1/config", null);
        assertEnvelope(r, 405, "method_not_allowed");
        assertEquals("GET,HEAD", r.header("allow"));
        // TRACE is never echoed back (cross-site tracing): it is a 405 like any other unrouted method.
        Target.Response trace = t.send("TRACE", "/health", null, "x-secret", "do-not-echo");
        assertEnvelope(trace, 405, "method_not_allowed");
        assertEquals("GET,HEAD", trace.header("allow"));
    }

    @Test
    void preflightIsAnsweredWithoutAllowOriginForUnknownOrigins() {
        Target.Response r = t.send("OPTIONS", "/v1/config", null, "origin", "https://evil.example", "access-control-request-method", "GET");
        assertEquals(200, r.status());
        assertEquals(0, r.body().length);
        assertNull(r.header("access-control-allow-origin"));
        assertEquals("GET,POST,PUT,PATCH,DELETE", r.header("access-control-allow-methods"));
        assertEquals("authorization,content-type,idempotency-key", r.header("access-control-allow-headers"));
        assertEquals("origin, access-control-request-method, access-control-request-headers", r.header("vary"));
        assertEquals("GET,HEAD", r.header("allow"), "the matched route's methods");
        assertNull(r.header("x-brand-version"), "answered before config enforcement");
        assertNull(t.send("OPTIONS", "/no/such/path", null).header("allow"), "no route, no allow");
    }

    @Test
    void allowedOriginIsEchoed() {
        String origin = System.getenv("CONTRACT_ALLOWED_ORIGIN");
        assumeTrue(origin != null && !origin.isBlank(), "CONTRACT_ALLOWED_ORIGIN not set");
        Target.Response r = t.get("/health", "origin", origin);
        assertEquals(origin, r.header("access-control-allow-origin"));
        assertEquals("x-next-cursor", r.header("access-control-expose-headers"));
    }
}
