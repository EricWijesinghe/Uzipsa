package malkkeum.api.integrations;

import malkkeum.api.core.ApiError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A provider call that did not go through. The message is Rust's Display text (stored in refund_queue.last_error and
 * in payment_failed details). rust: providers.rs::ProviderError and its From for ApiError.
 */
public final class ProviderError extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(ProviderError.class);

    public enum Kind { DECLINED, NOT_CONFIGURED, UPSTREAM, NOT_FOUND }

    private final Kind kind;
    private final String detail;

    private ProviderError(Kind kind, String detail, String display) {
        super(display, null, false, false);
        this.kind = kind;
        this.detail = detail;
    }

    public static ProviderError declined(String m) { return new ProviderError(Kind.DECLINED, m, "declined: " + m); }

    public static ProviderError notConfigured(String what) { return new ProviderError(Kind.NOT_CONFIGURED, what, "provider not configured: " + what); }

    public static ProviderError upstream(String cause) { return new ProviderError(Kind.UPSTREAM, cause, "provider request failed: " + cause); }

    public static ProviderError notFound() { return new ProviderError(Kind.NOT_FOUND, "", "not found"); }

    public Kind kind() { return kind; }

    /** The variant's payload: the decline code, the integration, or the upstream cause. */
    public String detail() { return detail; }

    public boolean is(Kind k) { return kind == k; }

    /** rust: impl From<ProviderError> for ApiError. */
    public ApiError api() {
        return switch (kind) {
            case DECLINED -> ApiError.paymentFailed(detail);
            case NOT_FOUND -> ApiError.notFound();
            case NOT_CONFIGURED -> ApiError.unavailable("provider_not_configured");
            case UPSTREAM -> {
                LOG.warn("provider request failed cause={}", detail);
                yield ApiError.unavailable("provider_unreachable");
            }
        };
    }

    /** The ops outcome of a provider call: declines and not-found are answers, not outages. rust: providers.rs::outcome. */
    public static String outcome(ProviderError e) {
        if (e == null) return null;
        return switch (e.kind) {
            case DECLINED, NOT_FOUND -> null;
            case NOT_CONFIGURED -> "not_configured";
            case UPSTREAM -> "provider_error";
        };
    }
}
