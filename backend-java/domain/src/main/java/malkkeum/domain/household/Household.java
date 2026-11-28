package malkkeum.domain.household;

import java.util.List;
import malkkeum.domain.CodeError;
import malkkeum.domain.Req;
import malkkeum.domain.Text;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Household profile saved per address and copied into each booking. Free text is for staff and partners to read; no
 * field here is used for pricing. Every field is serde-default: absent lists and strings read as empty, {@code floor}
 * (i16, negative for basements) and {@code elevator} as null. rust: household.rs
 */
@JsonNaming(SnakeCaseStrategy.class)
public record Household(List<Pet> pets, String allergies, String preferredProducts, String parking, Short floor, Boolean elevator,
        String notes) {
    public static final int MAX_PETS = 5;
    public static final int MAX_PET_COUNT = 20;
    public static final int MAX_TEXT_CHARS = 300;
    public static final List<String> PET_KINDS = List.of("dog", "cat", "bird", "fish", "other");
    public static final Household EMPTY = new Household(null, null, null, null, null, null, null);
    private static final int MIN_FLOOR = -5;
    private static final int MAX_FLOOR = 150;
    private static final String INVALID = "invalid_household";

    public Household {
        pets = pets == null ? List.of() : List.copyOf(pets);
        allergies = allergies == null ? "" : allergies;
        preferredProducts = preferredProducts == null ? "" : preferredProducts;
        parking = parking == null ? "" : parking;
        notes = notes == null ? "" : notes;
    }

    /** {@code count} is a u8. */
    @JsonNaming(SnakeCaseStrategy.class)
    public record Pet(@Req String kind, @Req int count) {
        public Pet { Text.u8("count", count); }
    }

    /** Returns the trimmed profile; throws "invalid_household" on the first rule it breaks. */
    public Household validated() {
        if (pets.size() > MAX_PETS) throw new CodeError(INVALID);
        for (Pet p : pets) {
            if (!PET_KINDS.contains(p.kind()) || p.count() == 0 || p.count() > MAX_PET_COUNT) throw new CodeError(INVALID);
        }
        if (floor != null && (floor < MIN_FLOOR || floor > MAX_FLOOR)) throw new CodeError(INVALID);
        for (String text : List.of(allergies, preferredProducts, parking, notes)) {
            if (Text.charCount(text) > MAX_TEXT_CHARS) throw new CodeError(INVALID);
        }
        return new Household(pets, Text.trim(allergies), Text.trim(preferredProducts), Text.trim(parking), floor, elevator, Text.trim(notes));
    }
}
