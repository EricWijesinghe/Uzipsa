package malkkeum.domain.catalog;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** Bookable services and how each is priced. rust: catalog.rs */
public final class Catalog {
    /** A counts booking must take at least this long: the visit fee covers the trip. */
    public static final long MIN_COUNT_MINUTES = 60;
    /** Per-option ceiling for counts services that set no {@code max_each}. */
    public static final int MAX_COUNT = 20;
    /** Admin ceilings for one option: a unit price (VAT incl.) and its duration. */
    public static final long MAX_UNIT_PRICE = 10_000_000;
    public static final long MAX_UNIT_MINUTES = 1_440;
    private static final long FULL_BPS = 10_000;

    private Catalog() {}

    /** How a service is booked and priced. JSON is internally tagged by {@code type}. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = Pricing.Fixed.class, name = "fixed"),
        @JsonSubTypes.Type(value = Pricing.Unit.class, name = "unit"),
        @JsonSubTypes.Type(value = Pricing.Counts.class, name = "counts"),
        @JsonSubTypes.Type(value = Pricing.Quote.class, name = "quote"),
    })
    public sealed interface Pricing {
        /** One price, paid in full at booking. {@code minutes} is a u32. */
        @JsonNaming(SnakeCaseStrategy.class)
        record Fixed(@Req Won price, @Req long minutes) implements Pricing {
            public Fixed { Text.u32("minutes", minutes); }
        }

        /** Customer picks one option (count / size), paid in full at booking. */
        @JsonNaming(SnakeCaseStrategy.class)
        record Unit(@Req List<UnitOption> units) implements Pricing {
            public Unit { units = List.copyOf(units); }
        }

        /**
         * Several units of each option in one booking, paid in full. {@code maxEach} (u8, null = none) caps one option
         * (default {@link #MAX_COUNT}); two or more items take {@code multiDiscountBps} off. Both default when absent.
         */
        @JsonNaming(SnakeCaseStrategy.class)
        record Counts(@Req List<UnitOption> units, Integer maxEach, long multiDiscountBps) implements Pricing {
            public Counts {
                units = List.copyOf(units);
                if (maxEach != null) Text.u8("max_each", maxEach);
            }
        }

        /** Estimate first, final price agreed in chat, 10% deposit confirms. */
        record Quote() implements Pricing {}

