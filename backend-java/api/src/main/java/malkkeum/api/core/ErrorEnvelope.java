package malkkeum.api.core;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rewrites non-JSON error responses (unknown route, bad method, rejected body, container errors) into
 * {@code {"error":{"code":…}}} without a request id, as rust: contract.rs::error_envelope does.
 * {@code sendError} is captured instead of reaching Tomcat, so no container error page or /error dispatch ever runs.
 */
public final class ErrorEnvelope extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(ErrorEnvelope.class);

    /** rust: contract.rs::framework_code. */
    static String frameworkCode(int status) {
        return switch (status) {
            case 400 -> "bad_request";
            case 404 -> "not_found";
            case 405 -> "method_not_allowed";
            case 408 -> "timeout";
            case 413 -> "payload_too_large";
            case 415 -> "unsupported_media_type";
            case 422 -> "invalid_body";
            case 429 -> "rate_limited";
            default -> status >= 500 ? "internal" : "bad_request";
        };
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Capture wrapped = new Capture(res);
        try {
            chain.doFilter(req, wrapped);
        } catch (Exception ex) {
            // Anything a handler or inner filter did not turn into an ApiError: 500, internals only in the log.
            LOG.error("request failed", ex);
            if (res.isCommitted()) return;
            res.resetBuffer();
            Http.write(res, 500, ApiError.internal("unhandled", ex).body(RequestId.current()));
            return;
        }
        int status = wrapped.getStatus();
        String type = res.getContentType();
        boolean isJson = type != null && type.startsWith("application/json");
        if (status < 400 || (isJson && !wrapped.errorSent) || res.isCommitted()) return;
        // shortcut: a non-JSON error body that already committed (over the 8 KiB buffer) passes through; buffer the body when one exists.
        res.resetBuffer();
        res.setContentLengthLong(-1);
        Http.write(res, status, Map.of("error", Map.of("code", frameworkCode(status))));
    }

    /** Records sendError as a plain status so the envelope above writes the body. */
    private static final class Capture extends HttpServletResponseWrapper {
        boolean errorSent;

        Capture(HttpServletResponse res) { super(res); }

        @Override public void sendError(int sc) { sendError(sc, null); }

        @Override public void sendError(int sc, String msg) {
            errorSent = true;
            setStatus(sc);
        }
    }
}
