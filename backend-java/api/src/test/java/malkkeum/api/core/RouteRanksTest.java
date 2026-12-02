package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import malkkeum.api.security.Capabilities.Actor;
import malkkeum.api.security.Rank;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

/**
 * Every route the Java server mounts declares the lowest rank that reaches it ({@code roles/route-ranks.tsv}), and the
 * critical ones are the developer's. RouteRanksAppTest then proves each lower rank gets 403 over HTTP.
 */
public class RouteRanksTest {
    /** Rank name or PUBLIC, keyed by "METHOD /path" with the path variables as written in the mapping. */
    public static Map<String, String> table() throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (InputStream in = RouteRanksTest.class.getResourceAsStream("/roles/route-ranks.tsv")) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] cols = line.split("\t");
                assertEquals(2, cols.length, "rank<TAB>METHOD path: " + line);
                assertTrue(cols[0].equals("PUBLIC") || Set.of(Rank.values()).stream().anyMatch(r -> r.name().equals(cols[0])), "unknown rank in: " + line);
                assertEquals(null, out.put(cols[1].trim(), cols[0]), "listed twice: " + line);
            }
        }
        return out;
    }

    static Set<String> mounted() throws ClassNotFoundException {
        Set<String> out = new TreeSet<>();
        for (Class<?> c : RouteTableTest.controllers()) {
            for (Method m : c.getDeclaredMethods()) {
                RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                if (rm == null) continue;
                for (RequestMethod verb : rm.method()) for (String p : rm.path()) out.add(verb.name() + " " + p);
            }
        }
        return out;
    }

    @Test
    void everyRouteDeclaresItsRank() throws Exception {
        Map<String, String> table = table();
        Set<String> mounted = mounted();
        assertTrue(mounted.size() > 300, "routes found: " + mounted.size());
        Set<String> unclassified = new TreeSet<>(mounted);
        unclassified.removeAll(table.keySet());
        assertEquals(Set.of(), unclassified, "routes without a rank: add each to roles/route-ranks.tsv");
        Set<String> stale = new TreeSet<>(table.keySet());
        stale.removeAll(mounted);
        assertEquals(Set.of(), stale, "ranks for routes that are not mounted");
    }

    private static final List<String> DEVELOPER_ONLY = List.of(
            "PUT /v1/admin/setup/{section}", "DELETE /v1/admin/setup/{section}", "POST /v1/admin/setup/{section}/test",
            "POST /v1/admin/setup/{section}/unlock", "PUT /v1/admin/setup/payout/switch", "PUT /v1/admin/config",
            "PUT /v1/admin/features/{name}", "POST /v1/admin/keys/bundle", "POST /v1/admin/keys/verify", "PUT /v1/admin/app-links",
            "DELETE /v1/admin/domains/{host}", "PUT /v1/admin/domains/checklist/{id}", "POST /v1/admin/app-updates",
            "POST /v1/admin/app-updates/{id}/publish", "POST /v1/admin/app-updates/{id}/rollback", "POST /v1/admin/demo/load",
            "POST /v1/admin/demo/clear", "POST /v1/admin/owner/transfer", "PUT /v1/admin/staff/{id}/role",
            "PUT /v1/admin/setup/team-review", "DELETE /v1/admin/setup/team-review", "PUT /v1/admin/call-desk/phones/{id}/centrex-password",
            // The desk's update feed: what every seat PC installs (the owner's offline signature is checked on the desk too).
            "PUT /v1/admin/desk/update", "DELETE /v1/admin/desk/update");

    @Test
    void criticalSettingsAreTheDevelopers() throws Exception {
        Map<String, String> table = table();
        for (String r : DEVELOPER_ONLY) assertEquals("DEVELOPER", table.get(r), r);
        table.forEach((route, rank) -> {
            if (route.contains(" /v1/admin/import/")) assertEquals("DEVELOPER", rank, route);
            // The console's routes are staff and up; the team and customer apps never reach one.
            if (route.contains(" /v1/admin/")) assertTrue(Rank.valueOf(rank).compareTo(Rank.STAFF) >= 0, route + " is " + rank);
            // The team app's phone sign-in is the one way in without a token; every other team route is team rank.
            // The counselor desk is a staff seat; only its signed update feed is open (the desk updates while signed out).
            if (route.contains(" /v1/desk/update/")) assertEquals("PUBLIC", rank, route);
            else if (route.contains(" /v1/desk/")) assertEquals("STAFF", rank, route);
            if (route.contains(" /v1/team/auth/")) assertEquals("PUBLIC", rank, route);
            else if (route.matches("\\w+ /v1/(team|partner|member)(/.*)?")) assertEquals("TEAM", rank, route);
        });
    }

    @Test
    void theOrderIsDeveloperAdminStaffTeamCustomer() {
        assertEquals(List.of(Rank.CUSTOMER, Rank.TEAM, Rank.STAFF, Rank.ADMIN, Rank.DEVELOPER), List.of(Rank.values()));
        assertEquals(5, Rank.DEVELOPER.level());
        assertEquals(1, Rank.CUSTOMER.level());
        for (Rank a : Rank.values()) {
            assertFalse(a.outranks(a), "nobody acts on their own rank: " + a);
            for (Rank b : Rank.values()) assertEquals(a.level() > b.level(), a.outranks(b), a + " over " + b);
        }
        assertEquals("forbidden", assertThrows(ApiError.class, () -> Rank.requireOutranks(Rank.ADMIN, Rank.ADMIN)).code(), "an admin never acts on an admin");
        assertEquals("forbidden", assertThrows(ApiError.class, () -> Rank.requireOutranks(Rank.ADMIN, Rank.DEVELOPER)).code());
        Rank.requireOutranks(Rank.DEVELOPER, Rank.ADMIN);
        Rank.requireOutranks(Rank.ADMIN, Rank.STAFF);
        assertEquals(Rank.DEVELOPER, Rank.ofStaffRow(true, "admin"));
        assertEquals(Rank.DEVELOPER, Rank.ofStaffRow(true, "consultant"), "the owner flag is the developer whatever the role says");
        assertEquals(Rank.ADMIN, Rank.ofStaffRow(false, "admin"));
        assertEquals(Rank.STAFF, Rank.ofStaffRow(false, "consultant"));
        assertEquals(Rank.TEAM, Rank.of(Actor.TEAM_LEADER));
        assertEquals(Rank.TEAM, Rank.of(Actor.WORKER), "workers are team rank too");
        for (Actor a : Actor.values()) assertTrue(Rank.of(a) != null, a.name());
    }

    @Test
    void criticalSettingKeysAreTheDevelopers() {
        for (String k : List.of("maintenance_on", "maintenance_message", "backup_stale_hours", "backup_late_hours", "disk_low_pct", "disk_warn_pct",
                "feature.cutover.brain", "feature.cutover.cleanus", "feature.cutover.counselor", "auth_min_admin")) {
            assertTrue(SettingsRegistry.critical(k), k);
            assertTrue(SettingsRegistry.find(k) != null, "a registry key: " + k);
        }
        for (String k : List.of("unassigned_alert_hours", "consult_first", "freq_cap_per_week", "points_adjust_max", "quality_window_days",
                "auth_min_staff", "auth_min_team")) {
            assertFalse(SettingsRegistry.critical(k), k);
        }
    }
}
