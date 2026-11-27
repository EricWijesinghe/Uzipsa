package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The money routes (checkouts, confirm, toss-confirm, the checkout lists, payment-request payment, Toss webhooks,
 * idempotent replays, the admin method switch) on one database with both servers in DEV_MODE (the dev payment fake).
 * Each scenario runs once against the reference server and once against the server under test, each on its own
 * customer and payment request written with SQL, and records every answer (status and body) and the money rows it left
 * (checkout, booking, payments, refund queue, disputes, cases, queued notices) with generated ids and times normalised.
 * The two records must be equal. Without CONTRACT_REFERENCE_URL the scenarios still run against the server under test.
 * Both servers: DEV_MODE=1, the same JWT_SECRET (CONTRACT_JWT_SECRET) and DATA_KEY, consult-first on (the default),
 * STAFF_MFA_REQUIRED=0 on a Rust build that still has staff second factors.
 */
class MoneyParityTest {
    private static final Pattern UUID_RE = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern TS_RE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?(Z|[+-]\\d{2}:\\d{2})");
    private static final String SERVICE = "j7a_clean";
    private static final String PRICING = "{\"type\":\"fixed\",\"price\":100000,\"minutes\":120}";
    private static Target app;
    private static Target ref;

    @BeforeAll
    static void setUp() {
        assumeTrue(Common.enabled(), "CONTRACT_DATABASE_URL / CONTRACT_JWT_SECRET not set");
        app = Target.underTest();
        ref = Target.reference().orElse(null);
        // Valid pricing: GET /v1/services decodes every active row, so an undecodable fixture would 500 it for every later suite.
        Common.exec("""
                INSERT INTO services (code, pricing) VALUES ($1, $2::jsonb)
                ON CONFLICT (code) DO UPDATE SET pricing = EXCLUDED.pricing, active = TRUE""", SERVICE, PRICING);
    }

    /** The fixture service leaves the catalogue: deleted when nothing points at it, else made inactive. */
    @AfterAll
    static void tearDown() {
        if (!Common.enabled()) return;
        Common.exec("UPDATE services SET active = FALSE WHERE code = $1", SERVICE);
        Common.exec("DELETE FROM services s WHERE s.code = $1 AND NOT EXISTS (SELECT 1 FROM bookings b WHERE b.service_code = s.code)", SERVICE);
    }

    /** One run's record: answers and rows, normalised. */
    static final class Log {
        final List<String> lines = new ArrayList<>();

        void add(String label, Object v) { lines.add(label + " = " + normal(String.valueOf(v))); }

        Common.Res res(String label, Common.Res r) {
            String body = r.body() == null ? "" : r.body().toString();
            lines.add(label + " -> " + r.status() + " " + normal(body.replaceAll("\"request_id\":\"[^\"]*\"", "\"request_id\":\"<rid>\"")));
            return r;
        }
    }

    static String normal(String s) {
        return TS_RE.matcher(UUID_RE.matcher(s).replaceAll("<uuid>")).replaceAll("<ts>").replaceAll("J7A\\d{10}", "<number>");
    }

    /** Runs the scenario on the reference (when set) and on the server under test, and compares the two records. */
    private static void parity(String name, java.util.function.BiConsumer<Target, Log> scenario) {
        Log a = new Log();
        scenario.accept(app, a);
        if (ref == null) return;
        Log b = new Log();
        scenario.accept(ref, b);
        List<String> diffs = new ArrayList<>();
        for (int i = 0; i < Math.max(a.lines.size(), b.lines.size()); i++) {
            String x = i < a.lines.size() ? a.lines.get(i) : "<none>";
            String y = i < b.lines.size() ? b.lines.get(i) : "<none>";
            if (!x.equals(y)) diffs.add("  java: " + x + "\n  rust: " + y);
        }
        assertTrue(diffs.isEmpty(), name + " differs:\n" + String.join("\n", diffs));
    }

    record Customer(UUID id, String token) {}

    static Customer customer() {
        String phone = "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L);
        UUID id = Common.one("INSERT INTO users (phone) VALUES ($1) RETURNING id", phone);
        return new Customer(id, Common.issueAccess(id, "customer", 0));
    }

