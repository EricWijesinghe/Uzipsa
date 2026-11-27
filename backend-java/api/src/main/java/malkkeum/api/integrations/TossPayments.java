package malkkeum.api.integrations;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.DevPg.PaymentInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Toss Payments (direct, API 개별 연동 keys): window confirm, lookup by orderId, cancels, saved-card charges on the
 * 자동결제 MID and the transaction list for the daily diff. Answers are mapped into {@link PaymentInfo}, shared with the
 * dev gateway. The orderId is always our own id (checkout id or charge pid). rust: providers/toss_payments.rs.
 */
// shortcut: billing key issue/delete, reads_order and the setup-wizard check are not here (saved cards and the setup
// wizard are other slices of the port); add them beside these calls when those land.
public class TossPayments {
    private static final Logger LOG = LoggerFactory.getLogger(TossPayments.class);
    /** rust: providers/payout.rs::TOSS_API. */
    public static final String TOSS_API = "https://api.tosspayments.com";
    /** rust: providers.rs::HTTP_TIMEOUT (reqwest's whole-request timeout). */
    static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    /** A billing charge may take up to 60 s at Toss; 15 s plus the 10 s lookup ends inside the 30 s request cut. */
    static final Duration CHARGE_TIMEOUT = Duration.ofSeconds(15);
    static final int TX_PAGE = 5000;
    static final int TX_MAX_PAGES = 20;
    static final int KEY_MAX = 200;
    static final int AUTH_KEY_MAX = 300;
    /** The refusal code for a cancel whose balance moved since our books were written. Retrying cannot succeed. */
    public static final String BALANCE_MOVED = "cancellable_amount_changed";
    private static final List<String> ALREADY_DONE = List.of("ALREADY_PROCESSED_PAYMENT", "ALREADY_COMPLETED_PAYMENT", "DUPLICATED_REQUEST",
            "FORBIDDEN_CONSECUTIVE_REQUEST");
    private static final String PATH_SEGMENT_ESCAPES = " \"#<>?`{}/%\\";

    /** Which Toss MID a call is made on: the one-time window MID, or the 자동결제 (billing) MID. */
    public enum Mid { WINDOW, BILLING }

    /** One payment from the daily list: what the reconciliation diff needs. */
    public record ProviderPayment(String id, String status, long total) {}

    private final Providers providers;
    private final HttpClient http;

    /** The Toss API base; null follows {@link Providers#tossBase()} (tests point it at a fake). */
    private final String base;

    TossPayments(Providers providers) { this(providers, null); }

    public TossPayments(Providers providers, String base) {
        this.providers = providers;
        this.base = base;
        this.http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();
    }

    /** An id we put into a URL path: letters, digits, `-` and `_` only, so it cannot change the path. */
    static void checkId(String id) {
        boolean ok = !id.isEmpty() && id.length() <= 128
                && id.chars().allMatch(c -> c < 128 && (Character.isLetterOrDigit(c) || c == '-' || c == '_'));
        if (!ok) throw ProviderError.notFound();
    }

    /** {@code Basic base64("{secret}:")}, as every Toss server API takes it. */
    static String auth(String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((secret + ":").getBytes(StandardCharsets.UTF_8));
    }

    private String secret(Mid mid) {
        Integrations.TossPayments t = providers.integ().tossPayments().orElseThrow(() -> ProviderError.notConfigured(Integrations.TOSS));
        if (mid == Mid.WINDOW) return t.secretKey();
        if (t.billingSecretKey() == null) throw ProviderError.notConfigured(Integrations.TOSS);
        return t.billingSecretKey();
    }

    /** An opaque Toss key as it may be sent: visible ASCII, no whitespace, 1..=max characters (bytes). */
    public static boolean validKey(String key, int max) {
        byte[] b = key.getBytes(StandardCharsets.UTF_8);
        if (b.length == 0 || b.length > max) return false;
        for (byte x : b) if (x < '!' || x > '~') return false;
        return true;
    }

    /** {@code {base}/seg/...} with every segment percent-encoded as the url crate's path_segments_mut does. */
    static String urlOn(String base, String... segments) {
        StringBuilder sb = new StringBuilder(base);
        for (String s : segments) {
            sb.append('/');
            for (byte x : s.getBytes(StandardCharsets.UTF_8)) {
                int c = x & 0xff;
                if (c <= 0x20 || c >= 0x7f || PATH_SEGMENT_ESCAPES.indexOf(c) >= 0) sb.append('%').append(String.format("%02X", c));
                else sb.append((char) c);
            }
        }
        return sb.toString();
    }

