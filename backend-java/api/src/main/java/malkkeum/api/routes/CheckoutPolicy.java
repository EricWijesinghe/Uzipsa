package malkkeum.api.routes;

import java.util.UUID;
import malkkeum.api.core.ApiError;

/**
 * Pure settle policy for checkouts: given the checkout and what the provider says, what happens next. No I/O here;
 * {@link CheckoutRoutes} carries the decision out. rust: routes/checkout_policy.rs.
 */
public final class CheckoutPolicy {
    private CheckoutPolicy() {}

    /**
     * What the provider and the checkout say. {@code providerStatus} is null when the provider has no such payment;
     * {@code amountOk}: provider amount, currency and status all match; {@code paidByThis}: the provider payment is the one
     * already recorded on this checkout.
     */
    public record Recovery(String status, boolean expired, String providerStatus, boolean amountOk, boolean paidByThis) {}

    public enum Action {
        /** Leave the checkout as it is. */
        NOTHING,
        /** Paid in time: book it. */
        FULFIL,
        /** Paid after expiry: book it if the slot still exists, otherwise refund and mark 'refunded'. */
        FULFIL_LATE,
        /** Paid for a different amount: refund it, mark failed. */
        REFUND_MISMATCH,
        /** Paid on a checkout that can no longer use it (closed, or already paid by another payment): refund it. */
        REFUND_CLOSED,
        /** Virtual account issued: wait for the deposit. */
        MARK_AWAITING_DEPOSIT,
        /** Open, past expiry, never paid: close it. */
        MARK_EXPIRED
    }

    static boolean isOpenDeposit(String status) { return status.equals("pending") || status.equals("awaiting_deposit"); }

    /** Money moves only for PAID payments; everything else is a status move or nothing. */
    public static Action decide(Recovery r) {
        if ("PAID".equals(r.providerStatus())) return decidePaid(r);
        if ("VIRTUAL_ACCOUNT_ISSUED".equals(r.providerStatus())) return isOpenDeposit(r.status()) ? Action.MARK_AWAITING_DEPOSIT : Action.NOTHING;
        if (r.status().equals("pending") && r.expired()) return Action.MARK_EXPIRED;
        return Action.NOTHING;
    }

    private static Action decidePaid(Recovery r) {
        if (r.status().equals("paid")) return r.paidByThis() ? Action.NOTHING : Action.REFUND_CLOSED;
        if (!r.amountOk()) return Action.REFUND_MISMATCH;
        return switch (r.status()) {
            case "pending", "awaiting_deposit" -> r.expired() ? Action.FULFIL_LATE : Action.FULFIL;
            case "expired" -> Action.FULFIL_LATE;
            default -> Action.REFUND_CLOSED;
        };
    }

    /**
     * Reason stored with a refund: the stable error code of whatever stopped the booking. Conflict, BadRequest, Domain
     * and PriceChanged carry their code (400, 409 and 422 ApiErrors); anything else is fulfil_failed.
     */
    public static String refundReason(RuntimeException e) {
        if (e instanceof ApiError a && (a.status() == 400 || a.status() == 409 || a.status() == 422)) return a.code();
        return "fulfil_failed";
    }

    /** How a payment id relates to a checkout: bound (stored and refunded under {@code id}) or foreign (null). */
    public record Binding(String id) {
        public boolean foreign() { return id == null; }
    }

    /**
     * One Toss payment backs exactly one checkout: the app pays with the checkout id as the orderId. Dev fakes
     * ({@code dev:<kind>}) have no payer, so they are bound to the checkout that settles them ({@code dev:<kind>:<checkout>}).
     */
    public static Binding bind(UUID checkout, String paymentId) {
        String own = checkout.toString();
        if (paymentId.equals(own)) return new Binding(own);
        if (!paymentId.startsWith("dev:")) return new Binding(null);
        String rest = paymentId.substring(4);
        int colon = rest.indexOf(':');
        if (colon < 0) return new Binding(paymentId + ":" + own);
        return rest.substring(colon + 1).equals(own) ? new Binding(paymentId) : new Binding(null);
    }

    /** The id the dev fakes answer for a bound dev id ({@code dev:<kind>:<checkout>} -> {@code dev:<kind>}). */
    public static String devLookup(String paymentId) {
        int colon = paymentId.lastIndexOf(':');
        if (colon >= 0 && paymentId.substring(0, colon).startsWith("dev:")) return paymentId.substring(0, colon);
        return paymentId;
    }
}
