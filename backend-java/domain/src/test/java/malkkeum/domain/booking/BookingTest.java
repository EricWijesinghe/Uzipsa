package malkkeum.domain.booking;

import static malkkeum.domain.Errors.err;
import static malkkeum.domain.booking.Booking.BookingStatus.CANCELLED;
import static malkkeum.domain.booking.Booking.BookingStatus.COMPLETED;
import static malkkeum.domain.booking.Booking.BookingStatus.CONFIRMED;
import static malkkeum.domain.booking.Booking.BookingStatus.CONSULTATION;
import static malkkeum.domain.booking.Booking.BookingStatus.TEAM_ASSIGNED;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.cancelpolicy.CancelPolicy;
import org.junit.jupiter.api.Test;

class BookingTest {
    @Test
    void roundtripNumbers() {
        for (BookingStatus s : BookingStatus.values()) assertEquals(Optional.of(s), BookingStatus.fromI16(s.asI16()));
        assertEquals(Optional.empty(), BookingStatus.fromI16(7));
    }

    @Test
    void legalAndIllegalTransitions() {
        assertEquals(CONFIRMED, CONSULTATION.transition(CONFIRMED));
        assertEquals(TEAM_ASSIGNED, CONFIRMED.transition(TEAM_ASSIGNED));
        assertEquals(COMPLETED, TEAM_ASSIGNED.transition(COMPLETED));
        assertEquals(DomainError.invalidTransition(), err(() -> CONFIRMED.transition(COMPLETED)));
        assertEquals(DomainError.invalidTransition(), err(() -> COMPLETED.transition(CANCELLED)));
        assertEquals(DomainError.invalidTransition(), err(() -> CANCELLED.transition(CONFIRMED)));
        assertEquals(CANCELLED, TEAM_ASSIGNED.transition(CANCELLED));
    }

    @Test
    void consultationIsFreeAndClosedPolicyBlocksSelfServe() {
        CancelPolicy p = CancelPolicy.defaults();
        CancelPolicy.Quote q = Booking.cancelQuote(p, CONSULTATION, 0, 0).orElseThrow();
        assertEquals(0, q.fee());
        assertEquals(0, q.refund());
        assertEquals(Optional.empty(), Booking.cancelQuote(p, CONFIRMED, 1, 45_000));
        assertEquals(45_000, Booking.cancelQuote(p, CONFIRMED, 2, 45_000).orElseThrow().refund());
    }

    // Java-only.

    @Test
    void statusJsonIsSnakeCase() {
        assertEquals("\"team_assigned\"", Serde.MAPPER.writeValueAsString(TEAM_ASSIGNED));
        assertEquals(CANCELLED, Serde.read("\"cancelled\"", BookingStatus.class));
    }
}
