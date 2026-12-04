package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import malkkeum.api.core.SerdeJson;
import org.junit.jupiter.api.Test;

/** The juso payload as hits: the customer search keeps the Rust shape, the intake page adds the full legal-dong code. */
class AddressRoutesTest {
    private static final Object PAYLOAD = SerdeJson.parse("""
            {"results":{"common":{"errorCode":"0","totalCount":"1"},"juso":[{"roadAddr":" 서울특별시 강남구 테헤란로 152 ",
              "jibunAddr":"서울특별시 강남구 역삼동 737","zipNo":"06236","bdNm":"강남파이낸스센터","admCd":"1168010100"}]}}""");

    @Test
    void parseKeepsTheRustShapeWithoutTheFlag() {
        List<Object> hits = AddressRoutes.parse(PAYLOAD, false);
        assertEquals(1, hits.size());
        Map<?, ?> hit = (Map<?, ?>) hits.get(0);
        assertEquals("서울특별시 강남구 테헤란로 152", hit.get("road_address"));
        assertEquals("06236", hit.get("zip_code"));
        assertEquals("11680", hit.get("district_code"));
        assertFalse(hit.containsKey("legal_dong_code"));
    }

    @Test
    void parseAddsTheLegalDongCodeForTheIntakePage() {
        Map<?, ?> hit = (Map<?, ?>) AddressRoutes.parse(PAYLOAD, true).get(0);
        assertEquals("1168010100", hit.get("legal_dong_code"));
        assertEquals("11680", hit.get("district_code"));
    }

    @Test
    void anUpstreamErrorIsNull() {
        assertNull(AddressRoutes.parse(SerdeJson.parse("{\"results\":{\"common\":{\"errorCode\":\"E0001\"}}}"), true));
    }

    @Test
    void anyDistrictInTheCountrySavesWhenTheRoadIsInIt() {
        // 나주시 (46170) and 광주 남구 (29155), as juso.go.kr writes them; made-up street numbers.
        assertTrue(AddressRoutes.roadInDistrict("전라남도 나주시 빛가람로 101", "46170"));
        assertTrue(AddressRoutes.roadInDistrict("광주광역시 남구 봉선로 12", "29155"));
        assertTrue(AddressRoutes.roadInDistrict("전남 나주시 빛가람로 101", "46170"), "the short 시·도 name a customer types");
        assertTrue(AddressRoutes.roadInDistrict("경기도 수원시 영통구 광교로 1", "41117"));
        assertTrue(AddressRoutes.roadInDistrict("세종특별자치시 한누리대로 1", "36110"));
        assertTrue(AddressRoutes.roadInDistrict("전북특별자치도 전주시 완산구 효자로 1", "52111"));
        assertTrue(AddressRoutes.roadInDistrict("전라북도 전주시 완산구 효자로 1", "45111"), "a row under the old 전북 code");
    }

    @Test
    void aRoadInAnotherProvinceOrWithoutItsDistrictIsRefused() {
        assertFalse(AddressRoutes.roadInDistrict("전라남도 나주시 빛가람로 101", "29155"), "나주 is not in 광주");
        assertFalse(AddressRoutes.roadInDistrict("광주광역시 남구 봉선로 12", "46170"));
        assertFalse(AddressRoutes.roadInDistrict("빛가람로 101", "46170"), "no 시·도 at all");
        assertFalse(AddressRoutes.roadInDistrict("전라남도 빛가람로 101", "46170"), "no 시·군·구");
        assertFalse(AddressRoutes.roadInDistrict("전라남도 나주시 빛가람로 101", "99999"));
    }

    @Test
    void oldSeoulRowsKeepTheirRules() {
        assertTrue(AddressRoutes.roadInDistrict("서울특별시 강남구 테헤란로 1", "11680"));
        assertFalse(AddressRoutes.roadInDistrict("서울특별시 송파구 올림픽로 1", "11680"));
        assertFalse(AddressRoutes.roadInDistrict("서울특별시 강남구청길 1", "11680"));
        assertFalse(AddressRoutes.roadInDistrict("서울특별시 강남구 테헤란로 1", "11999"), "a made-up Seoul code");
        assertEquals("서울특별시 강남구 테헤란로 152", AddressRoutes.withDistrict(" 테헤란로 152 ", "11680"));
        assertEquals("전라남도 나주시 빛가람로 101", AddressRoutes.withDistrict(" 전라남도 나주시 빛가람로 101 ", "46170"));
    }

    @Test
    void theServiceAreaIsTheConsoleRegionsPrefixes() {
        assertTrue(AddressRoutes.inServiceArea("46170", List.of()), "no regions set: no limit");
        assertTrue(AddressRoutes.inServiceArea("46170", List.of("46")), "the whole of 전남");
        assertTrue(AddressRoutes.inServiceArea("29155", List.of("2915510100")), "one dong of 광주 남구");
        assertFalse(AddressRoutes.inServiceArea("11680", List.of("46", "29")));
    }
}
