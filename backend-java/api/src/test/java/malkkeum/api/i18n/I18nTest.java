package malkkeum.api.i18n;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** rust: i18n.rs tests. */
class I18nTest {
    private static final Map<String, String> B1 = Map.of(I18n.BOOKING_NO, "B-1");

    @Test
    void fillReplacesAllowedPlaceholders() throws Exception {
        assertEquals("예약 B-1 확인", I18n.fill("예약 {예약번호} 확인", B1));
        assertEquals("placeholder-free", I18n.fill("placeholder-free", B1));
    }

    @Test
    void fillRejectsUnknownVariableAndBrokenBraces() {
        I18n.TemplateError e = assertThrows(I18n.TemplateError.class, () -> I18n.fill("{이름}님", B1));
        assertEquals("unknown_variable", e.code());
        assertEquals("이름", e.getMessage());
        for (String bad : new String[] {"{예약번호", "예약번호}", "{{예약번호}}"}) {
            assertEquals("unbalanced_braces", assertThrows(I18n.TemplateError.class, () -> I18n.fill(bad, B1)).code(), bad);
        }
    }

    @Test
    void unusableOverrideFallsBackToBuiltInText() {
        String[] builtIn = {"새 예약", "B-2"};
        Map<String, String> values = Map.of(I18n.BOOKING_NO, "B-2");
        assertArrayEquals(builtIn, I18n.pick(new String[] {"{이름}", "ok"}, values, builtIn));
        assertArrayEquals(builtIn, I18n.pick(null, values, builtIn));
        assertArrayEquals(new String[] {"안내", "B-2 확인"}, I18n.pick(new String[] {"안내", "{예약번호} 확인"}, values, builtIn));
    }

    @Test
    void everyEventDefaultFillsWithItsOwnPlaceholders() {
        Set<String> kinds = new HashSet<>();
        for (I18n.Event ev : I18n.EVENTS) {
            assertTrue(kinds.add(ev.kind()), "duplicate kind " + ev.kind());
            Map<String, String> samples = I18n.sampleValues(ev.vars(), "다해");
            String[] ko = I18n.defaultText(ev, "ko");
            assertDoesNotThrow(() -> I18n.fill(ko[0], samples), ev.kind());
            assertDoesNotThrow(() -> I18n.fill(ko[1], samples), ev.kind());
            assertFalse(I18n.defaultText(ev, "en")[0].isBlank(), ev.kind());
        }
    }

    @Test
    void translatesKnownTextAndPassesThroughTheRest() {
        assertEquals("Cleaning is done", I18n.tr("en", "청소가 끝났어요"));
        assertEquals("청소가 끝났어요", I18n.tr("ko", "청소가 끝났어요"));
        assertEquals("B-20261111-0042", I18n.tr("en", "B-20261111-0042"));
        assertEquals("We're cancelling your payment", I18n.tr("en", "결제 취소를 진행하고 있어요"));
        assertEquals("계정이 승인됐어요", I18n.tr("ko", "verified"));
        assertEquals("Your account is approved", I18n.tr("en", "verified"));
    }

    @Test
    void archivedLocalesReadEnglish() {
        assertEquals("en", I18n.shipped("vi"));
        assertEquals("New booking", I18n.tr("vi", "새 예약"));
        assertEquals("Your account is approved", I18n.tr("fil", "verified"));
    }

    @Test
    void tableHasNoBlankTranslation() {
        for (String[] row : I18n.TABLE) assertFalse(row[1].isBlank(), "blank translation for " + row[0]);
    }

    @Test
    void sampleValuesUseTheBrandAndTheSampleNumber() {
        Map<String, String> s = I18n.sampleValues(I18n.event("booking.completed").orElseThrow().vars(), "반짝");
        assertEquals(I18n.SAMPLE_BOOKING_NO, s.get(I18n.BOOKING_NO));
        assertEquals("반짝", s.get(I18n.BRAND));
    }
}
