package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import malkkeum.api.core.SerdeJson;
import org.junit.jupiter.api.Test;

/** Ports of the routes/config.rs unit tests (public part). */
class ConfigRoutesTest {
    private static Map<String, Object> doc(String flags, boolean maintenance) {
        return ConfigRoutes.publicDocument(SerdeJson.parse("{\"flags\":" + flags + "}"), SerdeJson.parse("{}"), Map.of("on", maintenance));
    }

    @Test
    void publicDocumentMergesVersionFloorsAndFillsDefaults() {
        Object business = SerdeJson.parse("{\"app_versions\":{\"customer\":{\"min_app_version\":\"1.0.0\"}},\"name\":\"x\"}");
        // A stored switch for the removed AI chat is not published (rust: config.rs test of the same name).
        Map<String, Object> d = ConfigRoutes.publicDocument(SerdeJson.parse("{\"flags\":{\"chat\":false,\"ai\":true}}"), business,
                Map.of("on", true, "message", "곧 돌아와요"));
        assertEquals("{\"app_versions\":{\"customer\":{\"min_app_version\":\"1.0.0\"}},\"brand_version\":\"" + ConfigRoutes.brandVersion(business)
                + "\",\"flags\":{\"booking\":true,\"chat\":false,\"payments\":true},\"maintenance\":{\"message\":\"곧 돌아와요\",\"on\":true}}",
                SerdeJson.write(d));
    }

    @Test
    void emptyStoredConfigIsAllOn() {
        Map<String, Object> d = ConfigRoutes.publicDocument(Map.of(), Map.of(), Map.of());
        assertEquals("{\"app_versions\":{},\"brand_version\":\"44136fa355b3678a\",\"flags\":{\"booking\":true,\"chat\":true,\"payments\":true},\"maintenance\":{\"message\":\"\",\"on\":false}}",
                SerdeJson.write(d), "sha256(\"{}\") starts 44136fa355b3678a");
    }

    @Test
    void disabledFeatureBlocksItsPathsWithItsCode() {
        Map<String, Object> d = doc("{\"booking\":false}", false);
        assertEquals("booking_disabled", ConfigRoutes.blockCode(d, "GET", "/v1/bookings"));
        assertEquals("booking_disabled", ConfigRoutes.blockCode(d, "GET", "/v1/quote/estimate"));
        assertNull(ConfigRoutes.blockCode(d, "GET", "/v1/chat/threads"));
    }

    @Test
    void paymentPathsArePaymentsEvenUnderBookings() {
        Map<String, Object> d = doc("{\"payments\":false}", false);
        assertEquals("payments_disabled", ConfigRoutes.blockCode(d, "GET", "/v1/bookings/abc/deposit"));
        assertEquals("payments_disabled", ConfigRoutes.blockCode(d, "GET", "/v1/checkouts"));
        assertNull(ConfigRoutes.blockCode(d, "GET", "/v1/bookings"));
    }

    @Test
    void chatHasItsOwnCode() {
        Map<String, Object> d = doc("{\"chat\":false}", false);
        assertEquals("chat_disabled", ConfigRoutes.blockCode(d, "GET", "/v1/chat/threads"));
        assertEquals("chat_disabled", ConfigRoutes.blockCode(d, "GET", "/v1/partner/threads"));
    }

    @Test
    void maintenanceRefusesNewBookingsOnly() {
        Map<String, Object> d = doc("{}", true);
        assertEquals("maintenance", ConfigRoutes.blockCode(d, "POST", "/v1/bookings"));
        assertEquals("maintenance", ConfigRoutes.blockCode(d, "POST", "/v1/waitlist/9/accept"));
        assertEquals("maintenance", ConfigRoutes.blockCode(d, "POST", "/v1/subscriptions"));
        for (String[] open : new String[][] {{"GET", "/v1/subscriptions"}, {"POST", "/v1/subscriptions/abc/pause"}, {"GET", "/v1/bookings"},
                {"POST", "/v1/bookings/abc/cancel"}, {"POST", "/v1/bookings/abc/deposit"}, {"POST", "/v1/auth/otp"}, {"GET", "/v1/config"},
                {"POST", "/v1/admin/config"}, {"POST", "/v1/webhooks/toss"}, {"GET", "/health"}}) {
            assertNull(ConfigRoutes.blockCode(d, open[0], open[1]), open[0] + " " + open[1]);
        }
        assertNull(ConfigRoutes.blockCode(doc("{}", false), "POST", "/v1/bookings"));
    }

    @Test
    void installIdIsSixteenHexAndKeyDependent() {
        String a = ConfigRoutes.installId(new byte[32]);
        assertEquals(16, a.length());
        assertFalse(a.equals(ConfigRoutes.installId(new byte[] {1})));
    }
}
