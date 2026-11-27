package malkkeum.api.integrations;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Codec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Partner payout transfers. {@code manual} (default) sends nothing: the owner transfers from the bank app and confirms.
 * {@code toss} is Toss Payments 지급대행: each pro is registered as a seller first, a payout's destination is that seller
 * id, request bodies are JWE ({@link TossJwe}) and status is polled. rust: providers/payout.rs and the payout part of
 * providers.rs (payout_mode, register_seller, seller_status, send_transfer, transfer_status, find_transfers,
 * payout_balance_check, payout_keys, payout_call).
 */
// shortcut: not verified against a live Toss sandbox (as the Rust adapter); upgrade with it, see docs/DEPLOY.md section 7.
@Component
public class PayoutProvider {
    public static final String TOSS_API = "https://api.tosspayments.com";
    static final String TOSS_PAYOUTS = "/v2/payouts";
    static final String TOSS_SELLERS = "/v2/sellers";
    static final String TOSS_BALANCES = "/v2/balances";
    /** Request header that switches a body to JWE (guides/v2/payouts). */
    public static final String SECURITY_MODE = "TossPayments-api-security-mode";
    /** Toss caps transactionDescription at 7 characters. */
    static final int TOSS_DESCRIPTION_MAX = 7;
    /** Toss requires refSellerId to be 7 to 20 characters. */
    public static final int REF_SELLER_ID_MIN = 7;
    public static final int REF_SELLER_ID_MAX = 20;
    /** Toss's documented maximum page size for the payout list. */
    static final int TOSS_LIST_MAX = 10_000;
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final int HTTP_OK_MIN = 200;
    private static final int HTTP_CLIENT_ERROR = 400;
    private static final int HTTP_SERVER_ERROR = 500;

    private final Providers providers;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();

    public PayoutProvider(Providers providers) { this.providers = providers; }

    /** One transfer to a pro's bank account; {@code amount} is whole won. The account never reaches logs. */
    public record Transfer(long amount, String bankCode, String account, String holder, String memo) {
        @Override public String toString() {
            return "Transfer[amount=" + amount + ", bankCode=" + bankCode + ", account=<redacted>, holder=<redacted>, memo=" + memo + "]";
        }
    }

    /** Business info Toss needs: a sole individual, or a business with a registration number. */
    public sealed interface Business permits Individual, Company {}

    public record Individual(String name, String email, String phone) implements Business {}

    public record Company(Optional<String> name, String representative, String registrationNo, String email, String phone) implements Business {}

    /** A pro's registration with Toss. The bank account lives on the seller, not on each transfer. */
    public record SellerDraft(String refId, Business business, String bankCode, String account, String holder) {
        @Override public String toString() { return "SellerDraft[refId=" + refId + ", account=<redacted>]"; }
    }

    /** The provider's answer about a transfer already sent: pending, paid, or failed with a reason. */
    public record TransferStatus(String kind, String reason) {
        public static final TransferStatus PENDING = new TransferStatus("pending", null);
        public static final TransferStatus PAID = new TransferStatus("paid", null);

        public static TransferStatus failed(String reason) { return new TransferStatus("failed", reason); }

        public boolean isFailed() { return kind.equals("failed"); }
    }

    /** A Toss payout id and what Toss says about it. */
    public record Found(String id, TransferStatus status) {}

    private static final String[][] BANKS = {
        {"002", "산업", "KDB"}, {"003", "기업", "IBK"}, {"004", "국민", "KB"}, {"007", "수협"}, {"011", "농협", "NH"}, {"020", "우리"},
        {"023", "SC", "제일"}, {"031", "대구"}, {"032", "부산"}, {"034", "광주"}, {"035", "제주"}, {"037", "전북"}, {"039", "경남"},
        {"071", "우체국"}, {"081", "하나"}, {"088", "신한"}, {"089", "케이뱅크", "K뱅크"}, {"090", "카카오뱅크", "카카오"}, {"092", "토스뱅크"},
    };

    /** Korean bank name (as the pro typed it) to the bank code the payout API wants; empty when unknown. */
    public static Optional<String> bankCode(String name) {
        String n = name.replace(" ", "");
        for (String[] b : BANKS) {
            for (int i = 1; i < b.length; i++) if (n.contains(b[i])) return Optional.of(b[0]);
        }
        return Optional.empty();
    }

