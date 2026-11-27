package malkkeum.api.ops;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Integrations.Section;
import malkkeum.api.integrations.Providers;
import malkkeum.api.jobs.Jobs;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Operations signals for the console's status page: last success and failure per integration, the hourly 5xx count,
 * disk and database figures, background jobs and the business flow figures. Database errors in the probes are reported
 * in the payload, not as a failure. rust: ops.rs (status, levels, flow metrics).
 */
@Component
public class OpsStatus {
    private static final Logger LOG = LoggerFactory.getLogger(OpsStatus.class);
    /** The Rust workspace version this build was made from (rust: env!("CARGO_PKG_VERSION")), stamped in by the build. */
    public static final String PKG_VERSION = pkgVersion();

    private static String pkgVersion() {
        try (java.io.InputStream in = OpsStatus.class.getResourceAsStream("/data/pkg-version.txt")) {
            if (in == null) throw new IllegalStateException("data/pkg-version.txt missing from the build");
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
    private static final long ERRORS_WARN = 20;
    private static final long ERRORS_BAD = 100;
    private static final long SIGNATURE_BAD = 3;
    private static final long DF_TIMEOUT_SECS = 10;
    /** Integration codes whose health is shown on the status page (same codes as the setup wizard). */
    public static final List<Section> INTEGRATIONS = List.of(Section.TOSS_PAYMENTS, Section.SOLAPI, Section.PUSH, Section.KAKAO, Section.NAVER,
            Section.GOOGLE, Section.APPLE, Section.BACKUP);

    private final JdbcClient db;
    private final Config cfg;
    private final Providers providers;
    private final HikariDataSource pool;

    public OpsStatus(JdbcClient db, Config cfg, Providers providers, HikariDataSource pool) {
        this.db = db;
        this.cfg = cfg;
        this.providers = providers;
        this.pool = pool;
    }

    /** How bad one check is. Ordered, so the overall level is the maximum. */
    public enum Level {
        GREEN, YELLOW, RED;

        public String wire() { return name().toLowerCase(java.util.Locale.ROOT); }

        static Level of(String s) {
            return switch (s) {
                case "red" -> RED;
                case "yellow" -> YELLOW;
                default -> GREEN;
            };
        }

        static Level max(Level a, Level b) { return a.compareTo(b) >= 0 ? a : b; }
    }

    /** Alert thresholds the owner may tighten in 설정 > 운영. */
    public record Thresholds(double backupStaleHours, double backupLateHours, double diskLowPct, double diskWarnPct) {
        public static final Thresholds DEFAULT = new Thresholds(36.0, 26.0, 10.0, 20.0);
    }

    public static Thresholds thresholds(JdbcClient db, Config cfg) {
        return new Thresholds(SettingsRegistry.getInt(db, cfg, "backup_stale_hours"), SettingsRegistry.getInt(db, cfg, "backup_late_hours"),
                SettingsRegistry.getInt(db, cfg, "disk_low_pct"), SettingsRegistry.getInt(db, cfg, "disk_warn_pct"));
    }

    /** Free space of the filesystem that holds the uploads. */
    public record Disk(long total, long free) {
        public double freePct() { return total == 0 ? 0.0 : (double) free * 100.0 / (double) total; }
    }

    /** Parses {@code df -Pk} output (POSIX format, 1K blocks). Null when the line is not there. */
    public static Disk parseDf(String text) {
        String[] lines = text.split("\n", -1);
        if (lines.length < 2) return null;
        String[] cols = lines[1].trim().split("\\s+");
        if (cols.length < 4) return null;
        Long total = u64(cols[1]);
        Long free = u64(cols[3]);
        if (total == null || free == null) return null;
        try {
            return new Disk(Math.multiplyExact(total, 1024L), Math.multiplyExact(free, 1024L));
        } catch (ArithmeticException e) {
            return null;
        }
    }

    /** Rust u64::from_str: an optional '+', then digits only. */
    private static Long u64(String s) {
        String d = s.startsWith("+") ? s.substring(1) : s;
        if (d.isEmpty() || !d.chars().allMatch(c -> c >= '0' && c <= '9')) return null;
        try {
            return Long.parseLong(d);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Free space on the filesystem holding {@code path}. Null where {@code df} is missing (for example dev on Windows). */
    public static Disk diskUsage(Path path) {
        try {
            Process p = new ProcessBuilder("df", "-Pk", path.toString()).redirectErrorStream(false).start();
            p.getOutputStream().close();
            byte[] out;
            try (InputStream in = p.getInputStream()) {
                out = in.readAllBytes();
            }
            p.waitFor(DF_TIMEOUT_SECS, TimeUnit.SECONDS);
            return parseDf(new String(out, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    public static Level diskLevel(double pct, Thresholds t) {
        if (pct < t.diskLowPct()) return Level.RED;
        if (pct < t.diskWarnPct()) return Level.YELLOW;
        return Level.GREEN;
    }

    public static Level backupLevel(Double ageHours, Thresholds t) {
        if (ageHours == null || ageHours > t.backupStaleHours()) return Level.RED;
        if (ageHours > t.backupLateHours()) return Level.YELLOW;
        return Level.GREEN;
    }

    public static Level errorsLevel(long count24h) {
        if (count24h >= ERRORS_BAD) return Level.RED;
        if (count24h >= ERRORS_WARN) return Level.YELLOW;
        return Level.GREEN;
    }

    /** Webhook signature failures in 24h: a few is a misconfigured secret or a probe; many is an attack or a broken key. */
    public static Level signatureLevel(long count24h) {
        if (count24h >= SIGNATURE_BAD) return Level.RED;
        if (count24h > 0) return Level.YELLOW;
        return Level.GREEN;
    }

    /** Not set up is a yellow reminder; a failure in the last day with no success after it is red. */
    public static Level integrationLevel(boolean configured, Instant lastOk, Instant lastFail, Instant now) {
        if (!configured) return Level.YELLOW;
        if (lastFail != null && Duration.between(lastFail, now).compareTo(Duration.ofHours(24)) < 0) {
            return lastOk == null || lastOk.isBefore(lastFail) ? Level.RED : Level.YELLOW;
        }
        return Level.GREEN;
    }

    /** chrono's {@code (a - b).num_minutes()}: whole minutes, truncated toward zero. */
    static long minutesBetween(Instant from, Instant to) { return Duration.between(from, to).toMinutes(); }

    /** Age of the last backup in hours, from the status the backup command writes. Null when never run. */
    public static Double backupAgeHours(Object status, Instant now) {
        Instant at = Json.str(status, "at") == null ? null : RustTime.parseUtc(Json.str(status, "at")).orElse(null);
        return at == null ? null : minutesBetween(at, now) / 60.0;
    }

    /** Hours since offsite was first seen unset. Null when the status does not say it is unset. */
    public static Double offsiteUnsetHours(Object status, Instant now) {
        String s = Json.str(status, "offsite_unset_since");
        Instant since = s == null ? null : RustTime.parseUtc(s).orElse(null);
        return since == null ? null : minutesBetween(since, now) / 60.0;
    }

    private static Map<String, Object> check(String key, Level level, Object value) { return Json.obj("key", key, "level", level.wire(), "value", value); }

    private record HealthRow(String integration, Instant lastOk, Instant lastFail, String lastError) {}

    private static Instant ts(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        OffsetDateTime t = rs.getObject(i, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static String iso(Instant t) { return t == null ? null : t.toString(); }

    static long countFailures(JdbcClient db, String integration, int hours) {
        return Sql.on(db, "SELECT count(*) FROM ops_failures WHERE integration = $1 AND at > now() - make_interval(hours => $2::int)", integration, hours)
                .query(Long.class).single();
    }

    /** Everything the status page shows, in one call. */
    public Map<String, Object> status() {
        Instant now = Instant.now();
        Thresholds t = thresholds(db, cfg);
        long started = System.nanoTime();
        boolean ping;
        try {
            ping = db.sql("SELECT 1").query(Integer.class).single() != null;
        } catch (RuntimeException e) {
            ping = false;
        }
        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        long dbSize = orZero(() -> db.sql("SELECT pg_database_size(current_database())").query(Long.class).single());
        long sessions = orZero(() -> db.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database()").query(Long.class).single());
        long errors = db.sql("SELECT COALESCE(sum(count), 0)::bigint FROM ops_http_errors WHERE hour > now() - interval '24 hours'").query(Long.class).single();
        Object backup = Ops.backupStatus(db);
        List<HealthRow> health = db.sql("SELECT integration, last_ok_at, last_fail_at, last_error FROM ops_health")
                .query((rs, n) -> new HealthRow(rs.getString(1), ts(rs, 2), ts(rs, 3), rs.getString(4))).list();
        long signatures = countFailures(db, "tosspayments_webhook", 24);
        long stuck = countFailures(db, "payment_stuck", 24);
        long smsDead = db.sql("SELECT count(*) FROM notification_outbox WHERE dead_at IS NOT NULL").query(Long.class).single();
        Disk disk = diskUsage(cfg.uploadDir());

        Integrations integ = providers.integ();
        // The photo archive's offsite upload is set up with the database backup, so it shares that setting.
        List<Map.Entry<String, Boolean>> rows = new ArrayList<>();
        for (Section s : INTEGRATIONS) rows.add(Map.entry(s.code(), integ.has(s)));
        rows.add(Map.entry(Ops.PHOTOS_INTEGRATION, integ.has(Section.BACKUP)));
        List<Object> integrations = new ArrayList<>();
        Level level = Level.GREEN;
        for (Map.Entry<String, Boolean> r : rows) {
            HealthRow row = health.stream().filter(h -> h.integration().equals(r.getKey())).findFirst().orElse(null);
            Instant ok = row == null ? null : row.lastOk();
            Instant fail = row == null ? null : row.lastFail();
            Level l = integrationLevel(r.getValue(), ok, fail, now);
            level = Level.max(level, l);
            integrations.add(Json.obj("code", r.getKey(), "configured", r.getValue(), "level", l.wire(), "last_ok_at", iso(ok),
                    "last_fail_at", iso(fail), "last_error", row == null ? null : row.lastError()));
        }
        Double backupAge = backupAgeHours(backup, now);
        List<Map<String, Object>> checks = List.of(
                check("db", ping ? Level.GREEN : Level.RED, latencyMs),
                check("disk", disk == null ? Level.GREEN : diskLevel(disk.freePct(), t), disk == null ? null : round(disk.freePct())),
                check("backup", backupLevel(backupAge, t), backupAge == null ? null : round(backupAge)),
                check("errors", errorsLevel(errors), errors),
                check("payments", stuck > 0 ? Level.RED : Level.GREEN, stuck),
                check("webhook", signatureLevel(signatures), signatures));
        for (Map<String, Object> c : checks) level = Level.max(level, Level.of((String) c.get("level")));
        // Background jobs of this process; a stalled job turns the page red and the job_stalled owner alert says why.
        List<Map<String, Object>> jobs = Jobs.health(now.toEpochMilli() / 1000L);
        if (jobs.stream().anyMatch(j -> Boolean.TRUE.equals(j.get("stalled")))) level = Level.RED;
        Map<String, Object> dbInfo = new LinkedHashMap<>();
        dbInfo.put("ok", ping);
        dbInfo.put("latency_ms", latencyMs);
        dbInfo.put("size_bytes", dbSize);
        dbInfo.put("sessions", sessions);
        HikariPoolMXBean mx = pool.getHikariPoolMXBean();
        dbInfo.put("pool_open", mx == null ? 0L : (long) mx.getTotalConnections());
        dbInfo.put("pool_idle", mx == null ? 0L : (long) mx.getIdleConnections());
        Map<String, Object> out = Json.obj(
                "level", level.wire(),
                "version", PKG_VERSION,
                "uptime_secs", Jobs.uptimeSecs(),
                "dev_mode", cfg.devMode(),
                "db", dbInfo,
                "disk", disk == null ? null : Json.obj("total_bytes", disk.total(), "free_bytes", disk.free(), "free_pct", disk.freePct()),
                "backup", backup == null ? null : Json.obj("status", backup, "age_hours", backupAge),
                "checks", checks,
                "integrations", integrations,
                "jobs", jobs,
                "sms_dead_letters", smsDead,
                "flow", flowStatus(db));
        return out;
    }

    /** f64::round: half away from zero. */
    static double round(double x) { return Math.copySign(Math.floor(Math.abs(x) + 0.5), x); }

    private static long orZero(java.util.function.Supplier<Long> q) {
        try {
            Long v = q.get();
            return v == null ? 0L : v;
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /** Flow figures for the dashboard and the status page. A failed read is logged and shown as null. */
    public static Map<String, Object> flowStatus(JdbcClient db) {
        try {
            return flowMetrics(db);
        } catch (RuntimeException e) {
            LOG.warn("flow metrics unreadable: {}", e.toString());
            return null;
        }
    }

    /** Business flow figures over the last 30 days (rust: FlowMetrics as serialised). */
    public static Map<String, Object> flowMetrics(JdbcClient db) {
        long[] sameDay = sameDayCancels(db);
        return Json.obj("median_hours_to_assign", medianHoursToAssign(db), "unassigned_over_24h", unassignedOlderThan(db, 24),
                "same_day", Json.obj("cancelled", sameDay[0], "booked", sameDay[1]), "no_show_by_service", noShowByService(db));
    }

    public static Double medianHoursToAssign(JdbcClient db) {
        return db.sql("""
                SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM accepted_at - created_at) / 3600.0)
                         FROM bookings
                         WHERE accepted_at IS NOT NULL AND status <> -1 AND created_at > now() - interval '30 days'""")
                .query((rs, n) -> {
                    double v = rs.getDouble(1);
                    return rs.wasNull() ? null : v;
                }).list().get(0); // single() refuses a null row value
    }

    /** Confirmed bookings with no pro and no team created at least {@code hours} ago that visit today (Seoul) or later. */
    public static long unassignedOlderThan(JdbcClient db, long hours) {
        return Sql.on(db, """
                SELECT count(*) FROM bookings
                         WHERE status = 1 AND pro_id IS NULL AND team_name IS NULL AND created_at < now() - make_interval(hours => $1::int)
                           AND visit_date >= (now() AT TIME ZONE 'Asia/Seoul')::date""", (int) hours).query(Long.class).single();
    }

    /** Today's bookings (Seoul date) as (cancelled on the visit day, all bookings for today). */
    public static long[] sameDayCancels(JdbcClient db) {
        return db.sql("""
                SELECT count(*) FILTER (WHERE status = -1 AND (cancelled_at AT TIME ZONE 'Asia/Seoul')::date = visit_date), count(*)
                         FROM bookings WHERE visit_date = (now() AT TIME ZONE 'Asia/Seoul')::date""")
                .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
    }

    /** No-shows per service over the last 30 days' non-cancelled bookings, rate in basis points. */
    public static List<Map<String, Object>> noShowByService(JdbcClient db) {
        return db.sql("""
                SELECT b.service_code, b.bookings, COALESCE(n.no_shows, 0) AS no_shows,
                                COALESCE(n.no_shows, 0) * 10000 / b.bookings AS rate_bps
                         FROM (SELECT service_code, count(*) AS bookings FROM bookings
                               WHERE status <> -1 AND created_at > now() - interval '30 days' GROUP BY service_code) b
                         LEFT JOIN (SELECT bk.service_code, count(DISTINCT bk.id) AS no_shows
                                    FROM cases c JOIN bookings bk ON bk.id = c.booking_id
                                    WHERE c.kind = 'no_show' AND bk.status <> -1 AND bk.created_at > now() - interval '30 days'
                                    GROUP BY bk.service_code) n
                           USING (service_code)
                         ORDER BY b.service_code""")
                .query((rs, n) -> Json.obj("service_code", rs.getString(1), "bookings", rs.getLong(2), "no_shows", rs.getLong(3), "rate_bps", rs.getLong(4)))
                .list();
    }

    /** (last success, last failure) of one integration in the health table; both null when nothing was recorded. */
    public static Instant[] lastOutcome(JdbcClient db, String integration) {
        return Sql.on(db, "SELECT last_ok_at, last_fail_at FROM ops_health WHERE integration = $1", integration)
                .query((rs, n) -> new Instant[] {ts(rs, 1), ts(rs, 2)}).optional().orElse(new Instant[] {null, null});
    }

    /** Failures of the given integrations in the last {@code minutes}. */
    public static long failuresWithin(JdbcClient db, List<String> integrations, long minutes) {
        return Sql.on(db, "SELECT count(*) FROM ops_failures WHERE integration = ANY($1) AND at > now() - make_interval(mins => $2::int)",
                integrations.toArray(String[]::new), (int) minutes).query(Long.class).single();
    }
}
