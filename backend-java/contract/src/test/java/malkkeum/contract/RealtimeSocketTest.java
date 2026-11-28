package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The live-event socket. The upgrade tests are rust: tests/realtime_ticket.rs (socket_upgrade_takes_a_ticket_once_and_still_takes_the_old_token,
 * deprecated_token_socket_refuses_a_staff_session_that_ended, removed_member_ticket_is_refused with the team row ended
 * in SQL: the partner team route lands with the partner slice). The others pin realtime.rs::pump from the outside:
 * frames are {"type","data"}, a socket hears only its owner's events, the 401 envelope before the upgrade, and the
 * 1008 "session ended" close once a session ends (the re-check runs every 60 s, so that test waits up to 70 s).
 */
class RealtimeSocketTest extends ChatSuite {
    private String ticket(String token) {
        Common.Res b = call(app, "POST", "/v1/realtime/ticket", token, null);
        assertEquals(200, b.status(), b.toString());
        return b.str("ticket");
    }

    @Test
    void socketUpgradeTakesATicketOnceAndStillTakesTheOldToken() {
        String token = Common.login(app, "010-7000-0003", "customer")[0];
        String ticket = ticket(token);
        assertEquals(101, Ws.upgradeStatus(app, "ticket=" + ticket));
        assertEquals(401, Ws.upgradeStatus(app, "ticket=" + ticket), "reused ticket");
        assertEquals(101, Ws.upgradeStatus(app, "token=" + token), "deprecated form");
        assertEquals(401, Ws.upgradeStatus(app, ""), "no credential");
    }

    @Test
    void deprecatedTokenSocketRefusesAStaffSessionThatEnded() {
        Object[] staff = Common.staffToken("staff_admin");
        Common.exec("UPDATE staff SET session_epoch = session_epoch + 1 WHERE id = $1", staff[1]);
        assertEquals(401, Ws.upgradeStatus(app, "token=" + staff[0]), "ended staff session");
    }

    @Test
    void removedMemberTicketIsRefused() {
        UUID pro = UUID.randomUUID();
        Common.exec("INSERT INTO pros (id, name, phone, status) VALUES ($1, 'P', '01070000012', 'verified')", pro);
        UUID member = Common.one("INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, 'M', '01070000013', 'member', 'active') RETURNING id", pro);
        String token = Common.login(app, "010-7000-0013", "partner")[0];
        assertEquals("member", Common.payload(token).path("role").asString(""), "the invited phone signs in as the member");
        String ticket = ticket(token);
        // What DELETE /v1/partner/team/{id} does to the member's sign-in (partner.rs::remove_member).
        Common.exec("UPDATE team_members SET invite_status = 'removed' WHERE id = $1", member);
        Common.exec("UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1", member);
        assertEquals(401, Ws.upgradeStatus(app, "ticket=" + ticket), "removed member's ticket");
    }

    @Test
    void refusedUpgradesAnswerTheErrorEnvelope() {
        Ws.Upgrade r = Ws.upgrade(app, "ticket=nope");
        assertEquals(401, r.status());
        assertEquals("unauthorized", Common.JSON.readTree(r.body()).path("error").path("code").asString(""));
        Ws.Upgrade plain = Ws.upgrade(app, "");
        assertEquals(401, plain.status(), "no credential: the envelope, never an upgrade");
        assertEquals("unauthorized", Common.JSON.readTree(plain.body()).path("error").path("code").asString(""));
    }

    @Test
    void aSocketHearsItsOwnersEventsAsTypeAndData() {
        String[] c = Common.login(app, "010-7000-0021", "customer");
        String[] other = Common.login(app, "010-7000-0022", "customer");
        Object[] staff = Common.staffToken("staff_consultant");
        Ws mine = Ws.openAs(app, c[0]);
        Ws theirs = Ws.openAs(app, other[0]);
        Ws desk = Ws.openAs(app, (String) staff[0]);
        try {
            String thread = call(app, "POST", "/v1/chat/threads", c[0], Map.of("topic", "청소 문의")).str("id");
            Common.Res sent = call(app, "POST", "/v1/chat/threads/" + thread + "/messages", c[0], Map.of("kind", "text", "text", " 안녕하세요 "));
            assertEquals(200, sent.status(), sent.toString());

            JsonNode own = mine.next("chat.message");
            assertNotNull(own, "the sender's own socket hears the message");
            assertEquals(java.util.Set.of("type", "data"), keys(own));
            assertEquals(sent.body(), own.path("data").path("message"), "the message row as the route returned it");
            JsonNode atDesk = desk.next("chat.message");
            assertNotNull(atDesk, "staff hear every member message");
            assertEquals(sent.body(), atDesk.path("data").path("message"));

            assertEquals(200, call(app, "POST", "/v1/chat/threads/" + thread + "/read", c[0], null).status());
            JsonNode read = desk.next("chat.read");
            assertNotNull(read);
            assertEquals("{\"type\":\"chat.read\",\"data\":{\"thread_id\":\"" + thread + "\"}}", read.toString());

            Common.Res reply = call(app, "POST", "/v1/chat/threads/" + thread + "/messages", (String) staff[0], Map.of("kind", "text", "text", "네, 확인했어요"));
            assertEquals(200, reply.status(), reply.toString());
            JsonNode answer = mine.next("chat.message");
            assertNotNull(answer, "staff replies reach the customer live");
            assertEquals(reply.body(), answer.path("data").path("message"));
            assertNull(theirs.next("chat.message", Duration.ofSeconds(2)), "another customer hears nothing");
        } finally {
            mine.close();
            theirs.close();
            desk.close();
        }
    }

    @Test
    void aStaffSocketClosesWith1008OnceItsSessionEnds() {
        Object[] staff = Common.staffToken("staff_admin");
        String[] c = Common.login(app, "010-7000-0031", "customer");
        Ws desk = Ws.openAs(app, (String) staff[0]);
        Ws customer = Ws.openAs(app, c[0]);
        try {
            Common.exec("UPDATE staff SET session_epoch = session_epoch + 1 WHERE id = $1", staff[1]);
            assertEquals(200, call(app, "POST", "/v1/auth/logout-all", c[0], null).status());
            Ws.Closed d = desk.closed(Duration.ofSeconds(70));
            assertEquals(new Ws.Closed(1008, "session ended"), d);
            Ws.Closed cc = customer.closed(Duration.ofSeconds(10));
            assertEquals(new Ws.Closed(1008, "session ended"), cc, "a customer with no signed-in device left");
        } finally {
            desk.close();
            customer.close();
        }
    }

    @Test
    void longInboundMessagesAreIgnoredAndTheSocketStaysOpen() {
        String[] c = Common.login(app, "010-7000-0041", "customer");
        Ws mine = Ws.openAs(app, c[0]);
        try {
            // Far past the server's inbound message buffer (application.properties): read in parts and dropped.
            mine.sendJunk(100_000);
            String thread = call(app, "POST", "/v1/chat/threads", c[0], Map.of("topic", "긴 메시지")).str("id");
            assertEquals(200, call(app, "POST", "/v1/chat/threads/" + thread + "/messages", c[0], Map.of("kind", "text", "text", "after")).status());
            assertNotNull(mine.next("chat.message"), "the socket still hears its owner's events");
        } finally {
            mine.close();
        }
    }

    private static java.util.Set<String> keys(JsonNode n) {
        java.util.Set<String> out = new java.util.HashSet<>();
        n.propertyNames().forEach(out::add);
        return out;
    }
}
