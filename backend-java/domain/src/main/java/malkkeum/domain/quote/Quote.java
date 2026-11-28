package malkkeum.domain.quote;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import malkkeum.domain.DomainError;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import malkkeum.domain.catalog.Catalog;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Move-in / move-out estimate. The formula's numbers are configuration (editable in admin); the shape of the calculation
 * is fixed here. rust: quote.rs
 */
public final class Quote {
    /** 10% off; the owner edits it in the console catalog. */
    public static final long DEFAULT_AC_ADDON_DISCOUNT_BPS = 1_000;
    /** shortcut: prototype value between empty and partly unpacked, owner to confirm in the console formula. */
    private static final long DEFAULT_NOT_UNPACKED_BPS = 300;
    private static final int MAX_ROOMS_COUNT = 5;
    private static final long FULL_BPS = 10_000;
    /** Per unit type; more than this is a separate aircon booking. */
    public static final int MAX_AC_ADDON_UNITS = 5;

    private Quote() {}

    public enum Layout {
        @JsonProperty("studio") STUDIO,
        @JsonProperty("one_and_half") ONE_AND_HALF,
        @JsonProperty("two_rooms") TWO_ROOMS,
        @JsonProperty("three_rooms") THREE_ROOMS,
        @JsonProperty("four_plus") FOUR_PLUS
    }

    /** Cleaning type within move-in / move-out. Each carries a surcharge. */
    public enum CleaningType {
        // move-out
        @JsonProperty("standard") STANDARD,
        @JsonProperty("same_day_move") SAME_DAY_MOVE,
        @JsonProperty("some_luggage_left") SOME_LUGGAGE_LEFT,
        // move-in
        @JsonProperty("normal_move_in") NORMAL_MOVE_IN,
        @JsonProperty("after_interior") AFTER_INTERIOR,
        @JsonProperty("lived_in_deep_clean") LIVED_IN_DEEP_CLEAN
    }

    public enum LuggageState {
        @JsonProperty("empty") EMPTY,
        /** Moving boxes in, none opened yet. */
        @JsonProperty("not_unpacked") NOT_UNPACKED,
        @JsonProperty("partly_unpacked") PARTLY_UNPACKED,
        @JsonProperty("fully_lived_in") FULLY_LIVED_IN,
        @JsonProperty("unknown") UNKNOWN
    }

    public enum BuildingType {
        @JsonProperty("apartment") APARTMENT,
        @JsonProperty("villa") VILLA,
        @JsonProperty("officetel") OFFICETEL,
        @JsonProperty("house") HOUSE,
        @JsonProperty("commercial") COMMERCIAL,
        @JsonProperty("other") OTHER
    }

    /** (Korean, English) name shown on the quote summary. */
    public record Label(String ko, String en) {}

    /** Home type the customer chose on the chooser (CR-8.2). Shown as 원룸·투룸 / 아파트 / 빌라·주택. */
    public enum HomeType {
        @JsonProperty("one_two_room") ONE_TWO_ROOM,
        @JsonProperty("apartment") APARTMENT,
        @JsonProperty("villa_house") VILLA_HOUSE;

        /** Building type a chooser quote is filed under, so it never shows as "other" (기타). */
        public BuildingType building() {
            return switch (this) {
                case ONE_TWO_ROOM -> BuildingType.OFFICETEL;
                case APARTMENT -> BuildingType.APARTMENT;
                case VILLA_HOUSE -> BuildingType.HOUSE;
            };
        }

        public Label label() {
            return switch (this) {
                case ONE_TWO_ROOM -> new Label("원룸·투룸", "Studio / two-room");
                case APARTMENT -> new Label("아파트", "Apartment");
                case VILLA_HOUSE -> new Label("빌라·주택", "Villa / house");
            };
        }
    }

