package malkkeum.api.routes;

import java.util.List;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Tax invoice requests as payments settle and refund. rust: routes/tax_invoices.rs::{on_settled, cancel_for_refunded_payment}.
 */
// shortcut: only the two hooks the checkout and webhook paths call; the request and owner routes are the finance slice.
public final class TaxInvoices {
    private static final Logger LOG = LoggerFactory.getLogger(TaxInvoices.class);

    private TaxInvoices() {}

    /** Links a pending request to the payment its checkout settled with. Best effort: a failure is logged. */
    public static void onSettled(JdbcClient db, UUID checkout, String provider, String providerTxId) {
        try {
            Sql.on(db, """
                    UPDATE tax_invoice_requests SET
                               payment_id = (SELECT id FROM payments WHERE provider = $3 AND provider_tx_id = $2 LIMIT 1),
                               state = CASE WHEN (SELECT status FROM payments WHERE provider = $3 AND provider_tx_id = $2 LIMIT 1) = 'refunded'
                                            THEN 'cancelled' ELSE 'requested' END,
                               updated_at = now()
                             WHERE checkout_id = $1 AND state = 'pending'""", checkout, providerTxId, provider).update();
        } catch (RuntimeException e) {
            LOG.error("tax invoice link failed checkout={}: {}", checkout, e.toString());
        }
    }

    /** A fully refunded payment cancels its unexported requests; issued or exported ones are audited for a manual cancel. */
    public static void cancelForRefundedPayment(JdbcClient db, UUID payment, String actorRole, UUID actorId) {
        Sql.on(db, """
                UPDATE tax_invoice_requests SET state = 'cancelled', updated_at = now()
                         WHERE state IN ('pending', 'requested') AND exported_at IS NULL AND (payment_id = $1 OR (payment_id IS NULL AND checkout_id IN (
                           SELECT id FROM checkouts WHERE provider_payment_id = (SELECT provider_tx_id FROM payments WHERE id = $1))))""", payment).update();
        List<UUID> kept = Sql.on(db,
                "SELECT id FROM tax_invoice_requests WHERE payment_id = $1 AND (state = 'issued' OR (state = 'requested' AND exported_at IS NOT NULL))",
                payment).query(UUID.class).list();
        if (!kept.isEmpty()) {
            Ops.audit(db, actorRole, actorId, "tax_invoice.refund_needs_cancel", "tax_invoices",
                    Json.obj("payment", payment.toString(), "requests", kept.stream().map(UUID::toString).toList()));
        }
    }
}
