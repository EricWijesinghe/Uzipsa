package malkkeum.domain.booking;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.cancelpolicy.CancelPolicy;

/** Booking status rules and the customer cancel quote. rust: booking.rs */
public final class Booking {
    private Booking() {}

    /** Customer-facing booking status. Numbers match the spec (0-3) and the DB. */
    public enum BookingStatus {
        @JsonProperty("consultation") CONSULTATION,
        @JsonProperty("confirmed") CONFIRMED,
        @JsonProperty("team_assigned") TEAM_ASSIGNED,
        @JsonProperty("completed") COMPLETED,
        @JsonProperty("cancelled") CANCELLED;

        public short asI16() {
            return switch (this) {
                case CONSULTATION -> 0;
                case CONFIRMED -> 1;
                case TEAM_ASSIGNED -> 2;
                case COMPLETED -> 3;
                case CANCELLED -> -1;
            };
        }

        public static Optional<BookingStatus> fromI16(int v) {
            return switch (v) {
                case 0 -> Optional.of(CONSULTATION);
                case 1 -> Optional.of(CONFIRMED);
                case 2 -> Optional.of(TEAM_ASSIGNED);
                case 3 -> Optional.of(COMPLETED);
                case -1 -> Optional.of(CANCELLED);
                default -> Optional.empty();
            };
        }

        /** Fixed / unit bookings start confirmed (paid); quote bookings start in consultation. */
        public static BookingStatus initial(boolean isQuote) { return isQuote ? CONSULTATION : CONFIRMED; }

        public boolean isTerminal() { return this == COMPLETED || this == CANCELLED; }

        /** The only legal moves. TeamAssigned to Confirmed covers un-assigning a pro. */
        public BookingStatus transition(BookingStatus to) {
            boolean ok = (this == CONSULTATION && to == CONFIRMED)
                    || (this == CONFIRMED && to == TEAM_ASSIGNED)
                    || (this == TEAM_ASSIGNED && (to == COMPLETED || to == CONFIRMED))
                    || (to == CANCELLED && !isTerminal());
            if (!ok) throw DomainError.invalidTransition();
            return to;
        }
    }

    /**
     * What a customer cancel costs. Consultation (no money taken yet) is always free; otherwise the policy decides.
     * Empty means the customer cannot cancel in-app (staff handle it).
     */
    public static Optional<CancelPolicy.Quote> cancelQuote(CancelPolicy policy, BookingStatus status, long daysBefore, long paid) {
        if (status == BookingStatus.CONSULTATION) return Optional.of(new CancelPolicy.Quote(CancelPolicy.Outcome.FREE, 0, 0, 0));
        return policy.quote(daysBefore, paid);
    }
}
