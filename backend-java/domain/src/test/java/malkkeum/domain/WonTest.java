package malkkeum.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;

/** money.rs tests, plus the Java-only checks behind the shared helpers. */
class WonTest {
    @Test
    void roundsHalfUpTo100() {
        assertEquals(new Won(580_800), new Won(580_849).round100());
        assertEquals(new Won(580_900), new Won(580_850).round100());
        assertEquals(new Won(0), new Won(0).round100());
    }

    @Test
    void basisPoints() {
        assertEquals(new Won(56_000), new Won(560_000).timesBps(1_000));
        assertEquals(new Won(10_400), new Won(52_000).timesBps(2_000));
    }

    // Java-only below.

    @Test
    void negativeAmountsRoundLikeDivEuclid() {
        assertEquals(new Won(0), new Won(-50).round100());
        assertEquals(new Won(-100), new Won(-51).round100());
        assertEquals(new Won(-1), new Won(-15_000).timesBps(1)); // (-15000 + 5000).div_euclid(10000)
        assertEquals(new Won(0), new Won(5).saturatingSub(new Won(9)));
    }

    @Test
    void jsonIsTheBareNumber() {
        assertEquals("45000", Serde.MAPPER.writeValueAsString(new Won(45_000)));
        assertEquals(new Won(-7), Serde.read("-7", Won.class));
        assertThrows(JacksonException.class, () -> Serde.read("1.5", Won.class));
        assertThrows(JacksonException.class, () -> Serde.read("\"1\"", Won.class));
        assertThrows(JacksonException.class, () -> Serde.read("9223372036854775808", Won.class));
    }

    @Test
    void errorsCompareByKindAndPayload() {
        assertEquals(DomainError.outOfRange("x"), DomainError.outOfRange("x"));
        assertNotEquals(DomainError.outOfRange("x"), DomainError.outOfRange("y"));
        assertEquals("studio_too_large", DomainError.studioTooLarge(10).code());
        assertEquals("value out of range: counts", DomainError.outOfRange("counts").getMessage());
        assertEquals("visit date must be between tomorrow and 60 days ahead", DomainError.dateOutOfRange(60).getMessage());
    }

    @Test
    void textFollowsRustStr() {
        assertEquals("a b", Text.trim(" 　 a b \n"));
        assertEquals(2, Text.charCount("가😀"));
        // U+FF5E sorts before U+1F600 by code point, after it by UTF-16 unit.
        assertEquals(-1, Integer.signum(Text.compare("～", "😀")));
        assertEquals(1, Integer.signum("～".compareTo("😀")));
        assertEquals(-1, Integer.signum(Text.compare("a", "ab")));
    }
}
