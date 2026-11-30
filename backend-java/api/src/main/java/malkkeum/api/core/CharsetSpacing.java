package malkkeum.api.core;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.tomcat.util.buf.CharsetHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * axum writes `text/html; charset=utf-8` (a space before the parameter); Tomcat always rebuilds a content type as
 * `type;charset=x`. The valve hands the filter Tomcat's own response, and the filter's wrapper rewrites every content
 * type that carries a parameter into axum's spelling, stored verbatim (the charset itself is applied by the writers,
 * which all encode UTF-8 explicitly). The same wrapper drops Spring MVC's reflected-file-download hint
 * ({@code Content-Disposition: inline;filename=f.txt}, added when the last path segment has an extension such as
 * {@code /v1/admin/domains/old.example.com}); axum never sends it, and every handler here sets its own
 * Content-Disposition where one belongs.
 */
public final class CharsetSpacing extends OncePerRequestFilter {
    static final String ATTR = CharsetSpacing.class.getName() + ".coyote";

    /** Context valve: exposes the coyote response to the filter. */
    public static final class Expose extends ValveBase {
        public Expose() { super(true); }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            request.setAttribute(ATTR, response.getCoyoteResponse());
            getNext().invoke(request, response);
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        if (!(req.getAttribute(ATTR) instanceof org.apache.coyote.Response coyote)) {
            chain.doFilter(req, res);
            return;
        }
        chain.doFilter(req, new HttpServletResponseWrapper(res) {
            @Override public void setContentType(String type) {
                super.setContentType(type);
                respell(coyote);
            }

            @Override public void setHeader(String name, String value) {
                if (rfdHint(name, value)) return;
                super.setHeader(name, value);
                if (name.equalsIgnoreCase("content-type")) respell(coyote);
            }

            @Override public void addHeader(String name, String value) {
                if (rfdHint(name, value)) return;
                super.addHeader(name, value);
                if (name.equalsIgnoreCase("content-type")) respell(coyote);
            }

            @Override public void setCharacterEncoding(String enc) {
                super.setCharacterEncoding(enc);
                respell(coyote);
            }
        });
    }

    static boolean rfdHint(String name, String value) {
        return "content-disposition".equalsIgnoreCase(name) && "inline;filename=f.txt".equals(value);
    }

    static void respell(org.apache.coyote.Response coyote) {
        if (coyote.isCommitted()) return;
        String type = coyote.getContentType();
        if (type == null || type.indexOf(';') < 0) return;
        // Every parameter, with or without a charset: `text/plain; version=0.0.4; charset=utf-8` (the /metrics type) and
        // `multipart/mixed; boundary=b` (the OTA manifest, as the expo-updates reference server spells it) keep their spaces.
        coyote.setContentTypeNoCharset(type.replaceAll(";(?=\\S)", "; ").replace("charset=UTF-8", "charset=utf-8"));
        coyote.setCharsetHolder(CharsetHolder.EMPTY);
    }
}
