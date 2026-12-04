package malkkeum.api.jobs;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import malkkeum.api.integrations.Providers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Starts the background jobs when the server starts and stops them on shutdown: each loop finishes its current pass,
 * then the process waits up to 10 s for them. Timer semantics follow tokio's interval: the first tick fires at start
 * (settings_refresh skips it), then every period, and missed ticks run back to back. Only {@code Main} turns this on
 * (property {@code malkkeum.jobs=on}), so tests and one-off commands never run jobs. rust: lib.rs::serve (job spawns),
 * lib.rs::spawn_settings_refresh, lifecycle.rs::{next_tick, join_jobs}.
 *
 * Ported jobs: settings_refresh, retention, notify_outbox, the realtime listener, noshow, waitlist, booking_lifecycle,
 * quality, quote_close, ops_alerts, marketing, subscription_engine, points, renewals, reconciler, crew_days and payout_sync.
 */
@Component
@ConditionalOnProperty(name = "malkkeum.jobs", havingValue = "on")
public class Scheduler implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(Scheduler.class);
    /** Other replicas pick up keys saved in the setup wizard within this period. rust: lib.rs::SETTINGS_REFRESH. */
    static final long SETTINGS_REFRESH_SECS = 60;
    static final long JOB_STOP_TIMEOUT_MS = 10_000;
    static final String POINTS_JOB = "points";
    static final long POINTS_EVERY_SECS = 3600;

    private final Providers providers;
    private final Jobs jobs;
    private final Retention retention;
    private final BookingJobs booking;
    /**
     * Looked up, not injected: a lifecycle bean that depends on another is stopped before it (Spring stops dependents
     * first), which ran the 10 s job join ahead of the hub's 1012 drain and the web server's graceful shutdown.
     */
    private final org.springframework.beans.factory.ObjectProvider<malkkeum.api.realtime.Hub> hubs;
    private volatile malkkeum.api.realtime.Hub hub;
    private final malkkeum.api.realtime.Notify notify;
    private final org.springframework.jdbc.core.simple.JdbcClient db;
    private final malkkeum.api.core.Config cfg;
    private final malkkeum.api.ops.OpsAlerts opsAlerts;
    private final malkkeum.api.marketing.Marketing marketing;
    private final SubscriptionEngine subscriptionEngine;
    private final Renewals renewals;
    private final org.springframework.transaction.support.TransactionTemplate tx;
    private final PayoutSync payoutSync;
    private final Reconciler reconciler;
    private final CrewJobs crew;
    private final malkkeum.api.routes.IndexNow indexNow;
    private final CountDownLatch stop = new CountDownLatch(1);
    private final List<Thread> threads = new ArrayList<>();
    private volatile boolean running;

    public Scheduler(Providers providers, Jobs jobs, Retention retention, BookingJobs booking,
            org.springframework.beans.factory.ObjectProvider<malkkeum.api.realtime.Hub> hubs, malkkeum.api.realtime.Notify notify, org.springframework.jdbc.core.simple.JdbcClient db,
            malkkeum.api.core.Config cfg, malkkeum.api.ops.OpsAlerts opsAlerts, malkkeum.api.marketing.Marketing marketing,
            SubscriptionEngine subscriptionEngine, Renewals renewals, org.springframework.transaction.support.TransactionTemplate tx,
            PayoutSync payoutSync, Reconciler reconciler, CrewJobs crew, malkkeum.api.routes.IndexNow indexNow) {
        this.indexNow = indexNow;
        this.reconciler = reconciler;
        this.crew = crew;
        this.providers = providers;
        this.jobs = jobs;
        this.retention = retention;
        this.booking = booking;
        this.hubs = hubs;
        this.notify = notify;
        this.db = db;
        this.cfg = cfg;
        this.opsAlerts = opsAlerts;
        this.marketing = marketing;
        this.subscriptionEngine = subscriptionEngine;
        this.renewals = renewals;
        this.tx = tx;
        this.payoutSync = payoutSync;
    }

    /** One tick loop: runs {@code pass} at each tick until the drain signal. */
    void loop(String name, long periodSecs, boolean skipFirst, Runnable pass) {
        Thread t = Thread.ofPlatform().daemon().name("job-" + name).start(() -> {
            long periodNanos = TimeUnit.SECONDS.toNanos(periodSecs);
            long next = System.nanoTime() + (skipFirst ? periodNanos : 0);
            while (nextTick(next)) {
                try {
                    pass.run();
                } catch (RuntimeException e) {
                    LOG.error("background job failed job={} error={}", name, e.toString());
                }
                next += periodNanos;
            }
        });
        threads.add(t);
    }

    /**
     * Waits for the tick at {@code at} (nanoTime). False once draining started (the hub's drain, which comes first on
     * SIGTERM, or this scheduler's stop), so the job returns instead of starting a pass. rust: lifecycle.rs::next_tick
     * on the hub's drain signal.
     */
    private boolean nextTick(long at) {
        while (stop.getCount() > 0 && !hub.isDraining()) {
            long wait = at - System.nanoTime();
            if (wait <= 0) return true;
            try {
                if (stop.await(Math.min(wait, DRAIN_POLL_NANOS), TimeUnit.NANOSECONDS)) return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** How often a waiting loop looks at the hub's drain flag. */
    private static final long DRAIN_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(200);

    @Override
    public void start() {
        hub = hubs.getObject();
        // The keys are loaded before serving (rust: routes::setup::reload in serve); a failure stops the start-up.
        providers.refresh();
        loop("settings_refresh", SETTINGS_REFRESH_SECS, true, () -> {
            boolean ok;
            try {
                providers.refresh();
                ok = true;
            } catch (RuntimeException e) {
                LOG.warn("settings refresh failed error={}", e.toString());
                ok = false;
            }
            JobMetrics.jobPass("settings_refresh", ok);
        });
        loop(Retention.JOB, Retention.EVERY_SECS, false, () -> jobs.run(Retention.JOB, retention::pass));
        booking.start(this::loop);
        // Every replica runs it: rows are claimed with SKIP LOCKED and the next-attempt stamp is the lease (no leader lock).
        loop("notify_outbox", malkkeum.api.realtime.Notify.OUTBOX_EVERY_SECS, false, () -> {
            boolean ok;
            try {
                notify.outboxPass();
                ok = true;
            } catch (RuntimeException e) {
                LOG.warn("notification outbox pass failed error={}", e.toString());
                ok = false;
            }
            JobMetrics.jobPass("notify_outbox", ok);
        });
        hub.spawnListener();
        loop(malkkeum.api.routes.Quality.JOB, malkkeum.api.routes.Quality.RECOMPUTE_EVERY_SECS, false,
                () -> jobs.run(malkkeum.api.routes.Quality.JOB, () -> malkkeum.api.routes.Quality.recomputePass(db, cfg, notify, java.time.Instant.now())));
        // Not leader-locked, as in Rust (ops_alerts.rs::spawn): replicas never mix Rust and Java.
        loop(malkkeum.api.ops.OpsAlerts.JOB, malkkeum.api.ops.OpsAlerts.EVERY_SECS, false,
                () -> JobMetrics.jobPass(malkkeum.api.ops.OpsAlerts.JOB, opsAlerts.pass()));
        loop(malkkeum.api.marketing.Marketing.JOB, malkkeum.api.marketing.Marketing.EVERY_SECS, false,
                () -> jobs.run(malkkeum.api.marketing.Marketing.JOB, marketing::pass));
        loop(SubscriptionEngine.JOB, SubscriptionEngine.EVERY_SECS, false, () -> jobs.run(SubscriptionEngine.JOB, subscriptionEngine::pass));
        loop(POINTS_JOB, POINTS_EVERY_SECS, false, () -> jobs.run(POINTS_JOB, () -> malkkeum.api.routes.PointsRoutes.expireLapsed(db, tx)));
        // Not leader-locked (rust: renewals::spawn): each pass records its own job_pass.
        loop(Renewals.JOB, Renewals.EVERY_SECS, false, () -> {
            boolean ok;
            try {
                renewals.runOnce();
                ok = true;
            } catch (RuntimeException e) {
                LOG.warn("renewal pass failed error={}", e.toString());
                ok = false;
            }
            JobMetrics.jobPass(Renewals.JOB, ok);
        });
        // Not leader-locked, as in Rust (reconciler.rs::spawn): it records its own job_pass.
        loop(Reconciler.JOB, cfg.reconcileIntervalSecs(), false, reconciler::tick);
        // Leader-locked: a day must be auto-accepted and reminded once, whatever the replica count.
        loop(CrewJobs.JOB, CrewJobs.EVERY_SECS, false, () -> jobs.run(CrewJobs.JOB, () -> crew.pass(java.time.Instant.now())));
        // Leader-locked: one replica switches stale accounts off (M10.5; nothing while the switch is off or the days are 0).
        StaleAccounts stale = new StaleAccounts(db, cfg, tx);
        loop(StaleAccounts.JOB, StaleAccounts.EVERY_SECS, false, () -> jobs.run(StaleAccounts.JOB, () -> stale.pass(false)));
        // Leader-locked: one replica tells the search engines about changed pages (IndexNow; Java only).
        loop(malkkeum.api.routes.IndexNow.JOB, malkkeum.api.routes.IndexNow.EVERY_SECS, false, () -> jobs.run(malkkeum.api.routes.IndexNow.JOB, () -> {
            indexNow.pass();
            return Boolean.TRUE;
        }));
        // Not leader-locked, as in Rust (payout_sync.rs::spawn); dev mode never starts it.
        if (!providers.dev()) loop(PayoutSync.JOB, PayoutSync.SYNC_EVERY_SECS, false, payoutSync::scheduledPass);
        running = true;
    }

    @Override
    public void stop() {
        stop.countDown();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(JOB_STOP_TIMEOUT_MS);
        for (Thread t : threads) {
            try {
                t.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (threads.stream().anyMatch(Thread::isAlive)) LOG.warn("background jobs still running at the stop deadline; exiting");
        running = false;
    }

    @Override
    public boolean isRunning() { return running; }

    /**
     * Below the web server's lifecycles (graceful shutdown at DEFAULT_PHASE - 1024, start/stop at - 2048): the loops start
     * before the port opens and stop after it closed and the in-flight requests finished, the order of lib.rs::serve
     * (hub drain, listener closed, requests drained, then jobs joined). In the default phase the 10 s job join ran
     * first and the port kept accepting new requests during it.
     */
    @Override
    public int getPhase() { return SmartLifecycle.DEFAULT_PHASE - 4096; }
}
