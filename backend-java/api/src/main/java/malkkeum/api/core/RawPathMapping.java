package malkkeum.api.core;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.condition.PathPatternsRequestCondition;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;

/**
 * Routes like axum/matchit: a literal segment matches only its raw bytes, so {@code /v1/%63onfig} is a 404 and the
 * filters' raw-path decisions (feature gates, maintenance) always see the path that was routed. Path variables are
 * still decoded. Partial matches (405) get the same rule, so a percent-encoded alias never yields {@code allow} either.
 */
public final class RawPathMapping extends RequestMappingHandlerMapping {
    @Override
    protected RequestMappingInfo getMatchingMapping(RequestMappingInfo info, HttpServletRequest req) {
        RequestMappingInfo m = super.getMatchingMapping(info, req);
        if (m == null || m.getPathPatternsCondition() == null) return m;
        // The first pattern is the one Spring routes with; every mapping here has one path, like each Rust .route().
        PathPattern mine = m.getPathPatternsCondition().getFirstPattern();
        String raw = rawPath(req);
        // matchit picks the path first (a literal segment beats a variable), then the method: a less specific pattern
        // never takes a request whose path a more specific route owns (PUT /reviews/reports is that route's 405).
        return RouteTable.rawLiterals(mine, raw) && mine.equals(bestPattern(req, raw)) ? m : null;
    }

    private static final String BEST = RawPathMapping.class.getName() + ".best";
    private record Best(String raw, PathPattern pattern) {}

    /** {@link #bestPattern(String)}, worked out once per request and path. */
    private PathPattern bestPattern(HttpServletRequest req, String raw) {
        if (req.getAttribute(BEST) instanceof Best b && b.raw().equals(raw)) return b.pattern();
        PathPattern p = bestPattern(raw);
        req.setAttribute(BEST, new Best(raw, p));
        return p;
    }

    /** The most specific pattern of any mapping that matches this raw path, whatever its method. */
    private PathPattern bestPattern(String raw) {
        PathContainer path = PathContainer.parsePath(raw);
        PathPattern best = null;
        for (RequestMappingInfo i : getHandlerMethods().keySet()) {
            if (i.getPathPatternsCondition() == null) continue;
            for (PathPattern p : i.getPathPatternsCondition().getPatterns()) {
                if (p.matches(path) && RouteTable.rawLiterals(p, raw) && (best == null || PathPattern.SPECIFICITY_COMPARATOR.compare(p, best) < 0)) best = p;
            }
        }
        return best;
    }

    @Override
    protected HandlerMethod handleNoMatch(Set<RequestMappingInfo> infos, String lookupPath, HttpServletRequest req) throws ServletException {
        String raw = rawPath(req);
        Set<RequestMappingInfo> rawMatches = infos.stream().filter(i -> {
            PathPatternsRequestCondition c = i.getPathPatternsCondition();
            PathPattern best = bestPattern(req, raw);
            return c == null || c.getPatterns().stream().anyMatch(p -> RouteTable.rawLiterals(p, raw) && (best == null || p.equals(best)));
        }).collect(Collectors.toSet());
        return super.handleNoMatch(rawMatches, lookupPath, req);
    }

    private static String rawPath(HttpServletRequest req) {
        return ServletRequestPathUtils.getParsedRequestPath(req).pathWithinApplication().value();
    }
}
