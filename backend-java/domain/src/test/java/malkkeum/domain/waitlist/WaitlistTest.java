package malkkeum.domain.waitlist;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.waitlist.Waitlist.SlotRange;
import malkkeum.domain.waitlist.Waitlist.WaitEntry;
import org.junit.jupiter.api.Test;

class WaitlistTest {
    private static SlotRange range(int day, long start, long end) { return new SlotRange(LocalDate.of(2026, 11, day), start, end); }

    private static WaitEntry entry(long id, SlotRange r, int minute, boolean liveOffer) {
        return new WaitEntry(id, r, Instant.parse("2026-11-01T00:00:00Z").plus(Duration.ofMinutes(minute)), liveOffer);
    }

    private static WaitEntry entry(long id, SlotRange r, int minute) { return entry(id, r, minute, false); }

    @Test
    void overlapNeedsSameDayAndSharedHour() {
        assertTrue(range(12, 9, 12).overlaps(range(12, 11, 13)));
        assertFalse(range(12, 9, 12).overlaps(range(12, 12, 14)), "end is exclusive");
        assertFalse(range(12, 9, 12).overlaps(range(13, 9, 12)));
    }

    @Test
    void rangeValidation() {
        assertDoesNotThrow(() -> range(12, 9, 12).validate());
        assertEquals(DomainError.outOfRange("slot_hours"), err(() -> range(12, 12, 12).validate()));
        err(() -> range(12, 20, 25).validate());
    }

    @Test
    void firstJoinedOverlappingEntryWins() {
        SlotRange freed = range(12, 10, 11);
        List<WaitEntry> q = List.of(entry(1, range(13, 9, 12), 0), entry(2, range(12, 9, 11), 1), entry(3, range(12, 10, 12), 2));
        assertEquals(Optional.of(1), Waitlist.pickNextOffer(q, freed));
    }

    @Test
    void entriesWithLiveOfferAreSkipped() {
        SlotRange freed = range(12, 10, 11);
        List<WaitEntry> q = List.of(entry(1, range(12, 9, 12), 0, true), entry(2, range(12, 9, 12), 1));
        assertEquals(Optional.of(1), Waitlist.pickNextOffer(q, freed));
    }

    @Test
    void noMatchReturnsNone() {
        assertEquals(Optional.empty(), Waitlist.pickNextOffer(List.of(entry(1, range(12, 15, 17), 0)), range(12, 9, 10)));
    }

    @Test
    void holdIsFifteenMinutesAndClosesAtExpiry() {
        Instant at = Instant.parse("2026-11-01T00:00:00Z");
        Instant exp = Waitlist.offerExpiresAt(at);
        assertEquals(Duration.ofMinutes(15), Duration.between(at, exp));
        assertDoesNotThrow(() -> Waitlist.checkOfferOpen(exp, at.plus(Duration.ofMinutes(14))));
        assertEquals(DomainError.offerExpired(), err(() -> Waitlist.checkOfferOpen(exp, exp)));
    }
}
