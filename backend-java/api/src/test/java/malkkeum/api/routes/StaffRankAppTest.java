package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The staff list and 내 계정 carry each account's rank from the server, so the console labels the developer (the owner
 * row) as the developer and never as owner or admin; the stored role and owner flag stay as they are.
 */
class StaffRankAppTest {
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    @AfterEach
    void reset() {
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
    }

    private static Staff developer() {
        Staff d = app.staff("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", d.id()).update();
        return d;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> row(Res list, UUID id) {
        return ((List<Map<String, Object>>) list.body()).stream().filter(r -> id.toString().equals(r.get("id"))).findFirst().orElseThrow();
    }

    @Test
    void theStaffListAndMyAccountCarryTheRank() throws Exception {
        Staff dev = developer();
        Staff admin = app.staff("admin");
        Staff consultant = app.staff("consultant");

        Res list = app.call("GET", "/v1/admin/staff", admin.token(), null);
        assertEquals(200, list.status(), list.toString());
        assertEquals("developer", row(list, dev.id()).get("rank"));
        assertEquals("admin", row(list, dev.id()).get("role"), "the stored role is unchanged");
        assertEquals(true, row(list, dev.id()).get("is_owner"), "the owner flag is unchanged");
        assertEquals("admin", row(list, admin.id()).get("rank"));
        assertEquals("staff", row(list, consultant.id()).get("rank"));

        Res mine = app.call("GET", "/v1/admin/me/account", dev.token(), null);
        assertEquals(200, mine.status(), mine.toString());
        assertEquals("developer", mine.at("rank"));
        assertEquals("admin", app.call("GET", "/v1/admin/me/account", admin.token(), null).at("rank"));
    }
}
