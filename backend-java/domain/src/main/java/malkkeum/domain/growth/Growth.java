package malkkeum.domain.growth;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import malkkeum.domain.pricing.Pricing.PriceBreakdown;
import malkkeum.domain.redact.Redact;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Conversion and retention rules: welcome offer, referral rewards, honest social-proof numbers. Pure functions; the API
 * decides the facts (booking counts, payment state) and passes them in. rust: growth.rs
 */
public final class Growth {
    /** Social-proof counts stay hidden below this, so a tiny number never persuades. */
    public static final long MIN_PROOF_COUNT = 10;
    /** Seats are shown as scarce only when this many or fewer remain. */
    public static final long SCARCE_SEATS = 2;
    private static final long MAX_PERCENT = 50;
    private static final long MAX_AMOUNT = 100_000;
    private static final long PERCENT_BASE = 100;

    private Growth() {}

    public enum DiscountKind {
        @JsonProperty("amount") AMOUNT,
        @JsonProperty("percent") PERCENT
    }

    /** Owner-configured first-booking discount. Off by default. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record WelcomeOffer(@Req boolean enabled, @Req DiscountKind kind, @Req long value) {
        public static WelcomeOffer defaults() { return new WelcomeOffer(false, DiscountKind.AMOUNT, 5_000); }

        public WelcomeOffer withEnabled(boolean on) { return new WelcomeOffer(on, kind, value); }

        public void validate() {
            long max = kind == DiscountKind.AMOUNT ? MAX_AMOUNT : MAX_PERCENT;
            if (value < 1 || value > max) throw DomainError.outOfRange("welcome_value");
        }

        /** Discount for a list price, never more than the price itself. */
        public Won discountFor(Won list) {
            if (!enabled) return Won.ZERO;
            return switch (kind) {
                case AMOUNT -> new Won(value).min(list);
                case PERCENT -> new Won(list.value() * value / PERCENT_BASE).round100().min(list);
            };
        }
    }

    /**
     * The welcome offer applies to the customer's first booking of any status (a cancelled first booking still counts,
     * so cancel-and-rebook can't repeat it) and never on top of a coupon.
     */
    public static boolean welcomeApplies(WelcomeOffer offer, long priorBookings, boolean hasCoupon) {
        return offer.enabled() && priorBookings == 0 && !hasCoupon;
    }

    /** Applies the welcome discount to a server-computed price (the list price stays untouched). */
    public static PriceBreakdown applyWelcome(PriceBreakdown price, WelcomeOffer offer) {
        Won afterMulti = price.listPrice().saturatingSub(price.multiDiscount());
        Won discount = offer.discountFor(afterMulti);
        return new PriceBreakdown(price.listPrice(), price.multiDiscount(), discount, afterMulti.saturatingSub(discount), price.minutes());
    }

    /** {@code amount}: won given to both the friend and the referrer. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record ReferralOffer(@Req boolean enabled, @Req long amount) {
        public static ReferralOffer defaults() { return new ReferralOffer(false, 5_000); }

        public void validate() {
            if (amount < 1 || amount > MAX_AMOUNT) throw DomainError.outOfRange("referral_amount");
        }
    }

    /** Why a referral claim or reward is refused. Thrown; equal by kind. */
    public static final class ReferralError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public enum Kind {
            SELF_REFERRAL("self_referral"),
            ALREADY_BOOKED("referee_already_booked"),
            ALREADY_REWARDED("already_rewarded"),
            NOT_PAID("not_paid");

            private final String code;

            Kind(String code) { this.code = code; }
        }

        private final Kind kind;

        public ReferralError(Kind kind) {
            super(kind.code, null, false, false);
            this.kind = kind;
        }

        public Kind kind() { return kind; }

        public String code() { return kind.code; }

        @Override
        public boolean equals(Object o) { return o instanceof ReferralError e && e.kind == kind; }

        @Override
        public int hashCode() { return kind.hashCode(); }
    }

    /** A friend may claim a code only with their own phone and before any booking exists. */
    public static void checkClaim(String referrerPhone, String friendPhone, long friendBookings) {
        if (referrerPhone.equals(friendPhone)) throw new ReferralError(ReferralError.Kind.SELF_REFERRAL);
        if (friendBookings > 0) throw new ReferralError(ReferralError.Kind.ALREADY_BOOKED);
    }

    /** Rewards fire once, when a friend's booking is completed and paid in full. */
    public static void checkReward(boolean alreadyRewarded, boolean paidInFull) {
        if (alreadyRewarded) throw new ReferralError(ReferralError.Kind.ALREADY_REWARDED);
        if (!paidInFull) throw new ReferralError(ReferralError.Kind.NOT_PAID);
    }

    /** Paid in full: some money came in, and a quoted job's final price (null = unknown) is covered. */
    public static boolean paidInFull(long paid, Long finalPrice) {
        // No known price means we cannot tell it was paid in full: no reward.
        return finalPrice != null && paid > 0 && paid >= finalPrice;
    }

    /**
     * What a booking owes: the quoted final price, else the list price, less every discount taken (a fixed booking's coupon
     * and offers, or the coupon chosen when a payment request is paid). Both nullable.
     */
    public static Optional<Long> owedAmount(Long finalPrice, Long listPrice, long discount) {
        return Optional.ofNullable(finalPrice != null ? finalPrice : listPrice).map(price -> price - discount);
    }

    /** Shows a social-proof count only once it is persuasive. */
    public static Optional<Long> proofCount(long n) { return n >= MIN_PROOF_COUNT ? Optional.of(n) : Optional.empty(); }

    /** "n자리 남음" is shown only when a slot has a real capacity (u32, null = unlimited) and 1..=2 seats are left. */
    public static Optional<Long> seatsLeftToShow(Long capacity, long used) {
        if (capacity == null) return Optional.empty();
        long left = Math.max(capacity - used, 0);
        return left >= 1 && left <= SCARCE_SEATS ? Optional.of(left) : Optional.empty();
    }

    /** Korean-style masking: 김민수 to 김*수, 김민 to 김*, 김 to 김*. Empty gives a generic label. */
    public static String maskName(String name) {
        int[] chars = Text.trim(name).codePoints().toArray();
        if (chars.length == 0) return "고객";
        String first = Character.toString(chars[0]);
        if (chars.length <= 2) return first + "*";
        return first + "*".repeat(chars.length - 2) + Character.toString(chars[chars.length - 1]);
    }

    /**
     * Public review text without contact details: runs of 4+ digits (phone numbers, unit numbers, also written with
     * spaces, dots, dashes, slashes or full-width digits) and any word with an {@code @} and a dot (full-width too) become
     * {@code ***}. Deliberately broad, phones first: a lone 4-digit group may be the end of a phone number, so it is
     * masked. Kept, as no phone has their shape: year-first dates ("2026-11-17"), a year before 년 ("2026년"), a price
     * under 9 digits before 원 ("60000원"; "60000 원" with a space is masked) and booking numbers.
     */
    public static String redactContacts(String text) {
        String noEmails = Redact.maskWords(text, "***", w -> w.contains("@") && w.contains("."));
        return Redact.maskDigitRuns(noEmails, 4, "***", false);
    }
}
