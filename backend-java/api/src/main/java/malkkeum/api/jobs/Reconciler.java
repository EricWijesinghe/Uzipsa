package malkkeum.api.jobs;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import malkkeum.api.core.Config;
import malkkeum.api.integrations.Providers;
import malkkeum.api.routes.CheckoutRecon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Background recovery for checkouts whose confirm or webhook never arrived (money taken, booking missing), for
 * compensating refunds that failed (refund_queue), and the daily Toss diff. Runs on every replica: each pass claims rows
 * with FOR UPDATE SKIP LOCKED and a lease, and settlement itself is idempotent. Each tick re-reads the live keys, so a
 * Toss card saved later switches recovery on without a restart. rust: reconciler.rs.
 */
// shortcut: its own timer loop (tokio interval semantics, as Scheduler's) so this job lands without editing the shared
// Scheduler; fold into Scheduler.start when the job registry is merged.
@Component
@ConditionalOnProperty(name = "malkkeum.jobs", havingValue = "on")
public class Reconciler implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(Reconciler.class);
    public static final String JOB = "reconciler";
    static final long STOP_TIMEOUT_MS = 10_000;

    private final Config cfg;
    private final Providers providers;
    private final CheckoutRecon recon;
    private final CountDownLatch stop = new CountDownLatch(1);
    private Thread thread;
    private volatile boolean running;

    public Reconciler(Config cfg, Providers providers, CheckoutRecon recon) {
        this.cfg = cfg;
        this.providers = providers;
        this.recon = recon;
    }

    /** Only against a real gateway account: in dev mode the fake reports every checkout as paid. */
    static boolean enabled(boolean devMode, boolean gatewayConfigured) { return gatewayConfigured; }

    /** One tick: open checkouts and stale ones, then the daily diff (its failure is logged and never fails the job). */
    void tick() {
        if (!enabled(cfg.devMode(), providers.integ().tossPayments().isPresent())) {
            JobMetrics.jobPass(JOB, true);
            return;
        }
        Integer open = logStep("checkout reconcile pass", recon::reconcilePass);
        Integer stale = logStep("stale reconcile pass", recon::reconcileStale);
        int[] t = tally(open, stale);
        if (t[0] > 0) LOG.info("checkout reconcile pass checked={}", t[0]);
        logStep("payment diff pass", recon::paymentDiffPass);
        JobMetrics.jobPass(JOB, t[1] == 1);
    }

    /** A failed step is logged and becomes null. */
    static Integer logStep(String step, IntSupplier run) {
        try {
            return run.getAsInt();
        } catch (RuntimeException e) {
            LOG.warn("reconcile step failed step={} error={}", step, e.toString());
            return null;
        }
    }

    /** The sum of the steps that ran, and 1 when every step succeeded (else 0). */
    static int[] tally(Integer... steps) {
        int sum = 0;
        boolean ok = true;
        for (Integer s : steps) {
            if (s == null) ok = false;
            else sum += s;
        }
        return new int[] {sum, ok ? 1 : 0};
    }

    @Override
    public void start() {
        long periodNanos = TimeUnit.SECONDS.toNanos(cfg.reconcileIntervalSecs());
        thread = Thread.ofPlatform().daemon().name("job-" + JOB).start(() -> {
            long next = System.nanoTime();
            while (waitTick(next)) {
                try {
                    tick();
                } catch (RuntimeException e) {
                    LOG.error("background job failed job={} error={}", JOB, e.toString());
                }
                next += periodNanos;
            }
        });
        running = true;
    }

    private boolean waitTick(long at) {
        long wait = at - System.nanoTime();
        try {
            return wait <= 0 ? stop.getCount() > 0 : !stop.await(wait, TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public void stop() {
        stop.countDown();
        if (thread != null) {
            try {
                thread.join(STOP_TIMEOUT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        running = false;
    }

    @Override
    public boolean isRunning() { return running; }
}
