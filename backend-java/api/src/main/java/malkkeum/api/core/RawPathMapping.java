package malkkeum.api.core;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.condition.PathPatternsRequestCondition;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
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
        return RouteTable.rawLiterals(m.getPathPatternsCondition().getFirstPattern(), rawPath(req)) ? m : null;
    }

    @Override
    protected HandlerMethod handleNoMatch(Set<RequestMappingInfo> infos, String lookupPath, HttpServletRequest req) throws ServletException {
        String raw = rawPath(req);
        Set<RequestMappingInfo> rawMatches = infos.stream().filter(i -> {
            PathPatternsRequestCondition c = i.getPathPatternsCondition();
            return c == null || c.getPatterns().stream().anyMatch(p -> RouteTable.rawLiterals(p, raw));
        }).collect(Collectors.toSet());
        return super.handleNoMatch(rawMatches, lookupPath, req);
    }

    private static String rawPath(HttpServletRequest req) {
        return ServletRequestPathUtils.getParsedRequestPath(req).pathWithinApplication().value();
    }
}
