package malkkeum.api.security;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Per-IP request limits: an in-memory sliding 60 s window per (bucket, client ip) for every bucket, plus a fixed
 * window in Postgres for auth and upload so a restart or a second replica cannot reset them. rust: ratelimit.rs.
 * Clocks are monotonic nanoseconds passed in, so tests never sleep.
 */
public final class RateLimit {
    static final long WINDOW_NANOS = Duration.ofSeconds(60).toNanos();
    static final long SWEEP_EVERY_NANOS = Duration.ofSeconds(60).toNanos();
    public static final Duration WINDOW = Duration.ofSeconds(60);
    /** Window of the sign-in code counters per address and per network (routes/auth.rs). */
    public static final Duration OTP_WINDOW = Duration.ofHours(1);
    public static final String OTP_KEY_PREFIX = "otp_";
    static final int INGEST_PER_MIN = 120;
    static final int ADDRESS_SEARCH_PER_MIN = 120;
    static final int WEBHOOK_PER_MIN = 120;
    /**
     * OTA asset downloads (Java only, M1.5): right after a publish every app behind one carrier NAT address fetches
     * the new bundle, which must not 429 their normal calls in GENERAL. The filter's in-flight cap still applies.
     */
    static final int APP_UPDATE_ASSET_PER_MIN = 1200;
    static final String APP_UPDATE_ASSET_PREFIX = "/v1/app-updates/assets/";
    /** Public intake page reads and submits (Java only, M2.2, plan 7.2): 20 per hour per address, in its own hourly window. */
    static final int INTAKE_PER_HOUR = 20;
    static final long INTAKE_WINDOW_NANOS = Duration.ofHours(1).toNanos();

    /**
     * The admin temporary-password route (M10.1, Java only) sets a password like sign-in does, so it counts in the sign-in
     * budget. Matched by its route pattern: every staff id shares the one per-address budget.
     */
    static final java.util.regex.Pattern TEMP_PASSWORD_ROUTE = java.util.regex.Pattern.compile("/v1/admin/staff/[^/]+/temp-password");
    /**
     * The team app's sign-in code check (Java only) guesses codes like /v1/auth/verify, so it counts in the sign-in budget
     * too. Its claim poll stays in GENERAL: a 256-bit token a waiting phone asks with every 10 seconds.
     */
    static final String TEAM_VERIFY_ROUTE = "/v1/team/auth/verify";

    private RateLimit() {}

    /** Spring routes on the decoded segments, so {@code temp%2Dpassword} reaches the handler too and must count here. */
    static boolean tempPasswordRoute(String path) {
        return TEMP_PASSWORD_ROUTE.matcher(path).matches() || TEMP_PASSWORD_ROUTE.matcher(decoded(path)).matches();
    }

    /** Same decoding reason as {@link #tempPasswordRoute}: {@code verif%79} reaches the team code check too. */
    static boolean teamVerifyRoute(String path) { return path.equals(TEAM_VERIFY_ROUTE) || decoded(path).equals(TEAM_VERIFY_ROUTE); }