    /**
     * One aircon unit type added to a move-in / move-out booking. {@code unit} is the aircon service's {@code label_key}
     * (wall, stand, two_in_one, ceiling); its price comes from the catalog. {@code count} is a u8.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record AcAddon(@Req String unit, @Req int count) {
        public AcAddon { Text.u8("count", count); }
    }

    /**
     * Customer's answers from the quote steps. Stored as JSON on the booking. {@code bathrooms}, {@code balconies} are u8.
     * {@code acAddons}: older bookings have none; absent and empty are the same, and empty is not written.
     * {@code homeType}: set by the home chooser (CR-8.2); absent on older quotes and on the full question path, not
     * written when null.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record QuoteAnswers(@Req CleaningType cleaningType, @Req LuggageState luggage, @Req BuildingType building, @Req Layout layout,
            @Req boolean duplex, @Req int bathrooms, @Req int balconies, @Req boolean elevator,
            @JsonProperty(value = "floor_3_or_higher", required = true) @JsonSetter(nulls = Nulls.FAIL) boolean floor3OrHigher,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) @JsonDeserialize(using = Serde.DefaultList.class) List<AcAddon> acAddons,
            @JsonInclude(JsonInclude.Include.NON_NULL) HomeType homeType) {
        public QuoteAnswers {
            Text.u8("bathrooms", bathrooms);
            Text.u8("balconies", balconies);
            acAddons = acAddons == null ? List.of() : List.copyOf(acAddons);
        }

        /** A chooser quote takes its building from its home type; otherwise the answers are unchanged. */
        public QuoteAnswers withHomeBuilding() { return homeType == null ? this : with().building(homeType.building()).build(); }

