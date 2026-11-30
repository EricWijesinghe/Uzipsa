package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** The leader's customer window: from 18:00 KST the day before the visit until two hours after the job is done. */
class TeamRoutesUnitTest {
    private static final LocalDate VISIT = LocalDate.of(2026, 12, 10);
    private static final short ASSIGNED = 2;
    private static final short DONE = 3;
    private static final short CANCELLED = -1;

    private static Instant kst(String local) { return java.time.OffsetDateTime.parse(local + "+09:00").toInstant(); }

    @Test
    void opensAtSixTheEveningBefore() {
        assertFalse(TeamRoutes.customerOpen(VISIT, ASSIGNED, null, kst("2026-12-09T17:59:59")));
        assertTrue(TeamRoutes.customerOpen(VISIT, ASSIGNED, null, kst("2026-12-09T18:00:00")));
        assertTrue(TeamRoutes.customerOpen(VISIT, ASSIGNED, null, kst("2026-12-10T09:00:00")));
        assertFalse(TeamRoutes.customerOpen(VISIT, ASSIGNED, null, kst("2026-11-30T12:00:00")));
    }

    @Test
    void closesTwoHoursAfterDone() {
        Instant done = kst("2026-12-10T13:00:00");
        assertTrue(TeamRoutes.customerOpen(VISIT, DONE, done, kst("2026-12-10T14:59:59")));
        assertFalse(TeamRoutes.customerOpen(VISIT, DONE, done, kst("2026-12-10T15:00:00")));
        // Completed with no time recorded counts as long done.
        assertFalse(TeamRoutes.customerOpen(VISIT, DONE, null, kst("2026-12-10T09:00:00")));
    }

    @Test
    void aJobNeverMarkedDoneClosesWhenTheDayAfterTheVisitEnds() {
        assertTrue(TeamRoutes.customerOpen(VISIT, ASSIGNED, null, kst("2026-12-11T23:59:59")));
        assertFalse(TeamRoutes.customerOpen(VISIT, ASSIGNED, null, kst("2026-12-12T00:00:00")));
        assertFalse(TeamRoutes.customerOpen(VISIT, ASSIGNED, null, kst("2027-01-09T12:00:00")));
    }

    @Test
    void cancelledJobsStayClosed() {
        assertFalse(TeamRoutes.customerOpen(VISIT, CANCELLED, null, kst("2026-12-10T09:00:00")));
    }
}