    String url(String... segments) { return urlOn(base != null ? base : providers.tossBase(), segments); }

    /** The error code of a v1 body {@code {code, message}}, or of a v2 body {@code {error: {code}}}. */
    static String errorCode(Object body) {
        String c = Json.str(body, "code");
        if (c == null) c = Json.str(body, "error", "code");
        return c == null ? "" : c;
    }

    /**
     * Maps a Toss error answer. Only a definite business refusal is a decline; anything that may still have happened
     * (5xx, 409, 429, a request still processing, Toss's internal failures) is Upstream, so callers look up.
     */
    static ProviderError classify(int status, Object body) {
        String code = errorCode(body);
        if (status == 401 || code.equals("UNAUTHORIZED_KEY") || code.equals("INVALID_API_KEY")) return ProviderError.notConfigured(Integrations.TOSS);
        if (status == 404 && (code.equals("NOT_FOUND_PAYMENT") || code.isEmpty())) return ProviderError.notFound();
        boolean temporary = List.of("ALREADY_PROCESSING_REQUEST", "IDEMPOTENT_REQUEST_PROCESSING", "COMMON_ERROR", "PROVIDER_ERROR").contains(code)
                || (code.startsWith("FAILED_") && code.contains("PROCESSING"));
        boolean unclear = status == 409 || status == 429 || status == 408;
        boolean clientError = status >= 400 && status < 500;
        if (temporary || unclear || !clientError) return ProviderError.upstream("status " + statusText(status) + " " + code);
        return ProviderError.declined(code.isEmpty() ? "payment_declined" : code);
    }

    /** http::StatusCode's Display: the number and its canonical reason. */
    static String statusText(int status) {
        String reason = switch (status) {
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 408 -> "Request Timeout";
            case 409 -> "Conflict";
            case 429 -> "Too Many Requests";
            case 500 -> "Internal Server Error";
            case 502 -> "Bad Gateway";
            case 503 -> "Service Unavailable";
            case 504 -> "Gateway Timeout";
            default -> null;
        };
        return reason == null ? Integer.toString(status) : status + " " + reason;
    }

    /** Toss status -> the status names checkout policy reads. Unknown statuses pass through and never settle. */
    static String status(String s) {
        return switch (s) {
            case "DONE" -> "PAID";
            case "WAITING_FOR_DEPOSIT" -> "VIRTUAL_ACCOUNT_ISSUED";
            case "CANCELED" -> "CANCELLED";
            case "PARTIAL_CANCELED" -> "PARTIAL_CANCELLED";
            case "ABORTED", "EXPIRED" -> "FAILED";
            case "READY", "IN_PROGRESS" -> "READY";
            default -> s;
        };
    }

    private static final Map<Integer, String> BANKS = Map.ofEntries(Map.entry(2, "KDB"), Map.entry(3, "IBK"), Map.entry(6, "KOOKMIN"),
            Map.entry(7, "SUHYUP"), Map.entry(11, "NONGHYUP"), Map.entry(12, "LOCAL_NONGHYUP"), Map.entry(20, "WOORI"),
            Map.entry(23, "STANDARD_CHARTERED"), Map.entry(27, "CITI"), Map.entry(31, "DAEGU"), Map.entry(32, "BUSAN"),
            Map.entry(34, "KWANGJU"), Map.entry(35, "JEJU"), Map.entry(37, "JEONBUK"), Map.entry(39, "KYONGNAM"), Map.entry(45, "KFCC"),
            Map.entry(48, "SHINHYUP"), Map.entry(50, "SAVINGS_BANK"), Map.entry(64, "NFCF"), Map.entry(71, "POST"), Map.entry(81, "HANA"),
            Map.entry(88, "SHINHAN"), Map.entry(89, "K_BANK"), Map.entry(90, "KAKAO"), Map.entry(92, "TOSS"));

    /** Toss 은행 코드 (two digits; the three-digit form too) -> the bank names the apps label. Unknown codes pass through raw. */
    static String bank(String code) {
        Integer n = parseU16(code);
        String name = n == null ? null : BANKS.get(n);
        return name == null ? code : name;
    }

