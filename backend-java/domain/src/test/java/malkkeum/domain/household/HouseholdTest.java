package malkkeum.domain.household;

import static malkkeum.domain.Errors.codeErr;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.List;
import malkkeum.domain.CodeError;
import malkkeum.domain.Serde;
import malkkeum.domain.household.Household.Pet;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;

class HouseholdTest {
    private static Household withPets(List<Pet> pets) { return new Household(pets, null, null, null, null, null, null); }

    @Test
    void trimsTextAndAcceptsAFullProfile() {
        Household h = new Household(List.of(new Pet("dog", 2)), "  고양이 털  ", null, null, (short) -1, true, null).validated();
        assertEquals("고양이 털", h.allergies());
    }

    @Test
    void rejectsBadPetsFloorAndLength() {
        CodeError invalid = new CodeError("invalid_household");
        assertEquals(invalid, codeErr(() -> withPets(List.of(new Pet("lizard", 1))).validated()));
        assertEquals(invalid, codeErr(() -> withPets(List.of(new Pet("cat", 0))).validated()));
        assertEquals(invalid, codeErr(() -> withPets(Collections.nCopies(Household.MAX_PETS + 1, new Pet("cat", 1))).validated()));
        assertEquals(invalid, codeErr(() -> new Household(null, null, null, null, (short) 999, null, null).validated()));
        assertEquals(invalid, codeErr(() -> new Household(null, null, null, null, null, null, "가".repeat(Household.MAX_TEXT_CHARS + 1)).validated()));
    }

    // Java-only.
    @Test
    void jsonDefaultsEveryField() {
        assertEquals(Household.EMPTY, Serde.read("{}", Household.class));
        assertEquals(Serde.parse("{\"pets\":[],\"allergies\":\"\",\"preferred_products\":\"\",\"parking\":\"\",\"floor\":null,"
                + "\"elevator\":null,\"notes\":\"\"}"), Serde.tree(Household.EMPTY));
        assertThrows(JacksonException.class, () -> Serde.read("{\"floor\":40000}", Household.class));
        assertThrows(JacksonException.class, () -> Serde.read("{\"pets\":[{\"kind\":\"cat\",\"count\":256}]}", Household.class));
        assertThrows(JacksonException.class, () -> Serde.read("{\"pets\":[{\"kind\":\"cat\"}]}", Household.class));
        // Length is counted in chars (code points), before trimming.
        String emoji = "😀".repeat(Household.MAX_TEXT_CHARS);
        assertEquals(emoji, new Household(null, null, null, null, null, null, emoji).validated().notes());
    }
}
