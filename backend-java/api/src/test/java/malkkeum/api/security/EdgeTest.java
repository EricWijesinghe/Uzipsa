package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import org.junit.jupiter.api.Test;

/** The host split: off without WORK_HOST, then the public-site path blocks and site-bound tokens. */
class EdgeTest {
    private static final byte[] KEY = Codec.utf8("edge-key-edge-key-edge-key-edge-01");
    private static final UUID ID = UUID.randomUUID();

    private static Edge edge(String host, String split) {
        Map<String, String> env = new java.util.HashMap<>();
        if (host != null) env.put("WORK_HOST", host);
        if (split != null) env.put("EDGE_SPLIT", split);
        return Edge.from(env::get);
    }

    private static String bearer(Auth.Role role, String site) { return "Bearer " + Auth.issueAccessEpoch(KEY, ID, role, 0, site); }

    private static Integer refused(Edge e, String site, String path, String auth) {
        ApiError r = new EdgeFilter(e, List.of(KEY)).refusal(site, path, auth);
        return r == null ? null : r.status();
    }

    @Test
    void withoutWorkHostNothingChanges() {
        for (Edge e : List.of(edge(null, null), edge("", "all"), edge(null, "console"), edge("not a host", "all"), edge("localhost", "console"))) {
            assertNull(e.workHost());
            assertFalse(e.active(), "a split needs a work host");
            assertNull(e.site("work"), "no stamp: tokens stay as before");
            assertFalse(e.workOnlyPath("/v1/admin/setup"));
        }
        assertEquals(Edge.Split.OFF, edge("work.shop.co.kr", "maybe").split(), "an unknown EDGE_SPLIT is off");
        assertEquals(Edge.Split.OFF, edge("work.shop.co.kr", null).split());
    }

    @Test
    void tokensWithoutASiteAreTheSameBytesAsBefore() {
        long now = 1_800_000_000L;
        assertEquals(Auth.issueAccessAt(KEY, ID, Auth.Role.STAFF_ADMIN, 2, now), Auth.issueAccessAt(KEY, ID, Auth.Role.STAFF_ADMIN, 2, now, null));
        Auth.Stamped s = Auth.stampedAt(List.of(KEY), Auth.issueAccessAt(KEY, ID, Auth.Role.STAFF_ADMIN, 2, now, "work"), now).orElseThrow();
        assertEquals(new Auth.Stamped(ID, Auth.Role.STAFF_ADMIN, "work"), s);
        assertEquals(ID, Auth.decodeClaims(List.of(KEY), Auth.issueAccessAt(KEY, ID, Auth.Role.PRO, 0, now, "public"), now).caller().id(),
                "the site claim does not change what the token verifies as");
        assertTrue(Auth.stampedAt(List.of(Codec.utf8("other-key-other-key-other-key-0000")), Auth.issueAccessAt(KEY, ID, Auth.Role.PRO, 0, now, "work"), now).isEmpty());
    }

    @Test
    void stampIsWorkOrDevOnlyWhenCaddySaysSo() {
        Edge e = edge("work.shop.co.kr", null);
        assertEquals("work", e.site("work"));
        assertEquals("dev", e.site("dev"));
        assertEquals("public", e.site("public"));
        assertEquals("public", e.site(null), "a request that did not come through Caddy is public");
        assertEquals("public", e.site("WORK"));
    }

    @Test
    void splitOffKeepsTodaysBehaviourWithAWorkHost() {
        Edge e = edge("work.shop.co.kr", null);
        assertNull(refused(e, "public", "/v1/admin/setup", bearer(Auth.Role.STAFF_ADMIN, null)), "a token from before the work host still works");
        assertNull(refused(e, "public", "/v1/admin/setup", bearer(Auth.Role.STAFF_ADMIN, "public")));
    }

    @Test
    void consoleSplitClosesStaffPathsOnThePublicSite() {
        Edge e = edge("work.shop.co.kr", "console");
        for (String p : List.of("/v1/admin", "/v1/admin/setup", "/v1/auth/staff/login", "/v1/openapi.json", "/v1/dev/x", "/v1/staff/x", "/v1/team/jobs", "/v1/desk/calls", "/v1/desk/updates")) {
            assertEquals(404, refused(e, "public", p, null), p);
            assertNull(refused(e, "work", p, null), p + " on the work site");
        }
        // the signed desk update feed stays reachable for desks built with the public address
        for (String p : List.of("/v1/config", "/v1/bookings", "/v1/partner/jobs", "/v1/member/jobs", "/v1/administrator", "/health",
                "/v1/desk/update/manifest", "/v1/desk/update/latest.yml", "/v1/desk;x/update/manifest")) {
            assertNull(refused(e, "public", p, null), p);
        }
    }

