package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class RequestIdTest {
    @Test
    void keepsSaneIncomingIdsAndReplacesTheRest() {
        assertEquals("abc-123_x.y:z", RequestId.accept("abc-123_x.y:z"));
        assertNotEquals("has space", RequestId.accept("has space"));
        assertNotEquals("", RequestId.accept(""));
        assertNotEquals("a".repeat(129), RequestId.accept("a".repeat(129)));
        assertEquals("a".repeat(128), RequestId.accept("a".repeat(128)));
        assertNotEquals("é", RequestId.accept("é"));
        assertEquals(36, RequestId.accept(null).length(), "generated UUID");
    }

    @Test
    void generatedIdsAreVersion7AndOrdered() {
        UUID prev = RequestId.uuidV7();
        for (int i = 0; i < 10_000; i++) {
            UUID next = RequestId.uuidV7();
            assertEquals(7, next.version());
            assertEquals(2, next.variant());
            assertTrue(next.toString().compareTo(prev.toString()) > 0, "monotonic");
            prev = next;
        }
    }

    @Test
    void frameworkCodesMatchContractRs() {
        assertEquals("not_found", ErrorEnvelope.frameworkCode(404));
        assertEquals("method_not_allowed", ErrorEnvelope.frameworkCode(405));
        assertEquals("invalid_body", ErrorEnvelope.frameworkCode(422));
        assertEquals("internal", ErrorEnvelope.frameworkCode(503));
        assertEquals("bad_request", ErrorEnvelope.frameworkCode(418));
    }
}