    /** Rust's {@code str::parse::<u16>}: an optional '+', then ASCII digits, in range. */
    private static Integer parseU16(String s) {
        String t = s.startsWith("+") ? s.substring(1) : s;
        if (t.isEmpty() || !t.chars().allMatch(c -> c >= '0' && c <= '9')) return null;
        try {
            int v = Integer.parseInt(t);
            return v <= 0xFFFF ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The method object under the field names the apps read. Toss returns no account holder, so `remitteeName` is left out. */
    static Map<String, Object> method(Object v) {
        Object va = Json.at(v, "virtualAccount");
        if (va instanceof Map<?, ?>) {
            String code = Json.str(va, "bankCode");
            return Json.obj("type", "PaymentMethodVirtualAccount", "bank", bank(code == null ? "" : code),
                    "accountNumber", Json.at(va, "accountNumber"), "expiredAt", Json.at(va, "dueDate"));
        }
        if (Json.at(v, "easyPay") instanceof Map<?, ?>) return Json.obj("type", "PaymentMethodEasyPay", "easyPayProvider", Json.at(v, "easyPay", "provider"));
        return Json.obj("type", "PaymentMethodCard");
    }

    /** serde_json {@code as_i64}. */
    static Long i64(Object v, String... path) {
        Object x = Json.at(v, path);
        return x instanceof Long l ? l : null;
    }

    /** A Toss Payment object as {@link PaymentInfo}. A missing amount reads as -1, which never matches: the payment is refunded. */
    public static PaymentInfo info(Object v) {
        Long total = i64(v, "totalAmount");
        Long balance = i64(v, "balanceAmount");
        String st = Json.str(v, "status");
        String currency = Json.str(v, "currency");
        return new PaymentInfo(status(st == null ? "" : st), total == null ? -1 : total, total != null && balance != null ? total - balance : -1,
                currency == null ? "" : currency, method(v));
    }

    record Answer(int status, Object body) {
        boolean success() { return status >= 200 && status < 300; }
    }

    /** Sends a request. The body is JSON or empty; anything else reads as null. */
    private Answer call(HttpRequest.Builder rb) {
        HttpRequest req = rb.build();
        try {
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Object body;
            try {
                body = SerdeJson.parse(resp.body());
            } catch (RuntimeException e) {
                body = null;
            }
            return new Answer(resp.statusCode(), body);
        } catch (IOException e) {
            // Without the message: it can carry the URL, and Toss puts the billingKey in the path.
            throw ProviderError.upstream(e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ProviderError.upstream("interrupted");
        }
    }

    private HttpRequest.Builder get(String url, String secret) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(HTTP_TIMEOUT).header("authorization", auth(secret)).GET();
    }

    private HttpRequest.Builder post(String url, String secret, Map<String, Object> body, Duration timeout) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(timeout).header("authorization", auth(secret)).header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(SerdeJson.write(new TreeMap<>(body))));
    }

    /** The raw Payment object of an order, on the given MID. */
    private Object order(Mid mid, String orderId) {
        checkId(orderId);
        Answer a = call(get(url("v1", "payments", "orders", orderId), secret(mid)));
        if (a.success()) return a.body();
        if (a.status() == 404) throw ProviderError.notFound();
        throw classify(a.status(), a.body());
    }

    /** {@code GET /v1/payments/orders/{orderId}}. */
    public PaymentInfo payment(Mid mid, String orderId) { return info(order(mid, orderId)); }

    /**
     * {@code POST /v1/payments/confirm} on the window MID, with the amount we stored. An unclear answer is looked up before
     * it counts as a failure; a lookup that shows nothing settled keeps the original error.
     */
    public PaymentInfo confirm(String paymentKey, String orderId, long amount) {
        checkId(orderId);
        if (!validKey(paymentKey, KEY_MAX)) throw ProviderError.declined("invalid_payment_key");
        ProviderError err;
        try {
            Answer a = call(post(url("v1", "payments", "confirm"), secret(Mid.WINDOW),
                    Json.obj("paymentKey", paymentKey, "orderId", orderId, "amount", amount), HTTP_TIMEOUT));
            String code = errorCode(a.body());
            if (a.success()) return info(a.body());
            if (ALREADY_DONE.contains(code)) {
                err = ProviderError.upstream(code);
            } else {
                ProviderError c = classify(a.status(), a.body());
                err = c.is(ProviderError.Kind.NOT_FOUND) ? ProviderError.declined(code.isEmpty() ? "NOT_FOUND_PAYMENT_SESSION" : code) : c;
            }
        } catch (ProviderError e) {
            err = e;
        }
        if (!err.is(ProviderError.Kind.UPSTREAM)) throw err;
        try {
            PaymentInfo found = payment(Mid.WINDOW, orderId);
            if (!found.status().equals("READY")) return found;
        } catch (ProviderError ignored) {
            // the lookup showed nothing settled: the original error stands
        }
        throw err;
    }

