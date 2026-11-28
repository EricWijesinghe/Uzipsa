package malkkeum.domain.schedule;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import malkkeum.domain.DomainError;
import malkkeum.domain.schedule.Schedule.DayPart;
import org.junit.jupiter.api.Test;

class ScheduleTest {
    private static LocalDate d(int y, int m, int day) { return LocalDate.of(y, m, day); }

    @Test
    void dateWindow() {
        LocalDate today = d(2026, 11, 10);
        assertEquals(DomainError.dateOutOfRange(60), err(() -> Schedule.checkDate(today, today)));
        assertDoesNotThrow(() -> Schedule.checkDate(today, d(2026, 11, 11)));
        assertDoesNotThrow(() -> Schedule.checkDate(today, d(2027, 1, 9))); // +60
        err(() -> Schedule.checkDate(today, d(2027, 1, 10))); // +61
    }

    @Test
    void slotsByKind() {
        assertDoesNotThrow(() -> Schedule.checkSlot(false, 9));
        assertEquals(DomainError.invalidSlot(), err(() -> Schedule.checkSlot(false, 10)));
        assertDoesNotThrow(() -> Schedule.checkSlot(true, 13));
        err(() -> Schedule.checkSlot(true, 9));
        assertEquals(DayPart.AFTERNOON, Schedule.dayPart(14));
    }

    @Test
    void capacity() {
        assertDoesNotThrow(() -> Schedule.checkCapacity(2, 3L));
        assertEquals(DomainError.slotFull(), err(() -> Schedule.checkCapacity(3, 3L)));
        assertDoesNotThrow(() -> Schedule.checkCapacity(99, null));
    }
}
