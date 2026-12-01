package malkkeum.contract;

import static malkkeum.contract.Common.call;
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
 * Differential check of the booking, account, waitlist and case routes on one database: reads of the same rows go to
 * the reference server and to the server under test and must answer byte for byte (request ids aside); refusals
 * (guards, bad bodies, rule codes) must match in status, contract headers and body. State-changing calls that succeed
 * are made once, on the reference, so both servers read the same rows afterwards.
 */
class BookingParityTest {
    private static final List<String> HEADERS = List.of("content-type", "x-next-cursor", "allow", "x-brand-version");
    /** Uzipsa only (parity/replay/README.md): the export's booking rows also carry the intake record (M2.2); Rust has none. */
    private static final List<String> EXPORT_INTAKE_FIELDS = List.of("depositor_name", "visit_notes", "contract_snapshot", "intake_answers");
    final Target app = Target.underTest();
    private Target ref;

    @BeforeEach
    void needsTwoServers() {
        ref = Target.reference().orElse(null);
        assumeTrue(ref != null && Bk.enabled(), "CONTRACT_REFERENCE_URL, CONTRACT_DATABASE_URL, CONTRACT_JWT_SECRET and CONTRACT_DATA_KEY needed");
        Bk.reset();
        Target.awaitSameBrand(app, ref);
    }

    record Case(String method, String path, String token, String body) {
        @Override public String toString() { return method + " " + path + (body == null ? "" : " " + (body.length() > 80 ? body.substring(0, 80) + "…" : body)); }
    }

    private static Case as(String token, String method, String path, Object body) {
        return new Case(method, path, token, body == null ? null : body instanceof String s ? s : Common.json(body));
    }

    private static Target.Response send(Target t, Case c) {
        List<String> h = new ArrayList<>();
        if (c.token() != null) h.addAll(List.of("authorization", "Bearer " + c.token()));
        if (c.token() != null && Common.stepupFor(c.token()) != null) h.addAll(List.of("x-step-up", Common.stepupFor(c.token())));
        if (c.body() != null) h.addAll(List.of("content-type", "application/json"));
        return t.send(c.method(), c.path(), c.body(), h.toArray(String[]::new));
    }

    private static String normalised(Target.Response r, List<String> drop) {
        String id = r.header("x-request-id");
        String text = id == null ? r.text() : r.text().replace(id, "<request-id>");
        if (drop.isEmpty() || text.isEmpty()) return text;
        JsonNode n = Common.JSON.readTree(text);
        if (n instanceof ObjectNode o) for (String k : drop) if (o.has(k)) o.put(k, "<" + k + ">");
        if (n instanceof ObjectNode o && o.has("exported_at")) {
            for (JsonNode row : o.path("bookings")) if (row instanceof ObjectNode b) for (String k : EXPORT_INTAKE_FIELDS) b.remove(k);
        }
        return n.toString();
    }

    private String diff(Case c, List<String> drop) {
        Target.Response b = send(ref, c);
        Target.Response a = send(app, c);
        if (a.status() != b.status()) return c + ": status " + a.status() + " vs reference " + b.status() + " (" + a.text() + " | " + b.text() + ")";
        Map<String, List<String>> ha = new TreeMap<>();
        Map<String, List<String>> hb = new TreeMap<>();
        for (String h : HEADERS) {
            if (a.headers().containsKey(h)) ha.put(h, a.headers().get(h));
            if (b.headers().containsKey(h)) hb.put(h, b.headers().get(h));
        }
        if (!ha.equals(hb)) return c + ": headers " + ha + " vs " + hb;
        String na = normalised(a, drop);
        String nb = normalised(b, drop);
        if (a.status() == 200 && c.path().equals("/v1/me/export")) na = withoutLeads(na);
        return na.equals(nb) ? null : c + ": body\n  " + na + "\n vs\n  " + nb;
    }

