package malkkeum.domain.cashreceipt;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import malkkeum.domain.DomainError;
import org.junit.jupiter.api.Test;

class CashReceiptTest {
    @Test
    void phoneAcceptsHyphenatedMobileNumbers() {
        assertEquals("01012345678", CashReceipt.normalizePhone("010-1234-5678"));
        assertEquals("01012345678", CashReceipt.normalizePhone("01012345678"));
        assertEquals("0111234567", CashReceipt.normalizePhone("011 123 4567"));
    }

    @Test
    void phoneRejectsLandlinesAndGarbage() {
        err(() -> CashReceipt.normalizePhone("02-123-4567"));
        err(() -> CashReceipt.normalizePhone("010-12"));
        assertEquals(DomainError.outOfRange("phone"), err(() -> CashReceipt.normalizePhone("010abc45678")));
    }

    @Test
    void businessNumberChecksTheCheckDigit() {
        // Published sample number with a valid check digit.
        assertEquals("2208162517", CashReceipt.normalizeBusinessNumber("220-81-62517"));
        assertEquals(DomainError.outOfRange("business_number"), err(() -> CashReceipt.normalizeBusinessNumber("220-81-62518")));
        err(() -> CashReceipt.normalizeBusinessNumber("220-81-6251"));
    }

    @Test
    void onlyBankTransferAndVirtualAccountAreCashEligible() {
        assertTrue(CashReceipt.cashEligible("transfer"));
        assertTrue(CashReceipt.cashEligible("virtual_account"));
        assertFalse(CashReceipt.cashEligible("card"));
        assertFalse(CashReceipt.cashEligible("kakaopay"));
    }

    // Java-only: Rust's whitespace is Unicode White_Space, so a no-break space separates too.
    @Test
    void unicodeSpacesAreSeparators() {
        assertEquals("01012345678", CashReceipt.normalizePhone("010 1234　5678"));
    }
}
