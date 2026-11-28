package malkkeum.api.ops;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.jobs.JobMetrics;
import malkkeum.api.jobs.Jobs;
import malkkeum.api.realtime.Hub;
import malkkeum.api.routes.Lifecycle;
import malkkeum.api.security.Codec;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Prometheus text exposition at {@code GET /metrics}. Label values are bounded: routes are matched route templates, unknown
 * methods collapse to OTHER, unmatched requests share one {@code unmatched} route. Scrapes need METRICS_TOKEN as a bearer
 * token, or a loopback peer when no token is set. rust: metrics.rs.
 */
@RestController
public class Metrics {
    /** Request latency buckets in seconds. */
    static final double[] BUCKETS = {0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0};
    static final String UNMATCHED = "unmatched";
    private static final double NANOS_PER_SEC = 1e9;

    /** Per-bucket (non-cumulative) counts; values above the last bucket only reach {@code count}. */
    static final class Latency {
        long count;
        double sum;
        final long[] buckets = new long[BUCKETS.length];
    }

    /** (method, route template, status): sorted as Rust's BTreeMap of the tuple sorts it. */
    record Key(String method, String route, int status) implements Comparable<Key> {
        @Override
        public int compareTo(Key o) {
            int c = method.compareTo(o.method);
            if (c == 0) c = route.compareTo(o.route);
            return c != 0 ? c : Integer.compare(status, o.status);
        }
    }

    private static final Map<Key, Latency> HTTP = new TreeMap<>();

    /** The values the exposition reads from outside this class. {@code payoutsPending} null leaves that gauge out. */
    record Snapshot(long poolOpen, long poolIdle, Long payoutsPending, boolean realtimeListening, String version, long uptimeSecs) {}

    private final JdbcClient db;
    private final Config cfg;
    private final HikariDataSource pool;
    private final Hub hub;

    public Metrics(JdbcClient db, Config cfg, HikariDataSource pool, Hub hub) {
        this.db = db;
        this.cfg = cfg;
        this.pool = pool;
        this.hub = hub;
    }

    static String methodLabel(String m) {
        return switch (m) {
            case "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS" -> m;
            default -> "OTHER";
        };
    }

    static void record(String method, String route, int status, double elapsedSecs) {
        synchronized (HTTP) {
            Latency s = HTTP.computeIfAbsent(new Key(method, route, status), k -> new Latency());
            s.count++;
            s.sum += elapsedSecs;
            for (int i = 0; i < BUCKETS.length; i++) {
                if (elapsedSecs <= BUCKETS[i]) {
                    s.buckets[i]++;
                    break;
                }
            }
        }
    }

    /** Records every request by route template and status (rust: metrics::track, inside the error envelope). */
    public static final class Track extends OncePerRequestFilter {
        private final java.util.function.Supplier<malkkeum.api.core.RouteTable> routes;

