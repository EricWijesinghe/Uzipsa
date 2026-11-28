package malkkeum.api.routes;

import malkkeum.api.routes.BookingMoney.Actor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.core.Struct;
import malkkeum.api.routes.FinanceRoutes.PeriodQuery;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.cashreceipt.CashReceipt;
import malkkeum.domain.finance.Finance.DateRange;
import malkkeum.domain.tax.Tax;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 세금계산서 requests from business customers. The customer gives business details at checkout; once the checkout settles
 * the request is queued for the owner, who exports the queue for the 홈택스 upload (layout UNVERIFIED, see
 * Tax.TAX_INVOICE_HEADERS), issues on 홈택스, then marks each request issued with its approval number.
 * rust: routes/tax_invoices.rs.
 */
@RestController
public class TaxInvoiceRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(TaxInvoiceRoutes.class);
    /** Line item name on the invoice. ACCOUNTANT: confirm the 품목 wording for cleaning services. */
    static final String ITEM_NAME = "청소 서비스";
    static final int MAX_TEXT = 100;
    private static final int MAX_EMAIL_BYTES = 254;
    private static final int MAX_APPROVAL = 40;
    private static final int LIST_LIMIT = 500;
    static final String VIEW_COLUMNS =
            "id, checkout_id, payment_id, business_number, company_name, representative, email, state, approval_number, issued_on, exported_at, created_at";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final FinanceRoutes finance;

    public TaxInvoiceRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, FinanceRoutes finance) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
        this.finance = finance;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record RequestBody(@Req String businessNumber, @Req String companyName, String representative, String businessType, String businessItem,
            String address, @Req String email) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record IssuedBody(@Req String approvalNumber, @Req LocalDate issuedOn) {}


    /** Trims a free-text field and bounds its length. */
    static String clean(String v) {
        String t = RustStr.trim(v == null ? "" : v);
        if (t.codePointCount(0, t.length()) > MAX_TEXT) throw ApiError.badRequest("text_too_long");
        return t;
    }

    /** Basic shape check only: one {@code @}, a dot in the domain part, no spaces. */
    static boolean validEmail(String e) {
        int at = e.indexOf('@');
        if (at < 0) return false;
        String local = e.substring(0, at);
        String domain = e.substring(at + 1);
        return !local.isEmpty() && domain.contains(".") && !domain.startsWith(".") && !domain.endsWith(".")
                && e.codePoints().noneMatch(RustStr::isWhitespace) && e.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_EMAIL_BYTES;
    }

    static Struct viewRow(ResultSet rs) throws SQLException {
        LocalDate issued = rs.getObject("issued_on", LocalDate.class);
        OffsetDateTime exported = rs.getObject("exported_at", OffsetDateTime.class);
        UUID payment = rs.getObject("payment_id", UUID.class);
        return Struct.of("id", rs.getObject("id", UUID.class).toString(), "checkout_id", rs.getObject("checkout_id", UUID.class).toString(),
                "payment_id", payment == null ? null : payment.toString(), "business_number", rs.getString("business_number"),
                "company_name", rs.getString("company_name"), "representative", rs.getString("representative"), "email", rs.getString("email"),
                "state", rs.getString("state"), "approval_number", rs.getString("approval_number"), "issued_on", issued == null ? null : issued.toString(),
                "exported_at", exported == null ? null : exported.toInstant().toString(),
                "created_at", rs.getObject("created_at", OffsetDateTime.class).toInstant().toString());
    }

    Struct view(UUID id) {
        return Sql.on(db, "SELECT " + VIEW_COLUMNS + " FROM tax_invoice_requests WHERE id = $1", id).query((rs, n) -> viewRow(rs)).optional()
                .orElseThrow(ApiError::notFound);
    }

    private static boolean open(String status) { return status.equals("pending") || status.equals("awaiting_deposit"); }

    /** {@code PUT /checkouts/{id}/tax-invoice}: replaces the pending request for the checkout. Only while unpaid. */
    @PutMapping("/v1/checkouts/{id}/tax-invoice")
    public ResponseEntity<byte[]> request(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID checkout = AuthRoutes.pathUuid(idText);
        Body.Parsed p = Body.struct(req, RequestBody.class);
        RequestBody b = Body.bind(p.node(), RequestBody.class);
        p.end();
        // rust: checkouts.rs::load_owned (404 for another customer's checkout).
        String status = Sql.on(db, "SELECT status FROM checkouts WHERE id = $1 AND user_id = $2", checkout, a.id()).query(String.class).optional()
                .orElseThrow(ApiError::notFound);
        if (!open(status)) throw ApiError.conflict("checkout_not_open");
        String businessNumber = CashReceipt.normalizeBusinessNumber(b.businessNumber());
        String companyName = clean(b.companyName());
        if (companyName.isEmpty()) throw ApiError.badRequest("company_name");
        String email = RustStr.trim(b.email());
        if (!validEmail(email)) throw ApiError.badRequest("email");
        UUID id = tx.execute(s -> {
            // Same row lock the settle takes: it waits for this request, or has already marked the checkout paid.
            String now = Sql.on(db, "SELECT status FROM checkouts WHERE id = $1 FOR UPDATE", checkout).query(String.class).single();
            if (!open(now)) throw ApiError.conflict("checkout_not_open");
            Sql.on(db, "DELETE FROM tax_invoice_requests WHERE checkout_id = $1 AND state = 'pending'", checkout).update();
            return Sql.on(db, """
                    INSERT INTO tax_invoice_requests (checkout_id, business_number, company_name, representative, business_type, business_item, address, email, state)
                             VALUES ($1, $2, $3, $4, $5, $6, $7, $8, 'pending') RETURNING id""",
                    checkout, businessNumber, companyName, clean(b.representative()), clean(b.businessType()), clean(b.businessItem()), clean(b.address()), email)
                    .query(UUID.class).single();
        });
        return Http.json(200, view(id));
    }

    /**
     * Called after a checkout settles: links the pending request to the payment and queues it for the owner. A payment
     * already refunded in full by then is cancelled instead, never queued. rust: tax_invoices.rs::on_settled.
     */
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
            LOG.error("tax invoice link failed checkout={} error={}", checkout, e.toString());
        }
    }

    /** Owner queue: requests created in the period that are not yet cancelled. */
    @GetMapping("/v1/admin/finance/tax-invoices")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        DateRange r = FinanceRoutes.resolve(PeriodQuery.parse(Query.parse(req.getQueryString())));
        List<Struct> rows = Sql.on(db, """
                SELECT %s FROM tax_invoice_requests
                         WHERE state IN ('requested', 'issued') AND (created_at AT TIME ZONE 'Asia/Seoul')::date BETWEEN $1 AND $2
                         ORDER BY created_at DESC LIMIT %d""".formatted(VIEW_COLUMNS, LIST_LIMIT), r.from(), r.to())
                .query((rs, n) -> viewRow(rs)).list();
        return Http.json(200, rows);
    }

    record ExportRow(UUID id, Tax.InvoiceRow invoice) {}

    /** Queued requests (state requested) in the range: not exported yet (locked, SKIP LOCKED) or already exported. */
    List<ExportRow> queuedRows(LocalDate from, LocalDate to, boolean unexported) {
        String fresh = unexported ? "AND t.exported_at IS NULL" : "AND t.exported_at IS NOT NULL";
        String lock = unexported ? "FOR UPDATE OF t SKIP LOCKED" : "";
        String sql = """
                SELECT t.id, (t.created_at AT TIME ZONE 'Asia/Seoul')::date AS day, t.business_number, t.company_name, t.representative,
                           t.business_type, t.business_item, t.address, t.email, p.amount
                         FROM tax_invoice_requests t JOIN payments p ON p.id = t.payment_id
                         WHERE t.state = 'requested' %s AND (t.created_at AT TIME ZONE 'Asia/Seoul')::date BETWEEN $1 AND $2
                         ORDER BY t.created_at, t.id %s""".formatted(fresh, lock);
        return Sql.on(finance.exportDb, sql, from, to).query((rs, n) -> new ExportRow(rs.getObject("id", UUID.class),
                new Tax.InvoiceRow(rs.getObject("day", LocalDate.class), rs.getString("business_number"), rs.getString("company_name"),
                        rs.getString("representative"), rs.getString("business_type"), rs.getString("business_item"), rs.getString("address"),
                        rs.getString("email"), ITEM_NAME, rs.getLong("amount")))).list();
    }

    static void invoiceCsv(HttpServletResponse res, List<ExportRow> rows, LocalDate from, LocalDate to) throws IOException {
        CsvOut.download(res, "tax-invoices-" + from + "_" + to, out -> out.rows(Tax.taxInvoiceDocument(rows.stream().map(ExportRow::invoice).toList())));
    }

    /**
     * CSV for the 홈택스 upload: queued requests not exported yet, in the range. Marks them exported and writes the audit
     * row in the same transaction, so a failed write hands out no file and marks nothing.
     */
    @GetMapping("/v1/admin/finance/export/tax-invoices")
    public void export(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = finance.exporter(req);
        PeriodQuery pq = PeriodQuery.parse(Query.parse(req.getQueryString()));
        finance.exportGate(req, a);
        DateRange r = FinanceRoutes.resolve(pq);
        List<ExportRow> rows = tx.execute(s -> {
            List<ExportRow> got = queuedRows(r.from(), r.to(), true);
            UUID[] ids = got.stream().map(ExportRow::id).toArray(UUID[]::new);
            Sql.on(db, "UPDATE tax_invoice_requests SET exported_at = now(), updated_at = now() WHERE id = ANY($1)", (Object) ids).update();
            Ops.audit(db, "staff", a.id(), "finance.export", "tax_invoices",
                    Json.obj("from", r.from().toString(), "to", r.to().toString(), "rows", (long) ids.length));
            return got;
        });
        invoiceCsv(res, rows, r.from(), r.to());
    }

    /**
     * {@code POST /finance/export/tax-invoices/re-export?confirm=true}: the same queued rows again, for a lost or damaged
     * file. Only rows already exported; exported_at stays. Needs the explicit confirm flag and writes an audit row.
     */
    @PostMapping("/v1/admin/finance/export/tax-invoices/re-export")
    public void reExport(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = finance.exporter(req);
        Query q = Query.parse(req.getQueryString());
        PeriodQuery pq = PeriodQuery.parse(q);
        boolean confirm = q.optBool("confirm").orElse(false);
        finance.exportGate(req, a);
        if (!confirm) throw ApiError.badRequest("confirm_required");
        DateRange r = FinanceRoutes.resolve(pq);
        List<ExportRow> rows = queuedRows(r.from(), r.to(), false);
        Ops.audit(db, "staff", a.id(), "tax_invoice.re_export", "tax_invoices",
                Json.obj("from", r.from().toString(), "to", r.to().toString(), "rows", (long) rows.size()));
        invoiceCsv(res, rows, r.from(), r.to());
    }

    /** {@code POST /finance/tax-invoices/{id}/issued}: the owner issued it on 홈택스. Only for queued requests. */
    @PostMapping("/v1/admin/finance/tax-invoices/{id}/issued")
    public ResponseEntity<byte[]> markIssued(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Body.Parsed p = Body.struct(req, IssuedBody.class);
        IssuedBody b = Body.bind(p.node(), IssuedBody.class);
        p.end();
        String approval = RustStr.trim(b.approvalNumber());
        boolean shapeOk = !approval.isEmpty() && approval.length() <= MAX_APPROVAL
                && approval.chars().allMatch(c -> c < 0x80 && (RustStr.isAsciiAlphanumeric((char) c) || c == '-'));
        if (!shapeOk) throw ApiError.badRequest("approval_number");
        int updated = Sql.on(db, "UPDATE tax_invoice_requests SET state = 'issued', approval_number = $2, issued_on = $3, updated_at = now() WHERE id = $1 AND state = 'requested'",
                id, approval, b.issuedOn()).update();
        if (updated == 0) throw ApiError.conflict("not_requested");
        Ops.audit(db, "staff", a.id(), "tax_invoice.issued", "tax_invoice", Json.obj("id", id.toString()));
        return Http.json(200, view(id));
    }

    /**
     * Runs inside the refund transaction when a payment is refunded in full. An open request (pending, or queued and not
     * exported) is cancelled, including one not yet linked to the payment. A request already exported or issued stays
     * (the owner has it): an audit row raises it so it is cancelled on 홈택스. rust: tax_invoices.rs::cancel_for_refunded_payment.
     */
    public static void cancelForRefundedPayment(JdbcClient conn, UUID payment, Actor actor) {
        Sql.on(conn, """
                UPDATE tax_invoice_requests SET state = 'cancelled', updated_at = now()
                         WHERE state IN ('pending', 'requested') AND exported_at IS NULL AND (payment_id = $1 OR (payment_id IS NULL AND checkout_id IN (
                           SELECT id FROM checkouts WHERE provider_payment_id = (SELECT provider_tx_id FROM payments WHERE id = $1))))""", payment).update();
        List<UUID> kept = Sql.on(conn, """
                SELECT id FROM tax_invoice_requests WHERE payment_id = $1 AND (state = 'issued' OR (state = 'requested' AND exported_at IS NOT NULL))""", payment)
                .query(UUID.class).list();
        if (!kept.isEmpty()) {
            Ops.audit(conn, actor.role(), actor.id(), "tax_invoice.refund_needs_cancel", "tax_invoices",
                    Json.obj("payment", payment.toString(), "requests", kept.stream().map(UUID::toString).toList()));
        }
    }
}