    /**
     * Uzipsa only (parity/replay/README.md, intentional differences): the export lists the customer's consult requests
     * (leads, M2.6), which Rust has not got. Exactly that section is taken out of the Java answer; the rest is compared.
     */
    private static String withoutLeads(String body) {
        ObjectNode doc = (ObjectNode) Common.JSON.readTree(body);
        assertTrue(doc.path("leads").isArray(), "leads in the export: " + body);
        doc.remove("leads");
        return doc.toString();
    }

    private void same(List<Case> cases, List<String> drop) {
        List<String> diffs = new ArrayList<>();
        for (Case c : cases) {
            String d = diff(c, drop);
            if (d != null) diffs.add(d);
        }
        assertEquals(List.of(), diffs);
    }

    @Test
    void readsOfTheSameRowsMatch() {
        String desk = Bk.desk();
        Bk.Customer c = Bk.customer(ref, "010-6600-0001");
        Bk.capacity(9, 2);
        Bk.setting("max_open_quote_requests", "10");
        UUID asked = Bk.requestId(ref, c, Bk.weekdayIn(5));
        UUID priced = Bk.requestId(ref, c, Bk.weekdayIn(5));
        Bk.sendOk(ref, desk, priced, 45_000, Bk.weekdayIn(7), 9);
        UUID cp = Bk.coupon(c.user(), 5_000);
        assertEquals(200, Bk.chooseCoupon(ref, c, priced, cp).status());
        assertEquals(200, call(ref, "PUT", "/v1/bookings/" + asked + "/notes", c.token(), Map.of("entry", "1234", "other", "벨 누르기")).status());
        Common.Res sofa = call(ref, "POST", "/v1/bookings", c.token(), Map.of("service_code", "sofa", "address_id", c.address().toString(),
                "visit_date", Bk.weekdayIn(6).toString(), "start_hour", 13, "counts", List.of(1, 0, 0, 1), "household", Map.of("allergies", "먼지")));
        assertEquals(200, sofa.status(), sofa.toString());
        UUID paid = Bk.paidBooking(ref, desk, c, Bk.weekdayIn(9), null);
        assertEquals(200, call(ref, "POST", "/v1/bookings/" + paid + "/cancel", c.token(), Map.of("reason", "price")).status());
        String[] pro = Common.login(ref, "010-6600-0002", "partner");
        UUID job = Bk.paidBooking(ref, desk, c, Bk.weekdayIn(8), null);
        Common.exec("UPDATE bookings SET status = 2, pro_id = $1 WHERE id = $2", UUID.fromString(pro[1]), job);
        Common.Res opened = call(ref, "POST", "/v1/bookings/" + job + "/cases", c.token(), Map.of("kind", "complaint", "summary", "늦게 왔어요"));
        assertEquals(200, opened.status(), opened.toString());
        String caseId = opened.str("id");
        assertEquals(200, call(ref, "PUT", "/v1/admin/cases/" + caseId, desk, Map.of("status", "investigating", "note", "확인 중")).status());
        assertEquals(200, call(ref, "PATCH", "/v1/me", c.token(), Map.of("name", "홍길동")).status());
        String t = c.token();
        List<Case> reads = new ArrayList<>(List.of(
                as(t, "GET", "/v1/bookings", null), as(t, "GET", "/v1/bookings?limit=2", null), as(t, "GET", "/v1/bookings/" + asked, null),
                as(t, "GET", "/v1/bookings/" + priced, null), as(t, "GET", "/v1/bookings/" + sofa.str("id"), null), as(t, "GET", "/v1/bookings/" + paid, null),
                as(t, "GET", "/v1/bookings/" + job, null), as(t, "GET", "/v1/bookings/" + priced + "/cancel-preview", null),
                as(t, "GET", "/v1/bookings/" + job + "/cancel-preview", null), as(t, "GET", "/v1/me", null), as(t, "GET", "/v1/me/addresses", null),
                as(t, "GET", "/v1/me/coupons", null), as(t, "GET", "/v1/me/consents", null), as(t, "GET", "/v1/me/notifications", null),
                as(t, "GET", "/v1/me/notifications?limit=1", null), as(t, "GET", "/v1/waitlist", null), as(desk, "GET", "/v1/admin/cases", null),
                as(desk, "GET", "/v1/admin/cases?status=investigating", null), as(desk, "GET", "/v1/admin/cases/" + caseId, null),
                as(null, "GET", "/v1/slots?date=" + Bk.weekdayIn(7), null), as(t, "GET", "/v1/me/feed", null),
                as(t, "GET", "/v1/me/feed?district=11680&draft=studio", null), as(t, "GET", "/v1/me/feed?district=bad%20code", null)));
        same(reads, List.of());
        same(List.of(as(t, "GET", "/v1/me/export", null)), List.of("exported_at"));
    }

