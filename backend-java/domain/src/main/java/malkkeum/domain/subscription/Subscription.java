package malkkeum.domain.subscription;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.Text;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Regular cleaning subscriptions: visit schedule, per-visit price, charge retry policy, MRR and churn. Pure and
 * deterministic. Money is integer won; dates are KST calendar dates chosen by the caller. rust: subscription.rs
 */
public final class Subscription {
    /** Visits are generated this many days ahead of "today". */
    public static final long HORIZON_DAYS = 28;
    /** The owner's discount cannot exceed this, so a subscription never sells below cost by accident. */
    public static final int MAX_DISCOUNT_PERCENT = 30;
    /** Consecutive declined charges before the subscription is paused for payment. */
    public static final long PAUSE_AFTER_FAILURES = 3;
    /** Hours between charge attempts for the same visit while the subscription is not paused. */
    public static final long RETRY_AFTER_HOURS = 6;
    private static final int WEEK_DAYS = 7;
    private static final long WEEKS_PER_YEAR = 52;
    private static final long MONTHS = 12;

    private Subscription() {}

    public enum Cadence {
        @JsonProperty("weekly") WEEKLY,
        @JsonProperty("biweekly") BIWEEKLY,
        @JsonProperty("every4_weeks") EVERY4_WEEKS;

        public long weeks() {
            return switch (this) {
                case WEEKLY -> 1;
                case BIWEEKLY -> 2;
                case EVERY4_WEEKS -> 4;
            };
        }

        /** The customer-facing cadence in weeks: only 1, 2 and 4 are offered. */
        public static Cadence fromWeeks(long weeks) {
            if (weeks == 1) return WEEKLY;
            if (weeks == 2) return BIWEEKLY;
            if (weeks == 4) return EVERY4_WEEKS;
            throw DomainError.outOfRange("cadence_weeks");
        }
    }

    /** The owner's subscription settings (setting key {@code subscription_policy}). {@code discountPercent} (u8) is serde-default 0. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record Policy(int discountPercent) {
        public static final Policy DEFAULT = new Policy(0);

        public Policy { Text.u8("discount_percent", discountPercent); }

        public void validate() {
            if (discountPercent > MAX_DISCOUNT_PERCENT) throw DomainError.outOfRange("discount_percent");
        }
    }

    /** Weekday from the 0 = Monday convention (u8) the partner prefs and the apps use. */
    public static DayOfWeek weekdayFromIndex(int index) {
        if (index < 0 || index > 6) throw DomainError.outOfRange("weekday");
        return DayOfWeek.of(index + 1);
    }

    /** The first {@code weekday} on or after {@code earliest} (at most six days later). */
    public static LocalDate firstVisit(LocalDate earliest, DayOfWeek weekday) {
        return earliest.plusDays(Math.floorMod(weekday.getValue() - earliest.getDayOfWeek().getValue(), WEEK_DAYS));
    }

    /** Visit dates of a subscription anchored at {@code anchor}, inside {@code [from, until]}, in order. */
    public static List<LocalDate> visitDates(LocalDate anchor, Cadence cadence, LocalDate from, LocalDate until) {
        long step = cadence.weeks() * WEEK_DAYS;
        LocalDate date = anchor;
        if (from.isAfter(anchor)) {
            long periods = Math.ceilDiv(ChronoUnit.DAYS.between(anchor, from), step); // positive, so ceiling is exact
            date = anchor.plusDays(periods * step);
        }
        List<LocalDate> out = new ArrayList<>();
        while (!date.isAfter(until)) {
            out.add(date);
            date = date.plusDays(step);
        }
        return List.copyOf(out);
    }

    /** Per-visit price after the owner's discount. Rounds the discount down to the won. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record VisitPrice(long discount, long total) {}

    public static VisitPrice visitPrice(long list, int discountPercent) {
        if (discountPercent < 0 || discountPercent > MAX_DISCOUNT_PERCENT) throw DomainError.outOfRange("discount_percent");
        long l = Math.max(list, 0);
        long discount = l * discountPercent / 100;
        return new VisitPrice(discount, l - discount);
    }

    /** Monthly recurring revenue of one subscription: per-visit price times visits per month (52 / 12 / weeks), rounded. */
    public static long monthlyEquivalent(long perVisit, Cadence cadence) {
        long num = Math.max(perVisit, 0) * WEEKS_PER_YEAR;
        long den = MONTHS * cadence.weeks();
        return (num + den / 2) / den;
    }

    /**
     * Days (u32) a subscription was live inside {@code [monthStart, monthEnd]}. {@code ended} is the last live day
     * (inclusive), null while still active.
     */
    public static long activeDays(LocalDate started, LocalDate ended, LocalDate monthStart, LocalDate monthEnd) {
        LocalDate from = started.isAfter(monthStart) ? started : monthStart;
        LocalDate to = ended == null || ended.isAfter(monthEnd) ? monthEnd : ended;
        return to.isBefore(from) ? 0 : ChronoUnit.DAYS.between(from, to) + 1;
    }

    /** Share of a monthly amount for {@code activeDays} of {@code daysInMonth} (both u32), rounded half up to the won. */
    public static long prorate(long monthly, long activeDays, long daysInMonth) {
        if (daysInMonth == 0) return 0;
        long days = Math.min(activeDays, daysInMonth);
        return (2 * monthly * days + daysInMonth) / (2 * daysInMonth);
    }

    /** What to do after a declined charge. */
    public sealed interface Retry {
        record After(long hours) implements Retry {}

        record Pause() implements Retry {}
    }

    /** {@code consecutiveFailures} (u32) counts declines since the last successful charge, including the one just seen. */
    public static Retry afterFailure(long consecutiveFailures) {
        return consecutiveFailures >= PAUSE_AFTER_FAILURES ? new Retry.Pause() : new Retry.After(RETRY_AFTER_HOURS);
    }

    /** Churn in basis points: subscriptions cancelled in the period over those active at its start (both u32). Empty without a base. */
    public static Optional<Long> churnBps(long activeAtStart, long cancelledInPeriod) {
        return activeAtStart == 0 ? Optional.empty() : Optional.of(cancelledInPeriod * 10_000 / activeAtStart);
    }
}
