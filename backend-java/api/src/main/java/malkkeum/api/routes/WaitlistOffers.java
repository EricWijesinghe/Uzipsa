package malkkeum.api.routes;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Notify.Recipient;
import malkkeum.domain.DomainError;
import malkkeum.domain.schedule.Schedule;
import malkkeum.domain.waitlist.Waitlist;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Offers a freed seat to the first waiting customer and expires lapsed offers (the waitlist job). rust:
 * routes/waitlist.rs::{offer_for_slot, expire_pass}.
 */
@Component
public class WaitlistOffers {
    public static final String JOB = "waitlist";
    public static final long EVERY_SECS = 60;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Notify notify;

    public WaitlistOffers(JdbcClient db, TransactionTemplate tx, Config cfg, Notify notify) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.notify = notify;
    }

    private record Offer(UUID entry, UUID user, Instant expires) {}

    /** Offers a freed seat in {@code hour} on {@code date} to the first waiting entry, if the slot has room. One offer per call. */
    public void offerForSlot(LocalDate date, int hour) {
        // Consult-first: no seat can be promised (see join); staff take the seat with a payment request.
        if (Consult.enabled(db, cfg)) return;
        Optional<Offer> made = tx.execute(s -> {
            Util.SlotCount c = Util.lockAndCountSlot(db, date, hour, null);
            try {
                Schedule.checkCapacity(c.used(), c.capacity());
            } catch (DomainError full) {
                return Optional.<Offer>empty();
            }
            record Q(UUID id, UUID user, Instant joined) {}
            List<Q> queue = Sql.on(db, """
                    SELECT id, user_id, joined_at FROM waitlist_entries
                             WHERE status = 'waiting' AND visit_date = $1 AND start_hour <= $2 AND end_hour > $2
                             ORDER BY joined_at, id""", date, (short) hour)
                    .query((rs, n) -> new Q(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, OffsetDateTime.class).toInstant()))
                    .list();
            Waitlist.SlotRange freed = new Waitlist.SlotRange(date, hour, hour + 1L);
            // customer_id carries the queue position here, not a customer; pick_next_offer only needs order.
            List<Waitlist.WaitEntry> entries = new ArrayList<>();
            for (int i = 0; i < queue.size(); i++) entries.add(new Waitlist.WaitEntry(i, freed, queue.get(i).joined(), false));
            Optional<Integer> idx = Waitlist.pickNextOffer(entries, freed);
            if (idx.isEmpty()) return Optional.<Offer>empty();
            Q q = queue.get(idx.get());
            Instant now = Instant.now();
            Instant expires = Waitlist.offerExpiresAt(now);
            Sql.on(db, "UPDATE waitlist_entries SET status = 'offered', offered_at = $2, offer_expires_at = $3 WHERE id = $1",
                    q.id(), BookingCore.utc(now), BookingCore.utc(expires)).update();
            return Optional.of(new Offer(q.id(), q.user(), expires));
        });
        made.ifPresent(o -> notify.notify(Recipient.user(o.user()), "waitlist.offer", "빈 자리가 생겼어요", "15분 안에 예약을 확정해 주세요.",
                Json.obj("waitlist_id", o.entry().toString(), "expires_at", o.expires().toString())));
    }

    /** Expires lapsed offers and re-offers their seats to the next waiter. */
    public long expirePass() {
        record Slot(LocalDate date, short hour) {}
        List<Slot> lapsed = db.sql("""
                UPDATE waitlist_entries SET status = 'expired' WHERE status = 'offered' AND offer_expires_at <= now()
                         RETURNING visit_date, start_hour""").query((rs, n) -> new Slot(rs.getObject(1, LocalDate.class), rs.getShort(2))).list();
        for (Slot s : lapsed) Util.bestEffort("waitlist re-offer after expiry", () -> offerForSlot(s.date(), s.hour()));
        return lapsed.size();
    }
}
