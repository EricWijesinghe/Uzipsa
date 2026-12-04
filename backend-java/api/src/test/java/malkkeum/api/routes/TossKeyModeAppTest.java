package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Integrations.Section;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Moving the payment card between Toss test and live keys of one merchant: a live key cannot read test payments, so
 * only payments made in the new key's mode count, and stale billing keys of the other mode go. rust: tests/setup.rs.
 */
class TossKeyModeAppTest {
    private static final String PATH = "/v1/admin/setup/tosspayments";
    private static MoneyApp app;
    private Staff owner;
    private UUID booking;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
            app.clearToss();
            app.close();
        }
    }

    @BeforeEach
    void fresh() {
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        owner = app.staff("admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", owner.id()).update();
        booking = app.request(app.customer().id(), 50_000, 0, 48, 10);
    }

    @AfterEach
    void cleanUp() {
        Sql.on(app.db, "DELETE FROM payments WHERE booking_id = $1", booking).update();
    }

    /** The saved card, unlocked by the owner as after the password check. */
    private void savedCard(Map<String, Object> card) {
        app.setToss(card);
        Sql.on(app.db, "UPDATE integration_settings SET unlocked_until = now() + interval '5 minutes', unlocked_by = $1 WHERE section = 'tosspayments'", owner.id())
                .update();
    }

    private void paid(String mode) {
        Sql.on(app.db, """
                INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key, provider_mode)
                VALUES ($1, 50000, 'full', 'paid', 'tosspayments', $2, $3, $4)""", booking, "km-" + UUID.randomUUID(), booking + ":full", mode).update();
    }

    @Test
    void testKeysMoveToLiveKeysWithOnlyTestPaymentsAndTheStaleBillingKeysGo() throws Exception {
        savedCard(Json.obj("client_key", "test_ck_km1", "secret_key", "test_sk_km1", "billing_client_key", "test_ck_kmb1",
                "billing_secret_key", "test_sk_kmb1", "active", true));
        paid(null);
        Res r = app.call("PUT", PATH, owner.token(), Json.obj("client_key", "live_ck_km1", "secret_key", "live_sk_km1"), "x-step-up", owner.stepup());
        assertEquals(200, r.status(), r.toString());
        assertEquals("live", r.at("mode"), "the card shows the live mode at once");
        Map<String, Object> saved = Integrations.loadSection(app.db, app.cfg.dataKey(), Section.TOSS_PAYMENTS);
        assertEquals("live_sk_km1", saved.get("secret_key"));
        assertFalse(saved.containsKey("billing_secret_key"), "test billing keys cannot work beside live keys: " + saved.keySet());
        assertFalse(saved.containsKey("billing_client_key"));
        assertEquals("test", Sql.on(app.db, "SELECT provider_mode FROM payments WHERE booking_id = $1", booking).query(String.class).single(),
                "the payment made before the move keeps the mode of the key that made it");
    }

    @Test
    void liveKeysOfAnotherMerchantAreStillRefused() throws Exception {
        savedCard(Json.obj("client_key", "live_ck_km2", "secret_key", "live_sk_km2", "active", true));
        paid(null);
        Res r = app.call("PUT", PATH, owner.token(), Json.obj("client_key", "live_ck_other", "secret_key", "live_sk_other"), "x-step-up", owner.stepup());
        assertEquals("gateway_account_changed", r.code(), r.toString());
        assertEquals("live_sk_km2", Integrations.loadSection(app.db, app.cfg.dataKey(), Section.TOSS_PAYMENTS).get("secret_key"));
    }

    @Test
    void liveKeysBackToTestKeysAreRefusedWhileLiveMoneyIsOnTheGateway() throws Exception {
        savedCard(Json.obj("client_key", "live_ck_km3", "secret_key", "live_sk_km3", "active", true));
        paid("live");
        Res r = app.call("PUT", PATH, owner.token(), Json.obj("client_key", "test_ck_km3", "secret_key", "test_sk_km3"), "x-step-up", owner.stepup());
        assertEquals("gateway_account_changed", r.code(), r.toString());
    }
}
