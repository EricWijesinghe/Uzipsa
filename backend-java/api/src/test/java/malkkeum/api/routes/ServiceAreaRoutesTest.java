package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import malkkeum.api.core.ApiError;
import malkkeum.api.routes.ServiceAreaRoutes.AreaInput;
import malkkeum.api.routes.ServiceAreaRoutes.AreasInput;
import malkkeum.api.routes.ServiceAreaRoutes.District;
import malkkeum.api.routes.ServiceAreaRoutes.Province;
import org.junit.jupiter.api.Test;

/** The nationwide 시·도 › 시·군·구 list, the page codes new areas get, and the save checks, without a database. */
class ServiceAreaRoutesTest {
    @Test
    void theListCoversEveryProvinceWithUniqueCodesAndPageCodes() {
        assertEquals(17, ServiceAreaRoutes.KOREA.size());
        Set<String> codes = new HashSet<>();
        Set<String> slugs = new HashSet<>();
        for (Province p : ServiceAreaRoutes.KOREA) {
            assertTrue(!p.districts().isEmpty(), p.name());
            for (District d : p.districts()) {
                assertTrue(d.code().startsWith(p.code()) && d.code().matches("[0-9]{4,5}"), d.toString());
                assertTrue(codes.add(d.code()), "twice: " + d.code());
                String slug = ServiceAreaRoutes.slug(d);
                assertTrue(slug.matches("^[a-z0-9_-]{1,40}$"), slug);
                assertTrue(slugs.add(slug), "page code twice: " + slug);
            }
        }
        Province jeonnam = ServiceAreaRoutes.KOREA.stream().filter(p -> p.name().equals("전라남도")).findFirst().orElseThrow();
        assertEquals(22, jeonnam.districts().size());
        Province gwangju = ServiceAreaRoutes.KOREA.stream().filter(p -> p.name().equals("광주광역시")).findFirst().orElseThrow();
        assertEquals(5, gwangju.districts().size());
    }

    @Test
    void newAreasGetReadablePageCodesAndNames() {
        District naju = ServiceAreaRoutes.district("46170");
        assertEquals("jeonnam-naju-si", ServiceAreaRoutes.slug(naju));
        assertEquals("나주시", naju.label());
        District nam = ServiceAreaRoutes.district("29155");
        assertEquals("gwangju-nam-gu", ServiceAreaRoutes.slug(nam));
        assertEquals("광주 남구", nam.label());
        assertEquals("Nam-gu, Gwangju", nam.labelEn());
        assertEquals("seoul-gangnam-gu", ServiceAreaRoutes.slug(ServiceAreaRoutes.district("11680")));
        assertEquals("gyeonggi-suwon-si", ServiceAreaRoutes.slug(ServiceAreaRoutes.district("4111")));
        assertNull(ServiceAreaRoutes.district("46999"));
    }

    @Test
    void anAreaCoversItsDistrictsAndOlderGangwonJeonbukCodes() {
        assertEquals(List.of("51110", "42110"), ServiceAreaRoutes.prefixes("51110"));
        assertEquals(List.of("52130", "45130"), ServiceAreaRoutes.prefixes("52130"));
        assertEquals(List.of("4111"), ServiceAreaRoutes.prefixes("4111"));
        // The address check the customer app shows its note from: 수원시 covers its 구 (41111 장안구).
        assertTrue(AddressRoutes.inServiceArea("41111", ServiceAreaRoutes.prefixes("4111")));
        assertTrue(AddressRoutes.inServiceArea("42110", ServiceAreaRoutes.prefixes("51110")));
        assertTrue(!AddressRoutes.inServiceArea("46110", ServiceAreaRoutes.prefixes("46170")));
    }

    private static AreaInput add(String district, String name) { return new AreaInput(null, district, name, null, true); }

    @Test
    void theSaveChecksNamesDistrictsAndDuplicates() {
        List<ServiceAreaRoutes.Area> ok = ServiceAreaRoutes.check(new AreasInput(List.of(add("46170", " 나주시 "),
                new AreaInput("old-code", null, "옛 지역", " Old ", false))));
        assertEquals(new ServiceAreaRoutes.Area("jeonnam-naju-si", "46170", "나주시", null, true), ok.get(0));
        assertEquals(new ServiceAreaRoutes.Area("old-code", null, "옛 지역", "Old", false), ok.get(1));
        for (List<AreaInput> bad : List.of(
                List.of(add("46170", "나주"), add("46170", "나주시")),
                List.of(add("46170", "나주"), new AreaInput("jeonnam-naju-si", null, "나주", null, true)),
                List.of(add("46999", "없는 곳")),
                List.of(add("46170", "  ")),
                List.of(add("46170", "가".repeat(41))),
                List.of(new AreaInput("x", "46170", "둘 다", null, true)),
                List.of(new AreaInput(null, null, "아무것도", null, true)))) {
            assertEquals("invalid_service_area", assertThrows(ApiError.class, () -> ServiceAreaRoutes.check(new AreasInput(bad))).code(), bad.toString());
        }
    }
}
