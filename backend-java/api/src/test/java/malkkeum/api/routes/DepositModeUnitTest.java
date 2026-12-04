package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import malkkeum.domain.Won;
import org.junit.jupiter.api.Test;

/** The deposit_mode percent amounts: the deposit share, a coupon off the 잔금 first, and terms 제4조 per mode. */
class DepositModeUnitTest {
    @Test
    void theDepositIsTheShareRoundedTo100WonAtLeast100AndNeverAboveThePrice() {
        assertEquals(30_000, Consult.depositFor(new Won(300_000), 10).value());
        assertEquals(30_500, Consult.depositFor(new Won(305_000), 10).value());
        assertEquals(3_100, Consult.depositFor(new Won(30_500), 10).value(), "3,050 rounds half up to 3,100");
        assertEquals(100, Consult.depositFor(new Won(12_300), 1).value(), "123 won rounds to 100");
        assertEquals(100, Consult.depositFor(new Won(4_000), 1).value(), "40 won would be 0: the deposit is at least 100");
        assertEquals(50, Consult.depositFor(new Won(50), 1).value(), "and never above the price");
        assertEquals(10_000, Consult.depositFor(new Won(10_000), 100).value(), "100% asks for the whole price");
    }

    @Test
    void aCouponComesOffTheBalanceFirstAndOnlyTheRestLowersTheDeposit() {
        assertEquals(30_000, Consult.depositAfterCoupon(300_000, 10, 0));
        assertEquals(30_000, Consult.depositAfterCoupon(300_000, 10, 20_000), "the 잔금 drops to 250,000, the deposit stays");
        assertEquals(30_000, Consult.depositAfterCoupon(300_000, 10, 270_000), "a coupon as large as the 잔금 leaves the deposit");
        assertEquals(20_000, Consult.depositAfterCoupon(300_000, 10, 280_000), "10,000 more than the 잔금 comes off the deposit");
        assertEquals(0, Consult.depositAfterCoupon(300_000, 10, 300_000), "a coupon covering everything leaves nothing to pay");
        assertEquals(0, Consult.depositAfterCoupon(300_000, 10, 400_000), "never below 0");
    }

    @Test
    void termsArticle4KeepsTodaysTextInFullModeAndNamesTheShareInPercentMode() {
        String full = SellerRoutes.paymentTerms(false, 10);
        assertEquals("예약은 결제가 완료된 때 확정됩니다. 견적형 서비스(이사·입주 청소 등)는 견적 확인 후 예약금 결제로 확정되고, 잔금은 작업 완료 후 결제합니다.", full);
        String percent = SellerRoutes.paymentTerms(true, 15);
        assertTrue(percent.contains("확정 금액의 15%를 예약금으로"), percent);
        assertTrue(percent.contains("쿠폰 할인은 잔금에서 먼저"), percent);
        assertTrue(percent.contains("결제한 금액을 기준으로"), percent);
    }
}
