package malkkeum.api.routes;

import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The booking event log (migration 9070): status, stage, team progress, assignment, money and message changes, one row
 * each. The id is the team app's sync cursor; a client op id makes an offline retry land once.
 */
public final class BookingEvents {
    private BookingEvents() {}

    /**
     * Appends an event and returns its id. When the client op id is already logged nothing is written and the first
     * row's id comes back, so a retried offline op is applied once. An op id already logged for another booking or
     * actor is a client bug or a leaked id: 409 {@code client_op_reused}, never the other event's id.
     */
    public static long append(JdbcClient db, UUID booking, String kind, String from, String to, String actorRole, UUID actorId,
            String clientOpId, Object data) {
        List<Long> id = Sql.on(db, """
                INSERT INTO booking_events (booking_id, kind, from_value, to_value, actor_role, actor_id, client_op_id, data)
                 VALUES ($1, $2, $3, $4, $5, $6, $7, $8) ON CONFLICT (client_op_id) DO NOTHING RETURNING id""",
                booking, kind, from, to, actorRole, actorId, clientOpId, Sql.jsonb(data)).query(Long.class).list();
        if (!id.isEmpty()) return id.get(0);
        return Sql.on(db, "SELECT id FROM booking_events WHERE client_op_id = $1 AND booking_id = $2 AND actor_id IS NOT DISTINCT FROM $3::uuid",
                clientOpId, booking, actorId).query(Long.class).optional().orElseThrow(() -> ApiError.conflict("client_op_reused"));
    }
}
