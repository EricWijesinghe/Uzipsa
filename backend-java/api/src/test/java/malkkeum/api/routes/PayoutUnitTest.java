package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Struct;
import malkkeum.api.integrations.PayoutProvider;
import malkkeum.api.routes.Payout.Action;
import malkkeum.api.routes.Payout.State;
import org.junit.jupiter.api.Test;

/** rust: payout.rs tests, routes/payouts.rs tests, routes/finance.rs tests, plus the seller draft rules. */
class PayoutUnitTest {
    @Test
    void happyPaths() {
        assertEquals(Optional.of(State.SENT), Payout.next(State.REQUESTED, Action.ACCEPT));
        assertEquals(Optional.of(State.PAID), Payout.next(State.SENT, Action.CONFIRM));
        assertEquals(Optional.of(State.PAID), Payout.next(State.REQUESTED, Action.CONFIRM), "manual transfer");
    }

    @Test
    void failedIsRetryableAndOnlyRetryLeavesIt() {
        assertEquals(Optional.of(State.FAILED), Payout.next(State.REQUESTED, Action.REJECT));
        assertEquals(Optional.of(State.FAILED), Payout.next(State.SENT, Action.REJECT));
        assertEquals(Optional.of(State.REQUESTED), Payout.next(State.FAILED, Action.RETRY));
        for (Action a : new Action[] {Action.ACCEPT, Action.CONFIRM, Action.REJECT}) assertEquals(Optional.empty(), Payout.next(State.FAILED, a), a + " must not leave failed");
    }

    @Test
    void paidIsTerminal() {
        for (Action a : Action.values()) assertEquals(Optional.empty(), Payout.next(State.PAID, a), a + " must not change a paid payout");
    }

    @Test
    void sentCannotBeSentTwiceOrRetried() {
        assertEquals(Optional.empty(), Payout.next(State.SENT, Action.ACCEPT));
        assertEquals(Optional.empty(), Payout.next(State.SENT, Action.RETRY));
        assertEquals(Optional.empty(), Payout.next(State.REQUESTED, Action.RETRY));
    }

    @Test
    void stateStringsRoundTrip() {
        for (State s : State.values()) assertEquals(Optional.of(s), State.parse(s.asStr()));
        assertEquals(Optional.empty(), State.parse("pending"));
    }

    @Test
    void memoLeadsWithTheShopName() {
        LocalDate date = LocalDate.of(2026, 11, 18);
        assertEquals("다해 정산 2026-11-18", PayoutRoutes.payoutMemo("다해", date));
        assertEquals("우리집청소 정산 2026-11-18", PayoutRoutes.payoutMemo("우리집청소", date));
    }

    @Test
    void exportFilesCarryTheKindAndRange() {
        assertEquals("ledger-2026-11-01_2026-11-30", FinanceRoutes.exportName("ledger", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)));
    }

    static String code(Runnable r) { return assertThrows(ApiError.class, r::run).code(); }

    @Test
    void sellerDraftValidatesContactBusinessAndAccount() {
        UUID pro = UUID.fromString("01234567-89ab-cdef-0123-456789abcdef");
        PayoutRoutes.SellerInput ok = new PayoutRoutes.SellerInput("individual", " 홍길동 ", null, null, " a@b.kr ", "010-1234-5678");
        PayoutProvider.SellerDraft d = PayoutRoutes.sellerDraft(pro, 3, ok, "004", "12345678901", "홍길동");
        assertEquals("mk0123456789abr3", d.refId());
        assertEquals(new PayoutProvider.Individual("홍길동", "a@b.kr", "01012345678"), d.business());
        assertEquals("invalid_contact", code(() -> PayoutRoutes.sellerDraft(pro, 1,
                new PayoutRoutes.SellerInput("individual", "x", null, null, "no-at", "01012345678"), "004", "1", "h")));
        assertEquals("invalid_contact", code(() -> PayoutRoutes.sellerDraft(pro, 1,
                new PayoutRoutes.SellerInput("individual", "x", null, null, "a@b", "0101234"), "004", "1", "h")));
        assertEquals("invalid_name", code(() -> PayoutRoutes.sellerDraft(pro, 1,
                new PayoutRoutes.SellerInput("individual", "  ", null, null, "a@b", "01012345678"), "004", "1", "h")));
        assertEquals("invalid_business", code(() -> PayoutRoutes.sellerDraft(pro, 1,
                new PayoutRoutes.SellerInput("company", null, "대표", "123-45-678", "a@b", "01012345678"), "004", "1", "h")));
        PayoutProvider.SellerDraft c = PayoutRoutes.sellerDraft(pro, 1,
                new PayoutRoutes.SellerInput("company", "  ", "대표", "123-45-67890", "a@b", "01012345678"), "004", "1", "h");
        assertEquals(new PayoutProvider.Company(Optional.empty(), "대표", "1234567890", "a@b", "01012345678"), c.business(), "a blank name is no name");
        assertEquals("invalid_business_type", code(() -> PayoutRoutes.sellerDraft(pro, 1,
                new PayoutRoutes.SellerInput("other", "x", null, null, "a@b", "01012345678"), "004", "1", "h")));
        assertEquals("invalid_account", code(() -> PayoutRoutes.sellerDraft(pro, 1, ok, "004", "123456789012345", "h")), "account over 14 bytes");
        assertEquals("invalid_account", code(() -> PayoutRoutes.sellerDraft(pro, 1, ok, "004", "1", "가".repeat(51))), "holder over 50 chars");
        assertEquals("invalid_account", code(() -> PayoutRoutes.sellerDraft(pro, 1_000_000, ok, "004", "1", "h")), "refSellerId over 20 chars");
    }

    @Test
    void reasonIsTrimmedAndBounded() {
        assertEquals("계좌 오류", PayoutRoutes.requireReason("  계좌 오류 "));
        assertEquals("reason_required", code(() -> PayoutRoutes.requireReason("  ")));
        assertEquals("reason_required", code(() -> PayoutRoutes.requireReason(null)));
        assertEquals("가".repeat(200), PayoutRoutes.requireReason("가".repeat(200)));
        assertEquals("reason_required", code(() -> PayoutRoutes.requireReason("가".repeat(201))));
        assertEquals(200, PayoutRoutes.truncate("🔑".repeat(300)).codePointCount(0, 400));
    }

    @Test
    void structKeepsDeclarationOrder() {
        assertEquals("{\"z\":1,\"a\":{\"b\":2,\"a\":1},\"m\":{\"a\":1,\"b\":2}}",
                SerdeJson.write(Struct.of("z", 1L, "a", Struct.of("b", 2L, "a", 1L), "m", malkkeum.api.core.Json.obj("b", 2L, "a", 1L))));
        assertTrue(PayoutRoutes.atProvider("sent", null));
        assertTrue(PayoutRoutes.atProvider("requested", "timeout"));
        assertTrue(!PayoutRoutes.atProvider("requested", null) && !PayoutRoutes.atProvider("failed", "x"));
    }
}
