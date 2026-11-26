package malkkeum.api.jobs;

import java.util.Map;
import java.util.TreeMap;

/**
 * Each periodic job's last pass in this process (what /metrics, the status page and the job_stalled alert read).
 * rust: metrics.rs::{Job, job_pass, jobs}.
 */
public final class JobMetrics {
    /** Unix seconds of the last pass and of the last successful one (0 = never in this process), and the failure count. */
    public record Job(double lastRunUnix, double lastOkUnix, long errors) {
        static final Job NEVER = new Job(0, 0, 0);
    }

    private static final Map<String, Job> JOBS = new TreeMap<>();

    private JobMetrics() {}

    static double unixNow() { return System.currentTimeMillis() / 1000.0; }

    /** Records one pass of {@code job}. */
    public static void jobPass(String job, boolean ok) {
        double now = unixNow();
        synchronized (JOBS) {
            Job j = JOBS.getOrDefault(job, Job.NEVER);
            JOBS.put(job, ok ? new Job(now, now, j.errors()) : new Job(now, j.lastOkUnix(), j.errors() + 1));
        }
    }

    /** Every known job with its last pass; a job that has not run yet is listed with zeros, so the full set always shows. */
    public static Map<String, Job> jobs() {
        Map<String, Job> out;
        synchronized (JOBS) {
            out = new TreeMap<>(JOBS);
        }
        for (Jobs.Spec s : Jobs.ALL) out.putIfAbsent(s.name(), Job.NEVER);
        return out;
    }
}