    /** A consult-first booking with an open payment request (price, coupon discount, deadline, visit days out at 10:00) and its quote card. */
    static UUID request(UUID user, long price, long discount, long dueHours, int days) {
        String number = "J7A" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L);
        UUID id = Common.one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, deposit, discount, pay_due_at)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 10, 0, $5, $6, $7, $8) RETURNING id""",
                number, user, SERVICE, LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(days), price, price - discount, discount,
                OffsetDateTime.now(ZoneOffset.UTC).plusHours(dueHours));
        UUID thread = Common.one("INSERT INTO chat_threads (audience, user_id, booking_id, topic) VALUES ('customer', $1, $2, 'booking') RETURNING id", user, id);
        Common.exec("INSERT INTO chat_messages (thread_id, sender, kind, body) VALUES ($1, 'staff', 'quote', '{}'::jsonb)", thread);
        return id;
    }

    static String quote(UUID booking) {
        return String.valueOf(Common.<Object>one("""
                SELECT m.id FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
                 WHERE t.booking_id = $1 AND t.audience = 'customer' AND m.kind = 'quote' ORDER BY m.created_at DESC, m.id DESC LIMIT 1""", booking));
    }

    static Map<String, Object> card(UUID booking, long deposit, long price) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", "deposit");
        m.put("booking_id", booking.toString());
        m.put("method", "card");
        m.put("expected_deposit", deposit);
        m.put("expected_final_price", price);
        m.put("expected_quote_message_id", quote(booking));
        return m;
    }

    /** The money rows a booking and its checkouts left, in a fixed order. */
    static void rows(Log log, UUID user, UUID booking) {
        log.add("booking", Common.rows("SELECT status, paid_amount, balance_paid, pro_id IS NULL FROM bookings WHERE id = $1", booking));
        log.add("checkouts", Common.rows("""
                SELECT kind, method, amount, points, status, refund_reason, provider_payment_id, result_booking_id IS NOT NULL, virtual_account::text, gateway, draft::text
                  FROM checkouts WHERE booking_id = $1 ORDER BY created_at""", booking));
        log.add("payments", Common.rows("""
                SELECT kind, amount, refunded_amount, status, provider, provider_tx_id, idempotency_key FROM payments WHERE booking_id = $1 ORDER BY created_at""", booking));
        log.add("refunds", Common.rows("""
                SELECT r.provider, r.tx_id, r.amount, r.cancellable, r.attempts, r.done_at IS NOT NULL, r.review_required FROM refund_queue r
                  JOIN checkouts c ON c.id = r.checkout_id WHERE c.booking_id = $1 ORDER BY r.created_at""", booking));
        log.add("disputes", Common.rows("SELECT d.kind, d.provider_tx_id FROM disputes d JOIN payments p ON p.id = d.payment_id WHERE p.booking_id = $1 ORDER BY 2", booking));
        log.add("cases", Common.rows("SELECT kind, source, reporter_role, summary FROM cases WHERE booking_id = $1 ORDER BY created_at", booking));
        log.add("chat", Common.rows("""
                SELECT m.sender, m.kind, m.body::text FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id WHERE t.booking_id = $1 ORDER BY m.created_at""", booking));
        log.add("unread", Common.rows("SELECT unread_member, unread_staff FROM chat_threads WHERE booking_id = $1", booking));
        // What the customer is told: Rust stores the inbox row at once and deletes the outbox row after the push; this
        // port queues the outbox row for the outbox job (realtime slice). Either way it is one notice per kind here.
        log.add("notices", Common.rows("""
                SELECT kind FROM (SELECT kind FROM notifications WHERE owner_role = 'customer' AND owner_id = $1
                  UNION ALL SELECT kind FROM notification_outbox WHERE owner_role = 'customer' AND owner_id = $2 AND NOT stored) n ORDER BY kind""", user, user));
    }

    private static Common.Res post(Target t, String path, String token, Object body) { return Common.call(t, "POST", path, token, body); }

    private static String id(Common.Res r) { return r.body().path("id").asString(); }

    @Test
    void aCheckoutPaysTheRequestInFull() {
        parity("full payment", (t, log) -> {
            Customer c = customer();
            UUID b = request(c.id(), 80_000, 10_000, 48, 7);
            Common.Res intent = log.res("create", post(t, "/v1/checkouts", c.token(), card(b, 70_000, 80_000)));
            String ck = id(intent);
            log.res("confirm", post(t, "/v1/checkouts/" + ck + "/confirm", c.token(), Map.of("payment_id", "dev:card")));
            log.res("again", post(t, "/v1/checkouts/" + ck + "/confirm", c.token(), Map.of("payment_id", "dev:card")));
            log.res("toss again", post(t, "/v1/checkouts/" + ck + "/toss-confirm", null, Map.of("payment_key", "pk_1", "amount", 70_000)));
            log.res("next", post(t, "/v1/checkouts", c.token(), card(b, 70_000, 80_000)));
            log.res("list", Common.call(t, "GET", "/v1/checkouts", c.token(), null));
            log.res("list paid", Common.call(t, "GET", "/v1/checkouts?status=paid&limit=1", c.token(), null));
            rows(log, c.id(), b);
        });
    }

    @Test
    void cardBindingAndPaymentRequestRefusals() {
        parity("card binding", (t, log) -> {
            Customer c = customer();
            UUID b = request(c.id(), 45_000, 5_000, 48, 9);
            log.res("stale", post(t, "/v1/checkouts", c.token(), card(b, 45_000, 45_000)));
            log.res("partial", post(t, "/v1/checkouts", c.token(), Map.of("kind", "deposit", "booking_id", b.toString(), "method", "card", "expected_deposit", 40_000)));
            log.res("no card", post(t, "/v1/checkouts", c.token(), Map.of("kind", "deposit", "booking_id", b.toString(), "method", "card")));
            UUID zero = request(c.id(), 45_000, 45_000, 48, 7);
            log.res("zero", post(t, "/v1/checkouts", c.token(), card(zero, 0, 45_000)));
            Map<String, Object> seen = new LinkedHashMap<>(card(zero, 0, 45_000));
            seen.remove("kind");
            seen.remove("booking_id");
            seen.remove("method");
            log.res("free", post(t, "/v1/bookings/" + zero + "/deposit", c.token(), seen));
            log.res("free again", post(t, "/v1/bookings/" + zero + "/deposit", c.token(), Map.of()));
            log.res("balance", post(t, "/v1/bookings/" + zero + "/balance", c.token(), Map.of("payment_method_id", UUID.randomUUID().toString())));
            UUID needs = request(c.id(), 45_000, 0, 48, 7);
            log.res("needs card", post(t, "/v1/bookings/" + needs + "/deposit", c.token(), Map.of()));
            log.res("unknown card", post(t, "/v1/bookings/" + needs + "/deposit", c.token(), Map.of("payment_method_id", UUID.randomUUID().toString())));
            rows(log, c.id(), b);
            rows(log, c.id(), zero);
            rows(log, c.id(), needs);
        });
    }

    @Test
    void latePaymentsAreRefunded() {
        parity("late payments", (t, log) -> {
            Customer c = customer();
            UUID deadline = request(c.id(), 45_000, 0, 48, 7);
            String ck1 = id(log.res("create 1", post(t, "/v1/checkouts", c.token(), card(deadline, 45_000, 45_000))));
            Common.exec("UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", deadline);
            log.res("past deadline", post(t, "/v1/checkouts/" + ck1 + "/confirm", c.token(), Map.of("payment_id", "dev:card")));
            log.res("replay", post(t, "/v1/checkouts/" + ck1 + "/confirm", c.token(), Map.of("payment_id", "dev:card")));
            UUID started = request(c.id(), 45_000, 0, 48, 7);
            String ck2 = id(log.res("create 2", post(t, "/v1/checkouts", c.token(), card(started, 45_000, 45_000))));
            Common.exec("UPDATE bookings SET visit_date = (now() AT TIME ZONE 'Asia/Seoul')::date - 1 WHERE id = $1", started);
            log.res("visit started", post(t, "/v1/checkouts/" + ck2 + "/confirm", c.token(), Map.of("payment_id", "dev:card")));
            UUID repriced = request(c.id(), 45_000, 0, 48, 7);
            String ck3 = id(log.res("create 3", post(t, "/v1/checkouts", c.token(), card(repriced, 45_000, 45_000))));
            Common.exec("UPDATE bookings SET deposit = 46000, final_price = 46000 WHERE id = $1", repriced);
            log.res("re-priced", post(t, "/v1/checkouts/" + ck3 + "/confirm", c.token(), Map.of("payment_id", ck3)));
            UUID expired = request(c.id(), 45_000, 0, 48, 7);
            String ck4 = id(log.res("create 4", post(t, "/v1/checkouts", c.token(), card(expired, 45_000, 45_000))));
            Common.exec("UPDATE checkouts SET expires_at = now() - interval '1 minute', points = 1000 WHERE id = $1::uuid", ck4);
            log.res("late, fails under lock", post(t, "/v1/checkouts/" + ck4 + "/confirm", c.token(), Map.of("payment_id", ck4)));
            log.res("late replay", post(t, "/v1/checkouts/" + ck4 + "/confirm", c.token(), Map.of("payment_id", ck4)));
            for (UUID b : List.of(deadline, started, repriced, expired)) rows(log, c.id(), b);
        });
    }

    @Test
    void paymentsBindToTheirCheckout() {
        parity("binding", (t, log) -> {
            Customer c = customer();
            UUID first = request(c.id(), 30_000, 0, 48, 7);
            String a = id(post(t, "/v1/checkouts", c.token(), card(first, 30_000, 30_000)));
            log.res("pay a", post(t, "/v1/checkouts/" + a + "/confirm", c.token(), Map.of("payment_id", a)));
            UUID second = request(c.id(), 30_000, 0, 48, 8);
            String b = id(post(t, "/v1/checkouts", c.token(), card(second, 30_000, 30_000)));
            Common.exec("UPDATE checkouts SET amount = amount + 1000 WHERE id = $1::uuid", b);
            for (String foreign : List.of(a, "dev:paid:" + a, "pay-123", "dev:paid:junk")) {
                log.res("foreign " + foreign.replace(a, "A"), post(t, "/v1/checkouts/" + b + "/confirm", c.token(), Map.of("payment_id", foreign)));
            }
            UUID third = request(c.id(), 20_000, 0, 48, 9);
            String d = id(post(t, "/v1/checkouts", c.token(), card(third, 20_000, 20_000)));
            log.res("dev paid", post(t, "/v1/checkouts/" + d + "/confirm", c.token(), Map.of("payment_id", "dev:paid")));
            log.res("dev paid again", post(t, "/v1/checkouts/" + d + "/confirm", c.token(), Map.of("payment_id", "dev:paid:" + d)));
            UUID fourth = request(c.id(), 50_000, 0, 48, 10);
            String va = id(post(t, "/v1/checkouts", c.token(), card(fourth, 50_000, 50_000)));
            log.res("virtual account", post(t, "/v1/checkouts/" + va + "/confirm", c.token(), Map.of("payment_id", "dev:va")));
            log.res("va list", Common.call(t, "GET", "/v1/checkouts?status=awaiting_deposit", c.token(), null));
            UUID fifth = request(c.id(), 10_000, 0, 48, 11);
            String f = id(post(t, "/v1/checkouts", c.token(), card(fifth, 10_000, 10_000)));
            log.res("failed", post(t, "/v1/checkouts/" + f + "/confirm", c.token(), Map.of("payment_id", "dev:failed")));
            log.res("cancelled", post(t, "/v1/checkouts/" + f + "/confirm", c.token(), Map.of("payment_id", "dev:cancelled")));
            log.res("kakaopay", post(t, "/v1/checkouts/" + f + "/confirm", c.token(), Map.of("payment_id", "dev:kakaopay")));
            for (UUID x : List.of(first, second, third, fourth, fifth)) rows(log, c.id(), x);
        });
    }

    @Test
    void webhooksSettleOnceAndIgnoreTheRest() {
        parity("webhooks", (t, log) -> {
            Customer c = customer();
            UUID b = request(c.id(), 33_000, 0, 48, 7);
            String ck = id(post(t, "/v1/checkouts", c.token(), card(b, 33_000, 33_000)));
            Map<String, Object> done = Map.of("eventType", "PAYMENT_STATUS_CHANGED", "data", Map.of("orderId", ck, "status", "DONE"));
            log.res("done", post(t, "/v1/webhooks/tosspayments", null, done));
            log.res("done again", post(t, "/v1/webhooks/tosspayments", null, done));
            Common.exec("UPDATE payments SET refunded_amount = 1000, status = 'partially_refunded' WHERE booking_id = $1", b);
            log.res("partial", post(t, "/v1/webhooks/tosspayments", null, Map.of("eventType", "PAYMENT_STATUS_CHANGED", "data", Map.of("orderId", ck, "status", "PARTIAL_CANCELED"))));
            log.res("deposit callback", post(t, "/v1/webhooks/tosspayments", null, Map.of("status", "DONE", "orderId", ck, "secret", "s")));
            log.res("unknown order", post(t, "/v1/webhooks/tosspayments", null, Map.of("eventType", "PAYMENT_STATUS_CHANGED", "data", Map.of("orderId", "nobody-1"))));
            log.res("other event", post(t, "/v1/webhooks/tosspayments", null, Map.of("eventType", "BILLING_DELETED", "data", Map.of("billingKey", "k"))));
            log.res("bad json", post(t, "/v1/webhooks/tosspayments", null, "{nope"));
            log.res("payout hint", post(t, "/v1/webhooks/toss", null, Map.of("eventType", "payout.changed")));
            log.res("portone gone", post(t, "/v1/webhooks/portone", null, Map.of()));
            rows(log, c.id(), b);
        });
    }

    @Test
    void requestRefusalsMatch() {
        parity("refusals", (t, log) -> {
            Customer c = customer();
            UUID b = request(c.id(), 10_000, 0, 48, 7);
            String bs = b.toString();
            log.res("bad method", post(t, "/v1/checkouts", c.token(), Map.of("kind", "deposit", "booking_id", bs, "method", "bitcoin")));
            log.res("no kind", post(t, "/v1/checkouts", c.token(), Map.of("booking_id", bs, "method", "card")));
            log.res("unknown kind", post(t, "/v1/checkouts", c.token(), Map.of("kind", "tip", "booking_id", bs, "method", "card")));
            log.res("number kind", post(t, "/v1/checkouts", c.token(), Map.of("kind", 3, "booking_id", bs, "method", "card")));
            log.res("null points", post(t, "/v1/checkouts", c.token(), "{\"kind\":\"balance\",\"booking_id\":\"" + bs + "\",\"method\":\"card\",\"points\":null}"));
            log.res("float points", post(t, "/v1/checkouts", c.token(), "{\"kind\":\"balance\",\"booking_id\":\"" + bs + "\",\"method\":\"card\",\"points\":1.5}"));
            log.res("syntax", post(t, "/v1/checkouts", c.token(), "{\"kind\":"));
            log.res("array", post(t, "/v1/checkouts", c.token(), "[]"));
            log.res("balance", post(t, "/v1/checkouts", c.token(), Map.of("kind", "balance", "booking_id", bs, "method", "card")));
            log.res("booking", post(t, "/v1/checkouts", c.token(), Map.of("kind", "booking", "method", "card", "booking",
                    Map.of("service_code", "x", "address_id", UUID.randomUUID().toString(), "visit_date", "2030-01-01", "start_hour", 9))));
            log.res("booking bad hour", post(t, "/v1/checkouts", c.token(), Map.of("kind", "booking", "method", "card", "booking",
                    Map.of("service_code", "x", "address_id", UUID.randomUUID().toString(), "visit_date", "2030-01-01", "start_hour", 300))));
            log.res("points off", post(t, "/v1/checkouts", c.token(), Map.of("kind", "deposit", "booking_id", bs, "method", "card", "points", 500)));
            log.res("negative points", post(t, "/v1/checkouts", c.token(), Map.of("kind", "deposit", "booking_id", bs, "method", "card", "points", -5)));
            Customer other = customer();
            log.res("not mine", post(t, "/v1/checkouts", other.token(), card(b, 10_000, 10_000)));
            log.res("anon", post(t, "/v1/checkouts", null, card(b, 10_000, 10_000)));
            log.res("no json", Common.call(t, "POST", "/v1/checkouts", c.token(), null));
            String ck = id(log.res("create", post(t, "/v1/checkouts", c.token(), card(b, 10_000, 10_000))));
            log.res("other's confirm", post(t, "/v1/checkouts/" + ck + "/confirm", other.token(), Map.of("payment_id", "dev:card")));
            log.res("not found id", post(t, "/v1/checkouts/nope", c.token(), Map.of("payment_id", "x")));
            log.res("bad path", post(t, "/v1/checkouts/not-a-uuid/confirm", c.token(), Map.of("payment_id", "x")));
            log.res("missing field", post(t, "/v1/checkouts/" + ck + "/confirm", c.token(), Map.of()));
            log.res("toss bad key", post(t, "/v1/checkouts/" + ck + "/toss-confirm", null, Map.of("payment_key", "a b", "amount", 10_000)));
            log.res("toss wrong amount", post(t, "/v1/checkouts/" + ck + "/toss-confirm", null, Map.of("payment_key", "pk", "amount", 9_000)));
            log.res("toss unknown", post(t, "/v1/checkouts/" + UUID.randomUUID() + "/toss-confirm", null, Map.of("payment_key", "pk", "amount", 1)));
            log.res("toss declined", post(t, "/v1/checkouts/" + ck + "/toss-confirm", null, Map.of("payment_key", "dev:failed", "amount", 10_000)));
            log.res("toss paid", post(t, "/v1/checkouts/" + ck + "/toss-confirm", null, Map.of("payment_key", "pk_1", "amount", 10_000)));
            log.res("bad status", Common.call(t, "GET", "/v1/checkouts?status=nope", c.token(), null));
            log.res("bad limit", Common.call(t, "GET", "/v1/checkouts?limit=0", c.token(), null));
            log.res("bad cursor", Common.call(t, "GET", "/v1/checkouts?cursor=zz", c.token(), null));
            log.res("anon list", Common.call(t, "GET", "/v1/checkouts", null, null));
            log.res("customer admin list", Common.call(t, "GET", "/v1/admin/checkouts", c.token(), null));
            rows(log, c.id(), b);
        });
    }

    @Test
    void idempotentReplays() {
        parity("replays", (t, log) -> {
            Customer c = customer();
            UUID b = request(c.id(), 12_000, 0, 48, 7);
            String key = "j7a-" + UUID.randomUUID();
            Common.Res first = keyed(t, "/v1/checkouts", c.token(), card(b, 12_000, 12_000), key);
            log.res("first", first);
            log.res("replay", keyed(t, "/v1/checkouts", c.token(), card(b, 12_000, 12_000), key));
            log.add("same body", first.body().equals(keyed(t, "/v1/checkouts", c.token(), card(b, 12_000, 12_000), key).body()));
            log.res("reused", keyed(t, "/v1/checkouts", c.token(), card(b, 12_000, 12_001), key));
            String ck = id(first);
            String k2 = "j7a-" + UUID.randomUUID();
            log.res("confirm", keyed(t, "/v1/checkouts/" + ck + "/confirm", c.token(), Map.of("payment_id", "dev:card"), k2));
            log.res("confirm replay", keyed(t, "/v1/checkouts/" + ck + "/confirm", c.token(), Map.of("payment_id", "dev:card"), k2));
            UUID free = request(c.id(), 9_000, 9_000, 48, 7);
            String k3 = "j7a-" + UUID.randomUUID();
            log.res("free", keyed(t, "/v1/bookings/" + free + "/deposit", c.token(), Map.of(), k3));
            log.res("free replay", keyed(t, "/v1/bookings/" + free + "/deposit", c.token(), Map.of(), k3));
            log.add("keys", Common.rows("SELECT replace(scope, $1, 'U'), status FROM idempotency_keys WHERE key IN ($2, $3, $4) ORDER BY 1",
                    c.id().toString(), key, k2, k3));
            rows(log, c.id(), b);
        });
    }

    @Test
    void sharedKeysAndSavedCardRequests() {
        parity("shared keys and saved cards", (t, log) -> {
            Customer a = customer();
            Customer b = customer();
            String uri = "/v1/checkouts/" + UUID.randomUUID() + "/confirm";
            String key = "j7a-" + UUID.randomUUID();
            log.res("a", keyed(t, uri, a.token(), Map.of("payment_id", "pay_missing"), key));
            log.res("b, same key", keyed(t, uri, b.token(), Map.of("payment_id", "pay_missing"), key));
            log.add("scopes", Common.rows("SELECT count(DISTINCT scope) FROM idempotency_keys WHERE key = $1", key));
            // A request with a coupon: the card amount without it is a changed price; a started visit is expired.
            UUID coupon = request(a.id(), 45_000, 5_000, 48, 9);
            UUID started = request(a.id(), 45_000, 0, 48, 1);
            Common.exec("UPDATE bookings SET visit_date = visit_date - 2 WHERE id = $1", started);
            String card = UUID.randomUUID().toString();
            for (UUID bk : List.of(coupon, started)) {
                for (long due : new long[] {45_000, 40_000}) {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("payment_method_id", card);
                    body.put("expected_deposit", due);
                    body.put("expected_final_price", 45_000L);
                    body.put("expected_quote_message_id", quote(bk));
                    log.res((bk == coupon ? "coupon " : "started ") + due, post(t, "/v1/bookings/" + bk + "/deposit", a.token(), body));
                }
            }
            rows(log, a.id(), coupon);
            rows(log, a.id(), started);
        });
    }

    private static Common.Res keyed(Target t, String path, String token, Object body, String key) {
        Target.Response r = t.send("POST", path, Common.json(body), "content-type", "application/json", "authorization", "Bearer " + token,
                "idempotency-key", key);
        tools.jackson.databind.JsonNode parsed = r.body().length == 0 ? tools.jackson.databind.node.NullNode.getInstance() : Common.JSON.readTree(r.body());
        String replayed = r.header("idempotent-replayed");
        return new Common.Res(r.status(), replayed == null ? parsed : Common.JSON.createObjectNode().put("replayed", replayed).set("body", parsed));
    }

    @Test
    void paymentMethodSwitch() {
        parity("payment methods", (t, log) -> {
            String admin = (String) Common.staffToken("staff_admin")[0];
            String consultant = (String) Common.staffToken("staff_consultant")[0];
            log.res("list", Common.call(t, "GET", "/v1/admin/payment-methods", admin, null));
            log.res("consultant", Common.call(t, "GET", "/v1/admin/payment-methods", consultant, null));
            log.res("empty", Common.call(t, "PUT", "/v1/admin/payment-methods", admin, Map.of("enabled", List.of())));
            log.res("unknown", Common.call(t, "PUT", "/v1/admin/payment-methods", admin, Map.of("enabled", List.of("card", "cash"))));
            log.res("extra field", Common.call(t, "PUT", "/v1/admin/payment-methods", admin, Map.of("enabled", List.of("card"), "x", 1)));
            try {
                log.res("save", Common.call(t, "PUT", "/v1/admin/payment-methods", admin, Map.of("enabled", List.of("transfer", "card", "card"))));
                log.add("stored", Common.rows("SELECT value::text FROM settings WHERE key = 'payment_methods'"));
                log.res("offered", Common.call(t, "GET", "/v1/payments/methods?gateways=tosspayments", null, null));
                log.res("old app", Common.call(t, "GET", "/v1/payments/methods", null, null));
                Customer c = customer();
                UUID b = request(c.id(), 10_000, 0, 48, 7);
                Map<String, Object> off = new LinkedHashMap<>(card(b, 10_000, 10_000));
                off.put("method", "kakaopay");
                log.res("switched off", post(t, "/v1/checkouts", c.token(), off));
                rows(log, c.id(), b);
                log.res("staff list", Common.call(t, "GET", "/v1/admin/checkouts?status=nope", consultant, null));
            } finally {
                Common.exec("DELETE FROM settings WHERE key = 'payment_methods'");
            }
            log.add("audit", Common.rows("SELECT action, target, data::text FROM audit_log WHERE action = 'payment_methods.update' ORDER BY created_at DESC LIMIT 1"));
        });
    }

    @Test
    void adminListShowsTheCheckout() {
        Customer c = customer();
        UUID b = request(c.id(), 15_000, 0, 48, 7);
        String ck = id(post(app, "/v1/checkouts", c.token(), card(b, 15_000, 15_000)));
        String staff = (String) Common.staffToken("staff_consultant")[0];
        Function<Target, String> row = t -> {
            Common.Res r = Common.call(t, "GET", "/v1/admin/checkouts?status=pending&limit=100", staff, null);
            assertEquals(200, r.status(), r.toString());
            for (var x : r.body()) if (x.path("id").asString().equals(ck)) return normal(x.toString());
            return "<missing>";
        };
        String mine = row.apply(app);
        assertTrue(mine.contains("\"amount\":15000"), mine);
        if (ref != null) assertEquals(row.apply(ref), mine, "both servers list the same row the same way");
    }
}
