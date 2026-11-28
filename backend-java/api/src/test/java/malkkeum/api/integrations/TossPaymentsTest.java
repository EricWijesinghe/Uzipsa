package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import malkkeum.api.core.Json;
import malkkeum.api.integrations.DevPg.PaymentInfo;
import malkkeum.api.integrations.TossPayments.ProviderPayment;
import org.junit.jupiter.api.Test;

/** Ports of the unit tests in providers/toss_payments.rs and providers/toss_webhook.rs. */
public class TossPaymentsTest {
    @Test
    void providerIdsCannotEscapeTheUrlPath() {
        assertDoesNotThrow(() -> TossPayments.checkId("payment-abc_123"));
        assertThrows(ProviderError.class, () -> TossPayments.checkId("../identity"));
        assertThrows(ProviderError.class, () -> TossPayments.checkId("x?y=1"));
        assertThrows(ProviderError.class, () -> TossPayments.checkId(""));
    }

    @Test
    void authIsBasicOfTheSecretAndAColon() {
        assertEquals("Basic " + Base64.getEncoder().encodeToString("test_sk_abc:".getBytes(StandardCharsets.UTF_8)), TossPayments.auth("test_sk_abc"));
    }

    @Test
    void everyTossStatusMapsToThePolicyNames() {
        Map<String, String> table = Map.of("DONE", "PAID", "WAITING_FOR_DEPOSIT", "VIRTUAL_ACCOUNT_ISSUED", "CANCELED", "CANCELLED", "PARTIAL_CANCELED",
                "PARTIAL_CANCELLED", "ABORTED", "FAILED", "EXPIRED", "FAILED", "READY", "READY", "IN_PROGRESS", "READY");
        table.forEach((toss, ours) -> assertEquals(ours, TossPayments.info(Map.of("status", toss)).status(), toss));
    }

    @Test
    void amountsMapAndMissingOnesReadMinusOne() {
        PaymentInfo i = TossPayments.info(Map.of("status", "PARTIAL_CANCELED", "totalAmount", 52000L, "balanceAmount", 2000L, "currency", "KRW"));
        assertEquals(52000, i.total());
        assertEquals(50000, i.cancelled());
        assertEquals("KRW", i.currency());
        i = TossPayments.info(Map.of("status", "DONE", "balanceAmount", 2000L));
        assertEquals(-1, i.total());
        assertEquals(-1, i.cancelled());
        i = TossPayments.info(Map.of("status", "DONE", "totalAmount", 2000L));
        assertEquals(2000, i.total());
        assertEquals(-1, i.cancelled());
    }

    @Test
    void virtualAccountTakesTheAppFieldNames() {
        Object v = Map.of("status", "WAITING_FOR_DEPOSIT", "virtualAccount",
                Map.of("bankCode", "88", "accountNumber", "X1234", "dueDate", "2026-11-19T10:00:00+09:00", "customerName", "payer"));
        assertEquals(Json.obj("type", "PaymentMethodVirtualAccount", "bank", "SHINHAN", "accountNumber", "X1234", "expiredAt", "2026-11-19T10:00:00+09:00"),
                TossPayments.info(v).method());
        assertEquals("SHINHAN", TossPayments.bank("088"), "three-digit form");
        assertEquals("KOOKMIN", TossPayments.bank("06"));
        assertEquals("54", TossPayments.bank("54"), "unknown code passes through raw");
        assertEquals("", TossPayments.bank(""));
    }

    @Test
    void easyPayAndCardMethods() {
        assertEquals(Json.obj("type", "PaymentMethodEasyPay", "easyPayProvider", "카카오페이"),
                TossPayments.info(Map.of("status", "DONE", "easyPay", Map.of("provider", "카카오페이"))).method());
        assertEquals(Json.obj("type", "PaymentMethodCard"), TossPayments.info(Map.of("status", "DONE")).method());
    }

    private static String declined(ProviderError e) { return e.is(ProviderError.Kind.DECLINED) ? e.detail() : null; }

    @Test
    void errorsClassifyPerTheTable() {
        java.util.function.Function<String, Object> b = c -> Map.of("code", c, "message", "m");
        assertTrue(TossPayments.classify(401, b.apply("UNAUTHORIZED_KEY")).is(ProviderError.Kind.NOT_CONFIGURED));
        assertTrue(TossPayments.classify(400, b.apply("INVALID_API_KEY")).is(ProviderError.Kind.NOT_CONFIGURED));
        assertTrue(TossPayments.classify(404, b.apply("NOT_FOUND_PAYMENT")).is(ProviderError.Kind.NOT_FOUND));
        assertTrue(TossPayments.classify(404, null).is(ProviderError.Kind.NOT_FOUND));
        assertEquals("NOT_FOUND_PAYMENT_SESSION", declined(TossPayments.classify(404, b.apply("NOT_FOUND_PAYMENT_SESSION"))));
        assertEquals("REJECT_CARD_COMPANY", declined(TossPayments.classify(403, b.apply("REJECT_CARD_COMPANY"))));
        assertEquals("NOT_CANCELABLE_PAYMENT", declined(TossPayments.classify(403, b.apply("NOT_CANCELABLE_PAYMENT"))));
        assertEquals("EXCEED_MAX_AMOUNT", declined(TossPayments.classify(400, Map.of("error", Map.of("code", "EXCEED_MAX_AMOUNT")))), "v2 error body");
        assertEquals("payment_declined", declined(TossPayments.classify(400, null)));
        Object[][] upstream = {{409, b.apply("IDEMPOTENT_REQUEST_PROCESSING")}, {400, b.apply("ALREADY_PROCESSING_REQUEST")}, {429, null},
                {500, b.apply("FAILED_INTERNAL_SYSTEM_PROCESSING")}, {400, b.apply("FAILED_PAYMENT_INTERNAL_SYSTEM_PROCESSING")},
                {400, b.apply("COMMON_ERROR")}, {502, null}};
        for (Object[] u : upstream) assertTrue(TossPayments.classify((Integer) u[0], u[1]).is(ProviderError.Kind.UPSTREAM), u[0] + " " + u[1]);
        assertEquals("provider request failed: status 409 Conflict IDEMPOTENT_REQUEST_PROCESSING",
                TossPayments.classify(409, b.apply("IDEMPOTENT_REQUEST_PROCESSING")).getMessage(), "Display text as Rust stores it");
    }

