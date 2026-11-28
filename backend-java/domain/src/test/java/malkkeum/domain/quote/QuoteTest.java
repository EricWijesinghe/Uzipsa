package malkkeum.domain.quote;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.catalog.Catalog.Service;
import malkkeum.domain.quote.Quote.AcAddon;
import malkkeum.domain.quote.Quote.AddonLine;
import malkkeum.domain.quote.Quote.BuildingType;
import malkkeum.domain.quote.Quote.CleaningType;
import malkkeum.domain.quote.Quote.Estimate;
import malkkeum.domain.quote.Quote.HomeType;
import malkkeum.domain.quote.Quote.Label;
import malkkeum.domain.quote.Quote.Layout;
import malkkeum.domain.quote.Quote.LuggageState;
import malkkeum.domain.quote.Quote.QuoteAnswers;
import malkkeum.domain.quote.Quote.QuoteFormula;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

class QuoteTest {
    private static final QuoteFormula F = QuoteFormula.defaults();

    private static QuoteAnswers answers() {
        return new QuoteAnswers(CleaningType.AFTER_INTERIOR, LuggageState.EMPTY, BuildingType.APARTMENT, Layout.THREE_ROOMS, false, 2, 2, true, true,
                List.of(), null);
    }

    private static Service service(String code) {
        return Catalog.defaultCatalog().stream().filter(s -> s.code().equals(code)).findFirst().orElseThrow();
    }

    private static Service aircon() { return service("aircon"); }

    private static AcAddon addon(String unit, int count) { return new AcAddon(unit, count); }

    private static AddonLine line(long price, int count) { return new AddonLine(new Won(price), count); }

    @Test
    void commercialBuildingParses() {
        assertEquals(BuildingType.COMMERCIAL, Serde.read("\"commercial\"", BuildingType.class));
    }

    @Test
    void addOnsMayBeAbsentButNeverNull() {
        ObjectNode v = (ObjectNode) Serde.tree(answers());
        v.putNull("ac_addons");
        assertThrows(tools.jackson.core.JacksonException.class, () -> Serde.read(v, QuoteAnswers.class), "serde: a default Vec refuses null");
        v.putNull("home_type");
        v.remove("ac_addons");
        assertNull(Serde.read(v, QuoteAnswers.class).homeType(), "an Option takes null");
        v.putArray("ac_addons").addObject().put("unit", "wall").put("count", 2);
        assertEquals(List.of(addon("wall", 2)), Serde.read(v, QuoteAnswers.class).acAddons());
    }

    @Test
    void oldAnswersAndFormulaJsonStillDeserialise() {
        ObjectNode v = (ObjectNode) Serde.tree(answers());
        assertFalse(v.has("ac_addons"), "empty add-ons are not written");
        v.remove("ac_addons");
        assertTrue(Serde.read(v, QuoteAnswers.class).acAddons().isEmpty());
        ObjectNode f = (ObjectNode) Serde.tree(F);
        f.remove("ac_addon_discount_bps");
        assertEquals(1_000, Serde.read(f, QuoteFormula.class).acAddonDiscountBps());
        Estimate e = Serde.read("{\"base\":1,\"extras\":0,\"surcharge_bps\":0,\"peak_bps\":0,\"peak\":0,\"before_vat\":1,\"total\":1}", Estimate.class);
        assertEquals(new Won(0), e.addons());
    }

    @Test
    void notUnpackedLuggageParsesAndHasItsOwnSurcharge() {
        LuggageState l = Serde.read("\"not_unpacked\"", LuggageState.class);
        QuoteAnswers a = answers().with().luggage(l).build();
        // 440,000 x (1 + 20% + 3%) = 541,200; x1.1 = 595,320 -> 595,300
        Estimate e = F.estimate(a);
        assertEquals(2_300, e.surchargeBps());
        assertEquals(new Won(595_300), e.total());
        ObjectNode f = (ObjectNode) Serde.tree(F);
        ((ObjectNode) f.get("luggage_bps")).remove("not_unpacked");
        assertEquals(300, Serde.read(f, QuoteFormula.class).luggageBps().notUnpacked());
    }

    @Test
    void estimatePreviewsTheDepositOfItsTotal() {
        // Brief example: 346,500 estimate -> 34,700 deposit (10%, rounded to 100).
        Estimate e = F.estimate(answers());
        assertEquals(F.deposit(e.total()), e.deposit());
        assertEquals(1_000, e.depositBps());
        assertEquals(new Won(34_700), F.deposit(new Won(346_500)));
    }

    @Test
    void noAddonsLeavesTotalUnchanged() {
        Estimate e = F.estimateWithAddons(answers(), 0, List.of());
        assertEquals(new Won(0), e.addons());
        assertEquals(0, e.addonDiscountBps());
        assertEquals(new Won(580_800), e.total());
    }

