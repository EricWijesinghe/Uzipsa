package malkkeum.domain.coupon;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.coupon.Coupon.WelcomeCoupon;
import malkkeum.domain.coupon.Coupon.WelcomePack;
import org.junit.jupiter.api.Test;

class CouponTest {
    private static final Instant NOW = Instant.parse("2026-11-10T03:00:00Z");

    private static WelcomePack pack(long... amounts) {
        return new WelcomePack(Arrays.stream(amounts).mapToObj(a -> new WelcomeCoupon(new Won(a), null)).toList());
    }

    private static List<Long> won(WelcomePack p) { return p.issue(NOW).stream().map(c -> c.amount().value()).toList(); }

    @Test
    void capsDiscountAtPrice() {
        Coupon c = Coupon.issue(new Won(10_000), null, NOW);
        assertEquals(new Won(7_000), c.discountFor(new Won(7_000), "kitchen", NOW));
    }

    @Test
    void rejectsWrongServiceUsedAndExpired() {
        Coupon studio = Coupon.issue(new Won(10_000), "studio", NOW);
        Coupon any = Coupon.issue(new Won(5_000), null, NOW);
        assertEquals(DomainError.couponWrongService(), err(() -> studio.check("bathroom", NOW)));
        assertDoesNotThrow(() -> any.check("bathroom", NOW));
        Coupon used = any.withUsed(true);
        assertEquals(DomainError.couponUsed(), err(() -> used.check("bathroom", NOW)));
        assertEquals(DomainError.couponExpired(), err(() -> any.check("bathroom", NOW.plus(Duration.ofDays(14)))));
        assertDoesNotThrow(() -> any.check("bathroom", NOW.plus(Duration.ofDays(13))));
    }

    @Test
    void defaultWelcomePackIsOne15000CouponForAnyService() {
        List<Coupon> issued = WelcomePack.defaults().issue(NOW);
        assertEquals(1, issued.size());
        assertEquals(new Won(15_000), issued.get(0).amount());
        assertNull(issued.get(0).serviceCode());
        assertEquals(NOW.plus(Duration.ofDays(Coupon.COUPON_LIFETIME_DAYS)), issued.get(0).expiresAt());
        assertEquals(Serde.parse("[{\"amount\":15000,\"service_code\":null}]"), Serde.tree(WelcomePack.defaults()));
    }

    @Test
    void welcomePackBounds() {
        assertDoesNotThrow(() -> pack().validate(), "empty = switched off");
        assertDoesNotThrow(() -> pack(15_000, 35_000).validate(), "exactly the 50,000 total");
        assertDoesNotThrow(() -> pack(10_000, 10_000, 10_000).validate(), "exactly three coupons");
        for (long bad : new long[] {0, -100, 15_050, 50_100, 100_000}) {
            assertEquals(DomainError.outOfRange("welcome_amount"), err(() -> pack(bad).validate()), Long.toString(bad));
        }
        assertEquals(DomainError.outOfRange("welcome_pack"), err(() -> pack(1_000, 1_000, 1_000, 1_000).validate()));
        assertEquals(DomainError.outOfRange("welcome_total"), err(() -> pack(30_000, 20_100).validate()));
        WelcomePack parsed = Serde.read("[{\"amount\":7000}]", WelcomePack.class);
        assertNull(parsed.coupons().get(0).serviceCode());
    }

    @Test
    void issueCapsAStoredPackAtThreeCouponsAnd50000() {
        // The old limit allowed 5 x 100,000; a pack stored back then issues nothing above the caps.
        assertEquals(List.of(), won(pack(100_000, 100_000, 100_000, 100_000, 100_000)));
        assertEquals(List.of(10_000L, 10_000L, 10_000L), won(pack(10_000, 10_000, 10_000, 10_000, 10_000)));
        assertEquals(List.of(20_000L, 20_000L), won(pack(20_000, 20_000, 20_000)));
        assertEquals(List.of(15_000L), won(WelcomePack.defaults()));
    }

    // Java-only.
    @Test
    void couponJsonUsesRfc3339Instants() {
        Coupon c = Coupon.issue(new Won(5_000), "studio", NOW);
        assertEquals(Serde.parse("{\"amount\":5000,\"service_code\":\"studio\",\"issued_at\":\"2026-11-10T03:00:00Z\","
                + "\"expires_at\":\"2026-11-24T03:00:00Z\",\"used\":false}"), Serde.tree(c));
        assertEquals(c, Serde.read(Serde.MAPPER.writeValueAsString(c), Coupon.class));
    }
}
