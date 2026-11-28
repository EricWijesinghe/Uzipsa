package malkkeum.api.jobs;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.Payout.State;
import malkkeum.api.routes.PayoutRoutes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Background Toss payout sync. Every pass asks the provider about transfers that are still open (sent, or requested
 * after an ambiguous send). It never sends money: each row goes through the same locked path as the owner's sync
 * button. Not leader-locked (a per-process flag), as in Rust. rust: payout_sync.rs.
 */
@Component
public class PayoutSync {
    private static final Logger LOG = LoggerFactory.getLogger(PayoutSync.class);
    public static final String JOB = "payout_sync";
    public static final long SYNC_EVERY_SECS = 600;
    /** Open transfers older than this are stuck, and failed ones younger than it count as fresh failures. */
    public static final int ALERT_AFTER_HOURS = 24;
    /** A Toss send left with no answer for this long needs the owner: sync never settles one Toss does not list. */
    public static final int UNCONFIRMED_AFTER_MINS = 30;
    static final long BATCH = 100;
    /** Webhook kicks start a pass at most this often, however many arrive. */
    static final Duration KICK_MIN_INTERVAL = Duration.ofSeconds(30);

    static final String DUE_SQL = """
            SELECT id FROM payouts
              WHERE provider = 'toss' AND (state = 'sent' OR (state = 'requested' AND failure_reason IS NOT NULL))
              ORDER BY updated_at LIMIT $1""";

    static final String ALERT_SQL = """
            SELECT
              count(*) FILTER (WHERE (state = 'sent' OR (state = 'requested' AND failure_reason IS NOT NULL))
                                 AND updated_at < now() - make_interval(hours => $1)),
              count(*) FILTER (WHERE state = 'failed' AND updated_at > now() - make_interval(hours => $1))
            FROM payouts WHERE provider = 'toss'""";

    static final AtomicBoolean PASS_RUNNING = new AtomicBoolean(false);
    /** Number of kick calls since start (observed by tests). */
    public static final AtomicInteger KICK_CALLS = new AtomicInteger();
    private static final KickClock LAST_KICK = new KickClock();

    private final JdbcClient db;
    private final Config cfg;
    private final PayoutRoutes payouts;

    public PayoutSync(JdbcClient db, Config cfg, PayoutRoutes payouts) {
        this.db = db;
        this.cfg = cfg;
        this.payouts = payouts;
    }

    /** One pass over the open transfers; how many reached paid or failed. A row that errors is logged and retried next pass. */
    public int syncPass() {
        List<UUID> ids = Sql.on(db, DUE_SQL, BATCH).query(UUID.class).list();
        int settled = 0;
        for (UUID id : ids) {
            State state;
            try {
                state = payouts.sync(id);
            } catch (RuntimeException e) {
                LOG.warn("payout sync failed payout={} error={}", id, e.toString());
                continue;
            }
            if (state == State.PAID || state == State.FAILED) {
                settled++;
                Ops.audit(db, "system", null, "payout.sync", id.toString(), Json.obj("state", state.asStr()));
                if (state == State.PAID) payouts.notifyPaid(id);
            }
        }
        return settled;
    }

    /** True while a Toss transfer may exist at the provider (clearing the Toss card or switching to manual would strand it). */
    public static boolean tossTransfersOpen(JdbcClient db) {
        return db.sql("SELECT EXISTS (SELECT 1 FROM payouts WHERE provider = 'toss' AND (state = 'sent' OR (state = 'requested' AND failure_reason IS NOT NULL)))")
                .query(Boolean.class).single();
    }

    /** Ambiguous Toss sends (requested after a send error) older than {@link #UNCONFIRMED_AFTER_MINS}. */
    public static long unconfirmedCount(JdbcClient db) {
        return Sql.on(db, """
                SELECT count(*) FROM payouts WHERE provider = 'toss' AND state = 'requested' AND failure_reason IS NOT NULL
                           AND updated_at < now() - make_interval(mins => $1)""", UNCONFIRMED_AFTER_MINS).query(Long.class).single();
    }

    /** (stuck open transfers, recent Toss failures) for the owner's alert rules. */
    public static long[] alertCounts(JdbcClient db) {
        return Sql.on(db, ALERT_SQL, ALERT_AFTER_HOURS).query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
    }

    /** When the last accepted kick happened. */
    static final class KickClock {
        private Long last;

        /** True when a kick at {@code nowNanos} is far enough after the last accepted one; records it if so. */
        synchronized boolean due(long nowNanos) {
            if (last != null && nowNanos - last < KICK_MIN_INTERVAL.toNanos()) return false;
            last = nowNanos;
            return true;
        }
    }

    /** Runs one pass in the background unless one is running or one started recently (webhook bursts coalesce). */
    public void kick() {
        // Counts every call, dev mode included, so the webhook tests can check the Toss route kicks once.
        KICK_CALLS.incrementAndGet();
        if (cfg.devMode() || !PASS_RUNNING.compareAndSet(false, true)) return;
        if (!LAST_KICK.due(System.nanoTime())) {
            PASS_RUNNING.set(false);
            return;
        }
        Thread.ofVirtual().name("payout-sync-kick").start(() -> {
            try {
                syncPass();
            } catch (RuntimeException e) {
                LOG.warn("payout sync pass from webhook failed error={}", e.toString());
            } finally {
                // Freed even when the pass blows up, so kicks can never stay disabled.
                PASS_RUNNING.set(false);
            }
        });
    }

    /** One scheduled pass with its job_pass metric. Dev mode never schedules it: the fake would report every transfer paid. */
    public void scheduledPass() {
        boolean ok;
        try {
            int n = syncPass();
            if (n > 0) LOG.info("payout sync pass settled={}", n);
            ok = true;
        } catch (RuntimeException e) {
            LOG.warn("payout sync pass failed error={}", e.toString());
            ok = false;
        }
        JobMetrics.jobPass(JOB, ok);
    }
}
