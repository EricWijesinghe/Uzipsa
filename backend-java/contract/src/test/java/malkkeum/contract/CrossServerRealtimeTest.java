package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The Rust and Java nodes as replicas of one service (02 §2.4): both on one database, each LISTENs on malkkeum_events,
 * and an event sent on one reaches the sockets of the other exactly once (rust: tests/platform.rs
 * events_reach_sockets_on_other_nodes_once, across implementations). Payloads past 7000 bytes travel through
 * realtime_events. Needs CONTRACT_REFERENCE_URL (the other server) next to CONTRACT_BASE_URL.
 */
class CrossServerRealtimeTest extends ChatSuite {
    private Target other;

    @BeforeEach
    void bothServers() {
        assumeTrue(Target.reference().isPresent(), "CONTRACT_REFERENCE_URL not set");
        other = Target.reference().get();
    }

    /** A message sent through {@code via} reaches sockets on {@code here} and {@code via}, once each. */
    private void exchange(Target here, Target via, String phone, String text) {
        String c = Common.login(via, phone, "customer")[0];
        String staff = (String) Common.staffToken("staff_consultant")[0];
        Ws mine = Ws.openAs(here, c);
        Ws desk = Ws.openAs(here, staff);
        Ws deskThere = Ws.openAs(via, staff);
        try {
            String thread = call(via, "POST", "/v1/chat/threads", c, Map.of("topic", "교차")).str("id");
            Common.Res sent = call(via, "POST", "/v1/chat/threads/" + thread + "/messages", c, Map.of("kind", "text", "text", text));
            assertEquals(200, sent.status(), sent.toString());
            JsonNode atMine = mine.next("chat.message");
            assertNotNull(atMine, "the customer's socket on the other node");
            assertEquals(sent.body(), atMine.path("data").path("message"));
            JsonNode atDesk = desk.next("chat.message");
            assertNotNull(atDesk, "staff sockets on the other node");
            assertEquals(sent.body(), atDesk.path("data").path("message"));
            assertNotNull(deskThere.next("chat.message"), "staff sockets on the sending node");
            assertNull(deskThere.next("chat.message", Duration.ofSeconds(2)), "no second copy from the node's own NOTIFY echo");
            assertNull(desk.next("chat.message", Duration.ofMillis(200)), "one copy on the other node");

            Common.Res reply = call(via, "POST", "/v1/chat/threads/" + thread + "/messages", staff, Map.of("kind", "text", "text", "답변"));
            assertEquals(200, reply.status(), reply.toString());
            JsonNode answer = mine.next("chat.message");
            assertNotNull(answer, "a staff reply (notify path) reaches the member on the other node");
            assertEquals(reply.body(), answer.path("data").path("message"));

            assertEquals(200, call(via, "POST", "/v1/chat/threads/" + thread + "/read", c, null).status());
            JsonNode read = desk.next("chat.read");
            assertNotNull(read);
            assertEquals("{\"type\":\"chat.read\",\"data\":{\"thread_id\":\"" + thread + "\"}}", read.toString());
        } finally {
            mine.close();
            desk.close();
            deskThere.close();
        }
    }

    @Test
    void eventsSentOnTheReferenceReachSocketsOnTheServerUnderTest() { exchange(app, other, "010-7100-0001", "안녕하세요 \"따옴표\" / \\ 😀"); }

    @Test
    void eventsSentOnTheServerUnderTestReachSocketsOnTheReference() { exchange(other, app, "010-7100-0002", "안녕하세요 \"따옴표\" / \\ 😀"); }

    @Test
    void largeEventsTravelThroughStoredPayloadsBothWays() {
        // 2000 four-byte characters: the wire text passes 7000 bytes, so only its realtime_events id is notified.
        String big = "😀".repeat(2000);
        long before = Common.count("SELECT count(*) FROM realtime_events");
        exchange(app, other, "010-7100-0003", big);
        long mid = Common.count("SELECT count(*) FROM realtime_events");
        assertTrue(mid > before, "the reference stored the payload");
        exchange(other, app, "010-7100-0004", big);
        assertTrue(Common.count("SELECT count(*) FROM realtime_events") > mid, "the server under test stored the payload");
    }
}
