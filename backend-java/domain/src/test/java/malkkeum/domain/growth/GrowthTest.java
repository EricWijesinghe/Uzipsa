package malkkeum.domain.growth;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.Won;
import malkkeum.domain.growth.Growth.DiscountKind;
import malkkeum.domain.growth.Growth.ReferralError;
import malkkeum.domain.growth.Growth.ReferralOffer;
import malkkeum.domain.growth.Growth.WelcomeOffer;
import malkkeum.domain.pricing.Pricing.PriceBreakdown;
import org.junit.jupiter.api.Test;

class GrowthTest {
    private static PriceBreakdown price(long list) { return new PriceBreakdown(new Won(list), Won.ZERO, Won.ZERO, new Won(list), 60); }

    private static ReferralError.Kind refusal(org.junit.jupiter.api.function.Executable call) {
        return assertThrows(ReferralError.class, call).kind();
    }

    @Test
    void welcomeIsFirstBookingOnlyAndNeverStacksOnCoupons() {
        WelcomeOffer on = new WelcomeOffer(true, DiscountKind.AMOUNT, 5_000);
        assertTrue(Growth.welcomeApplies(on, 0, false));
        assertFalse(Growth.welcomeApplies(on, 1, false), "second booking");
        assertFalse(Growth.welcomeApplies(on, 0, true), "coupon wins, no stacking");
        assertFalse(Growth.welcomeApplies(on.withEnabled(false), 0, false), "switched off");
    }

    @Test
    void welcomeDiscountIsCappedAndRoundedServerSide() {
        WelcomeOffer amount = new WelcomeOffer(true, DiscountKind.AMOUNT, 10_000);
        assertEquals(new Won(7_000), amount.discountFor(new Won(7_000)), "never below zero");
        WelcomeOffer pct = new WelcomeOffer(true, DiscountKind.PERCENT, 10);
        assertEquals(new Won(5_200).round100(), pct.discountFor(new Won(52_000)));
        assertEquals(Won.ZERO, pct.withEnabled(false).discountFor(new Won(52_000)));
        PriceBreakdown p = Growth.applyWelcome(price(52_000), amount);
        assertEquals(new Won(10_000), p.discount());
        assertEquals(new Won(42_000), p.total());
    }

    @Test
    void welcomeConfigBounds() {
        assertThrows(DomainError.class, () -> new WelcomeOffer(true, DiscountKind.PERCENT, 51).validate());
        assertDoesNotThrow(() -> new WelcomeOffer(true, DiscountKind.PERCENT, 50).validate());
        assertThrows(DomainError.class, () -> new WelcomeOffer(true, DiscountKind.AMOUNT, 0).validate());
        assertThrows(DomainError.class, () -> new ReferralOffer(true, 100_001).validate());
    }

    @Test
    void referralClaimRules() {
        assertEquals(ReferralError.Kind.SELF_REFERRAL, refusal(() -> Growth.checkClaim("01011112222", "01011112222", 0)));
        assertEquals(ReferralError.Kind.ALREADY_BOOKED, refusal(() -> Growth.checkClaim("01011112222", "01033334444", 1)));
        assertDoesNotThrow(() -> Growth.checkClaim("01011112222", "01033334444", 0));
    }

    @Test
    void referralRewardOnceAndOnlyWhenPaid() {
        assertEquals(ReferralError.Kind.NOT_PAID, refusal(() -> Growth.checkReward(false, false)));
        assertEquals(ReferralError.Kind.ALREADY_REWARDED, refusal(() -> Growth.checkReward(true, true)));
        assertDoesNotThrow(() -> Growth.checkReward(false, true));
        assertTrue(Growth.paidInFull(47_000, 47_000L), "fixed service paid up front");
        assertFalse(Growth.paidInFull(47_000, null), "unknown price never counts as paid in full");
        assertFalse(Growth.paidInFull(0, null), "nothing paid");
        assertFalse(Growth.paidInFull(10_000, 50_000L), "quote deposit only");
        assertTrue(Growth.paidInFull(50_000, 50_000L), "quote fully paid");
    }

    @Test
    void owedIsThePriceAfterDiscounts() {
        assertEquals(Optional.of(37_000L), Growth.owedAmount(null, 52_000L, 15_000), "fixed price after coupon");
        assertEquals(Optional.of(40_000L), Growth.owedAmount(40_000L, 52_000L, 0), "quoted price wins");
        assertEquals(Optional.of(40_000L), Growth.owedAmount(45_000L, null, 5_000), "payment request less its coupon");
        assertTrue(Growth.paidInFull(40_000, Growth.owedAmount(45_000L, null, 5_000).orElse(null)), "coupon share is not owed");
        assertEquals(Optional.empty(), Growth.owedAmount(null, null, 0), "no price known");
        assertTrue(Growth.paidInFull(37_000, Growth.owedAmount(null, 52_000L, 15_000).orElse(null)), "paid what it cost after discount");
    }

