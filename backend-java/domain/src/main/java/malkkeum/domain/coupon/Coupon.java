package malkkeum.domain.coupon;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Req;
import malkkeum.domain.Won;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** A discount coupon. {@code serviceCode} null = any service. rust: coupon.rs */
@JsonNaming(SnakeCaseStrategy.class)
public record Coupon(@Req Won amount, String serviceCode, @Req Instant issuedAt, @Req Instant expiresAt, @Req boolean used) {
    /** Spec rule 5: every coupon lives 14 days from issue. */
    public static final long COUPON_LIFETIME_DAYS = 14;
    /** Most coupons one sign-up may receive. */
    public static final int MAX_WELCOME_COUPONS = 3;
    /** Most won one sign-up may receive across all its welcome coupons (also the largest single coupon). */
    public static final long MAX_WELCOME_TOTAL = 50_000;
    private static final long DEFAULT_WELCOME_AMOUNT = 15_000;

    public static Coupon issue(Won amount, String serviceCode, Instant now) {
        return new Coupon(amount, serviceCode, now, now.plus(Duration.ofDays(COUPON_LIFETIME_DAYS)), false);
    }

    public Coupon withUsed(boolean u) { return new Coupon(amount, serviceCode, issuedAt, expiresAt, u); }

    public void check(String forService, Instant now) {
        if (used) throw DomainError.couponUsed();
        if (!now.isBefore(expiresAt)) throw DomainError.couponExpired();
        if (serviceCode != null && !serviceCode.equals(forService)) throw DomainError.couponWrongService();
    }

    /** Discount is capped at the price so a total never goes negative. */
    public Won discountFor(Won price, String forService, Instant now) {
        check(forService, now);
        return amount.min(price);
    }

    /** One coupon of the welcome pack. {@code serviceCode} null = any service (serde default). */
    @JsonNaming(SnakeCaseStrategy.class)
    public record WelcomeCoupon(@Req Won amount, String serviceCode) {}

    /** Owner-configured coupons issued once per account at sign-up (setting {@code welcome_pack}). Empty switches it off. JSON: the bare list. */
    public record WelcomePack(@JsonValue List<WelcomeCoupon> coupons) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public WelcomePack {
            coupons = List.copyOf(coupons);
        }

        /** One "first cleaning" coupon for any service. */
        public static WelcomePack defaults() { return new WelcomePack(List.of(new WelcomeCoupon(new Won(DEFAULT_WELCOME_AMOUNT), null))); }

        /** Amounts are whole 100-won steps within bounds; the caller checks service codes against the catalogue. */
        public void validate() {
            if (coupons.size() > MAX_WELCOME_COUPONS) throw DomainError.outOfRange("welcome_pack");
            boolean ok = coupons.stream().allMatch(c -> c.amount().value() >= 1 && c.amount().value() <= MAX_WELCOME_TOTAL
                    && c.amount().round100().equals(c.amount()));
            if (!ok) throw DomainError.outOfRange("welcome_amount");
            if (coupons.stream().mapToLong(c -> c.amount().value()).sum() > MAX_WELCOME_TOTAL) throw DomainError.outOfRange("welcome_total");
        }

        /**
         * The coupons one sign-up receives. Capped here too (count and total), so a setting stored before the caps, or
         * edited by hand, can never issue more than one pack's worth.
         */
        public List<Coupon> issue(Instant now) {
            List<Coupon> out = new ArrayList<>();
            long total = 0;
            for (WelcomeCoupon c : coupons.stream().filter(c -> c.amount().value() > 0).limit(MAX_WELCOME_COUPONS).toList()) {
                total += c.amount().value();
                if (total > MAX_WELCOME_TOTAL) break;
                out.add(Coupon.issue(c.amount(), c.serviceCode(), now));
            }
            return List.copyOf(out);
        }
    }
}