    @Test
    void opaqueKeysAreVisibleAsciiWithoutWhitespace() {
        assertTrue(TossPayments.validKey("tgen_2024=abc/def", TossPayments.KEY_MAX), "= and / are allowed in the value");
        assertFalse(TossPayments.validKey("a b", TossPayments.KEY_MAX));
        assertFalse(TossPayments.validKey("a\nb", TossPayments.KEY_MAX));
        assertFalse(TossPayments.validKey("", TossPayments.KEY_MAX));
        assertFalse(TossPayments.validKey("키", TossPayments.KEY_MAX));
        assertTrue(TossPayments.validKey("k".repeat(200), TossPayments.KEY_MAX));
        assertFalse(TossPayments.validKey("k".repeat(201), TossPayments.KEY_MAX));
    }

    @Test
    void keysInPathsArePercentEncoded() {
        assertEquals("https://api.tosspayments.com/v1/payments/a%2Fb=c%3Fd/cancel",
                TossPayments.urlOn(TossPayments.TOSS_API, "v1", "payments", "a/b=c?d", "cancel"));
    }

    private static Map<String, Object> tx(String order, String status, long amount, String at) {
        return Json.obj("orderId", order, "status", status, "amount", amount, "transactionAt", at, "transactionKey", order + "-" + status);
    }

    @Test
    void transactionsFoldToOnePaymentPerOrder() {
        List<Object> rows = List.of(tx("ck-1", "DONE", 52000, "2026-11-18T10:00:00+09:00"), tx("va-1", "WAITING_FOR_DEPOSIT", 30000, "2026-11-18T09:00:00+09:00"),
                tx("ck-1", "CANCELED", 52000, "2026-11-18T12:00:00+09:00"), tx("va-1", "DONE", 30000, "2026-11-18T11:00:00+09:00"),
                tx("cx-1", "PARTIAL_CANCELED", 1000, "2026-11-18T13:00:00+09:00"));
        assertEquals(List.of(new ProviderPayment("ck-1", "CANCELLED", 52000), new ProviderPayment("va-1", "PAID", 30000),
                new ProviderPayment("cx-1", "PARTIAL_CANCELLED", 1000)), TossPayments.fold(rows));
        assertThrows(ProviderError.class, () -> TossPayments.fold(List.of(Map.of("status", "DONE", "amount", 1L))), "no orderId");
        assertThrows(ProviderError.class, () -> TossPayments.fold(List.of(Map.of("orderId", "o-1", "status", "DONE"))), "no amount");
    }

    // ------------------------------------------------------------------ toss_webhook.rs

    private static final String KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final byte[] BODY = "{\"eventType\":\"payout.changed\",\"data\":{\"id\":\"p1\"}}".getBytes(StandardCharsets.UTF_8);

    public static String sign(String key, String time, byte[] body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update(body);
        mac.update((byte) ':');
        mac.update(time.getBytes(StandardCharsets.UTF_8));
        return "v1:" + Base64.getEncoder().encodeToString(mac.doFinal());
    }

    @Test
    void validSignatureVerifies() throws Exception {
        assertTrue(TossWebhook.verify(KEY, "1800000000", sign(KEY, "1800000000", BODY), BODY));
    }

    @Test
    void rotatedListMatchesAnyV1() throws Exception {
        assertTrue(TossWebhook.verify(KEY, "1800000000", "v1:bogus " + sign(KEY, "1800000000", BODY), BODY));
        assertTrue(TossWebhook.verify(KEY, "1800000000", "v1:bogus," + sign(KEY, "1800000000", BODY), BODY));
    }

    @Test
    void tamperedBodyTimeKeyOrMissingPrefixIsRefused() throws Exception {
        String sig = sign(KEY, "1800000000", BODY);
        assertFalse(TossWebhook.verify(KEY, "1800000000", sig, "{\"eventType\":\"payout.changed\"}".getBytes(StandardCharsets.UTF_8)), "body changed");
        assertFalse(TossWebhook.verify(KEY, "1800000001", sig, BODY), "time changed");
        assertFalse(TossWebhook.verify("another-key", "1800000000", sig, BODY), "wrong key");
        assertFalse(TossWebhook.verify(KEY, "1800000000", sig.substring(3), BODY), "no v1 prefix");
        assertFalse(TossWebhook.verify(KEY, "", sig, BODY), "no transmission time");
        assertFalse(TossWebhook.verify(KEY, "1800000000", "", BODY), "no signature");
        assertFalse(TossWebhook.verify("", "1800000000", sig, BODY), "no key");
    }
}
