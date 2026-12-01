package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.RouteRanksTest;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Rank;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The route rank table over HTTP: every route ranked TEAM or above answers 403 to each lower rank (customer, team
 * leader, worker, consultant, admin) and 401 without a token. Every switch is on so no route hides behind a 404, and path
 * values are random ids, so a refusal never depends on a row.
 */
class RouteRanksAppTest {
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        for (String f : Features.NAMES) Features.set(app.db, f, true);
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            for (String f : Features.NAMES) Features.set(app.db, f, false);
            app.close();
        }
    }

    private static String token(UUID id, Auth.Role role) {
        return Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), id, role);
    }

    private static UUID pro(String kind) {
        return Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, $2, 'verified') RETURNING id",
                "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L), kind).query(UUID.class).single();
    }

    private static UUID worker() {
        UUID pool = Sql.on(app.db, "SELECT id FROM pros WHERE kind = 'pool'").query(UUID.class).optional().orElseGet(() -> pro("pool"));
        return Sql.on(app.db, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, 'w', $2, 'member', 'active') RETURNING id",
                pool, "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L)).query(UUID.class).single();
    }

    /** One live caller per rank below the developer, named for the failure message. */
    private static Map<String, Map.Entry<Rank, String>> callers() {
        Map<String, Map.Entry<Rank, String>> out = new LinkedHashMap<>();
        out.put("customer", Map.entry(Rank.CUSTOMER, app.customer().token()));
        out.put("team leader", Map.entry(Rank.TEAM, token(pro("crew"), Auth.Role.PRO)));
        out.put("worker", Map.entry(Rank.TEAM, token(worker(), Auth.Role.MEMBER)));
        out.put("consultant", Map.entry(Rank.STAFF, app.staffToken("consultant")));
        out.put("admin", Map.entry(Rank.ADMIN, app.staffToken("admin")));
        return out;
    }

    private static Res send(String method, String path, String token) throws Exception {
        boolean noBody = method.equals("GET") || method.equals("DELETE");
        return app.call(method, path, token, noBody ? null : "{}");
    }

    @Test
    void everyLowerRankIsRefusedOnEveryRankedRoute() throws Exception {
        Map<String, Map.Entry<Rank, String>> callers = callers();
        List<String> wrong = new ArrayList<>();
        int checked = 0;
        for (Map.Entry<String, String> e : RouteRanksTest.table().entrySet()) {
            if (e.getValue().equals("PUBLIC")) continue;
            String method = e.getKey().substring(0, e.getKey().indexOf(' '));
            String path = e.getKey().substring(method.length() + 1).replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
            Res anon = send(method, path, null);
            if (anon.status() != 401) wrong.add("anonymous " + e.getKey() + " -> " + anon);
            Rank min = Rank.valueOf(e.getValue());
            if (min == Rank.CUSTOMER) continue;
            for (Map.Entry<String, Map.Entry<Rank, String>> c : callers.entrySet()) {
                if (!min.outranks(c.getValue().getKey())) continue;
                Res r = send(method, path, c.getValue().getValue());
                checked++;
                if (r.status() != 403) wrong.add(c.getKey() + " " + e.getKey() + " (" + min + ") -> " + r);
            }
        }
        assertTrue(checked > 500, "refusals checked: " + checked);
        assertEquals(List.of(), wrong);
    }
}
