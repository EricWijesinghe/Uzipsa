package malkkeum.api.core;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * axum treats {@code ;} as an ordinary path character ({@code /health;jsessionid=1} is the one-segment path, a 404),
 * while Spring's path matching drops {@code ;params} from each segment. Encoding it here keeps the Rust routing.
 */
public final class LiteralSemicolons extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String uri = req.getRequestURI();
        if (uri.indexOf(';') < 0) {
            chain.doFilter(req, res);
            return;
        }
        String encoded = uri.replace(";", "%3B");
        chain.doFilter(new HttpServletRequestWrapper(req) {
            @Override public String getRequestURI() { return encoded; }
            @Override public StringBuffer getRequestURL() {
                StringBuffer url = super.getRequestURL();
                return new StringBuffer(url.toString().replace(";", "%3B"));
            }
        }, res);
    }
}