    @Test
    void homeTypeRoundTripsAndIsOptionalForOldAnswers() {
        QuoteAnswers a = answers().with().homeType(HomeType.VILLA_HOUSE).build();
        JsonNode json = Serde.tree(a);
        assertEquals("villa_house", json.get("home_type").asString());
        assertEquals(HomeType.VILLA_HOUSE, Serde.read(json, QuoteAnswers.class).homeType());
        QuoteAnswers old = Serde.read("{\"cleaning_type\":\"standard\",\"luggage\":\"empty\",\"building\":\"apartment\",\"layout\":\"three_rooms\","
                + "\"duplex\":false,\"bathrooms\":1,\"balconies\":0,\"elevator\":true,\"floor_3_or_higher\":false}", QuoteAnswers.class);
        assertNull(old.homeType());
    }

    @Test
    void addonsGetTheDiscountAfterVat() {
        QuoteAnswers a = answers().with().acAddons(List.of(addon("wall", 2), addon("two_in_one", 1))).build();
        List<AddonLine> lines = Quote.resolveAcAddons(aircon(), a.acAddons());
        assertEquals(List.of(line(79_000, 2), line(179_000, 1)), lines);
        // (158,000 + 179,000) x 0.9 = 303,300; added to the 580,800 move total.
        Estimate e = F.estimateWithAddons(a, 0, lines);
        assertEquals(new Won(303_300), e.addons());
        assertEquals(1_000, e.addonDiscountBps());
        assertEquals(new Won(884_100), e.total());
    }

    @Test
    void unpricedAddonsAreAnErrorNotAFreeUnit() {
        QuoteAnswers a = answers().with().acAddons(List.of(addon("wall", 1))).build();
        assertEquals(DomainError.invalidUnit(), err(() -> F.estimate(a)));
    }

    @Test
    void badAddonsAreRejected() {
        Service s = aircon();
        assertEquals(DomainError.invalidUnit(), err(() -> Quote.resolveAcAddons(s, List.of(addon("window", 1)))));
        assertEquals(DomainError.invalidUnit(), err(() -> Quote.resolveAcAddons(s, List.of(addon("wall", 1), addon("wall", 1)))));
        assertEquals(DomainError.outOfRange("ac_addons"), err(() -> Quote.resolveAcAddons(s, List.of(addon("wall", 0)))));
        assertEquals(DomainError.outOfRange("ac_addons"), err(() -> Quote.resolveAcAddons(s, List.of(addon("wall", 6)))));
        assertEquals(DomainError.invalidUnit(), err(() -> Quote.resolveAcAddons(service("studio"), List.of(addon("wall", 1)))));
    }

    @Test
    void countsServicesResolveAsAddonsToo() {
        // The catalogue's aircon service is counts pricing; its add-ons still resolve to the unit price.
        assertEquals(List.of(line(119_000, 2)), Quote.resolveAcAddons(aircon(), List.of(addon("stand", 2))));
    }

    @Test
    void wholeHomeAlwaysPricesAsLivedInDeepClean() {
        QuoteAnswers sent = answers().with().cleaningType(CleaningType.STANDARD).luggage(LuggageState.EMPTY).build();
        QuoteAnswers fixed = Quote.fixedAnswersFor("whole_home", sent);
        assertEquals(CleaningType.LIVED_IN_DEEP_CLEAN, fixed.cleaningType());
        assertEquals(LuggageState.FULLY_LIVED_IN, fixed.luggage());
        assertEquals(sent, Quote.fixedAnswersFor("move_in", sent));
    }

    private static QuoteAnswers wholeHomeTwoRooms() {
        return Quote.fixedAnswersFor("whole_home",
                answers().with().building(BuildingType.APARTMENT).layout(Layout.TWO_ROOMS).bathrooms(1).balconies(0).build());
    }

    @Test
    void wholeHomeTwoRoomApartmentEstimateIs445500OnAWeekendSlot() {
        // Assumption to confirm with the owner: the spec's 445,500 is a weekend slot (10% peak).
        // Without the peak the same answers give 412,500 (300,000 x 1.25 x 1.1), see the test below.
        // 300,000 base x (1 + 10% deep clean + 15% lived-in luggage + 10% weekend peak) = 405,000; +10% VAT.
        assertEquals(new Won(445_500), F.estimateWithPeak(wholeHomeTwoRooms(), 1_000).total());
    }

    @Test
    void wholeHomeTwoRoomApartmentEstimateWithoutPeakIs412500() {
        assertEquals(new Won(412_500), F.estimateWithPeak(wholeHomeTwoRooms(), 0).total());
    }

