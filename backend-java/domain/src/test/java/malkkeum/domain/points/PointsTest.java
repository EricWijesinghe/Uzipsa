package malkkeum.domain.points;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Won;
import malkkeum.domain.points.Points.Allocation;
import malkkeum.domain.points.Points.Lot;
import malkkeum.domain.points.Points.PointsError;
import malkkeum.domain.points.Points.PointsPolicy;
import malkkeum.domain.points.Points.Split;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class PointsTest {
    private static Instant at(long day) { return Instant.parse("2026-01-01T00:00:00Z").plus(Duration.ofDays(day)); }

    private static Lot<Integer> lot(int id, long issued, long consumed, long expiresDay) { return new Lot<>(id, issued, consumed, at(expiresDay)); }

    private static Allocation<Integer> take(int id, long points) { return new Allocation<>(id, points); }

    private static PointsError refusal(Executable call) { return assertThrows(PointsError.class, call); }

    @Test
    void cashShareScalesARefundToTheCashPaid() {
        assertEquals(46_800, Points.cashShare(46_800, 52_000, 0), "no points: untouched");
        assertEquals(23_400, Points.cashShare(46_800, 52_000, 26_000));
        assertEquals(42_000, Points.cashShare(52_000, 52_000, 10_000), "full refund is all the cash");
        assertEquals(66, Points.cashShare(100, 3, 1), "rounds down");
        assertEquals(100, Points.cashShare(100, 0, 5));
    }

    @Test
    void cashbackIsRoundedOnCashPaidOnly() {
        assertEquals(520, Points.cashback(new Won(52_000), 100));
        assertEquals(0, Points.cashback(new Won(0), 500));
        assertEquals(0, Points.cashback(new Won(47_000), 0), "owner switched cashback off");
    }

    @Test
    void balanceExcludesExpiredLots() {
        List<Lot<Integer>> lots = List.of(lot(1, 1_000, 0, 10), lot(2, 500, 200, 100));
        assertEquals(1_300, Points.available(lots, at(5)));
        assertEquals(300, Points.available(lots, at(10)), "lot 1 lapses at its expiry instant");
    }

    @Test
    void expiringSoonCountsOnlyTheNotifyWindow() {
        List<Lot<Integer>> lots = List.of(lot(1, 1_000, 0, 20), lot(2, 500, 0, 60));
        assertEquals(1_000, Points.expiringWithin(lots, at(0), 30));
        assertEquals(1_500, Points.expiringWithin(lots, at(0), 90));
    }

    @Test
    void spendTakesSoonestExpiringLotsFirst() {
        List<Lot<Integer>> lots = List.of(lot(1, 1_000, 0, 50), lot(2, 800, 0, 20), lot(3, 500, 0, 90));
        assertEquals(List.of(take(2, 800), take(1, 700)), Points.allocate(lots, 1_500, at(0)));
    }

    @Test
    void spendNeverUsesExpiredOrEmptyLots() {
        List<Lot<Integer>> lots = List.of(lot(1, 1_000, 1_000, 50), lot(2, 800, 0, 10));
        assertEquals(PointsError.insufficient(0), refusal(() -> Points.allocate(lots, 800, at(10))));
        assertEquals(PointsError.nonPositive(), refusal(() -> Points.allocate(lots, 0, at(0))));
    }

    @Test
    void spendRefusesMoreThanAvailable() {
        List<Lot<Integer>> lots = List.of(lot(1, 300, 0, 50));
        assertEquals(PointsError.insufficient(300), refusal(() -> Points.allocate(lots, 301, at(0))));
    }

    @Test
    void expiryWritesOnlyTheUnspentRemainder() {
        List<Lot<Integer>> lots = List.of(lot(1, 1_000, 400, 10), lot(2, 500, 0, 10), lot(3, 900, 0, 99));
        assertEquals(List.of(take(1, 600), take(2, 500)), Points.lapsed(lots, at(10)));
        assertTrue(Points.lapsed(lots, at(9)).isEmpty());
    }

    @Test
    void splitPaysPointsFirstAndTheRestByPg() {
        assertEquals(new Split(10_000, new Won(42_000)), Points.splitPayment(new Won(52_000), 10_000, 20_000, 10_000));
        assertEquals(new Won(52_000), Points.splitPayment(new Won(52_000), 0, 20_000, 10_000).pg());
    }

    @Test
    void splitRefusesOverBalanceAndOverCap() {
        assertEquals(PointsError.insufficient(8_000), refusal(() -> Points.splitPayment(new Won(52_000), 9_000, 8_000, 10_000)));
        assertEquals(PointsError.overCap(15_600), refusal(() -> Points.splitPayment(new Won(52_000), 20_000, 90_000, 3_000)));
        assertEquals(PointsError.nonPositive(), refusal(() -> Points.splitPayment(new Won(52_000), -1, 0, 10_000)));
    }

    @Test
    void policyDefaultsAreOffWithOneYearExpiryAnd30DayNotice() {
        PointsPolicy p = PointsPolicy.defaults();
        assertFalse(p.enabled());
        assertEquals(365, p.expiryDays());
        assertEquals(30, p.notifyDays());
        assertDoesNotThrow(p::validate);
        assertThrows(DomainError.class, () -> p.withEarnBps(1_001).validate());
        assertThrows(DomainError.class, () -> p.withNotifyDays(366).validate(), "notice cannot exceed lifetime");
    }

    // Java-only.
    @Test
    void cashShareUses128BitProducts() {
        // amount x cash overflows i64; the quotient fits.
        assertEquals(Long.MAX_VALUE / 2, Points.cashShare(Long.MAX_VALUE, 2_000_000, 1_000_000));
        assertEquals("points_over_cap", PointsError.overCap(1).code());
    }
}
