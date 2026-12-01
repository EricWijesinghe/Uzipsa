package malkkeum.contract;

import static malkkeum.contract.Common.callOwner;
import static malkkeum.contract.Common.stepupFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/setup_lock.rs — saved cards lock; the owner unlocks one with a password step-up for a few minutes;
 * every step is audited; a payment card with money on it cannot be cleared. The two payout-test cases that point the
 * app at a Toss stub (with_toss_api) need an in-process app and are not ported.
 */
class SetupLockTest extends ConsoleSuite {
    static final String SECRET = "test_sk_lockfake0000000001";
    static final String BILLING_SECRET = "test_sk_lockbilling000001";
    static final String CARD = "/v1/admin/setup/tosspayments";
    static final String SECURITY_KEY = "0".repeat(64);

    static Map<String, Object> keys(String secret) { return Map.of("client_key", "test_ck_lockfake0000000001", "secret_key", secret); }

    /** A card's save, clear and test, the developer's with a step-up always, get a fresh one when the test passes none. */
    private Common.Res owner(String method, String uri, String token, String stepup, Object body) {
        boolean cardWrite = !method.equals("GET") && uri.matches("/v1/admin/setup/[a-z_]+(/test)?") && !uri.equals("/v1/admin/setup/review");
        return callOwner(app, method, uri, token, stepup == null && cardWrite ? stepupFor(token) : stepup, body);
    }

    private void save(String token, String secret) {
        Common.Res r = owner("PUT", CARD, token, stepupFor(token), keys(secret));
        assertEquals(200, r.status(), "first save: " + r);
    }

    private Common.Res unlock(String token, String section, String code) {
        return owner("POST", "/v1/admin/setup/" + section + "/unlock", token, code, null);
    }

    private Common.Res unlock(String token, String code) { return unlock(token, "tosspayments", code); }

    static List<Object> actions() {
        return Common.rows("SELECT action FROM audit_log WHERE target = 'tosspayments' ORDER BY created_at, id").stream().map(r -> r.get(0)).toList();
    }

    private JsonNode tossCard(String token) {
        for (JsonNode c : owner("GET", "/v1/admin/setup", token, null, null).body().get("integrations")) {
            if (c.get("code").asString().equals("tosspayments")) return c;
        }
        throw new AssertionError("no toss card");
    }

    private static String code(Common.Res r) { return r.status() + " " + r.code(); }

    @Test
    void saveIsRefusedWhileLockedAndTheStoredValueIsKept() {
        String token = tok(owner());
        save(token, SECRET);
        assertEquals("409 card_locked", code(owner("PUT", CARD, token, stepupFor(token), keys("test_sk_another0000000001"))));
        assertEquals("409 card_locked", code(owner("DELETE", CARD, token, null, null)));
        JsonNode card = tossCard(token);
        assertTrue(card.get("locked").asBoolean());
        assertTrue(card.get("unlock_expires_at").isNull());
    }

    @Test
    void unlockNeedsAValidOwnerStepUp() {
        String token = tok(owner());
        save(token, SECRET);
        assertEquals("403 stepup_required", code(unlock(token, null)));
        assertEquals("403 stepup_required", code(unlock(token, "000000")));
        List<Object> a = actions();
        assertEquals("setup.unlock_failed", a.get(a.size() - 1));
    }

    @Test
    void ownerUnlockLetsOneSaveThroughThenRelocks() {
        String token = tok(owner());
        save(token, SECRET);
        Common.Res r = unlock(token, stepupFor(token));
        assertEquals(200, r.status(), r.toString());
        assertTrue(r.body().get("unlocked_until").isString());
        r = owner("PUT", CARD, token, stepupFor(token), keys("test_sk_another0000000001"));
        assertEquals(200, r.status(), "unlocked save: " + r);
        assertEquals("409 card_locked", code(owner("PUT", CARD, token, stepupFor(token), keys("test_sk_third00000000001"))), "save relocks");
    }

    @Test
    void consultantCannotUnlock() {
        String o = tok(owner());
        save(o, SECRET);
        String c = tok(consultant());
        assertEquals(403, unlock(c, stepupFor(c)).status());
        assertTrue(tossCard(o).get("locked").asBoolean(), "a refused consultant opens no window");
    }

    @Test
    void adminWhoIsNotOwnerCannotUnlock() {
        String o = tok(owner());
        save(o, SECRET);
        String a = tok(admin());
        assertEquals(403, unlock(a, stepupFor(a)).status());
    }

