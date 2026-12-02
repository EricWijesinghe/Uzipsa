package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.StaleAccounts;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * M10.5 access governance over HTTP: the switch (off: 404 but for the developer), review rows strictly below the
 * caller, the CSV behind a recent step-up, the stale preview as the switch's self-test, the stale job's dry run against
 * the real one (never the developer, admins only when allowed, back on through /active), and the autofill well-known files.
 */
class AccessReviewAppTest {
    private static final String STEP = "x-step-up";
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
        Features.set(app.db, Features.ACCESS_REVIEW, false);
        Features.set(app.db, Features.AUTOFILL_LINKS, false);
        app.db.sql("DELETE FROM settings WHERE key IN ('reg.stale_account_days', 'reg.stale_includes_admins', 'app_links', 'console_app_keys')").update();
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
    }

    /** A staff row that can sign in (a password hash), as the job only looks at those. */
    private static Staff account(String role) {
        Staff s = app.staff(role);
        Sql.on(app.db, "UPDATE staff SET password_hash = 'x', last_login_at = now() WHERE id = $1", s.id()).update();
        return s;
    }

    private static Staff developer() {
        Staff d = account("admin");
        // Another test class on this database may have left its owner; only one row may hold the flag.
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", d.id()).update();
        return d;
    }

    private static void idle(UUID id, int days) {
        Sql.on(app.db, "UPDATE staff SET created_at = now() - make_interval(days => $2), last_login_at = now() - make_interval(days => $2) WHERE id = $1", id, days)
                .update();
    }

    private static void setting(String key, Object value) {
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = $2", "reg." + key, Sql.jsonb(value)).update();
    }

    private static boolean active(UUID id) { return Sql.on(app.db, "SELECT active FROM staff WHERE id = $1", id).query(Boolean.class).single(); }

    @SuppressWarnings("unchecked")
    private static List<String> ids(Res r) {
        return ((List<Map<String, Object>>) r.at("accounts")).stream().map(m -> (String) m.get("id")).toList();
    }

    private static StaleAccounts job() { return new StaleAccounts(app.db, app.cfg, app.bean(TransactionTemplate.class)); }

    @Test
    void reviewIsOffButToTheDeveloperAndListsOnlyAccountsBelowTheCaller() throws Exception {
        Staff dev = developer();
        Staff admin = account("admin");
        Staff consultant = account("consultant");
        String path = "/v1/admin/access/review";
        assertEquals(404, app.call("GET", path, admin.token(), null).status(), "switch off");
        assertEquals(403, app.call("GET", path, consultant.token(), null).status(), "below admin stays 403");
        List<String> seen = ids(app.call("GET", path, dev.token(), null));
        assertTrue(seen.contains(admin.id().toString()) && seen.contains(consultant.id().toString()));
        assertFalse(seen.contains(dev.id().toString()), "never the caller's own rank");

        Features.set(app.db, Features.ACCESS_REVIEW, true);
        Res asAdmin = app.call("GET", path, admin.token(), null);
        assertEquals(200, asAdmin.status(), asAdmin.toString());
        List<String> mine = ids(asAdmin);
        assertTrue(mine.contains(consultant.id().toString()));
        assertFalse(mine.contains(admin.id().toString()) || mine.contains(dev.id().toString()), "an admin sees no admin and not the developer");
    }

    @Test
    void theCsvNeedsARecentStepUpAndLeavesAnAuditRow() throws Exception {
        Features.set(app.db, Features.ACCESS_REVIEW, true);
        Staff admin = account("admin");
        Staff consultant = account("consultant");
        assertEquals(403, app.call("GET", "/v1/admin/access/review.csv", admin.token(), null).status(), "no step-up");
        HttpResponse<String> csv = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(app.base + "/v1/admin/access/review.csv"))
                .header("authorization", "Bearer " + admin.token()).header(STEP, admin.stepup()).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, csv.statusCode(), csv.body());
        assertTrue(csv.headers().firstValue("content-type").orElse("").startsWith("text/csv"));
        assertEquals("no-store", csv.headers().firstValue("cache-control").orElse(""));
        assertTrue(csv.body().contains("kind,rank,role,name,email"));
        assertTrue(csv.body().contains(Sql.on(app.db, "SELECT email FROM staff WHERE id = $1", consultant.id()).query(String.class).single()));
        assertTrue(Sql.on(app.db, "SELECT EXISTS (SELECT 1 FROM audit_log WHERE action = 'access.review_export' AND actor_id = $1)", admin.id())
                .query(Boolean.class).single());
    }

    @Test
    void theSwitchWaitsForTheDevelopersPreview() throws Exception {
        Staff dev = developer();
        String put = "/v1/admin/features/" + Features.ACCESS_REVIEW;
        assertEquals("review_selftest_required", app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.stepup()).code());
        Res preview = app.call("GET", "/v1/admin/access/stale-preview?days=30", dev.token(), null);
        assertEquals(200, preview.status(), preview.toString());
        assertEquals(30L, ((Number) preview.at("days")).longValue());
        assertEquals(400, app.call("GET", "/v1/admin/access/stale-preview?days=-1", dev.token(), null).status());
        Res on = app.call("PUT", put, dev.token(), Json.obj("on", true), STEP, dev.stepup());
        assertEquals(200, on.status(), on.toString());
    }

    @Test
    void theStaleJobDryRunChangesNothingAndTheRealOneSparesTheDeveloper() throws Exception {
        Staff dev = developer();
        Staff admin = account("admin");
        Staff consultant = account("consultant");
        Staff fresh = account("consultant");
        for (Staff s : List.of(dev, admin, consultant)) idle(s.id(), 400);
        setting(StaleAccounts.DAYS_KEY, 90L);
        assertTrue(job().pass(false).isEmpty(), "switch off: nothing");

        Features.set(app.db, Features.ACCESS_REVIEW, true);
        List<UUID> dry = job().pass(true).stream().map(StaleAccounts.Stale::id).toList();
        assertTrue(dry.contains(consultant.id()));
        assertFalse(dry.contains(dev.id()) || dry.contains(admin.id()) || dry.contains(fresh.id()), "developer, admins and fresh accounts are kept");
        assertTrue(active(consultant.id()), "a dry run changes nothing");

        // A refreshed session counts as activity, whatever the last sign-in says.
        Staff refreshed = account("consultant");
        idle(refreshed.id(), 400);
        Sql.on(app.db, "INSERT INTO refresh_tokens (token_hash, subject, role, expires_at, family_id) VALUES ($1, $2, 'staff_consultant', now() + interval '1 day', $3)",
                "t-" + UUID.randomUUID(), refreshed.id(), UUID.randomUUID()).update();
        int epoch = Sql.on(app.db, "SELECT session_epoch FROM staff WHERE id = $1", consultant.id()).query(Integer.class).single();
        job().pass(false);
        assertFalse(active(consultant.id()));
        assertEquals("stale", Sql.on(app.db, "SELECT disabled_reason FROM staff WHERE id = $1", consultant.id()).query(String.class).single());
        assertTrue(Sql.on(app.db, "SELECT session_epoch FROM staff WHERE id = $1", consultant.id()).query(Integer.class).single() > epoch, "sessions end");
        assertTrue(active(dev.id()) && active(admin.id()) && active(fresh.id()) && active(refreshed.id()));
        assertTrue(Sql.on(app.db, "SELECT EXISTS (SELECT 1 FROM audit_log WHERE action = $1 AND target = $2 AND actor_role = 'system')",
                StaleAccounts.AUDIT, consultant.id().toString()).query(Boolean.class).single());

        setting(StaleAccounts.ADMINS_KEY, true);
        job().pass(false);
        assertFalse(active(admin.id()), "admins once the developer allowed it");
        assertTrue(active(dev.id()), "never the developer");

        Res back = app.call("POST", "/v1/admin/staff/" + consultant.id() + "/active", dev.token(), Json.obj("active", true));
        assertEquals(200, back.status(), back.toString());
        assertTrue(active(consultant.id()));
        assertTrue(Sql.on(app.db, "SELECT disabled_reason IS NULL FROM staff WHERE id = $1", consultant.id()).query(Boolean.class).single(), "the reason is cleared");
    }

    @Test
    void autofillNamesTheAppsInTheWellKnownFiles() throws Exception {
        String fp = String.join(":", java.util.Collections.nCopies(32, "AB"));
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ('app_links', $1) ON CONFLICT (key) DO UPDATE SET value = $1",
                Sql.jsonb(Json.obj("apple_team_id", "ABCDE12345"))).update();
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ('console_app_keys', $1) ON CONFLICT (key) DO UPDATE SET value = $1",
                Sql.jsonb(Json.obj("android_cert_sha256", List.of(fp)))).update();
        Features.set(app.db, Features.NATIVE_PASSKEYS, false);
        assertFalse(app.call("GET", "/.well-known/apple-app-site-association", null, null).toString().contains("kr.co.uzipsa.team"));
        assertEquals(404, app.call("GET", "/.well-known/assetlinks.json", null, null).status(), "no app-links certs, switches off");

        Features.set(app.db, Features.AUTOFILL_LINKS, true);
        Res aasa = app.call("GET", "/.well-known/apple-app-site-association", null, null);
        assertEquals(200, aasa.status(), aasa.toString());
        @SuppressWarnings("unchecked")
        List<String> apps = (List<String>) aasa.at("webcredentials", "apps");
        assertTrue(apps.contains("ABCDE12345.kr.co.uzipsa.console") && apps.contains("ABCDE12345.kr.co.uzipsa.team"), apps.toString());
        Res links = app.call("GET", "/.well-known/assetlinks.json", null, null);
        assertEquals(200, links.status(), links.toString());
        assertTrue(links.toString().contains("delegate_permission/common.get_login_creds") && links.toString().contains("kr.co.uzipsa.admin"));
    }
}
