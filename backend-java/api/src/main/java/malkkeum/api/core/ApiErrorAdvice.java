package malkkeum.api.core;

import jakarta.servlet.http.HttpServletRequest;
import malkkeum.domain.DomainError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** rust: error.rs::IntoResponse for ApiError, plus the sqlx error mapping (RowNotFound → 404, unique violation → 409). */
@RestControllerAdvice
public class ApiErrorAdvice {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrorAdvice.class);

    private final RouteTable routes;

    public ApiErrorAdvice(RouteTable routes) { this.routes = routes; }

    @ExceptionHandler(ApiError.class)
    public ResponseEntity<byte[]> apiError(ApiError e) {
        if (e.status() >= 500) LOG.error("request failed: {}", e.getMessage(), e.getCause());
        return Http.json(e.status(), e.body(RequestId.current()));
    }

    @ExceptionHandler(DomainError.class)
    public ResponseEntity<byte[]> domain(DomainError e) { return apiError(ApiError.domain(e)); }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    public ResponseEntity<byte[]> rowNotFound() { return apiError(ApiError.notFound()); }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<byte[]> duplicate() { return apiError(ApiError.conflict("duplicate")); }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<byte[]> other(Exception e, HttpServletRequest req) {
        // Framework failures (404 route, 405, 415, …): status and headers only; ErrorEnvelope writes the body, without a request id.
        if (e instanceof Body.Rejection r) req.setAttribute(Body.Rejection.ATTRIBUTE, r.text());
        if (e instanceof ErrorResponse er) {
            HttpHeaders headers = new HttpHeaders();
            headers.putAll(er.getHeaders());
            headers.remove(HttpHeaders.ALLOW);
            // An extractor rejection (Query/Json, raised as ResponseStatusException) carries no allow, except a body over the limit.
            // The router's 12 MiB layer is the exception: its 413 keeps allow. The extractor's own limit (Body.EXTRACTOR_LIMIT) does not.
            boolean extractor = e instanceof org.springframework.web.server.ResponseStatusException rse
                    && (er.getStatusCode().value() != 413 || Body.EXTRACTOR_LIMIT.equals(rse.getReason()));
            String allow = extractor ? null : routes.allow(req.getRequestURI());
            if (allow != null) headers.set("allow", allow);
            return ResponseEntity.status(er.getStatusCode()).headers(headers).build();
        }
        return apiError(ApiError.internal(e.toString(), e));
    }
}
