package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;

/** The team app's device id and label rules (M3.1), without a database. */
class TeamDevicesTest {
    @Test
    void deviceIdsAndLabelsAreChecked() {
        assertEquals("abcdefghij-_1234", TeamDevices.deviceId(" abcdefghij-_1234 "));
        assertEquals("invalid_device", assertThrows(ApiError.class, () -> TeamDevices.deviceId("abc")).code());
        assertEquals("invalid_device", assertThrows(ApiError.class, () -> TeamDevices.deviceId("가나다라마바사아자차카타파하가나")).code());
        assertEquals("invalid_device", assertThrows(ApiError.class, () -> TeamDevices.deviceId("x".repeat(65))).code());
        assertEquals("", TeamDevices.label(null));
        assertEquals("iPhone 15", TeamDevices.label(" iPhone\u0000 15\n"));
        assertEquals(TeamDevices.LABEL_MAX, TeamDevices.label("가".repeat(200)).length());
    }
}
