package malkkeum.api.routes;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;

/**
 * A fake Toss Payments API on 127.0.0.1:0: confirm, lookup by orderId, cancel (with the refundableAmount and balance
 * rules), billing charge, and the transaction list. Every call is recorded with the secret its Basic header carried; a
 * test can queue one-shot replies per call kind. Port of tests/common/toss.rs.
 */
final class FakeToss implements AutoCloseable {
    static final String WINDOW_SK = "test_sk_window0001";
    static final String WINDOW_CK = "test_ck_window0001";
    static final String BILLING_SK = "test_sk_billing0001";
    static final String BILLING_CK = "test_ck_billing0001";
    static final String SECURITY_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    record Call(String kind, String path, String secret, Object body) {}

    final Map<String, Map<String, Object>> orders = new HashMap<>();
    final Map<String, Map<String, Object>> confirmAs = new HashMap<>();
    final Map<String, String> billingKeys = new HashMap<>();
    List<Object> transactions = new ArrayList<>();
    List<Object> billingTransactions = new ArrayList<>();
    boolean loseNextChargeAnswer;
    private final Map<String, Deque<Object[]>> script = new HashMap<>();
    final List<Call> calls = new ArrayList<>();
    private final HttpServer server;

    FakeToss() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String base() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    @Override
    public void close() { server.stop(0); }

    synchronized List<Call> callsOf(String kind) { return calls.stream().filter(c -> c.kind().equals(kind)).toList(); }

    synchronized void push(String kind, int status, Object body) { script.computeIfAbsent(kind, k -> new ArrayDeque<>()).add(new Object[] {status, body}); }

    synchronized void paid(String order, long amount) { orders.put(order, payment(order, "pk_" + order, amount)); }

    synchronized void set(String order, String key, Object value) { orders.get(order).put(key, value); }

    synchronized void reset() {
        orders.clear();
        confirmAs.clear();
        billingKeys.clear();
        transactions = new ArrayList<>();
        billingTransactions = new ArrayList<>();
        loseNextChargeAnswer = false;
        script.clear();
        calls.clear();
    }

    static Map<String, Object> payment(String order, String key, long amount) {
        return Json.obj("orderId", order, "paymentKey", key, "status", "DONE", "totalAmount", amount, "balanceAmount", amount, "currency", "KRW",
                "method", "카드", "card", Json.obj("amount", amount));
    }

    /** The Toss card values: both MIDs, the 보안 키, and the switch. */
    static Map<String, Object> card(boolean active) {
        return Json.obj("client_key", WINDOW_CK, "secret_key", WINDOW_SK, "billing_client_key", BILLING_CK, "billing_secret_key", BILLING_SK,
                "security_key", SECURITY_KEY, "active", active);
    }

    private record Reply(int status, Object body) {}

    private static Reply err(int status, String code) { return new Reply(status, Json.obj("code", code, "message", code)); }

