package malkkeum.api.routes;

import static malkkeum.api.MoneyDb.kstToday;
import static malkkeum.api.MoneyDb.weekdayIndex;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.MoneyDb;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.privacy.BillingKeys;
import malkkeum.api.security.Crypto;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/toss_payments.rs — the saved-card cases of this slice (saved_cards_under_toss_use_the_billing_mid: issue
 * and delete; a_subscription_visit_charges_its_toss_card_and_retries_the_same_order) in production mode against a Toss
 * stand-in that behaves as tests/common/toss.rs does. The booking charge and cancel parts of the first test need the
 * booking routes (another slice).
 */
class TossBillingDbTest {
    static final String WINDOW_SK = "test_sk_window0001";
    static final String BILLING_SK = "test_sk_billing0001";

    record Call(String kind, String path, String secret, Map<String, Object> body) {}

    /** tests/common/toss.rs: orders, billing keys, scripted one-shot replies, every call recorded. */
    static final class Fake {
        final Map<String, Map<String, Object>> orders = new HashMap<>();
        final Map<String, String> billingKeys = new HashMap<>();
        final Map<String, ArrayDeque<Object[]>> script = new HashMap<>();
        final List<Call> calls = new ArrayList<>();

        synchronized List<Call> callsOf(String kind) { return calls.stream().filter(c -> c.kind().equals(kind)).toList(); }

        synchronized void push(String kind, int status, Map<String, Object> body) {
            script.computeIfAbsent(kind, k -> new ArrayDeque<>()).add(new Object[] {status, body});
        }

        synchronized void reset() {
            orders.clear();
            billingKeys.clear();
            script.clear();
            calls.clear();
        }

        static Map<String, Object> payment(String order, String key, long amount) {
            return new HashMap<>(Json.obj("orderId", order, "paymentKey", key, "status", "DONE", "totalAmount", amount, "balanceAmount", amount, "currency",
                    "KRW", "method", "카드"));
        }

        static Object[] err(int status, String code) { return new Object[] {status, Json.obj("code", code, "message", code)}; }

        @SuppressWarnings("unchecked")
        synchronized Object[] handle(String method, String path, String secret, String raw) {
            Map<String, Object> body = raw.isEmpty() ? Map.of() : (Map<String, Object>) SerdeJson.parse(raw);
            String kind = method.equals("GET") ? "order"
                    : method.equals("DELETE") ? "delete"
                    : path.equals("/v1/billing/authorizations/issue") ? "issue"
                    : path.endsWith("/cancel") ? "cancel" : "charge";
            calls.add(new Call(kind, path, secret, body));
            ArrayDeque<Object[]> q = script.get(kind);
            if (q != null && !q.isEmpty()) return q.pop();
            if (!secret.equals(WINDOW_SK) && !secret.equals(BILLING_SK)) return err(401, "UNAUTHORIZED_KEY");
            String last = path.substring(path.lastIndexOf('/') + 1);
            switch (kind) {
                case "order" -> {
                    Map<String, Object> p = orders.get(last);
                    return p == null ? err(404, "NOT_FOUND_PAYMENT") : new Object[] {200, p};
                }
                case "issue" -> {
                    String customer = String.valueOf(body.get("customerKey"));
                    String key = "bk_" + body.get("authKey");
                    billingKeys.put(key, customer);
                    return new Object[] {200, Json.obj("mId", "tbilling", "customerKey", customer, "billingKey", key, "method", "카드")};
                }
                case "charge" -> {
                    if (!String.valueOf(body.get("customerKey")).equals(billingKeys.get(last))) return err(400, "NOT_MATCHES_CUSTOMER_KEY");
                    String order = String.valueOf(body.get("orderId"));
                    if (orders.containsKey(order)) return err(400, "DUPLICATED_ORDER_ID");
                    Map<String, Object> p = payment(order, "pk_" + order, ((Number) body.get("amount")).longValue());
                    orders.put(order, p);
                    return new Object[] {200, p};
                }
                case "delete" -> {
                    billingKeys.remove(last);
                    return new Object[] {200, Map.of()};
                }
                default -> {
                    String key = path.split("/")[3];
                    Map<String, Object> p = orders.values().stream().filter(o -> key.equals(o.get("paymentKey"))).findFirst().orElse(null);
                    if (p == null) return err(404, "NOT_FOUND_PAYMENT");
                    long left = ((Number) p.get("balanceAmount")).longValue();
                    long amount = body.get("cancelAmount") instanceof Number n ? n.longValue() : left;
                    p.put("balanceAmount", left - amount);
                    p.put("status", left == amount ? "CANCELED" : "PARTIAL_CANCELED");
                    return new Object[] {200, p};
                }
            }
        }
    }

    private static final Fake FAKE = new Fake();
    private static HttpServer server;
    private static MoneyDb m;
    private static SubscriptionRoutes routes;

