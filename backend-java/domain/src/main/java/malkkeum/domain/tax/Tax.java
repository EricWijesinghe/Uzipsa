package malkkeum.domain.tax;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.domain.DomainError;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import malkkeum.domain.finance.Finance;
import malkkeum.domain.finance.Finance.Cell;
import malkkeum.domain.finance.Finance.DateRange;

/**
 * Korean tax rules for owner compliance exports. Pure: amounts and dates in, numbers out. Rules marked ACCOUNTANT are not
 * verified against a statute text and must be confirmed (see docs/finance-tax.md). rust: tax.rs
 */
public final class Tax {
    /** 사업소득 원천징수 세율 3% (소득세법 제129조 일대; ACCOUNTANT: confirm article and rate). */
    private static final long BUSINESS_INCOME_TAX_BPS = 300;
    /** chrono's NaiveDate year range; a quarter outside it is refused as Rust does. */
    private static final int MIN_YEAR = -262_144;
    private static final int MAX_YEAR = 262_143;

    private Tax() {}

    /** Withholding split for one payout to a sole-proprietor / freelancer partner. */
    public record Withholding(Won gross, Won incomeTax, Won localTax, Won net) {}

    /**
     * 사업소득 원천징수: income tax = 3% of gross, floored to won. Local income tax = 10% of the income tax, floored to 10
     * won. ACCOUNTANT: confirm base amount (gross vs net-of-fee) and both rounding units.
     */
    public static Withholding businessWithholding(Won gross) {
        long g = Math.max(gross.value(), 0);
        long incomeTax = g * BUSINESS_INCOME_TAX_BPS / 10_000;
        long localTax = incomeTax / 100 * 10;
        return new Withholding(new Won(g), new Won(incomeTax), new Won(localTax), new Won(g - incomeTax - localTax));
    }

    /** Inclusive date range of a Korean calendar quarter (1..=4). */
    public static DateRange quarterRange(int year, int quarter) {
        int startMonth;
        int endMonth;
        int endDay;
        switch (quarter) {
            case 1 -> { startMonth = 1; endMonth = 3; endDay = 31; }
            case 2 -> { startMonth = 4; endMonth = 6; endDay = 30; }
            case 3 -> { startMonth = 7; endMonth = 9; endDay = 30; }
            case 4 -> { startMonth = 10; endMonth = 12; endDay = 31; }
            default -> throw DomainError.outOfRange("quarter");
        }
        if (year < MIN_YEAR || year > MAX_YEAR) throw DomainError.outOfRange("year");
        return new DateRange(LocalDate.of(year, startMonth, 1), LocalDate.of(year, endMonth, endDay));
    }

    /** One payment method's paid sales in the period. */
    public record VatMethod(String method, long count, long amount) {}

    /**
     * Raw period totals gathered by the API from the database. {@code platformFee}: settlements.fee in the period, the
     * existing finance VAT basis. {@code refunds}: refunds in the period on the finance summary basis (cancel date, else
     * payment date). ACCOUNTANT: confirm this basis.
     */
    public record VatInput(List<VatMethod> methods, Won platformFee, Won refunds) {
        public VatInput { methods = List.copyOf(methods); }
    }

    /**
     * Quarterly VAT summary: sales by payment method, then the fee-based VAT estimate. Cash receipt / tax invoice split is
     * added with those features.
     */
    public static List<List<Cell>> vatDocument(VatInput input) {
        List<List<Cell>> doc = new ArrayList<>();
        doc.add(List.of(Cell.text("결제수단"), Cell.text("건수"), Cell.text("결제액")));
        long count = 0;
        long amount = 0;
        for (VatMethod m : input.methods()) {
            count += m.count();
            amount += m.amount();
            doc.add(List.of(Cell.text(m.method()), Cell.number(m.count()), Cell.number(m.amount())));
        }
        doc.add(List.of(Cell.text("합계"), Cell.number(count), Cell.number(amount)));
        doc.add(List.of(Cell.text("환불액"), Cell.number(0), Cell.number(input.refunds().value())));
        doc.add(List.of(Cell.text("플랫폼수수료(과세표준 추정)"), Cell.number(0), Cell.number(input.platformFee().value())));
        doc.add(List.of(Cell.text("부가세 추정(수수료의 10%)"), Cell.number(0), Cell.number(Finance.vatEstimate(input.platformFee()).value())));
        return List.copyOf(doc);
    }

    /** 공급가액 and 세액 of a VAT-inclusive total. */
    public record VatSplit(long supply, long vat) {}

    /**
     * Splits a VAT-inclusive amount into (공급가액, 세액). VAT is 1/11 of the total, floored; supply is the rest.
     * ACCOUNTANT: confirm the rounding rule for 세금계산서 against the invoice rules.
     */
    public static VatSplit splitVatInclusive(long total) {
        long vat = total / 11;
        return new VatSplit(total - vat, vat);
    }

    /** One 세금계산서 line, one per settled checkout that the customer asked to be invoiced. */
    public record InvoiceRow(LocalDate day, String businessNumber, String companyName, String representative, String businessType,
            String businessItem, String address, String email, String itemName, long total) {}

    /**
     * Column layout of the owner's 홈택스 upload sheet. UNVERIFIED: the 홈택스 일괄작성 양식 was not available to check
     * when this was written. Map these columns to the downloaded template with the accountant before uploading.
     */
    public static final List<String> TAX_INVOICE_HEADERS =
            List.of("작성일자", "사업자등록번호", "상호", "대표자", "업태", "종목", "주소", "이메일", "품목", "공급가액", "세액", "합계");

