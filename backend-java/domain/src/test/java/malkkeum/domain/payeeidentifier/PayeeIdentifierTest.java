package malkkeum.domain.payeeidentifier;

import static malkkeum.domain.Errors.err;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Optional;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.payeeidentifier.PayeeIdentifier.PayeeKind;
import org.junit.jupiter.api.Test;

class PayeeIdentifierTest {
    @Test
    void neverPrintsOrSerialisesTheDigits() {
        PayeeIdentifier id = PayeeIdentifier.normalize("900101-1234568");
        assertEquals("PayeeIdentifier[kind=RRN, digits=*********4568]", id.toString());
        assertFalse(("" + id).contains("900101"));
        assertFalse(Serde.MAPPER.writeValueAsString(id).contains("900101"));
        assertFalse(Serde.MAPPER.writeValueAsString(java.util.Map.of("payee", id)).contains("900101"));
    }

    @Test
    void acceptsRrnWithAValidCheckDigitWithOrWithoutHyphen() {
        assertEquals(new PayeeIdentifier(PayeeKind.RRN, "9001011234568"), PayeeIdentifier.normalize("9001011234568"));
        assertEquals("9001011234568", PayeeIdentifier.normalize("900101-1234568").digits());
    }

    @Test
    void refusesRrnWithAWrongCheckDigit() {
        err(() -> PayeeIdentifier.normalize("9001011234567"));
    }

    @Test
    void acceptsBusinessNumberWithAValidCheckDigit() {
        assertEquals(new PayeeIdentifier(PayeeKind.BUSINESS, "2208162517"), PayeeIdentifier.normalize("220-81-62517"));
        assertEquals(DomainError.outOfRange("business_number"), err(() -> PayeeIdentifier.normalize("2208162518")), "wrong check digit");
    }

    @Test
    void refusesOtherLengthsAndLetters() {
        err(() -> PayeeIdentifier.normalize(""));
        err(() -> PayeeIdentifier.normalize("12345"));
        assertEquals(DomainError.outOfRange("payee_identifier"), err(() -> PayeeIdentifier.normalize("9001011234568x")),
                "letters are never stripped silently");
        err(() -> PayeeIdentifier.normalize("900101123456789")); // 15 digits
    }

    @Test
    void masksAllButTheLastFourDigits() {
        PayeeIdentifier id = PayeeIdentifier.normalize("9001011234568");
        assertEquals("4568", PayeeIdentifier.last4(id));
        assertEquals(Optional.of("*********4568"), PayeeIdentifier.masked("rrn", "4568"));
        assertEquals(Optional.of("******2517"), PayeeIdentifier.masked("business", "2517"));
        assertEquals(Optional.empty(), PayeeIdentifier.masked("other", "2517"));
        assertEquals("rrn", PayeeKind.RRN.asStr());
    }
}
