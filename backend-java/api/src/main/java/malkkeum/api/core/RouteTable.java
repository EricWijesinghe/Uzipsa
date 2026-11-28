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

    /** `GET,HEAD,PUT`-style value for the route matching this raw (undecoded) path, or null when no route matches. */
    public String allow(String path) {
        PathPattern best = route(path);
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

    /** The route axum's router matches for this raw path (the most specific pattern: a literal beats `/{file}`), or null. */
    public PathPattern route(String path) {
        PathContainer p = PathContainer.parsePath(path);
        PathPattern best = null;
        for (RequestMappingInfo info : mapping.getHandlerMethods().keySet()) {
            if (info.getPathPatternsCondition() == null) continue;
            for (PathPattern pattern : info.getPathPatternsCondition().getPatterns()) {
                if (pattern.matches(p) && rawLiterals(pattern, path) && (best == null || PathPattern.SPECIFICITY_COMPARATOR.compare(pattern, best) < 0)) best = pattern;
            }
        }
        return best;
    }

    /**
     * matchit compares literal segments with the raw, still-encoded path ({@code /v1/%63onfig} is not {@code /v1/config});
     * PathPattern compares them decoded. True when every literal segment of the pattern equals its raw segment.
     * Variables are still matched (and decoded) by PathPattern, as axum decodes them.
     */
    public static boolean rawLiterals(PathPattern pattern, String rawPath) {
        String[] want = pattern.getPatternString().split("/", -1);
        String[] got = rawPath.split("/", -1);
        for (int i = 0; i < want.length && i < got.length; i++) {
            String w = want[i];
            if (w.startsWith("{*") || w.equals("**")) return true; // the rest of the path is one variable
            if (w.indexOf('{') >= 0 || w.indexOf('*') >= 0 || w.indexOf('?') >= 0) continue;
            if (!w.equals(got[i])) return false;
        }
        return true;
    }
}
