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
 * serde_json writes a Value). A body that is not valid JSON passes through unchanged. Only a response declared
 * {@code application/json} when the handler starts writing is held, up to {@link #MAX_JSON_BYTES}; any other type
 * streams straight through. rust: routes/uploads.rs::sign_json.
 */
public final class SignJson extends OncePerRequestFilter {
    static final int MAX_JSON_BYTES = 16 * 1024 * 1024;

    private final Config cfg;

    public SignJson(Config cfg) { this.cfg = cfg; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Held out = new Held(res);
        chain.doFilter(req, out);
        if (!out.json()) {
            out.passDeclared();
            return;
        }
        if (out.overflow) {
            res.resetBuffer();
            Http.write(res, 500, ApiError.internal("response too large to sign", null).body(RequestId.current()));
            return;
        }
        byte[] body = out.bytes();
        Object value;
        try {
            value = body.length == 0 ? null : SerdeJson.parse(new String(body, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            value = null;
        }
        if (value == null) {
            out.release(body);
            return;
        }
        String base = Uploads.baseForHost(cfg.allowedOrigins(), cfg.publicBaseUrl(), req.getHeader("host"));
        out.release(SerdeJson.bytes(Uploads.signUrls(value, cfg.dataKey(), cfg.publicBaseUrl(), base, Instant.now().getEpochSecond())));
    }

    /**
     * Decides once, when the handler first asks for the body stream (or flushes, or finishes): a JSON response is held
     * for signing, anything else goes to the real response as it is written. Content-Length is kept back until then,
     * since signing changes the length.
     */
    static final class Held extends HttpServletResponseWrapper {
        private enum Mode { UNDECIDED, HOLD, PASS }

        private Mode mode = Mode.UNDECIDED;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private boolean overflow;
        private ServletOutputStream stream;
        private PrintWriter writer;
        /** What the inner layers declared; kept for a HEAD answer, whose body never reaches this wrapper. */
        private long declared = -1;

        Held(HttpServletResponse res) { super(res); }

        private Mode decide() {
            if (mode == Mode.UNDECIDED) {
                String type = getContentType();
                mode = type != null && type.startsWith("application/json") ? Mode.HOLD : Mode.PASS;
                if (mode == Mode.PASS) passDeclared();
            }
            return mode;
        }

        boolean json() { return decide() == Mode.HOLD; }

        void passDeclared() {
            if (declared >= 0 && !getResponse().isCommitted()) ((HttpServletResponse) getResponse()).setContentLengthLong(declared);
            declared = -1;
        }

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

        private void hold(byte[] b, int off, int len) {
            if (overflow) return;
            if (buf.size() + (long) len > MAX_JSON_BYTES) {
                overflow = true;
                buf.reset(); // never holds more than the cap
                return;
            }
            buf.write(b, off, len);
        }

        @Override
        public ServletOutputStream getOutputStream() throws IOException {
            if (decide() == Mode.PASS) return super.getOutputStream();
            if (stream == null) {
                stream = new ServletOutputStream() {
                    @Override public void write(int b) { hold(new byte[] {(byte) b}, 0, 1); }
                    @Override public void write(byte[] b, int off, int len) { hold(b, off, len); }
                    @Override public boolean isReady() { return true; }
                    @Override public void setWriteListener(WriteListener l) { throw new UnsupportedOperationException(); }
                };
            }
            return stream;
        }

        @Override
        public PrintWriter getWriter() throws IOException {
            if (decide() == Mode.PASS) return super.getWriter();
            if (writer == null) writer = new PrintWriter(new OutputStreamWriter(getOutputStream(), StandardCharsets.UTF_8));
            return writer;
        }

        private boolean holdsLength() { return mode != Mode.PASS; }

        @Override public void setContentLength(int len) { setContentLengthLong(len); }
        @Override public void setContentLengthLong(long len) {
            if (holdsLength()) declared = len;
            else super.setContentLengthLong(len);
        }
        @Override public void setHeader(String name, String value) {
            if (holdsLength() && name.equalsIgnoreCase("content-length")) declared = Long.parseLong(value);
            else super.setHeader(name, value);
        }
        @Override public void addHeader(String name, String value) {
            if (holdsLength() && name.equalsIgnoreCase("content-length")) declared = Long.parseLong(value);
            else super.addHeader(name, value);
        }
        @Override public void flushBuffer() throws IOException {
            if (decide() == Mode.PASS) super.flushBuffer();
        }
        @Override public void resetBuffer() {
            buf.reset();
            overflow = false;
            super.resetBuffer();
        }
        @Override public void reset() {
            buf.reset();
            overflow = false;
            super.reset();
        }
    }
}
