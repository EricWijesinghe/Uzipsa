package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Differential check of the console routes (admin_content, setup, settings, notify templates, privacy requests, audit,
 * integrations) on one database: each request goes to the reference server, then to the server under test; status,
 * contract headers and body must match (request ids normalised). Writes in here answer the same when sent twice.
 */
class ConsoleParityTest extends ConsoleSuite {
    private static final List<String> HEADERS = List.of("content-type", "cache-control", "vary", "allow", "x-brand-version", "connection");
    private static final String JSON = "application/json";
    private Target ref;

    @BeforeEach
    void needsTwoServers() {
        ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
        Target.awaitSameBrand(app, ref);
    }

    private record Case(String method, String path, String body, String[] headers) {
        @Override public String toString() { return method + " " + path + (body == null ? "" : " " + body); }
    }

    /** As the console sends it: bearer plus a fresh step-up. */
    private static Case as(String token, String method, String path, String body) {
        List<String> h = new ArrayList<>();
        if (token != null) h.addAll(List.of("authorization", "Bearer " + token, "x-step-up", Common.stepupFor(token)));
        if (body != null) h.addAll(List.of("content-type", JSON));
        return new Case(method, path, body, h.toArray(String[]::new));
    }

    private static Case noStepUp(String token, String method, String path, String body) {
        return new Case(method, path, body, new String[] {"authorization", "Bearer " + token, "content-type", JSON});
    }

    private String diff(Case c) {
        Target.Response b = ref.send(c.method(), c.path(), c.body(), Common.freshStepups(c.headers()));
        Target.Response a = app.send(c.method(), c.path(), c.body(), Common.freshStepups(c.headers()));
        if (a.status() != b.status()) return c + ": status " + a.status() + " vs reference " + b.status() + " (" + a.text() + " | " + b.text() + ")";
        Map<String, List<String>> ha = headers(a);
        Map<String, List<String>> hb = headers(b);
        if (Target.knownConnectionClose(a, b)) {
            ha.remove("connection");
            hb.remove("connection");
        }
        if (!ha.equals(hb)) return c + ": headers " + ha + " vs " + hb;
        String na = normalised(a);
        String nb = normalised(b);
        if (a.status() == 200 && c.method().equals("GET") && c.path().equals("/v1/admin/pros")) na = withoutKind(na);
        if (a.status() == 200 && c.method().equals("GET") && c.path().matches("/v1/admin/bookings/[0-9a-f-]{36}")) na = withoutOffice(na);
        if (!na.isEmpty() && !nb.isEmpty() && a.header("content-type") != null && a.header("content-type").startsWith(JSON)) {
            // Same JSON value: object key order is not part of the contract for these bodies.
            if (Common.JSON.readTree(na).equals(Common.JSON.readTree(nb))) return null;
        }
        return na.equals(nb) ? null : c + ": body " + na + " vs " + nb;
    }

    private static Map<String, List<String>> headers(Target.Response r) {
        Map<String, List<String>> out = new TreeMap<>();
        for (String h : HEADERS) if (r.headers().containsKey(h)) out.put(h, r.headers().get(h));
        return out;
    }

    /**
     * Uzipsa only (parity/replay/README.md, intentional differences): each admin pro row carries pros.kind, which Rust has
     * not got. Exactly that field is taken out of every Java row (each must have it); the rest is compared as usual.
     */
    private static String withoutKind(String body) {
        JsonNode rows = Common.JSON.readTree(body);
        for (JsonNode row : rows) {
            assertTrue(row.has("kind"), "kind on every pro row: " + body);
            ((ObjectNode) row).remove("kind");
        }
        return rows.toString();
    }

    /**
     * Uzipsa only (parity/replay/README.md, intentional differences): the admin booking detail carries an {@code office}
     * object (payment_mode, stage, depositor, the office money switch, M2.4) that Rust has not got. Exactly that key is
     * taken out of the Java body (it must be there); the rest is compared as usual.
     */
    private static String withoutOffice(String body) {
        JsonNode detail = Common.JSON.readTree(body);
        assertTrue(detail.has("office"), "office on the admin booking detail: " + body);
        ((ObjectNode) detail).remove("office");
        return detail.toString();
    }

    private static String normalised(Target.Response r) {
        String id = r.header("x-request-id");
        return id == null ? r.text() : r.text().replace(id, "<request-id>");
    }

    private void same(List<Case> cases) {
        List<String> diffs = new ArrayList<>();
        for (Case c : cases) {
            String d = diff(c);
            if (d != null) diffs.add(d);
        }
        assertEquals(List.of(), diffs);
    }

