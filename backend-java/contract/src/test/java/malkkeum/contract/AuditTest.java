package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** rust: tests/audit.rs — append-only evidence tables, owner-only listing, keyset pages, filters on Seoul days, bad input refused. */
class AuditTest extends ConsoleSuite {
    /** Writes one audit row at an explicit time (the Seoul offset is part of the timestamp). */
    static void record(UUID actor, String role, String action, String target, String at, String data) {
        sql("INSERT INTO audit_log (actor_role, actor_id, action, target, data, created_at) VALUES ($1, $2, $3, $4, $5::jsonb, $6::timestamptz)",
                role, actor, action, target, data, at);
    }

    /** Six rows over three Seoul days; B and B2 share a timestamp. Returns (s1, s2). */
    static UUID[] seed() {
        UUID s1 = id(admin());
        UUID s2 = id(consultant());
        record(s1, "staff", "case.refund", "A", "2026-05-01T10:00:00+09:00", "{\"amount\": 5000}");
        record(s1, "staff", "case.update", "B", "2026-05-01T12:00:00+09:00", "{}");
        record(s1, "staff", "case.update", "B2", "2026-05-01T12:00:00+09:00", "{}");
        record(s2, "staff", "points.adjust", "C", "2026-05-02T09:00:00+09:00", "{}");
        record(null, "system", "case.refund", "D", "2026-05-03T23:30:00+09:00", "{}");
        record(s2, "staff", "service.update", "E", "2026-05-04T00:30:00+09:00", "{}");
        return new UUID[] {s1, s2};
    }

    record Page(int status, String next, JsonNode body) {}

    private Page page(String uri, String token) {
        Target.Response r = app.get(uri, "authorization", "Bearer " + token);
        JsonNode body = r.body().length == 0 ? tools.jackson.databind.node.NullNode.getInstance() : Common.JSON.readTree(r.body());
        return new Page(r.status(), r.header("x-next-cursor"), body);
    }

    static List<String> targets(JsonNode page) {
        List<String> out = new ArrayList<>();
        for (JsonNode r : page) out.add(r.get("target").asString());
        return out;
    }

    @Test
    void auditRowsCannotBeUpdatedOrDeleted() {
        record(id(admin()), "staff", "case.refund", "A", "2026-05-01T10:00:00+09:00", "{\"amount\": 5000}");
        for (String s : List.of("UPDATE audit_log SET action = 'nothing' WHERE target = 'A'", "DELETE FROM audit_log WHERE target = 'A'", "TRUNCATE audit_log")) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> sql(s));
            assertTrue(e.getMessage().contains("append-only"), e.getMessage());
        }
        assertEquals("case.refund", Common.one("SELECT action FROM audit_log WHERE target = 'A'"));
    }

    @Test
    void consentRecordsCannotBeUpdatedOrDeleted() {
        Customer c = customer("010-7300-0001");
        sql("INSERT INTO user_consents (user_id, kind, version, granted) VALUES ($1, 'marketing', 'v1', true)", c.user());
        for (String s : List.of("UPDATE user_consents SET granted = false WHERE user_id = $1", "DELETE FROM user_consents WHERE user_id = $1")) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> sql(s, c.user()));
            assertTrue(e.getMessage().contains("append-only"), e.getMessage());
        }
    }

    @Test
    void auditIsOwnerOnly() {
        assertEquals(401, call(app, "GET", "/v1/admin/audit", null, null).status(), "anonymous");
        assertEquals(403, call(app, "GET", "/v1/admin/audit", customer("010-7100-0001").token(), null).status(), "customer");
        assertEquals(403, call(app, "GET", "/v1/admin/audit", tok(consultant()), null).status(), "consultant");
        Common.Res r = call(app, "GET", "/v1/admin/audit", tok(admin()), null);
        assertEquals(200, r.status(), r.toString());
    }

    @Test
    void pagesAreNewestFirstAndCoverEveryRowOnce() {
        seed();
        String owner = tok(admin());
        List<String> seen = new ArrayList<>();
        String uri = "/v1/admin/audit?limit=2";
        while (true) {
            Page p = page(uri, owner);
            assertEquals(200, p.status(), p.body().toString());
            seen.addAll(targets(p.body()));
            if (p.next() == null) break;
            uri = "/v1/admin/audit?limit=2&cursor=" + p.next();
        }
        assertEquals(List.of("E", "D", "C", "B2", "B", "A"), seen);
    }

    @Test
    void filtersMatchActionActorTargetAndSeoulDays() {
        UUID s1 = seed()[0];
        String owner = tok(admin());
        Object[][] cases = {
            {"", List.of("E", "D", "C", "B2", "B", "A")}, {"action=case.", List.of("D", "B2", "B", "A")}, {"action=case.refund", List.of("D", "A")},
            {"actor_role=system", List.of("D")}, {"target=C", List.of("C")}, {"actor_id=" + s1, List.of("B2", "B", "A")},
            // A day is Seoul midnight to midnight: 23:30 on the 3rd is in, 00:30 on the 4th is out.
            {"from=2026-05-02&to=2026-05-02", List.of("C")}, {"from=2026-05-03&to=2026-05-03", List.of("D")}, {"from=2026-05-04&to=2026-05-04", List.of("E")},
            {"action=case.&from=2026-05-01&to=2026-05-01", List.of("B2", "B", "A")},
        };
        for (Object[] c : cases) {
            Page p = page("/v1/admin/audit?" + c[0], owner);
            assertEquals(200, p.status(), c[0] + ": " + p.body());
            assertEquals(c[1], targets(p.body()), (String) c[0]);
        }
    }

    @Test
    void dataComesBackAsText() {
        seed();
        JsonNode row = page("/v1/admin/audit?target=A", tok(admin())).body().get(0);
        assertTrue(row.get("data_text").isString(), row.toString());
        assertTrue(row.get("data_text").asString().contains("5000"), row.toString());
        assertNull(row.get("data"), "no structured data field: " + row);
    }

    @Test
    void badFiltersAndCursorsAreRefused() {
        seed();
        String owner = tok(admin());
        for (String q : List.of("action=Case.Refund", "action=case%25", "actor_role=root", "actor_id=not-a-uuid", "from=2026-13-01",
                "from=2026-05-05&to=2026-05-01", "target=" + "x".repeat(201), "limit=0", "cursor=!!!")) {
            Page p = page("/v1/admin/audit?" + q, owner);
            assertEquals(400, p.status(), q + ": " + p.body());
        }
    }
}
