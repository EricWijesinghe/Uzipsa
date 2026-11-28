package malkkeum.api.security;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.function.Predicate;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Login and OTP lockout with exponential backoff, counted on an (IP, account) pair key and an account key, in Postgres
 * ({@code auth_lockouts}) so a restart or another replica does not reset them. rust: lockout.rs.
 */
public final class Lockout {
    public static final int PAIR_FREE_FAILURES = 5;
    public static final int ACCOUNT_FREE_FAILURES = 15;
    private static final long BASE_LOCK_SECS = 30;
    static final long MAX_LOCK_SECS = 3600;
    private static final Duration FAIL_MEMORY = Duration.ofHours(1);
    public static final Duration MAX_DELAY = Duration.ofSeconds(5);
    private static final int MAX_SHIFT = 20;

    private final JdbcClient db;

    public Lockout(JdbcClient db) { this.db = db; }

    /** One lockout counter: its name, the failures allowed before it locks, and whether a lock refuses (else delays). */
    public record Key(String name, int free, boolean refuse) {}

    /** Lock length after {@code fails} consecutive failures: none inside {@code free}, then 30 s doubling, capped at 1 h. */
    public static Duration backoff(long fails, long free) {
        if (fails < free) return Duration.ZERO;
        long shift = Math.min(fails - free, MAX_SHIFT);
        return Duration.ofSeconds(Math.min(BASE_LOCK_SECS << shift, MAX_LOCK_SECS));
    }

    /** Keys for one attempt. {@code kind} separates login from OTP and staff from members. */
    public static List<Key> keys(String kind, Ip ip, String account) {
        String acct = RustStr.toLowercase(RustStr.trim(account));
        Key pair = new Key(kind + "-ip:" + ip + "|" + acct, PAIR_FREE_FAILURES, true);
        if (kind.equals("otp")) return List.of(pair);
        return List.of(pair, new Key(kind + ":" + acct, ACCOUNT_FREE_FAILURES, !kind.equals("staff")));
    }

    /** Longest remaining lock across the keys that match {@code pick}, if any is still active. */
    private Optional<Duration> remaining(List<Key> keys, Predicate<Key> pick) {
        String[] names = keys.stream().filter(pick).map(Key::name).toArray(String[]::new);
        List<Double> rows = Sql.on(db,
                "SELECT max(EXTRACT(EPOCH FROM locked_until - now()))::float8 FROM auth_lockouts WHERE key = ANY($1) AND locked_until > now()",
                new SqlArrayValue("text", (Object[]) names)).query(Double.class).list();
        Optional<Double> secs = rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
        return secs.map(s -> Duration.ofNanos((long) (s * 1e9)));
    }

    public Optional<Duration> lockedFor(List<Key> keys) { return remaining(keys, k -> true); }

    /** Refuses with 429 while a refusing key is locked. */
    public void check(List<Key> keys) {
        if (remaining(keys, Key::refuse).isPresent()) throw ApiError.rateLimited();
    }

    /** Holds the request while a non-refusing key (a staff account lock) is still active, up to MAX_DELAY. */
    public void delay(List<Key> keys) {
        Optional<Duration> d = remaining(keys, k -> !k.refuse());
        if (d.isEmpty()) return;
        hold(d.get().compareTo(MAX_DELAY) < 0 ? d.get() : MAX_DELAY);
    }

    /** Requests sleeping in {@link #delay} at once. Each holds a request thread (tokio's sleep holds none). */
    static final int MAX_DELAYED = 16;
    private static final Semaphore DELAYED = new Semaphore(MAX_DELAYED);

    /**
     * Sleeps {@code d} on this request thread. Past MAX_DELAYED sleepers the request is refused (429) at once: login
     * attempts on a locked staff email must not pin the whole Tomcat pool, and refusing is stricter than the delay.
     */
    static void hold(Duration d) {
        if (!DELAYED.tryAcquire()) throw ApiError.rateLimited();
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiError.internal("interrupted during lockout delay", e);
        } finally {
            DELAYED.release();
        }
    }

    /** Counts one failure on each key and extends its lock per backoff. True when this failure set a lock. */
    public boolean failure(List<Key> keys) {
        Sql.on(db, "DELETE FROM auth_lockouts WHERE expires_at < now()").update();
        boolean locked = false;
        double memory = RateLimit.seconds(FAIL_MEMORY);
        for (Key k : keys) {
            int fails = Sql.on(db, """
                    INSERT INTO auth_lockouts (key, fails, locked_until, expires_at) VALUES ($1, 1, now(), now() + make_interval(secs => $2))
                                     ON CONFLICT (key) DO UPDATE SET
                                       fails = CASE WHEN auth_lockouts.expires_at < now() THEN 1 ELSE auth_lockouts.fails + 1 END,
                                       expires_at = greatest(auth_lockouts.locked_until, now()) + make_interval(secs => $2)
                                     RETURNING fails""", k.name(), memory).query(Integer.class).single();
            Duration lock = backoff(fails < 0 ? 0xFFFF_FFFFL : fails, k.free());
            if (!lock.isZero()) {
                Sql.on(db, """
                        UPDATE auth_lockouts SET locked_until = now() + make_interval(secs => $2),
                                               expires_at = now() + make_interval(secs => $2 + $3) WHERE key = $1""",
                        k.name(), RateLimit.seconds(lock), memory).update();
                locked = true;
            }
        }
        return locked;
    }

    /** Clears the counters for these keys after a step that proved the caller. */
    public void success(List<Key> keys) {
        String[] names = keys.stream().map(Key::name).toArray(String[]::new);
        Sql.on(db, "DELETE FROM auth_lockouts WHERE key = ANY($1)", new SqlArrayValue("text", (Object[]) names)).update();
    }
}
