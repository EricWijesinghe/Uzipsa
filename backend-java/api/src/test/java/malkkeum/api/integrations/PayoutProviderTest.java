package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;

/** rust: providers/payout.rs tests. */
class PayoutProviderTest {
    static final String KEY_HEX = TossJweTest.KEY_HEX;
    static final String BASE = PayoutProvider.TOSS_API;

    static byte[] key() { return TossJwe.keyBytes(KEY_HEX).orElseThrow(); }

    static PayoutProvider.Transfer transfer() { return new PayoutProvider.Transfer(120_000, "004", "12345678901", "홍길동", "다해 정산"); }

    /** The request body as text (the publisher is drained synchronously). */
    static String bodyText(HttpRequest req) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        req.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            @Override public void onNext(ByteBuffer b) {
                byte[] a = new byte[b.remaining()];
                b.get(a);
                out.writeBytes(a);
            }
            @Override public void onError(Throwable t) { throw new IllegalStateException(t); }
            @Override public void onComplete() { }
        });
        return out.toString(StandardCharsets.UTF_8);
    }

    static Object open(HttpRequest req) throws TossJwe.JweError { return TossJwe.open(key(), bodyText(req)); }

    @Test
    void payoutRequestIsEncryptedWithDestinationSeller() throws Exception {
        HttpRequest req = PayoutProvider.sendRequest(BASE, "test_sk_abc", key(), "idem-1", "payout-1", "seller-7", transfer());
        assertEquals("POST", req.method());
        assertEquals("https://api.tosspayments.com/v2/payouts", req.uri().toString());
        assertEquals(Optional.of("ENCRYPTION"), req.headers().firstValue(PayoutProvider.SECURITY_MODE));
        assertEquals(Optional.of("idem-1"), req.headers().firstValue("Idempotency-Key"));
        assertEquals(Optional.of("text/plain"), req.headers().firstValue("content-type"));
        assertEquals(Optional.of("Basic " + Codec.b64(Codec.utf8("test_sk_abc:"))), req.headers().firstValue("authorization"));
        Object body = open(req);
        assertTrue(body instanceof List<?> l && l.size() == 1, "a list of one transfer: " + body);
        Object sent = ((List<?>) body).get(0);
        assertEquals("payout-1", Json.at(sent, "refPayoutId"));
        assertEquals("seller-7", Json.at(sent, "destination"));
        assertEquals("EXPRESS", Json.at(sent, "scheduleType"));
        assertEquals("{\"currency\":\"KRW\",\"value\":120000}", SerdeJson.write(Json.at(sent, "amount")));
        assertEquals("다해 정산", Json.at(sent, "transactionDescription"));
        assertEquals(null, Json.at(sent, "accountNumber"), "account data belongs to the seller, not the transfer");
    }

    @Test
    void requestBodyIsNeverPlaintext() {
        String text = bodyText(PayoutProvider.sendRequest(BASE, "k", key(), "i", "r", "s", transfer()));
        assertFalse(text.contains("seller") || text.contains("refPayoutId"));
        assertEquals(5, text.split("\\.", -1).length);
    }

    @Test
    void sellerRequestEncodesBusinessRegistration() throws Exception {
        PayoutProvider.SellerDraft d = new PayoutProvider.SellerDraft("pro0123456789abcdef",
                new PayoutProvider.Company(Optional.empty(), "홍길동", "1234567890", "pro@example.com", "01012345678"), "004", "12345678901", "홍길동");
        HttpRequest req = PayoutProvider.sellerRequest(BASE, "test_sk_abc", key(), d);
        assertEquals("/v2/sellers", req.uri().getPath());
        assertEquals(Optional.of("ENCRYPTION"), req.headers().firstValue(PayoutProvider.SECURITY_MODE));
        Object sent = open(req);
        assertEquals("CORPORATE", Json.at(sent, "businessType"));
        assertEquals("pro0123456789abcdef", Json.at(sent, "refSellerId"));
        assertEquals("{\"accountNumber\":\"12345678901\",\"bankCode\":\"004\",\"holderName\":\"홍길동\"}", SerdeJson.write(Json.at(sent, "account")));
        assertEquals("1234567890", Json.at(sent, "company", "businessRegistrationNumber"));
        assertEquals(null, Json.at(sent, "individual"));
    }

    @Test
    void individualSellerUsesIndividualBlock() {
        Map<String, Object> body = PayoutProvider.sellerBody(new PayoutProvider.SellerDraft("pro-individual-1",
                new PayoutProvider.Individual("홍길동", "a@b.kr", "01000000000"), "090", "3333000000000", "홍길동"));
        assertEquals("INDIVIDUAL", body.get("businessType"));
        assertEquals("홍길동", Json.at(body, "individual", "name"));
        assertFalse(body.containsKey("company"));
    }

    @Test
    void debugOutputNeverShowsTheAccount() {
        PayoutProvider.SellerDraft d = new PayoutProvider.SellerDraft("pro-1234567", new PayoutProvider.Individual("x", "x", "x"), "004", "12345678901", "홍길동");
        assertFalse(d.toString().contains("12345678901"));
        String shown = transfer().toString();
        assertFalse(shown.contains("12345678901") || shown.contains("홍길동"), shown);
        assertTrue(shown.contains("120000"));
    }

    @Test
    void plainLookupsAreGetsWithoutBodies() {
        HttpRequest seller = PayoutProvider.sellerStatusRequest(BASE, "k", "seller-9");
        assertEquals("GET", seller.method());
        assertEquals("/v2/sellers/seller-9", seller.uri().getPath());
        assertTrue(seller.bodyPublisher().map(p -> p.contentLength() == 0).orElse(true));
        assertEquals("/v2/payouts/tp-payout-9", PayoutProvider.statusRequest(BASE, "k", "tp-payout-9").uri().getPath());
        HttpRequest bal = PayoutProvider.balanceRequest(BASE, "k");
        assertEquals("/v2/balances", bal.uri().getPath());
        assertTrue(bal.headers().firstValue(PayoutProvider.SECURITY_MODE).isEmpty());
    }

    @Test
    void readBodyDecryptsJweAndParsesJson() throws Exception {
        String jwe = TossJwe.seal(key(), Json.obj("id", "tp_1", "status", "REQUESTED"));
        assertEquals("tp_1", Json.at(PayoutProvider.readBody(jwe, key()), "id"));
        assertEquals("plain", Json.at(PayoutProvider.readBody("{\"id\":\"plain\"}", null), "id"));
        assertEquals(null, PayoutProvider.readBody("", null));
        assertThrows(ProviderError.class, () -> PayoutProvider.readBody(jwe, null));
        byte[] one = new byte[32];
        java.util.Arrays.fill(one, (byte) 1);
        assertThrows(ProviderError.class, () -> PayoutProvider.readBody(jwe, one));
    }

    @Test
    void bankNamesMapToCodes() {
        assertEquals(Optional.of("004"), PayoutProvider.bankCode("국민은행"));
        assertEquals(Optional.of("090"), PayoutProvider.bankCode("카카오뱅크"));
        assertEquals(Optional.of("088"), PayoutProvider.bankCode("신 한 은행"));
        assertEquals(Optional.empty(), PayoutProvider.bankCode("없는은행"));
    }

    @Test
    void onlyDefiniteRejectionsAreDeclines() {
        ProviderError e = PayoutProvider.classify(400, Json.obj("message", "계좌 오류"));
        assertEquals(ProviderError.Kind.DECLINED, e.kind());
        assertEquals("계좌 오류", e.detail());
        for (int s : new int[] {409, 429, 408, 500, 502}) assertEquals(ProviderError.Kind.UPSTREAM, PayoutProvider.classify(s, Json.obj()).kind(), "" + s);
        assertEquals("provider request failed: status 502 Bad Gateway", PayoutProvider.classify(502, Json.obj()).getMessage());
        // A wrong or revoked key is refused before the transfer exists: not a decline (no key rotation), not sent.
        assertEquals(ProviderError.Kind.NOT_CONFIGURED, PayoutProvider.classify(401, Json.obj()).kind());
        assertEquals(ProviderError.Kind.NOT_CONFIGURED, PayoutProvider.classify(403, Json.obj()).kind());
    }

    @Test
    void parsesSentSellerAndStatusResponses() throws Exception {
        assertEquals("tp_1", PayoutProvider.parseSent(Json.obj("id", "tp_1")));
        assertThrows(ProviderError.class, () -> PayoutProvider.parseSent(Json.obj("payoutId", "tp_1")));
        assertEquals("tp_2", PayoutProvider.parseSent(Json.obj("entityBody", Json.obj("items", List.of(Json.obj("id", "tp_2"))))));
        assertEquals("tp_3", PayoutProvider.parseSent(Json.obj("entityBody", Json.obj("id", "tp_3"))));
        assertThrows(ProviderError.class, () -> PayoutProvider.parseSent(Json.obj("entityBody", Json.obj("items", List.of()))));
        assertEquals(List.of("s_1", "KYC_REQUIRED"), List.of(PayoutProvider.parseSeller(Json.obj("id", "s_1", "status", "KYC_REQUIRED"))));
        assertThrows(ProviderError.class, () -> PayoutProvider.parseSeller(Json.obj("status", "APPROVED")));
        assertEquals(PayoutProvider.TransferStatus.PAID, PayoutProvider.parseStatus(Json.obj("status", "COMPLETED")));
        assertEquals(PayoutProvider.TransferStatus.failed("잔액 부족"), PayoutProvider.parseStatus(Json.obj("status", "FAILED", "error", Json.obj("message", "잔액 부족"))));
        assertEquals(PayoutProvider.TransferStatus.failed("계좌 오류"), PayoutProvider.parseStatus(Json.obj("status", "REJECTED", "error", "계좌 오류")));
        assertEquals(PayoutProvider.TransferStatus.failed("canceled"), PayoutProvider.parseStatus(Json.obj("status", "CANCELED")));
        assertEquals(PayoutProvider.TransferStatus.PENDING, PayoutProvider.parseStatus(Json.obj("status", "IN_PROGRESS")));
        assertEquals(PayoutProvider.TransferStatus.PENDING, PayoutProvider.parseStatus(Json.obj("status", "REQUESTED")));
    }

    @Test
    void listLookupFindsOurRefIdOnlyOnACompletePage() throws Exception {
        HttpRequest req = PayoutProvider.listRequest(BASE, "k", "2026-03-11");
        assertEquals("/v2/payouts", req.uri().getPath());
        assertEquals("limit=10000&payoutDateGte=2026-03-11", req.uri().getQuery());
        java.util.function.Function<Boolean, Object> page = more -> Json.obj("entityBody", Json.obj("hasMore", more, "items", List.of(
                Json.obj("id", "FPA_1", "refPayoutId", "other", "status", "COMPLETED"), Json.obj("id", "FPA_2", "refPayoutId", "ours", "status", "IN_PROGRESS"))));
        assertEquals(List.of(new PayoutProvider.Found("FPA_2", PayoutProvider.TransferStatus.PENDING)), PayoutProvider.findInList(page.apply(false), "ours"));
        assertTrue(PayoutProvider.findInList(page.apply(false), "missing").isEmpty());
        assertThrows(ProviderError.class, () -> PayoutProvider.findInList(page.apply(true), "missing"), "a partial page proves nothing");
        assertThrows(ProviderError.class, () -> PayoutProvider.findInList(Json.obj("items", List.of()), "ours"), "no hasMore: not known to be complete");
    }

    @Test
    void statusAndSellerLookupsReadTheWrappedObject() throws Exception {
        java.util.function.Function<Object, Object> wrapped = o -> Json.obj("version", "2024-06-01", "entityType", "payout", "entityBody", o);
        assertEquals(PayoutProvider.TransferStatus.PAID, PayoutProvider.parseStatus(wrapped.apply(Json.obj("status", "COMPLETED"))));
        assertEquals(List.of("seller-1", "APPROVAL_REQUIRED"),
                List.of(PayoutProvider.parseSeller(Json.obj("entityType", "seller", "entityBody", Json.obj("id", "seller-1", "status", "APPROVAL_REQUIRED")))));
    }

    @Test
    void descriptionIsSevenChars() {
        PayoutProvider.Transfer t = new PayoutProvider.Transfer(1, "004", "1", "h", "다해청소정산서비스");
        assertEquals("다해청소정산서", Json.at(PayoutProvider.payoutBody("payout-1", "s", t).get(0), "transactionDescription"));
    }

    @Test
    void refSellerIdLengthMatchesDocs() {
        int len = "pro0123456789abcdef".length();
        assertTrue(len >= PayoutProvider.REF_SELLER_ID_MIN && len <= PayoutProvider.REF_SELLER_ID_MAX);
        assertFalse("short".length() >= PayoutProvider.REF_SELLER_ID_MIN);
    }
}
