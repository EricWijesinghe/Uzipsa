package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;

/** rust: routes/setup.rs setup-code tests. */
class SetupTest {
    private static final long NOW = 1_800_000_000L;

    @Test
    void setupCodeUsesUnambiguousCharacters() {
        String code = Setup.randomCode();
        assertEquals(Setup.SETUP_CODE_LEN, code.length());
        assertTrue(code.chars().allMatch(c -> Setup.SETUP_ALPHABET.indexOf(c) >= 0), code);
        for (char bad : "01OIL".toCharArray()) assertEquals(-1, Setup.SETUP_ALPHABET.indexOf(bad));
        assertNotEquals(Setup.randomCode(), Setup.randomCode());
    }

    @Test
    void setupCodeExpiresSevenDaysAfterIssue() {
        assertFalse(Setup.setupCodeExpired(Optional.of(NOW), NOW));
        assertFalse(Setup.setupCodeExpired(Optional.of(NOW - Setup.SETUP_CODE_TTL_SECS), NOW));
        assertTrue(Setup.setupCodeExpired(Optional.of(NOW - Setup.SETUP_CODE_TTL_SECS - 1), NOW));
        assertTrue(Setup.setupCodeExpired(Optional.empty(), NOW), "a code without an issue time is never valid");
    }

    @Test
    void installerCodeWinsAndStoredCodeIsKeptUntilItExpires() {
        long issued = NOW - 100;
        Optional<Setup.SetupCode> saved = Optional.of(new Setup.SetupCode("OLDCODE23456", Optional.of(issued)));
        assertEquals(new Setup.SetupCode("NEWCODE23456", Optional.of(issued)), Setup.chooseSetupCode(Optional.of("NEWCODE23456"), Optional.of(issued), saved, NOW));
        assertEquals(new Setup.SetupCode("OLDCODE23456", Optional.of(NOW)), Setup.chooseSetupCode(Optional.of("OLDCODE23456"), Optional.empty(),
                Optional.of(new Setup.SetupCode("OTHER2345678", Optional.of(issued))), NOW), "a different stored code does not lend its time");
        assertEquals(new Setup.SetupCode("OLDCODE23456", Optional.of(issued)), Setup.chooseSetupCode(Optional.of("OLDCODE23456"), Optional.empty(), saved, NOW));
        assertEquals(saved.get(), Setup.chooseSetupCode(Optional.empty(), Optional.empty(), saved, NOW));
        Optional<Setup.SetupCode> stale = Optional.of(new Setup.SetupCode("OLDCODE23456", Optional.of(NOW - Setup.SETUP_CODE_TTL_SECS - 1)));
        Setup.SetupCode fresh = Setup.chooseSetupCode(Optional.empty(), Optional.empty(), stale, NOW);
        assertNotEquals("OLDCODE23456", fresh.code());
        assertEquals(Optional.of(NOW), fresh.issuedAt());
        Setup.SetupCode noTime = Setup.chooseSetupCode(Optional.empty(), Optional.empty(), Optional.of(new Setup.SetupCode("X", Optional.empty())), NOW);
        assertNotEquals("X", noTime.code());
    }

    @Test
    void storedValueParsesLikeSerdeJsonIndexing() {
        assertEquals(Optional.of(new Setup.SetupCode("C", Optional.of(5L))), Setup.parseSetupCode(Optional.of(Map.of("code", "C", "at", 5L))));
        assertEquals(Optional.of(new Setup.SetupCode("C", Optional.empty())), Setup.parseSetupCode(Optional.of(Map.of("code", "C", "at", "5"))));
        assertEquals(Optional.empty(), Setup.parseSetupCode(Optional.of(Map.of("code", 5L))));
        assertEquals(Optional.empty(), Setup.parseSetupCode(Optional.empty()));
    }

    @Test
    void wrongCodeIsForbiddenAndExpiredRightCodeIsGone() {
        assertDoesNotThrow(() -> Setup.checkSetupCode("CODE2345678A", Optional.of(NOW), "CODE2345678A", NOW));
        long old = NOW - Setup.SETUP_CODE_TTL_SECS - 1;
        assertEquals(410, assertThrows(ApiError.class, () -> Setup.checkSetupCode("CODE2345678A", Optional.of(old), "CODE2345678A", NOW)).status());
        assertEquals(403, assertThrows(ApiError.class, () -> Setup.checkSetupCode("CODE2345678A", Optional.of(old), "WRONG2345678", NOW)).status());
        assertEquals(403, assertThrows(ApiError.class, () -> Setup.checkSetupCode("CODE2345678A", Optional.of(NOW), "WRONG2345678", NOW)).status());
        assertEquals(403, assertThrows(ApiError.class, () -> Setup.checkSetupCode("", Optional.empty(), "", NOW)).status());
    }
}