    /** Body for {@code POST /v2/sellers}: required fields per business type. */
    public static Map<String, Object> sellerBody(SellerDraft d) {
        Map<String, Object> body = Json.obj("refSellerId", d.refId(),
                "account", Json.obj("bankCode", d.bankCode(), "accountNumber", d.account(), "holderName", d.holder()));
        switch (d.business()) {
            case Individual i -> {
                body.put("businessType", "INDIVIDUAL");
                body.put("individual", Json.obj("name", i.name(), "email", i.email(), "phone", i.phone()));
            }
            case Company c -> {
                body.put("businessType", "CORPORATE");
                Map<String, Object> company = Json.obj("representativeName", c.representative(), "businessRegistrationNumber", c.registrationNo(),
                        "email", c.email(), "phone", c.phone());
                c.name().ifPresent(n -> company.put("name", n));
                body.put("company", company);
            }
        }
        return body;
    }

    /** First {@code n} characters (Rust chars: code points). */
    public static String firstChars(String s, int n) {
        return s.substring(0, s.offsetByCodePoints(0, Math.min(n, s.codePointCount(0, s.length()))));
    }

    /** One EXPRESS transfer per request (the body is a list of up to 100), so a failed list is a failed transfer. */
    static List<Object> payoutBody(String refId, String sellerId, Transfer t) {
        return List.of(Json.obj("refPayoutId", refId, "destination", sellerId, "scheduleType", "EXPRESS",
                "amount", Json.obj("currency", "KRW", "value", t.amount()), "transactionDescription", firstChars(t.memo(), TOSS_DESCRIPTION_MAX)));
    }

    static String basic(String secret) { return "Basic " + Codec.b64(Codec.utf8(secret + ":")); }

    /** POST with a JWE body, the encryption header and the optional idempotency key. */
    static HttpRequest encryptedPost(String base, String secret, byte[] key, String path, String idempotency, Object body) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(HTTP_TIMEOUT)
                .header("authorization", basic(secret)).header(SECURITY_MODE, "ENCRYPTION").header("content-type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(TossJwe.seal(key, body), StandardCharsets.UTF_8));
        if (idempotency != null) b.header("Idempotency-Key", idempotency);
        return b.build();
    }

    static HttpRequest plainGet(String base, String secret, String pathAndQuery) {
        return HttpRequest.newBuilder(URI.create(base + pathAndQuery)).timeout(HTTP_TIMEOUT).header("authorization", basic(secret)).GET().build();
    }

    static HttpRequest sellerRequest(String base, String secret, byte[] key, SellerDraft d) {
        return encryptedPost(base, secret, key, TOSS_SELLERS, null, sellerBody(d));
    }

    static HttpRequest sellerStatusRequest(String base, String secret, String sellerId) { return plainGet(base, secret, TOSS_SELLERS + "/" + sellerId); }

    static HttpRequest sendRequest(String base, String secret, byte[] key, String idempotencyKey, String refId, String sellerId, Transfer t) {
        return encryptedPost(base, secret, key, TOSS_PAYOUTS, idempotencyKey, payoutBody(refId, sellerId, t));
    }

    /** {@code GET /v2/payouts/{id}} takes Toss's payout id (returned on create), not our refPayoutId. */
    static HttpRequest statusRequest(String base, String secret, String providerId) { return plainGet(base, secret, TOSS_PAYOUTS + "/" + providerId); }

    /** Payouts dated {@code since} (yyyy-MM-dd) or later: an ambiguous send is found here by our refPayoutId. */
    static HttpRequest listRequest(String base, String secret, String since) {
        return plainGet(base, secret, TOSS_PAYOUTS + "?limit=" + TOSS_LIST_MAX + "&payoutDateGte=" + since);
    }

    static HttpRequest balanceRequest(String base, String secret) { return plainGet(base, secret, TOSS_BALANCES); }

    /** The object of a v2 answer ({@code {version, traceId, entityType, entityBody}}); a bare object as it is. */
    static Object entity(Object body) {
        return body instanceof Map<?, ?> m && m.containsKey("entityBody") ? m.get("entityBody") : body;
    }

    /** Every payout in a list answer whose refPayoutId is {@code refId}; an error when the page is not known complete. */
    public static List<Found> findInList(Object body, String refId) throws ProviderError {
        Object list = entity(body);
        if (!(Json.at(list, "items") instanceof List<?> items)) throw ProviderError.upstream("unreadable payout list");
        if (!Boolean.FALSE.equals(Json.at(list, "hasMore"))) throw ProviderError.upstream("payout list incomplete");
        List<Found> out = new ArrayList<>();
        for (Object p : items) {
            if (refId.equals(Json.at(p, "refPayoutId"))) out.add(new Found(parseSent(p), parseStatus(p)));
        }
        return out;
    }

