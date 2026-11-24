package malkkeum.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Korean won, VAT included. Integer only: money never touches floating point. JSON is the bare number (serde transparent).
 * Arithmetic wraps on overflow like the Rust release build. rust: money.rs
 */
public record Won(@JsonValue long value) implements Comparable<Won> {
    public static final Won ZERO = new Won(0);
    private static final long ROUNDING_UNIT = 100;
    private static final long BASIS_POINTS = 10_000;

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public Won {}

    public static Won of(long value) { return new Won(value); }

    /** Round half-up to the nearest 100 won (spec rule 8). */
    public Won round100() {
        return new Won(Math.floorDiv(value + ROUNDING_UNIT / 2, ROUNDING_UNIT) * ROUNDING_UNIT);
    }

    /** Multiply by a rate in basis points (10_000 = 100%), rounding half-up to 1 won. */
    public Won timesBps(long bps) {
        return new Won(Math.floorDiv(value * bps + BASIS_POINTS / 2, BASIS_POINTS));
    }

    public Won min(Won other) { return value <= other.value ? this : other; }

    public Won saturatingSub(Won other) { return new Won(Math.max(value - other.value, 0)); }

    public Won plus(Won other) { return new Won(value + other.value); }

    public Won minus(Won other) { return new Won(value - other.value); }

    @Override
    public int compareTo(Won o) { return Long.compare(value, o.value); }
}
