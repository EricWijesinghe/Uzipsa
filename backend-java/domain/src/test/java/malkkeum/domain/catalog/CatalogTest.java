package malkkeum.domain.catalog;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.Text;
import malkkeum.domain.Won;
import malkkeum.domain.catalog.Catalog.CountsPrice;
import malkkeum.domain.catalog.Catalog.ListPrice;
import malkkeum.domain.catalog.Catalog.Pricing;
import malkkeum.domain.catalog.Catalog.Service;
import malkkeum.domain.catalog.Catalog.UnitOption;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;

class CatalogTest {
    static Service byCode(String code) {
        return Catalog.defaultCatalog().stream().filter(s -> s.code().equals(code)).findFirst().orElseThrow();
    }

    private static UnitOption unit(String key, long minutes, long price) { return new UnitOption(key, minutes, new Won(price)); }

    @Test
    void catalogHasElevenServices() {
        assertEquals(11, Catalog.defaultCatalog().size());
    }

    @Test
    void unitPriceLookup() {
        assertEquals(new ListPrice(new Won(52_000), 120), byCode("bathroom").listPrice(1));
        assertEquals(DomainError.invalidUnit(), err(() -> byCode("bathroom").listPrice(9)));
        assertEquals(DomainError.invalidUnit(), err(() -> byCode("bathroom").listPrice(null)));
        assertEquals(new ListPrice(new Won(45_000), 120), byCode("studio").listPrice(null));
        err(() -> byCode("move_in").listPrice(null));
    }

    @Test
    void studioRule() {
        Service studio = byCode("studio");
        assertDoesNotThrow(() -> studio.checkAddressSize(10));
        assertEquals(DomainError.studioTooLarge(10), err(() -> studio.checkAddressSize(15)));
        assertDoesNotThrow(() -> byCode("kitchen").checkAddressSize(60));
    }

    @Test
    void countsJsonDefaultsOptionalFields() {
        Pricing p = Serde.read("{\"type\":\"counts\",\"units\":[{\"label_key\":\"w\",\"minutes\":15,\"price\":9000}]}", Pricing.class);
        assertEquals(new Pricing.Counts(List.of(unit("w", 15, 9_000)), null, 0), p);
    }

    @Test
    void specExampleAirconTwoStandOneWall() {
        // 2 x 119,000 + 1 x 79,000 = 317,000, -10% = 285,300; 2 x 120 + 90 = 330 minutes.
        assertEquals(new CountsPrice(new Won(317_000), new Won(31_700), 330), byCode("aircon").countPrice(List.of(1, 2, 0, 0)));
    }

    @Test
    void specExampleWindowThreeSmallTwoLarge() {
        // 3 x 9,000 + 2 x 15,000 = 57,000 (no multi discount); 3 x 15 + 2 x 25 = 95 minutes.
        assertEquals(new CountsPrice(new Won(57_000), new Won(0), 95), byCode("window").countPrice(List.of(3, 2)));
    }

    @Test
    void specExampleDisinfectionPestAndSanitize() {
        // 80,000 + 100,000 = 180,000, -10% = 162,000.
        assertEquals(new CountsPrice(new Won(180_000), new Won(18_000), 180), byCode("disinfection").countPrice(List.of(1, 0, 1, 0)));
    }

    @Test
    void maxEachCapsEachOption() {
        err(() -> byCode("disinfection").countPrice(List.of(2, 0, 0, 0)));
        assertDoesNotThrow(() -> byCode("aircon").countPrice(List.of(20, 0, 0, 0)));
        err(() -> byCode("aircon").countPrice(List.of(21, 0, 0, 0)));
    }

    @Test
    void countsNeedOneItemAndOneCountPerOption() {
        Service w = byCode("window");
        assertEquals(DomainError.outOfRange("counts"), err(() -> w.countPrice(List.of(0, 0))));
        assertEquals(DomainError.outOfRange("counts"), err(() -> w.countPrice(List.of(1))));
    }

    @Test
    void minimumSixtyMinutes() {
        // One small window is 15 minutes of work; the booking still takes an hour.
        CountsPrice p = byCode("window").countPrice(List.of(1, 0));
        assertEquals(new Won(9_000), p.list());
        assertEquals(60, p.minutes());
    }

    @Test
    void oversizedPriceIsAnErrorNotAWrap() {
        Service huge = byCode("window").withPricing(new Pricing.Counts(List.of(unit("big", 60, Long.MAX_VALUE / 2)), null, 0));
        assertEquals(DomainError.outOfRange("price"), err(() -> huge.countPrice(List.of(3))));
    }

    @Test
    void oversizedMinutesIsAnErrorNotAWrap() {
        Service lng = byCode("window").withPricing(new Pricing.Counts(List.of(unit("long", Text.U32_MAX / 2, 1_000)), null, 0));
        assertEquals(DomainError.outOfRange("minutes"), err(() -> lng.countPrice(List.of(3))));
    }

    @Test
    void legacyUnitIndexReadsAsOneItem() {
        Service mattress = byCode("mattress");
        assertEquals(List.of(1), mattress.countsFor(0, List.of()));
        assertEquals(DomainError.invalidUnit(), err(() -> mattress.countsFor(1, List.of())));
        assertEquals(DomainError.invalidUnit(), err(() -> mattress.countsFor(null, List.of())));
        assertEquals(List.of(2), mattress.countsFor(3, List.of(2)), "counts win over unit_index");
    }

    // Java-only: the serde rules the Rust types give for free.

    @Test
    void pricingJsonFollowsSerde() {
        assertEquals(Serde.parse("{\"type\":\"fixed\",\"price\":45000,\"minutes\":120}"), Serde.tree(byCode("studio").pricing()));
        assertEquals(Serde.parse("{\"type\":\"quote\"}"), Serde.tree(new Pricing.Quote()));
        assertEquals(new Pricing.Quote(), Serde.read("{\"type\":\"quote\",\"x\":1}", Pricing.class));
        assertEquals(byCode("studio").pricing(), Serde.read("{\"minutes\":120,\"price\":45000,\"type\":\"fixed\"}", Pricing.class), "tag last");
        assertEquals(Serde.parse("{\"code\":\"studio\",\"pricing\":{\"type\":\"fixed\",\"price\":45000,\"minutes\":120},"
                + "\"needs_preparation\":true,\"max_pyeong\":10}"), Serde.tree(byCode("studio")));
        for (String bad : List.of("{\"price\":1,\"minutes\":1}", "{\"type\":\"nope\"}", "{\"type\":\"fixed\",\"price\":1}",
                "{\"type\":\"fixed\",\"price\":null,\"minutes\":1}", "{\"type\":\"fixed\",\"price\":1,\"minutes\":-1}",
                "{\"type\":\"fixed\",\"price\":1,\"minutes\":4294967296}", "{\"type\":\"fixed\",\"price\":1.5,\"minutes\":1}",
                "{\"type\":\"fixed\",\"price\":\"1\",\"minutes\":1}", "{\"type\":\"counts\",\"units\":[],\"max_each\":256}")) {
            assertThrows(JacksonException.class, () -> Serde.read(bad, Pricing.class), bad);
        }
        assertEquals(new Pricing.Counts(List.of(), null, 0), Serde.read("{\"type\":\"counts\",\"units\":[],\"max_each\":null}", Pricing.class));
    }
}
