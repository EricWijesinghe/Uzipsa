package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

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
}