    private static String decoded(String path) {
        try {
            return org.springframework.web.util.UriUtils.decode(path, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return path; // a malformed escape: Spring does not route it either
        }
    }

    public enum Bucket {
        AUTH("auth"), UPLOAD("upload"), INGEST("ingest"), ADDRESS_SEARCH("address_search"), WEBHOOK("webhook"), GENERAL("general"),
        APP_UPDATE_ASSET("app_update_asset"), INTAKE("intake");

        private final String text;

        Bucket(String text) { this.text = text; }

        public String text() { return text; }

        /** Auth and upload budgets are also counted in Postgres. */
        public boolean isDurable() { return this == AUTH || this == UPLOAD; }

        /** The sliding window the in-memory limit counts over: an hour for intake, a minute for the rest. */
        long windowNanos() { return this == INTAKE ? INTAKE_WINDOW_NANOS : WINDOW_NANOS; }
    }

    /** Which bucket a request path counts against (the raw path, as axum's uri().path()). */
    public static Bucket bucketFor(String path) {
        return switch (path) {
            case "/v1/uploads" -> Bucket.UPLOAD;
            case "/v1/client-errors", "/v1/events" -> Bucket.INGEST;
            // The intake page searches through the same provider budget (Java only, M2.2).
            case "/v1/address/search", "/v1/public/intake/address-search" -> Bucket.ADDRESS_SEARCH;
            case "/v1/webhooks/toss", "/v1/webhooks/tosspayments" -> Bucket.WEBHOOK;
            // The call desk vendors send from a few addresses each (Java only, M4.1): their own budget per source.
            case "/v1/webhooks/delphicom/call-start", "/v1/webhooks/delphicom/call-end", "/v1/webhooks/centrex/ring.html",
                 "/v1/webhooks/cleanus/orders" -> Bucket.WEBHOOK;
            case "/v1/public/intake", "/v1/public/intake/submit" -> Bucket.INTAKE;
            default -> path.equals("/v1/auth") || path.startsWith("/v1/auth/") || tempPasswordRoute(path) || teamVerifyRoute(path) ? Bucket.AUTH
                    : path.startsWith(APP_UPDATE_ASSET_PREFIX) ? Bucket.APP_UPDATE_ASSET : Bucket.GENERAL;
        };
    }

    /** Requests per window for each bucket (a minute; intake counts per hour). */
    public record Limits(long auth, long upload, long ingest, long addressSearch, long webhook, long general) {
        long of(Bucket b) {
            return switch (b) {
                case AUTH -> auth;
                case UPLOAD -> upload;
                case INGEST -> ingest;
                case ADDRESS_SEARCH -> addressSearch;
                case WEBHOOK -> webhook;
                case GENERAL -> general;
                case APP_UPDATE_ASSET -> APP_UPDATE_ASSET_PER_MIN;
                case INTAKE -> INTAKE_PER_HOUR;
            };
        }
    }

    /** Hit times for one key, pruned to the last window. */
    static final class Log {
        private final ArrayDeque<Long> hits = new ArrayDeque<>();
        private final long window;

        Log(long window) { this.window = window; }

        boolean admit(long now, long limit) {
            prune(now);
            if (hits.size() >= limit) return false;
            hits.addLast(now);
            return true;
        }

        private void prune(long now) {
            while (!hits.isEmpty() && sat(now - hits.peekFirst()) >= window) hits.removeFirst();
        }

        boolean isIdle(long now) { return hits.isEmpty() || sat(now - hits.peekLast()) >= window; }
    }

    /** saturating_duration_since: a clock that went backwards reads as zero elapsed. */
    private static long sat(long d) { return Math.max(0, d); }

    private record Key(Bucket bucket, Ip ip) {}

    /** Window bookkeeping. Not thread-safe on its own: the filter holds its lock. */
    public static final class Limiter {
        private final Limits limits;
        private final Map<Key, Log> logs = new HashMap<>();
        private long lastSweep;

        public Limiter(Limits limits, long now) {
            this.limits = limits;
            this.lastSweep = now;
        }

        /** True if the request may pass. Also drops idle keys about once a minute. */
        public boolean check(Bucket bucket, Ip ip, long now) {
            if (sat(now - lastSweep) >= SWEEP_EVERY_NANOS) {
                logs.values().removeIf(l -> l.isIdle(now));
                lastSweep = now;
            }
            return logs.computeIfAbsent(new Key(bucket, ip), k -> new Log(bucket.windowNanos())).admit(now, limits.of(bucket));
        }

        int trackedKeys() { return logs.size(); }
    }

    /** Per-user sliding window for one costly endpoint; idle users are dropped on each check. */
    public static final class UserLimiter {
        private final Map<UUID, Log> logs = new HashMap<>();

        public synchronized boolean admit(UUID user, long limit, long now) {
            logs.values().removeIf(l -> l.isIdle(now));
            return logs.computeIfAbsent(user, k -> new Log(WINDOW_NANOS)).admit(now, limit);
        }
    }

    /** The right-most X-Forwarded-For entry: the address the nearest trusted proxy saw. */
    public static Optional<Ip> forwardedIp(String header) {
        int comma = header.lastIndexOf(',');
        return Ip.parse(RustStr.trim(header.substring(comma + 1)));
    }

    /** Client address. Forwarded headers count only behind a trusted proxy; no address at all reads as 0.0.0.0. */
    public static Ip clientIp(Optional<Ip> peer, Optional<String> forwardedFor, boolean trustedProxy) {
        Optional<Ip> forwarded = trustedProxy ? forwardedFor.flatMap(RateLimit::forwardedIp) : Optional.empty();
        return forwarded.or(() -> peer).orElse(Ip.UNSPECIFIED_V4);
    }

    /**
     * A header value as http's HeaderValue::to_str sees it: only visible ASCII, space and tab; anything else (Java hands
     * over ISO-8859-1 bytes as chars) means "no usable value".
     */
    public static Optional<String> headerText(String raw) {
        if (raw == null) return Optional.empty();
        for (char c : raw.toCharArray()) if (c != '\t' && (c < ' ' || c > '~')) return Optional.empty();
        return Optional.of(raw);
    }

    /** Adds one hit to the fixed window of {@code key} in Postgres and returns the hits in the window, this one included. */
    public static int windowHits(JdbcClient db, String key, Duration window) {
        return Sql.on(db, """
                INSERT INTO rate_limits (key, window_start, hits) VALUES ($1, now(), 1)
                         ON CONFLICT (key) DO UPDATE SET
                           hits = CASE WHEN rate_limits.window_start <= now() - make_interval(secs => $2) THEN 1 ELSE rate_limits.hits + 1 END,
                           window_start = CASE WHEN rate_limits.window_start <= now() - make_interval(secs => $2) THEN now() ELSE rate_limits.window_start END
                         RETURNING hits""", key, seconds(window)).query(Integer.class).single();
    }

    /** Duration::as_secs_f64, bound as float8 like the Rust f64. */
    static double seconds(Duration d) { return d.toNanos() / 1e9; }

    /** The IPv4 /24 or IPv6 /64 an address belongs to; IPv4-mapped counts as IPv4. */
    public static String networkOf(Ip ip) {
        byte[] o = ip.toCanonical().octets();
        if (o.length == 4) return (o[0] & 0xff) + "." + (o[1] & 0xff) + "." + (o[2] & 0xff) + ".0/24";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 4; i++) out.append(Integer.toHexString(((o[2 * i] & 0xff) << 8) | (o[2 * i + 1] & 0xff))).append(':');
        return out.append(":/64").toString();
    }

    /** A quota is spent while {@code used} is below {@code limit}. */
    public static boolean withinQuota(long used, long limit) { return used < limit; }
}
