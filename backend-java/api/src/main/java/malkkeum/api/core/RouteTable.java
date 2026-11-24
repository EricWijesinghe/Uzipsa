package malkkeum.api.core;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import org.springframework.http.server.PathContainer;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPattern;

/**
 * The mounted routes, for the {@code allow} header axum's MethodRouter puts on 405s and on any response for a path that
 * matched a route (preflights included).
 */
// shortcut: methods come out in a fixed order (GET,HEAD,POST,PUT,PATCH,DELETE); axum uses the order the Rust code chains
// them. Same for every route with at most one non-GET method; the generated route-table test (00-plan.md §12) checks the rest.
public final class RouteTable {
    private static final List<RequestMethod> ORDER = List.of(RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE);

    private final RequestMappingHandlerMapping mapping;

    public RouteTable(RequestMappingHandlerMapping mapping) { this.mapping = mapping; }

    /** `GET,HEAD,PUT`-style value for the route matching this path, or null when no route matches. */
    public String allow(String path) {
        PathContainer p = PathContainer.parsePath(path);
        // Like the router: the most specific matching pattern wins (a literal beats `/{file}`), then its methods.
        PathPattern best = null;
        for (RequestMappingInfo info : mapping.getHandlerMethods().keySet()) {
            if (info.getPathPatternsCondition() == null) continue;
            for (PathPattern pattern : info.getPathPatternsCondition().getPatterns()) {
                if (pattern.matches(p) && (best == null || PathPattern.SPECIFICITY_COMPARATOR.compare(pattern, best) < 0)) best = pattern;
            }
        }
        if (best == null) return null;
        Set<RequestMethod> methods = EnumSet.noneOf(RequestMethod.class);
        for (RequestMappingInfo info : mapping.getHandlerMethods().keySet()) {
            if (info.getPathPatternsCondition() != null && info.getPathPatternsCondition().getPatterns().contains(best)) {
                methods.addAll(info.getMethodsCondition().getMethods());
            }
        }
        StringJoiner j = new StringJoiner(",");
        if (methods.contains(RequestMethod.GET)) j.add("GET").add("HEAD");
        for (RequestMethod m : ORDER) if (methods.contains(m)) j.add(m.name());
        return j.toString();
    }
}
