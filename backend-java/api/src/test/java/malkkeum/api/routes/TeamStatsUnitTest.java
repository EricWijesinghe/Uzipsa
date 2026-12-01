package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;

/** M3.5 counting rules without a database: on-time arrivals, what a job adds to a leader's numbers, notice input. */
class TeamStatsUnitTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 3);

    /** 09:00 KST on DAY is 00:00 UTC. */
    private static Instant utc(String hhmmss) { return Instant.parse("2026-12-03T" + hhmmss + "Z"); }

    @Test
    void onTimeUpToTenMinutesAfterTheBookedStartInSeoulTime() {
        assertTrue(TeamStatsRoutes.onTime(DAY, 9, utc("00:00:00")));
        assertTrue(TeamStatsRoutes.onTime(DAY, 9, Instant.parse("2026-12-02T23:30:00Z")), "early is on time");
        assertTrue(TeamStatsRoutes.onTime(DAY, 9, utc("00:10:00")), "the grace edge counts");
        assertFalse(TeamStatsRoutes.onTime(DAY, 9, utc("00:10:01")));
        assertFalse(TeamStatsRoutes.onTime(DAY, 9, utc("01:00:00")), "an hour late");
    }

    private static TeamStatsRoutes.Job job(int status, long amount, Instant in, Integer rating) {
        return new TeamStatsRoutes.Job((short) status, amount, DAY, 9, in, rating);
    }

    @Test
    void tallyCountsDoneMoneyRatingsAndArrivalsAndSkipsCancelledAndUnpaid() {
        TeamStatsRoutes.Tally t = new TeamStatsRoutes.Tally()
                .add(job(3, 150_000, utc("00:05:00"), 5))
                .add(job(3, 100_000, utc("00:30:00"), 4))
                .add(job(2, 90_000, null, null))
                .add(job(-1, 80_000, utc("00:00:00"), 1))
                .add(job(0, 70_000, null, null));
        Map<String, Object> m = t.json();
        assertEquals(3L, m.get("jobs_assigned"));
        assertEquals(2L, m.get("jobs_done"));
        assertEquals(1L, m.get("jobs_cancelled"));
        assertEquals(250_000L, m.get("revenue"), "only done jobs earn; a cancelled one never does");
        assertEquals(4.5, m.get("rating_avg"));
        assertEquals(2L, m.get("rating_count"));
        assertEquals(2L, m.get("checked_in"));
        assertEquals(1L, m.get("on_time"));
        assertEquals(0.5, m.get("on_time_rate"));
    }

    @Test
    void emptyTallyHasNoRatesAndRatingsRoundToOneDecimal() {
        Map<String, Object> empty = new TeamStatsRoutes.Tally().json();
        assertNull(empty.get("rating_avg"));
        assertNull(empty.get("on_time_rate"));
        assertEquals(0L, empty.get("revenue"));
        Map<String, Object> m = new TeamStatsRoutes.Tally().add(job(3, 0, null, 5)).add(job(3, 0, null, 4)).add(job(3, 0, null, 4)).json();
        assertEquals(4.3, m.get("rating_avg"));
        Map<String, Object> rate = new TeamStatsRoutes.Tally().add(job(2, 0, utc("00:00:00"), null)).add(job(2, 0, utc("05:00:00"), null))
                .add(job(2, 0, utc("05:00:00"), null)).json();
        assertEquals(0.333, rate.get("on_time_rate"));
    }

    @Test
    void noticeAudiencesAndInput() {
        assertEquals(List.of("all", "leaders"), TeamCommsRoutes.audiencesFor(true));
        assertEquals(List.of("all", "workers"), TeamCommsRoutes.audiencesFor(false));
        String[] ok = TeamCommsRoutes.validNotice(new TeamCommsRoutes.NoticeInput("leaders", "  내일 일정  ", " 7시 집합 ", false, null));
        assertEquals(List.of("leaders", "내일 일정", "7시 집합"), List.of(ok));
        for (TeamCommsRoutes.NoticeInput bad : List.of(
                new TeamCommsRoutes.NoticeInput("customers", "t", "b", false, null),
                new TeamCommsRoutes.NoticeInput("all", "   ", "b", false, null),
                new TeamCommsRoutes.NoticeInput("all", "t", "", false, null),
                new TeamCommsRoutes.NoticeInput("all", "가".repeat(TeamCommsRoutes.TITLE_MAX + 1), "b", false, null),
                new TeamCommsRoutes.NoticeInput("all", "t", "b".repeat(TeamCommsRoutes.BODY_MAX + 1), false, null))) {
            assertThrows(ApiError.class, () -> TeamCommsRoutes.validNotice(bad), bad.toString());
        }
    }
}
