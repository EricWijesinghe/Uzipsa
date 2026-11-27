package malkkeum.api.routes;

import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Payments;
import malkkeum.api.integrations.Payments.ProviderError;
import malkkeum.api.integrations.TossPayments;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Compensating refunds recorded in {@code refund_queue} before the gateway is called, and the staff flag for money left
 * on retired PortOne. rust: util.rs (Refund, REFUND_*, refund_backoff_mins, QueuedRefund, refund_or_alert,
 * refund_durably, retry_refund, flag_retired_gateway, park_for_staff, attempt_refund) and routes/cases.rs::insert.
 */
// shortcut: dev-mode refund failure injection (util::fail_dev_refunds) is not ported; add it with the refund drain tests.
@Component
public class RefundQueue {
    private static final Logger LOG = LoggerFactory.getLogger(RefundQueue.class);
    /** Failed tries after which a stuck refund alerts the owner, on every further failure. */
    public static final int REFUND_ALERT_AFTER = 3;
    /** A claimed refund is left alone this long, so a slow provider call is never sent twice. */
    public static final int REFUND_LEASE_MINS = 5;
    private static final int REFUND_BACKOFF_MAX_MINS = 360;
    private static final int BACKOFF_MAX_SHIFT = 9;
    static final int CASE_SLA_HOURS = 24;
    public static final String REFUND_COLS = "id, provider, tx_id, amount, cancellable, attempts, checkout_id";
    private static final String INSERT_CASE_SQL = """
            INSERT INTO cases (booking_id, kind, source, reporter_role, reporter_id, summary, photos, sla_due_at)
                 VALUES ($1, $2, $3, $4, $5, $6, $7, now() + make_interval(hours => $8))""";

    /** Where a compensating refund stands; Pending waits in refund_queue for the drain. */
    public enum Refund { DONE, PENDING }

    public record QueuedRefund(UUID id, String provider, String txId, long amount, long cancellable, int attempts, UUID checkoutId) {}

    private final JdbcClient db;
    private final Payments payments;

    public RefundQueue(JdbcClient db, Payments payments) {
        this.db = db;
        this.payments = payments;
    }

    /** Minutes to the next try after {@code attempts} tries: 2, 4, 8, ... capped at six hours. */
    public static int refundBackoffMins(int attempts) { return Math.min(1 << Math.clamp(attempts, 1, BACKOFF_MAX_SHIFT), REFUND_BACKOFF_MAX_MINS); }

    static QueuedRefund row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new QueuedRefund(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getInt(6),
                rs.getObject(7, UUID.class));
    }

    /** Compensating refund when a charge succeeded but saving it did not. */
    public Refund refundOrAlert(String provider, String txId, long amount) { return refundDurably(provider, txId, amount, null); }

    /** A refund recorded before the provider is called; one (provider, tx, amount) is refunded at most once. */
    public Refund refundDurably(String provider, String txId, long amount, UUID checkout) {
        Optional<QueuedRefund> queued;
        try {
            queued = Sql.on(db, "INSERT INTO refund_queue (provider, tx_id, amount, cancellable, checkout_id, next_at) VALUES ($1, $2, $3, $3, $4, now() + make_interval(mins => $5))\n"
                    + "         ON CONFLICT (provider, tx_id, amount) DO NOTHING RETURNING " + REFUND_COLS, provider, txId, amount, checkout, REFUND_LEASE_MINS)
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
        if (queued.isPresent()) return retryRefund(queued.get());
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

    /** One try at a queued refund, saved on its row. */
    public Refund retryRefund(QueuedRefund r) {
        ProviderError err = null;
        try {
            attemptRefund(r);
        } catch (ProviderError e) {
            err = e;
        }
        int attempts = r.attempts() + 1;
        Refund state = err == null ? Refund.DONE : Refund.PENDING;
        // A refusal for a moved balance never succeeds on a retry: staff decide, the drain stops.
        boolean parked = err != null && err.kind() == ProviderError.Kind.DECLINED && TossPayments.BALANCE_MOVED.equals(err.detail());
        String error = err == null ? null : err.getMessage();
        try {
            Sql.on(db, """
                    UPDATE refund_queue SET attempts = $2, done_at = CASE WHEN $3 THEN now() END, last_error = $4,
                                next_at = now() + make_interval(mins => $5), review_required = review_required OR $6 WHERE id = $1""",
                    r.id(), attempts, state == Refund.DONE, error, refundBackoffMins(attempts), parked).update();
        } catch (RuntimeException e) {
            LOG.error("refund outcome not saved refund={}: {}", r.id(), e.toString());
        }
        if (parked) parkForStaff(r);
        if (error != null) {
            if (attempts >= REFUND_ALERT_AFTER) {
                LOG.error("COMPENSATING REFUND STILL FAILING - check the PG console provider={} tx_id={} amount={} attempts={}: {}", r.provider(), r.txId(),
                        r.amount(), attempts, error);
                Ops.record(db, "payment_stuck", "refund_failed");
            } else {
                LOG.warn("compensating refund failed; queued for retry provider={} tx_id={} amount={} attempts={}: {}", r.provider(), r.txId(), r.amount(),
                        attempts, error);
            }
        }
        return state;
    }

    private void attemptRefund(QueuedRefund r) {
        // After an ambiguous failure the gateway may have cancelled it already. Queued refunds are full refunds.
        boolean realGateway = r.provider().equals(Payments.TOSS) || r.provider().equals(Payments.TOSS_BILLING);
        if (r.attempts() > 0 && realGateway) {
            try {
                if (payments.payment(r.provider(), r.txId(), r.amount()).status().equals("CANCELLED")) return;
            } catch (ProviderError e) {
                if (e.kind() != ProviderError.Kind.NOT_FOUND) throw e;
                // A saved-card charge Toss still does not know minutes later never happened: nothing to refund.
                if (r.provider().equals(Payments.TOSS_BILLING) && r.attempts() + 1 >= REFUND_ALERT_AFTER) {
                    LOG.warn("queued refund of a Toss charge that never happened; closing it tx_id={}", r.txId());
                    return;
                }
            }
        }
        payments.refundChecked(r.provider(), r.txId(), r.amount(), r.cancellable());
    }

    /** rust: routes/cases.rs::insert (kinds other than no_show). */
    public static UUID insertCase(JdbcClient db, UUID booking, String kind, String source, String reporter, UUID reporterId, String summary) {
        return Sql.on(db, INSERT_CASE_SQL + " RETURNING id", booking, kind, source, reporter, reporterId, summary, Sql.jsonb(java.util.List.of()), CASE_SLA_HOURS)
                .query(UUID.class).single();
    }

    private void parkForStaff(QueuedRefund r) {
        try {
            insertCase(db, null, "payment_dispute", "provider", "system", null,
                    "A refund was refused by the payment gateway because the payment balance changed (a cancel made outside the app). Check the payment in the payment gateway's console and refund the rest by hand.");
        } catch (RuntimeException e) {
            LOG.error("refund review case not opened refund={}: {}", r.id(), e.toString());
        }
        Ops.record(db, "payment_stuck", "refund_failed");
    }

    /** Money left on retired PortOne: one staff case per {@code summary} and the payment_stuck alert. */
    public static void flagRetiredGateway(JdbcClient db, UUID booking, String summary) {
        boolean open = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM cases WHERE kind = 'payment_dispute' AND summary = $1)", summary).query(Boolean.class).single();
        if (!open) insertCase(db, booking, "payment_dispute", "provider", "system", null, summary);
        Ops.record(db, "payment_stuck", "retired_gateway");
    }
}