        /** The priced options of a unit or counts service, in catalogue order. */
        default Optional<List<UnitOption>> options() {
            return switch (this) {
                case Unit u -> Optional.of(u.units());
                case Counts c -> Optional.of(c.units());
                case Fixed f -> Optional.empty();
                case Quote q -> Optional.empty();
            };
        }
    }

    /** {@code minutes} is a u32. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record UnitOption(@Req String labelKey, @Req long minutes, @Req Won price) {
        public UnitOption { Text.u32("minutes", minutes); }
    }

    /** Price and duration of one choice. */
    public record ListPrice(Won price, long minutes) {}

    /** Priced counts before coupons: the catalogue list sum, the multi-item discount taken off it, and the minutes. */
    public record CountsPrice(Won list, Won multiDiscount, long minutes) {}

    /**
     * A bookable service. Rows live in the database and are editable in admin; {@link #defaultCatalog} seeds a fresh
     * install. {@code needsPreparation}: customer must have cleaning tools ready. {@code maxPyeong} (u16, null = none):
     * studio rule, maximum address size.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record Service(@Req String code, @Req Pricing pricing, @Req boolean needsPreparation, Integer maxPyeong) {
        public Service {
            if (maxPyeong != null) Text.u16("max_pyeong", maxPyeong);
        }

        @JsonIgnore // a rule, not a serde field
        public boolean isQuote() { return pricing instanceof Pricing.Quote; }

        public Service withPricing(Pricing p) { return new Service(code, p, needsPreparation, maxPyeong); }

        /** Price and duration for an optional unit choice (null = none). Quote services have no list price. */
        public ListPrice listPrice(Integer unitIndex) {
            if (unitIndex == null) {
                if (pricing instanceof Pricing.Fixed f) return new ListPrice(f.price(), f.minutes());
                throw DomainError.invalidUnit();
            }
            List<UnitOption> units = pricing.options().orElse(List.of());
            if (unitIndex < 0 || unitIndex >= units.size()) throw DomainError.invalidUnit();
            UnitOption u = units.get(unitIndex);
            return new ListPrice(u.price(), u.minutes());
        }

        /**
         * Counts service: list total, multi-item discount and minutes for one count (u8) per option, in catalogue order.
         * Two or more items take the multi-item discount, rounded like the other discounts.
         */
        public CountsPrice countPrice(List<Integer> counts) {
            if (!(pricing instanceof Pricing.Counts c)) throw DomainError.invalidUnit();
            int cap = c.maxEach() == null ? MAX_COUNT : c.maxEach();
            if (counts.size() != c.units().size() || counts.stream().anyMatch(n -> n < 0 || n > cap)) {
                throw DomainError.outOfRange("counts");
            }
            long items = counts.stream().mapToLong(Integer::longValue).sum();
            if (items == 0) throw DomainError.outOfRange("counts");
            long list = 0;
            long rawMinutes = 0;
            try {
                for (int i = 0; i < counts.size(); i++) {
                    list = Math.addExact(list, Math.multiplyExact(c.units().get(i).price().value(), counts.get(i)));
                }
            } catch (ArithmeticException e) {
                throw DomainError.outOfRange("price");
            }
            for (int i = 0; i < counts.size(); i++) {
                long m = c.units().get(i).minutes() * counts.get(i); // u32 x u8 cannot overflow a long
                if (m > Text.U32_MAX) throw DomainError.outOfRange("minutes"); // u32 checked_mul
                rawMinutes += m;
            }
            if (rawMinutes > Text.U32_MAX) throw DomainError.outOfRange("minutes");
            long minutes = Math.max(rawMinutes, MIN_COUNT_MINUTES);
            Won multi = items >= 2 ? multiItemDiscount(new Won(list), c.multiDiscountBps()) : Won.ZERO;
            return new CountsPrice(new Won(list), multi, minutes);
        }

        /** Counts for a booking: its own {@code counts}, or a legacy {@code unitIndex} read as one item of that option. */
        public List<Integer> countsFor(Integer unitIndex, List<Integer> counts) {
            if (!counts.isEmpty()) return List.copyOf(counts);
            int n = pricing.options().map(List::size).orElse(0);
            if (unitIndex == null || unitIndex < 0 || unitIndex >= n) throw DomainError.invalidUnit();
            List<Integer> oneEach = new ArrayList<>(java.util.Collections.nCopies(n, 0));
            oneEach.set(unitIndex, 1);
            return List.copyOf(oneEach);
        }

        /** Spec rule 1: studio cleaning only for small homes. */
        public void checkAddressSize(int sizePyeong) {
            if (maxPyeong != null && sizePyeong > maxPyeong) throw DomainError.studioTooLarge(maxPyeong);
        }
    }

    /** The multi-item discount on {@code list}: {@code bps} of it, rounded to 100 won. Returns the amount taken off. */
    private static Won multiItemDiscount(Won list, long bps) {
        if (bps < 0 || bps > FULL_BPS) throw DomainError.outOfRange("multi_discount_bps");
        return list.timesBps(bps).round100();
    }

    private static UnitOption unit(String labelKey, long minutes, long price) { return new UnitOption(labelKey, minutes, new Won(price)); }

    private static Pricing.Fixed fixed(long price, long minutes) { return new Pricing.Fixed(new Won(price), minutes); }

    private static Pricing.Counts counts(Integer maxEach, long bps, UnitOption... units) { return new Pricing.Counts(List.of(units), maxEach, bps); }

    /** The launch services with the spec's placeholder prices (VAT included). Owners edit them in the console. */
    public static List<Service> defaultCatalog() {
        Pricing quote = new Pricing.Quote();
        return List.of(
                new Service("studio", fixed(45_000, 120), true, 10),
                new Service("kitchen", fixed(45_000, 120), true, null),
                new Service("bathroom", new Pricing.Unit(List.of(
                        unit("count_1", 120, 39_000), unit("count_2", 120, 52_000),
                        unit("count_3", 180, 69_000), unit("count_4", 240, 84_000))), true, null),
                new Service("mattress", counts(null, 1_500, unit("mattress", 60, 59_000)), false, null),
                new Service("aircon", counts(null, 1_000,
                        unit("wall", 90, 79_000), unit("stand", 120, 119_000),
                        unit("two_in_one", 180, 179_000), unit("ceiling", 120, 139_000)), false, null),
                new Service("sofa", counts(null, 1_000,
                        unit("seat_1_2", 60, 59_000), unit("seat_3", 90, 79_000),
                        unit("seat_4_plus", 120, 99_000), unit("l_shape", 150, 119_000)), false, null),
                new Service("move_out", quote, false, null),
                new Service("move_in", quote, false, null),
                new Service("whole_home", quote, true, null),
                new Service("window", counts(null, 0, unit("window_small", 15, 9_000), unit("window_large", 25, 15_000)), false, null),
                new Service("disinfection", counts(1, 1_000,
                        unit("pest", 90, 80_000), unit("mite_bedbug", 120, 90_000),
                        unit("sanitize", 90, 100_000), unit("sick_house", 240, 300_000)), false, null));
    }
}