        public Builder with() { return new Builder(this); }
    }

    /** Copy-and-change for {@link QuoteAnswers} (Rust's struct update syntax). */
    public static final class Builder {
        private CleaningType cleaningType;
        private LuggageState luggage;
        private BuildingType building;
        private Layout layout;
        private boolean duplex;
        private int bathrooms;
        private int balconies;
        private boolean elevator;
        private boolean floor3OrHigher;
        private List<AcAddon> acAddons;
        private HomeType homeType;

        private Builder(QuoteAnswers a) {
            cleaningType = a.cleaningType();
            luggage = a.luggage();
            building = a.building();
            layout = a.layout();
            duplex = a.duplex();
            bathrooms = a.bathrooms();
            balconies = a.balconies();
            elevator = a.elevator();
            floor3OrHigher = a.floor3OrHigher();
            acAddons = a.acAddons();
            homeType = a.homeType();
        }

        public Builder cleaningType(CleaningType v) { cleaningType = v; return this; }
        public Builder luggage(LuggageState v) { luggage = v; return this; }
        public Builder building(BuildingType v) { building = v; return this; }
        public Builder layout(Layout v) { layout = v; return this; }
        public Builder duplex(boolean v) { duplex = v; return this; }
        public Builder bathrooms(int v) { bathrooms = v; return this; }
        public Builder balconies(int v) { balconies = v; return this; }
        public Builder elevator(boolean v) { elevator = v; return this; }
        public Builder floor3OrHigher(boolean v) { floor3OrHigher = v; return this; }
        public Builder acAddons(List<AcAddon> v) { acAddons = v; return this; }
        public Builder homeType(HomeType v) { homeType = v; return this; }

        public QuoteAnswers build() {
            return new QuoteAnswers(cleaningType, luggage, building, layout, duplex, bathrooms, balconies, elevator, floor3OrHigher, acAddons, homeType);
        }
    }

    @JsonNaming(SnakeCaseStrategy.class)
    public record TypeSurcharges(@Req long afterInterior, @Req long livedInDeepClean, @Req long sameDayMove, @Req long someLuggageLeft) {}

    /** {@code notUnpacked} was added after the other states; saved formulas without it get the default (300). */
    @JsonNaming(SnakeCaseStrategy.class)
    public record LuggageSurcharges(long notUnpacked, @Req long partlyUnpacked, @Req long fullyLivedIn, @Req long unknown) {
        @JsonCreator
        static LuggageSurcharges json(Long notUnpacked, @Req long partlyUnpacked, @Req long fullyLivedIn, @Req long unknown) {
            return new LuggageSurcharges(Objects.requireNonNullElse(notUnpacked, DEFAULT_NOT_UNPACKED_BPS), partlyUnpacked, fullyLivedIn, unknown);
        }
    }

    /**
     * All amounts and rates (basis points, 10_000 = 100%) used by the estimate. {@code acAddonDiscountBps}: discount on
     * aircon add-ons booked with a move clean; saved formulas without it get the default.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record QuoteFormula(@Req Won baseStudio, @Req Won baseOneAndHalf, @Req Won baseTwoRooms, @Req Won baseThreeRooms,
            @Req Won baseFourPlus, @Req Won perExtraBathroom, @Req Won perBalcony, @Req Won duplex, @Req Won noElevatorHighFloor,
            @Req TypeSurcharges typeBps, @Req LuggageSurcharges luggageBps, @Req long vatBps, @Req long depositBps, long acAddonDiscountBps) {
        @JsonCreator
        static QuoteFormula json(@Req Won baseStudio, @Req Won baseOneAndHalf, @Req Won baseTwoRooms, @Req Won baseThreeRooms,
                @Req Won baseFourPlus, @Req Won perExtraBathroom, @Req Won perBalcony, @Req Won duplex, @Req Won noElevatorHighFloor,
                @Req TypeSurcharges typeBps, @Req LuggageSurcharges luggageBps, @Req long vatBps, @Req long depositBps, Long acAddonDiscountBps) {
            return new QuoteFormula(baseStudio, baseOneAndHalf, baseTwoRooms, baseThreeRooms, baseFourPlus, perExtraBathroom, perBalcony,
                    duplex, noElevatorHighFloor, typeBps, luggageBps, vatBps, depositBps,
                    Objects.requireNonNullElse(acAddonDiscountBps, DEFAULT_AC_ADDON_DISCOUNT_BPS));
        }

        /** Prototype values; the business confirms final numbers (decision #9). */
        public static QuoteFormula defaults() {
            return new QuoteFormula(new Won(180_000), new Won(230_000), new Won(300_000), new Won(380_000), new Won(460_000),
                    new Won(30_000), new Won(15_000), new Won(60_000), new Won(40_000),
                    new TypeSurcharges(2_000, 1_000, 1_000, 500),
                    new LuggageSurcharges(DEFAULT_NOT_UNPACKED_BPS, 500, 1_500, 1_000),
                    1_000, 1_000, DEFAULT_AC_ADDON_DISCOUNT_BPS);
        }

        private Won base(Layout layout) {
            return switch (layout) {
                case STUDIO -> baseStudio;
                case ONE_AND_HALF -> baseOneAndHalf;
                case TWO_ROOMS -> baseTwoRooms;
                case THREE_ROOMS -> baseThreeRooms;
                case FOUR_PLUS -> baseFourPlus;
            };
        }

        private long typeSurcharge(CleaningType t) {
            return switch (t) {
                case STANDARD, NORMAL_MOVE_IN -> 0;
                case AFTER_INTERIOR -> typeBps.afterInterior();
                case LIVED_IN_DEEP_CLEAN -> typeBps.livedInDeepClean();
                case SAME_DAY_MOVE -> typeBps.sameDayMove();
                case SOME_LUGGAGE_LEFT -> typeBps.someLuggageLeft();
            };
        }

        private long luggageSurcharge(LuggageState l) {
            return switch (l) {
                case EMPTY -> 0;
                case NOT_UNPACKED -> luggageBps.notUnpacked();
                case PARTLY_UNPACKED -> luggageBps.partlyUnpacked();
                case FULLY_LIVED_IN -> luggageBps.fullyLivedIn();
                case UNKNOWN -> luggageBps.unknown();
            };
        }

        public Estimate estimate(QuoteAnswers a) { return estimateWithPeak(a, 0); }

        /** Answers with aircon add-ons need their catalog prices: use {@link #estimateWithAddons}. */
        public Estimate estimateWithPeak(QuoteAnswers a, long peakBps) { return estimateWithAddons(a, peakBps, List.of()); }

        /**
         * {@code peakBps} comes from {@code Peak.peakSurcharge(..).bps()} for the requested start time. {@code addonLines}
         * is {@code resolveAcAddons(aircon, a.acAddons())}, one line per add-on, so a caller that forgot to price them gets
         * an error instead of a silently lower total. shortcut: peak amount is rounded separately, so the displayed lines
         * can differ from {@code total} by up to 100 won.
         */
        public Estimate estimateWithAddons(QuoteAnswers a, long peakBps, List<AddonLine> addonLines) {
            if (addonLines.size() != a.acAddons().size()) throw DomainError.invalidUnit();
            if (peakBps < 0 || peakBps > FULL_BPS) throw DomainError.outOfRange("peak_bps");
            if (a.bathrooms() > MAX_ROOMS_COUNT) throw DomainError.outOfRange("bathrooms");
            if (a.balconies() > MAX_ROOMS_COUNT) throw DomainError.outOfRange("balconies");
            Won base = base(a.layout());
            long extraBaths = Math.max(a.bathrooms() - 1, 0);
            Won extras = new Won(perExtraBathroom.value() * extraBaths).plus(new Won(perBalcony.value() * a.balconies()));
            if (a.duplex()) extras = extras.plus(duplex);
            if (!a.elevator() && a.floor3OrHigher()) extras = extras.plus(noElevatorHighFloor);
            long surchargeBps = typeSurcharge(a.cleaningType()) + luggageSurcharge(a.luggage());
            Won subtotal = base.plus(extras);
            Won peak = subtotal.timesBps(peakBps).round100();
            Won beforeVat = subtotal.timesBps(FULL_BPS + surchargeBps + peakBps);
            Won addons = addonTotal(addonLines, acAddonDiscountBps);
            Won total = beforeVat.timesBps(FULL_BPS + vatBps).round100().plus(addons);
            return new Estimate(base, extras, surchargeBps, peakBps, peak, beforeVat, addons, addonLines.isEmpty() ? 0 : acAddonDiscountBps,
                    total, deposit(total), depositBps);
        }

        /** Spec rule 4: 10% of the final agreed price, rounded to 100 won. */
        public Won deposit(Won finalPrice) { return finalPrice.timesBps(depositBps).round100(); }
    }

    /** One priced add-on line: catalog unit price and count (u8). */
    public record AddonLine(Won price, int count) {}

    /**
     * Discounted sum of aircon add-on lines, rounded to 100 won. Catalog prices already include VAT, so this is added
     * after the move estimate's VAT.
     */
    public static Won addonTotal(List<AddonLine> lines, long discountBps) {
        if (discountBps < 0 || discountBps > FULL_BPS) throw DomainError.outOfRange("ac_addon_discount_bps");
        Won list = Won.ZERO;
        for (AddonLine l : lines) list = list.plus(new Won(l.price().value() * l.count()));
        return list.timesBps(FULL_BPS - discountBps).round100();
    }

    /**
     * Whole-home cleaning always prices as a lived-in deep clean with fully lived-in luggage, whatever the app sent.
     * Other services keep the answers as given.
     */
    public static QuoteAnswers fixedAnswersFor(String serviceCode, QuoteAnswers a) {
        if (!serviceCode.equals("whole_home")) return a;
        return a.with().cleaningType(CleaningType.LIVED_IN_DEEP_CLEAN).luggage(LuggageState.FULLY_LIVED_IN).build();
    }

    /** Prices each add-on from the aircon service's unit options. Unknown, repeated or out-of-range units are rejected. */
    public static List<AddonLine> resolveAcAddons(Catalog.Service aircon, List<AcAddon> addons) {
        List<Catalog.UnitOption> units = aircon.pricing().options().orElseThrow(DomainError::invalidUnit);
        List<String> seen = new ArrayList<>(addons.size());
        List<AddonLine> out = new ArrayList<>(addons.size());
        for (AcAddon a : addons) {
            if (a.count() == 0 || a.count() > MAX_AC_ADDON_UNITS) throw DomainError.outOfRange("ac_addons");
            if (seen.contains(a.unit())) throw DomainError.invalidUnit();
            seen.add(a.unit());
            Catalog.UnitOption unit = units.stream().filter(u -> u.labelKey().equals(a.unit())).findFirst().orElseThrow(DomainError::invalidUnit);
            out.add(new AddonLine(unit.price(), a.count()));
        }
        return List.copyOf(out);
    }

    /**
     * Itemised estimate so the app and admin can show the breakdown. {@code peakBps} and {@code peak}: peak
     * (weekend/holiday/evening) rate and its won amount on {@code base + extras}, shown as its own line. {@code addons}:
     * aircon add-ons after their discount (VAT already included), zero without add-ons. {@code deposit}: what the deposit
     * would be if the total were confirmed as-is (the app's "예약금" preview). The four serde-default fields read as zero
     * when absent.
     */
    @JsonNaming(SnakeCaseStrategy.class)
    public record Estimate(@Req Won base, @Req Won extras, @Req long surchargeBps, @Req long peakBps, @Req Won peak, @Req Won beforeVat,
            Won addons, long addonDiscountBps, @Req Won total, Won deposit, long depositBps) {
        public Estimate {
            addons = Objects.requireNonNullElse(addons, Won.ZERO);
            deposit = Objects.requireNonNullElse(deposit, Won.ZERO);
        }
    }
}
