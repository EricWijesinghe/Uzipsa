package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/app_links.rs — env fallback, owner-saved values beating env, validation, the dry run and who may save.
 * The server runs with the env values: ANDROID_CERT_SHA256 = CONTRACT_ANDROID_CERT and APPLE_TEAM_ID =
 * CONTRACT_APPLE_TEAM (the Rust test's env_app).
 */
class AppLinksContractTest extends OpsConsoleSuite {
    private static final String SAVED_CERT = "EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF:EF";
    private static final String SAVED_TEAM = "ZYXWV98765";
    private String envCert;
    private String envTeam;

    @BeforeEach
    void envValues() {
        envCert = env("CONTRACT_ANDROID_CERT");
        envTeam = env("CONTRACT_APPLE_TEAM");
        assumeTrue(envCert != null && envTeam != null, "CONTRACT_ANDROID_CERT and CONTRACT_APPLE_TEAM not set");
    }

    private Common.Res wellKnown(String path) { return call(app, "GET", path, null, null); }

    private Common.Res ownerPut(String owner, Object body) {
        return Common.callOwner(app, "PUT", "/v1/admin/app-links", owner, stepupOf(owner), body);
    }

    private static Map<String, Object> links(List<String> certs, String team) {
        Map<String, Object> m = new HashMap<>();
        m.put("android_cert_sha256", certs);
        m.put("apple_team_id", team);
        return m;
    }

    @Test
    void envValuesServeBothFilesUntilTheOwnerSaves() {
        Common.Res android = wellKnown("/.well-known/assetlinks.json");
        assertEquals(200, android.status());
        assertEquals(List.of(envCert), Common.JSON.convertValue(android.body().path(0).path("target").path("sha256_cert_fingerprints"), List.class));
        Common.Res aasa = wellKnown("/.well-known/apple-app-site-association");
        assertEquals(200, aasa.status());
        assertEquals(envTeam + ".kr.co.dahae.customer", aasa.body().path("webcredentials").path("apps").path(0).asString(null));
        Common.Res status = call(app, "GET", "/v1/admin/app-links", staff("staff_admin"), null);
        assertEquals(200, status.status());
        assertEquals("environment", status.str("source"));
    }

    @Test
    void savedValuesReplaceTheEnvValues() {
        String o = owner();
        Common.Res saved = ownerPut(o, links(List.of(SAVED_CERT.toLowerCase(Locale.ROOT)), SAVED_TEAM));
        assertEquals(200, saved.status(), saved.toString());
        assertEquals("database", saved.str("source"));
        assertEquals(SAVED_CERT, wellKnown("/.well-known/assetlinks.json").body().path(0).path("target").path("sha256_cert_fingerprints").path(0).asString(null));
        assertEquals(SAVED_TEAM + ".kr.co.dahae.partner",
                wellKnown("/.well-known/apple-app-site-association").body().path("webcredentials").path("apps").path(1).asString(null));
    }

    @Test
    void clearingTheValuesTurnsBothFilesOff() {
        assertEquals(200, ownerPut(owner(), links(List.of(), null)).status());
        assertEquals(404, wellKnown("/.well-known/assetlinks.json").status());
        assertEquals(404, wellKnown("/.well-known/apple-app-site-association").status());
    }

    @Test
    void badValuesAreRefusedAndTheEnvValuesStay() {
        String o = owner();
        assertEquals(400, ownerPut(o, links(List.of("AA:BB"), null)).status());
        assertEquals(400, ownerPut(o, links(List.of(), "short")).status());
        assertEquals(envTeam + ".kr.co.dahae.customer",
                wellKnown("/.well-known/apple-app-site-association").body().path("webcredentials").path("apps").path(0).asString(null));
        assertEquals(0L, Common.count("SELECT COUNT(*) FROM settings WHERE key = 'app_links'"));
    }

    /** The Rust test runs without env values (assetlinks then 404s); here the env file stays as it was. */
    @Test
    void verifyShowsTheFilesAndSavesNothing() {
        String before = wellKnown("/.well-known/assetlinks.json").body().toString();
        Common.Res dry = call(app, "POST", "/v1/admin/app-links/verify", staff("staff_admin"), links(List.of(SAVED_CERT), SAVED_TEAM));
        assertEquals(200, dry.status());
        assertEquals("unsaved", dry.str("source"));
        assertTrue(dry.body().path("aasa").path("applinks").isObject());
        assertEquals(before, wellKnown("/.well-known/assetlinks.json").body().toString());
        assertEquals(0L, Common.count("SELECT COUNT(*) FROM settings WHERE key = 'app_links'"));
    }

    @Test
    void onlyTheOwnerWithAStepUpMaySaveAndASaveIsAudited() {
        Map<String, Object> body = links(List.of(SAVED_CERT), null);
        body.put("android_packages", List.of("com.evil.app"));
        assertEquals(403, call(app, "PUT", "/v1/admin/app-links", staff("staff_consultant"), body).status(), "consultant");
        assertEquals(403, call(app, "PUT", "/v1/admin/app-links", staff("staff_admin"), body).status(), "admin who is not the owner");
        String o = owner();
        Common.Res err = Common.callOwner(app, "PUT", "/v1/admin/app-links", o, null, body);
        assertEquals("403 stepup_required", err.status() + " " + err.code(), err.toString());
        assertEquals(0L, Common.count("SELECT COUNT(*) FROM settings WHERE key = 'app_links'"), "nothing saved without the step-up");
        assertEquals(200, ownerPut(o, body).status());
        assertEquals(1L, Common.count("SELECT COUNT(*) FROM audit_log WHERE action = 'app_links.update'"));
    }

    @Test
    void savedAppIdsReplaceTheBuiltInOnesInBothFiles() {
        String o = owner();
        Map<String, Object> body = links(List.of(SAVED_CERT), SAVED_TEAM);
        body.put("android_packages", List.of("com.shop.customer", "com.shop.partner"));
        body.put("ios_bundle_ids", List.of("com.shop.customer"));
        Common.Res saved = ownerPut(o, body);
        assertEquals(200, saved.status(), saved.toString());
        assertEquals("[\"com.shop.customer\",\"com.shop.partner\"]", saved.body().path("android_packages").toString());
        JsonNode android = wellKnown("/.well-known/assetlinks.json").body();
        assertEquals("com.shop.customer", android.path(0).path("target").path("package_name").asString(null));
        assertEquals("com.shop.partner", android.path(1).path("target").path("package_name").asString(null));
        JsonNode aasa = wellKnown("/.well-known/apple-app-site-association").body();
        assertEquals("[\"" + SAVED_TEAM + ".com.shop.customer\"]", aasa.path("webcredentials").path("apps").toString());
        assertEquals(aasa.path("webcredentials").path("apps"), aasa.path("applinks").path("details").path(0).path("appIDs"));
        Map<String, Object> bad = new HashMap<>(Map.of("android_cert_sha256", List.of(), "android_packages", List.of("not an id")));
        assertEquals(400, ownerPut(o, bad).status());
    }

    @Test
    void aRowSavedBeforeTheIdListsExistedStillReads() {
        Common.exec("INSERT INTO settings (key, value) VALUES ('app_links', CAST($1 AS jsonb))",
                "{\"android_cert_sha256\":[\"" + SAVED_CERT + "\"],\"apple_team_id\":null}");
        Common.Res android = wellKnown("/.well-known/assetlinks.json");
        assertEquals(200, android.status());
        assertEquals("kr.co.dahae.customer", android.body().path(0).path("target").path("package_name").asString(null));
    }
}