    /** Rows for the lists to show: a customer, a pro, a booking with a settlement, a news item, a privacy request. */
    private void seed(String admin) {
        Customer c = customer("010-7800-0001");
        UUID pro = Common.one("INSERT INTO pros (phone, name, team_name, status) VALUES ('01078000002', '박청소', '깨끗팀', 'pending') RETURNING id");
        UUID booking = Common.one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount, pro_id)
                 VALUES ('BK-PAR-1', $1, 'studio', '{}'::jsonb, '11680', '2026-03-15', 10, 3, 10000, 10000, 0, $2) RETURNING id""", c.user(), pro);
        sql("INSERT INTO settlements (booking_id, pro_id, gross, fee, net, state) VALUES ($1, $2, 10000, 1000, 9000, 'pending')", booking, pro);
        Common.Res r = Common.call(app, "POST", "/v1/admin/content", admin, AdminContentTest.item("notice", "소식", true));
        assertEquals(200, r.status(), r.toString());
        sql("INSERT INTO audit_log (actor_role, action, target) VALUES ('system', 'seed.parity', 'A')");
    }

    @Test
    void readsMatch() {
        String admin = tok(owner());
        String consultant = tok(consultant());
        seed(admin);
        List<Case> cases = new ArrayList<>();
        for (String p : List.of("/v1/admin/services", "/v1/admin/slot-capacity", "/v1/admin/quote-formula", "/v1/admin/peak-pricing",
                "/v1/admin/quality-thresholds", "/v1/admin/content", "/v1/admin/content?kind=notice", "/v1/admin/content?kind=nope",
                "/v1/admin/pros", "/v1/admin/settlements", "/v1/admin/settlements?state=pending", "/v1/admin/settlements?state=nope",
                "/v1/admin/notify-templates", "/v1/admin/settings/business", "/v1/admin/settings/marketing", "/v1/admin/settings/points",
                "/v1/admin/settings/quality", "/v1/admin/settings/ops", "/v1/admin/settings/nope", "/v1/admin/privacy/customers?phone=010-7800-0001",
                "/v1/admin/privacy/customers?phone=12", "/v1/admin/privacy/requests", "/v1/admin/setup", "/v1/admin/config",
                "/v1/admin/audit?target=A", "/v1/admin/audit?limit=0", "/v1/admin/audit?cursor=junk", "/v1/admin/audit?action=seed.parity")) {
            cases.add(as(admin, "GET", p, null));
            cases.add(as(consultant, "GET", p, null));
            cases.add(as(null, "GET", p, null));
        }
        for (String p : List.of("/v1/setup", "/v1/brand", "/v1/brand/manifest/customer", "/v1/brand/manifest/console", "/v1/brand/manifest/nope")) {
            cases.add(as(null, "GET", p, null));
        }
        same(cases);
    }

    @Test
    void errorsMatch() {
        String admin = tok(owner());
        String consultant = tok(consultant());
        String id = UUID.randomUUID().toString();
        List<Case> cases = new ArrayList<>(List.of(
                as(admin, "PUT", "/v1/admin/services/no_such", "{\"name\":\"x\",\"base_price\":1000,\"active\":true}"),
                as(admin, "POST", "/v1/admin/services", "{}"),
                as(admin, "POST", "/v1/admin/services", "not json"),
                as(admin, "PUT", "/v1/admin/slot-capacity", "[[24,1]]"),
                as(admin, "PUT", "/v1/admin/slot-capacity", "[[9]]"),
                as(admin, "PUT", "/v1/admin/slot-capacity", "{\"9\":3}"),
                as(admin, "PUT", "/v1/admin/quote-formula", "{}"),
                as(admin, "PUT", "/v1/admin/peak-pricing", "{\"junk\":1}"),
                as(admin, "PUT", "/v1/admin/quality-thresholds", "{\"warning_below\":10,\"pause_below\":90}"),
                as(admin, "PUT", "/v1/admin/cancel-policy", "{\"tiers\":[{\"min_days\":3,\"percent\":50},{\"min_days\":1,\"percent\":0}],\"min_fee\":0,\"reschedule_min_days\":1}"),
                as(admin, "POST", "/v1/admin/coupons", "{\"name\":\"x\",\"amount\":100}"),
                as(admin, "POST", "/v1/admin/coupons", "{\"name\":\"x\",\"amount\":0,\"all_customers\":true}"),
                as(admin, "PUT", "/v1/admin/content/" + id, "{\"kind\":\"notice\",\"slug\":null,\"title\":{\"ko\":\"t\"},\"body\":{},\"image_url\":null,\"link\":null,\"sort_order\":0,\"active\":true}"),
                as(admin, "DELETE", "/v1/admin/content/" + id, null),
                as(admin, "PUT", "/v1/admin/content/not-a-uuid", "{}"),
                as(admin, "POST", "/v1/admin/pros/" + id + "/status", "{\"status\":\"pending\"}"),
                as(admin, "POST", "/v1/admin/pros/" + id + "/status", "{\"status\":\"pending\",\"extra\":1}"),
                as(admin, "POST", "/v1/admin/pros/" + id + "/status", "{\"status\":\"pending\",\"fee_bps\":6000}"),
                as(admin, "GET", "/v1/admin/pros/" + id + "/quality", null),
                as(admin, "GET", "/v1/admin/pros/" + id + "/profile", null),
                as(admin, "PUT", "/v1/admin/pros/" + id + "/profile", "{\"employment_type\":\"intern\"}"),
                noStepUp(admin, "POST", "/v1/admin/pros/" + id + "/payee-identifier/reveal", null),
                as(admin, "POST", "/v1/admin/settlements/" + id + "/hold", "{\"hold\":true}"),
                as(admin, "PUT", "/v1/admin/notify-templates/no.such.event/ko", "{\"title\":\"a\",\"body\":\"b\"}"),
                as(admin, "PUT", "/v1/admin/notify-templates/booking.confirmed/xx", "{\"title\":\"a\",\"body\":\"b\"}"),
                as(admin, "PUT", "/v1/admin/notify-templates/booking.confirmed/ko", "{\"title\":\"a\",\"body\":\"{예약번호\"}"),
                as(admin, "POST", "/v1/admin/notify-templates/preview", "{}"),
                as(consultant, "PUT", "/v1/admin/notify-templates/booking.confirmed/ko", "{\"title\":\"a\",\"body\":\"b\"}"),
                as(admin, "PUT", "/v1/admin/settings/business", "{\"values\":{\"visit_hour_start\":99}}"),
                as(admin, "PUT", "/v1/admin/settings/business", "{\"values\":{\"no_such_key\":1}}"),
                as(admin, "PUT", "/v1/admin/settings/business", "{\"values\":{\"consult_first\":\"yes\"}}"),
                as(admin, "PUT", "/v1/admin/settings/nope", "{\"values\":{}}"),
                as(consultant, "PUT", "/v1/admin/settings/business", "{\"values\":{}}"),
                as(admin, "PUT", "/v1/admin/setup/nope", "{}"),
                as(admin, "DELETE", "/v1/admin/setup/nope", null),
                as(admin, "POST", "/v1/admin/setup/nope/test", null),
                as(admin, "POST", "/v1/admin/setup/nope/lock", null),
                as(admin, "POST", "/v1/admin/setup/nope/unlock", null),
                as(admin, "PUT", "/v1/admin/setup/portone", "{}"),
                as(admin, "PUT", "/v1/admin/setup/tosspayments", "{\"junk\":1}"),
                noStepUp(admin, "PUT", "/v1/admin/setup/tosspayments", "{}"),
                as(consultant, "PUT", "/v1/admin/setup/business", "{}"),
                as(admin, "PUT", "/v1/admin/setup/payout/switch", "{}"),
                as(admin, "PUT", "/v1/admin/setup/review", "{}"),
                as(admin, "POST", "/v1/admin/privacy/customers/" + id + "/delete", "{}"),
                as(admin, "GET", "/v1/admin/privacy/customers/" + id + "/export", null),
                as(consultant, "GET", "/v1/admin/privacy/requests", null),
                as(admin, "PUT", "/v1/admin/config", "{\"junk\":1}"),
                as(null, "POST", "/v1/setup/admin", "{}"),
                as(admin, "GET", "/v1/admin/ai/settings", null),
                as(admin, "PUT", "/v1/admin/setup/ai", "{}"),
                as(admin, "PATCH", "/v1/admin/settings/business", "{}")));
        same(cases);
    }

    /** Writes that answer the same the second time: each is sent to the reference, then to the server under test. */
    @Test
    void repeatableWritesMatch() {
        String admin = tok(owner());
        same(List.of(
                as(admin, "PUT", "/v1/admin/settings/business", "{\"values\":{\"payment_request_hours\":24,\"visit_hour_start\":8,\"visit_hour_end\":18,"
                        + "\"consult_first\":true,\"auto_complete_visits\":false,\"max_open_quote_requests\":5}}"),
                as(admin, "GET", "/v1/admin/settings/business", null),
                as(admin, "PUT", "/v1/admin/quality-thresholds", "{\"warning_below\":75,\"pause_below\":60}"),
                as(admin, "PUT", "/v1/admin/notify-templates/booking.confirmed/ko", "{\"title\":\" 확정 \",\"body\":\"{예약번호} 예약이 확정됐어요\"}"),
                as(admin, "GET", "/v1/admin/notify-templates", null),
                as(admin, "POST", "/v1/admin/notify-templates/preview", "{\"kind\":\"booking.confirmed\",\"locale\":\"ko\",\"title\":\"t\",\"body\":\"{예약번호}\"}"),
                as(admin, "DELETE", "/v1/admin/notify-templates/booking.confirmed/ko", null),
                as(admin, "PUT", "/v1/admin/cancel-policy", "{\"tiers\":[{\"min_days\":3,\"percent\":0},{\"min_days\":1,\"percent\":50}],\"min_fee\":0,\"reschedule_min_days\":1}"),
                as(admin, "PUT", "/v1/admin/slot-capacity", "[[9,3],[10,null]]"),
                as(admin, "GET", "/v1/admin/slot-capacity", null)));
    }

    /**
     * routes/admin.rs (list, detail, quotes, status, cancel, inbox, admin thread routes, dashboard) and /metrics on both
     * servers. Every case answers the same when sent twice; writes that change a booking go to its own copy per server.
     */
    @Test
    void adminDeskMatches() {
        String admin = tok(owner());
        String consultant = tok(consultant());
        Customer c = customer("010-7800-0011");
        UUID open = deskBooking(c, "BK-DESK-0", 0, null);
        UUID thread = Common.one("INSERT INTO chat_threads (audience, user_id, booking_id, topic) VALUES ('customer', $1, $2, 'booking') RETURNING id", c.user(), open);
        sql("INSERT INTO chat_messages (thread_id, sender, kind, body) VALUES ($1, 'customer', 'text', '{\"text\":\"안녕\"}'::jsonb)", thread);
        sql("UPDATE chat_threads SET unread_staff = 1 WHERE id = $1", thread);
        UUID pro = Common.one("INSERT INTO pros (phone, name, team_name, status) VALUES ('01078000012', '김청소', '반짝팀', 'verified') RETURNING id");
        sql("INSERT INTO quotes (booking_id, pro_id, amount, note, state) VALUES ($1, $2, 50000, '가능', 'waiting')", open, pro);
        String id = open.toString();
        String unknown = UUID.randomUUID().toString();
        List<Case> cases = new ArrayList<>();
        for (String p : List.of("/v1/admin/dashboard", "/v1/admin/dashboard?view=home", "/v1/admin/bookings", "/v1/admin/bookings?stage=consult", "/v1/admin/bookings?stage=requested",
                "/v1/admin/bookings?stage=paid", "/v1/admin/bookings?stage=visits", "/v1/admin/bookings?stage=assigned", "/v1/admin/bookings?status=0",
                "/v1/admin/bookings?status=x", "/v1/admin/bookings?status=99999", "/v1/admin/bookings?limit=0", "/v1/admin/bookings?limit=1",
                "/v1/admin/bookings?cursor=junk", "/v1/admin/bookings?q=BK-DESK", "/v1/admin/bookings?q=%25", "/v1/admin/bookings?service=studio",
                "/v1/admin/bookings?from=2026-01-01&to=2026-12-31", "/v1/admin/bookings?from=bad", "/v1/admin/bookings/" + id,
                "/v1/admin/bookings/" + unknown, "/v1/admin/bookings/not-a-uuid", "/v1/admin/bookings/" + id + "/quotes", "/v1/admin/threads",
                "/v1/admin/threads?audience=partner", "/v1/admin/threads?audience=nope", "/v1/admin/threads/" + thread + "/messages",
                "/v1/admin/threads/" + unknown + "/messages")) {
            cases.add(as(admin, "GET", p, null));
            cases.add(as(consultant, "GET", p, null));
            cases.add(as(null, "GET", p, null));
        }
        cases.addAll(List.of(
                as(admin, "POST", "/v1/admin/threads/" + thread + "/read", null),
                as(admin, "POST", "/v1/admin/bookings/" + id + "/status", "{\"status\":-1}"),
                as(admin, "POST", "/v1/admin/bookings/" + id + "/status", "{\"status\":9}"),
                as(admin, "POST", "/v1/admin/bookings/" + id + "/status", "{\"status\":1}"),
                as(admin, "POST", "/v1/admin/bookings/" + id + "/status", "{\"status\":null}"),
                as(admin, "POST", "/v1/admin/bookings/" + id + "/status", "{}"),
                as(admin, "POST", "/v1/admin/bookings/" + unknown + "/status", "{\"status\":1}"),
                as(admin, "POST", "/v1/admin/bookings/" + id + "/cancel", "{\"refund_amount\":-1}"),
                as(admin, "POST", "/v1/admin/bookings/" + id + "/cancel", "{\"junk\":1}"),
                as(admin, "POST", "/v1/admin/bookings/" + id + "/cancel", "not json"),
                as(admin, "POST", "/v1/admin/bookings/" + unknown + "/cancel", "{}"),
                as(null, "POST", "/v1/admin/bookings/" + id + "/cancel", "{}"),
                as(admin, "POST", "/v1/admin/bookings/" + unknown + "/send-quote", "{\"final_price\":10000,\"override\":null}"),
                as(admin, "POST", "/v1/admin/bookings/" + unknown + "/send-quote", "{\"final_price\":10000,\"override\":false}"),
                as(admin, "DELETE", "/v1/admin/bookings/" + id, null),
                // An Idempotency-Key answer that is not stored: status and JSON content type kept, body empty (idempotency.rs::finish).
                new Case("POST", "/v1/bookings", "{\"x\":1}", new String[] {"content-type", JSON, "idempotency-key", "abc"}),
                new Case("POST", "/v1/bookings", "{\"x\":1}", new String[] {"content-type", JSON, "idempotency-key", "abc", "authorization", "Bearer garbage"}),
                new Case("POST", "/v1/admin/bookings/" + id + "/cancel", "{}", new String[] {"content-type", JSON, "idempotency-key", "abc"})));
        same(cases);
        // A write on its own copy per server: the answers match once ids, numbers and times are normalised.
        samePair(c, admin, 1, null, "/status", "{\"status\":2,\"team_name\":\" 깨끗팀 \"}");
        samePair(c, admin, 1, null, "/status", "{\"status\":3}");
        samePair(c, admin, 2, "반짝팀", "/status", "{\"status\":1}");
        samePair(c, admin, 1, null, "/cancel", "{\"refund_amount\":0}");
        samePair(c, admin, 0, null, "/cancel", "{}");
        // /metrics: counts differ between the two processes, so only the access answer and content type are compared.
        Target.Response mr = ref.send("GET", "/metrics", null);
        Target.Response ma = app.send("GET", "/metrics", null);
        assertEquals(mr.status(), ma.status(), "metrics status");
        assertEquals(mr.header("content-type"), ma.header("content-type"), "metrics content type");
    }

    private static UUID deskBooking(Customer c, String number, int status, String team) {
        return Common.one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount, team_name)
                 VALUES ($1, $2, 'studio', '{}'::jsonb, '11680', '2026-03-16', 9, $3::smallint, 30000, 30000, 0, $4) RETURNING id""", number, c.user(), (short) status, team);
    }

    private static final java.util.regex.Pattern TS = java.util.regex.Pattern.compile("\\d{4}-\\d{2}-\\d{2}T[0-9:.]+(Z|[+-]\\d{2}:\\d{2})");

    private void samePair(Customer c, String admin, int status, String team, String action, String body) {
        String tag = "BK-PAIR-" + UUID.randomUUID().toString().substring(0, 8);
        UUID forRef = deskBooking(c, tag + "-R", status, team);
        UUID forApp = deskBooking(c, tag + "-A", status, team);
        Case cr = as(admin, "POST", "/v1/admin/bookings/" + forRef + action, body);
        Case ca = as(admin, "POST", "/v1/admin/bookings/" + forApp + action, body);
        Target.Response b = ref.send(cr.method(), cr.path(), cr.body(), Common.freshStepups(cr.headers()));
        Target.Response a = app.send(ca.method(), ca.path(), ca.body(), Common.freshStepups(ca.headers()));
        String nb = TS.matcher(normalised(b).replace(forRef.toString(), "<id>").replace(tag + "-R", "<number>")).replaceAll("<ts>");
        String na = TS.matcher(normalised(a).replace(forApp.toString(), "<id>").replace(tag + "-A", "<number>")).replaceAll("<ts>");
        assertEquals(b.status(), a.status(), action + " " + body + ": " + na + " | " + nb);
        assertEquals(Common.JSON.readTree(nb), Common.JSON.readTree(na), action + " " + body);
        assertEquals(headers(b), headers(a), action + " " + body);
    }
}
