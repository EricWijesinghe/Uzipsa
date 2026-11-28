package malkkeum.domain.points;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Req;
import malkkeum.domain.Won;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Malkkeum points: a loyalty programme, NOT stored value. There is no cash top-up, so points are never prepaid e-money
 * (선불전자지급수단). See docs/finance-tax.md. Pure functions: the API passes the ledger facts and "now" in, gets amounts
 * out. rust: points.rs
 */
public final class Points {
    public static final long DEFAULT_EXPIRY_DAYS = 365;
    public static final long DEFAULT_NOTIFY_DAYS = 30;
    private static final long MAX_EARN_BPS = 1_000;
    private static final long MAX_EXPIRY_DAYS = 1_825;
    private static final long MAX_USE_BPS = 10_000;
    private static final long MAX_GRANT = 100_000;

    private Points() {}

    /**
     * Owner-configured programme. Off by default; amounts are whole points (1 point = 1 won). {@code earnBps}: cashback on
     * cash actually paid for a completed booking. {@code maxUseBps}: largest share of a booking total points may cover.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record PointsPolicy(@Req boolean enabled, @Req long earnBps, @Req long welcomePoints, @Req long referralPoints,
            @Req long expiryDays, @Req long notifyDays, @Req long maxUseBps) {
        public static PointsPolicy defaults() {
            return new PointsPolicy(false, 100, 3_000, 3_000, DEFAULT_EXPIRY_DAYS, DEFAULT_NOTIFY_DAYS, MAX_USE_BPS);
        }

        public PointsPolicy withEarnBps(long v) { return new PointsPolicy(enabled, v, welcomePoints, referralPoints, expiryDays, notifyDays, maxUseBps); }

        public PointsPolicy withNotifyDays(long v) { return new PointsPolicy(enabled, earnBps, welcomePoints, referralPoints, expiryDays, v, maxUseBps); }

        private static boolean in(long v, long min, long max) { return v >= min && v <= max; }

        /** The first failing field, in this order, is the error. */
        public void validate() {
            if (!in(earnBps, 0, MAX_EARN_BPS)) throw DomainError.outOfRange("points_earn_bps");
            if (!in(welcomePoints, 0, MAX_GRANT)) throw DomainError.outOfRange("points_welcome");
            if (!in(referralPoints, 0, MAX_GRANT)) throw DomainError.outOfRange("points_referral");
            if (!in(expiryDays, 1, MAX_EXPIRY_DAYS)) throw DomainError.outOfRange("points_expiry_days");
            if (!in(notifyDays, 1, expiryDays)) throw DomainError.outOfRange("points_notify_days");
            if (!in(maxUseBps, 0, MAX_USE_BPS)) throw DomainError.outOfRange("points_max_use_bps");
        }

