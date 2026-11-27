package malkkeum.api.routes;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Sql;
import malkkeum.domain.coupon.Coupon;
import malkkeum.domain.growth.Growth;
import malkkeum.domain.points.Points;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Referral rewards and points once a visit is completed and paid. rust: routes/growth.rs::{reward_in_own_tx, reward_on_paid_completion}. */
// shortcut: the growth slice owns the referral routes; this is the completion side only.
public final class Rewards {
    private Rewards() {}

    public static void rewardInOwnTx(JdbcClient db, TransactionTemplate tx, UUID booking) {
        tx.executeWithoutResult(s -> {
            rewardOnPaidCompletion(db, booking);
            PointsLedger.onCompleted(db, booking);
        });
    }

    /** Pays both sides once a referred friend's booking is paid in full; never twice (row lock + state). */
    public static void rewardOnPaidCompletion(JdbcClient tx, UUID booking) {
        record B(UUID friend, long paid, Long finalPrice, Long listPrice, long discount) {}
        B b = Sql.on(tx, "SELECT user_id, paid_amount, final_price, list_price, discount FROM bookings WHERE id = $1", booking)
                .query((rs, n) -> new B(rs.getObject(1, UUID.class), rs.getLong(2), BookingRow.int8(rs, 3), BookingRow.int8(rs, 4), rs.getLong(5))).single();
        Optional<Long> owed = Growth.owedAmount(b.finalPrice(), b.listPrice(), b.discount());
        record Ref(UUID referrer, String state) {}
        Optional<Ref> ref = Sql.on(tx, "SELECT referrer_id, state FROM referrals WHERE referred_user_id = $1 FOR UPDATE", b.friend())
                .query((rs, n) -> new Ref(rs.getObject(1, UUID.class), rs.getString(2))).optional();
        if (ref.isEmpty()) return;
        Growth.ReferralOffer offer = GrowthRoutes.loadSetting(tx, GrowthRoutes.REFERRAL_KEY, Growth.ReferralOffer.class, Growth.ReferralOffer.defaults());
        if (!offer.enabled()) return;
        try {
            Growth.checkReward(ref.get().state().equals("rewarded"), Growth.paidInFull(b.paid(), owed.orElse(null)));
        } catch (RuntimeException notYet) {
            return; // Not eligible yet: nothing is owed, so nothing is paid.
        }
        Instant now = Instant.now();
        Instant expires = now.plus(Duration.ofDays(Coupon.COUPON_LIFETIME_DAYS));
        Points.PointsPolicy points = PointsLedger.loadPolicy(tx);
        if (points.enabled()) {
            for (UUID who : new UUID[] {b.friend(), ref.get().referrer()}) {
                PointsLedger.grant(tx, who, "referral", points.referralPoints(), "referral:" + b.friend() + ":" + who);
            }
        } else {
            Object[][] coupons = {{b.friend(), "referral_friend"}, {ref.get().referrer(), "referral_reward"}};
            for (Object[] c : coupons) {
                Sql.on(tx, "INSERT INTO coupons (user_id, name, amount, campaign, issued_at, expires_at) VALUES ($1,$2,$3,'referral',$4,$5)",
                        c[0], c[1], offer.amount(), BookingCore.utc(now), BookingCore.utc(expires)).update();
            }
        }
        Sql.on(tx, "UPDATE referrals SET state = 'rewarded', rewarded_at = now() WHERE referred_user_id = $1", b.friend()).update();
    }
}
