package malkkeum.api.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Auth;
import org.junit.jupiter.api.Test;

/** Recipient and NOTIFY wire forms (they cross between Rust and Java nodes), socket frames, the heartbeat. rust: realtime.rs, realtime_heartbeat.rs. */
class RealtimeUnitTest {
    private static final UUID U = UUID.fromString("0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b");
    private static final long SEC = 1_000_000_000L;

    @Test
    void recipientsUseSerdesAdjacentlyTaggedForm() {
        assertEquals("{\"kind\":\"user\",\"id\":\"" + U + "\"}", Recipient.user(U).wire());
        assertEquals("{\"kind\":\"pro\",\"id\":\"" + U + "\"}", Recipient.pro(U).wire());
        assertEquals("{\"kind\":\"member\",\"id\":\"" + U + "\"}", Recipient.member(U).wire());
        assertEquals("{\"kind\":\"staff\"}", Recipient.STAFF.wire());
        for (Recipient r : List.of(Recipient.user(U), Recipient.pro(U), Recipient.member(U), Recipient.STAFF)) {
            assertEquals(Optional.of(r), Recipient.parse(SerdeJson.parse(r.wire())));
        }
        assertEquals(Optional.empty(), Recipient.parse(SerdeJson.parse("{\"kind\":\"owner\",\"id\":\"" + U + "\"}")));
        assertEquals(Optional.empty(), Recipient.parse(SerdeJson.parse("{\"kind\":\"user\"}")));
        assertEquals(Optional.empty(), Recipient.parse(SerdeJson.parse("{\"kind\":\"user\",\"id\":\"nope\"}")));
    }

    @Test
    void socketsReceiveOnlyTheirOwnEvents() {
        UUID other = UUID.randomUUID();
        assertTrue(Recipient.user(U).matches(U, Auth.Role.CUSTOMER));
        assertFalse(Recipient.user(U).matches(U, Auth.Role.PRO), "same id, other role");
        assertFalse(Recipient.user(U).matches(other, Auth.Role.CUSTOMER));
        assertTrue(Recipient.pro(U).matches(U, Auth.Role.PRO));
        assertTrue(Recipient.member(U).matches(U, Auth.Role.MEMBER));
        assertTrue(Recipient.STAFF.matches(other, Auth.Role.STAFF_CONSULTANT));
        assertTrue(Recipient.STAFF.matches(other, Auth.Role.STAFF_ADMIN));
        assertFalse(Recipient.STAFF.matches(other, Auth.Role.CUSTOMER));
    }

    @Test
    void framesAreTypeThenDataWithSortedKeys() {
        Hub.Event e = new Hub.Event(Recipient.STAFF, "chat.read", Map.of("thread_id", "t", "b", 2L, "a", List.of()));
        assertEquals("{\"type\":\"chat.read\",\"data\":{\"a\":[],\"b\":2,\"thread_id\":\"t\"}}", e.frame());
        assertEquals("{\"type\":\"resync\"}", Hub.RESYNC_FRAME);
    }

    @Test
    void inlineWireIsSerdesStructOrder() {
        Hub hub = new Hub(null, null);
        String w = hub.inlineWire(new Hub.Event(Recipient.user(U), "chat.message", Map.of("z", 1L, "a", "x")));
        assertEquals("{\"origin\":\"" + hub.node() + "\",\"to\":{\"kind\":\"user\",\"id\":\"" + U + "\"},\"kind\":\"chat.message\",\"data\":{\"a\":\"x\",\"z\":1}}", w);
    }

    @Test
    void relayDeliversOtherNodesInlineEventsAndDropsOwnEchoesAndJunk() {
        Hub hub = new Hub(null, null);
        List<Hub.Event> got = new ArrayList<>();
        hub.subscribe(got::add);
        UUID otherNode = UUID.randomUUID();
        hub.relay("{\"origin\":\"" + otherNode + "\",\"to\":{\"kind\":\"staff\"},\"kind\":\"chat.read\",\"data\":{\"thread_id\":\"x\"}}");
        hub.relay("{\"origin\":\"" + hub.node() + "\",\"to\":{\"kind\":\"staff\"},\"kind\":\"chat.read\",\"data\":{}}");
        hub.relay("not json");
        hub.relay("{\"origin\":\"" + otherNode + "\",\"to\":{\"kind\":\"nobody\"},\"kind\":\"x\",\"data\":{}}");
        hub.relay("{\"origin\":\"" + otherNode + "\",\"kind\":\"x\"}");
        assertEquals(1, got.size());
        assertEquals("chat.read", got.get(0).kind());
        assertEquals(Recipient.STAFF, got.get(0).to());
        assertEquals("{\"type\":\"chat.read\",\"data\":{\"thread_id\":\"x\"}}", got.get(0).frame());
    }

    @Test
    void drainReachesSubscribersAndIsSticky() {
        Hub hub = new Hub(null, null);
        List<Hub.Event> got = new ArrayList<>();
        hub.subscribe(got::add);
        assertFalse(hub.isDraining());
        hub.drain();
        assertTrue(hub.isDraining());
        assertTrue(hub.awaitDrain(1));
        assertEquals(List.of(Hub.DRAIN), got);
    }

    @Test
    void silentPeerIsReapedOnTheFirstTickPastTheTimeout() {
        Heartbeat hb = new Heartbeat(0);
        long t = 0;
        while (hb.onTick(t) == Heartbeat.Beat.PING) t += Heartbeat.PING_EVERY.toNanos();
        // Ticks at 0, 25 and 50 are within 60s of the last frame; 75 is the first past it.
        assertEquals(75 * SEC, t);
    }

    @Test
    void peerThatAnswersEveryPingIsNeverReaped() {
        Heartbeat hb = new Heartbeat(0);
        for (int i = 0; i < 240; i++) {
            long t = i * Heartbeat.PING_EVERY.toNanos();
            assertEquals(Heartbeat.Beat.PING, hb.onTick(t));
            hb.heard(t);
        }
    }

    @Test
    void aLateFrameResetsTheSilenceClock() {
        Heartbeat hb = new Heartbeat(0);
        hb.heard(25 * SEC);
        assertEquals(Heartbeat.Beat.PING, hb.onTick(50 * SEC));
        assertEquals(Heartbeat.Beat.PING, hb.onTick(75 * SEC));
        assertEquals(Heartbeat.Beat.REAP, hb.onTick(100 * SEC));
    }
}
