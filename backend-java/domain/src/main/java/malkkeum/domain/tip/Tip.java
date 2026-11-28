package malkkeum.domain.tip;

import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Won;

/** Optional customer tip after a completed job. 100% goes to the partner; the platform keeps nothing. rust: tip.rs */
public final class Tip {
    /** Quick-pick amounts shown in the app (won). */
    public static final List<Won> TIP_PRESETS = List.of(new Won(5_000), new Won(10_000), new Won(20_000));
    /** Upper bound for a custom tip (won). Keeps typos from becoming large payouts. */
    public static final Won MAX_TIP = new Won(300_000);
    private static final Won TIP_STEP = new Won(100);

    private Tip() {}

    /** A tip may be added only once the job is completed and only one tip per booking exists ({@code existingTip} null = none). */
    public static void checkTipAllowed(boolean completed, Won existingTip) {
        if (!completed || existingTip != null) throw DomainError.tipNotAllowed();
    }

    /** Validates a tip amount. Zero means "no tip" and is accepted. */
    public static Won validateTip(Won amount) {
        if (amount.equals(Won.ZERO)) return Won.ZERO;
        if (amount.value() < 0 || amount.compareTo(MAX_TIP) > 0) throw DomainError.outOfRange("tip_amount");
        if (amount.value() % TIP_STEP.value() != 0) throw DomainError.outOfRange("tip_amount");
        return amount;
    }

    /** Settlement split of a tip: the partner receives the whole amount. */
    public record TipSplit(Won partner, Won platform) {}

    public static TipSplit splitTip(Won tip) { return new TipSplit(tip, Won.ZERO); }
}
