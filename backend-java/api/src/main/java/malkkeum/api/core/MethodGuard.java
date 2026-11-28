package malkkeum.api.core;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Methods no route can have (TRACE, CONNECT, anything unknown) end here, as axum's router ends them: 405 with the
 * matched route's {@code allow}, or 404 when no route matches. Without this, the servlet base class echoes TRACE requests.
 */
public final class MethodGuard extends OncePerRequestFilter {
    private static final Set<String> ROUTABLE = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");

    private final Supplier<RouteTable> routes;

    public MethodGuard(Supplier<RouteTable> routes) { this.routes = routes; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        if (ROUTABLE.contains(req.getMethod())) {
            chain.doFilter(req, res);
            return;
        }
        String allow = routes.get().allow(req.getRequestURI());
        if (allow == null) {
            Http.write(res, 404, Map.of("error", Map.of("code", "not_found")));
            return;
        }
        res.setHeader("allow", allow);
        Http.write(res, 405, Map.of("error", Map.of("code", "method_not_allowed")));
    }
}
