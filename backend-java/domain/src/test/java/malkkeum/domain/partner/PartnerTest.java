package malkkeum.domain.partner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.Set;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.partner.Partner.JobFacts;
import malkkeum.domain.partner.Partner.PartnerPrefs;
import malkkeum.domain.partner.Partner.Payout;
import malkkeum.domain.schedule.Schedule.DayPart;
import org.junit.jupiter.api.Test;

class PartnerTest {
    private static LocalDate d(int m, int day) { return LocalDate.of(2026, m, day); }

    @Test
    void feeAndNet() {
        assertEquals(new Payout(new Won(52_000), new Won(10_400), new Won(41_600)), Partner.payout(new Won(52_000), Partner.DEFAULT_FEE_BPS));
    }

    @Test
    void nextWednesdayStrictlyAfter() {
        assertEquals(d(11, 18), Partner.payoutDate(d(11, 13))); // Fri -> Wed
        assertEquals(d(11, 18), Partner.payoutDate(d(11, 11))); // Wed -> next Wed
        assertEquals(d(11, 11), Partner.payoutDate(d(11, 10))); // Tue -> Wed
    }

    @Test
    void visibilityFilters() {
        PartnerPrefs prefs = new PartnerPrefs(Set.of("bathroom"), Set.of("11680"), Set.of(0, 1, 2, 3, 4), Set.of(DayPart.MORNING),
                Set.of(d(11, 20)), true);
        JobFacts job = new JobFacts("bathroom", "11680", d(11, 13), 9);
        assertTrue(Partner.isVisible(prefs, job));
        assertFalse(Partner.isVisible(prefs, new JobFacts("bathroom", "11680", d(11, 13), 13)));
        assertFalse(Partner.isVisible(prefs, new JobFacts("bathroom", "11680", d(11, 14), 9))); // Saturday
        assertFalse(Partner.isVisible(prefs, new JobFacts("bathroom", "11680", d(11, 20), 9))); // day off
        assertFalse(Partner.isVisible(prefs, new JobFacts("sofa", "11680", d(11, 13), 9)));
        assertFalse(Partner.isVisible(prefs.withVerifiedAndActive(false), job));
    }

    // Java-only.
    @Test
    void prefsJsonRoundTrips() {
        PartnerPrefs prefs = new PartnerPrefs(Set.of("bathroom"), Set.of("11680"), Set.of(0), Set.of(DayPart.AFTERNOON), Set.of(d(11, 20)), true);
        assertEquals(Serde.parse("{\"services\":[\"bathroom\"],\"districts\":[\"11680\"],\"weekdays\":[0],\"day_parts\":[\"afternoon\"],"
                + "\"days_off\":[\"2026-11-20\"],\"verified_and_active\":true}"), Serde.tree(prefs));
        assertEquals(prefs, Serde.read(Serde.MAPPER.writeValueAsString(prefs), PartnerPrefs.class));
    }
}