    /** Reads a response body: JWE for encrypted calls, JSON for plain ones; null when empty. */
    public static Object readBody(String text, byte[] key) throws ProviderError {
        String trimmed = RustStr.trim(text);
        if (trimmed.isEmpty()) return null;
        if (trimmed.startsWith("{")) {
            try {
                return SerdeJson.parse(trimmed);
            } catch (IllegalArgumentException e) {
                throw ProviderError.upstream("unreadable response");
            }
        }
        if (key == null) throw ProviderError.upstream("encrypted response without key");
        try {
            return TossJwe.open(key, trimmed);
        } catch (TossJwe.JweError e) {
            throw ProviderError.upstream("response " + e.getMessage());
        }
    }

    /**
     * Maps an error answer. Only explicit business refusals are declines (the transfer definitely did not happen);
     * 5xx, 409, 429 and 408 stay upstream errors so the idempotency key is never rotated. 401/403: our key is refused
     * before anything is processed, so not configured.
     */
    public static ProviderError classify(int status, Object body) {
        String message = Json.str(body, "message");
        if (status == HttpStatus.UNAUTHORIZED.value() || status == HttpStatus.FORBIDDEN.value()) return ProviderError.notConfigured("payout");
        boolean clientError = status >= HTTP_CLIENT_ERROR && status < HTTP_SERVER_ERROR;
        boolean definite = clientError && status != HttpStatus.CONFLICT.value() && status != HttpStatus.TOO_MANY_REQUESTS.value()
                && status != HttpStatus.REQUEST_TIMEOUT.value();
        return definite ? ProviderError.declined(message != null ? message : "transfer rejected") : ProviderError.upstream("status " + statusText(status));
    }

    /** http::StatusCode's Display: the code and its canonical reason. */
    static String statusText(int status) {
        String reason = switch (status) {
            case 413 -> "Payload Too Large";
            case 414 -> "URI Too Long";
            case 416 -> "Range Not Satisfiable";
            case 418 -> "I'm a teapot";
            case 422 -> "Unprocessable Entity";
            default -> {
                HttpStatus s = HttpStatus.resolve(status);
                yield s == null ? "<unknown status code>" : s.getReasonPhrase();
            }
        };
        return status + " " + reason;
    }

    /** A read-only lookup creates nothing: its refusal is no answer, never a decline. A refused key stays not configured. */
    public static ProviderError lookupError(ProviderError e) {
        return e.kind() == ProviderError.Kind.DECLINED ? ProviderError.upstream("lookup refused: " + e.detail()) : e;
    }

    /** sha256 hex of "bank|account|holder": equal fingerprints mean the same bank account. */
    public static String accountFingerprint(String bankCode, String account, String holder) {
        return Codec.sha256Hex(Codec.utf8(bankCode + "|" + account + "|" + holder));
    }

    /** Toss's payout id of an accepted transfer, wrapped in {@code entityBody.items[0]} or {@code entityBody}, or bare. */
    public static String parseSent(Object body) throws ProviderError {
        Object object = body;
        if (body instanceof Map<?, ?> m && m.containsKey("entityBody") && Json.at(body, "id") == null) {
            Object eb = m.get("entityBody");
            Object first = Json.at(eb, "items") instanceof List<?> items && !items.isEmpty() ? items.get(0) : null;
            object = first instanceof Map<?, ?> ? first : eb;
        }
        String id = Json.str(object, "id");
        if (id == null || id.isEmpty()) throw ProviderError.upstream("missing payout id");
        return id;
    }

    /** A seller's Toss id and status (APPROVAL_REQUIRED, PARTIALLY_APPROVED, KYC_REQUIRED, APPROVED). */
    public static String[] parseSeller(Object body) throws ProviderError {
        Object b = entity(body);
        String id = Json.str(b, "id");
        if (id == null || id.isEmpty()) throw ProviderError.upstream("missing seller id");
        String status = Json.str(b, "status");
        return new String[] {id, status != null ? status : "UNKNOWN"};
    }

    /** Payout status: COMPLETED is paid; FAILED/REJECTED fail with the error reason; CANCELED/DELETED fail; else pending. */
    public static TransferStatus parseStatus(Object body) {
        Object b = entity(body);
        String s = Json.str(b, "status");
        if (s == null) return TransferStatus.PENDING;
        return switch (s) {
            case "COMPLETED" -> TransferStatus.PAID;
            case "FAILED", "REJECTED" -> {
                String reason = Json.str(b, "error", "message");
                if (reason == null) reason = Json.str(b, "error");
                yield TransferStatus.failed(reason != null ? reason : "transfer failed");
            }
            case "CANCELED", "DELETED" -> TransferStatus.failed("canceled");
            default -> TransferStatus.PENDING;
        };
    }