    private static String secretOf(HttpExchange ex) {
        String raw = ex.getRequestHeaders().getFirst("authorization");
        if (raw == null || !raw.startsWith("Basic ")) return "";
        try {
            String s = new String(Base64.getDecoder().decode(raw.substring(6)), StandardCharsets.UTF_8);
            return s.endsWith(":") ? s.substring(0, s.length() - 1) : s;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private Reply enter(String kind, String path, String secret, Object body) {
        calls.add(new Call(kind, path, secret, body));
        Deque<Object[]> q = script.get(kind);
        if (q != null && !q.isEmpty()) {
            Object[] r = q.poll();
            return new Reply((Integer) r[0], r[1]);
        }
        return !secret.equals(WINDOW_SK) && !secret.equals(BILLING_SK) ? err(401, "UNAUTHORIZED_KEY") : null;
    }

    private static long i64(Object v, String k, long dflt) { return Json.at(v, k) instanceof Long l ? l : dflt; }

    private void handle(HttpExchange ex) throws IOException {
        Reply r;
        synchronized (this) {
            r = route(ex);
        }
        byte[] out = SerdeJson.bytes(r.body());
        ex.getResponseHeaders().add("content-type", "application/json");
        ex.sendResponseHeaders(r.status(), out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    private Reply route(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getRawPath();
        String query = ex.getRequestURI().getRawQuery();
        byte[] raw = ex.getRequestBody().readAllBytes();
        Object body = raw.length == 0 ? null : SerdeJson.parse(new String(raw, StandardCharsets.UTF_8));
        String secret = secretOf(ex);
        String[] seg = path.split("/");
        if (method.equals("POST") && path.equals("/v1/payments/confirm")) {
            Reply e = enter("confirm", path, secret, body);
            if (e != null) return e;
            String order = Json.str(body, "orderId");
            if (orders.containsKey(order)) return err(400, "ALREADY_PROCESSED_PAYMENT");
            Map<String, Object> p = payment(order, Json.str(body, "paymentKey"), i64(body, "amount", 0));
            Map<String, Object> extra = confirmAs.get(order);
            if (extra != null) p.putAll(extra);
            orders.put(order, p);
            return new Reply(200, p);
        }
        if (method.equals("GET") && path.startsWith("/v1/payments/orders/")) {
            String id = java.net.URLDecoder.decode(path.substring("/v1/payments/orders/".length()), StandardCharsets.UTF_8);
            Reply e = enter("order", path, secret, null);
            if (e != null) return e;
            Map<String, Object> p = orders.get(id);
            return p == null ? err(404, "NOT_FOUND_PAYMENT") : new Reply(200, new TreeMap<>(p));
        }
        if (method.equals("POST") && seg.length == 5 && seg[2].equals("payments") && seg[4].equals("cancel")) {
            String key = java.net.URLDecoder.decode(seg[3], StandardCharsets.UTF_8);
            Reply e = enter("cancel", path, secret, body);
            if (e != null) return e;
            Map<String, Object> p = orders.values().stream().filter(o -> key.equals(o.get("paymentKey"))).findFirst().orElse(null);
            if (p == null) return err(404, "NOT_FOUND_PAYMENT");
            long left = i64(p, "balanceAmount", 0);
            long amount = i64(body, "cancelAmount", left);
            Object refundable = Json.at(body, "refundableAmount");
            if (refundable instanceof Long rf && rf != left) return err(400, "NOT_MATCHES_REFUNDABLE_AMOUNT");
            if (left == 0) return err(400, "ALREADY_CANCELED_PAYMENT");
            if (amount > left) return err(403, "NOT_CANCELABLE_AMOUNT");
            p.put("balanceAmount", left - amount);
            p.put("status", left == amount ? "CANCELED" : "PARTIAL_CANCELED");
            return new Reply(200, new TreeMap<>(p));
        }
        if (method.equals("POST") && seg.length == 4 && seg[2].equals("billing")) {
            String key = java.net.URLDecoder.decode(seg[3], StandardCharsets.UTF_8);
            Reply e = enter("charge", path, secret, body);
            if (e != null) return e;
            if (!java.util.Objects.equals(billingKeys.get(key), Json.str(body, "customerKey"))) return err(400, "NOT_MATCHES_CUSTOMER_KEY");
            String order = Json.str(body, "orderId");
            if (orders.containsKey(order)) return err(400, "DUPLICATED_ORDER_ID");
            Map<String, Object> p = payment(order, "pk_" + order, i64(body, "amount", 0));
            orders.put(order, p);
            if (loseNextChargeAnswer) {
                loseNextChargeAnswer = false;
                return err(500, "FAILED_INTERNAL_SYSTEM_PROCESSING");
            }
            return new Reply(200, new TreeMap<>(p));
        }
        if (method.equals("GET") && path.equals("/v1/transactions")) {
            Reply e = enter("transactions", path + "?" + (query == null ? "" : query), secret, null);
            if (e != null) return e;
            return new Reply(200, secret.equals(BILLING_SK) ? billingTransactions : transactions);
        }
        return err(404, "NOT_FOUND");
    }
}
