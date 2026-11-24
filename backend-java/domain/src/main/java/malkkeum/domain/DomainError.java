package malkkeum.domain;

import java.util.Objects;

/**
 * Every rule violation has a stable machine code so apps can localize the message. Thrown where Rust returns
 * {@code Err(DomainError)}; equal when kind and payload are equal. rust: error.rs
 */
public final class DomainError extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Kind {
        STUDIO_TOO_LARGE("studio_too_large"),
        DATE_OUT_OF_RANGE("date_out_of_range"),
        INVALID_SLOT("invalid_slot"),
        SLOT_FULL("slot_full"),
        INVALID_UNIT("invalid_unit"),
        COUPON_EXPIRED("coupon_expired"),
        COUPON_USED("coupon_used"),
        COUPON_WRONG_SERVICE("coupon_wrong_service"),
        INVALID_TRANSITION("invalid_transition"),
        CANCELLATION_WINDOW_CLOSED("cancellation_window_closed"),
        TIP_NOT_ALLOWED("tip_not_allowed"),
        OFFER_EXPIRED("offer_expired"),
        TRAINING_INCOMPLETE("training_incomplete"),
        OUT_OF_RANGE("out_of_range");

        private final String code;

        Kind(String code) { this.code = code; }

        public String code() { return code; }
    }

    private final Kind kind;
    /** StudioTooLarge's {@code max} or DateOutOfRange's {@code max_days}; 0 otherwise. */
    private final long limit;
    /** OutOfRange's field name; null otherwise. */
    private final String what;

    private DomainError(Kind kind, long limit, String what, String message) {
        super(message, null, false, false); // control flow, not a crash: no stack trace
        this.kind = kind;
        this.limit = limit;
        this.what = what;
    }

    private static DomainError of(Kind kind, String message) { return new DomainError(kind, 0, null, message); }

    public static DomainError studioTooLarge(int max) {
        return new DomainError(Kind.STUDIO_TOO_LARGE, max, null, "studio cleaning requires an address of at most " + max + " pyeong");
    }

    public static DomainError dateOutOfRange(long maxDays) {
        return new DomainError(Kind.DATE_OUT_OF_RANGE, maxDays, null, "visit date must be between tomorrow and " + maxDays + " days ahead");
    }

    public static DomainError invalidSlot() { return of(Kind.INVALID_SLOT, "time slot is not offered for this service"); }
    public static DomainError slotFull() { return of(Kind.SLOT_FULL, "time slot is full"); }
    public static DomainError invalidUnit() { return of(Kind.INVALID_UNIT, "unit option index is invalid"); }
    public static DomainError couponExpired() { return of(Kind.COUPON_EXPIRED, "coupon is expired"); }
    public static DomainError couponUsed() { return of(Kind.COUPON_USED, "coupon was already used"); }
    public static DomainError couponWrongService() { return of(Kind.COUPON_WRONG_SERVICE, "coupon does not apply to this service"); }
    public static DomainError invalidTransition() { return of(Kind.INVALID_TRANSITION, "status transition is not allowed"); }
    public static DomainError cancellationWindowClosed() { return of(Kind.CANCELLATION_WINDOW_CLOSED, "booking can no longer be cancelled for free"); }
    public static DomainError tipNotAllowed() { return of(Kind.TIP_NOT_ALLOWED, "tip is not allowed for this booking"); }
    public static DomainError offerExpired() { return of(Kind.OFFER_EXPIRED, "the slot offer has expired"); }
    public static DomainError trainingIncomplete() { return of(Kind.TRAINING_INCOMPLETE, "training modules are not complete"); }

    public static DomainError outOfRange(String what) {
        return new DomainError(Kind.OUT_OF_RANGE, 0, Objects.requireNonNull(what), "value out of range: " + what);
    }

    public Kind kind() { return kind; }

    /** Stable code for API responses and i18n keys. */
    public String code() { return kind.code(); }

    public long limit() { return limit; }

    public String what() { return what; }

    @Override
    public boolean equals(Object o) {
        return o instanceof DomainError e && e.kind == kind && e.limit == limit && Objects.equals(e.what, what);
    }

    @Override
    public int hashCode() { return Objects.hash(kind, limit, what); }
}