    // ---- calls (providers.rs) ----

    /** Provider for new payouts: manual unless the owner configured Toss in the setup wizard. */
    public String payoutMode() { return providers.integ().payout().map(Integrations.PayoutSettings::mode).orElse("manual"); }

    /** Registers a pro as a Toss seller: (seller id, seller status). */
    public String[] registerSeller(SellerDraft draft) throws ProviderError {
        if (providers.dev()) return new String[] {"dev_seller_" + draft.refId(), "APPROVED"};
        Keys k = payoutKeys();
        return parseSeller(call(sellerRequest(providers.tossBase(), k.secret(), k.key(), draft), k.key()));
    }

    /** Current Toss seller id and status (plain GET). */
    public String[] sellerStatus(String sellerId) throws ProviderError {
        if (providers.dev()) return new String[] {sellerId, "APPROVED"};
        Keys k = payoutKeys();
        return parseSeller(call(sellerStatusRequest(providers.tossBase(), k.secret(), sellerId), k.key()));
    }

    /** Sends a transfer to {@code sellerId}; the idempotency key stays the same for every retry of one payout. */
    public String sendTransfer(String idempotencyKey, String refId, String sellerId, Transfer t) throws ProviderError {
        if (providers.dev()) return "dev_" + refId;
        Keys k = payoutKeys();
        return parseSent(call(sendRequest(providers.tossBase(), k.secret(), k.key(), idempotencyKey, refId, sellerId, t), k.key()));
    }

    /** Current state of a Toss transfer, by Toss's payout id. */
    public TransferStatus transferStatus(String providerId) throws ProviderError {
        if (providers.dev()) return TransferStatus.PAID;
        Keys k = payoutKeys();
        try {
            return parseStatus(call(statusRequest(providers.tossBase(), k.secret(), providerId), k.key()));
        } catch (ProviderError e) {
            throw lookupError(e);
        }
    }

    /** Toss payouts dated {@code since} or later whose refPayoutId is {@code refId}. The dev fake keeps no such record. */
    public List<Found> findTransfers(String refId, LocalDate since) throws ProviderError {
        if (providers.dev()) return List.of();
        Keys k = payoutKeys();
        Object body;
        try {
            body = call(listRequest(providers.tossBase(), k.secret(), since.toString()), k.key());
        } catch (ProviderError e) {
            throw lookupError(e);
        }
        return findInList(body, refId);
    }

    /** Harmless read for the console's sandbox connection test: GET /v2/balances with the given key; the HTTP status. */
    public int payoutBalanceCheck(String secret) throws ProviderError {
        HttpRequest req = balanceRequest(providers.tossBase(), secret);
        try {
            return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException e) {
            throw ProviderError.upstream(sendError(req.uri()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ProviderError.upstream(sendError(req.uri()));
        }
    }

    private record Keys(String secret, byte[] key) {}

    /** Secret (Basic auth) and security key (JWE key) from the live Toss settings. */
    private Keys payoutKeys() throws ProviderError {
        Integrations.PayoutSettings p = providers.integ().payout().orElseThrow(() -> ProviderError.notConfigured("payout"));
        String secret = p.secretKey().orElseThrow(() -> ProviderError.notConfigured("payout"));
        String security = p.securityKey().orElseThrow(() -> ProviderError.notConfigured("payout"));
        byte[] key = TossJwe.keyBytes(security).orElseThrow(() -> ProviderError.notConfigured("payout"));
        return new Keys(secret, key);
    }

    /** reqwest's text for a request that got no answer. */
    static String sendError(URI url) { return "error sending request for url (" + url + ")"; }

    private Object call(HttpRequest req, byte[] key) throws ProviderError {
        HttpResponse<byte[]> resp;
        try {
            resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw ProviderError.upstream(sendError(req.uri()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ProviderError.upstream(sendError(req.uri()));
        }
        Object body = readBody(new String(resp.body(), StandardCharsets.UTF_8), key);
        if (resp.statusCode() >= HTTP_OK_MIN && resp.statusCode() < HttpStatus.MULTIPLE_CHOICES.value()) return body;
        throw classify(resp.statusCode(), body);
    }
}
