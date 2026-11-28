package malkkeum.api.jobs;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** rust: payout_sync.rs tests. */
class PayoutSyncTest {
    @Test
    void kicksAreSpacedByTheMinimumInterval() {
        PayoutSync.KickClock last = new PayoutSync.KickClock();
        long t0 = System.nanoTime();
        assertTrue(last.due(t0));
        assertFalse(last.due(t0 + java.time.Duration.ofSeconds(29).toNanos()), "too soon");
        assertTrue(last.due(t0 + PayoutSync.KICK_MIN_INTERVAL.toNanos()), "interval passed");
    }

    @Test
    void aFailingPassFreesTheRunningFlag() throws Exception {
        malkkeum.api.core.Config cfg = malkkeum.api.core.Config.from(java.util.Map.of("DATABASE_URL", "postgres://u:p@127.0.0.1:9/x",
                "JWT_SECRET", "jwt-secret-for-tests-0000000000000000", "DATA_KEY", "07".repeat(32))::get);
        javax.sql.DataSource broken = new org.springframework.jdbc.datasource.AbstractDataSource() {
            @Override public java.sql.Connection getConnection() throws java.sql.SQLException { throw new java.sql.SQLException("database down"); }
            @Override public java.sql.Connection getConnection(String u, String p) throws java.sql.SQLException { return getConnection(); }
        };
        PayoutSync sync = new PayoutSync(org.springframework.jdbc.core.simple.JdbcClient.create(broken), cfg, null);
        int before = PayoutSync.KICK_CALLS.get();
        sync.kick();
        assertTrue(PayoutSync.KICK_CALLS.get() - before == 1, "every call counts");
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
        while (PayoutSync.PASS_RUNNING.get() && System.nanoTime() < deadline) Thread.onSpinWait();
        assertFalse(PayoutSync.PASS_RUNNING.get(), "flag reset after the pass blew up");
    }
}