    @Test
    void oneStepUpUnlocksAgainWithinItsMinutes() {
        String token = tok(owner());
        save(token, SECRET);
        String step = stepupFor(token);
        assertEquals(200, unlock(token, step).status());
        assertEquals(200, owner("POST", "/v1/admin/setup/tosspayments/lock", token, null, null).status());
        // The step-up is single use: the window opened by the first unlock needs no second password, but the second unlock does.
        assertEquals("403 stepup_required", code(unlock(token, step)));
        assertEquals(200, unlock(token, stepupFor(token)).status(), "a fresh step-up unlocks again");
    }

    @Test
    void theCardRelocksOnceTheWindowHasPassed() {
        String token = tok(owner());
        save(token, SECRET);
        assertEquals(200, unlock(token, stepupFor(token)).status());
        sql("UPDATE integration_settings SET unlocked_until = now() - interval '1 second' WHERE section = 'tosspayments'");
        assertEquals("409 card_locked", code(owner("PUT", CARD, token, stepupFor(token), keys("test_sk_another0000000001"))));
    }

    @Test
    void unlockOfAnUnsavedCardIsRefused() {
        String token = tok(owner());
        String a = tok(admin());
        assertEquals(403, unlock(a, stepupFor(a)).status(), "non-owner is refused before the card state");
        assertEquals("409 nothing_saved", code(unlock(token, stepupFor(token))));
    }

    @Test
    void tossChangeInsideTheWindowNeedsNoSecondCode() {
        String token = tok(owner());
        Map<String, Object> toss = Map.of("mode", "toss", "secret_key", "test_sk_fakefakefakefake", "security_key", SECURITY_KEY);
        Common.Res r = owner("PUT", "/v1/admin/setup/payout", token, null, Map.of("mode", "manual"));
        assertEquals(200, r.status(), r.toString());
        r = unlock(token, "payout", stepupFor(token));
        assertEquals(200, r.status(), r.toString());
        assertEquals("400 toss_unverified", code(owner("PUT", "/v1/admin/setup/payout", token, null, toss)));
        sql("UPDATE integration_settings SET unlocked_until = now() - interval '1 second' WHERE section = 'payout'");
        assertEquals("409 card_locked", code(owner("PUT", "/v1/admin/setup/payout", token, null, toss)));
    }

    @Test
    void otherAdminsCannotChangeOrClearAnOpenCard() {
        String o = tok(owner());
        save(o, SECRET);
        assertEquals(200, unlock(o, stepupFor(o)).status());
        String a = tok(admin());
        assertEquals(403, owner("PUT", CARD, a, stepupFor(a), keys("test_sk_another0000000001")).status());
        assertEquals(403, owner("DELETE", CARD, a, null, null).status());
        assertTrue(tossCard(a).get("unlock_expires_at") == null, "window hidden from non-owners");
        assertTrue(tossCard(o).get("unlock_expires_at").isString(), "owner sees the window");
    }

    @Test
    void clearingKeepsTheCardLocked() {
        String o = tok(owner());
        save(o, SECRET);
        assertEquals(200, unlock(o, stepupFor(o)).status());
        Common.Res r = owner("DELETE", CARD, o, null, null);
        assertEquals(200, r.status(), r.toString());
        String a = tok(admin());
        assertEquals("403 forbidden", code(owner("PUT", CARD, a, stepupFor(a), keys("test_sk_another0000000001"))), "an admin never writes a card");
        assertTrue(tossCard(a).get("locked").asBoolean());
    }

    @Test
    void aMalformedSecretKeyIsRefusedBeforeAnythingIsSaved() {
        String token = tok(owner());
        assertEquals("400 invalid_secret_key", code(owner("PUT", CARD, token, stepupFor(token), keys("abc1"))));
        assertTrue(actions().isEmpty());
    }

    @Test
    void auditTrailRecordsSaveUnlockFailureUnlockAndLock() {
        String token = tok(owner());
        save(token, SECRET);
        assertEquals(403, unlock(token, "000000").status());
        assertEquals(200, unlock(token, stepupFor(token)).status());
        assertEquals(200, owner("POST", "/v1/admin/setup/tosspayments/lock", token, null, null).status());
        assertEquals(List.of("setup.integration", "setup.unlock_failed", "setup.unlock", "setup.lock"), actions());
    }

