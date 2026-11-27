package malkkeum.api.ops;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Counts every 5xx answer in the current hour (one row per hour), awaited before the response goes out so the status
 * page and alert rules never race a request. A counter failure only logs. rust: ops.rs::count_5xx.
 */
public final class Count5xx extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(Count5xx.class);
    private final JdbcClient db;

    public Count5xx(JdbcClient db) { this.db = db; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        try {
            chain.doFilter(req, res);
        } catch (IOException | ServletException | RuntimeException e) {
            count(); // the container answers an escaped exception with a 500
            throw e;
        }
        if (res.getStatus() >= 500 && res.getStatus() < 600) count();
    }

    private void count() {
        try {
            db.sql("""
                    INSERT INTO ops_http_errors (hour, count) VALUES (date_trunc('hour', now()), 1)
                                 ON CONFLICT (hour) DO UPDATE SET count = ops_http_errors.count + 1""").update();
        } catch (RuntimeException e) {
            LOG.warn("5xx counter failed: {}", e.toString());
        }
    }
}
