package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.FinanceRoutes.PeriodQuery;
import malkkeum.api.security.Auth;
import malkkeum.domain.Won;
import malkkeum.domain.finance.Finance.DateRange;
import malkkeum.domain.tax.Tax;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner tax exports for an outside accountant or payroll service: the 지급명세서 CSV for withheld partners, and one row
 * per person with paid amounts and withholding. Employees are included with their amounts; the system does not run
 * payroll itself. rust: routes/finance_payroll.rs.
 */
@RestController
public class FinancePayroll {
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final FinanceRoutes finance;

    public FinancePayroll(JdbcClient db, TransactionTemplate tx, FinanceRoutes finance) {
        this.db = db;
        this.tx = tx;
        this.finance = finance;
    }

    /** 지급명세서 for paid payouts to withheld partners, by KST payment date (layout UNVERIFIED, see Tax.WITHHOLDING_HEADERS). */
    @GetMapping("/v1/admin/finance/export/withholding")
    public void exportWithholding(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = finance.exporter(req);
        PeriodQuery pq = PeriodQuery.parse(Query.parse(req.getQueryString()));
        finance.exportGate(req, a);
        DateRange r = FinanceRoutes.resolve(pq);
        CsvOut.download(res, FinanceRoutes.exportName("withholding", r.from(), r.to()), out -> tx.executeWithoutResult(s -> {
            List<Tax.WithholdingLine> lines = Sql.on(finance.exportDb, """
                    SELECT (p.paid_at AT TIME ZONE 'Asia/Seoul')::date, pr.name, pr.team_name, p.amount, p.tax_type
                             FROM payouts p JOIN pros pr ON pr.id = p.pro_id
                             WHERE p.state = 'paid' AND p.tax_type IN ('freelancer', 'unset')
                               AND p.paid_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND p.paid_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
                             ORDER BY p.paid_at, p.id""", r.from(), r.to())
                    .query((rs, n) -> new Tax.WithholdingLine(rs.getObject(1, LocalDate.class), rs.getString(2), rs.getString(3),
                            Tax.payoutWithholding(rs.getString(5), new Won(rs.getLong(4))))).list();
            Ops.audit(db, "staff", a.id(), "finance.export", "withholding", FinanceRoutes.range(r.from(), r.to()));
            out.rows(Tax.withholdingDocument(lines));
        }));
    }

    /** Paid payouts in the KST date range, split per payout, then summed per person by Tax.payrollDocument. */
    @GetMapping("/v1/admin/finance/export/payroll")
    public void exportPayroll(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = finance.exporter(req);
        PeriodQuery pq = PeriodQuery.parse(Query.parse(req.getQueryString()));
        finance.exportGate(req, a);
        DateRange r = FinanceRoutes.resolve(pq);
        CsvOut.download(res, FinanceRoutes.exportName("payroll", r.from(), r.to()), out -> tx.executeWithoutResult(s -> {
            List<Tax.PayrollLine> lines = Sql.on(finance.exportDb, """
                    SELECT pr.id::text, pr.name, pr.team_name, pp.employment_type, p.amount, p.tax_type
                             FROM payouts p
                             JOIN pros pr ON pr.id = p.pro_id
                             LEFT JOIN pro_profiles pp ON pp.pro_id = pr.id
                             WHERE p.state = 'paid'
                               AND p.paid_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND p.paid_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
                             ORDER BY p.paid_at, p.id""", r.from(), r.to())
                    .query((rs, n) -> new Tax.PayrollLine(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            Tax.payoutWithholding(rs.getString(6), new Won(rs.getLong(5))))).list();
            Ops.audit(db, "staff", a.id(), "finance.export", "payroll", FinanceRoutes.range(r.from(), r.to()));
            out.rows(Tax.payrollDocument(lines));
        }));
    }
}
