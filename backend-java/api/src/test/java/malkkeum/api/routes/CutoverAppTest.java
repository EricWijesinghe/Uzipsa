package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.Automation;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * M7.5 over HTTP: the flip refuses until announce, freeze, a committed run after the freeze and the owner's sign-off of
 * that run; the settings screen cannot turn a cutover switch on; the old-domain 301 is served only after the flip with
 * the switch on.
 */
class CutoverAppTest {
    private static final String STEP = "x-step-up";
    private static final String SRC = "counselor";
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
        app.db.sql("DELETE FROM cutover_steps").update();
        app.db.sql("DELETE FROM settings WHERE key LIKE 'reg.feature.cutover.%' OR key = 'cutover_redirects'").update();
        Features.set(app.db, Features.CUTOVER_TOOLS, false);
        CutoverRoutes.invalidate();
    }

    private static Staff developer() {
        Staff dev = app.staff("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", dev.id()).update();
        return dev;
    }

    private static Res dev(Staff d, String method, String path, Object body) throws Exception {
        return app.call(method, path, d.token(), body, STEP, d.stepup());
    }

    /** A committed import run of the counselor program, as the importer leaves it. */
    private static UUID committedRun(Staff by) {
        UUID id = UUID.randomUUID();
        Sql.on(app.db, "INSERT INTO import_batches (id, source, dump_sha256, state, report_hash, created_by, committed_at) VALUES ($1, $2, $3, 'committed', $4, $5, clock_timestamp())",
                id, SRC, "a".repeat(64), "hash-" + id, by.id()).update();
        return id;
    }

    @Test
    void theFlipWaitsForTheChecklistAndTheSignOff() throws Exception {
        Staff d = developer();
        Staff owner = app.staff("admin");
        String flip = "/v1/admin/cutover/" + SRC + "/flip";
        assertEquals("cutover_not_announced", dev(d, "POST", flip, null).code());
        assertEquals(200, dev(d, "PUT", "/v1/admin/cutover/" + SRC + "/steps/announce", Json.obj("done", true)).status());
        UUID early = committedRun(d);
        assertEquals("cutover_not_frozen", dev(d, "POST", flip, null).code());
        assertEquals(200, dev(d, "PUT", "/v1/admin/cutover/" + SRC + "/steps/freeze", Json.obj("done", true)).status());
        assertEquals("cutover_no_import_after_freeze", dev(d, "POST", flip, null).code(), "the run before the freeze is not final");

        UUID run = committedRun(d);
        String sign = "/v1/admin/cutover/" + SRC + "/sign-off";
        assertEquals(404, app.call("POST", sign, owner.token(), Json.obj("batch_id", run.toString(), "report_hash", "hash-" + run), STEP, owner.stepup()).status(),
                "switch off: the owner's screen is not there yet");
        Features.set(app.db, Features.CUTOVER_TOOLS, true);
        assertEquals("cutover_not_latest_import",
                app.call("POST", sign, owner.token(), Json.obj("batch_id", early.toString(), "report_hash", "hash-" + early), STEP, owner.stepup()).code());
        assertEquals("import_report_hash_mismatch",
                app.call("POST", sign, owner.token(), Json.obj("batch_id", run.toString(), "report_hash", "other"), STEP, owner.stepup()).code());
        assertEquals(403, app.call("POST", sign, owner.token(), Json.obj("batch_id", run.toString(), "report_hash", "hash-" + run)).status(), "needs a step-up");
        assertEquals("cutover_not_signed_off", dev(d, "POST", flip, null).code());
        Res signed = app.call("POST", sign, owner.token(), Json.obj("batch_id", run.toString(), "report_hash", "hash-" + run), STEP, owner.stepup());
        assertEquals(200, signed.status(), signed.toString());
        assertEquals(1L, app.count("SELECT count(*) FROM audit_log WHERE action = 'cutover.sign_off' AND actor_id = $1", owner.id()), "the sign-off is an audit row");

        UUID later = committedRun(d);
        assertEquals("cutover_not_signed_off", dev(d, "POST", flip, null).code(), "a newer run voids the sign-off");
        app.call("POST", sign, owner.token(), Json.obj("batch_id", later.toString(), "report_hash", "hash-" + later), STEP, owner.stepup());

        Res put = dev(d, "PUT", "/v1/admin/settings/cutover", Json.obj("values", Json.obj(Automation.cutoverKey(SRC), true)));
        assertEquals("cutover_use_checklist", put.code(), "the settings screen never turns a cutover on");
        Res on = dev(d, "POST", flip, null);
        assertEquals(200, on.status(), on.toString());
        assertEquals(true, CutoverRoutes.flagOn(app.db, Automation.cutoverKey(SRC)));
        assertEquals(200, dev(d, "PUT", "/v1/admin/settings/cutover", Json.obj("values", Json.obj(Automation.cutoverKey(SRC), true))).status(),
                "an unchanged on in a group save passes");
        assertEquals(200, dev(d, "PUT", "/v1/admin/settings/cutover", Json.obj("values", Json.obj(Automation.cutoverKey(SRC), false))).status(),
                "off stays open as the kill switch");
    }

    @Test
    void oldDomainsRedirectOnlyAfterTheirFlip() throws Exception {
        Staff d = developer();
        Object list = Json.obj("redirects", List.of(Json.obj("host", "counselor-old.example", "source", SRC, "target", "/o/start")));
        Res saved = dev(d, "PUT", "/v1/admin/cutover/redirects", list);
        assertEquals(200, saved.status(), saved.toString());
        assertEquals("off", ((java.util.Map<?, ?>) ((List<?>) saved.at("redirects")).get(0)).get("state"));
        assertEquals(204, app.call("GET", "/internal/old-domain", null, null, "X-Forwarded-Host", "counselor-old.example").status());

        Features.set(app.db, Features.CUTOVER_TOOLS, true);
        Sql.on(app.db, "INSERT INTO cutover_steps (source, flipped_at) VALUES ($1, now())", SRC).update();
        CutoverRoutes.invalidate();
        assertEquals(204, app.call("GET", "/internal/old-domain", null, null, "X-Forwarded-Host", "counselor-old.example").status(), "switch of the system still off");
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ($1, 'true'::jsonb)", "reg." + Automation.cutoverKey(SRC)).update();
        CutoverRoutes.invalidate();
        Res moved = app.call("GET", "/internal/old-domain", null, null, "X-Forwarded-Host", "www.counselor-old.example");
        assertEquals(301, moved.status());
        assertTrue(moved.headers().get("location").get(0).endsWith("/o/start"), moved.headers().toString());
        assertEquals(204, app.call("GET", "/internal/old-domain", null, null, "X-Forwarded-Host", "someone-else.example").status());
        assertEquals(200, app.call("GET", "/internal/tls-ask?domain=counselor-old.example", null, null).status(), "a live old domain gets its certificate");
        assertEquals(200, dev(d, "PUT", "/v1/admin/settings/cutover", Json.obj("values", Json.obj(Automation.cutoverKey(SRC), false))).status());
        assertEquals(204, app.call("GET", "/internal/old-domain", null, null, "X-Forwarded-Host", "counselor-old.example").status(), "the kill switch stops the 301 at once");

        assertEquals("cutover_redirect_host", dev(d, "PUT", "/v1/admin/cutover/redirects",
                Json.obj("redirects", List.of(Json.obj("host", "BAD", "source", SRC, "target", "/")))).code());
    }
}
