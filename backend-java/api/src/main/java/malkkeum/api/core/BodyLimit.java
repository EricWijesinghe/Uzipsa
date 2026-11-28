package malkkeum.api.core;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Whole-request body cap: a declared {@code Content-Length} over the limit is refused before anything reads the body;
 * a streamed body that grows past it fails the read and the response becomes the same 413 {@code payload_too_large}.
 * rust: routes/mod.rs RequestBodyLimitLayer::new(BODY_LIMIT_BYTES) (12 MiB). The layer sits inside axum's method router,
 * so a matched path's 413 for a method the route lacks also carries {@code allow}; it sits outside config::enforce, so
 * no {@code x-brand-version}.
 */
public final class BodyLimit extends OncePerRequestFilter {
    public static final long MAX_BYTES = 12L * 1024 * 1024;
    private static final int STATUS = 413;

    private final long max;
    private final Supplier<RouteTable> routes;

    public BodyLimit(long max, Supplier<RouteTable> routes) {
        this.max = max;
        this.routes = routes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        if (req.getContentLengthLong() > max) {
            refuse(req, res);
            return;
        }
        Bounded bounded = new Bounded(req, max);
        chain.doFilter(bounded, res);
        if (bounded.tripped && !res.isCommitted()) {
            res.resetBuffer();
            refuse(req, res);
        }
    }

    private void refuse(HttpServletRequest req, HttpServletResponse res) throws IOException {
        // axum's MethodRouter adds `allow` only on its method-not-allowed fallback; HEAD is in the list with GET.
        String allow = routes.get().allow(req.getRequestURI());
        if (allow != null && !List.of(allow.split(",")).contains(req.getMethod())) res.setHeader("allow", allow);
        Http.write(res, STATUS, Map.of("error", Map.of("code", ErrorEnvelope.frameworkCode(STATUS))));
    }

    /** The request with its body stream cut off after {@code max} bytes. */
    private static final class Bounded extends HttpServletRequestWrapper {
        private final long max;
        private ServletInputStream stream;
        boolean tripped;

        Bounded(HttpServletRequest req, long max) {
            super(req);
            this.max = max;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) stream = new Counting(super.getInputStream());
            return stream;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String enc = getCharacterEncoding();
            Charset cs = enc == null ? StandardCharsets.ISO_8859_1 : Charset.forName(enc);
            return new BufferedReader(new InputStreamReader(getInputStream(), cs));
        }

        private final class Counting extends ServletInputStream {
            private final ServletInputStream in;
            private long seen;

            Counting(ServletInputStream in) { this.in = in; }

            private int count(int n) throws IOException {
                if (n > 0) seen += n;
                if (seen > max) {
                    tripped = true;
                    throw new IOException("length limit exceeded");
                }
                return n;
            }

            @Override public int read() throws IOException {
                int b = in.read();
                if (b >= 0) count(1);
                return b;
            }

            @Override public int read(byte[] b, int off, int len) throws IOException { return count(in.read(b, off, len)); }
            @Override public boolean isFinished() { return in.isFinished(); }
            @Override public boolean isReady() { return in.isReady(); }
            @Override public void setReadListener(ReadListener l) { in.setReadListener(l); }
        }
    }
}
