package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPatternParser;

/** axum/matchit routing: literal segments match the raw path, variables are decoded. */
class RawPathMappingTest {
    /** Handlers for the mounted test routes. */
    public static final class Routes {
        public String config() { return "config"; }
        public String health() { return "health"; }
        public String file() { return "file"; }
    }

    static RequestMappingHandlerMapping mapping(RequestMappingHandlerMapping m) throws Exception {
        RequestMappingInfo.BuilderConfiguration opts = new RequestMappingInfo.BuilderConfiguration();
        opts.setPatternParser(new PathPatternParser());
        Routes routes = new Routes();
        for (String[] r : new String[][] {{"/v1/config", "config"}, {"/health", "health"}, {"/{file}", "file"}}) {
            Method h = Routes.class.getMethod(r[1]);
            m.registerMapping(RequestMappingInfo.paths(r[0]).methods(RequestMethod.GET).options(opts).build(), routes, h);
        }
        return m;
    }

    private static MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        ServletRequestPathUtils.parseAndCache(req);
        return req;
    }

    private static String routed(RequestMappingHandlerMapping m, MockHttpServletRequest req) throws Exception {
        HandlerExecutionChain chain = m.getHandler(req);
        return chain == null ? null : ((HandlerMethod) chain.getHandler()).getMethod().getName();
    }

    @Test
    void encodedLiteralIsNotTheRoute() throws Exception {
        RequestMappingHandlerMapping m = mapping(new RawPathMapping());
        assertEquals("config", routed(m, request("GET", "/v1/config")));
        assertNull(routed(m, request("GET", "/v1/%63onfig")), "Rust 404");
        assertNull(routed(m, request("POST", "/v1/%63onfig")), "Rust 404, never a 405 for the decoded route");
        assertThrows(HttpRequestMethodNotSupportedException.class, () -> routed(m, request("POST", "/v1/config")));
    }

    @Test
    void encodedOneSegmentPathFallsToTheVariableRouteDecoded() throws Exception {
        RequestMappingHandlerMapping m = mapping(new RawPathMapping());
        MockHttpServletRequest req = request("GET", "/%68ealth");
        assertEquals("file", routed(m, req));
        assertEquals(Map.of("file", "health"), req.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE));
        assertEquals("health", routed(m, request("GET", "/health")));
    }

    @Test
    void plainSpringMappingWouldRouteTheAlias() throws Exception {
        assertEquals("config", routed(mapping(new RequestMappingHandlerMapping()), request("GET", "/v1/%63onfig")));
    }

    @Test
    void routeTableUsesTheSameRule() throws Exception {
        RouteTable t = new RouteTable(mapping(new RawPathMapping()));
        assertEquals("GET,HEAD", t.allow("/v1/config"));
        assertNull(t.allow("/v1/%63onfig"));
        assertNull(t.allow("/v1/%63onfig/x"));
        assertEquals("GET,HEAD", t.allow("/%68ealth"), "the `/{file}` route");
    }

    @Test
    void rawLiteralsComparesOnlyLiteralSegments() {
        PathPatternParser p = new PathPatternParser();
        assertTrue(RouteTable.rawLiterals(p.parse("/v1/bookings/{id}/deposit"), "/v1/bookings/a%20b/deposit"));
        assertFalse(RouteTable.rawLiterals(p.parse("/v1/bookings/{id}/deposit"), "/v1/bookings/1/%64eposit"));
        assertFalse(RouteTable.rawLiterals(p.parse("/v1/bookings"), "/v1/booking%73"));
        assertTrue(RouteTable.rawLiterals(p.parse("/files/{*rest}"), "/files/%61/b"));
        assertFalse(RouteTable.rawLiterals(p.parse("/files/{*rest}"), "/%66iles/a"));
    }
}
