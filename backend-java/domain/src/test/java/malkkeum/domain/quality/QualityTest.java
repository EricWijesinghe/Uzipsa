package malkkeum.domain.quality;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.quality.Quality.OwnerOverride;
import malkkeum.domain.quality.Quality.QualityInputs;
import malkkeum.domain.quality.Quality.QualityStatus;
import malkkeum.domain.quality.Quality.QualityThresholds;
import malkkeum.domain.quality.Quality.QualityTip;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;

class QualityTest {
    /** Counts in the Rust field order: rating sum, rating count, assigned, completed, check-ins, on time, cancels, complaints. */
    private static QualityInputs in(long... v) { return new QualityInputs(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7]); }

    private static QualityInputs perfect() { return in(50, 10, 40, 40, 40, 40, 0, 0); }

    @Test
    void newPartnerWithNoHistoryScoresNearPrior() {
        // No data: every component equals its prior, so the score is high but not 100.
        int s = Quality.score(QualityInputs.ZERO);
        assertTrue(s >= 88 && s <= 95, "got " + s);
    }

    @Test
    void oneBadRatingDoesNotZeroANewPartner() {
        double rating = Quality.components(in(1, 1, 0, 0, 0, 0, 0, 0)).rating();
        assertTrue(rating > 0.5, "smoothed rating should stay near prior, got " + rating);
    }

    @Test
    void perfectRecordScoresHigh() {
        assertTrue(Quality.score(perfect()) >= 95);
    }

    @Test
    void lateCheckinsLowerTheScore() {
        assertTrue(Quality.score(in(50, 10, 40, 40, 40, 10, 0, 0)) < Quality.score(perfect()));
    }

    @Test
    void cancellationsAndComplaintsLowerTheScore() {
        assertTrue(Quality.score(in(50, 10, 40, 40, 40, 40, 12, 0)) < Quality.score(perfect()));
        assertTrue(Quality.score(in(50, 10, 40, 40, 40, 40, 0, 12)) < Quality.score(perfect()));
    }

    @Test
    void scoreIsWithin0And100() {
        QualityInputs worst = in(500, 500, 500, 0, 500, 0, 500, 500);
        assertDoesNotThrow(worst::validate);
        assertTrue(Quality.score(worst) <= 100);
        assertTrue(Quality.score(worst) < 30);
    }

    @Test
    void validateRejectsImpossibleCounts() {
        assertDoesNotThrow(() -> perfect().validate());
        assertThrows(DomainError.class, () -> in(1, 2, 40, 40, 40, 40, 0, 0).validate());
        assertThrows(DomainError.class, () -> in(11, 2, 40, 40, 40, 40, 0, 0).validate());
        assertThrows(DomainError.class, () -> in(50, 10, 40, 41, 40, 40, 0, 0).validate());
        assertThrows(DomainError.class, () -> in(50, 10, 40, 40, 40, 41, 0, 0).validate());
    }

    @Test
    void statusBands() {
        QualityThresholds t = QualityThresholds.DEFAULT;
        OwnerOverride none = OwnerOverride.NONE;
        assertEquals(QualityStatus.OK, Quality.status(90, t, none));
        assertEquals(QualityStatus.WARNING, Quality.status(74, t, none));
        assertEquals(QualityStatus.PAUSED, Quality.status(59, t, none));
        assertEquals(QualityStatus.OK, Quality.status(75, t, none));
        assertEquals(QualityStatus.WARNING, Quality.status(60, t, none));
    }

    @Test
    void ownerOverrideLiftsPauseOnly() {
        OwnerOverride lift = new OwnerOverride(true);
        assertEquals(QualityStatus.OVERRIDDEN_BY_OWNER, Quality.status(50, QualityThresholds.DEFAULT, lift));
        assertTrue(Quality.canReceiveOffers(QualityStatus.OVERRIDDEN_BY_OWNER));
        assertEquals(QualityStatus.WARNING, Quality.status(70, QualityThresholds.DEFAULT, lift));
    }

    @Test
    void pausedPartnerGetsNoOffers() {
        assertFalse(Quality.canReceiveOffers(QualityStatus.PAUSED));
        assertTrue(Quality.canReceiveOffers(QualityStatus.WARNING));
        assertTrue(Quality.canReceiveOffers(QualityStatus.OK));
    }

    @Test
    void warningNotificationFiresOncePerTransition() {
        assertTrue(Quality.shouldNotifyWarning(QualityStatus.OK, QualityStatus.WARNING));
        assertTrue(Quality.shouldNotifyWarning(null, QualityStatus.WARNING));
        assertFalse(Quality.shouldNotifyWarning(QualityStatus.WARNING, QualityStatus.WARNING));
        assertFalse(Quality.shouldNotifyWarning(QualityStatus.WARNING, QualityStatus.PAUSED));
        assertFalse(Quality.shouldNotifyWarning(QualityStatus.OK, QualityStatus.OK));
    }

    @Test
    void thresholdsMustBeOrdered() {
        assertDoesNotThrow(() -> new QualityThresholds(75, 60).validate());
        assertThrows(DomainError.class, () -> new QualityThresholds(50, 60).validate());
        assertThrows(DomainError.class, () -> new QualityThresholds(101, 60).validate());
    }

    @Test
    void tipsPointAtWeakestComponents() {
        List<QualityTip> t = Quality.tips(Quality.components(in(50, 10, 40, 40, 40, 0, 0, 0)));
        assertEquals(QualityTip.CHECK_IN_ON_TIME, t.get(0));
        assertTrue(t.size() <= 3);
        assertTrue(Quality.tips(Quality.components(perfect())).isEmpty());
    }

    // Java-only (scores against Rust are in GoldenTest).
    @Test
    void jsonFollowsSerde() {
        assertEquals(Serde.parse("\"overridden_by_owner\""), Serde.tree(QualityStatus.OVERRIDDEN_BY_OWNER));
        assertThrows(JacksonException.class, () -> Serde.read("{\"warning_below\":256,\"pause_below\":1}", QualityThresholds.class));
    }
}
