package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Content types keep axum's spelling after Tomcat has parsed them. */
class CharsetSpacingTest {
    private static String respelled(String type) {
        org.apache.coyote.Response coyote = new org.apache.coyote.Response();
        coyote.setContentType(type);
        CharsetSpacing.respell(coyote);
        return coyote.getContentType();
    }

    @Test
    void everyParameterKeepsItsSpace() {
        assertEquals("text/csv; charset=utf-8", respelled("text/csv; charset=utf-8"));
        assertEquals("text/plain; version=0.0.4; charset=utf-8", respelled("text/plain; version=0.0.4; charset=utf-8"), "the /metrics type");
        assertEquals("multipart/mixed; boundary=b1", respelled("multipart/mixed;boundary=b1"), "a parameter without a charset");
        assertEquals("application/json", respelled("application/json"));
    }
}
