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
import java.time.Duration;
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
 * <p>
 * It also gives the body 30 s from the request's start (rust: TimeoutLayer, 408 {@code timeout}): a read past that fails
 * and the response becomes 408. A trickled body otherwise pins a request thread for hours (tokio holds none), and 100
 * such connections stop every route. shortcut: the check runs around each blocking read, so a body that sends one byte
 * per read timeout (server.tomcat.connection-timeout) is cut at most one read timeout late.
 */
public final class BodyLimit extends OncePerRequestFilter {
    public static final long MAX_BYTES = 12L * 1024 * 1024;
    private static final int STATUS = 413;
    /** rust: routes/mod.rs REQUEST_TIMEOUT. */
    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final int TIMEOUT_STATUS = 408;

    private final long max;
    private final Supplier<RouteTable> routes;
    private final long timeoutNanos;

    public BodyLimit(long max, Supplier<RouteTable> routes) { this(max, routes, REQUEST_TIMEOUT); }

    BodyLimit(long max, Supplier<RouteTable> routes, Duration timeout) {
        this.max = max;
        this.routes = routes;
        this.timeoutNanos = timeout.toNanos();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        if (req.getContentLengthLong() > max) {
            refuse(req, res);
            return;
        }
        Bounded bounded = new Bounded(req, max, System.nanoTime() + timeoutNanos);
        chain.doFilter(bounded, res);
        if (bounded.timedOut && !res.isCommitted()) {
            res.resetBuffer();
            res.setHeader("Connection", "close"); // the rest of the body is not read (ContainerErrorValve)
            Http.write(res, TIMEOUT_STATUS, Map.of("error", Map.of("code", ErrorEnvelope.frameworkCode(TIMEOUT_STATUS))));
        } else if (bounded.tripped && !res.isCommitted()) {
            res.resetBuffer();
            refuse(req, res);
        }
    }

    private void refuse(HttpServletRequest req, HttpServletResponse res) throws IOException {
        // axum's MethodRouter adds `allow` only on its method-not-allowed fallback; HEAD is in the list with GET.
        String allow = routes.get().allow(req.getRequestURI());
        if (allow != null && !List.of(allow.split(",")).contains(req.getMethod())) res.setHeader("allow", allow);
        res.setHeader("Connection", "close"); // the rest of the body is not read (ContainerErrorValve)
        Http.write(res, STATUS, Map.of("error", Map.of("code", ErrorEnvelope.frameworkCode(STATUS))));
    }

    /** The request with its body stream cut off after {@code max} bytes or at {@code deadline} (System.nanoTime). */
    private static final class Bounded extends HttpServletRequestWrapper {
        private final long max;
        private final long deadline;
        private ServletInputStream stream;
        boolean tripped;
        boolean timedOut;

        Bounded(HttpServletRequest req, long max, long deadline) {
            super(req);
            this.max = max;
            this.deadline = deadline;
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

            private void inTime() throws IOException {
                if (System.nanoTime() - deadline > 0) {
                    timedOut = true;
                    throw new IOException("request timeout");
                }
            }

            private int count(int n) throws IOException {
                inTime();
                if (n > 0) seen += n;
                if (seen > max) {
                    tripped = true;
                    throw new IOException("length limit exceeded");
                }
                return n;
            }

            @Override public int read() throws IOException {
                inTime();
                int b = in.read();
                if (b >= 0) count(1);
                else inTime();
                return b;
            }

            @Override public int read(byte[] b, int off, int len) throws IOException {
                inTime();
                return count(in.read(b, off, len));
            }
            @Override public boolean isFinished() { return in.isFinished(); }
            @Override public boolean isReady() { return in.isReady(); }
            @Override public void setReadListener(ReadListener l) { in.setReadListener(l); }
        }
    }
}
