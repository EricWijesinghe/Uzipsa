package malkkeum.domain.tip;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import malkkeum.domain.DomainError;
import malkkeum.domain.Won;
import org.junit.jupiter.api.Test;

class TipTest {
    @Test
    void onlyCompletedJobsWithoutTipAcceptATip() {
        assertDoesNotThrow(() -> Tip.checkTipAllowed(true, null));
        assertEquals(DomainError.tipNotAllowed(), err(() -> Tip.checkTipAllowed(false, null)));
        assertEquals(DomainError.tipNotAllowed(), err(() -> Tip.checkTipAllowed(true, new Won(5_000))));
    }

    @Test
    void zeroMeansNoTipAndPresetsAreValid() {
        assertEquals(Won.ZERO, Tip.validateTip(Won.ZERO));
        for (Won p : Tip.TIP_PRESETS) assertEquals(p, Tip.validateTip(p));
    }

    @Test
    void customTipMustBeIn100WonStepsAndWithinCap() {
        assertEquals(new Won(7_300), Tip.validateTip(new Won(7_300)));
        assertEquals(DomainError.outOfRange("tip_amount"), err(() -> Tip.validateTip(new Won(7_350))));
        assertEquals(DomainError.outOfRange("tip_amount"), err(() -> Tip.validateTip(new Won(-1_000))));
        assertEquals(DomainError.outOfRange("tip_amount"), err(() -> Tip.validateTip(new Won(Tip.MAX_TIP.value() + 100))));
        assertEquals(Tip.MAX_TIP, Tip.validateTip(Tip.MAX_TIP));
    }

    @Test
    void partnerGetsOneHundredPercent() {
        assertEquals(new Tip.TipSplit(new Won(10_000), Won.ZERO), Tip.splitTip(new Won(10_000)));
    }
}
