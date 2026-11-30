package malkkeum.api.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.RequestId;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The API's half of the host split ({@link Edge}); Caddy closes the same paths at the edge. Without WORK_HOST it only
 * passes requests on. With it, it records the stamp for token issuance and, while EDGE_SPLIT is on, answers 404 for a
 * work-only path reached through the public site and 401 for a site-bound token used on the public site or on another
 * site than its own.
 */
public final class EdgeFilter extends OncePerRequestFilter {
    private final Edge edge;
    private final List<byte[]> keys;

    public EdgeFilter(Edge edge, List<byte[]> keys) {
        this.edge = edge;
        this.keys = List.copyOf(keys);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String site = edge.site(req.getHeader(Edge.HEADER));
        if (site == null) {
            chain.doFilter(req, res);
            return;
        }
        req.setAttribute(Edge.ATTR, site);
        ApiError refused = refusal(site, req.getRequestURI(), req.getHeader("authorization"));
        if (refused != null) {
            Http.write(res, refused.status(), refused.body(RequestId.current()));
            return;
        }
        chain.doFilter(req, res);
    }

    /** Why the request may not go on, or null. A token that does not verify is left to the route (401 there). */
    ApiError refusal(String site, String path, String authorization) {
        if (!edge.active()) return null;
        if (Edge.PUBLIC.equals(site) && edge.workOnlyPath(path)) return ApiError.notFound();
        Optional<Auth.Stamped> t = Auth.bearer(authorization).flatMap(tok -> Auth.stamped(keys, tok));
        boolean bound = t.isPresent() && edge.siteBound(t.get().role());
        if (bound && (Edge.PUBLIC.equals(site) || !site.equals(t.get().site()))) return ApiError.unauthorized();
        return null;
    }
}
