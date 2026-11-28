package malkkeum.api.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.ContainerErrorValve;
import malkkeum.api.core.Http;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.HttpMediaTypeException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * {@code Idempotency-Key} replay for {@link Replayable} POST handlers. A key is scoped to the caller (the verified user,
 * not one access token) and the path below the route's nest, bound to a DATA_KEY HMAC of the request body, and replays
 * the stored response for 24 h. Only final answers are stored: a 5xx or an auth/rate refusal releases the key (and, as in Rust, its body is dropped).
 * rust: idempotency.rs.
 */
public final class Idempotency extends OncePerRequestFilter {
    static final String HEADER = "idempotency-key";
    static final int KEY_MAX_CHARS = 128;
    /** rust: contract.rs::JSON_BODY_LIMIT. */
    static final int JSON_BODY_LIMIT = 1024 * 1024;
    static final int RESPONSE_LIMIT = 1024 * 1024;
    private static final String STALE_IN_FLIGHT = "5 minutes";

    private final JdbcClient db;
    private final Config cfg;
    private final Function<HttpServletRequest, Optional<String>> nest;

    /** {@code nest} gives the nest prefix of the replayable route a request reaches, empty for any other (see {@link #annotated}). */
    public Idempotency(JdbcClient db, Config cfg, Function<HttpServletRequest, Optional<String>> nest) {
        this.db = db;
        this.cfg = cfg;
        this.nest = nest;
    }

    /** The stored request fingerprint, keyed with DATA_KEY so a body holding a secret cannot be guessed offline from a dump. */
    static String bodyHash(byte[] dataKey, byte[] body) { return Codec.hex(Codec.hmacSha256(dataKey, body)); }

    static Optional<String> validKey(String raw) {
        Optional<String> s = RateLimit.headerText(raw);
        boolean ok = s.isPresent() && !s.get().isEmpty() && s.get().length() <= KEY_MAX_CHARS
                && s.get().chars().allMatch(c -> c >= '!' && c <= '~');
        return ok ? s : Optional.empty();
    }

    /** Who owns a key: the user a valid bearer names; any other Authorization value falls back to its hash. */
    String caller(String authorization) {
        if (authorization == null) return "anon";
        List<byte[]> keys = Auth.jwtKeys(cfg);
        Optional<Auth.Caller> user = RateLimit.headerText(authorization).flatMap(Auth::bearer).flatMap(t -> {
            try {
                return Optional.of(Auth.verifyAccessLive(db, keys, t));
            } catch (RuntimeException e) {
                return Optional.empty(); // invalid token or unreadable epoch: the handler answers 401 and releases the key
            }
        });
        return user.map(a -> "user:" + a.id()).orElseGet(() -> Codec.sha256Hex(authorization.getBytes(StandardCharsets.ISO_8859_1)));
    }

    /** The {@link Replayable#nest} of the handler method the request routes to, empty when that method is not replayable. */
    public static Function<HttpServletRequest, Optional<String>> annotated(Supplier<RequestMappingHandlerMapping> mapping) {
        return req -> {
            HandlerExecutionChain chain;
            try {
                chain = mapping.get().getHandler(req);
            } catch (HttpRequestMethodNotSupportedException | HttpMediaTypeException e) {
                return Optional.empty(); // the dispatcher answers 405/415/406 without running any handler
            } catch (Exception e) {
                // Fail closed: a money POST never runs without its replay guard. ErrorEnvelope logs this and answers 500.
                throw new IllegalStateException("replayable route lookup failed", e);
            }
            return chain != null && chain.getHandler() instanceof HandlerMethod hm && hm.hasMethodAnnotation(Replayable.class)
                    ? Optional.of(hm.getMethodAnnotation(Replayable.class).nest()) : Optional.empty();
        };
    }

    /** The request path below the route's nest, as axum's nest hands it to the replay layer (rust: parts.uri.path()). */
    static String scopePath(String rawPath, String nest) {
        if (!rawPath.startsWith(nest + "/")) throw new IllegalStateException("route " + rawPath + " is not under its nest " + nest);
        return rawPath.substring(nest.length());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String raw = req.getHeader(HEADER);
        Optional<String> routeNest = "POST".equals(req.getMethod()) && raw != null ? nest.apply(req) : Optional.empty();
        if (routeNest.isEmpty()) {
            chain.doFilter(req, res);
            return;
        }
        String path = scopePath(req.getRequestURI(), routeNest.get());
        try {
            run(req, res, chain, raw, path);
        } catch (ApiError e) {
            if (res.isCommitted()) throw e;
            res.resetBuffer();
            Http.write(res, e.status(), e.body(RequestId.current()));
        }
    }

