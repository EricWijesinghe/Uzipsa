package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The board's pure rules: which jobs move, the status a leader change leaves, and the area shown instead of the address. */
class AssignRoutesUnitTest {
    private static final UUID LEADER = UUID.randomUUID();

    @Test
    void onlyPaidOrAssignedJobsNobodyStartedMove() {
        assertTrue(AssignRoutes.movable((short) 1, false));
        assertTrue(AssignRoutes.movable((short) 2, false));
        assertFalse(AssignRoutes.movable((short) 2, true));
        assertFalse(AssignRoutes.movable((short) 0, false));
        assertFalse(AssignRoutes.movable((short) 3, false));
        assertFalse(AssignRoutes.movable((short) -1, false));
    }

    @Test
    void aLeaderMakesAPaidJobAssignedAndLosingItMakesItPaidAgain() {
        assertEquals(2, AssignRoutes.statusAfter((short) 1, LEADER, null));
        assertEquals(2, AssignRoutes.statusAfter((short) 2, LEADER, null));
        assertEquals(1, AssignRoutes.statusAfter((short) 2, null, null));
        assertEquals(1, AssignRoutes.statusAfter((short) 2, null, " "));
        assertEquals(1, AssignRoutes.statusAfter((short) 1, null, null));
    }

    @Test
    void aFreeTextTeamKeepsTheJobAssignedWhenTheLeaderGoes() {
        assertEquals(2, AssignRoutes.statusAfter((short) 2, null, "김반장팀"));
    }

    @Test
    void areaIsTheFirstTwoWordsOfTheRoadAddress() {
        assertEquals("서울 강남구", AssignRoutes.area("서울 강남구 테헤란로 1"));
        assertEquals("세종", AssignRoutes.area(" 세종 "));
        assertEquals("", AssignRoutes.area(null));
    }
}
