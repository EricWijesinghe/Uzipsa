package malkkeum.api.realtime;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Per-process event hub. {@link #send} delivers to sockets on this node at once and queues the event for
 * {@code pg_notify} on {@link #CHANNEL}. Every node listens and re-broadcasts what other nodes sent. Payloads that would
 * not fit a NOTIFY are stored in `realtime_events` and only their id is sent. After a listener outage the node
 * broadcasts resync, because events sent in the gap were missed. The wire is the Rust one, so Rust and Java nodes share
 * one channel. rust: realtime.rs (Hub, publish_loop, publish, listen_loop, relay, fetch_stored).
 */
@Component
public class Hub implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(Hub.class);
    static final int PUBLISH_QUEUE = 1024;
    public static final String CHANNEL = "malkkeum_events";
    /** Postgres rejects NOTIFY payloads of 8000 bytes or more; keep a margin. */
    static final int NOTIFY_INLINE_MAX = 7000;
    static final long LISTEN_BACKOFF_MIN_MS = 250;
    static final long LISTEN_BACKOFF_MAX_MS = 30_000;
    /** How long one wait for notifications lasts before the drain flag is looked at again. */
    private static final int LISTEN_POLL_MS = 500;

    /** An event for sockets: {@code to} filters the sockets, {@code kind} and {@code data} go out as {"type","data"}. */
    public record Event(Recipient to, String kind, Object data) {
        /** The socket frame, struct order type then data (data keys sorted, as serde_json::Value writes them). */
        public String frame() { return "{\"type\":" + SerdeJson.write(kind) + ",\"data\":" + SerdeJson.write(data) + "}"; }
    }

    /** Marker event: some events may have been missed, so clients refetch ({"type":"resync"}). */
    public static final Event RESYNC = new Event(Recipient.STAFF, "resync", null);
    /** Marker event: the node is draining; sockets close with 1012. */
    public static final Event DRAIN = new Event(Recipient.STAFF, "drain", null);
    public static final String RESYNC_FRAME = "{\"type\":\"resync\"}";

    private final UUID node = RequestId.uuidV7();
    private final JdbcClient db;
    private final Config cfg;
    private final Set<Consumer<Event>> subscribers = ConcurrentHashMap.newKeySet();
    /** The open sockets on this node and who owns each, so a notice can skip the push while its owner is live. */
    private final Map<Object, Auth.Caller> present = new ConcurrentHashMap<>();
    private final BlockingQueue<Event> publish = new ArrayBlockingQueue<>(PUBLISH_QUEUE);
    private final CountDownLatch draining = new CountDownLatch(1);
    private final AtomicBoolean listening = new AtomicBoolean();
    private final AtomicBoolean listenerStarted = new AtomicBoolean();
    private volatile boolean running;

    public Hub(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    /** The publisher starts with the bean (rust: Hub::new spawns publish_loop), before any request can send. */
    @jakarta.annotation.PostConstruct
    void startPublisher() { Thread.ofVirtual().name("realtime-publish").start(this::publishLoop); }

    UUID node() { return node; }

    /** Delivers to sockets on this node now, and queues the event for the other nodes. */
    public void send(Recipient to, String kind, Object data) {
        Event e = new Event(to, kind, data);
        deliverLocal(e);
        if (!publish.offer(e)) LOG.warn("realtime publish queue full; other nodes miss this event kind={}", kind);
    }

    /** A subscriber gets every event (and the RESYNC and DRAIN markers) until it unsubscribes. No subscribers is normal (nobody online). */
    public void subscribe(Consumer<Event> s) { subscribers.add(s); }

    public void unsubscribe(Consumer<Event> s) { subscribers.remove(s); }

    /** Marks a socket open for its owner; {@link #leave} with the same object ends it (repeat calls are harmless). */
    public void join(Object socket, Auth.Caller owner) { present.put(socket, owner); }

    public void leave(Object socket) { present.remove(socket); }

    /**
     * Whether a socket for {@code to} is open on this node.
     * shortcut: sockets on other nodes do not count, so a multi-node install may push to someone who is live elsewhere;
     * add a presence table if installs ever run more than one node.
     */
    public boolean online(Recipient to) { return present.values().stream().anyMatch(c -> to.matches(c.id(), c.role())); }

    private void deliverLocal(Event e) {
        for (Consumer<Event> s : subscribers) s.accept(e);
    }

    /** True while this node holds its LISTEN connection. */
    public boolean isListening() { return listening.get(); }

    /** Starts shutdown: sockets close with 1012 and background loops stop. */
    public void drain() {
        draining.countDown();
        deliverLocal(DRAIN);
    }

    public boolean isDraining() { return draining.getCount() == 0; }

    /** Waits up to {@code ms}; true when draining started first. */
    public boolean awaitDrain(long ms) {
        try {
            return draining.await(ms, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    private void publishLoop() {
        while (true) {
            Event e;
            try {
                e = publish.take();
            } catch (InterruptedException ex) {
                return;
            }
            try {
                publish(e);
            } catch (RuntimeException ex) {
                LOG.warn("realtime publish failed kind={} error={}", e.kind(), ex.toString());
            }
        }
    }

    /** serde's untagged Wire::Inline, field order origin, to, kind, data. */
    String inlineWire(Event e) {
        return "{\"origin\":\"" + node + "\",\"to\":" + e.to().wire() + ",\"kind\":" + SerdeJson.write(e.kind()) + ",\"data\":" + SerdeJson.write(e.data()) + "}";
    }

    void publish(Event e) {
        String text = inlineWire(e);
        if (text.getBytes(StandardCharsets.UTF_8).length > NOTIFY_INLINE_MAX) {
            UUID stored = RequestId.uuidV7();
            Sql.on(db, "INSERT INTO realtime_events (id, payload) VALUES ($1, $2)", stored, Sql.jsonb(SerdeJson.parse(text))).update();
            text = "{\"origin\":\"" + node + "\",\"stored\":\"" + stored + "\"}";
        }
        Sql.on(db, "SELECT pg_notify($1, $2)", CHANNEL, text).query((rs, n) -> 0).list();
    }

    /** Subscribes this node to the events of every other node, on a virtual thread. Reconnects with backoff. */
    public void spawnListener() {
        if (listenerStarted.compareAndSet(false, true)) Thread.ofVirtual().name("realtime-listen").start(this::listenLoop);
    }

    private void listenLoop() {
        long backoff = LISTEN_BACKOFF_MIN_MS;
        boolean connectedBefore = false;
        while (true) {
            try (Connection c = Db.connect(Db.target(cfg.databaseUrl(), cfg.db()))) {
                try (Statement st = c.createStatement()) {
                    st.execute("LISTEN " + CHANNEL);
                }
                listening.set(true);
                // Events sent while we were away never reached this node.
                if (connectedBefore) deliverLocal(RESYNC);
                connectedBefore = true;
                backoff = LISTEN_BACKOFF_MIN_MS;
                PGConnection pg = c.unwrap(PGConnection.class);
                while (!isDraining()) {
                    PGNotification[] got = pg.getNotifications(LISTEN_POLL_MS);
                    if (got != null) for (PGNotification n : got) relay(n.getParameter());
                }
                listening.set(false);
                return;
            } catch (SQLException e) {
                LOG.warn("realtime listener failed; retrying error={}", e.toString());
            } finally {
                listening.set(false);
            }
            if (awaitDrain(backoff)) return;
            backoff = Math.min(backoff * 2, LISTEN_BACKOFF_MAX_MS);
        }
    }

    /** Re-broadcasts another node's event to this node's sockets. Our own echoes are dropped. */
    void relay(String payload) {
        Map<?, ?> wire;
        try {
            wire = SerdeJson.parse(payload) instanceof Map<?, ?> m ? m : null;
        } catch (IllegalArgumentException e) {
            wire = null;
        }
        Optional<Event> inline = wire == null ? Optional.empty() : inline(wire);
        Optional<UUID> origin = wire == null ? Optional.empty() : uuidAt(wire, "origin");
        Optional<UUID> stored = inline.isPresent() || wire == null ? Optional.empty() : uuidAt(wire, "stored");
        if (origin.isEmpty() || (inline.isEmpty() && stored.isEmpty())) {
            LOG.warn("realtime payload unreadable; dropped");
            return;
        }
        if (origin.get().equals(node)) return;
        if (inline.isPresent()) {
            deliverLocal(inline.get());
            return;
        }
        Optional<String> row;
        try {
            row = Sql.on(db, "SELECT payload FROM realtime_events WHERE id = $1", stored.get()).query(String.class).optional();
        } catch (RuntimeException e) {
            LOG.warn("realtime payload fetch failed stored={} error={}", stored.get(), e.toString());
            return;
        }
        if (row.isEmpty()) {
            LOG.warn("realtime payload expired before it was read stored={}", stored.get());
            return;
        }
        // The stored row is a Wire too; only an inline one carries an event.
        if (SerdeJson.parse(row.get()) instanceof Map<?, ?> m) inline(m).ifPresent(this::deliverLocal);
    }

    /** Wire::Inline: origin, to, kind and data all present (serde's untagged enum tries Inline first). */
    private static Optional<Event> inline(Map<?, ?> w) {
        if (uuidAt(w, "origin").isEmpty() || !w.containsKey("data") || !(w.get("kind") instanceof String kind)) return Optional.empty();
        return Recipient.parse(w.get("to")).map(to -> new Event(to, kind, w.get("data")));
    }

    private static Optional<UUID> uuidAt(Map<?, ?> w, String key) {
        return w.get(key) instanceof String s ? RustTime.parseUuid(s) : Optional.empty();
    }

    @Override
    public void start() { running = true; }

    /** First to stop on shutdown (highest phase): sockets close with 1012 before the web server drains requests. */
    @Override
    public void stop() {
        drain();
        running = false;
    }

    @Override
    public boolean isRunning() { return running; }
}