    @Test
    void secretsNeverComeBackInAnyResponse() {
        String token = tok(owner());
        Map<String, Object> all = Map.of("client_key", "test_ck_lockfake0000000001", "secret_key", SECRET, "billing_client_key", "test_ck_lockbilling000001",
                "billing_secret_key", BILLING_SECRET, "security_key", SECURITY_KEY);
        List<Common.Res> bodies = List.of(owner("PUT", CARD, token, stepupFor(token), all), owner("GET", "/v1/admin/setup", token, null, null),
                unlock(token, stepupFor(token)), owner("POST", "/v1/admin/setup/tosspayments/lock", token, null, null));
        for (Common.Res b : bodies) {
            for (String raw : List.of(SECRET, BILLING_SECRET, SECURITY_KEY)) assertFalse(b.body().toString().contains(raw), "raw secret in response: " + b);
        }
        for (JsonNode f : bodies.get(0).body().get("fields")) {
            if (f.get("name").asString().equals("secret_key")) assertEquals("••••", f.get("preview").asString());
        }
    }

    private UUID checkout(UUID user, String status, String extra) {
        return Common.one("INSERT INTO checkouts (user_id, kind, method, amount, status, expires_at, gateway" + (extra.isEmpty() ? "" : ", created_at") + ")"
                + " VALUES ($1, 'booking', 'card', 9000, $2, now() + interval '1 hour', 'tosspayments'" + (extra.isEmpty() ? "" : ", " + extra) + ") RETURNING id",
                user, status);
    }

    @Test
    void aPaymentCardWithOpenPaymentsCannotBeCleared() {
        String o = tok(owner());
        save(o, SECRET);
        assertEquals(200, unlock(o, stepupFor(o)).status());
        Customer c = customer("010-7100-0900");
        UUID open = checkout(c.user(), "pending", "");
        assertEquals("409 gateway_in_use", code(owner("DELETE", CARD, o, null, null)));
        // A checkout an older release left on PortOne is not Toss's; the saved card still is.
        sql("UPDATE checkouts SET gateway = 'portone' WHERE id = $1", open);
        assertEquals("409 gateway_in_use", code(owner("DELETE", CARD, o, null, null)), "a saved card");
        sql("UPDATE payment_methods SET deleted_at = now()");
        sql("INSERT INTO refund_queue (provider, tx_id, amount, cancellable) VALUES ('tosspayments_billing', 'tx-1', 100, 100)");
        assertEquals("409 gateway_in_use", code(owner("DELETE", CARD, o, null, null)), "a queued refund");
        sql("UPDATE refund_queue SET done_at = now()");
        Common.Res r = owner("DELETE", CARD, o, null, null);
        assertEquals(200, r.status(), "nothing left on Toss: " + r);
    }

