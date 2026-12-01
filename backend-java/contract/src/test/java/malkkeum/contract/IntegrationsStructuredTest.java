package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.callOwner;
import static malkkeum.contract.Common.stepupFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/integrations_structured.rs — the owner gate on Toss payout changes, structured values refused with
 * their codes, and a console value winning over the env key (seen here through GET /v1/config's providers).
 */
class IntegrationsStructuredTest extends ConsoleSuite {
    static final Map<String, Object> TOSS = Map.of("mode", "toss", "secret_key", "test_sk_x", "security_key", "x");

    @Test
    void tossPayoutChangeNeedsOwnerStepUpAndManualDoesNot() {
        String t = tok(owner());
        assertEquals(403, callOwner(app, "PUT", "/v1/admin/setup/payout", t, null, TOSS).status(), "toss without a step-up must be refused");
        assertEquals(403, callOwner(app, "PUT", "/v1/admin/setup/payout", t, "000000", TOSS).status(), "an old-style code must be refused");
        assertEquals(403, callOwner(app, "PUT", "/v1/admin/setup/payout", t, null, Map.of("mode", "manual")).status(),
                "every card save is the developer's with a step-up, manual too");
        Common.Res r = callOwner(app, "PUT", "/v1/admin/setup/payout", t, stepupFor(t), Map.of("mode", "manual"));
        assertEquals(200, r.status(), r.toString());
        r = callOwner(app, "POST", "/v1/admin/setup/payout/unlock", t, stepupFor(t), null);
        assertEquals(200, r.status(), "unlock: " + r);
        assertEquals(400, callOwner(app, "PUT", "/v1/admin/setup/payout", t, stepupFor(t), TOSS).status(), "gate passed, values refused");
    }

    @Test
    void clearingASavedTossPayoutNeedsOwnerStepUpAndManualDoesNot() {
        Object[] o = owner();
        String t = tok(o);
        assertEquals(200, callOwner(app, "PUT", "/v1/admin/setup/payout", t, stepupFor(t), Map.of("mode", "manual")).status());
        assertEquals(200, callOwner(app, "POST", "/v1/admin/setup/payout/unlock", t, stepupFor(t), null).status());
        assertEquals(403, callOwner(app, "DELETE", "/v1/admin/setup/payout", t, null, null).status(), "clearing a card takes the step-up too");
        Common.Res r = callOwner(app, "DELETE", "/v1/admin/setup/payout", t, stepupFor(t), null);
        assertEquals(200, r.status(), "clearing an unlocked manual payout: " + r);
        // Seeded directly (save_section's write: the values, locked again).
        sql("UPDATE integration_settings SET secret = $1, unlocked_until = NULL, unlocked_by = NULL, last_test = NULL WHERE section = 'payout'",
                seal(INTEGRATION_AAD, "{\"mode\":\"toss\",\"secret_key\":\"test_sk_x\",\"security_key\":\"x\"}"));
        r = callOwner(app, "DELETE", "/v1/admin/setup/payout", t, stepupFor(t), null);
        assertEquals("409 card_locked", r.status() + " " + r.code(), "a locked Toss payout cannot be cleared");
        assertTrue(open(INTEGRATION_AAD, Common.one("SELECT secret FROM integration_settings WHERE section = 'payout'")).contains("\"toss\""));
        assertEquals(200, callOwner(app, "POST", "/v1/admin/setup/payout/unlock", t, stepupFor(t), null).status());
        r = callOwner(app, "DELETE", "/v1/admin/setup/payout", t, stepupFor(t), null);
        assertEquals(200, r.status(), "an unlocked Toss payout clears: " + r);
        assertEquals("{}", open(INTEGRATION_AAD, Common.one("SELECT secret FROM integration_settings WHERE section = 'payout'")), "the Toss config is removed");
    }

    @Test
    void pushWithMalformedServiceAccountJsonIsA400() {
        String t = tok(owner());
        Common.Res r = callOwner(app, "PUT", "/v1/admin/setup/push", t, stepupFor(t), Map.of("service_account", "{not json"));
        assertEquals("400 invalid_service_account", r.status() + " " + r.code(), r.toString());
    }

    @Test
    void appleWithABadPrivateKeyPemIsA400() {
        Map<String, Object> bad = Map.of("client_ids", "com.x", "team_id", "TEAM123456", "key_id", "KEY1234567",
                "private_key", "-----BEGIN PRIVATE KEY-----\nnot a key\n-----END PRIVATE KEY-----");
        String t = tok(owner());
        Common.Res r = callOwner(app, "PUT", "/v1/admin/setup/apple", t, stepupFor(t), bad);
        assertEquals("400 invalid_private_key", r.status() + " " + r.code(), r.toString());
    }

    @Test
    void savedConsoleValueReachesThePublicProviders() {
        String t = tok(owner());
        assertEquals(403, callOwner(app, "PUT", "/v1/admin/setup/kakao", tok(admin()), stepupFor(tok(admin())), Map.of("app_id", "x")).status(),
                "integration keys are the developer's");
        Common.Res r = callOwner(app, "PUT", "/v1/admin/setup/kakao", t, stepupFor(t), Map.of("app_id", "console-app"));
        assertEquals(200, r.status(), r.toString());
        assertEquals("console", r.str("source"));
        assertTrue(call(app, "GET", "/v1/config", null, null).body().get("providers").toString().contains("kakao"), "the saved card serves sign-in at once");
    }

    @Test
    void backupTestAgainstAnUnreachableEndpointReportsUnreachable() {
        String t = tok(owner());
        Common.Res r = callOwner(app, "PUT", "/v1/admin/setup/backup", t, stepupFor(t), SetupLockTest.backup("examplesecret"));
        assertEquals(200, r.status(), r.toString());
        // The lookup of backup.invalid fails in the server; on a loaded Windows host the resolver can take longer than the
        // suite's 10 s default, so this one call waits longer (the server's own answer is what is checked).
        r = callOwner(app.withTimeout(java.time.Duration.ofSeconds(90)), "POST", "/v1/admin/setup/backup/test", t, stepupFor(t), null);
        assertEquals(200, r.status(), r.toString());
        assertEquals(false, r.body().get("ok").asBoolean());
        assertEquals("unreachable", r.str("code"));
        assertEquals("unreachable", r.body().get("last_test").get("code").asString(), "the result is kept as the card's last test");
    }
}
