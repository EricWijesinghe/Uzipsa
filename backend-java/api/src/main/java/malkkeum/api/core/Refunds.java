package malkkeum.api.core;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.ProviderError;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.TossPayments;
import malkkeum.api.routes.Cases;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Compensating refunds through the durable {@code refund_queue}: recorded before the provider is called, retried with
 * backoff by the reconciler, at most once per (provider, tx, amount). rust: util.rs (Refund, refund_backoff_mins,
 * QueuedRefund, refund_or_alert, refund_durably, retry_refund, park_for_staff, attempt_refund, fail_dev_refunds).
 */
@Component
public class Refunds {
    private static final Logger LOG = LoggerFactory.getLogger(Refunds.class);
    /** Failed tries after which a stuck refund alerts the owner (ops rule `payment_stuck`), on every further failure. */
    public static final int REFUND_ALERT_AFTER = 3;
    /** A claimed refund is left alone this long, so a slow provider call is never sent twice. */
    public static final int REFUND_LEASE_MINS = 5;
    static final int REFUND_BACKOFF_MAX_MINS = 360;
    public static final String REFUND_COLS = "id, provider, tx_id, amount, cancellable, attempts, checkout_id";
    private static final Map<String, Integer> DEV_REFUND_FAILURES = new HashMap<>();

    /** Where a compensating refund stands. PENDING: the provider has not confirmed it; it waits in refund_queue. */
    public enum Refund { DONE, PENDING }

    /** One refund_queue row. */
    public record QueuedRefund(UUID id, String provider, String txId, long amount, long cancellable, int attempts, UUID checkoutId) {}

    private final JdbcClient db;
    private final Providers providers;
    /** Runs outside the caller's transaction (suspended): Rust writes the queue on the pool, never in the business transaction. */
    private final TransactionTemplate outside;

    public Refunds(JdbcClient db, Providers providers, TransactionTemplate tx) {
        this.db = db;
        this.providers = providers;
        this.outside = new TransactionTemplate(tx.getTransactionManager());
        this.outside.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    /** Minutes to the next try after {@code attempts} tries: 2, 4, 8, ... capped at six hours. */
    public static int refundBackoffMins(int attempts) {
        return Math.min(1 << Math.clamp(attempts, 1, 9), REFUND_BACKOFF_MAX_MINS);
    }

    public static QueuedRefund row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new QueuedRefund(rs.getObject("id", UUID.class), rs.getString("provider"), rs.getString("tx_id"), rs.getLong("amount"),
                rs.getLong("cancellable"), rs.getInt("attempts"), rs.getObject("checkout_id", UUID.class));
    }

    /** Compensating refund when a charge succeeded but saving it did not. */
    public Refund refundOrAlert(String provider, String txId, long amount) { return refundDurably(provider, txId, amount, null); }

    /**
     * Compensating refund, recorded in refund_queue before the provider is called: a failure is retried with backoff, and
     * one (provider, tx, amount) is refunded at most once however often a settle replays.
     */
    public Refund refundDurably(String provider, String txId, long amount, UUID checkout) {
        return outside.execute(s -> durably(provider, txId, amount, checkout));
    }

    private Refund durably(String provider, String txId, long amount, UUID checkout) {
        Optional<QueuedRefund> queued;
        try {
            queued = Sql.on(db, """
                    INSERT INTO refund_queue (provider, tx_id, amount, cancellable, checkout_id, next_at) VALUES ($1, $2, $3, $3, $4, now() + make_interval(mins => $5))
                             ON CONFLICT (provider, tx_id, amount) DO NOTHING RETURNING\s""" + REFUND_COLS, provider, txId, amount, checkout, REFUND_LEASE_MINS)
                    .query((rs, n) -> row(rs)).optional();
        } catch (RuntimeException e) {
            // No retry record possible: refund now, and a failure must reach a human.
            LOG.error("refund queue unavailable provider={} tx_id={} amount={}: {}", provider, txId, amount, e.toString());
            try {
                attemptRefund(new QueuedRefund(new UUID(0, 0), provider, txId, amount, amount, 0, checkout));
                return Refund.DONE;
            } catch (ProviderError pe) {
                LOG.error("COMPENSATING REFUND FAILED - reconcile manually provider={} tx_id={} amount={}: {}", provider, txId, amount, pe.getMessage());
                Ops.record(db, "payment_stuck", "refund_failed");
                return Refund.PENDING;
            }
        }
        if (queued.isPresent()) return retry(queued.get());
        // Already asked for: never call the provider twice; report where the first one stands.
        try {
            boolean done = Sql.on(db, "SELECT done_at IS NOT NULL FROM refund_queue WHERE provider = $1 AND tx_id = $2 AND amount = $3", provider, txId, amount)
                    .query(Boolean.class).single();
            return done ? Refund.DONE : Refund.PENDING;
        } catch (RuntimeException e) {
            LOG.error("refund queue read failed provider={} tx_id={}: {}", provider, txId, e.toString());
            return Refund.PENDING;
        }
    }

    /** One try at a queued refund, saved on its row. A DB error leaves the row leased for a later pass. */
    public Refund retryRefund(QueuedRefund r) { return outside.execute(s -> retry(r)); }

