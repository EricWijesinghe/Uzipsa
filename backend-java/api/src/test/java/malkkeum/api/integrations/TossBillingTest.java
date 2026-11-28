package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.ProviderError;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** rust: providers/toss_payments.rs tests, plus the billing calls over a local Toss stand-in. */
class TossBillingTest {
    private HttpServer server;
    private final List<String> seen = new ArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    /** A Toss stand-in answering (status, body) per "METHOD path"; records each request with its body. */
    private TossPayments fake(Function<String, Object[]> answer) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String line = ex.getRequestMethod() + " " + ex.getRequestURI().getRawPath();
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (seen) {
                seen.add(line + (body.isEmpty() ? "" : " " + body) + " auth=" + ex.getRequestHeaders().getFirst("authorization"));
            }
            Object[] a = answer.apply(line);
            byte[] out = ((String) a[1]).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders((Integer) a[0], out.length == 0 ? -1 : out.length);
            if (out.length > 0) ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        Integrations.TossPayments card = new Integrations.TossPayments("test_ck_window0001", "test_sk_window0001", "test_ck_billing0001",
                "test_sk_billing0001", Optional.empty(), true);
        Providers providers = new Providers(null, null) {
            @Override public Integrations integ() { return withToss(card); }
        };
        return new TossPayments(providers, "http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** Integrations with only the given Toss card saved. */
    static Integrations withToss(Integrations.TossPayments card) {
        return new Integrations(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), List.of(), List.of(), Optional.empty(),
                Optional.ofNullable(card), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), false);
    }

    @Test
    void providerIdsCannotEscapeTheUrlPath() {
        TossPayments.checkId("payment-abc_123");
        for (String bad : List.of("../identity", "x?y=1", "")) {
            assertEquals(ProviderError.Kind.NOT_FOUND, assertThrows(ProviderError.class, () -> TossPayments.checkId(bad)).kind(), bad);
        }
    }

    @Test
    void authIsBasicOfTheSecretAndAColon() {
        assertEquals("Basic " + Base64.getEncoder().encodeToString("test_sk_abc:".getBytes(StandardCharsets.UTF_8)), TossPayments.auth("test_sk_abc"));
    }

    @Test
    void everyTossStatusMapsToThePolicyNames() {
        String[][] pairs = {{"DONE", "PAID"}, {"WAITING_FOR_DEPOSIT", "VIRTUAL_ACCOUNT_ISSUED"}, {"CANCELED", "CANCELLED"}, {"PARTIAL_CANCELED", "PARTIAL_CANCELLED"},
            {"ABORTED", "FAILED"}, {"EXPIRED", "FAILED"}, {"READY", "READY"}, {"IN_PROGRESS", "READY"}};
        for (String[] p : pairs) assertEquals(p[1], TossPayments.info(Map.of("status", p[0])).status(), p[0]);
    }

    @Test
    void amountsMapAndMissingOnesReadMinusOne() {
        var i = TossPayments.info(SerdeJson.parse("{\"status\":\"PARTIAL_CANCELED\",\"totalAmount\":52000,\"balanceAmount\":2000,\"currency\":\"KRW\"}"));
        assertEquals(List.of(52000L, 50000L, "KRW"), List.of(i.total(), i.cancelled(), i.currency()));
        i = TossPayments.info(SerdeJson.parse("{\"status\":\"DONE\",\"balanceAmount\":2000}"));
        assertEquals(List.of(-1L, -1L), List.of(i.total(), i.cancelled()));
        i = TossPayments.info(SerdeJson.parse("{\"status\":\"DONE\",\"totalAmount\":2000}"));
        assertEquals(List.of(2000L, -1L), List.of(i.total(), i.cancelled()));
    }

    @Test
    void virtualAccountTakesTheAppFieldNames() {
        Object v = SerdeJson.parse("{\"status\":\"WAITING_FOR_DEPOSIT\",\"virtualAccount\":{\"bankCode\":\"88\",\"accountNumber\":\"X1234\","
                + "\"dueDate\":\"2026-11-19T10:00:00+09:00\",\"customerName\":\"payer\"}}");
        assertEquals("{\"accountNumber\":\"X1234\",\"bank\":\"SHINHAN\",\"expiredAt\":\"2026-11-19T10:00:00+09:00\",\"type\":\"PaymentMethodVirtualAccount\"}",
                SerdeJson.write(TossPayments.info(v).method()));
        assertEquals("SHINHAN", TossPayments.bank("088"));
        assertEquals("KOOKMIN", TossPayments.bank("06"));
        assertEquals("54", TossPayments.bank("54"));
        assertEquals("", TossPayments.bank(""));
    }

    @Test
    void easyPayAndCardMethods() {
        Object e = SerdeJson.parse("{\"status\":\"DONE\",\"easyPay\":{\"provider\":\"카카오페이\"}}");
        assertEquals("{\"easyPayProvider\":\"카카오페이\",\"type\":\"PaymentMethodEasyPay\"}", SerdeJson.write(TossPayments.info(e).method()));
        assertEquals("{\"type\":\"PaymentMethodCard\"}", SerdeJson.write(TossPayments.info(Map.of("status", "DONE")).method()));
    }

    private static Object b(String code) { return Map.of("code", code, "message", "m"); }

    @Test
    void errorsClassifyPerTheTable() {
        assertEquals(ProviderError.Kind.NOT_CONFIGURED, TossPayments.classify(401, b("UNAUTHORIZED_KEY")).kind());
        assertEquals(ProviderError.Kind.NOT_CONFIGURED, TossPayments.classify(400, b("INVALID_API_KEY")).kind());
        assertEquals(ProviderError.Kind.NOT_FOUND, TossPayments.classify(404, b("NOT_FOUND_PAYMENT")).kind());
        assertEquals(ProviderError.Kind.NOT_FOUND, TossPayments.classify(404, null).kind());
        assertEquals("NOT_FOUND_PAYMENT_SESSION", TossPayments.classify(404, b("NOT_FOUND_PAYMENT_SESSION")).detail());
        assertEquals("REJECT_CARD_COMPANY", TossPayments.classify(403, b("REJECT_CARD_COMPANY")).detail());
        assertEquals("NOT_CANCELABLE_PAYMENT", TossPayments.classify(403, b("NOT_CANCELABLE_PAYMENT")).detail());
        assertEquals("EXCEED_MAX_AMOUNT", TossPayments.classify(400, Map.of("error", Map.of("code", "EXCEED_MAX_AMOUNT"))).detail());
        ProviderError none = TossPayments.classify(400, null);
        assertEquals(List.of(ProviderError.Kind.DECLINED, "payment_declined"), List.of(none.kind(), none.detail()));
        Object[][] upstream = {{409, b("IDEMPOTENT_REQUEST_PROCESSING")}, {400, b("ALREADY_PROCESSING_REQUEST")}, {429, null},
            {500, b("FAILED_INTERNAL_SYSTEM_PROCESSING")}, {400, b("FAILED_PAYMENT_INTERNAL_SYSTEM_PROCESSING")}, {400, b("COMMON_ERROR")}, {502, null}};
        for (Object[] u : upstream) assertEquals(ProviderError.Kind.UPSTREAM, TossPayments.classify((Integer) u[0], u[1]).kind(), u[0] + " " + u[1]);
        assertEquals("provider request failed: status 502 Bad Gateway ", TossPayments.classify(502, null).getMessage());
    }

    @Test
    void opaqueKeysAreVisibleAsciiWithoutWhitespace() {
        assertTrue(TossPayments.validKey("tgen_2024=abc/def", TossPayments.KEY_MAX));
        for (String bad : List.of("a b", "a\nb", "", "키")) assertFalse(TossPayments.validKey(bad, TossPayments.KEY_MAX), bad);
        assertTrue(TossPayments.validKey("k".repeat(200), TossPayments.KEY_MAX));
        assertFalse(TossPayments.validKey("k".repeat(201), TossPayments.KEY_MAX));
    }

    @Test
    void keysInPathsArePercentEncoded() {
        TossPayments t = new TossPayments(null, TossPayments.TOSS_API);
        assertEquals("https://api.tosspayments.com/v1/payments/a%2Fb=c%3Fd/cancel", t.url("v1", "payments", "a/b=c?d", "cancel"));
    }

    @Test
    void issuedKeyMustBeBoundToOurCustomerKey() throws Exception {
        TossPayments t = fake(line -> new Object[] {200, "{\"billingKey\":\"bk_1\",\"customerKey\":\"cust-1\"}"});
        assertEquals("bk_1", t.issueBillingKey("auth-1", "cust-1"));
        assertTrue(seen.get(0).startsWith("POST /v1/billing/authorizations/issue {\"authKey\":\"auth-1\",\"customerKey\":\"cust-1\"}"), seen.get(0));
        assertTrue(seen.get(0).endsWith("auth=" + TossPayments.auth("test_sk_billing0001")), "billing MID secret: " + seen.get(0));
        ProviderError e = assertThrows(ProviderError.class, () -> t.issueBillingKey("auth-1", "cust-2"));
        assertEquals("billing_key_not_bound", e.detail());
        assertEquals("invalid_billing_key", assertThrows(ProviderError.class, () -> t.issueBillingKey("a b", "cust-1")).detail());
    }

    @Test
    void chargeIsPaidOnlyWhenDoneForTheAmount() throws Exception {
        String[] reply = {"{\"status\":\"DONE\",\"totalAmount\":47000}"};
        int[] status = {200};
        TossPayments t = fake(line -> new Object[] {status[0], reply[0]});
        assertEquals("subvisit-1", t.chargeBilling("bk_1", "cust-1", "subvisit-1", 47_000, "정기 청소"));
        assertTrue(seen.get(0).startsWith("POST /v1/billing/bk_1 {\"amount\":47000,\"customerKey\":\"cust-1\",\"orderId\":\"subvisit-1\",\"orderName\":\"정기 청소\"}"),
                seen.get(0));
        reply[0] = "{\"status\":\"DONE\",\"totalAmount\":1}";
        assertEquals("charge_unconfirmed", assertThrows(ProviderError.class, () -> t.chargeBilling("bk_1", "c", "o-1", 47_000, "x")).detail());
        status[0] = 400;
        reply[0] = "{\"code\":\"DUPLICATED_ORDER_ID\"}";
        assertEquals("charge_already_paid", assertThrows(ProviderError.class, () -> t.chargeBilling("bk_1", "c", "o-1", 47_000, "x")).detail());
        reply[0] = "{\"code\":\"REJECT_CARD_COMPANY\"}";
        ProviderError d = assertThrows(ProviderError.class, () -> t.chargeBilling("bk_1", "c", "o-1", 47_000, "x"));
        assertEquals(List.of(ProviderError.Kind.DECLINED, "REJECT_CARD_COMPANY"), List.of(d.kind(), d.detail()));
        assertEquals(ProviderError.Kind.NOT_FOUND, assertThrows(ProviderError.class, () -> t.chargeBilling("bk_1", "c", "../x", 1, "x")).kind());
    }

    @Test
    void deleteTreatsNotFoundAsDoneAndFailsClosedOtherwise() throws Exception {
        int[] status = {404};
        TossPayments t = fake(line -> new Object[] {status[0], ""});
        t.deleteBillingKey("bk_live_card");
        assertTrue(seen.get(0).startsWith("DELETE /v1/billing/bk_live_card"), seen.get(0));
        status[0] = 401;
        assertEquals(ProviderError.Kind.NOT_CONFIGURED, assertThrows(ProviderError.class, () -> t.deleteBillingKey("bk_live_card")).kind());
        status[0] = 500;
        ProviderError e = assertThrows(ProviderError.class, () -> t.deleteBillingKey("bk_live_card"));
        assertEquals("provider request failed: billing key not deleted: 500 Internal Server Error ", e.getMessage());
    }

    @Test
    void cancelChecksTheBalanceFirst() throws Exception {
        TossPayments t = fake(line -> line.startsWith("GET") ? new Object[] {200, "{\"paymentKey\":\"pk_1\",\"balanceAmount\":5000,\"totalAmount\":5000,\"status\":\"DONE\"}"}
                : new Object[] {200, "{}"});
        t.cancel(TossPayments.Mid.BILLING, "subvisit-x-0", 5000, 5000L);
        assertTrue(seen.get(1).startsWith("POST /v1/payments/pk_1/cancel {\"cancelAmount\":5000,\"cancelReason\":\"예약 환불\",\"refundableAmount\":5000}"), seen.get(1));
        assertEquals(TossPayments.BALANCE_MOVED, assertThrows(ProviderError.class, () -> t.cancel(TossPayments.Mid.BILLING, "o", 100, 7000L)).detail());
        int before = seen.size();
        t.cancel(TossPayments.Mid.BILLING, "o", 0, 5000L);
        assertEquals(before + 1, seen.size(), "a balance already showing the cancel is recorded without a second cancel");
    }

    @Test
    void devGatewayPaysCheckoutIdsAndKeepsFakes() {
        assertEquals("PAID", malkkeum.api.integrations.DevPg.devPayment(java.util.UUID.randomUUID().toString(), 52_000).orElseThrow().status());
        assertEquals("PAID", malkkeum.api.integrations.DevPg.devPayment("dev:paid", 1).orElseThrow().status());
        assertEquals("VIRTUAL_ACCOUNT_ISSUED", malkkeum.api.integrations.DevPg.devPayment("dev:va", 1).orElseThrow().status());
        assertEquals("PAID", malkkeum.api.integrations.DevPg.devPayment("dev:kakaopay", 1).orElseThrow().status());
        assertEquals(Optional.of("kakaopay"), malkkeum.api.integrations.DevPg.devMethod("dev:kakaopay"));
        assertEquals(Optional.empty(), malkkeum.api.integrations.DevPg.devMethod("dev:nope"));
        assertTrue(malkkeum.api.integrations.DevPg.devPayment("random-string", 1).isEmpty());
    }
}