    @Test
    void refusalsMatch() {
        String desk = Bk.desk();
        String admin = Bk.admin();
        Bk.Customer c = Bk.customer(ref, "010-6600-0003");
        Bk.Customer other = Bk.customer(ref, "010-6600-0004");
        String[] pro = Common.login(ref, "010-6600-0005", "partner");
        UUID asked = Bk.requestId(ref, c, Bk.weekdayIn(5));
        String id = asked.toString();
        String nobody = UUID.randomUUID().toString();
        String t = c.token();
        String studio = "{\"service_code\":\"studio\",\"address_id\":\"" + c.address() + "\",\"visit_date\":\"" + Bk.weekdayIn(5) + "\",\"start_hour\":9}";
        same(List.of(
                // guards
                as(null, "GET", "/v1/bookings", null), as("garbage", "GET", "/v1/me", null), as(pro[0], "GET", "/v1/me", null),
                as(null, "GET", "/v1/me/feed", null), as(pro[0], "GET", "/v1/me/feed", null),
                as(desk, "POST", "/v1/bookings", studio), as(t, "GET", "/v1/admin/cases", null), as(pro[0], "POST", "/v1/admin/bookings/" + id + "/send-quote", "{}"),
                as(t, "POST", "/v1/partner/jobs/" + id + "/cases", "{\"kind\":\"damage\",\"summary\":\"x\"}"),
                as(desk, "GET", "/v1/address/search?q=abc", null), as(null, "GET", "/v1/address/search?q=abc", null),
                // paths and bodies
                as(t, "GET", "/v1/bookings/not-a-uuid", null), as(t, "GET", "/v1/bookings/" + nobody, null), as(other.token(), "GET", "/v1/bookings/" + id, null),
                as(t, "POST", "/v1/bookings", "{"), as(t, "POST", "/v1/bookings", "{}"), as(t, "POST", "/v1/bookings", "[]"),
                as(t, "POST", "/v1/bookings", studio.replace("\"start_hour\":9", "\"start_hour\":300")),
                as(t, "POST", "/v1/bookings", studio.replace("\"start_hour\":9", "\"start_hour\":\"9\"")),
                as(t, "POST", "/v1/bookings", studio.replace("studio", "nope")),
                as(t, "POST", "/v1/bookings", studio.replace(c.address().toString(), nobody)),
                as(t, "POST", "/v1/bookings", studio.replace(Bk.weekdayIn(5).toString(), Bk.todayKst().toString())),
                as(t, "POST", "/v1/bookings", studio.replace(Bk.weekdayIn(5).toString(), Bk.todayKst().plusDays(400).toString())),
                as(t, "POST", "/v1/bookings", studio.replace("\"start_hour\":9", "\"start_hour\":12")),
                as(t, "POST", "/v1/bookings", studio.replace("}", ",\"visit_notes\":{\"entry\":5}}")),
                as(t, "POST", "/v1/bookings", studio.replace("}", ",\"household\":{\"floor\":999}}")),
                as(t, "POST", "/v1/bookings", studio.replace("}", ",\"payment_method_id\":5}")),
                as(t, "POST", "/v1/bookings", studio.replace("}", ",\"counts\":null}")),
                as(t, "POST", "/v1/bookings/price", studio), as(t, "POST", "/v1/bookings/price", studio.replace("studio", "move_out")),
                as(t, "POST", "/v1/bookings/" + id + "/coupon", "{\"coupon_id\":null}"), as(t, "POST", "/v1/bookings/" + id + "/coupon", "{\"coupon_id\":7}"),
                as(t, "POST", "/v1/bookings/" + id + "/cancel", "{\"reason\":\"x\"}"), as(t, "POST", "/v1/bookings/" + id + "/cancel", "{\"accepted_fee\":\"1\"}"),
                as(t, "POST", "/v1/bookings/" + id + "/reschedule", "{\"visit_date\":\"" + Bk.weekdayIn(9) + "\",\"start_hour\":9}"),
                as(t, "POST", "/v1/bookings/" + id + "/review", "{\"rating\":5,\"body\":\"x\"}"), as(t, "POST", "/v1/bookings/" + id + "/review", "{\"rating\":5}"),
                as(t, "PUT", "/v1/bookings/" + id + "/notes", "{\"other\":\"" + "가".repeat(301) + "\"}"),
                as(t, "PUT", "/v1/bookings/" + id + "/household", "[1]"), as(t, "PUT", "/v1/bookings/" + id + "/household", "nope"),
                as(t, "POST", "/v1/bookings/" + id + "/cases", "{\"kind\":\"damage\",\"summary\":\"x\"}"),
                as(t, "POST", "/v1/bookings/" + id + "/cases", "{\"kind\":\"damage\",\"summary\":\"   \"}"),
                as(desk, "POST", "/v1/admin/bookings/" + id + "/send-quote", "{\"final_price\":0}"),
                as(desk, "POST", "/v1/admin/bookings/" + id + "/send-quote", "{\"final_price\":5000}"),
                as(desk, "POST", "/v1/admin/bookings/" + id + "/send-quote", "{\"final_price\":45000,\"override\":true}"),
                as(desk, "POST", "/v1/admin/bookings/" + id + "/send-quote", "{\"final_price\":450000}"),
                as(admin, "POST", "/v1/admin/bookings/" + id + "/send-quote", "{\"final_price\":45000,\"quote_id\":\"" + nobody + "\"}"),
                as(desk, "POST", "/v1/admin/bookings/" + id + "/send-quote", "{\"final_price\":45000,\"note\":\"" + "x".repeat(301) + "\"}"),
                as(desk, "POST", "/v1/admin/bookings/" + id + "/send-quote", "{\"final_price\":45000,\"start_hour\":9}"),
                as(desk, "POST", "/v1/admin/bookings/" + nobody + "/send-quote", "{\"final_price\":45000}"),
                as(desk, "POST", "/v1/admin/bookings/" + id + "/resend-quote", null),
                as(desk, "GET", "/v1/admin/cases/" + nobody, null), as(desk, "PUT", "/v1/admin/cases/" + nobody, "{}"),
                as(desk, "POST", "/v1/admin/cases/" + nobody + "/reassign", "{}"),
                as(t, "PATCH", "/v1/me", "{\"locale\":\"de\"}"), as(t, "POST", "/v1/me/phone", "{\"phone\":\"123\",\"code\":\"1\"}"),
                as(t, "POST", "/v1/me/phone", "{\"phone\":\"01066000009\",\"code\":\"000000\"}"),
                as(t, "POST", "/v1/me/addresses", "{\"kind\":\"villa\",\"label\":\"x\",\"road_address\":\"x\",\"detail\":\"\",\"district_code\":\"11680\",\"size_pyeong\":8}"),
                as(t, "PUT", "/v1/me/consents", "{\"consents\":[{\"kind\":\"spam\",\"granted\":true,\"version\":\"2026-11-17\"}]}"),
                as(t, "POST", "/v1/me/push-token", "{\"token\":\"\",\"platform\":\"ios\"}"), as(t, "GET", "/v1/me/notifications?limit=0", null),
                as(t, "POST", "/v1/waitlist", studio), as(t, "DELETE", "/v1/waitlist/" + nobody, null),
                as(t, "POST", "/v1/waitlist/" + nobody + "/accept", null), as(t, "GET", "/v1/bookings?cursor=abc", null)), List.of());
    }
}
