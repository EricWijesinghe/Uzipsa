package malkkeum.api.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import org.junit.jupiter.api.Test;

/** rust: jobs.rs tests, and tests/jobs.rs a_job_pass_runs_on_one_replica_at_a_time_and_a_dead_holder_frees_it (TEST_DATABASE_URL). */
class JobsTest {
    private static final long POLL_MS = 50;
    private static final int POLLS = 100;

    @Test
    void aJobStallsOnlyAfterItsLimitAndNeverRightAfterStart() {
        assertFalse(Jobs.isStalled(1_700_000_000.0, 120.0, 600), "never ran, but the process just started");
        assertTrue(Jobs.isStalled(1_700_000_000.0, 601.0, 600), "never ran in a process that is up past the limit");
        assertFalse(Jobs.isStalled(599.0, 86_400.0, 600), "succeeded inside the limit");
        assertTrue(Jobs.isStalled(601.0, 86_400.0, 600), "last success is too old");
    }

    @Test
    void everyJobIsListedBeforeItsFirstPass() {
        List<Map<String, Object>> health = Jobs.health(0.0);
        assertEquals(Jobs.ALL.size(), health.size());
        assertTrue(health.stream().anyMatch(j -> j.get("job").equals("subscription_engine")) && health.stream().anyMatch(j -> j.get("job").equals("notify_outbox")));
        assertEquals(List.of("job", "last_run_unix", "last_ok_unix", "errors", "stalled"), List.copyOf(health.get(0).keySet()));
    }

    @Test
    void passesAreCountedPerJob() {
        JobMetrics.jobPass("points", true);
        JobMetrics.jobPass("points", false);
        JobMetrics.Job j = JobMetrics.jobs().get("points");
        assertTrue(j.lastOkUnix() > 0 && j.lastRunUnix() >= j.lastOkUnix());
        assertEquals(1, j.errors());
        assertFalse(Jobs.stalled(JobMetrics.unixNow()).contains("points"));
    }

    @Test
    void aJobPassRunsOnOneReplicaAtATimeAndADeadHolderFreesIt() throws Exception {
        Optional<TestDb> o = TestDb.open("jobs");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        Config.DbSettings settings = new Config.DbSettings(4, 30_000, 60_000, 500);
        Db.Target target = Db.target(o.get().url(), settings);
        Jobs jobs = Jobs.on(target);
        AtomicInteger runs = new AtomicInteger();
        Jobs.Pass<Boolean> pass = () -> {
            runs.incrementAndGet();
            Thread.sleep(1500);
            return Boolean.TRUE;
        };
        CompletableFuture<Optional<Boolean>> a = CompletableFuture.supplyAsync(() -> jobs.run("test_job", pass));
        CompletableFuture<Optional<Boolean>> b = CompletableFuture.supplyAsync(() -> jobs.run("test_job", pass));
        boolean ranA = a.get().isPresent();
        boolean ranB = b.get().isPresent();
        assertEquals(1, runs.get(), "the second runner skips the pass");
        assertNotEquals(ranA, ranB, "exactly one runner did the work");
        assertTrue(jobs.run("test_job", pass).isPresent(), "the lock ends with the pass");
        assertTrue(jobs.run("test_job", () -> { throw new IllegalStateException("boom"); }).isEmpty(), "a failed pass reports nothing");
        assertTrue(JobMetrics.jobs().get("test_job").errors() >= 1);

        // A replica that dies in the middle of a pass: its connection, and with it the lock, is gone.
        Connection dead = Db.connect(target);
        try (Statement st = dead.createStatement()) {
            st.execute("SELECT pg_advisory_lock(hashtext('job:test_job'))");
        }
        assertTrue(jobs.run("test_job", pass).isEmpty(), "held by the other replica");
        dead.close();
        boolean recovered = false;
        for (int i = 0; i < POLLS && !recovered; i++) {
            recovered = jobs.run("test_job", pass).isPresent();
            if (!recovered) Thread.sleep(POLL_MS);
        }
        assertTrue(recovered, "no stale lease: the next pass runs once the dead holder's connection is gone");
    }
}
