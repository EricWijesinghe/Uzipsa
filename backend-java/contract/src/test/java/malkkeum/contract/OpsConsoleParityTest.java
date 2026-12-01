package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Phase 6 differential check: the console routes (ops, host jobs, domains, app links, marketing, analytics, acquisition,
 * client errors, member approval, demo) asked of both servers on one database must give the same status, contract
 * headers and body bytes. Needs CONTRACT_REFERENCE_URL, CONTRACT_DATABASE_URL and CONTRACT_JWT_SECRET; the staff rows it
 * signs in as are added to whatever the database holds (a seeded one works), and the database's owner is used when
 * there is one. Write cases are the ones both servers refuse, or whose effect the next case reads on both.
 */
class OpsConsoleParityTest {
    private static final List<String> HEADERS = List.of("content-type", "content-length", "cache-control", "vary", "allow", "connection",
            "access-control-allow-origin", "x-next-cursor");
    private static final String NIL = "0190f3a2-7b1c-7cde-8f00-112233445566";
    /**
     * Uzipsa only (parity/replay/README.md, intentional differences): the domains checklist has a work_host_dns item
     * (`dahae workhost`) that the Rust reference lacks. Exactly that item is taken out of the Java answer; the rest of the
     * body is compared byte for byte.
     */
    private static final Pattern WORK_HOST_ITEM = Pattern.compile("\\{\"done\":(true|false),\"id\":\"work_host_dns\",\"value\":\"work\\.[^\"]*\"},"); // the JSON writers sort keys

    record Case(String method, String path, String body, String token, String stepup) {
        @Override public String toString() { return method + " " + path + (body == null ? "" : " " + body) + (token == null ? " (anonymous)" : ""); }
    }

    private static Target ref() {
        Target ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
        assumeTrue(Common.enabled(), "CONTRACT_DATABASE_URL and CONTRACT_JWT_SECRET not set");
        return ref;
    }

    /** (token, step-up) for a staff row of this role, the owner when owner is true. */
    private static String[] signIn(String role, boolean owner) {
        UUID id = null;
        if (owner) id = Common.one("SELECT id FROM staff WHERE is_owner");
        if (id == null) {
            id = UUID.randomUUID();
            Common.exec("INSERT INTO staff (id, email, name, password_hash, role, is_owner) VALUES ($1, $2, 'parity', 'x', $3, $4)", id, id + "@parity.local",
                    role, owner);
        }
        int epoch = ((Number) Common.one("SELECT session_epoch FROM staff WHERE id = $1", id)).intValue();
        String token = Common.issueAccess(id, role.equals("admin") ? "staff_admin" : "staff_consultant", epoch);
        return new String[] {token, Common.stepupFor(token)};
    }

