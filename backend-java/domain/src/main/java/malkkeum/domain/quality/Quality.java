package malkkeum.domain.quality;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Partner quality score: rating, completion, on-time check-in, reliability and complaints. Every rate is
 * Bayesian-smoothed toward a prior so a new partner with 1 job is not 0% or 100%. Pure: the API layer aggregates counts
 * from bookings, check-ins, ratings and cases. rust: quality.rs
 */
public final class Quality {
    private static final double SCORE_MAX = 100.0;
    private static final double RATING_MIN = 1.0;
    private static final double RATING_SPAN = 4.0;
    /** Prior mean for a 1-5 rating (smoothed toward this when few ratings exist). */
    private static final double RATING_PRIOR_MEAN = 4.5;
    /** Prior mean for every rate component (completion, on-time, reliability, complaints). */
    private static final double RATE_PRIOR = 0.9;
    /** Pseudo-count: how many observations the prior is worth. */
    private static final double PRIOR_WEIGHT = 5.0;
    private static final double TIP_BELOW = 0.9;
    private static final int MAX_TIPS = 3;
    private static final int MAX_THRESHOLD = 100;

    private Quality() {}

    /**
     * Raw counts (all u32) for one partner over the scoring window (typically the last 90 days). {@code ratingSum} and
     * {@code ratingCount}: sum of 1-5 star ratings and how many were given. {@code cancellationsOrNoShows}: partner-caused
     * (from cases). {@code complaints}: complaint cases opened against the partner.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record QualityInputs(@Req long ratingSum, @Req long ratingCount, @Req long jobsAssigned, @Req long jobsCompleted,
            @Req long checkins, @Req long checkinsOnTime, @Req long cancellationsOrNoShows, @Req long complaints) {
        public static final QualityInputs ZERO = new QualityInputs(0, 0, 0, 0, 0, 0, 0, 0);

        public QualityInputs {
            for (long v : new long[] {ratingSum, ratingCount, jobsAssigned, jobsCompleted, checkins, checkinsOnTime, cancellationsOrNoShows, complaints}) {
                Text.u32("quality_inputs", v);
            }
        }

        /** Rejects counts that cannot happen, so a bad aggregation shows up as an error, not a score. */
        public void validate() {
            boolean ratingOk = ratingSum >= ratingCount && ratingSum <= Math.min(ratingCount * 5, Text.U32_MAX);
            if (!ratingOk) throw DomainError.outOfRange("rating_sum");
            if (jobsCompleted > jobsAssigned || checkinsOnTime > checkins) throw DomainError.outOfRange("quality_counts");
        }
    }

    /** Owner-configurable thresholds (u8) on the 0-100 score: warning notification below, auto-pause of offers below. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record QualityThresholds(@Req int warningBelow, @Req int pauseBelow) {
        public static final QualityThresholds DEFAULT = new QualityThresholds(75, 60);

        public QualityThresholds {
            Text.u8("warning_below", warningBelow);
            Text.u8("pause_below", pauseBelow);
        }

        public void validate() {
            if (pauseBelow > warningBelow || warningBelow > MAX_THRESHOLD) throw DomainError.outOfRange("quality_thresholds");
        }
    }

    @JsonNaming(SnakeCaseStrategy.class)
    public record QualityComponents(@Req double rating, @Req double completion, @Req double onTime, @Req double reliability,
            @Req double complaints) {}

    /** Shrinks an observed rate toward {@code prior} with {@link #PRIOR_WEIGHT} pseudo-observations. */
    private static double smooth(double successes, double total, double prior) {
        return (successes + prior * PRIOR_WEIGHT) / (total + PRIOR_WEIGHT);
    }

    /** Normalised 0..=1 component values. */
    public static QualityComponents components(QualityInputs i) {
        double ratingAvg = smooth(i.ratingSum(), i.ratingCount(), RATING_PRIOR_MEAN);
        double rating = Math.clamp((ratingAvg - RATING_MIN) / RATING_SPAN, 0.0, 1.0);
        double completion = smooth(i.jobsCompleted(), i.jobsAssigned(), RATE_PRIOR);
        double onTime = smooth(i.checkinsOnTime(), i.checkins(), RATE_PRIOR);
        double bad = i.cancellationsOrNoShows();
        double reliability = smooth((double) i.jobsAssigned() - bad, i.jobsAssigned(), RATE_PRIOR);
        double complaintFree = smooth((double) i.jobsCompleted() - (double) i.complaints(), i.jobsCompleted(), RATE_PRIOR);
        return new QualityComponents(rating, completion, onTime, Math.clamp(reliability, 0.0, 1.0), Math.clamp(complaintFree, 0.0, 1.0));
    }

    /** Rust {@code f64::round}: half away from zero (Math.round rounds half up, which differs below zero). */
    private static double roundHalfAway(double x) {
        double a = Math.abs(x);
        double r = Math.floor(a);
        if (a - r >= 0.5) r += 1;
        return Math.copySign(r, x);
    }

    /** Weighted 0-100 score (u8), rounded to the nearest integer. */
    public static int score(QualityInputs i) {
        QualityComponents c = components(i);
        double weighted = c.rating() * 0.35 + c.completion() * 0.20 + c.onTime() * 0.20 + c.reliability() * 0.15 + c.complaints() * 0.10;
        return (int) Math.clamp(roundHalfAway(weighted * SCORE_MAX), 0.0, SCORE_MAX);
    }

    public enum QualityStatus {
        @JsonProperty("ok") OK,
        @JsonProperty("warning") WARNING,
        /** Auto-paused from new job offers. */
        @JsonProperty("paused") PAUSED,
        /** Score is below the pause floor but the owner lifted the pause. */
        @JsonProperty("overridden_by_owner") OVERRIDDEN_BY_OWNER
    }

    /** Owner decision that lifts an auto-pause. Stored per partner. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record OwnerOverride(@Req boolean liftPause) {
        public static final OwnerOverride NONE = new OwnerOverride(false);
    }

    /**
     * Status for a score. The pause floor wins over the warning band; an owner override only changes a paused partner
     * into OVERRIDDEN_BY_OWNER, it never hides a warning.
     */
    public static QualityStatus status(int score, QualityThresholds t, OwnerOverride owner) {
        if (score < t.pauseBelow()) return owner.liftPause() ? QualityStatus.OVERRIDDEN_BY_OWNER : QualityStatus.PAUSED;
        return score < t.warningBelow() ? QualityStatus.WARNING : QualityStatus.OK;
    }

    /** Only partners that are not auto-paused get new job offers. */
    public static boolean canReceiveOffers(QualityStatus status) { return status != QualityStatus.PAUSED; }

    /**
     * True when a partner has just dropped into the warning band (or pause), so a notification is due exactly once per
     * transition instead of on every recalculation. {@code previous} null = no earlier status.
     */
    public static boolean shouldNotifyWarning(QualityStatus previous, QualityStatus current) {
        boolean wasBad = previous == QualityStatus.WARNING || previous == QualityStatus.PAUSED;
        return (current == QualityStatus.WARNING || current == QualityStatus.PAUSED) && !wasBad;
    }

    public enum QualityTip {
        @JsonProperty("improve_rating") IMPROVE_RATING,
        @JsonProperty("complete_assigned_jobs") COMPLETE_ASSIGNED_JOBS,
        @JsonProperty("check_in_on_time") CHECK_IN_ON_TIME,
        @JsonProperty("avoid_cancellations") AVOID_CANCELLATIONS,
        @JsonProperty("reduce_complaints") REDUCE_COMPLAINTS
    }

    private record Ranked(double value, QualityTip tip) {}

    /** Up to three tips, weakest component first (stable on ties), for components below 0.9. */
    public static List<QualityTip> tips(QualityComponents c) {
        Ranked[] ranked = {
            new Ranked(c.rating(), QualityTip.IMPROVE_RATING),
            new Ranked(c.completion(), QualityTip.COMPLETE_ASSIGNED_JOBS),
            new Ranked(c.onTime(), QualityTip.CHECK_IN_ON_TIME),
            new Ranked(c.reliability(), QualityTip.AVOID_CANCELLATIONS),
            new Ranked(c.complaints(), QualityTip.REDUCE_COMPLAINTS),
        };
        Arrays.sort(ranked, Comparator.comparingDouble(Ranked::value));
        return Arrays.stream(ranked).filter(r -> r.value() < TIP_BELOW).limit(MAX_TIPS).map(Ranked::tip).toList();
    }
}
