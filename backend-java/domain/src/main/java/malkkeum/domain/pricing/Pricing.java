package malkkeum.domain.pricing;

import java.time.Instant;
import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.coupon.Coupon;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** Server-authoritative booking price. rust: pricing.rs */
public final class Pricing {
    private static final long FULL_BPS = 10_000;

    private Pricing() {}

    /**
     * {@code listPrice}: catalogue sum plus any peak surcharge, before discounts. {@code multiDiscount}: multi-item
     * discount for counts services (zero otherwise). {@code discount}: coupon or welcome discount, taken after the
     * multi-item discount. {@code total = listPrice - multiDiscount - discount}. {@code minutes} is a u32.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record PriceBreakdown(@Req Won listPrice, @Req Won multiDiscount, @Req Won discount, @Req Won total, @Req long minutes) {
        public PriceBreakdown { Text.u32("minutes", minutes); }

        /** Every discount taken off the list price, as stored in {@code bookings.discount}. */
        public Won totalDiscount() { return new Won(multiDiscount.value() + discount.value()); }
    }

    /**
     * Price for a fixed / unit booking (paid in full). {@code peakBps} is the slot's surcharge rate (0 when peak does not
     * apply). The surcharge is folded into {@code listPrice} so that {@code listPrice - multiDiscount - discount == total}
     * holds for every stored booking. {@code unitIndex} and {@code coupon} may be null.
     */
    public static PriceBreakdown priceBooking(Catalog.Service service, Integer unitIndex, Coupon coupon, long peakBps, Instant now) {
        return priceBookingWith(service, unitIndex, List.of(), coupon, peakBps, now);
    }

    /** Like {@link #priceBooking}, with one count (u8) per option for counts services ({@code counts} wins over {@code unitIndex}). */
    public static PriceBreakdown priceBookingWith(Catalog.Service service, Integer unitIndex, List<Integer> counts, Coupon coupon,
            long peakBps, Instant now) {
        if (peakBps < 0 || peakBps > FULL_BPS) throw DomainError.outOfRange("peak_bps");
        Won base;
        Won multiDiscount;
        long minutes;
        if (service.pricing() instanceof Catalog.Pricing.Counts) {
            Catalog.CountsPrice c = service.countPrice(service.countsFor(unitIndex, counts));
            base = c.list();
            multiDiscount = c.multiDiscount();
            minutes = c.minutes();
        } else if (counts.isEmpty()) {
            Catalog.ListPrice l = service.listPrice(unitIndex);
            base = l.price();
            multiDiscount = Won.ZERO;
            minutes = l.minutes();
        } else {
            throw DomainError.invalidUnit();
        }
        Won listPrice = base.plus(base.timesBps(peakBps).round100());
        Won afterMulti = listPrice.saturatingSub(multiDiscount);
        Won discount = coupon == null ? Won.ZERO : coupon.discountFor(afterMulti, service.code(), now);
        return new PriceBreakdown(listPrice, multiDiscount, discount, afterMulti.saturatingSub(discount), minutes);
    }
}
