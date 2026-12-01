package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import malkkeum.api.core.ApiError;
import malkkeum.api.routes.LeadRoutes.Checked;
import malkkeum.api.routes.LeadRoutes.LeadForm;
import org.junit.jupiter.api.Test;

/** The public lead form's checks, without a database. */
class LeadFormTest {
    private static LeadForm form(String kind, String phone, Integer area, List<String> addons, String date, boolean consent) {
        return new LeadForm(kind, phone, "  김고객 ", area, null, null, null, null, addons, null, date, "블라인드 상담 원해요", null, consent, true);
    }

    @Test
    void aBlindRequestKeepsItsAnswersAndANormalizedPhone() {
        Checked c = LeadRoutes.check(form("blind", "010-1234-5678", null, null, "2026-12-24", true));
        assertEquals("blind", c.kind());
        assertEquals("01012345678", c.phone());
        assertEquals("김고객", c.name());
        assertEquals("2026-12-24", c.payload().get("preferred_date"));
        assertEquals("블라인드 상담 원해요", c.payload().get("message"));
        assertFalse(c.payload().containsKey("area_pyeong"));
    }

    @Test
    void everyPublicKindIsAcceptedButSurveyIsNot() {
        for (String k : LeadRoutes.PUBLIC_KINDS) assertEquals(k, LeadRoutes.check(form(k, "01012345678", null, null, null, true)).kind());
        assertEquals("invalid_kind", code(form("survey", "01012345678", null, null, null, true)));
        assertEquals("invalid_kind", code(form("sales", "01012345678", null, null, null, true)));
    }

    @Test
    void refusesWhatTheOfficeCouldNotUse() {
        assertEquals("invalid_phone", code(form("callback", "02-123-4567", null, null, null, true)));
        assertEquals("consent_required", code(form("callback", "01012345678", null, null, null, false)));
        assertEquals("invalid_date", code(form("callback", "01012345678", null, null, "24/12/2026", true)));
        assertEquals("invalid_area", code(form("text_estimate", "01012345678", 0, null, null, true)));
        assertEquals("invalid_area", code(form("text_estimate", "01012345678", null, List.of("balcony"), null, true)));
        LeadForm longName = new LeadForm("callback", "01012345678", "가".repeat(41), null, null, null, null, null, null, null, null, null, null, true, null);
        assertEquals("name_too_long", code(longName));
        LeadForm longMessage = new LeadForm("callback", "01012345678", null, null, null, null, null, null, null, null, null, "가".repeat(1001), null, true, null);
        assertEquals("message_too_long", code(longMessage));
    }

    @Test
    void aSizedRequestKeepsTheSizeAndBlankTextIsDropped() {
        LeadForm f = new LeadForm("text_estimate", "01012345678", " ", 24, "gwangju", "move_in", "occupied", "villa", List.of("balcony"), "",
                null, null, "naver", true, null);
        Checked c = LeadRoutes.check(f);
        assertNull(c.name());
        assertEquals(24, c.payload().get("area_pyeong"));
        assertEquals("occupied", c.payload().get("house_state"));
        assertEquals("naver", c.payload().get("source"));
        assertFalse(c.payload().containsKey("address"));
    }

    @Test
    void aPartnerHandOffNeedsItsOwnConsent() {
        for (String k : LeadRoutes.HANDOFF_KINDS) {
            LeadForm without = new LeadForm(k, "01012345678", null, null, null, null, null, null, null, null, null, null, null, true, null);
            assertEquals("third_party_consent_required", code(without));
            LeadForm no = new LeadForm(k, "01012345678", null, null, null, null, null, null, null, null, null, null, null, true, false);
            assertEquals("third_party_consent_required", code(no));
            assertTrue(LeadRoutes.check(form(k, "01012345678", null, null, null, true)).thirdParty());
        }
        LeadForm callback = new LeadForm("callback", "01012345678", null, null, null, null, null, null, null, null, null, null, null, true, null);
        assertFalse(LeadRoutes.check(callback).thirdParty());
    }

    @Test
    void onlyCleaningKindsWithASizeArePriced() {
        assertNotNull(LeadRoutes.check(form("callback", "01012345678", 24, null, null, true)).ask());
        assertNull(LeadRoutes.check(form("callback", "01012345678", null, null, null, true)).ask());
        assertNull(LeadRoutes.check(form("blind", "01012345678", 24, null, null, true)).ask(), "a curtain request gets no cleaning price");
        assertNull(LeadRoutes.check(form("internet", "01012345678", 24, null, null, true)).ask());
    }

    @Test
    void answersAreCheckedEvenWithoutASize() {
        LeadForm housing = new LeadForm("callback", "01012345678", null, null, null, null, null, "castle", null, null, null, null, null, true, null);
        assertEquals("invalid_housing", code(housing));
        LeadForm state = new LeadForm("callback", "01012345678", null, null, null, null, "haunted", null, null, null, null, null, null, true, null);
        assertEquals("invalid_condition", code(state));
        LeadForm service = new LeadForm("callback", "01012345678", null, null, null, "Move In", null, null, null, null, null, null, null, true, null);
        assertEquals("invalid_service", code(service));
        LeadForm region = new LeadForm("callback", "01012345678", null, null, "<b>", null, null, null, null, null, null, null, null, true, null);
        assertEquals("invalid_region", code(region));
    }

    private static String code(LeadForm f) { return assertThrows(ApiError.class, () -> LeadRoutes.check(f)).code(); }
}
