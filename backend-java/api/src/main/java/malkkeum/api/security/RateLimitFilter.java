package malkkeum.api.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.function.LongSupplier;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.Sql;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 429 {@code rate_limited} once a client exceeds its bucket. rust: ratelimit.rs::Gate and ::limit. The durable counter
 * fails open (a database error lets the request through: the in-memory verdict already passed).
 * shortcut: the general bucket is per process, so N replicas allow N times its limit, as in Rust.
 */
public final class RateLimitFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(RateLimitFilter.class);
    /** rust: domains.rs::TLS_ASK_PATH (Caddy's on-demand TLS question is never limited). */
    static final String TLS_ASK_PATH = "/internal/tls-ask";
    static final String SELLER_INFO_PATH = "/v1/public/seller-info";
    private static final String SWEEP_SQL = "DELETE FROM rate_limits WHERE window_start < now() - make_interval(secs => CASE WHEN key LIKE $3 THEN $2 ELSE $1 END)";

    private final boolean trustedProxy;
    private final RateLimit.Limits limits;
    private final RateLimit.Limiter limiter;
    private final JdbcClient db;
    private final LongSupplier clock;
    private long lastSweep;

    public RateLimitFilter(Config cfg, JdbcClient db) { this(cfg, db, System::nanoTime); }

    RateLimitFilter(Config cfg, JdbcClient db, LongSupplier clock) {
        this.trustedProxy = cfg.trustedProxy();
        this.limits = new RateLimit.Limits(cfg.rateAuthPerMin(), cfg.rateUploadPerMin(), RateLimit.INGEST_PER_MIN,
                RateLimit.ADDRESS_SEARCH_PER_MIN, RateLimit.WEBHOOK_PER_MIN, cfg.rateGeneralPerMin());
        this.db = db;
        this.clock = clock;
        long now = clock.getAsLong();
        this.limiter = new RateLimit.Limiter(limits, now);
        this.lastSweep = now;
    }

    /** The peer address Tomcat reports (IPv6 uncompressed, maybe with a zone id) in Rust's form. */
    static Optional<Ip> peer(String remoteAddr) {
        if (remoteAddr == null) return Optional.empty();
        int zone = remoteAddr.indexOf('%');
        return Ip.parse(zone < 0 ? remoteAddr : remoteAddr.substring(0, zone));
    }

    /** Client address for this request, as lockout and the limiter key it. */
    public static Ip requestIp(HttpServletRequest req, boolean trustedProxy) {
        return RateLimit.clientIp(peer(req.getRemoteAddr()), RateLimit.headerText(req.getHeader("x-forwarded-for")), trustedProxy);
    }

    /** Caddy's own {{httpInclude}} sub-requests come from loopback; one shared bucket would 429 a busy website. */
    static boolean caddyInclude(Ip ip, String path) { return ip.toCanonical().isLoopback() && path.equals(SELLER_INFO_PATH); }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String path = req.getRequestURI();
        if (path.equals(TLS_ASK_PATH)) {
            chain.doFilter(req, res);
            return;
        }
        Ip ip = requestIp(req, trustedProxy);
        if (caddyInclude(ip, path)) {
            chain.doFilter(req, res);
            return;
        }
        RateLimit.Bucket bucket = RateLimit.bucketFor(path);
        long now = clock.getAsLong();
        boolean allowed;
        synchronized (limiter) {
            allowed = limiter.check(bucket, ip, now);
        }
        if (allowed && bucket.isDurable()) {
            sweepShared(now);
            allowed = sharedAdmit(bucket, ip);
        }
        if (allowed) {
            chain.doFilter(req, res);
            return;
        }
        ApiError e = ApiError.rateLimited();
        Http.write(res, e.status(), e.body(RequestId.current()));
    }

    private boolean sharedAdmit(RateLimit.Bucket bucket, Ip ip) {
        try {
            return RateLimit.windowHits(db, bucket.text() + ":" + ip, RateLimit.WINDOW) <= Math.min(Integer.MAX_VALUE, limits.of(bucket));
        } catch (RuntimeException ex) {
            LOG.warn("shared rate limit unavailable, using the in-memory verdict", ex);
            return true;
        }
    }

    /** Drops windows that ended long ago, about once a minute; the hourly sign-in code counters keep their longer window. */
    private void sweepShared(long now) {
        synchronized (this) {
            if (Math.max(0, now - lastSweep) < RateLimit.SWEEP_EVERY_NANOS) return;
            lastSweep = now;
        }
        try {
            Sql.on(db, SWEEP_SQL, RateLimit.seconds(RateLimit.WINDOW) * 2, RateLimit.seconds(RateLimit.OTP_WINDOW) * 2,
                    RateLimit.OTP_KEY_PREFIX + "%").update();
        } catch (RuntimeException ex) {
            LOG.warn("rate limit sweep failed", ex);
        }
    }
}
