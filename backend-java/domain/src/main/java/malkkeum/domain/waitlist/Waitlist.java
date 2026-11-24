package malkkeum.domain.waitlist;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.Text;

/** Waitlist for a full slot. When capacity frees, the first eligible entry gets a time-limited hold. rust: waitlist.rs */
public final class Waitlist {
    /** How long an offered slot is held for the customer to accept (minutes). */
    public static final long OFFER_HOLD_MINUTES = 15;
    private static final long MAX_HOUR = 24;

    private Waitlist() {}

    /** A date plus a half-open hour window {@code [startHour, endHour)} in KST (u32 hours). */
    public record SlotRange(LocalDate date, long startHour, long endHour) {
        public SlotRange {
            Text.u32("start_hour", startHour);
            Text.u32("end_hour", endHour);
        }

        public void validate() {
            if (startHour >= endHour || endHour > MAX_HOUR) throw DomainError.outOfRange("slot_hours");
        }

        /** True when both ranges fall on the same date and share at least one hour. */
        public boolean overlaps(SlotRange other) {
            return date.equals(other.date) && startHour < other.endHour && other.startHour < endHour;
        }
    }

    /** {@code hasLiveOffer}: an entry with a live offer is not offered a second slot at the same time. */
    public record WaitEntry(long customerId, SlotRange range, Instant joinedAt, boolean hasLiveOffer) {}

    /**
     * Index of the entry that should receive the freed slot: first come, first served among entries whose range overlaps
     * the freed range and that have no live offer. {@code queue} must be in join order.
     */
    public static Optional<Integer> pickNextOffer(List<WaitEntry> queue, SlotRange freed) {
        for (int i = 0; i < queue.size(); i++) {
            WaitEntry e = queue.get(i);
            if (!e.hasLiveOffer() && e.range().overlaps(freed)) return Optional.of(i);
        }
        return Optional.empty();
    }

    /** Expiry instant for an offer made at {@code offeredAt}. */
    public static Instant offerExpiresAt(Instant offeredAt) { return offeredAt.plus(Duration.ofMinutes(OFFER_HOLD_MINUTES)); }

    /** An offer can be accepted only strictly before its expiry. */
    public static void checkOfferOpen(Instant expiresAt, Instant now) {
        if (!now.isBefore(expiresAt)) throw DomainError.offerExpired();
    }
}
