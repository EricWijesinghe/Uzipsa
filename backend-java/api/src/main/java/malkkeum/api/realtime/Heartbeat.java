package malkkeum.api.realtime;

import java.time.Duration;

/** Silent-peer detection for sockets: ping every 25 s, reap once 60 s pass without any inbound frame. rust: realtime_heartbeat.rs. */
final class Heartbeat {
    static final Duration PING_EVERY = Duration.ofSeconds(25);
    static final Duration PONG_TIMEOUT = Duration.ofSeconds(60);

    enum Beat { PING, REAP }

    private volatile long heard;

    Heartbeat(long nowNanos) { heard = nowNanos; }

    void heard(long nowNanos) { heard = nowNanos; }

    Beat onTick(long nowNanos) { return nowNanos - heard >= PONG_TIMEOUT.toNanos() ? Beat.REAP : Beat.PING; }
}
