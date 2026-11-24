package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Differential check: the same request to the server under test and to CONTRACT_REFERENCE_URL must give the same
 * status, the same contract headers and the same body bytes (x-request-id excluded). Both servers need the same
 * DATA_KEY and PUBLIC_BASE_URL and freshly migrated databases for /v1/config to match.
 */
class ParityTest {
    /** Headers that are part of the contract. Date, connection and server noise are not. */
    private static final List<String> HEADERS = List.of("content-type", "content-length", "cache-control", "vary", "allow",
            "x-brand-version", "access-control-allow-origin", "access-control-allow-methods", "access-control-allow-headers",
            "access-control-expose-headers");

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

    @ParameterizedTest
    @MethodSource("cases")
    void sameAnswerFromBothServers(Case c) {
        Target ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
        Target.Response a = Target.underTest().send(c.method(), c.path(), c.body(), c.headers());
        Target.Response b = ref.send(c.method(), c.path(), c.body(), c.headers());
        assertEquals(b.status(), a.status(), "status");
        assertEquals(contractHeaders(b), contractHeaders(a), "headers");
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
