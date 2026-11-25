package malkkeum.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.LocalDate;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.finance.Finance.DateRange;
import malkkeum.domain.household.Household;
import malkkeum.domain.quote.Quote.Layout;
import malkkeum.domain.subscription.Subscription.Cadence;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;

/** The production mapper refuses every input serde refuses (plan 6.2: no scalar coercion, unknown variant is 422). */
class SerdeTest {
    private static void refused(String json, Class<?> type) {
        assertThrows(JacksonException.class, () -> Serde.read(json, type), json + " as " + type.getSimpleName());
    }

    @Test
    void integerIsNotAnEnumOrdinal() {
        refused("3", BookingStatus.class);
        refused("0", Cadence.class);
        refused("2", Layout.class);
        assertEquals(BookingStatus.COMPLETED, Serde.read("\"completed\"", BookingStatus.class));
    }

    @Test
    void numberOrBooleanIsNotAString() {
        refused("{\"notes\":5}", Household.class);
        refused("{\"notes\":1.5}", Household.class);
        refused("{\"notes\":true}", Household.class);
        assertEquals("5", Serde.read("{\"notes\":\"5\"}", Household.class).notes());
    }

    @Test
    void stringOrFloatIsNotANumber() {
        refused("\"100\"", Won.class);
        refused("{\"pets\":[{\"kind\":\"cat\",\"count\":2.5}]}", Household.class);
        refused("\"\"", Won.class);
        refused("{\"floor\":\"\"}", Household.class);
    }

    @Test
    void instantIsAnRfc3339StringOnly() {
        refused("1700000000", Instant.class);
        refused("1700000000.5", Instant.class);
        assertEquals(Instant.parse("2023-11-14T22:13:20Z"), Serde.read("\"2023-11-14T22:13:20Z\"", Instant.class));
    }

    @Test
    void dateIsAStringOnly() {
        refused("{\"from\":19000,\"to\":\"2024-01-02\"}", DateRange.class);
        refused("{\"from\":[2024,1,1],\"to\":\"2024-01-02\"}", DateRange.class);
        assertEquals(new DateRange(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 2)),
                Serde.read("{\"from\":\"2024-01-01\",\"to\":\"2024-01-02\"}", DateRange.class));
    }
}
