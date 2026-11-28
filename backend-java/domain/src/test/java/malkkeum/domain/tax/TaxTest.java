package malkkeum.domain.tax;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Won;
import malkkeum.domain.finance.Finance;
import malkkeum.domain.finance.Finance.Cell;
import malkkeum.domain.finance.Finance.DateRange;
import malkkeum.domain.tax.Tax.InvoiceRow;
import malkkeum.domain.tax.Tax.PayrollLine;
import malkkeum.domain.tax.Tax.VatInput;
import malkkeum.domain.tax.Tax.VatMethod;
import malkkeum.domain.tax.Tax.VatSplit;
import malkkeum.domain.tax.Tax.Withholding;
import malkkeum.domain.tax.Tax.WithholdingLine;
import org.junit.jupiter.api.Test;

class TaxTest {
    /** The Rust crate's golden CSV, read in place (build.gradle.kts passes its directory). */
    private static String golden(String name) throws IOException {
        return Files.readString(Path.of(System.getProperty("domain.golden"), name), StandardCharsets.UTF_8);
    }

    /** Same loose comparison as the Rust tests: BOM dropped, line endings normalised. */
    private static void assertGolden(String name, List<List<Cell>> doc) throws IOException {
        String out = Finance.csvDocument(doc);
        String trimmed = out.startsWith(Finance.CSV_BOM) ? out.substring(Finance.CSV_BOM.length()) : out;
        assertEquals(golden(name).replace("\r\n", "\n"), trimmed.replace("\r\n", "\n"));
    }

    private static Cell num(long n) { return Cell.number(n); }

    @Test
    void withholdingFloorsIncomeTaxAndLocalTax() {
        Withholding w = Tax.businessWithholding(new Won(123_456));
        assertEquals(new Won(3_703), w.incomeTax()); // 3% = 3703.68
        assertEquals(new Won(370), w.localTax()); // 10% of 3703, floored to 10 won
        assertEquals(new Won(119_383), w.net());
        assertEquals(123_456, w.incomeTax().value() + w.localTax().value() + w.net().value());
    }

    /** Characterization, not agreement: pins the current business withholding (ACCOUNTANT: base and rounding unconfirmed). */
    @Test
    void withholdingRoundingBoundariesGolden() {
        // (gross, income tax, local tax, net): income tax floors to won, local tax floors to 10 won.
        long[][] cases = {{33, 0, 0, 33}, {34, 1, 0, 33}, {3_333, 99, 0, 3_234}, {3_366, 100, 10, 3_256}, {333_333, 9_999, 990, 322_344},
            {1_000_000, 30_000, 3_000, 967_000}};
        for (long[] c : cases) {
            Withholding w = Tax.businessWithholding(new Won(c[0]));
            assertEquals(List.of(c[1], c[2], c[3]), List.of(w.incomeTax().value(), w.localTax().value(), w.net().value()), "gross " + c[0]);
        }
    }

    @Test
    void payrollSumsEachPayoutAndClosesWithATotal() {
        List<PayrollLine> lines = List.of(
                new PayrollLine("a", "김", "T1", "freelance", Tax.businessWithholding(new Won(100_000))),
                new PayrollLine("a", "김", "T1", "freelance", Tax.businessWithholding(new Won(100_000))),
                new PayrollLine("b", "이", "T1", null, Tax.payoutWithholding("business", new Won(50_000))));
        List<List<Cell>> doc = Tax.payrollDocument(lines);
        assertEquals(Cell.text("이름"), doc.get(0).get(0));
        assertEquals(Cell.text("프리랜서"), doc.get(1).get(2));
        assertEquals(List.of(num(2), num(200_000), num(6_000), num(600), num(193_400)), doc.get(1).subList(3, 8));
        assertEquals(Cell.text("미등록"), doc.get(2).get(2));
        assertEquals(List.of(num(1), num(50_000), num(0), num(0), num(50_000)), doc.get(2).subList(3, 8));
        assertEquals(Cell.text("합계"), doc.get(3).get(0));
        assertEquals(List.of(num(3), num(250_000), num(6_000), num(600), num(243_400)), doc.get(3).subList(3, 8));
    }