    private static List<Cell> header(List<String> names) { return names.stream().map(Cell::text).toList(); }

    /** Rows for the owner's 홈택스 upload, in request order. Supplier columns are filled on 홈택스 from the owner's login. */
    public static List<List<Cell>> taxInvoiceDocument(List<InvoiceRow> rows) {
        List<List<Cell>> doc = new ArrayList<>();
        doc.add(header(TAX_INVOICE_HEADERS));
        for (InvoiceRow r : rows) {
            VatSplit s = splitVatInclusive(r.total());
            doc.add(List.of(Cell.text(r.day().toString()), Cell.text(r.businessNumber()), Cell.text(r.companyName()), Cell.text(r.representative()),
                    Cell.text(r.businessType()), Cell.text(r.businessItem()), Cell.text(r.address()), Cell.text(r.email()), Cell.text(r.itemName()),
                    Cell.number(s.supply()), Cell.number(s.vat()), Cell.number(r.total())));
        }
        return List.copyOf(doc);
    }

    /**
     * Withholding for a payout, by the partner's tax type as snapshotted on the payout. {@code freelancer} and
     * {@code unset} (not yet classified; withheld as the conservative default) get the 사업소득 split. {@code business}
     * (issues invoices) and {@code untracked} (paid before this rule existed) get none.
     */
    public static Withholding payoutWithholding(String taxType, Won gross) {
        if (taxType.equals("freelancer") || taxType.equals("unset")) return businessWithholding(gross);
        return new Withholding(gross, Won.ZERO, Won.ZERO, gross);
    }

    /** One 지급명세서 line: a paid payout to a withheld partner. */
    public record WithholdingLine(LocalDate day, String payee, String team, Withholding split) {}

    /**
     * Column layout of the 지급명세서 / 간이지급명세서 upload sheet. UNVERIFIED against the 홈택스 layout, and it needs the
     * payee's resident registration number, which the system does not collect yet (see docs/finance-tax.md).
     */
    public static final List<String> WITHHOLDING_HEADERS = List.of("지급일", "상호", "팀명", "소득구분", "지급총액", "소득세", "지방소득세", "실지급액");

    private static List<Cell> amounts(List<Cell> head, long... nums) {
        List<Cell> row = new ArrayList<>(head);
        for (long n : nums) row.add(Cell.number(n));
        return List.copyOf(row);
    }

    /** Rows for the owner's withholding statement, in payment order. */
    public static List<List<Cell>> withholdingDocument(List<WithholdingLine> lines) {
        List<List<Cell>> doc = new ArrayList<>();
        doc.add(header(WITHHOLDING_HEADERS));
        for (WithholdingLine l : lines) {
            Withholding s = l.split();
            doc.add(amounts(List.of(Cell.text(l.day().toString()), Cell.text(l.payee()), Cell.text(l.team()), Cell.text("사업소득")),
                    s.gross().value(), s.incomeTax().value(), s.localTax().value(), s.net().value()));
        }
        return List.copyOf(doc);
    }

    /**
     * One paid payout for the outside-payroll sheet. {@code proId} groups the payouts of one person. {@code employment}:
     * employment type as stored on the profile ({@code freelance} / {@code employee} / {@code contract}), null if not recorded.
     */
    public record PayrollLine(String proId, String name, String team, String employment, Withholding split) {}

    /** Column layout of the per-person amounts sheet handed to an outside payroll service. */
    public static final List<String> PAYROLL_HEADERS = List.of("이름", "팀명", "고용형태", "지급건수", "지급총액", "소득세", "지방소득세", "실지급액");

    private static String employmentLabel(String raw) {
        if (raw == null) return "미등록";
        return switch (raw) {
            case "freelance" -> "프리랜서";
            case "employee" -> "직원";
            case "contract" -> "계약";
            default -> raw;
        };
    }

    private record Person(String name, String proId) {}

    private static final class Sums {
        final String team;
        final String employment;
        final long[] v = new long[5]; // count, gross, income tax, local tax, net

        Sums(String team, String employment) {
            this.team = team;
            this.employment = employment;
        }
    }

    /**
     * One row per person (by name, then id, in Rust string order), summing each payout's split. Each payout is rounded on
     * its own, as it is paid, so the sums are not recomputed from totals. A 합계 row closes the sheet.
     */
    public static List<List<Cell>> payrollDocument(List<PayrollLine> lines) {
        Comparator<Person> order = Comparator.comparing(Person::name, Text::compare).thenComparing(Person::proId, Text::compare);
        Map<Person, Sums> people = new TreeMap<>(order);
        for (PayrollLine l : lines) {
            Sums s = people.computeIfAbsent(new Person(l.name(), l.proId()), k -> new Sums(l.team(), employmentLabel(l.employment())));
            Withholding w = l.split();
            long[] add = {1, w.gross().value(), w.incomeTax().value(), w.localTax().value(), w.net().value()};
            for (int i = 0; i < add.length; i++) s.v[i] += add[i];
        }
        List<List<Cell>> doc = new ArrayList<>();
        doc.add(header(PAYROLL_HEADERS));
        long[] total = new long[5];
        for (Map.Entry<Person, Sums> e : people.entrySet()) {
            Sums s = e.getValue();
            doc.add(amounts(List.of(Cell.text(e.getKey().name()), Cell.text(s.team), Cell.text(s.employment)), s.v));
            for (int i = 0; i < total.length; i++) total[i] += s.v[i];
        }
        doc.add(amounts(List.of(Cell.text("합계"), Cell.text(""), Cell.text("")), total));
        return List.copyOf(doc);
    }
}
