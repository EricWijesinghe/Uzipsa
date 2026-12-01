package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;

/** M3.3 worker pool rules without a database: the 23:00 and 19:00 clocks, the reminder text and the request checks. */
class CrewDaysTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 2);

    @Test
    void theDeadlineIs23KstTheEveningBefore() {
        assertEquals(Instant.parse("2026-12-01T14:00:00Z"), CrewDays.deadline(DAY));
        assertEquals(Instant.parse("2026-12-01T10:00:00Z"), CrewDays.remindFrom(DAY));
    }

    @Test
    void onlyAnOfferMadeBeforeTheDeadlineIsAutoAcceptedAndOnlyFromThen() {
        Instant cut = CrewDays.deadline(DAY);
        Instant before = cut.minusSeconds(3600);
        assertFalse(CrewDays.autoAccepts(DAY, before, cut.minusSeconds(1)), "not before 23:00");
        assertTrue(CrewDays.autoAccepts(DAY, before, cut), "at 23:00");
        assertTrue(CrewDays.autoAccepts(DAY, before, cut.plusSeconds(86_400)), "a missed run catches up");
        assertFalse(CrewDays.autoAccepts(DAY, cut, cut.plusSeconds(60)), "an offer made at or after 23:00 waits for the worker");
    }

    @Test
    void theReminderRunsFrom19UntilTheDeadline() {
        assertFalse(CrewDays.remindDue(DAY, CrewDays.remindFrom(DAY).minusSeconds(1)));
        assertTrue(CrewDays.remindDue(DAY, CrewDays.remindFrom(DAY)));
        assertTrue(CrewDays.remindDue(DAY, CrewDays.deadline(DAY).minusSeconds(1)));
        assertFalse(CrewDays.remindDue(DAY, CrewDays.deadline(DAY)));
    }

    @Test
    void theReminderNamesTheLeaderTheFirstJobAndThe23Rule() {
        assertEquals("12월 2일(수) 한빛 팀장 팀 근무입니다. 첫 작업 9시, 서울 강남구. 응답이 없으면 23시에 수락으로 처리돼요.",
                CrewDays.reminderBody(DAY, "한빛", 9, "서울 강남구", true));
        assertEquals("12월 2일(수) 한빛 팀장 팀 근무입니다.", CrewDays.reminderBody(DAY, "한빛", null, "서울 강남구", false), "no job named, accepted");
        assertEquals("12월 2일(수) 배정된 팀장 팀 근무입니다. 첫 작업 13시.", CrewDays.reminderBody(DAY, " ", 13, null, false));
    }

    @Test
    void askChecksHeadcountAndText() {
        assertEquals(1, CrewRoutes.headcount(null, false));
        assertEquals(3, CrewRoutes.headcount(3, false));
        assertEquals("headcount", assertThrows(ApiError.class, () -> CrewRoutes.headcount(0, false)).code());
        assertEquals("headcount", assertThrows(ApiError.class, () -> CrewRoutes.headcount(CrewRoutes.MAX_HEADCOUNT + 1, false)).code());
        assertEquals("headcount", assertThrows(ApiError.class, () -> CrewRoutes.headcount(2, true)).code(), "a proposal names one worker");
        assertNull(CrewRoutes.text("  ", 5, "x"));
        assertEquals("메모", CrewRoutes.text(" 메모 ", 5, "x"));
        assertEquals("x", assertThrows(ApiError.class, () -> CrewRoutes.text("가".repeat(6), 5, "x")).code());
    }

    @Test
    void wagesStayInRange() {
        assertNull(WorkerRoutes.wage(null));
        assertEquals(150_000L, WorkerRoutes.wage(150_000L));
        assertEquals("wage_out_of_range", assertThrows(ApiError.class, () -> WorkerRoutes.wage(-1L)).code());
        assertEquals("wage_out_of_range", assertThrows(ApiError.class, () -> WorkerRoutes.wage(CrewDays.MAX_WAGE + 1)).code());
    }

    @Test
    void approvalOffersTheListedWorkersOrTheProposedOne() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        WorkerRoutes.Ask proposal = new WorkerRoutes.Ask(UUID.randomUUID(), DAY, a, 1, "open");
        WorkerRoutes.Ask any = new WorkerRoutes.Ask(UUID.randomUUID(), DAY, null, 2, "open");
        assertEquals(List.of(a), WorkerRoutes.chosen(proposal, null));
        assertEquals(List.of(b), WorkerRoutes.chosen(proposal, List.of(b)), "the office may give another worker");
        assertEquals(List.of(a, b), WorkerRoutes.chosen(any, List.of(a, b, a)), "duplicates count once");
        assertEquals("member_required", assertThrows(ApiError.class, () -> WorkerRoutes.chosen(any, List.of())).code());
        assertEquals("headcount", assertThrows(ApiError.class, () -> WorkerRoutes.chosen(proposal, List.of(a, b))).code());
    }
}
