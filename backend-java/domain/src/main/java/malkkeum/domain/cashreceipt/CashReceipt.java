package malkkeum.domain.cashreceipt;

import malkkeum.domain.DomainError;
import malkkeum.domain.Text;
import malkkeum.domain.Won;

/**
 * 현금영수증 rules: which payments may carry one and how the customer identity is checked. Pure.
 * ACCOUNTANT: mandatory issuance (의무발행) applies to cash-type sales by listed businesses; confirm the industry list
 * covers cleaning services before relying on {@link #MANDATORY_ISSUE_MIN}. rust: cash_receipt.rs
 */
public final class CashReceipt {
    /** 의무발행 threshold: cash-type sales of this amount or more must be receipted (소득세법 시행령; ACCOUNTANT: confirm). */
    public static final Won MANDATORY_ISSUE_MIN = new Won(100_000);
    private static final int[] BUSINESS_WEIGHTS = {1, 3, 7, 1, 3, 7, 1, 3, 5};
    private static final int BUSINESS_DIGITS = 10;

    private CashReceipt() {}

    /** Payment methods a 현금영수증 can be issued for (bank transfer and virtual account, per routes/payments.rs METHODS). */
    public static boolean cashEligible(String method) {
        return method.equals("transfer") || method.equals("virtual_account");
    }

    /** Strips the separators customers type (spaces and hyphens) and keeps the rest. */
    private static String digits(String raw) {
        StringBuilder sb = new StringBuilder();
        raw.codePoints().filter(c -> !Text.isWhitespace(c) && c != '-').forEach(sb::appendCodePoint);
        return sb.toString();
    }

    private static boolean allAsciiDigits(String s) { return s.chars().allMatch(c -> c >= '0' && c <= '9'); }

    /** 휴대폰번호 for 소득공제용: 01[016789] followed by 7 or 8 digits. */
    public static String normalizePhone(String raw) {
        String d = digits(raw);
        boolean ok = d.length() >= 10 && d.length() <= 11 && d.startsWith("01") && allAsciiDigits(d) && "016789".indexOf(d.charAt(2)) >= 0;
        if (!ok) throw DomainError.outOfRange("phone");
        return d;
    }

    /** 사업자등록번호 for 지출증빙용: 10 digits with the official check digit. */
    public static String normalizeBusinessNumber(String raw) {
        String d = digits(raw);
        if (d.length() != BUSINESS_DIGITS || !allAsciiDigits(d)) throw DomainError.outOfRange("business_number");
        int sum = 0;
        for (int i = 0; i < BUSINESS_WEIGHTS.length; i++) sum += (d.charAt(i) - '0') * BUSINESS_WEIGHTS[i];
        sum += (d.charAt(8) - '0') * 5 / 10;
        if ((10 - sum % 10) % 10 != d.charAt(9) - '0') throw DomainError.outOfRange("business_number");
        return d;
    }
}
