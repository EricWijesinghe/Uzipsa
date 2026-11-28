package malkkeum.domain.payeeidentifier;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.cashreceipt.CashReceipt;

/**
 * Payee identifier for the 지급명세서: 주민등록번호 (individual) or 사업자등록번호 (business). Pure checks and masking.
 * A checked identifier is its kind and its digits only (hyphens and spaces removed). The digits never serialise and
 * print only masked, since the Rust struct derives Debug only and a whole 주민등록번호 must not reach a response or a log.
 * rust: payee_identifier.rs
 */
public record PayeeIdentifier(PayeeKind kind, @JsonIgnore String digits) {
    private static final int RRN_DIGITS = 13;
    private static final int BUSINESS_DIGITS = 10;
    private static final int VISIBLE_DIGITS = 4;
    /** 주민등록번호 check-digit weights for the first twelve digits. */
    private static final int[] RRN_WEIGHTS = {2, 3, 4, 5, 6, 7, 8, 9, 2, 3, 4, 5};

    public enum PayeeKind {
        RRN("rrn", RRN_DIGITS),
        BUSINESS("business", BUSINESS_DIGITS);

        private final String str;
        private final int digitCount;

        PayeeKind(String str, int digitCount) {
            this.str = str;
            this.digitCount = digitCount;
        }

        public String asStr() { return str; }
    }

    /** 주민등록번호: 13 digits; the last digit checks the first twelve (weights 2..5 repeating). */
    private static boolean rrnCheckDigitOk(String d) {
        int sum = 0;
        for (int i = 0; i < RRN_WEIGHTS.length; i++) sum += (d.charAt(i) - '0') * RRN_WEIGHTS[i];
        return (11 - sum % 11) % 10 == d.charAt(12) - '0';
    }

    /**
     * Accepts 13 digits with a valid 주민등록번호 check digit, or a valid 10-digit 사업자등록번호. Hyphens and spaces are
     * allowed as separators; any other character is refused.
     */
    public static PayeeIdentifier normalize(String raw) {
        if (!raw.chars().allMatch(c -> (c >= '0' && c <= '9') || c == '-' || c == ' ')) throw DomainError.outOfRange("payee_identifier");
        String digits = raw.replace("-", "").replace(" ", "");
        if (digits.length() == RRN_DIGITS && rrnCheckDigitOk(digits)) return new PayeeIdentifier(PayeeKind.RRN, digits);
        if (digits.length() == BUSINESS_DIGITS) {
            CashReceipt.normalizeBusinessNumber(digits);
            return new PayeeIdentifier(PayeeKind.BUSINESS, digits);
        }
        throw DomainError.outOfRange("payee_identifier");
    }

    @Override
    public String toString() { return "PayeeIdentifier[kind=" + kind + ", digits=" + masked(kind.str, last4(this)).orElseThrow() + "]"; }

    /** The last four digits, kept in clear beside the ciphertext so the console can show a masked value. */
    public static String last4(PayeeIdentifier id) { return id.digits().substring(id.digits().length() - VISIBLE_DIGITS); }

    /** Masked display form for a stored kind and last four digits, e.g. {@code *********4568}. */
    public static Optional<String> masked(String kind, String last4) {
        PayeeKind k = switch (kind) {
            case "rrn" -> PayeeKind.RRN;
            case "business" -> PayeeKind.BUSINESS;
            default -> null;
        };
        if (k == null) return Optional.empty();
        return Optional.of("*".repeat(k.digitCount - VISIBLE_DIGITS) + last4);
    }
}
