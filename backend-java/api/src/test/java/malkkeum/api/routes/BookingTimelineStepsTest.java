package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.List;
import malkkeum.api.routes.BookingTimelineRoutes.Event;
import org.junit.jupiter.api.Test;

/** M6.2: which logged events become the customer's progress steps, in order, and what never reaches them. */
class BookingTimelineStepsTest {
    private static Instant t(int min) { return Instant.parse("2030-01-10T01:00:00Z").plusSeconds(60L * min); }

    private static List<Object> names(List<Event> events) { return BookingTimelineRoutes.steps(events).stream().map(m -> m.get("step")).toList(); }

    @Test
    void stepsComeInTheirOwnOrderAtTheirLatestTime() {
        List<Event> events = List.of(new Event("progress", "started", t(30)), new Event("assign", "crew-1", t(0)), new Event("progress", "arrived", t(20)),
                new Event("message", "visit_guide", t(10)), new Event("progress", "inspection_signed", t(50)), new Event("progress", "done", t(60)),
                new Event("assign", "crew-2", t(5)));
        assertEquals(List.of("assigned", "on_the_way", "arrived", "started", "inspection", "done"), names(events));
        assertEquals(t(5).toString(), BookingTimelineRoutes.steps(events).get(0).get("at"), "a reassignment moves the time");
    }

    @Test
    void anUnassignmentTakesTheStepAwayAndOtherMessagesAreNotSteps() {
        List<Event> events = List.of(new Event("assign", "crew-1", t(0)), new Event("assign", null, t(1)), new Event("message", "balance_request", t(2)),
                new Event("message", "team_memo", t(3)), new Event("money", "deposit_confirmed", t(4)));
        assertEquals(List.of(), names(events));
    }
}