        public Track(java.util.function.Supplier<malkkeum.api.core.RouteTable> routes) { this.routes = routes; }

        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
            long started = System.nanoTime();
            int status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR; // an escaped exception is answered with a 500
            try {
                chain.doFilter(req, res);
                status = res.getStatus();
            } finally {
                Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                // A 405 matched no handler in Spring, but axum's router matched the path: label it with that route.
                if (pattern == null && status == HttpServletResponse.SC_METHOD_NOT_ALLOWED) pattern = routes.get().route(req.getRequestURI());
                record(methodLabel(req.getMethod()), pattern == null ? UNMATCHED : pattern.toString(), status, (System.nanoTime() - started) / NANOS_PER_SEC);
            }
        }
    }

    /** Rust's f64 Display: shortest round-trip digits, never an exponent, no trailing ".0". */
    static String num(double v) {
        if (v == Math.rint(v) && !Double.isInfinite(v) && Math.abs(v) < 1e15) return Long.toString((long) v);
        return new BigDecimal(Double.toString(v)).stripTrailingZeros().toPlainString();
    }

    static String escape(String v) { return v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n"); }

    private static void line(StringBuilder out, String text) { out.append(text).append('\n'); }

    /** Renders the Prometheus text format (version 0.0.4). */
    static String render(Snapshot snap) {
        Map<Key, Latency> http = new TreeMap<>();
        synchronized (HTTP) {
            HTTP.forEach((k, v) -> {
                Latency c = new Latency();
                c.count = v.count;
                c.sum = v.sum;
                System.arraycopy(v.buckets, 0, c.buckets, 0, v.buckets.length);
                http.put(k, c);
            });
        }
        Map<String, JobMetrics.Job> jobs = JobMetrics.jobs();
        StringBuilder out = new StringBuilder();
        line(out, "# HELP malkkeum_build_info Build version of this API process.");
        line(out, "# TYPE malkkeum_build_info gauge");
        line(out, "malkkeum_build_info{version=\"" + escape(snap.version()) + "\"} 1");
        line(out, "# HELP malkkeum_uptime_seconds Seconds since the process started.");
        line(out, "# TYPE malkkeum_uptime_seconds gauge");
        line(out, "malkkeum_uptime_seconds " + snap.uptimeSecs());
        line(out, "# HELP malkkeum_http_requests_total HTTP requests by method, route template and status.");
        line(out, "# TYPE malkkeum_http_requests_total counter");
        http.forEach((k, s) -> line(out, "malkkeum_http_requests_total{" + labels(k) + "} " + s.count));
        line(out, "# HELP malkkeum_http_request_duration_seconds Request latency by method, route template and status.");
        line(out, "# TYPE malkkeum_http_request_duration_seconds histogram");
        http.forEach((k, s) -> {
            String labels = labels(k);
            long cumulative = 0;
            for (int i = 0; i < BUCKETS.length; i++) {
                cumulative += s.buckets[i];
                line(out, "malkkeum_http_request_duration_seconds_bucket{" + labels + ",le=\"" + num(BUCKETS[i]) + "\"} " + cumulative);
            }
            line(out, "malkkeum_http_request_duration_seconds_bucket{" + labels + ",le=\"+Inf\"} " + s.count);
            line(out, "malkkeum_http_request_duration_seconds_sum{" + labels + "} " + num(s.sum));
            line(out, "malkkeum_http_request_duration_seconds_count{" + labels + "} " + s.count);
        });
        line(out, "# HELP malkkeum_db_pool_connections Database pool connections by state.");
        line(out, "# TYPE malkkeum_db_pool_connections gauge");
        line(out, "malkkeum_db_pool_connections{state=\"open\"} " + snap.poolOpen());
        line(out, "malkkeum_db_pool_connections{state=\"idle\"} " + snap.poolIdle());
        if (snap.payoutsPending() != null) {
            line(out, "# HELP malkkeum_payouts_pending Payouts requested or sent and not yet settled.");
            line(out, "# TYPE malkkeum_payouts_pending gauge");
            line(out, "malkkeum_payouts_pending " + snap.payoutsPending());
        }
        line(out, "# HELP malkkeum_realtime_listening 1 when this node is subscribed to cross-node events.");
        line(out, "# TYPE malkkeum_realtime_listening gauge");
        line(out, "malkkeum_realtime_listening " + (snap.realtimeListening() ? 1 : 0));
        line(out, "# HELP malkkeum_job_last_run_timestamp_seconds Unix time of the last pass of a background job (0 = never).");
        line(out, "# TYPE malkkeum_job_last_run_timestamp_seconds gauge");
        jobs.forEach((job, j) -> line(out, "malkkeum_job_last_run_timestamp_seconds{job=\"" + job + "\"} " + num(j.lastRunUnix())));
        line(out, "# HELP malkkeum_job_last_success_timestamp_seconds Unix time of the last successful pass of a background job (0 = never).");
        line(out, "# TYPE malkkeum_job_last_success_timestamp_seconds gauge");
        jobs.forEach((job, j) -> line(out, "malkkeum_job_last_success_timestamp_seconds{job=\"" + job + "\"} " + num(j.lastOkUnix())));
        line(out, "# HELP malkkeum_job_errors_total Failed passes of a background job.");
        line(out, "# TYPE malkkeum_job_errors_total counter");
        jobs.forEach((job, j) -> line(out, "malkkeum_job_errors_total{job=\"" + job + "\"} " + j.errors()));
        return out.toString();
    }

    private static String labels(Key k) { return "method=\"" + k.method() + "\",route=\"" + escape(k.route()) + "\",status=\"" + k.status() + "\""; }

    /** Scrape access: the bearer token when one is configured, otherwise loopback peers only. */
    static boolean allowed(Optional<String> token, String peer, String authorization) {
        if (token.isPresent()) {
            return authorization != null && authorization.startsWith("Bearer ")
                    && Codec.ctEq(authorization.substring("Bearer ".length()).getBytes(StandardCharsets.ISO_8859_1), token.get().getBytes(StandardCharsets.UTF_8));
        }
        return loopback(peer);
    }

    static boolean loopback(String peer) {
        if (peer == null) return false;
        try {
            // A literal address only: getByName on an IP literal never touches DNS.
            return (peer.indexOf(':') >= 0 || Character.isDigit(peer.isEmpty() ? 'x' : peer.charAt(0))) && InetAddress.getByName(peer).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    @GetMapping("/metrics")
    public ResponseEntity<byte[]> handler(HttpServletRequest req) {
        if (!allowed(cfg.metricsToken(), req.getRemoteAddr(), req.getHeader("authorization"))) throw ApiError.unauthorized();
        Long payoutsPending;
        try {
            payoutsPending = db.sql("SELECT count(*) FROM payouts WHERE state IN ('requested', 'sent')").query(Long.class).single();
        } catch (RuntimeException e) {
            payoutsPending = null; // rust: .ok(); the gauge is left out
        }
        HikariPoolMXBean mx = pool.getHikariPoolMXBean();
        Snapshot snap = new Snapshot(mx == null ? 0 : mx.getTotalConnections(), mx == null ? 0 : mx.getIdleConnections(), payoutsPending,
                hub.isListening(), Lifecycle.APP_VERSION, Jobs.uptimeSecs());
        return ResponseEntity.ok().header("content-type", "text/plain; version=0.0.4; charset=utf-8").body(render(snap).getBytes(StandardCharsets.UTF_8));
    }
}