    @TestFactory
    Stream<DynamicTest> consoleRoutesAnswerAlike() {
        Target ref = ref();
        String[] owner = signIn("admin", true);
        String[] admin = signIn("admin", false);
        String[] consultant = signIn("consultant", false);
        List<Case> cases = new ArrayList<>();
        List<String[]> reads = List.of(new String[] {"GET", "/v1/admin/ops/alerts"}, new String[] {"GET", "/v1/admin/host/jobs"},
                new String[] {"GET", "/v1/admin/host/jobs/" + NIL}, new String[] {"GET", "/v1/admin/host/jobs/not-a-uuid"},
                new String[] {"GET", "/v1/admin/host/jobs/" + NIL + "/output"}, new String[] {"GET", "/v1/admin/domains"},
                new String[] {"GET", "/v1/admin/app-links"}, new String[] {"GET", "/v1/admin/campaigns"}, new String[] {"GET", "/v1/admin/campaigns/" + NIL},
                new String[] {"GET", "/v1/admin/campaigns/x"}, new String[] {"GET", "/v1/admin/analytics/funnel"},
                new String[] {"GET", "/v1/admin/analytics/funnel?days=30"}, new String[] {"GET", "/v1/admin/analytics/funnel?days=0"},
                new String[] {"GET", "/v1/admin/analytics/funnel?days=9999"}, new String[] {"GET", "/v1/admin/analytics/funnel?days=x"},
                new String[] {"GET", "/v1/admin/analytics/cohorts"}, new String[] {"GET", "/v1/admin/analytics/cohorts?weeks=8"},
                new String[] {"GET", "/v1/admin/analytics/cohorts?weeks=99"}, new String[] {"GET", "/v1/admin/analytics/cohorts?weeks=-1"},
                new String[] {"GET", "/v1/admin/acquisition"}, new String[] {"GET", "/v1/admin/acquisition?days=7"},
                new String[] {"GET", "/v1/admin/client-errors"}, new String[] {"GET", "/v1/admin/client-errors?limit=1"},
                new String[] {"GET", "/v1/admin/team-members/pending"}, new String[] {"GET", "/v1/admin/keys/status"},
                new String[] {"GET", "/v1/admin/service-groups"});
        for (String[] r : reads) {
            for (String[] who : List.of(owner, admin, consultant)) cases.add(new Case(r[0], r[1], null, who[0], who[1]));
            cases.add(new Case(r[0], r[1], null, null, null));
        }
        // Refused writes (validation, guards, unknown ids): nothing changes on either server.
        String[][] writes = {
                {"PUT", "/v1/admin/ops/alerts", "{\"quiet_start\":30,\"quiet_end\":6}"}, {"PUT", "/v1/admin/ops/alerts", "{\"quiet_start\":22}"},
                {"PUT", "/v1/admin/ops/alerts", "{\"quiet_start\":22,\"quiet_end\":7,\"alert_phone\":\"12\"}"}, {"PUT", "/v1/admin/ops/alerts", "[]"},
                {"PUT", "/v1/admin/ops/alerts", "{"},
                {"POST", "/v1/admin/host/jobs/" + NIL + "/kept", null}, {"POST", "/v1/admin/host/jobs/x/kept", null},
                {"PUT", "/v1/admin/domains/checklist/made_up", "{\"done\":true}"}, {"PUT", "/v1/admin/domains/checklist/pg_site_url", "{\"done\":\"yes\"}"},
                {"PUT", "/v1/admin/domains/checklist/pg_site_url", "{}"}, {"DELETE", "/v1/admin/domains/nowhere.example", null},
                {"POST", "/v1/admin/app-links/verify", "{\"android_cert_sha256\":[\"AA:BB\"],\"apple_team_id\":null}"},
                {"POST", "/v1/admin/app-links/verify", "{\"android_cert_sha256\":[],\"apple_team_id\":\"short\"}"},
                {"POST", "/v1/admin/app-links/verify", "{\"android_cert_sha256\":[\"" + "ef:".repeat(31) + "ef\"],\"apple_team_id\":\"ZYXWV98765\"}"},
                {"POST", "/v1/admin/app-links/verify", "{\"android_cert_sha256\":[],\"android_packages\":[\"not an id\"]}"},
                {"POST", "/v1/admin/app-links/verify", "{\"android_cert_sha256\":[],\"ios_bundle_ids\":[\"com.shop.customer\"],\"apple_team_id\":\"ZYXWV98765\"}"},
                {"POST", "/v1/admin/app-links/verify", "{}"}, {"POST", "/v1/admin/app-links/verify", "{\"android_cert_sha256\":\"x\"}"},
                {"PUT", "/v1/admin/app-links", "{\"android_cert_sha256\":[\"AA:BB\"],\"apple_team_id\":null}"},
                {"PUT", "/v1/admin/app-links", "{\"android_cert_sha256\":[],\"android_packages\":[\"not an id\"]}"},
                {"POST", "/v1/admin/campaigns/preview", "{\"audience\":[]}"}, {"POST", "/v1/admin/campaigns/preview", "{\"audience\":[{\"kind\":\"nope\"}]}"},
                {"POST", "/v1/admin/campaigns/preview", "{}"}, {"POST", "/v1/admin/campaigns/preview", "{\"audience\":[{\"locale\":\"en\"}]}"},
                {"POST", "/v1/admin/campaigns/test", "{\"phone\":\"12\",\"body\":\"x\",\"optout_number\":\"080-123-4567\"}"},
                {"POST", "/v1/admin/campaigns/test", "{\"phone\":\"010-9999-0000\",\"body\":\"x\",\"optout_number\":\"bad\"}"},
                {"POST", "/v1/admin/campaigns/test", "{\"phone\":\"010-9999-0000\",\"body\":\"x\",\"optout_number\":\"080-123-4567\"}"},
                {"POST", "/v1/admin/campaigns/" + NIL + "/schedule", "{\"at\":null}"}, {"POST", "/v1/admin/campaigns/" + NIL + "/cancel", null},
                {"POST", "/v1/admin/campaigns/x/cancel", null},
                {"POST", "/v1/admin/team-members/" + NIL + "/approve", null}, {"POST", "/v1/admin/team-members/x/approve", null},
                {"PUT", "/v1/admin/service-groups/nope", "{\"title\":{\"ko\":\"a\",\"en\":\"b\"},\"sort_order\":1,\"active\":true,\"icon\":\"x\",\"services\":[\"bathroom\"],\"config\":{}}"},
                {"PUT", "/v1/admin/service-groups/living", "{\"title\":{\"ko\":\"a\",\"en\":\"b\"},\"sort_order\":-1,\"active\":true,\"icon\":\"x\",\"services\":[\"bathroom\"],\"config\":{}}"},
                {"PUT", "/v1/admin/service-groups/living", "{\"title\":{\"ko\":\"a\",\"en\":\"b\"},\"sort_order\":1,\"active\":true,\"icon\":\"x\",\"services\":[\"bathroom\",\"nope\"],\"config\":{}}"},
                {"PUT", "/v1/admin/service-groups/living", "{\"title\":{\"ko\":\"a\",\"en\":\"b\"},\"sort_order\":1,\"active\":true,\"icon\":\"x\",\"services\":[\"bathroom\"]}"},
                {"PUT", "/v1/admin/service-groups/living", "{\"title\":{\"ko\":\"a\"},\"sort_order\":1,\"active\":true,\"icon\":\"x\",\"services\":[]}"},
                {"PUT", "/v1/admin/service-groups/living", "{\"title\":{\"ko\":\"a\",\"en\":\"b\"},\"sort_order\":99999999999,\"active\":true,\"icon\":\"x\",\"services\":[\"bathroom\"],\"config\":{}}"},
                {"POST", "/v1/admin/demo/clear", null}};
        for (String[] w : writes) {
            // Uzipsa only: the domain checklist and the app links are the developer's, refused to an admin before the body
            // is read (and the checklist asks the developer for the step-up first); Rust checks the body first.
            boolean developerFirst = w[1].startsWith("/v1/admin/domains/checklist/") || (w[0].equals("PUT") && w[1].equals("/v1/admin/app-links"));
            // Uzipsa only: alert settings and the key-copy confirmation refuse an admin before anything else.
            boolean adminRefused = w[1].equals("/v1/admin/ops/alerts") || w[1].endsWith("/kept");
            if (!developerFirst && !adminRefused) cases.add(new Case(w[0], w[1], w[2], admin[0], admin[1]));
            cases.add(new Case(w[0], w[1], w[2], consultant[0], consultant[1]));
            if (!developerFirst) cases.add(new Case(w[0], w[1], w[2], owner[0], null));
            cases.add(new Case(w[0], w[1], w[2], null, null));
        }
        for (String[] w : writes) {
            if (!w[1].endsWith("/demo/clear")) cases.add(new Case(w[0], w[1], w[2], owner[0], owner[1]));
        }
        // The public ingest routes: refusals, then accepted batches (the next reads see both servers' rows).
        String anon = UUID.randomUUID().toString();
        for (String b : List.of("{}", "[]", "{\"anon_id\":\"x\",\"events\":[]}", "{\"anon_id\":\"" + anon + "\",\"events\":[{\"name\":\"nope\"}]}",
                "{\"anon_id\":\"" + anon + "\",\"events\":[{\"name\":\"app_open\",\"platform\":\"linux\"}]}",
                "{\"anon_id\":\"" + anon + "\",\"events\":[{\"name\":\"app_open\",\"platform\":\"android\"}]}",
                "{\"anon_id\":\"" + anon + "\",\"events\":[]}")) {
            cases.add(new Case("POST", "/v1/events", b, null, null));
        }
        for (String b : List.of("{}", "[]", "{\"app\":\"customer\",\"message\":\"\"}",
                "{\"app\":\"customer\",\"version\":\"1.0.0\",\"platform\":\"android\",\"message\":\"boom 010-1234-5678 a@b.co\",\"stack\":\"at x\"}",
                "{\"app\":\"nope\",\"message\":\"x\"}")) {
            cases.add(new Case("POST", "/v1/client-errors", b, null, null));
        }
        cases.add(new Case("GET", "/v1/admin/client-errors", null, admin[0], admin[1]));
        cases.add(new Case("GET", "/v1/admin/analytics/funnel?days=30", null, admin[0], admin[1]));
        return cases.stream().map(c -> DynamicTest.dynamicTest(c.toString(), () -> same(c, ref)));
    }