    @BeforeAll
    static void open() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", TossBillingDbTest::serve);
        server.start();
        Optional<MoneyDb> o = MoneyDb.open("j7b_tossbill", false, "http://127.0.0.1:" + server.getAddress().getPort());
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        m = o.get();
        routes = new SubscriptionRoutes(m.db, m.tx, null, m.engine, null);
    }

    @AfterAll
    static void stop() {
        if (server != null) server.stop(0);
    }

    private static void serve(HttpExchange ex) throws IOException {
        String auth = ex.getRequestHeaders().getFirst("authorization");
        String secret = auth == null ? "" : new String(Base64.getDecoder().decode(auth.substring("Basic ".length())), StandardCharsets.UTF_8).replaceAll(":$", "");
        String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Object[] r = FAKE.handle(ex.getRequestMethod(), ex.getRequestURI().getRawPath(), secret, raw);
        byte[] out = SerdeJson.write(r[1]).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("content-type", "application/json");
        ex.sendResponseHeaders((int) r[0], out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    @BeforeEach
    void fresh() {
        m.reset();
        m.seedCatalog();
        FAKE.reset();
        String values = SerdeJson.write(Json.obj("client_key", "test_ck_window0001", "secret_key", WINDOW_SK, "billing_client_key", "test_ck_billing0001",
                "billing_secret_key", BILLING_SK, "security_key", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", "active", true));
        Sql.on(m.db, "INSERT INTO integration_settings (section, secret) VALUES ('tosspayments', $1)",
                Crypto.encrypt(MoneyDb.DATA_KEY, Crypto.Aad.INTEGRATION, values)).update();
        m.providers.reload();
    }

    /** register_toss_card: the issue ticket, the billing-MID issue call and the stored row as registerMethod writes it. */
    private UUID registerTossCard(MoneyDb.Customer c, String customerKey) {
        String key = m.payments.issueBillingKey(malkkeum.api.integrations.Integrations.TOSS, "auth_1", customerKey);
        Crypto.SealedBillingKey sealed = Crypto.sealBillingKey(MoneyDb.DATA_KEY, key);
        return Sql.on(m.db, """
                INSERT INTO payment_methods (user_id, provider, billing_key, billing_key_digest, display_name, gateway, customer_key)
                         VALUES ($1, 'card', $2, $3, '토스 카드', 'tosspayments', $4) RETURNING id""", c.user(), sealed.sealed(), sealed.digest(), customerKey)
                .query(UUID.class).single();
    }

    @Test
    void savedCardsUnderTossUseTheBillingMid() {
        var c = m.customer("010-7600-0008");
        String customerKey = UUID.randomUUID().toString();
        UUID card = registerTossCard(c, customerKey);
        List<Call> issued = FAKE.callsOf("issue");
        assertEquals(BILLING_SK, issued.get(0).secret());
        assertEquals(Map.of("authKey", "auth_1", "customerKey", customerKey), issued.get(0).body());
        String sealed = Sql.on(m.db, "SELECT billing_key FROM payment_methods WHERE id = $1", card).query(String.class).single();
        assertFalse(sealed.contains("bk_auth_1"), "the billing key is sealed");

        // Deleting the card fails closed when Toss refuses, then deletes it at Toss.
        BillingKeys keys = new BillingKeys(m.db, m.cfg, m.providers);
        FAKE.push("delete", 500, Json.obj("code", "FAILED_INTERNAL_SYSTEM_PROCESSING"));
        malkkeum.api.core.ApiError e = assertThrows(malkkeum.api.core.ApiError.class, () -> keys.revoke(card, "tosspayments", sealed));
        assertEquals(503, e.status());
        keys.revoke(card, "tosspayments", sealed);
        List<Call> deletes = FAKE.callsOf("delete");
        assertEquals(2, deletes.size());
        assertEquals(List.of(BILLING_SK, "/v1/billing/bk_auth_1"), List.of(deletes.get(1).secret(), deletes.get(1).path()));
    }

    @Test
    void aSubscriptionVisitChargesItsTossCardAndRetriesTheSameOrder() {
        var c = m.customer("010-7600-0015");
        String customerKey = UUID.randomUUID().toString();
        UUID card = registerTossCard(c, customerKey);
        int weekday = weekdayIndex(kstToday().plusDays(1));
        routes.create(c.user(), new SubscriptionRoutes.CreateSub("studio", null, c.address(), card, 1, weekday, 9, null), weekday, 9, null);

        // The first answer is lost before Toss charged: the visit waits with its order id stored.
        FAKE.push("charge", 500, Json.obj("code", "FAILED_INTERNAL_SYSTEM_PROCESSING"));
        assertEquals(0, m.engine.pass().booked());
        // The next pass looks the order up on the billing MID, finds nothing, and sends the same order again.
        assertEquals(1, m.engine.pass().booked());
        List<Call> charges = FAKE.callsOf("charge");
        assertEquals(2, charges.size());
        assertEquals(charges.get(0).body().get("orderId"), charges.get(1).body().get("orderId"), "the same order id: Toss cannot charge twice");
        assertEquals(customerKey, charges.get(1).body().get("customerKey"));
        assertFalse(FAKE.callsOf("order").isEmpty());
        FAKE.callsOf("order").forEach(o -> assertEquals(BILLING_SK, o.secret()));
        String provider = Sql.on(m.db, "SELECT p.provider FROM payments p JOIN bookings b ON b.id = p.booking_id WHERE b.subscription_id IS NOT NULL")
                .query(String.class).single();
        assertEquals("tosspayments_billing", provider);
    }
}
