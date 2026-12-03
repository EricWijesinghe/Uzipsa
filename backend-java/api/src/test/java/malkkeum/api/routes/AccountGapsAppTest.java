package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import malkkeum.api.security.Passwords;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Design v1.9 account gaps: k01a the reset link by SMS (switch password_link), x02b 계정 삭제 and k08e 샘플 데이터 지우기
 * for admins. Each refuses a consultant.
 */
class AccountGapsAppTest {
    private static final String OLD_PASSWORD = "old-password-2026";
    private static final String NEW_PASSWORD = "brand-new-password-2026";
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            Features.set(app.db, Features.PASSWORD_LINK, false);
            app.close();
        }
    }

    /** A consultant with a password and a phone; returns {id, email}. */
    private static Object[] consultant() {
        Staff s = app.staff("consultant");
        String phone = "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L);
        Sql.on(app.db, "UPDATE staff SET password_hash = $2, phone = $3 WHERE id = $1", s.id(), Passwords.hashPassword(OLD_PASSWORD), phone).update();
        return new Object[] {s.id(), Sql.on(app.db, "SELECT email FROM staff WHERE id = $1", s.id()).query(String.class).single()};
    }

    private static long links(UUID staff) { return app.count("SELECT count(*) FROM staff_password_links WHERE staff_id = $1", staff); }

    /** A live link for {@code staff} whose token the test knows (the real one only travels by SMS). */
    private static String link(UUID staff, long minutes) {
        String token = "t-" + UUID.randomUUID();
        Sql.on(app.db, "INSERT INTO staff_password_links (staff_id, token_hash, expires_at) VALUES ($1, $2, $3)", staff,
                app.bean(PasswordLinkRoutes.class).tokenHash(token), OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(minutes)).update();
        return token;
    }

    @Test
    void aResetLinkAnswersTheSameForAnyEmailAndGoesOnlyToALiveAccountOncePerMinute() throws Exception {
        Features.set(app.db, Features.PASSWORD_LINK, false);
        assertEquals(404, app.call("POST", "/v1/auth/staff/password-link", null, Map.of("email", "x@example.com")).status(), "off: no such route");
        Features.set(app.db, Features.PASSWORD_LINK, true);
        Object[] c = consultant();
        UUID id = (UUID) c[0];
        Res known = app.call("POST", "/v1/auth/staff/password-link", null, Map.of("email", ((String) c[1]).toUpperCase()));
        Res unknown = app.call("POST", "/v1/auth/staff/password-link", null, Map.of("email", "nobody-" + UUID.randomUUID() + "@example.com"));
        assertEquals(200, known.status(), known.toString());
        assertEquals(known.toString(), unknown.toString(), "an unknown email gets the same answer");
        assertEquals(1, links(id));
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'staff.password_link_sent' AND target = $1", id.toString()));
        // Inside the minute: still 200, nothing new sent.
        assertEquals(200, app.call("POST", "/v1/auth/staff/password-link", null, Map.of("email", c[1])).status());
        assertEquals(1, links(id));
        assertEquals(400, app.call("POST", "/v1/auth/staff/password-link", null, Map.of("email", "not-an-email")).status());
        // A switched-off account gets nothing.
        Object[] off = consultant();
        Sql.on(app.db, "UPDATE staff SET active = FALSE WHERE id = $1", off[0]).update();
        assertEquals(200, app.call("POST", "/v1/auth/staff/password-link", null, Map.of("email", off[1])).status());
        assertEquals(0, links((UUID) off[0]));
    }

    @Test
    void aLinkSetsThePasswordOnceAndEndsTheSessionsButAnExpiredOneDoesNot() throws Exception {
        Features.set(app.db, Features.PASSWORD_LINK, true);
        UUID id = (UUID) consultant()[0];
        String token = link(id, 30);
        Res weak = app.call("POST", "/v1/auth/staff/password-link/redeem", null, Map.of("token", token, "password", "short"));
        assertEquals(List.of(400, "weak_password"), List.of(weak.status(), weak.code()), weak.toString());
        int epoch = Sql.on(app.db, "SELECT session_epoch FROM staff WHERE id = $1", id).query(Integer.class).single();
        Res ok = app.call("POST", "/v1/auth/staff/password-link/redeem", null, Map.of("token", token, "password", NEW_PASSWORD));
        assertEquals(200, ok.status(), ok.toString());
        String hash = Sql.on(app.db, "SELECT password_hash FROM staff WHERE id = $1", id).query(String.class).single();
        assertTrue(Passwords.verifyPassword(NEW_PASSWORD, hash));
        assertTrue(Sql.on(app.db, "SELECT session_epoch FROM staff WHERE id = $1", id).query(Integer.class).single() > epoch, "every session ends");
        Res again = app.call("POST", "/v1/auth/staff/password-link/redeem", null, Map.of("token", token, "password", "another-password-2026"));
        assertEquals(List.of(400, "link_invalid"), List.of(again.status(), again.code()), "a link works once");
        Res late = app.call("POST", "/v1/auth/staff/password-link/redeem", null, Map.of("token", link(id, -1), "password", "another-password-2026"));
        assertEquals(List.of(400, "link_invalid"), List.of(late.status(), late.code()), "an expired link sets nothing");
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'staff.password_link_redeemed' AND target = $1", id.toString()));
    }

    @Test
    void anAdminDeletesAConsultantWithAStepUpButNeverAnotherAdminAndAConsultantDeletesNobody() throws Exception {
        Staff admin = app.staff("admin");
        Object[] c = consultant();
        UUID id = (UUID) c[0];
        String path = "/v1/admin/staff/" + id;
        assertEquals(403, app.call("DELETE", path, app.staffToken("consultant"), null).status(), "a consultant is refused");
        assertEquals("stepup_required", app.call("DELETE", path, admin.token(), null).code());
        Res done = app.call("DELETE", path, admin.token(), null, "x-step-up", admin.stepup());
        assertEquals(200, done.status(), done.toString());
        Object[] row = Sql.on(app.db, "SELECT active, deleted_at IS NOT NULL, email, phone FROM staff WHERE id = $1", id)
                .query((rs, n) -> new Object[] {rs.getBoolean(1), rs.getBoolean(2), rs.getString(3), rs.getString(4)}).single();
        assertEquals(List.of(false, true), List.of(row[0], row[1]));
        assertFalse(row[2].equals(c[1]), "the email is free for a new account");
        assertEquals(null, row[3]);
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'staff.delete' AND target = $1", id.toString()));
        Res list = app.call("GET", "/v1/admin/staff", admin.token(), null);
        assertFalse(list.toString().contains(id.toString()), "gone from the staff list");
        assertEquals(404, app.call("DELETE", path, admin.token(), null, "x-step-up", admin.stepup()).status(), "deleted once");
        assertEquals(409, app.call("POST", path + "/active", admin.token(), Map.of("active", true)).status(), "a deleted account never comes back");
        assertFalse(Sql.on(app.db, "SELECT active FROM staff WHERE id = $1", id).query(Boolean.class).single());
        Staff other = app.staff("admin");
        assertEquals(403, app.call("DELETE", "/v1/admin/staff/" + other.id(), admin.token(), null, "x-step-up", admin.stepup()).status(),
                "an admin is the developer's");
        assertEquals(400, app.call("DELETE", "/v1/admin/staff/" + admin.id(), admin.token(), null, "x-step-up", admin.stepup()).status(), "never oneself");
    }

    @Test
    void anAdminClearsOnlyTheSampleRowsAfterConfirmingWithAStepUp() throws Exception {
        UUID sample = Sql.on(app.db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L))
                .query(UUID.class).single();
        Sql.on(app.db, "INSERT INTO demo_rows (tbl, row_key) VALUES ('users', $1)", sample.toString()).update();
        UUID real = app.customer().id();
        Staff admin = app.staff("admin");
        assertEquals(403, app.call("GET", "/v1/admin/sample-data", app.staffToken("consultant"), null).status());
        assertEquals(403, app.call("POST", "/v1/admin/sample-data/clear", app.staffToken("consultant"), Map.of("confirm", true)).status());
        Res count = app.call("GET", "/v1/admin/sample-data", admin.token(), null);
        assertTrue(((Number) count.at("count")).longValue() >= 1, count.toString());
        assertEquals(400, app.call("POST", "/v1/admin/sample-data/clear", admin.token(), Map.of("confirm", false), "x-step-up", admin.stepup()).status());
        assertEquals("stepup_required", app.call("POST", "/v1/admin/sample-data/clear", admin.token(), Map.of("confirm", true)).code());
        Res cleared = app.call("POST", "/v1/admin/sample-data/clear", admin.token(), Map.of("confirm", true), "x-step-up", admin.stepup());
        assertEquals(200, cleared.status(), cleared.toString());
        assertEquals(0, app.count("SELECT count(*) FROM users WHERE id = $1", sample), "the sample customer is gone");
        assertEquals(1, app.count("SELECT count(*) FROM users WHERE id = $1", real), "a real customer stays");
        assertEquals(0L, ((Number) app.call("GET", "/v1/admin/sample-data", admin.token(), null).at("count")).longValue());
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'demo.clear' AND actor_id = $1", admin.id()));
    }
}