        /** Lifetime of a newly issued lot, counted from issue time. */
        public Instant expiresAt(Instant issued) { return issued.plus(Duration.ofDays(expiryDays)); }
    }

    /** Cashback on the cash the customer actually paid. Points used to pay are never re-earned. */
    public static long cashback(Won cashPaid, long earnBps) { return Math.max(cashPaid.timesBps(earnBps).value(), 0); }

    /**
     * One issued lot of points (an earn, welcome, referral, refund or grant row). Consumption (spend, expiry, deduction)
     * is summed from later rows that point at the lot.
     */
    public record Lot<K>(K id, long issued, long consumed, Instant expiresAt) {
        public long remaining() { return issued - consumed; }
    }

    /** Points taken from (or lapsed in) one lot. */
    public record Allocation<K>(K lot, long points) {}

    /** Why a points request is refused. Thrown; equal by kind and amount. */
    public static final class PointsError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public enum Kind {
            INSUFFICIENT("points_insufficient"),
            OVER_CAP("points_over_cap"),
            NON_POSITIVE("points_non_positive");

            private final String code;

            Kind(String code) { this.code = code; }
        }

        private final Kind kind;
        /** Insufficient: what is available. OverCap: the cap. NonPositive: 0. */
        private final long amount;

        private PointsError(Kind kind, long amount) {
            super(kind.code, null, false, false);
            this.kind = kind;
            this.amount = amount;
        }

        public static PointsError insufficient(long available) { return new PointsError(Kind.INSUFFICIENT, available); }

        public static PointsError overCap(long cap) { return new PointsError(Kind.OVER_CAP, cap); }

        public static PointsError nonPositive() { return new PointsError(Kind.NON_POSITIVE, 0); }

        public Kind kind() { return kind; }

        public long amount() { return amount; }

        public String code() { return kind.code; }

        @Override
        public boolean equals(Object o) { return o instanceof PointsError e && e.kind == kind && e.amount == amount; }

        @Override
        public int hashCode() { return kind.hashCode() * 31 + Long.hashCode(amount); }
    }

    /** Points that can still be spent: live lots only, expired ones are gone. */
    public static <K> long available(List<Lot<K>> lots, Instant now) {
        return lots.stream().filter(l -> l.expiresAt().isAfter(now)).mapToLong(Lot::remaining).sum();
    }

    /** Points that lapse within {@code days} (and are still live): drives the "expiring soon" banner. */
    public static <K> long expiringWithin(List<Lot<K>> lots, Instant now, long days) {
        Instant horizon = now.plus(Duration.ofDays(days));
        return lots.stream().filter(l -> l.expiresAt().isAfter(now) && !l.expiresAt().isAfter(horizon)).mapToLong(Lot::remaining).sum();
    }

    /**
     * Spends {@code amount} from live lots, soonest-expiring first (FIFO by expiry, stable). Returns one allocation per lot
     * used; the caller writes one spend row per allocation.
     */
    public static <K> List<Allocation<K>> allocate(List<Lot<K>> lots, long amount, Instant now) {
        if (amount <= 0) throw PointsError.nonPositive();
        List<Lot<K>> live = new ArrayList<>(lots.stream().filter(l -> l.expiresAt().isAfter(now) && l.remaining() > 0).toList());
        live.sort(Comparator.comparing(Lot::expiresAt));
        long total = live.stream().mapToLong(Lot::remaining).sum();
        if (total < amount) throw PointsError.insufficient(total);
        long left = amount;
        List<Allocation<K>> out = new ArrayList<>();
        for (Lot<K> lot : live) {
            if (left == 0) break;
            long take = Math.min(lot.remaining(), left);
            out.add(new Allocation<>(lot.id(), take));
            left -= take;
        }
        return List.copyOf(out);
    }

    /** Lots past their expiry that still hold points: the expiry job writes one {@code expire} row each. */
    public static <K> List<Allocation<K>> lapsed(List<Lot<K>> lots, Instant now) {
        return lots.stream()
                .filter(l -> !l.expiresAt().isAfter(now) && l.remaining() > 0)
                .map(l -> new Allocation<>(l.id(), l.remaining()))
                .toList();
    }

    /** How a booking total is paid: points first (capped), the rest through the PG. */
    public record Split(long points, Won pg) {}

    /**
     * Validates a customer's request to pay {@code requested} points toward {@code total}. Asking for more than they hold
     * or more than the owner's cap is refused (never silently reduced).
     */
    public static Split splitPayment(Won total, long requested, long available, long maxUseBps) {
        if (requested < 0) throw PointsError.nonPositive();
        if (requested == 0) return new Split(0, total);
        long cap = total.timesBps(maxUseBps).value();
        if (requested > cap) throw PointsError.overCap(cap);
        if (requested > available) throw PointsError.insufficient(available);
        return new Split(requested, new Won(total.value() - requested));
    }

    /**
     * The cash part of {@code amount} on a booking that paid {@code paid} in total, {@code points} of it with points.
     * Rounds toward zero (128-bit product, as in Rust); the whole amount when no points were used.
     */
    public static long cashShare(long amount, long paid, long points) {
        if (points <= 0 || paid <= 0) return amount;
        long cash = Math.max(paid - points, 0);
        BigInteger share = BigInteger.valueOf(amount).multiply(BigInteger.valueOf(cash)).divide(BigInteger.valueOf(paid));
        return share.bitLength() < Long.SIZE ? share.longValue() : amount;
    }
}
