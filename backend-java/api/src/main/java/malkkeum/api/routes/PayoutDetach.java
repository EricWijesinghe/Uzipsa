package malkkeum.api.routes;

import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Takes a booking's pending settlement out of an unsent payout batch before a cancel or refund; refused while that batch
 * may be at Toss. rust: routes/payouts.rs::{detach_booking, at_provider}.
 */
// shortcut: the payouts slice owns the rest of payouts.rs; this is the one step the cancel path needs.
public final class PayoutDetach {
    private PayoutDetach() {}

    static boolean atProvider(String state, String failure) { return state.equals("sent") || (state.equals("requested") && failure != null); }

    /** Call inside the caller's transaction (it holds the booking row lock). */
    public static void detachBooking(JdbcClient tx, UUID booking) {
        record Batch(UUID id, String state, String failure, boolean notSent) {}
        List<Batch> batches = Sql.on(tx, """
                SELECT p.id, p.state, p.failure_reason, p.owner_not_sent_at IS NOT NULL FROM payouts p
                         WHERE p.id IN (SELECT payout_id FROM settlements WHERE booking_id = $1 AND state = 'pending' AND payout_id IS NOT NULL)
                         ORDER BY p.id FOR UPDATE""", booking)
                .query((rs, n) -> new Batch(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4))).list();
        if (batches.stream().anyMatch(b -> b.notSent() || atProvider(b.state(), b.failure()))) throw ApiError.conflict("settlement_in_transfer");
        Sql.on(tx, "UPDATE settlements SET payout_id = NULL WHERE booking_id = $1 AND state = 'pending' AND payout_id IS NOT NULL", booking).update();
        UUID[] ids = batches.stream().map(Batch::id).toArray(UUID[]::new);
        Sql.on(tx, "DELETE FROM payouts WHERE id = ANY($1) AND NOT EXISTS (SELECT 1 FROM settlements WHERE payout_id = payouts.id)", (Object) ids).update();
        Sql.on(tx, """
                UPDATE payouts p SET amount = t.amount, items = t.items, updated_at = now()
                         FROM (SELECT payout_id, sum(net)::bigint AS amount, count(*)::int AS items FROM settlements
                               WHERE payout_id = ANY($1) AND state = 'pending' GROUP BY payout_id) t
                         WHERE p.id = t.payout_id""", (Object) ids).update();
    }
}
