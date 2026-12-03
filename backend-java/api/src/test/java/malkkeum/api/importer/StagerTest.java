package malkkeum.api.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** Source table names come from the dump: a quote inside one cannot end the quoted name. */
class StagerTest {
    @Test
    void aQuoteInsideASourceNameIsDoubled() {
        assertEquals("`orders`", Stager.quote("`", "orders"));
        assertEquals("`x`` UNION SELECT 1 -- `", Stager.quote("`", "x` UNION SELECT 1 -- "));
        assertEquals("\"a\"\"b\"", Stager.quote("\"", "a\"b"));
    }

    @Test
    void withoutAQuoteCharacterOnlyPlainNamesPass() {
        assertEquals("orders_2", Stager.quote("", "orders_2"));
        assertThrows(IllegalArgumentException.class, () -> Stager.quote("", "orders; DROP TABLE x"));
    }
}