    @Test
    void addonDiscountStaysWithinListPriceForEveryBps() {
        List<AddonLine> lines = List.of(line(79_000, 5), line(139_000, 3));
        long list = 79_000 * 5 + 139_000 * 3;
        for (long bps = 0; bps <= 10_000; bps += 37) {
            long t = Quote.addonTotal(lines, bps).value();
            assertTrue(t >= 0 && t <= list, "bps " + bps + " gave " + t);
        }
        long t = Quote.addonTotal(lines, 10_000).value();
        assertTrue(t >= 0 && t <= list);
        assertEquals(new Won(list), Quote.addonTotal(lines, 0));
        assertEquals(new Won(0), Quote.addonTotal(lines, 10_000));
        err(() -> Quote.addonTotal(lines, 10_001));
        err(() -> Quote.addonTotal(lines, -1));
    }

    @Test
    void peakSurchargeIsItsOwnLineBeforeVat() {
        // subtotal 440,000; AfterInterior +20% and peak +20% stack: x1.4 = 616,000; VAT x1.1 = 677,600.
        // Peak line = 440,000 x 20% = 88,000.
        Estimate e = F.estimateWithPeak(answers(), 2_000);
        assertEquals(2_000, e.peakBps());
        assertEquals(new Won(88_000), e.peak());
        assertEquals(new Won(616_000), e.beforeVat());
        assertEquals(new Won(677_600), e.total());
    }

    @Test
    void zeroPeakMatchesPlainEstimate() {
        assertEquals(F.estimate(answers()), F.estimateWithPeak(answers(), 0));
    }

    @Test
    void peakBpsOutOfRangeIsRejected() {
        err(() -> F.estimateWithPeak(answers(), 10_001));
        err(() -> F.estimateWithPeak(answers(), -1));
    }

    @Test
    void matchesWorkedExample() {
        // 380,000 + 30,000 + 30,000 = 440,000; x1.2 = 528,000; x1.1 = 580,800
        Estimate e = F.estimate(answers());
        assertEquals(new Won(380_000), e.base());
        assertEquals(new Won(60_000), e.extras());
        assertEquals(new Won(528_000), e.beforeVat());
        assertEquals(new Won(580_800), e.total());
    }

    @Test
    void stairsDuplexAndLuggageAddUp() {
        QuoteAnswers a = answers().with().cleaningType(CleaningType.STANDARD).luggage(LuggageState.FULLY_LIVED_IN).layout(Layout.STUDIO)
                .duplex(true).bathrooms(1).balconies(0).elevator(false).build();
        // (180,000 + 60,000 + 40,000) x 1.15 = 322,000; x1.1 = 354,200
        assertEquals(new Won(354_200), F.estimate(a).total());
    }

    @Test
    void zeroBathroomsHasNoNegativeExtra() {
        QuoteAnswers a = answers().with().bathrooms(0).balconies(0).cleaningType(CleaningType.NORMAL_MOVE_IN).build();
        assertEquals(new Won(0), F.estimate(a).extras());
    }

    @Test
    void rejectsOutOfRangeCounts() {
        assertEquals(DomainError.outOfRange("bathrooms"), err(() -> F.estimate(answers().with().bathrooms(6).build())));
    }

    @Test
    void depositIsTenPercent() {
        assertEquals(new Won(56_000), F.deposit(new Won(560_000)));
        assertEquals(new Won(58_100), F.deposit(new Won(580_800)));
    }

    @Test
    void eachHomeTypeHasABuildingAndALabelNeverOther() {
        assertEquals(BuildingType.OFFICETEL, HomeType.ONE_TWO_ROOM.building());
        assertEquals(BuildingType.APARTMENT, HomeType.APARTMENT.building());
        assertEquals(BuildingType.HOUSE, HomeType.VILLA_HOUSE.building());
        assertEquals(new Label("원룸·투룸", "Studio / two-room"), HomeType.ONE_TWO_ROOM.label());
        assertEquals(new Label("아파트", "Apartment"), HomeType.APARTMENT.label());
        assertEquals(new Label("빌라·주택", "Villa / house"), HomeType.VILLA_HOUSE.label());
    }

    @Test
    void homeTypeSetsTheBuildingAndNoneKeepsIt() {
        QuoteAnswers a = answers().with().building(BuildingType.OTHER).build();
        assertEquals(BuildingType.OTHER, a.withHomeBuilding().building());
        assertEquals(BuildingType.HOUSE, a.with().homeType(HomeType.VILLA_HOUSE).build().withHomeBuilding().building());
    }

    // Java-only.
    @Test
    void answersJsonKeepsTheRustFieldNames() {
        JsonNode v = Serde.tree(answers());
        assertTrue(v.has("floor_3_or_higher"));
        assertFalse(v.has("home_type"), "None is not written");
        assertEquals(answers(), Serde.read(v, QuoteAnswers.class));
        assertEquals(F, Serde.read(Serde.tree(F), QuoteFormula.class));
        ObjectNode missing = (ObjectNode) Serde.tree(F);
        missing.remove("vat_bps");
        org.junit.jupiter.api.Assertions.assertThrows(tools.jackson.core.JacksonException.class, () -> Serde.read(missing, QuoteFormula.class));
    }
}
