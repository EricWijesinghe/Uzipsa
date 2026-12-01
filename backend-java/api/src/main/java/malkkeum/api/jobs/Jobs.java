package malkkeum.api.jobs;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Shared runner for the periodic jobs. One replica runs a pass at a time (a session advisory lock on a connection of its
 * own), and every pass reports to {@link JobMetrics}. rust: jobs.rs.
 */
@Component
public class Jobs {
    private static final Logger LOG = LoggerFactory.getLogger(Jobs.class);
    private static final long MINUTE = 60;
    private static final long HOUR = 60 * MINUTE;

    /** A periodic job and how old (seconds) its last successful pass may get before it counts as stalled. */
    public record Spec(String name, long maxAgeSecs) {}

    /** Every periodic job of the server, Rust and Java alike (the status page lists all of them). */
    public static final List<Spec> ALL = List.of(
            new Spec("settings_refresh", 10 * MINUTE),
            new Spec("reconciler", 30 * MINUTE),
            new Spec("ops_alerts", 30 * MINUTE),
            new Spec("payout_sync", HOUR),
            new Spec("retention", 4 * HOUR),
            new Spec("noshow", 30 * MINUTE),
            new Spec("points", 4 * HOUR),
            new Spec("marketing", 30 * MINUTE),
            new Spec("quality", 4 * HOUR),
            new Spec("waitlist", 10 * MINUTE),
            new Spec("booking_lifecycle", 10 * MINUTE),
            new Spec("subscription_engine", 30 * MINUTE),
            new Spec("notify_outbox", 10 * MINUTE),
            new Spec(CrewJobs.JOB, 30 * MINUTE));

    /** One pass; returns a non-null value on success, throws on failure. */
    @FunctionalInterface
    public interface Pass<T> {
        T run() throws Exception;
    }

    private static final long STARTED_NANOS = System.nanoTime();

    private final Db.Target target;

    @Autowired
    public Jobs(Config cfg) { this.target = Db.target(cfg.databaseUrl(), cfg.db()); }

    private Jobs(Db.Target target) { this.target = target; }

    /** A runner on another database (tests). */
    static Jobs on(Db.Target target) { return new Jobs(target); }

    /**
     * Takes the job's lock on a connection outside the pool. A session advisory lock lives exactly as long as its
     * connection: closing it after the pass releases the lock, and so does a crash in the middle of a pass. Null when
     * another replica holds the lock.
     */
    private Connection lead(String job) throws SQLException {
        Connection conn = Db.connect(target);
        try (PreparedStatement st = conn.prepareStatement("SELECT pg_try_advisory_lock(hashtext(?))")) {
            st.setString(1, "job:" + job);
            try (ResultSet rs = st.executeQuery()) {
                rs.next();
                if (rs.getBoolean(1)) return conn;
            }
        } catch (SQLException | RuntimeException e) {
            conn.close();
            throw e;
        }
        conn.close();
        return null;
    }

    /** Runs one pass of {@code job} unless another replica is running it, and reports the outcome. Empty when skipped or failed (logged). */
    public <T> Optional<T> run(String job, Pass<T> pass) {
        Connection lock;
        try {
            lock = lead(job);
        } catch (SQLException | RuntimeException e) {
            LOG.warn("job lock unavailable; pass skipped job={} error={}", job, e.toString());
            JobMetrics.jobPass(job, false);
            return Optional.empty();
        }
        if (lock == null) {
            // Another replica has this pass. This loop is alive and has nothing to do.
            JobMetrics.jobPass(job, true);
            return Optional.empty();
        }
        T out = null;
        Exception failed = null;
        try {
            out = pass.run();
        } catch (Exception e) {
            failed = e;
        } finally {
            try {
                lock.close();
            } catch (SQLException e) {
                LOG.debug("job lock connection did not close cleanly job={} error={}", job, e.toString());
            }
        }
        if (failed != null) {
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
            LOG.warn("background pass failed job={} error={}", job, failed.toString());
            JobMetrics.jobPass(job, false);
            return Optional.empty();
        }
        JobMetrics.jobPass(job, true);
        return Optional.ofNullable(out);
    }

    /** Seconds since start-up. rust: ops.rs::uptime_secs. */
    public static long uptimeSecs() { return (System.nanoTime() - STARTED_NANOS) / 1_000_000_000L; }

    /** A job that has not succeeded since the process started is measured from the start, so a fresh process does not alert. */
    static boolean isStalled(double sinceOkSecs, double uptimeSecs, long maxAgeSecs) { return Math.min(sinceOkSecs, uptimeSecs) > maxAgeSecs; }

    /** Names of the jobs whose last success in this process is older than their limit. */
    public static List<String> stalled(double nowUnix) {
        Map<String, JobMetrics.Job> jobs = JobMetrics.jobs();
        double uptime = uptimeSecs();
        List<String> out = new ArrayList<>();
        for (Spec s : ALL) {
            JobMetrics.Job j = jobs.get(s.name());
            if (isStalled(nowUnix - (j == null ? 0.0 : j.lastOkUnix()), uptime, s.maxAgeSecs())) out.add(s.name());
        }
        return out;
    }

    /** Each job's last pass in this process, for the status page. */
    public static List<Map<String, Object>> health(double nowUnix) {
        Map<String, JobMetrics.Job> jobs = JobMetrics.jobs();
        List<String> stalled = stalled(nowUnix);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Spec s : ALL) {
            JobMetrics.Job j = jobs.get(s.name());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("job", s.name());
            row.put("last_run_unix", j.lastRunUnix());
            row.put("last_ok_unix", j.lastOkUnix());
            row.put("errors", j.errors());
            row.put("stalled", stalled.contains(s.name()));
            out.add(row);
        }
        return out;
    }
}
