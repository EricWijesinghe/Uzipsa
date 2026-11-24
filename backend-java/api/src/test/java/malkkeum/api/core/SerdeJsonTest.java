package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;

/** Expected strings are serde_json 1.0.154 output (the version in backend/Cargo.lock), checked with a scratch crate, for the same input (serde_json::from_str then to_string). */
class SerdeJsonTest {
    private static String roundTrip(String json) { return SerdeJson.write(SerdeJson.parse(json)); }

    @Test
    void keysAreSortedAndOutputIsCompact() {
        assertEquals("{\"a\":{\"x\":[1,2],\"y\":null},\"b\":true}", roundTrip("{ \"b\": true, \"a\": {\"y\": null, \"x\": [1, 2]} }"));
    }

    @Test
    void floatsPrintAsSerdeJsonDoes() {
        assertEquals("[1.5,100.0,1e+21,1e-7,0.0001,-0.5,1e+16,1000000000000000.0,1.2345678901234568e+17]",
                roundTrip("[1.50, 1e2, 1e21, 1e-7, 0.0001, -0.5, 1e16, 1e15, 123456789012345678.0]"));
        assertEquals("0.0", SerdeJson.ryu(0.0));
        assertEquals("-0.0", SerdeJson.ryu(-0.0));
        assertEquals("null", SerdeJson.ryu(Double.NaN));
    }

    @Test
    void integersKeepTheirRange() {
        assertEquals("[-9223372036854775808,18446744073709551615,1.8446744073709552e+19]",
                roundTrip("[-9223372036854775808, 18446744073709551615, 18446744073709551616]"));
        assertEquals(new BigInteger("18446744073709551615"), ((java.util.List<?>) SerdeJson.parse("[18446744073709551615]")).get(0));
    }

    @Test
    void stringEscapesMatchSerde() {
        assertEquals("\"q\\\"b\\\\n\\nt\\tc\\u0001\\u001f/한글\"", SerdeJson.write("q\"b\\n\nt\tc\u0001\u001f/한글"));
    }

    @Test
    void invalidJsonIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SerdeJson.parse("{\"a\":"));
    }
}
