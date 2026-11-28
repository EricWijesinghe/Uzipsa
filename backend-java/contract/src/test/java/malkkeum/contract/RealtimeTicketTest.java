package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/realtime_ticket.rs — socket tickets: issue, single use, expiry, role binding. The Rust tests spend the
 * ticket with realtime_ticket::consume_ticket; here {@link #consume} runs that function's SQL, so what is checked is the
 * row the server under test wrote. The socket-upgrade tests and removed_member_ticket_is_refused (partner team
 * removal) land with the realtime and partner phases.
 */
class RealtimeTicketTest extends AuthSuite {
    private String issue(String token) {
        Common.Res b = call(app, "POST", "/v1/realtime/ticket", token, null);
        assertEquals(200, b.status(), b.toString());
        assertEquals(30, b.body().get("expires_in").asInt());
        return b.str("ticket");
    }

    /** realtime_ticket::redeem: [subject, role] of a ticket that may open a socket now, or null (the ticket is spent either way). */
    static String[] consume(String ticket) {
        List<List<Object>> r = Common.rows("DELETE FROM realtime_tickets WHERE token_hash = $1 AND expires_at > now() RETURNING subject, role, epoch", Common.sha256Hex(ticket));
        if (r.isEmpty()) return null;
        UUID id = (UUID) r.get(0).get(0);
        String role = (String) r.get(0).get(1);
        Object epoch = r.get(0).get(2);
        if (!List.of("customer", "pro", "member", "staff_admin", "staff_consultant").contains(role)) return null;
        boolean ok = role.startsWith("staff_")
                ? Boolean.TRUE.equals(Common.one("SELECT EXISTS (SELECT 1 FROM staff WHERE id = $1 AND active AND session_epoch = $2)", id, epoch))
                : Boolean.TRUE.equals(Common.one("SELECT EXISTS (SELECT 1 FROM refresh_tokens WHERE subject = $1 AND revoked_at IS NULL AND rotated_at IS NULL AND expires_at > now())", id));
        return ok ? new String[] {id.toString(), role} : null;
    }

    @Test
    void ticketIsIssuedToTheCallerAndConsumedOnce() {
        String[] login = Common.login(app, "010-7000-0001", "customer");
        String ticket = issue(login[0]);
        assertEquals(64, ticket.length(), "256-bit opaque, hex");
        String[] auth = consume(ticket);
        assertEquals(login[1], auth[0]);
        assertEquals("customer", auth[1]);
        assertNull(consume(ticket), "a spent ticket is refused");
    }

    @Test
    void ticketNeedsAnAccessToken() { assertEquals(401, call(app, "POST", "/v1/realtime/ticket", null, null).status()); }

    @Test
    void expiredTicketIsRefused() {
        String ticket = issue(Common.login(app, "010-7000-0002", "customer")[0]);
        Common.exec("UPDATE realtime_tickets SET expires_at = now() - interval '1 second'");
        assertNull(consume(ticket));
    }

    @Test
    void ticketKeepsTheRoleItWasIssuedFor() {
        Object[] st = Common.staffToken("staff_consultant");
        String[] auth = consume(issue((String) st[0]));
        assertEquals(st[1].toString(), auth[0]);
        assertEquals("staff_consultant", auth[1], "a staff ticket never grants a customer role");
    }

    @Test
    void staffTicketDiesWithTheSessionItWasIssuedIn() {
        Object[] st = Common.staffToken("staff_admin");
        String token = (String) st[0];
        UUID id = (UUID) st[1];
        String ticket = issue(token);
        assertEquals(200, call(app, "POST", "/v1/auth/logout-all", token, null).status(), "sign out everywhere (owner::end_sessions_tx)");
        assertNull(consume(ticket), "ended session's ticket");
        assertEquals(0, count("SELECT count(*) FROM realtime_tickets WHERE subject = $1", id), "ending the sessions deletes the tickets");

        Common.exec("UPDATE staff SET session_epoch = 0 WHERE id = $1", id);
        ticket = issue(token);
        Common.exec("UPDATE staff SET session_epoch = session_epoch + 1 WHERE id = $1", id);
        assertNull(consume(ticket), "epoch moved on");

        Common.exec("UPDATE staff SET session_epoch = 0 WHERE id = $1", id);
        ticket = issue(token);
        Common.exec("UPDATE staff SET active = false WHERE id = $1", id);
        assertNull(consume(ticket), "inactive account");

        Common.exec("UPDATE staff SET active = true WHERE id = $1", id);
        assertEquals(id.toString(), consume(issue(token))[0], "current session");
    }

    @Test
    void customerTicketDiesWithSignOutEverywhere() {
        String token = Common.login(app, "010-7000-0011", "customer")[0];
        String ticket = issue(token);
        assertEquals(200, call(app, "POST", "/v1/auth/logout-all", token, null).status());
        assertNull(consume(ticket), "signed-out customer's ticket");
    }
}
