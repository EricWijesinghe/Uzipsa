package malkkeum.api.routes;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Sql;
import malkkeum.api.points.Points;
import malkkeum.domain.coupon.Coupon;
import malkkeum.domain.growth.Growth;
import malkkeum.domain.points.Points.PointsPolicy;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Referral rewards when a referred friend's booking is paid in full. rust: routes/growth.rs::reward_on_paid_completion.
 */
// shortcut: lives beside GrowthRoutes so the growth slice's edits there do not collide; fold into GrowthRoutes on merge.
public final class GrowthRewards {
    private GrowthRewards() {}

    /** Pays both sides once; inside the completion transaction, a no-op until the friend's booking is paid. */
    public static void rewardOnPaidCompletion(JdbcClient db, UUID booking) {
        Object[] b = Sql.on(db, "SELECT user_id, paid_amount, final_price, list_price, discount FROM bookings WHERE id = $1", booking)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2), rs.getObject(3, Long.class), rs.getObject(4, Long.class),
                        rs.getLong(5)})
                .single();
        UUID friend = (UUID) b[0];
        long paid = (Long) b[1];
        Optional<Long> owed = Growth.owedAmount((Long) b[2], (Long) b[3], (Long) b[4]);
        Optional<Object[]> ref = Sql.on(db, "SELECT referrer_id, state FROM referrals WHERE referred_user_id = $1 FOR UPDATE", friend)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).optional();
        if (ref.isEmpty()) return;
        UUID referrer = (UUID) ref.get()[0];
        Growth.ReferralOffer offer = GrowthRoutes.loadSetting(db, GrowthRoutes.REFERRAL_KEY, Growth.ReferralOffer.class, Growth.ReferralOffer.defaults());
        if (!offer.enabled()) return;
        try {
            Growth.checkReward("rewarded".equals(ref.get()[1]), Growth.paidInFull(paid, owed.orElse(null)));
        } catch (RuntimeException notEligible) {
            return;
        }
        Instant now = Instant.now();
        OffsetDateTime issued = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        OffsetDateTime expires = issued.plus(Duration.ofDays(Coupon.COUPON_LIFETIME_DAYS));
        PointsPolicy points = Points.loadPolicy(db);
        if (points.enabled()) {
            for (UUID who : List.of(friend, referrer)) Points.grant(db, who, "referral", points.referralPoints(), "referral:" + friend + ":" + who);
        } else {
            for (Object[] c : List.of(new Object[] {friend, "referral_friend"}, new Object[] {referrer, "referral_reward"})) {
                Sql.on(db, "INSERT INTO coupons (user_id, name, amount, campaign, issued_at, expires_at) VALUES ($1,$2,$3,'referral',$4,$5)",
                        c[0], c[1], offer.amount(), issued, expires).update();
            }
        }
        Sql.on(db, "UPDATE referrals SET state = 'rewarded', rewarded_at = now() WHERE referred_user_id = $1", friend).update();
    }
}