    /**
     * The status page: the same checks, integrations, figures and version (the api crate's version, CARGO_PKG_VERSION in
     * Rust, the -PrustBackend Cargo.toml's in Java). Each process's own disk reading, job list, uptime and pool counts differ.
     */
    @Test
    void opsStatusAnswersAlike() {
        Target ref = ref();
        String[] admin = signIn("admin", false);
        JsonNode a = body(Target.underTest(), admin);
        JsonNode b = body(ref, admin);
        assertEquals(stable(b).toString(), stable(a).toString());
    }

    private static JsonNode body(Target t, String[] who) {
        Target.Response r = t.send("GET", "/v1/admin/ops/status", null, "authorization", "Bearer " + who[0]);
        assertEquals(200, r.status(), r.text());
        return Common.JSON.readTree(r.body());
    }

    private static JsonNode stable(JsonNode status) {
        ObjectNode o = (ObjectNode) status.deepCopy();
        for (String k : List.of("jobs", "disk", "uptime_secs")) o.remove(k);
        if (o.get("db") instanceof ObjectNode db) {
            db.remove("pool_idle");
            db.remove("pool_open");
            db.remove("latency_ms"); // a measured round trip: 0 or 1 ms on either server
        }
        for (JsonNode c : o.withArray("checks")) {
            if (List.of("disk", "db").contains(c.path("key").asString(null))) ((ObjectNode) c).remove("value"); // db: the same latency
        }
        return o;
    }

