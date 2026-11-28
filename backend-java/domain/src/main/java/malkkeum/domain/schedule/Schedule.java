package malkkeum.domain.schedule;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import malkkeum.domain.DomainError;

/** Booking date window, arrival slots and slot capacity. rust: schedule.rs */
public final class Schedule {
    /** Spec rule 2: bookable from tomorrow up to 60 days ahead. */
    public static final long MAX_DAYS_AHEAD = 60;
    /** Arrival windows (start hour) for fixed / unit services. */
    public static final List<Integer> STANDARD_SLOTS = List.of(8, 9, 13, 14);
    /** Arrival windows for quote services: morning 08-09, afternoon 13-14. */
    public static final List<Integer> QUOTE_SLOTS = List.of(8, 13);
    private static final int NOON = 12;

    private Schedule() {}

    public enum DayPart {
        @JsonProperty("morning") MORNING,
        @JsonProperty("afternoon") AFTERNOON
    }

    /** {@code startHour} is a u8. */
    public static DayPart dayPart(int startHour) { return startHour < NOON ? DayPart.MORNING : DayPart.AFTERNOON; }

    public static void checkDate(LocalDate today, LocalDate visit) {
        long days = ChronoUnit.DAYS.between(today, visit);
        if (days < 1 || days > MAX_DAYS_AHEAD) throw DomainError.dateOutOfRange(MAX_DAYS_AHEAD);
    }

    public static void checkSlot(boolean isQuote, int startHour) {
        if (!(isQuote ? QUOTE_SLOTS : STANDARD_SLOTS).contains(startHour)) throw DomainError.invalidSlot();
    }

    /** Capacity (u32) is configured per slot in admin (decision #6). Null = unlimited. */
    public static void checkCapacity(long alreadyBooked, Long capacity) {
        if (capacity != null && alreadyBooked >= capacity) throw DomainError.slotFull();
    }
}