    /**
     * Full or partial cancel of an order (refunds). With {@code cancellable}, Toss only cancels while the balance equals it
     * ({@code refundableAmount}), and a balance that already shows this cancel means our earlier attempt landed.
     */
    public void cancel(Mid mid, String orderId, long amount, Long cancellable) {
        Object v = order(mid, orderId);
        if (cancellable != null) {
            Long left = i64(v, "balanceAmount");
            if (left != null && left == cancellable - amount) {
                landed(orderId);
                return;
            }
            if (left == null || left.longValue() != cancellable) throw ProviderError.declined(BALANCE_MOVED);
        }
        String key = Json.str(v, "paymentKey");
        if (key == null || !validKey(key, KEY_MAX)) throw ProviderError.upstream("payment without paymentKey");
        Map<String, Object> body = Json.obj("cancelReason", "예약 환불", "cancelAmount", amount);
        if (cancellable != null) body.put("refundableAmount", cancellable);
        Answer a = call(post(url("v1", "payments", key, "cancel"), secret(mid), body, HTTP_TIMEOUT));
        if (a.success()) return;
        String code = errorCode(a.body());
        if (cancellable != null && (code.equals("NOT_MATCHES_REFUNDABLE_AMOUNT") || code.equals("ALREADY_CANCELED_PAYMENT"))) {
            Object now = order(mid, orderId);
            Long left = i64(now, "balanceAmount");
            if (left != null && left == cancellable - amount) {
                landed(orderId);
                return;
            }
            throw ProviderError.declined(BALANCE_MOVED);
        }
        throw classify(a.status(), a.body());
    }

    private static void landed(String orderId) { LOG.warn("cancel already applied at Toss Payments; recording it order={}", orderId); }

    /**
     * {@code POST /v1/billing/{billingKey}}: charges a saved card once under our {@code orderId}. Returns the order id.
     * Anything that may have charged is Upstream: the caller looks it up.
     */
    public String chargeBilling(String billingKey, String customerKey, String orderId, long amount, String orderName) {
        checkId(orderId);
        if (!validKey(billingKey, KEY_MAX)) throw ProviderError.declined("invalid_billing_key");
        Answer a = call(post(url("v1", "billing", billingKey), secret(Mid.BILLING),
                Json.obj("customerKey", customerKey, "amount", amount, "orderId", orderId, "orderName", orderName), CHARGE_TIMEOUT));
        if (a.success()) {
            Long total = i64(a.body(), "totalAmount");
            boolean done = "DONE".equals(Json.str(a.body(), "status")) && total != null && total == amount;
            if (done) return orderId;
            throw ProviderError.upstream("charge_unconfirmed");
        }
        String code = errorCode(a.body());
        if (code.equals("DUPLICATED_ORDER_ID") || code.equals("ALREADY_PROCESSED_PAYMENT")) throw ProviderError.upstream("charge_already_paid");
        throw classify(a.status(), a.body());
    }

    /** {@code POST /v1/billing/authorizations/issue} on the billing MID; the key must come back bound to our customerKey. */
    public String issueBillingKey(String authKey, String customerKey) {
        if (!validKey(authKey, AUTH_KEY_MAX)) throw ProviderError.declined("invalid_billing_key");
        Answer a = call(post(url("v1", "billing", "authorizations", "issue"), secret(Mid.BILLING), Json.obj("authKey", authKey, "customerKey", customerKey),
                HTTP_TIMEOUT));
        if (!a.success()) throw classify(a.status(), a.body());
        if (!customerKey.equals(Json.str(a.body(), "customerKey"))) throw ProviderError.declined("billing_key_not_bound");
        String key = Json.str(a.body(), "billingKey");
        if (key == null || !validKey(key, KEY_MAX)) throw ProviderError.upstream("issue without billingKey");
        return key;
    }

