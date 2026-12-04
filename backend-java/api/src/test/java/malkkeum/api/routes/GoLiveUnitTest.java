package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;

/** Go-live audit (3.10.2): payment-request rules that need no database. */
class GoLiveUnitTest {
    private static final Instant NOW = Instant.parse("2026-12-04T03:00:00Z");

    private static void fits(String method, Instant due, Instant visit) {
        BookingCore.checkVirtualAccountWindow(method, due, visit, NOW);
    }

    @Test
    void aVirtualAccountMustCloseBeforeThePaymentRequestDoes() {
        Instant visit = NOW.plus(Duration.ofDays(7));
        // 48 hours left: the 24-hour account (plus the checkout's own 30 minutes) closes before the deadline.
        assertDoesNotThrow(() -> fits("virtual_account", NOW.plus(Duration.ofHours(48)), visit));
        // 10 hours left: a deposit could land after the request was cancelled, and a deposited account needs a refund account.
        ApiError late = assertThrows(ApiError.class, () -> fits("virtual_account", NOW.plus(Duration.ofHours(10)), visit));
        assertEquals(409, late.status());
        assertEquals("virtual_account_too_late", late.code());
        // Exactly 24 hours left is still too late: the account opens up to 30 minutes after the checkout.
        assertThrows(ApiError.class, () -> fits("virtual_account", NOW.plus(Duration.ofHours(24)), visit));
        // No deadline on the row (a request from before V1): the visit start bounds it.
        assertThrows(ApiError.class, () -> fits("virtual_account", null, NOW.plus(Duration.ofHours(20))));
        assertDoesNotThrow(() -> fits("virtual_account", null, visit));
        // Other methods settle at once: never refused here.
        assertDoesNotThrow(() -> fits("card", NOW.plus(Duration.ofHours(1)), visit));
        assertDoesNotThrow(() -> fits("transfer", NOW.plus(Duration.ofHours(1)), visit));
    }

    @Test
    void theDepositLinkTextSaysPaymentWhenTheRequestIsPaidInFull() {
        String full = DepositRoutes.linkText("우집사", "B-1", 120_000, true, "https://x/pay");
        assertEquals("[우집사] 예약 B-1 결제 금액 120,000원 결제 링크예요.\nhttps://x/pay", full);
        assertFalse(full.contains("예약금"), "consult-first pays the whole price: no 예약금 wording");
        String part = DepositRoutes.linkText("우집사", "B-1", 30_000, false, "https://x/pay");
        assertTrue(part.contains("예약금 30,000원"), part);
    }
}
