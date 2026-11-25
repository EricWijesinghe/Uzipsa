package malkkeum.api.core;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import malkkeum.api.uploads.Uploads;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Signs upload paths in every JSON response on the way out: the body is re-read as serde_json::Value, every
 * {@code /files/<name>} under a photo key becomes a signed URL, and the value is written back (keys sorted, as
 * serde_json writes a Value). A body that is not valid JSON passes through unchanged. rust: routes/uploads.rs::sign_json.
 */
public final class SignJson extends OncePerRequestFilter {
    private static final int MAX_JSON_BYTES = 16 * 1024 * 1024;

    private final Config cfg;

    public SignJson(Config cfg) { this.cfg = cfg; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Buffered out = new Buffered(res);
        chain.doFilter(req, out);
        byte[] body = out.bytes();
        String type = res.getContentType();
        if (type == null || !type.startsWith("application/json") || body.length == 0) {
            out.release(body);
            return;
        }
        if (body.length > MAX_JSON_BYTES) {
            res.resetBuffer();
            Http.write(res, 500, ApiError.internal("response too large to sign", null).body(RequestId.current()));
            return;
        }
        Object value;
        try {
            value = SerdeJson.parse(new String(body, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            out.release(body);
            return;
        }
        String base = Uploads.baseForHost(cfg.allowedOrigins(), cfg.publicBaseUrl(), req.getHeader("host"));
        out.release(SerdeJson.bytes(Uploads.signUrls(value, cfg.dataKey(), cfg.publicBaseUrl(), base, Instant.now().getEpochSecond())));
    }

    /** Holds everything the handler writes until the filter decides what goes out. */
    private static final class Buffered extends HttpServletResponseWrapper {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private ServletOutputStream stream;
        private PrintWriter writer;
        /** What the inner layers declared; kept for a HEAD answer, whose body never reaches this wrapper. */
        private long declared = -1;

        Buffered(HttpServletResponse res) { super(res); }

        byte[] bytes() {
            if (writer != null) writer.flush();
            return buf.toByteArray();
        }

        void release(byte[] body) throws IOException {
            HttpServletResponse res = (HttpServletResponse) getResponse();
            if (body.length == 0) {
                // shortcut: a HEAD on a JSON route keeps the unsigned length; signing needs the body HEAD never produces.
                if (declared >= 0 && !res.isCommitted()) res.setContentLengthLong(declared);
                return;
            }
            if (!res.isCommitted()) res.setContentLength(body.length);
            res.getOutputStream().write(body);
        }

        @Override
        public ServletOutputStream getOutputStream() {
            if (stream == null) {
                stream = new ServletOutputStream() {
                    @Override public void write(int b) { buf.write(b); }
                    @Override public void write(byte[] b, int off, int len) { buf.write(b, off, len); }
                    @Override public boolean isReady() { return true; }
                    @Override public void setWriteListener(WriteListener l) { throw new UnsupportedOperationException(); }
                };
            }
            return stream;
        }

        @Override
        public PrintWriter getWriter() {
            if (writer == null) writer = new PrintWriter(new OutputStreamWriter(getOutputStream(), StandardCharsets.UTF_8));
            return writer;
        }

        @Override public void setContentLength(int len) { declared = len; }
        @Override public void setContentLengthLong(long len) { declared = len; }
        @Override public void setHeader(String name, String value) {
            if (name.equalsIgnoreCase("content-length")) declared = Long.parseLong(value);
            else super.setHeader(name, value);
        }
        @Override public void addHeader(String name, String value) {
            if (name.equalsIgnoreCase("content-length")) declared = Long.parseLong(value);
            else super.addHeader(name, value);
        }
        @Override public void flushBuffer() {}
        @Override public void resetBuffer() {
            buf.reset();
            super.resetBuffer();
        }
        @Override public void reset() {
            buf.reset();
            super.reset();
        }
    }
}
