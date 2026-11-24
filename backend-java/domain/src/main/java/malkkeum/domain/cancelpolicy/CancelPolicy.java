package malkkeum.domain.cancelpolicy;

import com.fasterxml.jackson.annotation.JsonValue;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.domain.CodeError;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

/**
 * Cancellation and reschedule fee policy. Owner-configurable; the built-in default keeps the original rule (free until 2
 * calendar days before the visit, later cancels go to staff). Days are KST calendar days between today and the visit
 * date. {@code tiers}: strictly descending {@code min_days}; the first tier whose {@code min_days} is reached wins, none
 * reached = closed. {@code minFee}: floor for any fee above 0 won (capped at what was paid). Reschedule is self-serve
 * while {@code days_before >= reschedule_min_days}. rust: cancel_policy.rs
 */
@JsonNaming(SnakeCaseStrategy.class)
public record CancelPolicy(@Req List<Tier> tiers, @Req long minFee, @Req long rescheduleMinDays) {
    /** Built-in default. Also read by {@code scripts/build_legal.py} so the terms page uses the same numbers. */
    public static final String DEFAULT_JSON = resource("cancel_policy_default.json");
    public static final int MAX_TIERS = 10;
    /** Rank of "closed" (no self-serve cancel): the most severe outcome, above any percent. */
    private static final int CLOSED_RANK = 101;
    private static final int MAX_RESCHEDULE_DAYS = 30;
    private static final int FULL_PERCENT = 100;
    private static final String INVALID = "invalid_policy";

    public CancelPolicy {
        tiers = List.copyOf(tiers);
    }

    /** Applies when {@code days_before >= min_days}. {@code percent} (u8): null means closed (staff only). */
    @JsonNaming(SnakeCaseStrategy.class)
    public record Tier(@Req long minDays, Integer percent) {
        public Tier {
            if (percent != null) Text.u8("percent", percent);
        }
    }

    /** Free, a percent fee, or closed (the customer cannot cancel in-app). JSON as serde's externally tagged enum. */
    public sealed interface Outcome {
        Outcome FREE = new Free();
        Outcome CLOSED = new Closed();

        record Free() implements Outcome {
            @JsonValue
            public String json() { return "Free"; }
        }

        record Fee(int percent) implements Outcome {
            @JsonValue
            public Map<String, Object> json() { return Map.of("Fee", Map.of("percent", percent)); }
        }

        /** Customer cannot cancel in-app; the consultation team handles it. */
        record Closed() implements Outcome {
            @JsonValue
            public String json() { return "Closed"; }
        }
    }

    /** What a cancellation would cost now. {@code fee} and {@code refund} are 0 and {@code paid} only when the outcome is not closed. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record Quote(Outcome outcome, long paid, long fee, long refund) {}

    private static int rank(Integer percent) { return percent == null ? CLOSED_RANK : percent; }

    /** Checks shape and monotonicity: the closer to the visit, the higher (or equal) the penalty. Throws "invalid_policy". */
    public void validate() {
        if (tiers.isEmpty() || tiers.size() > MAX_TIERS) throw new CodeError(INVALID);
        if (minFee < 0 || rescheduleMinDays < 0 || rescheduleMinDays > MAX_RESCHEDULE_DAYS) throw new CodeError(INVALID);
        if (tiers.stream().anyMatch(t -> t.percent() != null && t.percent() > FULL_PERCENT)) throw new CodeError(INVALID);
        for (int i = 1; i < tiers.size(); i++) {
            Tier earlier = tiers.get(i - 1);
            Tier later = tiers.get(i);
            if (later.minDays() >= earlier.minDays() || rank(later.percent()) < rank(earlier.percent())) throw new CodeError(INVALID);
        }
    }

    public Outcome outcome(long daysBefore) {
        Integer percent = tiers.stream().filter(t -> daysBefore >= t.minDays()).findFirst().map(Tier::percent).orElse(null);
        if (percent == null) return Outcome.CLOSED;
        return percent == 0 ? Outcome.FREE : new Outcome.Fee(percent);
    }

    /** Fee and refund for cancelling {@code paid} won, {@code daysBefore} days ahead. Empty when closed. */
    public Optional<Quote> quote(long daysBefore, long paid) {
        long p = Math.max(paid, 0);
        Outcome outcome = outcome(daysBefore);
        if (outcome instanceof Outcome.Closed) return Optional.empty();
        long fee = outcome instanceof Outcome.Fee f ? Math.min(Math.max(p * f.percent() / FULL_PERCENT, minFee), p) : 0;
        return Optional.of(new Quote(outcome, p, fee, p - fee));
    }

    public boolean rescheduleAllowed(long daysBefore) { return daysBefore >= rescheduleMinDays; }

    /** The built-in policy ({@link #DEFAULT_JSON}). */
    public static CancelPolicy defaults() {
        return JsonMapper.builder().build().readValue(DEFAULT_JSON, CancelPolicy.class);
    }

    private static String resource(String name) {
        try (InputStream in = CancelPolicy.class.getResourceAsStream(name)) {
            if (in == null) throw new IllegalStateException("missing resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
