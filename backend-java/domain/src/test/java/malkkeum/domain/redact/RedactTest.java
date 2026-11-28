package malkkeum.domain.redact;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

class RedactTest {
    @Test
    void joinedGroupsAreOneRunAndTheRestIsKept() {
        assertEquals("연락처: #.", Redact.maskDigitRuns("연락처: 010 1234 5678.", 9, "#", false));
        assertEquals("(#", Redact.maskDigitRuns("(010) 1234-5678", 9, "#", false));
        assertEquals("#！", Redact.maskDigitRuns("０１０-１２３４-５６７８！", 9, "#", false));
        assertEquals("#", Redact.maskDigitRuns("010  1234 5678", 9, "#", false));
        assertEquals("step 2 of 3", Redact.maskDigitRuns("step 2 of 3", 2, "#", false));
    }

    @Test
    void hexWordsAreKeptOnlyWhenAskedAndUnseparated() {
        assertEquals("virt 00000000001b2c3d", Redact.maskDigitRuns("virt 00000000001b2c3d", 9, "#", true));
        assertEquals("virt #b2c3d", Redact.maskDigitRuns("virt 00000000001b2c3d", 9, "#", false));
        assertEquals("a#", Redact.maskDigitRuns("a010-1234-5678", 9, "#", true));
    }

    @Test
    void wordsKeepEveryKindOfWhitespace() {
        Predicate<String> hit = w -> w.contains("@");
        assertEquals(" # \n\tc # ", Redact.maskWords(" a@b \n\tc d@e ", "#", hit));
        assertEquals("", Redact.maskWords("", "#", hit));
    }

    // Java-only: times and dates next to a phone (pieces), and surrogate pairs kept whole.
    @Test
    void timesDatesAndAstralCharacters() {
        assertEquals("2026-11-17 09:34:51", Redact.maskDigitRuns("2026-11-17 09:34:51", 4, "***", false));
        assertEquals("2026-11-17 ***", Redact.maskDigitRuns("2026-11-17 010 1234 5678", 4, "***", false));
        assertEquals("😀***😀", Redact.maskDigitRuns("😀01012345678😀", 4, "***", false));
    }
}