    private UUID booking(UUID user, String number) {
        return Common.one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount)
                 VALUES ($1, $2, 'studio', '{}'::jsonb, '11680', '2026-03-15', 10, 3, 10000, 10000, 0) RETURNING id""", number, user);
    }

    private static void pay(UUID booking, String status, long refunded, String age, String key) {
        sql("""
                INSERT INTO payments (booking_id, amount, kind, status, refunded_amount, provider, provider_tx_id, idempotency_key, created_at)
                 VALUES ($1, 10000, 'full', $2, $3, 'tosspayments', $4, $5, now() - $6::interval)""", booking, status, refunded, key, key, age);
    }

    @Test
    void aPaymentCardWithLatePayableCheckoutsOrRefundablePaymentsCannotBeCleared() {
        String o = tok(owner());
        save(o, SECRET);
        assertEquals(200, unlock(o, stepupFor(o)).status());
        Customer c = customer("010-7100-0901");
        sql("UPDATE payment_methods SET deleted_at = now()");
        // The reconciler still settles a late payment on a checkout that expired within the last day.
        UUID expired = Common.one("""
                INSERT INTO checkouts (user_id, kind, method, amount, status, expires_at, gateway, created_at)
                 VALUES ($1, 'booking', 'card', 9000, 'expired', now() - interval '30 minutes', 'tosspayments', now() - interval '1 hour') RETURNING id""", c.user());
        assertEquals("409 gateway_in_use", code(owner("DELETE", CARD, o, null, null)));
        sql("UPDATE checkouts SET created_at = now() - interval '25 hours' WHERE id = $1", expired);
        UUID b = booking(c.user(), "BKG-1");
        pay(b, "paid", 0, "10 days", "pay-recent");
        assertEquals("409 gateway_has_refundable_payments", code(owner("DELETE", CARD, o, null, null)));
        sql("UPDATE payments SET status = 'refunded', refunded_amount = amount");
        pay(b, "partially_refunded", 4000, "366 days", "pay-old");
        Common.Res r = owner("DELETE", CARD, o, null, null);
        assertEquals(200, r.status(), "only refunded or past-the-window payments are left: " + r);
    }

    @Test
    void demoPaymentsDoNotBlockAndAnOpenSubscriptionChargeDoes() {
        String o = tok(owner());
        save(o, SECRET);
        assertEquals(200, unlock(o, stepupFor(o)).status());
        Customer c = customer("010-7100-0903");
        sql("UPDATE payment_methods SET deleted_at = now()");
        UUID b = booking(c.user(), "BKG-2");
        UUID demo = Common.one("""
                INSERT INTO payments (booking_id, amount, kind, status, refunded_amount, provider, provider_tx_id, idempotency_key)
                 VALUES ($1, 10000, 'full', 'paid', 0, 'tosspayments', 'demo_pay_1', 'demo-1') RETURNING id""", b);
        sql("INSERT INTO demo_rows (tbl, row_key) VALUES ('payments', $1)", demo.toString());
        UUID sub = Common.one("""
                INSERT INTO subscriptions (user_id, service_code, address_id, payment_method_id, cadence_weeks, weekday, start_hour, anchor_date)
                 VALUES ($1, 'studio', $2, $3, 2, 1, 10, '2026-03-16') RETURNING id""", c.user(), c.address(), c.card());
        sql("INSERT INTO subscription_visits (subscription_id, visit_date, start_hour, payment_ref, payment_provider) VALUES ($1, '2026-03-16', 10, 'sub-charge-1', 'tosspayments_billing')", sub);
        assertEquals("409 gateway_in_use", code(owner("DELETE", CARD, o, null, null)), "an open charge");
        sql("UPDATE subscription_visits SET payment_ref = NULL");
        Common.Res r = owner("DELETE", CARD, o, null, null);
        assertEquals(200, r.status(), "only demo payments are left: " + r);
    }

    @Test
    void firstTossSaveIsOwnerOnly() {
        String a = tok(admin());
        assertEquals(403, owner("PUT", CARD, a, stepupFor(a), keys(SECRET)).status(), "a non-owner admin cannot point checkout at a merchant");
    }

    static Map<String, Object> backup(String secret) {
        return Map.of("endpoint", "https://backup.invalid", "region", "ap-northeast-2", "bucket", "malkkeum-backup", "access_key", "AKIAEXAMPLE", "secret_key", secret);
    }

    @Test
    void ownerConnectionTestRunsWhileTheCardIsUnlocked() {
        String token = tok(owner());
        Common.Res r = owner("PUT", "/v1/admin/setup/backup", token, null, backup("examplesecret"));
        assertEquals(200, r.status(), r.toString());
        assertEquals(200, unlock(token, "backup", stepupFor(token)).status());
        r = owner("POST", "/v1/admin/setup/backup/test", token, null, null);
        assertEquals(200, r.status(), r.toString());
        assertEquals("unreachable", r.str("code"));
    }

    private static List<Object> backupRow() {
        return Common.rows("SELECT secret::text, updated_at::text, updated_by::text, unlocked_until::text FROM integration_settings WHERE section = 'backup'").get(0);
    }

    @Test
    void connectionTestRunsOnALockedCardWithTheSavedValuesOnly() {
        String token = tok(owner());
        Common.Res r = owner("PUT", "/v1/admin/setup/backup", token, null, backup("examplesecret"));
        assertEquals(200, r.status(), r.toString());
        List<Object> before = backupRow();
        r = owner("POST", "/v1/admin/setup/backup/test", token, null, null);
        assertEquals(200, r.status(), r.toString());
        assertEquals("unreachable", r.str("code"));
        String a = tok(admin());
        assertEquals(403, owner("POST", "/v1/admin/setup/backup/test", a, null, null).status(), "only the owner tests a locked card");
        assertEquals(before, backupRow(), "no value, saver or lock changed");
        assertEquals(403, owner("POST", "/v1/admin/setup/backup/test", tok(consultant()), null, null).status());
        assertEquals("409 card_locked", code(owner("PUT", "/v1/admin/setup/backup", token, null, backup("othersecret"))));
        assertEquals(before, backupRow());
    }
}
