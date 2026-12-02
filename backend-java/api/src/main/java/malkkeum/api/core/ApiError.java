package malkkeum.api.core;

import java.util.Map;
import java.util.TreeMap;
import malkkeum.domain.DomainError;

/**
 * Every API failure. Responses carry a stable {@code code} the apps translate; internal details are logged, never returned.
 * rust: error.rs::ApiError (status/code table in status_and_code).
 */
public final class ApiError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final int status;
    private final String code;
    /** price_changed only: fields copied into the error object. */
    private final transient Map<String, Object> extra;

    private ApiError(int status, String code, Map<String, Object> extra, String detail, Throwable cause) {
        super(detail, cause);
        this.status = status;
        this.code = code;
        this.extra = extra;
    }

    private static ApiError of(int status, String code) { return new ApiError(status, code, Map.of(), code, null); }

    public static ApiError unauthorized() { return of(401, "unauthorized"); }
    public static ApiError unauthorized(String code) { return of(401, code); }
    public static ApiError forbidden() { return of(403, "forbidden"); }
    public static ApiError notFound() { return of(404, "not_found"); }
    public static ApiError conflict(String code) { return of(409, code); }
    /** A 409 that also carries the current state (team progress), so an offline client can reconcile without a refetch. */
    public static ApiError conflict(String code, Map<String, Object> current) { return new ApiError(409, code, current, code, null); }
    public static ApiError priceChanged(Map<String, Object> current) { return new ApiError(409, "price_changed", current, "price changed", null); }
    public static ApiError badRequest(String code) { return of(400, code); }
    public static ApiError rateLimited() { return of(429, "rate_limited"); }
    public static ApiError stepUpRequired() { return of(403, "stepup_required"); }
    public static ApiError setupCodeExpired() { return of(410, "setup_code_expired"); }
    public static ApiError quota(String code) { return of(429, code); }
    public static ApiError paymentFailed(String detail) { return new ApiError(402, "payment_failed", Map.of(), detail, null); }
    public static ApiError unavailable(String code) { return of(503, code); }
    public static ApiError internal(String detail, Throwable cause) { return new ApiError(500, "internal", Map.of(), detail, cause); }

    /** rust: error.rs ApiError::Domain — the four state conflicts are 409, every other rule violation 422. */
    public static ApiError domain(DomainError e) {
        int status = switch (e.kind()) {
            case SLOT_FULL, COUPON_USED, INVALID_TRANSITION, CANCELLATION_WINDOW_CLOSED -> 409;
            default -> 422;
        };
        return new ApiError(status, e.code(), Map.of(), e.getMessage(), e);
    }

    public int status() { return status; }
    public String code() { return code; }

    /** {"error":{"code":…, [price_changed fields], "request_id":…}}; the id is set when called inside a request. */
    public Map<String, Object> body(String requestId) {
        Map<String, Object> error = new TreeMap<>();
        error.put("code", code);
        error.putAll(extra);
        if (requestId != null) error.put("request_id", requestId);
        return Map.of("error", error);
    }
}