    private Refund retry(QueuedRefund r) {
        ProviderError failed = null;
        try {
            attemptRefund(r);
        } catch (ProviderError e) {
            failed = e;
        }
        int attempts = r.attempts() + 1;
        Refund state = failed == null ? Refund.DONE : Refund.PENDING;
        // A refusal for a moved balance or a test payment under live keys never succeeds on a retry: staff decide, the drain stops.
        boolean testPayment = failed != null && failed.is(ProviderError.Kind.DECLINED) && failed.detail().equals(TossPayments.TEST_MODE_PAYMENT);
        boolean parked = testPayment || failed != null && failed.is(ProviderError.Kind.DECLINED) && failed.detail().equals(TossPayments.BALANCE_MOVED);
        String error = failed == null ? null : failed.getMessage();
        try {
            Sql.on(db, """
                    UPDATE refund_queue SET attempts = $2, done_at = CASE WHEN $3 THEN now() END, last_error = $4,
                                next_at = now() + make_interval(mins => $5), review_required = review_required OR $6 WHERE id = $1""",
                    r.id(), attempts, state == Refund.DONE, error, refundBackoffMins(attempts), parked).update();
        } catch (RuntimeException e) {
            LOG.error("refund outcome not saved refund={}: {}", r.id(), e.toString());
        }
        if (parked) parkForStaff(r, testPayment);
        if (error != null) {
            if (attempts >= REFUND_ALERT_AFTER) {
                LOG.error("COMPENSATING REFUND STILL FAILING - check the PG console error={} provider={} tx_id={} amount={} attempts={}", error,
                        r.provider(), r.txId(), r.amount(), attempts);
                Ops.record(db, "payment_stuck", "refund_failed");
            } else {
                LOG.warn("compensating refund failed; queued for retry error={} provider={} tx_id={} amount={} attempts={}", error, r.provider(),
                        r.txId(), r.amount(), attempts);
            }
        }
        return state;
    }

    /** Opens the staff case and the ops alert for a refund that will not go through on its own. */
    private void parkForStaff(QueuedRefund r, boolean testPayment) {
        try {
            Cases.insert(db, Cases.NewCase.provider(null, testPayment
                    ? "테스트 결제라 실제 환불이 없어요: 토스페이먼츠 테스트 키로 받은 결제(" + r.txId() + ")는 라이브 키로 환불할 수 없고 실제 돈도 오가지 않았어요. A payment made with Toss test keys cannot be refunded with live keys; no real money moved."
                    : "A refund was refused by the payment gateway because the payment balance changed (a cancel made outside the app). Check the payment in the payment gateway's console and refund the rest by hand."));
        } catch (RuntimeException e) {
            LOG.error("refund review case not opened refund={}: {}", r.id(), e.toString());
        }
        Ops.record(db, "payment_stuck", "refund_failed");
    }

    private void attemptRefund(QueuedRefund r) {
        if (providers.dev() && devRefundFails(r.txId())) throw ProviderError.upstream("dev refund failure");
        // After an ambiguous failure the gateway may have cancelled it already. Queued refunds are full refunds.
        boolean realGateway = r.provider().equals(Integrations.TOSS) || r.provider().equals(Providers.TOSS_BILLING);
        if (r.attempts() > 0 && realGateway) {
            try {
                if (providers.payment(r.provider(), r.txId(), r.amount()).status().equals("CANCELLED")) return;
            } catch (ProviderError e) {
                if (!e.is(ProviderError.Kind.NOT_FOUND)) throw e;
                // A saved-card charge Toss still does not know minutes later never happened: nothing to refund.
                if (r.provider().equals(Providers.TOSS_BILLING) && r.attempts() + 1 >= REFUND_ALERT_AFTER) {
                    LOG.warn("queued refund of a Toss charge that never happened; closing it tx_id={}", r.txId());
                    return;
                }
            }
        }
        providers.refundChecked(r.provider(), r.txId(), r.amount(), r.cancellable());
    }

    /** Money left on retired PortOne: one staff case per {@code summary} and the payment_stuck alert. rust: util.rs::flag_retired_gateway. */
    public static void flagRetiredGateway(JdbcClient db, UUID booking, String summary) {
        if (!Cases.disputeOpen(db, summary)) Cases.insert(db, Cases.NewCase.provider(booking, summary));
        Ops.record(db, "payment_stuck", "retired_gateway");
    }

    /** Dev fakes only: the next {@code times} refunds of {@code txId} fail like a provider outage. For tests. */
    public static void failDevRefunds(String txId, int times) {
        synchronized (DEV_REFUND_FAILURES) {
            DEV_REFUND_FAILURES.put(txId, times);
        }
    }

    private static boolean devRefundFails(String txId) {
        synchronized (DEV_REFUND_FAILURES) {
            Integer left = DEV_REFUND_FAILURES.get(txId);
            if (left == null || left <= 0) return false;
            DEV_REFUND_FAILURES.put(txId, left - 1);
            return true;
        }
    }

    /** Post-commit side effects (notifications, chat): a failure is logged and never fails the money. rust: util.rs::best_effort. */
    public static void bestEffort(String what, Runnable f) {
        try {
            f.run();
        } catch (RuntimeException e) {
            LOG.warn("post-commit side effect failed what={}: {}", what, e.toString());
        }
    }
}
