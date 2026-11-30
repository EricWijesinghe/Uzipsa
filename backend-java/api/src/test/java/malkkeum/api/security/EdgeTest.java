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
        assertEquals(new Auth.Stamped(Auth.Role.STAFF_ADMIN, "work"), s);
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
        for (String p : List.of("/v1/admin", "/v1/admin/setup", "/v1/auth/staff/login", "/v1/openapi.json", "/v1/dev/x", "/v1/staff/x", "/v1/team/jobs")) {
            assertEquals(404, refused(e, "public", p, null), p);
            assertNull(refused(e, "work", p, null), p + " on the work site");
        }
        for (String p : List.of("/v1/config", "/v1/bookings", "/v1/partner/jobs", "/v1/member/jobs", "/v1/administrator", "/health")) {
            assertNull(refused(e, "public", p, null), p);
        }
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
