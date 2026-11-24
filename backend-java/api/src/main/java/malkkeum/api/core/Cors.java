package malkkeum.api.core;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * tower-http 0.6 CorsLayer as routes/mod.rs configures it: an origin outside the list just gets no allow-origin
 * header (never a 403); every OPTIONS request is answered here with an empty 200; Vary is always appended.
 */
public final class Cors extends OncePerRequestFilter {
    static final String VARY = "origin, access-control-request-method, access-control-request-headers";
    static final String ALLOW_METHODS = "GET,POST,PUT,PATCH,DELETE";
    static final String ALLOW_HEADERS = "authorization,content-type,idempotency-key";
    static final String EXPOSE_HEADERS = "x-next-cursor";

    private final List<String> origins;
    private final Supplier<RouteTable> routes;

    public Cors(List<String> allowedOrigins, Supplier<RouteTable> routes) {
        this.origins = List.copyOf(allowedOrigins);
        this.routes = routes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String origin = req.getHeader("origin");
        res.addHeader("vary", VARY);
        if (origin != null && origins.contains(origin)) res.setHeader("access-control-allow-origin", origin);
        if ("OPTIONS".equals(req.getMethod())) {
            res.setHeader("access-control-allow-methods", ALLOW_METHODS);
            res.setHeader("access-control-allow-headers", ALLOW_HEADERS);
            // axum's MethodRouter stamps `allow` on whatever its route returns, the preflight included.
            String allow = routes.get().allow(req.getRequestURI());
            if (allow != null) res.setHeader("allow", allow);
            res.setStatus(200);
            res.setContentLength(0);
            return;
        }
        res.setHeader("access-control-expose-headers", EXPOSE_HEADERS);
        chain.doFilter(req, res);
    }
}