    @Test
    void socialProofIsHiddenWhenSmall() {
        assertEquals(Optional.empty(), Growth.proofCount(9));
        assertEquals(Optional.of(10L), Growth.proofCount(10));
    }

    @Test
    void scarcityOnlyWhenTrulyLow() {
        assertEquals(Optional.of(2L), Growth.seatsLeftToShow(4L, 2));
        assertEquals(Optional.of(1L), Growth.seatsLeftToShow(4L, 3));
        assertEquals(Optional.empty(), Growth.seatsLeftToShow(4L, 0), "plenty left");
        assertEquals(Optional.empty(), Growth.seatsLeftToShow(4L, 4), "full: handled as SlotFull, not scarcity");
        assertEquals(Optional.empty(), Growth.seatsLeftToShow(null, 99), "unlimited slot");
    }

    @Test
    void namesAreMasked() {
        assertEquals("김*수", Growth.maskName("김민수"));
        assertEquals("김*", Growth.maskName("김민"));
        assertEquals("김*", Growth.maskName("김"));
        assertEquals("고객", Growth.maskName("  "));
        assertEquals("A******e", Growth.maskName("Anna Lee"));
    }

    /** Each case is (review text, public text). Kept cases have input == output. */
    private static void checkReview(String... cases) {
        for (int i = 0; i < cases.length; i += 2) assertEquals(cases[i + 1], Growth.redactContacts(cases[i]), cases[i]);
    }

    @Test
    void publicReviewsHidePhoneNumbers() {
        checkReview(
                "친절해요 010-1234-5678 연락주세요", "친절해요 *** 연락주세요",
                "연락처 010 12 34 56 78", "연락처 ***",
                "010 1234 5678", "***",
                "연락처 ０１０-１２３４-５６７８ 주세요", "연락처 *** 주세요",
                "(010) 1234-5678로 연락", "(***로 연락",
                "010/1234/5678", "***",
                "010 - 1234 - 5678", "***",
                "010–1234–5678", "***",
                "010−1234−5678", "***",
                "010·1234·5678", "***",
                "010 1234 5678", "***",
                "010  1234 5678", "***",
                "+82 10 1234 5678", "+***",
                "01012345678원", "***원",
                "010-1234-5678원", "***원",
                "1012345678원", "***원",
                "010 2026-11-17", "***");
    }

    @Test
    void publicReviewsHideUnitAndPartialNumbers() {
        checkReview(
                "101동 1203호", "101동 ***호",
                "101동　１２０３호", "101동　***호",
                "끝번호 5678", "끝번호 ***",
                "1234 5678원", "***원",
                "0101년", "***년",
                "1203 원룸", "*** 원룸",
                "60000 원", "*** 원");
    }

    @Test
    void publicReviewsKeepDatesYearsPricesAndSmallNumbers() {
        checkReview(
                "3시간 걸렸고 2번 와주셨어요", "3시간 걸렸고 2번 와주셨어요",
                "2 3 번 와주셨어요", "2 3 번 와주셨어요",
                "2026-11-17에 받았어요", "2026-11-17에 받았어요",
                "2026.11.17 방문", "2026.11.17 방문",
                "2026년 11월에 이사", "2026년 11월에 이사",
                "60000원 냈어요", "60000원 냈어요",
                "150,000원", "150,000원",
                "예약 BK2611-00012", "예약 BK2611-00012");
    }

    @Test
    void publicReviewsHideEmailsIncludingFullWidthSigns() {
        checkReview(
                "문의 kim@mail.com 으로", "문의 *** 으로",
                "문의 kim＠mail.com 으로", "문의 *** 으로",
                "문의 kim＠mail．com", "문의 ***",
                "좋아요\nkim@mail.com\n감사", "좋아요\n***\n감사");
    }

    @Test
    void publicReviewsKeepAtSignsThatAreNotEmails() {
        checkReview("@김사장님 감사해요", "@김사장님 감사해요", "최고＠", "최고＠");
    }

    // Java-only.
    @Test
    void referralCodesAreStable() {
        assertEquals("referee_already_booked", new ReferralError(ReferralError.Kind.ALREADY_BOOKED).code());
        assertEquals("😀*", Growth.maskName("😀x"), "a surrogate pair is one char");
    }
}
