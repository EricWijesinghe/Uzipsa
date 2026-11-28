package malkkeum.api.jobs;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Ports of the unit tests in reconciler.rs. */
class ReconcilerTest {
    @Test
    void aFailedStepKeepsTheOthersCountsAndFailsTheJob() {
        assertArrayEquals(new int[] {2, 0}, Reconciler.tally(2, null));
        assertArrayEquals(new int[] {4, 1}, Reconciler.tally(1, 3));
        assertArrayEquals(new int[] {0, 0}, Reconciler.tally(null, null));
    }

    @Test
    void runsOnlyWithARealGatewayAccount() {
        assertFalse(Reconciler.enabled(true, false), "dev fakes must never auto-settle abandoned checkouts");
        assertTrue(Reconciler.enabled(false, true));
        assertTrue(Reconciler.enabled(true, true));
        assertFalse(Reconciler.enabled(false, false));
    }
}
