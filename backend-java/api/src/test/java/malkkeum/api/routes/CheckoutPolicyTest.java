package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.RequestId;
import malkkeum.api.integrations.DevPg;
import malkkeum.api.integrations.DevPg.PaymentInfo;
import malkkeum.api.integrations.TossPayments.ProviderPayment;
import malkkeum.api.routes.CheckoutPolicy.Action;
import malkkeum.api.routes.CheckoutPolicy.Recovery;
import malkkeum.api.routes.CheckoutRecon.DiffState;
import malkkeum.api.routes.CheckoutRecon.LocalPayment;
import malkkeum.api.routes.CheckoutRecon.Mismatch;
import org.junit.jupiter.api.Test;

/**
 * Ports of the unit tests in routes/checkout_policy.rs, routes/checkouts.rs, routes/checkout_recon.rs,
 * routes/webhooks.rs, providers/dev_pg.rs, reconciler.rs (in jobs) and util.rs's refund backoff.
 */
class CheckoutPolicyTest {
    private static Recovery recovery(String status, boolean expired, String provider, boolean amountOk, boolean paidByThis) {
        return new Recovery(status, expired, provider, amountOk, paidByThis);
    }

    @Test
    void paidInTimeIsFulfilled() {
        for (String status : List.of("pending", "awaiting_deposit")) assertEquals(Action.FULFIL, CheckoutPolicy.decide(recovery(status, false, "PAID", true, false)));
    }

    @Test
    void paidAfterExpiryIsFulfilledLateNotRefused() {
        assertEquals(Action.FULFIL_LATE, CheckoutPolicy.decide(recovery("pending", true, "PAID", true, false)));
        assertEquals(Action.FULFIL_LATE, CheckoutPolicy.decide(recovery("awaiting_deposit", true, "PAID", true, false)));
        assertEquals(Action.FULFIL_LATE, CheckoutPolicy.decide(recovery("expired", true, "PAID", true, false)));
        assertEquals(Action.FULFIL_LATE, CheckoutPolicy.decide(recovery("expired", false, "PAID", true, false)));
    }

    @Test
    void wrongAmountIsRefundedBeforeAnythingElse() {
        for (String status : List.of("pending", "awaiting_deposit", "expired", "failed")) {
            assertEquals(Action.REFUND_MISMATCH, CheckoutPolicy.decide(recovery(status, false, "PAID", false, false)), status);
        }
    }

    @Test
    void paidOnClosedCheckoutIsRefunded() {
        for (String status : List.of("failed", "cancelled", "refunded")) {
            assertEquals(Action.REFUND_CLOSED, CheckoutPolicy.decide(recovery(status, false, "PAID", true, false)), status);
        }
    }

    @Test
    void secondPaymentOnPaidCheckoutIsRefundedSamePaymentIsNoop() {
        assertEquals(Action.NOTHING, CheckoutPolicy.decide(recovery("paid", false, "PAID", true, true)));
        assertEquals(Action.REFUND_CLOSED, CheckoutPolicy.decide(recovery("paid", false, "PAID", true, false)));
    }

    @Test
    void virtualAccountMovesOpenCheckoutsToAwaitingDeposit() {
        for (String status : List.of("pending", "awaiting_deposit")) {
            assertEquals(Action.MARK_AWAITING_DEPOSIT, CheckoutPolicy.decide(recovery(status, true, "VIRTUAL_ACCOUNT_ISSUED", false, false)));
        }
        assertEquals(Action.NOTHING, CheckoutPolicy.decide(recovery("expired", false, "VIRTUAL_ACCOUNT_ISSUED", false, false)));
        assertEquals(Action.NOTHING, CheckoutPolicy.decide(recovery("paid", false, "VIRTUAL_ACCOUNT_ISSUED", false, true)));
    }

    @Test
    void unpaidExpiredPendingIsClosed() {
        for (String provider : Arrays.asList(null, "READY", "FAILED", "CANCELLED")) {
            assertEquals(Action.MARK_EXPIRED, CheckoutPolicy.decide(recovery("pending", true, provider, false, false)), String.valueOf(provider));
        }
    }

    @Test
    void unpaidOpenCheckoutsAreLeftAlone() {
        for (String status : List.of("pending", "awaiting_deposit", "expired", "failed", "cancelled", "refunded", "paid")) {
            for (boolean expired : new boolean[] {false, true}) {
                for (String provider : Arrays.asList(null, "READY", "FAILED", "CANCELLED")) {
                    Action expected = status.equals("pending") && expired ? Action.MARK_EXPIRED : Action.NOTHING;
                    assertEquals(expected, CheckoutPolicy.decide(recovery(status, expired, provider, false, false)), status + expired + provider);
                }
            }
        }
    }

