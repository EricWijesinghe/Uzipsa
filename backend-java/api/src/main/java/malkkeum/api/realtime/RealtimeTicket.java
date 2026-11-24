package malkkeum.api.realtime;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Socket tickets: the WebSocket opens with a 30-second, single-use ticket instead of the access token, so the
 * long-lived credential never appears in a URL. rust: realtime_ticket.rs (the route and the socket land in phase 5).
 */
public final class RealtimeTicket {
    public static final Duration TICKET_TTL = Duration.ofSeconds(30);

    private RealtimeTicket() {}

    /** {@code POST /v1/realtime/ticket} body: a fresh ticket bound to the caller's id, role and session epoch. */
    public static Map<String, Object> issueTicket(JdbcClient db, Auth.CallerEpoch who) {
        Auth.OpaqueToken t = Auth.newRefreshToken(); // same 256-bit opaque form as refresh tokens; only the hash is kept
        Sql.on(db, "INSERT INTO realtime_tickets (token_hash, subject, role, expires_at, epoch) VALUES ($1, $2, $3, now() + make_interval(secs => $4), $5)",
                t.hash(), who.caller().id(), who.caller().role().asStr(), (double) TICKET_TTL.toSeconds(), who.epoch()).update();
        Map<String, Object> body = new TreeMap<>();
        body.put("ticket", t.token());
        body.put("expires_in", TICKET_TTL.toSeconds());
        return body;
    }

    /** Spends a ticket. The row is deleted in the same statement that reads it, so a second use finds nothing. */
    public static Auth.Caller consumeTicket(JdbcClient db, String ticket) { return redeem(db, ticket).caller(); }

    private record Row(UUID subject, String role, Integer epoch) {}

    /**
     * Spends a ticket and returns its owner and session epoch. A staff ticket opens a socket only while the account is
     * active and its session is current; any other ticket only while its owner still has a signed-in device.
     */
    public static Auth.CallerEpoch redeem(JdbcClient db, String ticket) {
        Row row = Sql.on(db, "DELETE FROM realtime_tickets WHERE token_hash = $1 AND expires_at > now() RETURNING subject, role, epoch",
                Auth.sha256Hex(ticket.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, Integer.class)))
                .optional().orElseThrow(ApiError::unauthorized);
        Auth.Role role = Auth.Role.parse(row.role()).orElseThrow(ApiError::unauthorized);
        if (role.isStaff()) {
            // A staff ticket without an epoch (issued before the column existed) is refused: `session_epoch = NULL` is never true.
            boolean live = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM staff WHERE id = $1 AND active AND session_epoch = $2)", row.subject(), row.epoch())
                    .query(Boolean.class).single();
            if (!live) throw ApiError.unauthorized();
        } else if (!hasSignedInDevice(db, row.subject())) {
            throw ApiError.unauthorized();
        }
        return new Auth.CallerEpoch(new Auth.Caller(row.subject(), role), Optional.ofNullable(row.epoch()).orElse(0));
    }

    /** True while {@code subject} holds a live refresh token (sign-out everywhere and deletions revoke them all). */
    public static boolean hasSignedInDevice(JdbcClient db, UUID subject) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM refresh_tokens WHERE subject = $1 AND revoked_at IS NULL AND rotated_at IS NULL AND expires_at > now())", subject)
                .query(Boolean.class).single();
    }
}
