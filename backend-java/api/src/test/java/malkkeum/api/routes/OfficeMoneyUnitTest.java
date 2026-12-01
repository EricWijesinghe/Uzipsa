package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;

/** M2.4 pure rules: deposit link expiry and hashing, manual-refund holder match, typed account parsing. */
class OfficeMoneyUnitTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void aLinkEndsAtTheFirstOfItsTtlThePaymentDeadlineAndTheVisit() {
        assertEquals(NOW.plus(DepositRoutes.LINK_TTL), DepositRoutes.linkExpiry(NOW, null, null));
        Instant due = NOW.plus(Duration.ofHours(5));
        assertEquals(due, DepositRoutes.linkExpiry(NOW, due, NOW.plus(Duration.ofDays(9))));
        Instant visit = NOW.plus(Duration.ofHours(2));
        assertEquals(visit, DepositRoutes.linkExpiry(NOW, due, visit));
    }

    @Test
    void theTokenHashIsStableAndNotTheToken() {
        String h = DepositRoutes.tokenHash("abc_DEF-123456789012");
        assertEquals(64, h.length());
        assertEquals(h, DepositRoutes.tokenHash("abc_DEF-123456789012"));
        assertNotEquals(h, DepositRoutes.tokenHash("abc_DEF-123456789013"));
    }

    @Test
    void theRefundHolderMustBeTheDepositorSpacesAside() {
        assertTrue(RefundRequestRoutes.sameHolder("홍길동", "홍 길동"));
        assertFalse(RefundRequestRoutes.sameHolder("홍길동", "김철수"));
        assertFalse(RefundRequestRoutes.sameHolder(null, "홍길동"), "no depositor on file, no manual refund");
        assertFalse(RefundRequestRoutes.sameHolder(" ", ""));
    }

    @Test
    void aTypedAccountKeepsDigitsOnly() {
        PartnerRoutes.TypedAccount t = PartnerRoutes.typedAccount(" 국민은행 ", "110-123-456789", " 홍길동 ");
        assertEquals("110123456789", t.digits());
        assertEquals("6789", t.last4());
        assertEquals("국민은행", t.bank());
        assertEquals("홍길동", t.holder());
        assertEquals("invalid_account", assertThrows(ApiError.class, () -> PartnerRoutes.typedAccount("국민", "12-34", "홍")).code());
        assertEquals("invalid_account", assertThrows(ApiError.class, () -> PartnerRoutes.typedAccount(" ", "110123456789", "홍")).code());
    }

    @Test
    void wonReadsWithThousandsSeparators() {
        assertEquals("50,000", DepositRoutes.won(50_000));
    }
}