    private static void same(Case c, Target ref) {
        Target.Response a = send(Target.underTest(), c);
        Target.Response b = send(ref, c);
        assertEquals(b.status(), a.status(), "status: " + b.text() + " vs " + a.text());
        Map<String, List<String>> ha = headers(a);
        Map<String, List<String>> hb = headers(b);
        if (Target.knownConnectionClose(a, b)) {
            ha.remove("connection");
            hb.remove("connection");
        }
        String na = normalised(a);
        if (a.status() == 200 && c.path().startsWith("/v1/admin/domains")) {
            assertEquals(1, WORK_HOST_ITEM.matcher(na).results().count(), "one work_host_dns item: " + na);
            na = WORK_HOST_ITEM.matcher(na).replaceFirst("");
            ha.remove("content-length"); // follows from the body bytes, compared below
            hb.remove("content-length");
        }
        assertEquals(hb, ha, "headers");
        assertEquals(normalised(b), na, "body");
    }

    private static Target.Response send(Target t, Case c) {
        List<String> h = new ArrayList<>();
        if (c.token() != null) h.addAll(List.of("authorization", "Bearer " + c.token()));
        if (c.stepup() != null) h.addAll(List.of("x-step-up", c.stepup()));
        if (c.body() != null) h.addAll(List.of("content-type", "application/json"));
        return t.send(c.method(), c.path(), c.body(), Common.freshStepups(h.toArray(String[]::new)));
    }

    private static String normalised(Target.Response r) {
        String id = r.header("x-request-id");
        return id == null ? r.text() : r.text().replace(id, "<request-id>");
    }

    private static Map<String, List<String>> headers(Target.Response r) {
        Map<String, List<String>> out = new TreeMap<>();
        for (String h : HEADERS) if (r.headers().containsKey(h)) out.put(h, r.headers().get(h));
        return out;
    }
}
