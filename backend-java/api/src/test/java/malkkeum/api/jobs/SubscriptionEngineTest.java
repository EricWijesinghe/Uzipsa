package malkkeum.api.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import malkkeum.api.integrations.ProviderError;
import malkkeum.api.jobs.SubscriptionEngine.Failure;
import org.junit.jupiter.api.Test;

/** rust: routes/subscription_engine.rs tests. */
class SubscriptionEngineTest {
    @Test
    void retryReusesTheStoredPaymentId() {
        UUID visit = new UUID(0, 0);
        String first = SubscriptionEngine.paymentRefFor(null, visit, 0);
        assertEquals("subvisit-00000000-0000-0000-0000-000000000000-0", first);
        assertEquals(first, SubscriptionEngine.paymentRefFor(first, visit, 0), "the next pass sends the same id");
        assertNotEquals(first, SubscriptionEngine.paymentRefFor(null, visit, 1), "a confirmed decline gives the next try a new id");
    }

    @Test
    void aPaymentThatSettledAtAnotherAmountIsRefundedNotBooked() {
        assertEquals(new SubscriptionEngine.Verdict("book", 0, null), SubscriptionEngine.verdict("PAID", 52_000, 52_000));
        assertEquals(new SubscriptionEngine.Verdict("refund", 52_000, null), SubscriptionEngine.verdict("PAID", 52_000, 47_000));
        assertEquals(new SubscriptionEngine.Verdict("declined", 0, "payment_failed"), SubscriptionEngine.verdict("FAILED", 0, 47_000));
        assertEquals(new SubscriptionEngine.Verdict("declined", 0, "payment_cancelled"), SubscriptionEngine.verdict("CANCELLED", 0, 47_000));
        assertEquals("open", SubscriptionEngine.verdict("VIRTUAL_ACCOUNT_ISSUED", 0, 47_000).kind());
    }

    @Test
    void aRetryNeverFallsAfterTheChargeWindowCloses() {
        LocalDate visit = LocalDate.of(2026, 11, 20);
        // Declined 19:00 KST on 11-19: the window closes at KST midnight (15:00 UTC); the last pass is one interval earlier.
        assertEquals(Instant.parse("2026-11-19T14:55:00Z"), SubscriptionEngine.nextTry(Instant.parse("2026-11-19T10:00:00Z"), 6, visit));
        assertEquals(Instant.parse("2026-11-19T12:00:00Z"), SubscriptionEngine.nextTry(Instant.parse("2026-11-19T06:00:00Z"), 6, visit));
    }

    @Test
    void aDeclineInTheLastMinutesBeforeMidnightHasNoRetryInThePast() {
        assertNull(SubscriptionEngine.nextTry(Instant.parse("2026-11-19T14:57:00Z"), 6, LocalDate.of(2026, 11, 20)));
    }

    @Test
    void onlyACardOrBookingRefusalCountsAndEachFailureSaysItsReason() {
        Failure declined = new Failure.Declined("card_declined");
        assertTrue(SubscriptionEngine.counts(declined) && SubscriptionEngine.counts(new Failure.Blocked()));
        for (Failure f : List.of(new Failure.Repriced(), new Failure.Full(), new Failure.FullRefunded(), new Failure.Refunded())) {
            assertFalse(SubscriptionEngine.counts(f), f.toString());
        }
        String[] card = SubscriptionEngine.notice(declined);
        assertEquals("subscription.payment_failed", card[0]);
        assertNull(SubscriptionEngine.notice(new Failure.Refunded()), "the engine's own refund sends no notice");
        for (Failure f : List.of(new Failure.Repriced(), new Failure.Full(), new Failure.FullRefunded(), new Failure.Blocked())) {
            String[] n = SubscriptionEngine.notice(f);
            assertNotEquals("subscription.payment_failed", n[0], f.toString());
            assertNotEquals(card[2], n[2], f.toString());
        }
    }

    @Test
    void upstreamIsUnknownAndOnlyADeclineFailsTheAttempt() {
        assertEquals("unknown", SubscriptionEngine.settle(null, ProviderError.upstream("timeout")).kind());
        assertEquals(new SubscriptionEngine.Settled("declined", "card_declined"), SubscriptionEngine.settle(null, ProviderError.declined("card_declined")));
        assertEquals(new SubscriptionEngine.Settled("paid", "tx_1"), SubscriptionEngine.settle("tx_1", null));
    }

    @Test
    void clashSqlMatchesTheRustText() {
        assertEquals("o.id <> b.id AND o.visit_date = b.visit_date AND o.status >= 0\n"
                + "           AND o.start_hour * 60 < b.start_hour * 60 + COALESCE(b.minutes, 60)\n"
                + "           AND b.start_hour * 60 < o.start_hour * 60 + COALESCE(o.minutes, 60)", malkkeum.api.routes.ProSchedule.clash("b"));
    }
}