    @Test
    void moneyActionsOnlyEverFollowAPaidProviderStatus() {
        List<String> statuses = List.of("pending", "awaiting_deposit", "paid", "failed", "cancelled", "expired", "refunded", "unknown");
        List<String> providers = Arrays.asList(null, "PAID", "VIRTUAL_ACCOUNT_ISSUED", "READY", "FAILED", "CANCELLED");
        for (String status : statuses) {
            for (boolean expired : new boolean[] {false, true}) {
                for (String provider : providers) {
                    for (boolean amountOk : new boolean[] {false, true}) {
                        for (boolean paidByThis : new boolean[] {false, true}) {
                            Recovery r = recovery(status, expired, provider, amountOk, paidByThis);
                            Action action = CheckoutPolicy.decide(r);
                            if (!"PAID".equals(provider)) {
                                assertFalse(List.of(Action.FULFIL, Action.FULFIL_LATE, Action.REFUND_MISMATCH, Action.REFUND_CLOSED).contains(action), r + "");
                            }
                            if (action == Action.FULFIL) assertTrue(amountOk && !expired && CheckoutPolicy.isOpenDeposit(status), r + "");
                            if (action == Action.FULFIL_LATE) {
                                assertTrue(amountOk && (expired || status.equals("expired")) && (CheckoutPolicy.isOpenDeposit(status) || status.equals("expired")), r + "");
                            }
                            if (action == Action.REFUND_CLOSED) {
                                assertTrue(!status.equals("pending") && !status.equals("awaiting_deposit") && !status.equals("expired") || status.equals("paid"), r + "");
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void aPaymentBindsOnlyToItsOwnCheckout() {
        UUID ck = RequestId.uuidV7();
        UUID other = RequestId.uuidV7();
        assertEquals(ck.toString(), CheckoutPolicy.bind(ck, ck.toString()).id());
        assertTrue(CheckoutPolicy.bind(ck, other.toString()).foreign(), "another checkout's id");
        assertTrue(CheckoutPolicy.bind(ck, ck.toString().replace("-", "")).foreign(), "exact id only");
        assertTrue(CheckoutPolicy.bind(ck, "pay-123").foreign(), "the orderId is always the checkout id");
        assertEquals("dev:paid:" + ck, CheckoutPolicy.bind(ck, "dev:paid").id());
        assertEquals("dev:paid:" + ck, CheckoutPolicy.bind(ck, "dev:paid:" + ck).id());
        assertTrue(CheckoutPolicy.bind(ck, "dev:paid:" + other).foreign());
        assertTrue(CheckoutPolicy.bind(ck, "dev:paid:junk").foreign());
    }

    @Test
    void boundDevIdsLookUpAsThePlainFake() {
        UUID ck = RequestId.uuidV7();
        assertEquals("dev:kakaopay", CheckoutPolicy.devLookup("dev:kakaopay:" + ck));
        assertEquals("dev:paid", CheckoutPolicy.devLookup("dev:paid"));
        assertEquals(ck.toString(), CheckoutPolicy.devLookup(ck.toString()));
    }

    @Test
    void refundReasonKeepsTheStableCode() {
        assertEquals("price_changed", CheckoutPolicy.refundReason(ApiError.conflict("price_changed")));
        assertEquals("payment_not_found", CheckoutPolicy.refundReason(ApiError.badRequest("payment_not_found")));
        assertEquals("fulfil_failed", CheckoutPolicy.refundReason(ApiError.internal("boom", null)));
        assertEquals("price_changed", CheckoutPolicy.refundReason(ApiError.priceChanged(Map.of())));
        assertEquals("fulfil_failed", CheckoutPolicy.refundReason(new IllegalStateException("db")));
    }

    // ------------------------------------------------------------------ checkouts.rs

    private static PaymentInfo paid(long total, String currency) { return new PaymentInfo("PAID", total, 0, currency, null); }

    @Test
    void exactKrwPaymentSettles() { assertTrue(CheckoutRoutes.amountMatches(52_000, paid(52_000, "KRW"))); }

    @Test
    void wrongAmountOrCurrencyNeverSettles() {
        assertFalse(CheckoutRoutes.amountMatches(52_000, paid(47_000, "KRW")));
        assertFalse(CheckoutRoutes.amountMatches(52_000, paid(52_000, "USD")));
        assertFalse(CheckoutRoutes.amountMatches(52_000, paid(-1, "KRW")));
    }

    @Test
    void onlyPaidStatusSettles() {
        for (String status : List.of("READY", "VIRTUAL_ACCOUNT_ISSUED", "FAILED", "CANCELLED")) {
            assertFalse(CheckoutRoutes.amountMatches(52_000, new PaymentInfo(status, 52_000, 0, "KRW", null)), status);
        }
    }

    @Test
    void closedCheckoutsCannotBeFulfilled() {
        for (String status : List.of("pending", "awaiting_deposit", "expired")) assertTrue(CheckoutRoutes.canSettle(status));
        for (String status : List.of("paid", "failed", "cancelled")) assertFalse(CheckoutRoutes.canSettle(status));
    }

    @Test
    void aBookingChangedUnderLockIsARefundWithNotice() {
        assertTrue(CheckoutRoutes.depositChanged(ApiError.conflict("booking_changed")));
        assertTrue(CheckoutRoutes.depositChanged(ApiError.conflict("price_changed")));
        assertTrue(CheckoutRoutes.depositChanged(ApiError.priceChanged(Map.of())));
        assertTrue(CheckoutRoutes.depositChanged(ApiError.conflict("already_confirmed")));
        assertFalse(CheckoutRoutes.depositChanged(ApiError.conflict("already_paid")));
        assertEquals("booking_changed", CheckoutPolicy.refundReason(ApiError.conflict("booking_changed")));
    }

    @Test
    void orderNamesAndTheVirtualAccountView() {
        assertEquals("청소 예약", CheckoutRoutes.orderName("booking", false));
        assertEquals("청소 예약", CheckoutRoutes.orderName("deposit", true));
        assertEquals("예약금", CheckoutRoutes.orderName("deposit", false));
        assertEquals("잔금", CheckoutRoutes.orderName("balance", false));
        Map<String, Object> view = CheckoutRoutes.virtualAccountView(Map.of("bank", "KOOKMIN", "accountNumber", "1-2", "expiredAt", "x"), 9000);
        assertEquals("KOOKMIN", view.get("bank"));
        assertEquals("1-2", view.get("account_number"));
        assertNull(view.get("holder"));
        assertEquals(9000L, ((Number) view.get("amount")).longValue());
    }

    // ------------------------------------------------------------------ checkout_recon.rs

    @Test
    void refundPendingIsAListableStatus() {
        assertEquals("refund_pending", CheckoutRecon.checkedStatus(java.util.Optional.of("refund_pending")));
        assertThrows(ApiError.class, () -> CheckoutRecon.checkedStatus(java.util.Optional.of("nope")));
    }

    private static ProviderPayment provider(String id, String status, long total) { return new ProviderPayment(id, status, total); }

    private static LocalPayment local(String id, boolean received, long amount) { return new LocalPayment(id, received, amount); }

    private static List<List<String>> codes(List<Mismatch> m) { return m.stream().map(x -> List.of(x.id(), x.code())).toList(); }

    @Test
    void matchingPaymentsProduceNoMismatch() {
        assertTrue(CheckoutRecon.diffPayments(List.of(provider("a", "PAID", 9000), provider("b", "VIRTUAL_ACCOUNT_ISSUED", 5000)),
                List.of(local("a", true, 9000), local("b", false, 5000))).isEmpty());
    }

    @Test
    void paidAtProviderButUnknownLocallyIsFlagged() {
        assertEquals(List.of(List.of("ghost", "missing_locally")), codes(CheckoutRecon.diffPayments(List.of(provider("ghost", "PAID", 7000)), List.of())));
    }

    @Test
    void unknownFailedProviderPaymentIsNotFlagged() {
        assertTrue(CheckoutRecon.diffPayments(List.of(provider("dropped", "FAILED", 7000)), List.of()).isEmpty());
    }

    @Test
    void localReceiptWithoutProviderPaymentIsFlagged() {
        assertEquals(List.of(List.of("lost", "missing_at_provider")), codes(CheckoutRecon.diffPayments(List.of(), List.of(local("lost", true, 4000)))));
    }

    @Test
    void amountDifferenceIsFlaggedOnce() {
        assertEquals(List.of(List.of("a", "amount_differs")),
                codes(CheckoutRecon.diffPayments(List.of(provider("a", "PAID", 9000)), List.of(local("a", true, 8500)))));
    }

    @Test
    void receivedOnOneSideOnlyIsAStatusDifference() {
        assertEquals(List.of(List.of("a", "status_differs")),
                codes(CheckoutRecon.diffPayments(List.of(provider("a", "PAID", 9000)), List.of(local("a", false, 9000)))));
    }

    @Test
    void laterCancellationStillCountsAsReceived() {
        assertTrue(CheckoutRecon.diffPayments(List.of(provider("a", "CANCELLED", 9000)), List.of(local("a", true, 9000))).isEmpty());
    }

    @Test
    void kstDayBoundsRunFromKstMidnightToMidnight() {
        Instant[] b = CheckoutRecon.kstDayBounds(LocalDate.of(2026, 11, 16));
        assertEquals(Instant.parse("2026-11-15T15:00:00Z"), b[0]);
        assertEquals(Instant.parse("2026-11-16T15:00:00Z"), b[1]);
    }

    @Test
    void diffWindowPadsBothEndsByTheGracePeriod() {
        Instant[] w = CheckoutRecon.diffWindow(LocalDate.of(2026, 11, 15));
        assertEquals(Instant.parse("2026-11-14T14:00:00Z"), w[0]);
        assertEquals(Instant.parse("2026-11-15T16:00:00Z"), w[1]);
    }

    @Test
    void paymentJustBeforeKstMidnightIsInBothWindows() {
        Instant until = CheckoutRecon.diffWindow(LocalDate.of(2026, 11, 15))[1];
        assertTrue(Instant.parse("2026-11-15T14:59:00Z").isBefore(until) && Instant.parse("2026-11-15T15:01:00Z").isBefore(until));
    }

    @Test
    void diffWaitsForTheSettleHourKst() {
        LocalDate day = LocalDate.of(2026, 11, 15);
        java.time.Duration hour = java.time.Duration.ofHours(1);
        assertFalse(CheckoutRecon.diffDue(Instant.parse("2026-11-16T17:59:00Z"), day, DiffState.NEVER, hour), "02:59 KST is too early");
        assertTrue(CheckoutRecon.diffDue(Instant.parse("2026-11-16T18:00:00Z"), day, DiffState.NEVER, hour), "03:00 KST runs");
    }

    @Test
    void diffSkipsADoneDayAndARecentAttempt() {
        LocalDate day = LocalDate.of(2026, 11, 15);
        Instant now = Instant.parse("2026-11-16T20:00:00Z");
        assertFalse(CheckoutRecon.diffDue(now, day, new DiffState(day, null), java.time.Duration.ofHours(1)));
        DiffState tried = new DiffState(null, now.minus(java.time.Duration.ofMinutes(10)));
        assertFalse(CheckoutRecon.diffDue(now, day, tried, java.time.Duration.ofHours(1)), "failed attempts wait the interval");
        assertTrue(CheckoutRecon.diffDue(now, day, tried, java.time.Duration.ofMinutes(5)));
    }

    @Test
    void previousDayIsTheClosedKstDay() {
        assertEquals(LocalDate.of(2026, 11, 16), CheckoutRecon.previousKstDay(Instant.parse("2026-11-16T18:00:00Z")));
        assertEquals(LocalDate.of(2026, 11, 15), CheckoutRecon.previousKstDay(Instant.parse("2026-11-16T14:59:00Z")));
    }

    // ------------------------------------------------------------------ webhooks.rs

    @Test
    void tossGateTruthTable() {
        assertEquals(WebhookRoutes.TossGate.VERIFY, WebhookRoutes.tossGate(false, true, true, true), "key and header: verify");
        assertEquals(WebhookRoutes.TossGate.VERIFY, WebhookRoutes.tossGate(true, true, true, true), "dev never skips a real key");
        assertEquals(WebhookRoutes.TossGate.HINT, WebhookRoutes.tossGate(false, true, true, false), "no header: a hint, re-read");
        assertEquals(WebhookRoutes.TossGate.HINT, WebhookRoutes.tossGate(false, true, false, true), "no key: a hint, re-read");
        assertEquals(WebhookRoutes.TossGate.UNAVAILABLE, WebhookRoutes.tossGate(false, false, false, false), "prod without a card");
        assertEquals(WebhookRoutes.TossGate.UNAVAILABLE, WebhookRoutes.tossGate(false, false, true, true));
        assertEquals(WebhookRoutes.TossGate.HINT, WebhookRoutes.tossGate(true, false, false, false), "dev accepts unsigned");
    }

    @Test
    void tossEventsRouteByStatusHint() {
        java.util.function.Function<String, Object> changed = s -> Map.of("eventType", "PAYMENT_STATUS_CHANGED", "data", Map.of("orderId", "o-1", "status", s));
        assertEquals(new WebhookRoutes.TossEvent("o-1", null), WebhookRoutes.tossEvent(changed.apply("DONE")));
        assertEquals(new WebhookRoutes.TossEvent("o-1", "Transaction.Cancelled"), WebhookRoutes.tossEvent(changed.apply("CANCELED")));
        assertEquals(new WebhookRoutes.TossEvent("o-1", "Transaction.PartialCancelled"), WebhookRoutes.tossEvent(changed.apply("PARTIAL_CANCELED")));
        Object deposit = Map.of("createdAt", "x", "secret", "s", "status", "DONE", "transactionKey", "t", "orderId", "o-2");
        assertEquals(new WebhookRoutes.TossEvent("o-2", null), WebhookRoutes.tossEvent(deposit), "DEPOSIT_CALLBACK has no eventType");
        assertNull(WebhookRoutes.tossEvent(Map.of("eventType", "BILLING_DELETED", "data", Map.of("billingKey", "k"))));
        assertNull(WebhookRoutes.tossEvent(Map.of("eventType", "PAYMENT_STATUS_CHANGED", "data", Map.of())), "no order");
        assertNull(WebhookRoutes.tossEvent(Map.of("eventType", 7, "orderId", "o-3")), "a non-string event type is no known kind");
    }

    @Test
    void cancellationPlanFollowsTheProviderBalance() {
        long total = 110_000;
        assertNull(WebhookRoutes.planCancellation(total, 30_000, 30_000), "our own refund or a replay");
        assertNull(WebhookRoutes.planCancellation(total, 0, 0));
        assertEquals("partially_refunded", WebhookRoutes.planCancellation(total, 0, 30_000));
        assertEquals("refunded", WebhookRoutes.planCancellation(total, 30_000, total));
        assertThrows(ApiError.class, () -> WebhookRoutes.planCancellation(total, 0, -1), "a missing amount is retried, never recorded as nothing");
        assertThrows(ApiError.class, () -> WebhookRoutes.planCancellation(total, 0, total + 1), "more than was paid is refused");
    }

    // ------------------------------------------------------------------ dev_pg.rs, util.rs, payments.rs

    @Test
    void devGatewayPaysCheckoutIdsAndKeepsFakes() {
        String id = RequestId.uuidV7().toString();
        PaymentInfo p = DevPg.devPayment(id, 52_000).orElseThrow();
        assertEquals("PAID", p.status());
        assertEquals(52_000, p.total());
        assertEquals("PAID", DevPg.devPayment("dev:paid", 1).orElseThrow().status());
        assertEquals("VIRTUAL_ACCOUNT_ISSUED", DevPg.devPayment("dev:va", 1).orElseThrow().status());
        assertEquals("PAID", DevPg.devPayment("dev:kakaopay", 1).orElseThrow().status());
        assertEquals("kakaopay", DevPg.devMethod("dev:kakaopay").orElseThrow());
        assertTrue(DevPg.devMethod("dev:nope").isEmpty());
        assertTrue(DevPg.devPayment("random-string", 1).isEmpty());
        assertEquals("VIRTUAL_ACCOUNT_ISSUED", DevPg.devPayment("dev:virtual_account", 1).orElseThrow().status());
    }

    @Test
    void refundBackoffDoublesToSixHours() {
        assertEquals(2, malkkeum.api.core.Refunds.refundBackoffMins(0));
        assertEquals(2, malkkeum.api.core.Refunds.refundBackoffMins(1));
        assertEquals(8, malkkeum.api.core.Refunds.refundBackoffMins(3));
        assertEquals(256, malkkeum.api.core.Refunds.refundBackoffMins(8));
        assertEquals(360, malkkeum.api.core.Refunds.refundBackoffMins(9));
        assertEquals(360, malkkeum.api.core.Refunds.refundBackoffMins(50));
    }

    @Test
    void appsFromBeforeTossAreOfferedNothing() {
        assertFalse(PaymentRoutes.opens(java.util.Optional.empty(), "tosspayments"));
        assertFalse(PaymentRoutes.opens(java.util.Optional.empty(), "portone"));
        assertTrue(PaymentRoutes.opens(java.util.Optional.of("portone, tosspayments"), "tosspayments"));
    }
}