    @Test
    void pathParametersAndDoubleSlashesDoNotOpenStaffPaths() {
        Edge e = edge("work.shop.co.kr", "console");
        for (String p : List.of("/v1/admin;a/setup", "//v1/admin/setup", "/v1/auth/staff;x/login", "/v1/openapi.json;x", "/v1//team/jobs")) {
            assertEquals(404, refused(e, "public", p, null), p);
        }
        Edge all = edge("work.shop.co.kr", "all");
        assertEquals(404, refused(all, "public", "/v1/partner;x/jobs", null));
        assertNull(refused(e, "public", "/v1/administrator;x", null), "only whole segments match");
    }

    @Test
    void workBaseOnlyWhileTheSplitIsOn() {
        assertEquals("https://work.shop.co.kr", edge("work.shop.co.kr", "console").workBase());
        assertNull(edge("work.shop.co.kr", null).workBase(), "a work host alone changes nothing for the apps");
        assertNull(edge(null, "console").workBase());
    }

    @Test
    void adminCallsAreLimitedPerPersonNotPerAddress() {
        Edge e = edge("work.shop.co.kr", "console");
        long[] now = {0};
        EdgeFilter f = new EdgeFilter(e, List.of(KEY), () -> now[0]);
        String mine = bearer(Auth.Role.STAFF_ADMIN, "work");
        String other = "Bearer " + Auth.issueAccessEpoch(KEY, UUID.randomUUID(), Auth.Role.STAFF_ADMIN, 0, "work");
        for (int i = 0; i < EdgeFilter.ADMIN_PER_MIN; i++) assertNull(f.refusal("work", "/v1/admin/setup", mine));
        assertEquals(429, f.refusal("work", "/v1/admin/setup", mine).status());
        assertNull(f.refusal("work", "/v1/admin/setup", other), "another person behind the same address is not limited");
        assertNull(f.refusal("work", "/v1/team/jobs", mine), "only the admin API");
        now[0] += java.time.Duration.ofMinutes(1).toNanos();
        assertNull(f.refusal("work", "/v1/admin/setup", mine), "a new minute");
        EdgeFilter off = new EdgeFilter(edge("work.shop.co.kr", null), List.of(KEY), () -> 0L);
        for (int i = 0; i <= EdgeFilter.ADMIN_PER_MIN; i++) assertNull(off.refusal("public", "/v1/admin/setup", mine), "split off: as before");
    }

    @Test
    void staffTokensAreBoundToTheirSite() {
        Edge e = edge("work.shop.co.kr", "console");
        assertNull(refused(e, "work", "/v1/admin/setup", bearer(Auth.Role.STAFF_ADMIN, "work")));
        assertNull(refused(e, "dev", "/v1/admin/setup", bearer(Auth.Role.STAFF_ADMIN, "dev")));
        assertEquals(401, refused(e, "work", "/v1/admin/setup", bearer(Auth.Role.STAFF_ADMIN, null)), "a token from before the split signs in again");
        assertEquals(401, refused(e, "work", "/v1/admin/setup", bearer(Auth.Role.STAFF_CONSULTANT, "public")));
        assertEquals(401, refused(e, "dev", "/v1/admin/setup", bearer(Auth.Role.STAFF_ADMIN, "work")), "a work token is not a developer token");
        assertEquals(401, refused(e, "public", "/v1/realtime/ticket", bearer(Auth.Role.STAFF_ADMIN, "work")), "no staff session on the public site");
        assertNull(refused(e, "public", "/v1/realtime/ticket", bearer(Auth.Role.CUSTOMER, "public")));
        assertNull(refused(e, "public", "/v1/partner/jobs", bearer(Auth.Role.PRO, "public")), "partners stay on the public site until `all`");
        assertNull(refused(e, "work", "/v1/admin/setup", "Bearer not-a-token"), "a bad token is the route's 401");
    }

    @Test
    void allSplitAlsoMovesPartnersAndTeamMembers() {
        Edge e = edge("work.shop.co.kr", "all");
        assertEquals(404, refused(e, "public", "/v1/partner/jobs", null));
        assertEquals(404, refused(e, "public", "/v1/member/jobs/1", null));
        assertEquals(401, refused(e, "public", "/v1/me", bearer(Auth.Role.PRO, "public")));
        assertEquals(401, refused(e, "work", "/v1/partner/jobs", bearer(Auth.Role.MEMBER, "public")));
        assertNull(refused(e, "work", "/v1/partner/jobs", bearer(Auth.Role.PRO, "work")));
        assertNull(refused(e, "public", "/v1/me", bearer(Auth.Role.CUSTOMER, "public")), "customers are never bound");
        assertNull(refused(e, "public", "/v1/bookings", null));
    }
}
