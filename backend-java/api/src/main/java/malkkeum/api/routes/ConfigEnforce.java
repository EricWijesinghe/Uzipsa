package malkkeum.api.routes;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.RequestId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Refuses requests to switched-off features with 503 and a stable code, and stamps every response with
 * {@code x-brand-version}. An unreadable database lets the request through. rust: routes/config.rs::enforce.
 */
public final class ConfigEnforce extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(ConfigEnforce.class);
    static final String BRAND_VERSION_HEADER = "x-brand-version";

    private final JdbcClient db;
    private final Config cfg;

    public ConfigEnforce(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Map<String, Object> doc;
        try {
            doc = ConfigRoutes.currentDocument(db, cfg);
        } catch (RuntimeException ex) {
            LOG.warn("feature flags unreadable; serving request", ex);
            chain.doFilter(req, res);
            return;
        }
        if (doc.get("brand_version") instanceof String v) res.setHeader(BRAND_VERSION_HEADER, v);
        String code = ConfigRoutes.blockCode(doc, req.getMethod(), req.getRequestURI());
        if (code != null) {
            ApiError e = ApiError.unavailable(code);
            Http.write(res, e.status(), e.body(RequestId.current()));
            return;
        }
        chain.doFilter(req, res);
    }
}