    @Test
    void withholdingRoundNumbersAndZero() {
        Withholding w = Tax.businessWithholding(new Won(100_000));
        assertEquals(new Withholding(new Won(100_000), new Won(3_000), new Won(300), new Won(96_700)), w);
        Withholding z = Tax.businessWithholding(new Won(0));
        assertEquals(new Withholding(Won.ZERO, Won.ZERO, Won.ZERO, Won.ZERO), z);
        assertEquals(new Won(0), Tax.businessWithholding(new Won(-5)).net());
    }

    @Test
    void quarterRangesCoverTheYearWithoutGaps() {
        assertEquals(new DateRange(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31)), Tax.quarterRange(2026, 1));
        assertEquals(LocalDate.of(2026, 12, 31), Tax.quarterRange(2026, 4).to());
        assertEquals(DomainError.outOfRange("quarter"), err(() -> Tax.quarterRange(2026, 0)));
        err(() -> Tax.quarterRange(2026, 5));
    }

    @Test
    void payoutWithholdingFollowsTheSnapshot() {
        assertEquals(new Won(96_700), Tax.payoutWithholding("freelancer", new Won(100_000)).net());
        assertEquals(new Won(3_000), Tax.payoutWithholding("unset", new Won(100_000)).incomeTax());
        for (String t : List.of("business", "untracked")) {
            Withholding w = Tax.payoutWithholding(t, new Won(100_000));
            assertEquals(List.of(Won.ZERO, Won.ZERO, new Won(100_000)), List.of(w.incomeTax(), w.localTax(), w.net()), t);
        }
    }

    @Test
    void withholdingStatementMatchesGolden() throws IOException {
        List<WithholdingLine> lines = List.of(new WithholdingLine(LocalDate.of(2026, 8, 20), "홍길동", "말끔팀", Tax.businessWithholding(new Won(100_000))));
        assertGolden("withholding_2026.csv", Tax.withholdingDocument(lines));
    }

    @Test
    void vatSplitIsOneEleventhFloored() {
        assertEquals(new VatSplit(100_000, 10_000), Tax.splitVatInclusive(110_000));
        assertEquals(new VatSplit(90_910, 9_090), Tax.splitVatInclusive(100_000));
        assertEquals(new VatSplit(0, 0), Tax.splitVatInclusive(0));
    }

    @Test
    void taxInvoiceDocumentMatchesGolden() throws IOException {
        List<InvoiceRow> rows = List.of(new InvoiceRow(LocalDate.of(2026, 8, 14), "2208162517", "말끔주식회사", "홍길동", "서비스", "청소",
                "서울특별시 강남구 테헤란로 1", "tax@example.test", "청소 서비스", 110_000));
        assertGolden("tax_invoice_2026q3.csv", Tax.taxInvoiceDocument(rows));
    }

    @Test
    void vatDocumentMatchesGolden() throws IOException {
        VatInput input = new VatInput(List.of(new VatMethod("card", 3, 330_000), new VatMethod("transfer", 1, 110_000)), new Won(88_000), new Won(22_000));
        // Git may check the fixture out with LF; compare line endings loosely.
        assertGolden("vat_2026q3.csv", Tax.vatDocument(input));
    }

    // Java-only: people sort in Rust string order (code points), not Java's UTF-16 order.
    @Test
    void payrollOrdersPeopleByCodePoint() {
        Withholding w = Tax.businessWithholding(new Won(1_000));
        List<List<Cell>> doc = Tax.payrollDocument(List.of(new PayrollLine("x", "😀", "T", null, w), new PayrollLine("y", "～", "T", null, w)));
        assertEquals(Cell.text("～"), doc.get(1).get(0));
        assertEquals(DomainError.outOfRange("year"), err(() -> Tax.quarterRange(300_000, 1)));
    }
}
