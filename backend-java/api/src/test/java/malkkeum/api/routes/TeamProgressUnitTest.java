package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.realtime.Hub;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.routes.TeamProgressRoutes.Step;
import org.junit.jupiter.api.Test;

/** The team step machine, the client time window, op ids, and the socket presence that decides whether a push goes out. */
class TeamProgressUnitTest {
    private static final short ASSIGNED = 2;
    private static final short DONE = 3;
    private static final short CANCELLED = -1;
    private static final Instant NOW = Instant.parse("2026-12-10T03:00:00Z");

    @Test
    void stepsOnlyMoveForward() {
        assertNull(TeamProgressRoutes.refusal(Step.ARRIVED, ASSIGNED, null));
        assertNull(TeamProgressRoutes.refusal(Step.STARTED, ASSIGNED, "arrived"));
        assertNull(TeamProgressRoutes.refusal(Step.DONE, ASSIGNED, "started"));
        // A forgotten start does not block the completion, nor a missed arrive the start.
        assertNull(TeamProgressRoutes.refusal(Step.DONE, ASSIGNED, "arrived"));
        assertNull(TeamProgressRoutes.refusal(Step.STARTED, ASSIGNED, null));
        assertEquals("progress_stale", TeamProgressRoutes.refusal(Step.ARRIVED, ASSIGNED, "arrived"));
        assertEquals("progress_stale", TeamProgressRoutes.refusal(Step.ARRIVED, ASSIGNED, "started"));
        assertEquals("progress_stale", TeamProgressRoutes.refusal(Step.STARTED, ASSIGNED, "done"));
        assertEquals("progress_stale", TeamProgressRoutes.refusal(Step.DONE, ASSIGNED, "done"));
    }

    @Test
    void onlyAnAssignedJobTakesSteps() {
        assertEquals("booking_closed", TeamProgressRoutes.refusal(Step.ARRIVED, CANCELLED, null));
        assertEquals("booking_closed", TeamProgressRoutes.refusal(Step.DONE, DONE, "started"));
        assertEquals("booking_closed", TeamProgressRoutes.refusal(Step.ARRIVED, (short) 1, null));
    }

    @Test
    void unknownProgressIsAServerBug() {
        assertThrows(ApiError.class, () -> Step.rank("teleported"));
    }

    @Test
    void clientTimeIsKeptInsideTheWindow() {
        assertEquals(NOW, TeamProgressRoutes.clientAt(null, NOW));
        assertEquals(NOW.minusSeconds(47 * 3600), TeamProgressRoutes.clientAt(NOW.minusSeconds(47 * 3600).toString(), NOW));
        assertEquals(NOW.plusSeconds(240), TeamProgressRoutes.clientAt(NOW.plusSeconds(240).toString(), NOW));
        for (String bad : new String[] {NOW.minusSeconds(49 * 3600).toString(), NOW.plusSeconds(600).toString(), "yesterday"}) {
            ApiError e = assertThrows(ApiError.class, () -> TeamProgressRoutes.clientAt(bad, NOW), bad);
            assertEquals(400, e.status());
            assertEquals("invalid_at", e.code());
        }
    }

    @Test
    void onlyAFreshArrivalTellsTheCustomer() {
        assertTrue(TeamProgressRoutes.arrivalNoticeDue(NOW, NOW));
        assertTrue(TeamProgressRoutes.arrivalNoticeDue(NOW.minusSeconds(30 * 60), NOW));
        assertFalse(TeamProgressRoutes.arrivalNoticeDue(NOW.minusSeconds(30 * 60 + 1), NOW), "replayed from the outbox later");
    }

    @Test
    void opIdsAreRequiredAndBounded() {
        assertEquals("op-1", TeamProgressRoutes.opId(" op-1 "));
        for (String bad : new String[] {null, "", "   ", "x".repeat(101)}) {
            assertEquals("invalid_client_op_id", assertThrows(ApiError.class, () -> TeamProgressRoutes.opId(bad)).code());
        }
    }

    @Test
    void presenceFollowsOpenSockets() {
        Hub hub = new Hub(null, null);
        UUID leader = UUID.randomUUID();
        Object socket = new Object();
        assertFalse(hub.online(Recipient.pro(leader)));
        hub.join(socket, new Auth.Caller(leader, Auth.Role.PRO));
        assertTrue(hub.online(Recipient.pro(leader)));
        assertFalse(hub.online(Recipient.member(leader)), "same id, other role");
        assertFalse(hub.online(Recipient.pro(UUID.randomUUID())));
        hub.leave(socket);
        hub.leave(socket);
        assertFalse(hub.online(Recipient.pro(leader)));
    }
}
