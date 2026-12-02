package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * M10.4 company vault over HTTP: the switch (off: 404 but for the developer), the share matrix by rank, reveal and copy
 * (step-up for staff, audited without the secret, rate-limited), team logins only, the authenticator code without
 * the seed, documents stored encrypted, deleted items never served, the developer's key rotation rewrapping every
 * item key, and the self-test the switch waits for.
 */
class VaultAppTest {
    private static final String STEP = "x-step-up";
    private static final String SEED = "JBSWY3DPEHPK3PXP";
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
        Features.set(app.db, Features.COMPANY_VAULT, false);
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        app.db.sql("DELETE FROM rate_limits WHERE key LIKE 'vault:%'").update();
    }

    private static Staff developer() {
        Staff d = app.staff("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", d.id()).update();
        return d;
    }

    private static String token(UUID id, Auth.Role role) { return Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), id, role); }

    private static UUID leader() {
        return Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, 'crew', 'verified') RETURNING id",
                "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L)).query(UUID.class).single();
    }

    private static Res call(String method, String path, String token, Object body, String... h) throws Exception { return app.call(method, path, token, body, h); }

    private static String create(Staff by, Map<String, Object> item) throws Exception {
        Res r = call("POST", "/v1/admin/vault/items", by.token(), item);
        assertEquals(201, r.status(), r.toString());
        return (String) r.at("id");
    }

    private static Res share(Staff by, String id, Object... shares) throws Exception {
        java.util.List<Object> list = new java.util.ArrayList<>();
        for (int i = 0; i + 1 < shares.length; i += 2) list.add(Json.obj("scope", shares[i], "ref", shares[i + 1]));
        return call("PUT", "/v1/admin/vault/items/" + id + "/shares", by.token(), Json.obj("shares", list));
    }

    private static Res reveal(Staff by, String id) throws Exception {
        return call("POST", "/v1/staff/vault/items/" + id + "/reveal", by.token(), null, STEP, by.stepup());
    }

    @SuppressWarnings("unchecked")
    private static List<String> ids(Res r) {
        return ((List<Map<String, Object>>) r.at("items")).stream().map(m -> (String) m.get("id")).toList();
    }

    @Test
    void offAnswers404ButToTheDeveloper() throws Exception {
        Staff admin = app.staff("admin");
        Staff dev = developer();
        assertEquals(404, call("GET", "/v1/staff/vault/items", admin.token(), null).status());
        assertEquals(404, call("POST", "/v1/admin/vault/items", admin.token(), Json.obj("kind", "note", "title", "t", "secret", "s")).status());
        assertEquals(200, call("GET", "/v1/staff/vault/items", dev.token(), null).status());
    }

    @Test
    void sharesReachOnlyRanksBelowTheSharer() throws Exception {
        Features.set(app.db, Features.COMPANY_VAULT, true);
        Staff admin = app.staff("admin");
        Staff other = app.staff("admin");
        Staff consultant = app.staff("consultant");
        Staff outsider = app.staff("consultant");
        String id = create(admin, Json.obj("kind", "login", "title", "Wifi", "username", "office", "secret", "pw-1"));
        assertEquals(403, share(admin, id, "role", "admin").status(), "an admin never shares to admins");
        assertEquals(403, share(admin, id, "staff", other.id().toString()).status(), "nor to one admin");
        assertEquals(400, share(admin, id, "role", "owner").status());
        assertEquals(200, share(admin, id, "staff", consultant.id().toString()).status());
        assertTrue(ids(call("GET", "/v1/staff/vault/items", consultant.token(), null)).contains(id));
        assertFalse(ids(call("GET", "/v1/staff/vault/items", outsider.token(), null)).contains(id), "not shared to this consultant");
        assertTrue(ids(call("GET", "/v1/staff/vault/items", other.token(), null)).contains(id), "admins manage the admins' items");
        Staff dev = developer();
        String devItem = create(dev, Json.obj("kind", "note", "title", "Dev", "secret", "d"));
        assertFalse(ids(call("GET", "/v1/staff/vault/items", admin.token(), null)).contains(devItem), "the developer's items need a share");
        assertEquals(403, call("DELETE", "/v1/admin/vault/items/" + devItem, admin.token(), null).status());
        assertEquals(200, share(dev, devItem, "role", "admin").status(), "the developer shares to admins");
        assertTrue(ids(call("GET", "/v1/staff/vault/items", admin.token(), null)).contains(devItem));
        assertEquals(403, call("PUT", "/v1/admin/vault/items/" + id + "/shares", consultant.token(), Json.obj("shares", List.of())).status());
    }

    @Test
    void revealNeedsStepUpIsAuditedWithoutTheSecretAndIsRateLimited() throws Exception {
        Features.set(app.db, Features.COMPANY_VAULT, true);
        Staff admin = app.staff("admin");
        Staff consultant = app.staff("consultant");
        String id = create(admin, Json.obj("kind", "login", "title", "Bank", "secret", "s3cret-value-77"));
        share(admin, id, "role", "staff");
        assertEquals(403, call("POST", "/v1/staff/vault/items/" + id + "/reveal", consultant.token(), null).status(), "no step-up");
        Res r = reveal(consultant, id);
        assertEquals(200, r.status(), r.toString());
        assertEquals("s3cret-value-77", r.at("secret"));
        assertEquals(List.of("no-store"), r.headers().get("cache-control"));
        Res c = call("POST", "/v1/staff/vault/items/" + id + "/copy", consultant.token(), null, STEP, consultant.stepup());
        assertEquals("s3cret-value-77", c.at("secret"));
        List<String> rows = Sql.on(app.db, "SELECT action || ' ' || data::text FROM audit_log WHERE target = $1 ORDER BY id", id).query(String.class).list();
        assertTrue(rows.stream().anyMatch(x -> x.startsWith("vault.reveal")) && rows.stream().anyMatch(x -> x.startsWith("vault.copy")), rows.toString());
        assertFalse(SerdeJson.write(rows).contains("s3cret"), "no audit row carries the secret");
        String stored = Sql.on(app.db, "SELECT secret_ct || dek_wrapped FROM vault_items WHERE id = $1::uuid", id).query(String.class).single();
        assertFalse(stored.contains("s3cret"));
        int status = 200;
        for (int i = 0; i < VaultRoutes.REVEALS_PER_HOUR && status == 200; i++) status = reveal(consultant, id).status();
        assertEquals(429, status, "rate-limited within the hour");
    }

    @Test
    void teamSeeLoginsOnlyAndAuthenticatorItemsGiveTheCodeNeverTheSeed() throws Exception {
        Features.set(app.db, Features.COMPANY_VAULT, true);
        Staff admin = app.staff("admin");
        Staff consultant = app.staff("consultant");
        UUID crew = leader();
        String team = token(crew, Auth.Role.PRO);
        String login = create(admin, Json.obj("kind", "login", "title", "Gate", "secret", "1234#"));
        String note = create(admin, Json.obj("kind", "note", "title", "Memo", "secret", "n"));
        String totp = create(admin, Json.obj("kind", "totp", "title", "Bank OTP", "secret", SEED.toLowerCase()));
        for (String id : List.of(login, note, totp)) share(admin, id, "crew", crew.toString(), "role", "staff");
        assertEquals(List.of(login), ids(call("GET", "/v1/team/vault/items", team, null)));
        assertEquals("1234#", call("POST", "/v1/team/vault/items/" + login + "/reveal", team, null).at("secret"));
        assertEquals(404, call("POST", "/v1/team/vault/items/" + note + "/reveal", team, null).status());
        assertEquals(403, call("GET", "/v1/staff/vault/items", team, null).status());
        assertEquals(409, reveal(consultant, totp).status(), "the seed is never revealed");
        Res code = call("GET", "/v1/staff/vault/items/" + totp + "/totp", consultant.token(), null, STEP, consultant.stepup());
        assertEquals(200, code.status(), code.toString());
        assertTrue(((String) code.at("code")).matches("\\d{6}"));
        assertFalse(SerdeJson.write(code.body()).contains(SEED));
        assertEquals(400, call("POST", "/v1/admin/vault/items", admin.token(), Json.obj("kind", "totp", "title", "x", "secret", "not base32!")).status());
    }

    @Test
    void documentsAreStoredEncryptedAndDeletedItemsAreNotServed() throws Exception {
        Features.set(app.db, Features.COMPANY_VAULT, true);
        Staff admin = app.staff("admin");
        byte[] pdf = "%PDF-1.4 company registration".getBytes(StandardCharsets.UTF_8);
        String doc = create(admin, Json.obj("kind", "document", "title", "Registration", "file_b64", Base64.getEncoder().encodeToString(pdf), "file_name", "reg.pdf"));
        String upload = Sql.on(app.db, "SELECT upload_id FROM vault_items WHERE id = $1::uuid", doc).query(String.class).single();
        byte[] onDisk = java.nio.file.Files.readAllBytes(app.cfg.uploadDir().resolve("vault").resolve(upload));
        assertFalse(new String(onDisk, StandardCharsets.ISO_8859_1).contains("PDF"), "the file is encrypted before it is stored");
        Res r = reveal(admin, doc);
        assertEquals(Base64.getEncoder().encodeToString(pdf), r.at("file_b64"));
        assertEquals("reg.pdf", r.at("file_name"));
        assertEquals(200, call("DELETE", "/v1/admin/vault/items/" + doc, admin.token(), null).status());
        assertEquals(404, reveal(admin, doc).status());
        assertFalse(ids(call("GET", "/v1/staff/vault/items", admin.token(), null)).contains(doc));
        assertFalse(java.nio.file.Files.exists(app.cfg.uploadDir().resolve("vault").resolve(upload)));
        assertNull(Sql.on(app.db, "SELECT dek_wrapped FROM vault_items WHERE id = $1::uuid", doc).query(String.class).single(), "crypto-shredded");
    }

    @Test
    void rotationRewrapsEveryItemKeyAndTheSwitchWaitsForTheSelfTest() throws Exception {
        Staff dev = developer();
        Staff admin = app.staff("admin");
        assertEquals(409, call("PUT", "/v1/admin/features/company_vault", dev.token(), Json.obj("on", true), STEP, dev.stepup()).status());
        String id = create(dev, Json.obj("kind", "login", "title", "Rotate me", "secret", "keep-me"));
        assertEquals(200, reveal(dev, id).status());
        int before = Sql.on(app.db, "SELECT key_version FROM vault_items WHERE id = $1::uuid", id).query(Integer.class).single();
        String wrappedBefore = Sql.on(app.db, "SELECT dek_wrapped FROM vault_items WHERE id = $1::uuid", id).query(String.class).single();
        assertEquals(403, call("POST", "/v1/admin/vault/rotate", admin.token(), null, STEP, admin.stepup()).status());
        assertEquals(403, call("POST", "/v1/admin/vault/rotate", dev.token(), null).status(), "single-use step-up");
        Res r = call("POST", "/v1/admin/vault/rotate", dev.token(), null, STEP, dev.stepup());
        assertEquals(200, r.status(), r.toString());
        int version = ((Number) r.at("version")).intValue();
        assertTrue(version > before);
        assertEquals(0L, (long) Sql.on(app.db, "SELECT count(*) FROM vault_items WHERE dek_wrapped IS NOT NULL AND key_version <> $1", version).query(Long.class).single());
        assertNotEquals(wrappedBefore, Sql.on(app.db, "SELECT dek_wrapped FROM vault_items WHERE id = $1::uuid", id).query(String.class).single());
        assertEquals(1L, (long) Sql.on(app.db, "SELECT count(*) FROM vault_keys WHERE retired_at IS NULL").query(Long.class).single());
        assertEquals("keep-me", reveal(dev, id).at("secret"));
        assertEquals(200, call("PUT", "/v1/admin/features/company_vault", dev.token(), Json.obj("on", true), STEP, dev.stepup()).status());
    }
}