    private void run(HttpServletRequest req, HttpServletResponse res, FilterChain chain, String raw, String path) throws ServletException, IOException {
        String key = validKey(raw).orElseThrow(() -> ApiError.badRequest("invalid_idempotency_key"));
        byte[] body = req.getInputStream().readNBytes(JSON_BODY_LIMIT + 1);
        if (body.length > JSON_BODY_LIMIT) {
            res.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE); // plain status; the envelope filter writes the body
            return;
        }
        String scope = caller(req.getHeader("authorization")) + ":" + path;
        Optional<Done> done = db(() -> claim(scope, key, bodyHash(cfg.dataKey(), body)));
        if (done.isPresent()) {
            res.setStatus(done.get().status());
            res.setContentType("application/json");
            res.setHeader("idempotent-replayed", "true");
            byte[] out = done.get().body().getBytes(StandardCharsets.UTF_8);
            res.setContentLength(out.length);
            res.getOutputStream().write(out);
            return;
        }
        ContentCachingResponseWrapper capture = new ContentCachingResponseWrapper(res);
        chain.doFilter(new Replay(req, body), capture);
        finish(req, scope, key, capture);
    }

    record Done(int status, String body) {}

    /** Deletes expired keys and stale in-flight claims, then claims the key (empty) or reads its stored answer. */
    Optional<Done> claim(String scope, String key, String hash) {
        Sql.on(db, """
                DELETE FROM idempotency_keys WHERE scope = $1 AND key = $2
                         AND (created_at < now() - interval '24 hours' OR (status IS NULL AND created_at < now() - $3::interval))""",
                scope, key, STALE_IN_FLIGHT).update();
        int claimed = Sql.on(db, "INSERT INTO idempotency_keys (scope, key, request_hash) VALUES ($1, $2, $3) ON CONFLICT DO NOTHING", scope, key, hash).update();
        if (claimed == 1) return Optional.empty();
        record Row(String hash, Integer status, String body) {}
        Optional<Row> row = Sql.on(db, "SELECT request_hash, status, body FROM idempotency_keys WHERE scope = $1 AND key = $2", scope, key)
                .query((rs, n) -> new Row(rs.getString(1), rs.getObject(2, Integer.class), rs.getString(3))).optional();
        if (row.isPresent() && !row.get().hash().equals(hash)) throw ApiError.badRequest("idempotency_key_reused");
        if (row.isPresent() && row.get().status() != null && row.get().body() != null) {
            int s = row.get().status();
            return Optional.of(new Done(s >= 100 && s <= 999 ? s : 500, row.get().body()));
        }
        // Still running (or released mid-read): the client should retry shortly.
        throw ApiError.conflict("idempotency_in_progress");
    }

    /** Stores a final answer, or releases the key (and drops the body) when the outcome is not safe to replay. */
    private void finish(HttpServletRequest req, String scope, String key, ContentCachingResponseWrapper res) throws IOException {
        int status = res.getStatus();
        boolean replayable = (status >= 200 && status < 300) || (status >= 400 && status < 500 && status != 401 && status != 403 && status != 429);
        byte[] out = res.getContentAsByteArray();
        if (!replayable || out.length > RESPONSE_LIMIT) {
            db(() -> release(scope, key));
            // rust: the status and headers stay, the body is empty; error_envelope leaves a JSON-typed response alone, and
            // so does ErrorEnvelope. The container's error valve is told to leave this empty error body alone too.
            String type = res.getContentType();
            res.resetBuffer();
            if (type == null || !type.startsWith("application/json")) {
                res.setContentLength(0); // not JSON: the envelope filter writes the body, as error_envelope does
                return;
            }
            HttpServletResponse raw = (HttpServletResponse) res.getResponse();
            raw.setStatus(status);
            raw.setContentType(type);
            raw.setContentLength(0);
            req.setAttribute(ContainerErrorValve.KEEP_EMPTY_BODY, Boolean.TRUE);
            return;
        }
        // rust: an extractor rejection is stored as axum wrote it (plain text), before error_envelope turns it into the envelope.
        String stored = req.getAttribute(malkkeum.api.core.Body.Rejection.ATTRIBUTE) instanceof String text && status >= 400 ? text
                : new String(out, StandardCharsets.UTF_8);
        db(() -> Sql.on(db, "UPDATE idempotency_keys SET status = $3, body = $4 WHERE scope = $1 AND key = $2",
                scope, key, (short) status, stored).update());
        res.copyBodyToResponse();
    }

    private Integer release(String scope, String key) {
        return Sql.on(db, "DELETE FROM idempotency_keys WHERE scope = $1 AND key = $2", scope, key).update();
    }

    /** Retention: keys older than 24 h can never be replayed. Returns rows removed. */
    public static int purge(JdbcClient db) {
        return Sql.on(db, "DELETE FROM idempotency_keys WHERE created_at < now() - interval '24 hours'").update();
    }

    /** A database failure is a 500 envelope with the request id (rust: ApiError::from(sqlx::Error)). */
    private static <T> T db(Supplier<T> f) {
        try {
            return f.get();
        } catch (ApiError e) {
            throw e;
        } catch (RuntimeException e) {
            throw ApiError.internal("idempotency store: " + e.getMessage(), e);
        }
    }

    /** The request with its already-read body offered again to the handler. */
    private static final class Replay extends HttpServletRequestWrapper {
        private final byte[] body;

        Replay(HttpServletRequest req, byte[] body) {
            super(req);
            this.body = body;
        }

        @Override public long getContentLengthLong() { return body.length; }

        @Override public int getContentLength() { return body.length; }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener l) { throw new UnsupportedOperationException("blocking only"); }
            };
        }

        @Override
        public BufferedReader getReader() {
            String enc = getCharacterEncoding();
            return new BufferedReader(new InputStreamReader(getInputStream(), enc == null ? StandardCharsets.UTF_8 : java.nio.charset.Charset.forName(enc)));
        }
    }
}
