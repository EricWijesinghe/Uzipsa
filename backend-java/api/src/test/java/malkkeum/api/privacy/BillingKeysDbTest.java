package malkkeum.api.privacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.MoneyDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Payments;
import malkkeum.api.integrations.Payments.ProviderError;
import malkkeum.api.security.Crypto;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/me_billing.rs — billing keys at rest (sealed with a digest, one live card per key, startup sealing of
 * legacy plaintext once), the charge opening the key before the gateway, and the revoke at Toss before a card's local
 * copy is erased (production mode against a local Toss stand-in). The register route itself runs in the contract suite.
 */
class BillingKeysDbTest {
    private static MoneyDb dev;
    private static MoneyDb prod;
    private static HttpServer toss;
    private static final List<String> SEEN = new ArrayList<>();
    private static volatile int answer = 200;

    @BeforeAll
    static void open() throws Exception {
        toss = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        toss.createContext("/", ex -> {
            synchronized (SEEN) {
                SEEN.add(ex.getRequestMethod() + " " + ex.getRequestURI().getRawPath());
            }
            ex.sendResponseHeaders(answer, -1);
            ex.close();
        });
        toss.start();
        Optional<MoneyDb> d = MoneyDb.open("j7b_billing");
        assumeTrue(d.isPresent(), "TEST_DATABASE_URL not set");
        dev = d.get();
        prod = MoneyDb.open("j7b_billing", false, "http://127.0.0.1:" + toss.getAddress().getPort()).orElseThrow();
    }

    @AfterAll
    static void stop() {
        if (toss != null) toss.stop(0);
    }

    @BeforeEach
    void fresh() {
        dev.reset();
        SEEN.clear();
        answer = 200;
    }

    private List<String> stored(UUID card) {
        return Sql.on(dev.db, "SELECT billing_key, billing_key_digest FROM payment_methods WHERE id = $1", card)
                .query((rs, n) -> java.util.Arrays.asList(rs.getString(1), rs.getString(2))).single();
    }

    @Test
    void chargeOpensTheStoredKeyBeforeTheGatewayCheck() {
        UUID user = UUID.randomUUID();
        String declined = Crypto.sealBillingKey(MoneyDb.DATA_KEY, Payments.FAKE_DECLINE_KEY).sealed();
        ProviderError e = assertThrows(ProviderError.class, () -> dev.payments.chargeBilling(new Payments.SavedCard("tosspayments", declined, null), 1000, "pid-decline", "order", user));
        assertEquals(List.of(ProviderError.Kind.DECLINED, "card_declined"), List.of(e.kind(), e.detail()));
        String ok = Crypto.sealBillingKey(MoneyDb.DATA_KEY, "bk_live_ok").sealed();
        assertTrue(dev.payments.chargeBilling(new Payments.SavedCard("tosspayments", ok, null), 1000, "pid-ok", "order", user).startsWith("tx_"));
        e = assertThrows(ProviderError.class, () -> dev.payments.chargeBilling(new Payments.SavedCard("tosspayments", "bk_plaintext", null), 1000, "pid-plain", "order", user));
        assertEquals("billing_key_unreadable", e.detail());
    }

    @Test
    void sameBillingKeyCannotBackTwoLiveCards() {
        var c = dev.customer("010-7000-0102");
        Crypto.SealedBillingKey k = Crypto.sealBillingKey(MoneyDb.DATA_KEY, "bk_test_" + c.user());
        assertThrows(RuntimeException.class, () -> Sql.on(dev.db,
                "INSERT INTO payment_methods (user_id, provider, billing_key, billing_key_digest, display_name) VALUES ($1, 'pg', $2, $3, 'dup')", c.user(),
                k.sealed(), k.digest()).update(), "the digest index keeps one live card per billing key");
    }

    @Test
    void startupSealsLegacyPlaintextKeysOnce() {
        var c = dev.customer("010-7000-0103");
        UUID legacy = UUID.randomUUID();
        Sql.on(dev.db, "INSERT INTO payment_methods (id, user_id, provider, billing_key, display_name) VALUES ($1, $2, 'pg', 'bk_legacy_1', 'old card')", legacy, c.user())
                .update();
        assertEquals(1, BillingKeys.sealStored(dev.db, MoneyDb.DATA_KEY), "only the plaintext row is sealed");
        List<String> row = stored(legacy);
        assertEquals(Optional.of("bk_legacy_1"), Crypto.openBillingKey(MoneyDb.DATA_KEY, row.get(0)));
        assertEquals(Crypto.billingKeyDigest(MoneyDb.DATA_KEY, "bk_legacy_1"), row.get(1));
        assertEquals(0, BillingKeys.sealStored(dev.db, MoneyDb.DATA_KEY), "a rerun changes nothing");
    }

    private void saveTossCard() {
        String values = SerdeJson.write(Json.obj("client_key", "test_ck_window0001", "secret_key", "test_sk_window0001", "billing_client_key", "test_ck_billing0001",
                "billing_secret_key", "test_sk_billing0001", "security_key", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", "active", true));
        Sql.on(prod.db, "INSERT INTO integration_settings (section, secret) VALUES ('tosspayments', $1) ON CONFLICT (section) DO UPDATE SET secret = EXCLUDED.secret",
                Crypto.encrypt(MoneyDb.DATA_KEY, Crypto.Aad.INTEGRATION, values)).update();
        prod.providers.reload();
    }

    private UUID cardWithLiveKey() {
        var c = dev.customer("010-7100-0400");
        Crypto.SealedBillingKey k = Crypto.sealBillingKey(MoneyDb.DATA_KEY, "bk_live_card");
        Sql.on(dev.db, "UPDATE payment_methods SET billing_key = $2, billing_key_digest = $3, gateway = 'tosspayments' WHERE id = $1", c.card(), k.sealed(), k.digest())
                .update();
        return c.card();
    }

    private BillingKeys prodKeys() { return new BillingKeys(prod.db, prod.cfg, prod.providers, prod.payments); }

    @Test
    void deletingASavedCardRevokesItsBillingKeyAtTheGateway() {
        saveTossCard();
        UUID card = cardWithLiveKey();
        prodKeys().revoke(card, "tosspayments", stored(card).get(0));
        assertEquals(List.of("DELETE /v1/billing/bk_live_card"), SEEN, "Toss told to drop the key");
    }

    @Test
    void deletingASavedCardFailsClosedWhenTheGatewayRefuses() {
        saveTossCard();
        answer = 500;
        UUID card = cardWithLiveKey();
        ApiError e = assertThrows(ApiError.class, () -> prodKeys().revoke(card, "tosspayments", stored(card).get(0)));
        assertEquals(List.of(503, "billing_key_delete_failed"), List.of(e.status(), e.code()));
        assertFalse(stored(card).get(0).isEmpty(), "the key stays on file so the removal can be retried");
    }

    @Test
    void revokeRefusesWithoutTheBillingSecretAndErasesRetiredGatewayCardsLocally() {
        UUID card = cardWithLiveKey();
        ApiError e = assertThrows(ApiError.class, () -> prodKeys().revoke(card, "tosspayments", stored(card).get(0)));
        assertEquals("billing_key_delete_failed", e.code());
        prodKeys().revoke(card, "portone", stored(card).get(0));
        assertTrue(SEEN.isEmpty(), "nothing is sent for a card on a retired gateway");
        new BillingKeys(dev.db, dev.cfg, dev.providers, dev.payments).revoke(card, "tosspayments", "anything");
    }
}
