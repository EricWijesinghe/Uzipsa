package malkkeum.domain.servicegroup;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Home categories (CR-8.1). Membership lives on {@code services.group_code}; the group row holds title, order, chooser
 * and its question config. Pure rules only: storage is in the API. rust: service_group.rs
 */
public final class ServiceGroup {
    /** The four groups of the home screen. The owner renames, reorders and re-members them; codes are fixed. */
    public static final List<String> GROUP_CODES = List.of("moving", "living", "appliance", "disinfection");
    /** Home types the chooser can send (CR-8.2). Matches Quote.HomeType's wire names. */
    public static final List<String> HOME_TYPES = List.of("one_two_room", "apartment", "villa_house");

    private ServiceGroup() {}

    /** Group a service is filed under when seeded or migrated. Unlisted codes have no group. */
    public static Optional<String> defaultGroupOf(String serviceCode) {
        return Optional.ofNullable(switch (serviceCode) {
            case "move_in", "move_out", "studio" -> "moving";
            case "bathroom", "kitchen", "whole_home", "window" -> "living";
            case "aircon", "mattress", "sofa" -> "appliance";
            case "disinfection" -> "disinfection";
            default -> null;
        });
    }

    /** Services kept for quotes and admin but not listed on the home (CR-2). Studio is the one-room tile the chooser replaces. */
    public static boolean hiddenFromHome(String serviceCode) { return serviceCode.equals("studio"); }

    /** Tile badge from the members' {@code content.badge} values ("hot", "new"). HOT wins over N. */
    public static Optional<String> deriveBadge(Iterable<String> badges) {
        String out = null;
        for (String badge : badges) {
            if (badge.equals("hot")) return Optional.of("HOT");
            if (badge.equals("new")) out = "N";
        }
        return Optional.ofNullable(out);
    }

    /**
     * Config is an object; {@code build_age} (move chooser) needs both answers, {@code home_types} only known values.
     * {@code config} is a plain JSON value tree: Map, List, String, Number, Boolean or null.
     */
    public static boolean validConfig(Object config) {
        if (!(config instanceof Map<?, ?> obj)) return false;
        boolean homeOk = !obj.containsKey("home_types")
                || (obj.get("home_types") instanceof List<?> a && a.stream().allMatch(h -> h instanceof String s && HOME_TYPES.contains(s)));
        boolean ageOk = !obj.containsKey("build_age")
                || (obj.get("build_age") instanceof Map<?, ?> v && v.get("new") instanceof String && v.get("old") instanceof String);
        return homeOk && ageOk;
    }
}
