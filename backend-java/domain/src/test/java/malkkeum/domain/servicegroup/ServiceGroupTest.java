package malkkeum.domain.servicegroup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import malkkeum.domain.Serde;
import org.junit.jupiter.api.Test;

class ServiceGroupTest {
    private static Object json(String text) { return Serde.MAPPER.readValue(text, Object.class); }

    @Test
    void everySeededServiceMapsToAKnownGroup() {
        for (String code : List.of("move_in", "move_out", "studio", "bathroom", "kitchen", "whole_home", "window", "aircon", "mattress", "sofa",
                "disinfection")) {
            String group = ServiceGroup.defaultGroupOf(code).orElseThrow();
            assertTrue(ServiceGroup.GROUP_CODES.contains(group), code + " -> " + group);
        }
        assertEquals(Optional.empty(), ServiceGroup.defaultGroupOf("unknown"));
    }

    @Test
    void hotWinsOverNewAndNoneMeansNoBadge() {
        assertEquals(Optional.of("HOT"), ServiceGroup.deriveBadge(List.of("new", "hot")));
        assertEquals(Optional.of("N"), ServiceGroup.deriveBadge(List.of("new")));
        assertEquals(Optional.empty(), ServiceGroup.deriveBadge(List.of()));
    }

    @Test
    void configRejectsUnknownHomeTypesAndHalfBuildAge() {
        assertTrue(ServiceGroup.validConfig(json("{\"build_age\": {\"new\": \"move_in\", \"old\": \"move_out\"}, \"home_types\": [\"one_two_room\", \"villa_house\"]}")));
        assertTrue(ServiceGroup.validConfig(json("{}")));
        assertFalse(ServiceGroup.validConfig(json("[]")));
        assertFalse(ServiceGroup.validConfig(json("{\"home_types\": [\"castle\"]}")));
        assertFalse(ServiceGroup.validConfig(json("{\"build_age\": {\"new\": \"move_in\"}}")));
    }

    // Java-only: a present null is not an absent key, as in serde_json.
    @Test
    void nullValuesAreNotAbsent() {
        assertFalse(ServiceGroup.validConfig(json("{\"home_types\": null}")));
        assertFalse(ServiceGroup.validConfig(json("{\"build_age\": [1]}")));
        assertTrue(ServiceGroup.hiddenFromHome("studio"));
    }
}