    /** {@code DELETE /v1/billing/{billingKey}} on the billing MID. 404 is done (warned); anything unclear fails closed. */
    public void deleteBillingKey(String billingKey) {
        if (billingKey == null || !validKey(billingKey, KEY_MAX)) throw ProviderError.upstream("unreadable billing key");
        Answer a = call(HttpRequest.newBuilder(URI.create(url("v1", "billing", billingKey))).timeout(HTTP_TIMEOUT)
                .header("authorization", auth(secret(Mid.BILLING))).DELETE());
        if (a.success()) return;
        if (a.status() == 404) {
            LOG.warn("billing key not found at Toss Payments on delete; treating as deleted");
            return;
        }
        if (a.status() == 401) throw ProviderError.notConfigured(Integrations.TOSS);
        throw ProviderError.upstream("billing key not deleted: " + statusText(a.status()) + " " + errorCode(a.body()));
    }

    /** Every transaction in {@code [start, end]} (KST, {@code yyyy-MM-ddTHH:mm:ss}) on one MID, folded to one row per orderId. */
    public List<ProviderPayment> transactions(Mid mid, String start, String end) {
        String secret = secret(mid);
        List<Object> rows = new ArrayList<>();
        String after = null;
        for (int page = 0; page < TX_MAX_PAGES; page++) {
            Map<String, String> query = new LinkedHashMap<>();
            query.put("startDate", start);
            query.put("endDate", end);
            query.put("limit", Integer.toString(TX_PAGE));
            if (after != null) query.put("startingAfter", after);
            Answer a = call(get(url("v1", "transactions") + "?" + form(query), secret));
            if (!a.success()) throw classify(a.status(), a.body());
            if (!(a.body() instanceof List<?> list)) throw ProviderError.upstream("transaction list is not a list");
            boolean full = list.size() >= TX_PAGE;
            after = list.isEmpty() ? null : Json.str(list.get(list.size() - 1), "transactionKey");
            rows.addAll(list);
            if (!full) return fold(rows);
            if (after == null) throw ProviderError.upstream("transaction without transactionKey");
        }
        throw ProviderError.upstream("transaction list exceeds the page cap");
    }

    /** application/x-www-form-urlencoded, as reqwest's query() serialises. */
    private static String form(Map<String, String> q) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : q.entrySet()) {
            if (!sb.isEmpty()) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    /**
     * Transactions -> one payment per orderId: the status of the latest transaction, and the amount approved (the DONE
     * transaction), or the first transaction's amount when nothing was approved. A row without orderId or amount fails
     * the pass rather than dropping a payment from the diff.
     */
    public static List<ProviderPayment> fold(List<?> rows) {
        List<String> order = new ArrayList<>();
        Map<String, List<Object>> byId = new HashMap<>();
        for (Object r : rows) {
            String id = Json.str(r, "orderId");
            if (id == null) throw ProviderError.upstream("transaction without orderId");
            if (i64(r, "amount") == null) throw ProviderError.upstream("transaction without amount");
            List<Object> list = byId.computeIfAbsent(id, k -> new ArrayList<>());
            if (list.isEmpty()) order.add(id);
            list.add(r);
        }
        List<ProviderPayment> out = new ArrayList<>();
        for (String id : order) {
            List<Object> txs = byId.get(id);
            // Iterator::max_by_key keeps the last maximum; None (unparsable) sorts below every Some.
            Object latest = txs.get(0);
            OffsetDateTime best = null;
            boolean first = true;
            for (Object t : txs) {
                OffsetDateTime at = parseAt(Json.str(t, "transactionAt"));
                if (first || compare(at, best) >= 0) {
                    latest = t;
                    best = at;
                    first = false;
                }
            }
            Object done = txs.stream().filter(t -> "DONE".equals(Json.str(t, "status"))).findFirst().orElse(txs.get(0));
            String st = Json.str(latest, "status");
            Long amount = i64(done, "amount");
            out.add(new ProviderPayment(id, status(st == null ? "" : st), amount == null ? -1 : amount));
        }
        return out;
    }

    private static int compare(OffsetDateTime a, OffsetDateTime b) {
        if (a == null) return b == null ? 0 : -1;
        if (b == null) return 1;
        return a.toInstant().compareTo(b.toInstant()) != 0 ? a.toInstant().compareTo(b.toInstant()) : 0;
    }

    // shortcut: OffsetDateTime.parse is close to chrono's parse_from_rfc3339 (it also takes a 'T' only); transactionAt
    // comes from Toss in one fixed form, so the edge cases never arise.
    private static OffsetDateTime parseAt(String s) {
        if (s == null) return null;
        try {
            return OffsetDateTime.parse(s);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
