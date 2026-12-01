package malkkeum.api.realtime;

import jakarta.websocket.CloseReason;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.MessageHandler;
import jakarta.websocket.PongMessage;
import jakarta.websocket.Session;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import malkkeum.api.security.Auth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * One live socket: events for its owner, a ping every 25 s, reaped after 60 s without any inbound frame, closed when the
 * access token would expire (15 min), a session re-check every 60 s (1008 "session ended"), and 1012 "restarting" on
 * drain. One virtual thread per socket is the only writer. rust: realtime.rs::{pump, LiveSession}, realtime_heartbeat.rs.
 */
final class Socket extends Endpoint {
    private static final Logger LOG = LoggerFactory.getLogger(Socket.class);
    static final int HUB_CAPACITY = 1024;
    /** How often a socket re-checks its session, so a sign-out everywhere closes it within this time. */
    static final Duration EPOCH_RECHECK = Duration.ofSeconds(60);
    /** Sockets close when the access token would expire; clients reconnect with a fresh ticket. */
    static final Duration SOCKET_LIFETIME = Duration.ofMinutes(Auth.ACCESS_TTL_MIN);
    static final int CLOSE_POLICY = 1008;
    static final int CLOSE_RESTART = 1012;
    private static final Hub.Event CLOSED = new Hub.Event(Recipient.STAFF, "closed", null);

    /** The authenticated socket owner and the session epoch its credential was issued at. */
    record Live(Auth.CallerEpoch who, JdbcClient db, Hub hub) {
        /** False once the session has ended: staff by their epoch, other roles once no signed-in device is left. A failed lookup counts as ended. */
        boolean stillCurrent() {
            try {
                Auth.Caller c = who.caller();
                if (!c.role().isStaff()) return RealtimeTicket.hasSignedInDevice(db, c.id());
                return Auth.staffEpoch(db, c.id()).map(cur -> cur == who.epoch()).orElse(true);
            } catch (RuntimeException e) {
                LOG.warn("realtime session check failed; closing: {}", e.toString());
                return false;
            }
        }
    }

    private final BlockingQueue<Hub.Event> queue = new ArrayBlockingQueue<>(HUB_CAPACITY);
    private final AtomicBoolean lagged = new AtomicBoolean();
    private final Live live;
    private final Consumer<Hub.Event> sub;
    private volatile Heartbeat heartbeat;

    /**
     * Subscribes at once, before the upgrade answer goes out (rust: ws_handler takes hub.subscribe() before on_upgrade),
     * so an event sent right after the client sees 101 is never missed. {@link #release} undoes it if the upgrade fails.
     */
    Socket(Live live) {
        this.live = live;
        Auth.Caller who = live.who().caller();
        this.sub = e -> {
            if (e != Hub.RESYNC && e != Hub.DRAIN && !e.to().matches(who.id(), who.role())) return;
            // Client fell behind: the dropped event becomes a resync instead of silently missing.
            if (!queue.offer(e)) lagged.set(true);
        };
        live.hub().subscribe(sub);
        live.hub().join(this, who);
    }

    void release() {
        live.hub().unsubscribe(sub);
        live.hub().leave(this);
    }

    @Override
    public void onOpen(Session session, EndpointConfig config) {
        heartbeat = new Heartbeat(System.nanoTime());
        // Any inbound frame counts as life; the content is ignored, whatever its size (no buffering).
        session.addMessageHandler(String.class, (MessageHandler.Partial<String>) (text, last) -> heartbeat.heard(System.nanoTime()));
        session.addMessageHandler(ByteBuffer.class, (MessageHandler.Partial<ByteBuffer>) (data, last) -> heartbeat.heard(System.nanoTime()));
        session.addMessageHandler(PongMessage.class, (MessageHandler.Whole<PongMessage>) pong -> heartbeat.heard(System.nanoTime()));
        Thread.ofVirtual().name("realtime-socket").start(() -> {
            try {
                pump(session, live);
            } finally {
                release();
            }
        });
    }

    @Override
    public void onClose(Session session, CloseReason reason) { wake(); }

    @Override
    public void onError(Session session, Throwable thr) { wake(); }

    private void wake() {
        queue.clear();
        queue.offer(CLOSED);
    }

    private void pump(Session s, Live live) {
        long start = System.nanoTime();
        long expiry = start + SOCKET_LIFETIME.toNanos();
        // tokio intervals tick at once: the first ping and the first session check run on open.
        long nextPing = start;
        long nextCheck = start;
        try {
            while (s.isOpen()) {
                long now = System.nanoTime();
                if (live.hub().isDraining()) {
                    // 1012: the client should reconnect (to a healthy node) rather than treat this as an error.
                    close(s, CLOSE_RESTART, "restarting");
                    return;
                }
                if (now - expiry >= 0) {
                    // Rust sends an empty close frame (clients read 1005). Tomcat cannot send one: given 1005 it writes the
                    // code into the frame, which RFC 6455 forbids and clients fail as a protocol error (1006). 1000 is valid.
                    close(s, CloseReason.CloseCodes.NORMAL_CLOSURE.getCode(), "");
                    return;
                }
                if (now - nextPing >= 0) {
                    if (heartbeat.onTick(now) == Heartbeat.Beat.REAP) {
                        LOG.info("realtime socket silent past the pong timeout; closed");
                        s.close();
                        return;
                    }
                    s.getBasicRemote().sendPing(ByteBuffer.allocate(0));
                    nextPing += Heartbeat.PING_EVERY.toNanos();
                }
                if (now - nextCheck >= 0) {
                    if (!live.stillCurrent()) {
                        close(s, CLOSE_POLICY, "session ended");
                        return;
                    }
                    nextCheck += EPOCH_RECHECK.toNanos();
                }
                long wait = Math.min(Math.min(nextPing, nextCheck), expiry) - System.nanoTime();
                Hub.Event e = wait > 0 ? queue.poll(wait, TimeUnit.NANOSECONDS) : queue.poll();
                if (e == CLOSED) return;
                if (e == Hub.DRAIN || e == null) continue;
                if (lagged.getAndSet(false) || e == Hub.RESYNC) {
                    s.getBasicRemote().sendText(Hub.RESYNC_FRAME);
                    if (e == Hub.RESYNC) continue;
                }
                String text;
                try {
                    text = e.frame();
                } catch (IllegalArgumentException ex) {
                    continue;
                }
                s.getBasicRemote().sendText(text);
            }
        } catch (IOException | IllegalStateException e) {
            // The peer went away mid-send.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void close(Session s, int code, String reason) throws IOException {
        s.close(new CloseReason(CloseReason.CloseCodes.getCloseCode(code), reason));
    }
}
