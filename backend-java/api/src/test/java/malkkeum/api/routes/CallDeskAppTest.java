package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Telephony;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M4.1 over HTTP: a vendor simulator drives the Delphicom CDR, Centrex ring and CLEANUS webhooks in every order the
 * vendors may use, plus the fail-closed refusals (nothing stored), the keyphone password the developer alone writes,
 * and memo revisions.
 */
class CallDeskAppTest {
    private static final String TOKEN = "delphicom-token-for-tests-0001";
    private static final String CLEANUS_SECRET = "cleanus-secret-for-tests-00000000000";
    private static final String VN = "05011112222";
    private static final DateTimeFormatter CDR = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static MoneyApp app;
    private Staff admin;
    private Staff consultant;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            Features.set(app.db, Features.CALL_DESK, false);
            app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
            app.close();
        }
    }

    @BeforeEach
    void fresh() {
        for (String t : List.of("call_events", "call_rings", "call_memo_revisions", "call_memos", "calls", "desk_phones", "virtual_numbers", "cleanus_order_links")) {
            app.db.sql("DELETE FROM " + t).update();
        }
        app.db.sql("DELETE FROM integration_settings WHERE section IN ('delphicom', 'centrex', 'cleanus_bridge')").update();
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        Features.set(app.db, Features.CALL_DESK, true);
        admin = app.staff("admin");
        consultant = app.staff("consultant");
        card("delphicom", Json.obj("webhook_token", TOKEN, "allowed_ips", List.of("127.0.0.1")));
        card("centrex", Json.obj("allowed_ips", List.of("127.0.0.1")));
        card("cleanus_bridge", Json.obj("webhook_secret", CLEANUS_SECRET));
    }

    private static void card(String section, Map<String, Object> values) {
        String enc = Crypto.encrypt(app.cfg.dataKey(), Crypto.Aad.INTEGRATION, SerdeJson.write(values));
        Sql.on(app.db, "INSERT INTO integration_settings (section, secret) VALUES ($1, $2) ON CONFLICT (section) DO UPDATE SET secret = EXCLUDED.secret",
                section, enc).update();
    }

    // ------------------------------------------------------------------ simulator

    private static String kst(int secondsAgo) { return LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusSeconds(secondsAgo).format(CDR); }

    private static String query(Map<String, String> p) {
        StringBuilder q = new StringBuilder();
        p.forEach((k, v) -> q.append(q.isEmpty() ? "?" : "&").append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
        return q.toString();
    }

    private static Map<String, String> m(String... kv) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(kv[i], kv[i + 1]);
        return out;
    }

    /** Status of a GET to the path with these query values (Centrex answers text, so the body is not parsed). */
    private static int get(String path, Map<String, String> p) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(app.base + path + query(p))).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    /** Status of a POST with this body (form or JSON, as a vendor may send instead of a query). */
    private static int post(String path, String contentType, String body) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(app.base + path)).header("content-type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private static int start(String callid, String caller, String sdt) throws Exception {
        return get("/v1/webhooks/delphicom/call-start", m("t", TOKEN, "callid", callid, "vn", VN, "fromn", caller, "sdt", sdt));
    }

    private static int end(String seq, String caller, String sdt, String swidt) throws Exception {
        Map<String, String> p = m("t", TOKEN, "seq", seq, "vn", VN, "fromn", caller, "sdt", sdt, "edt", kst(0), "indur", "30");
        if (swidt != null) p.put("swidt", swidt);
        return get("/v1/webhooks/delphicom/call-end", p);
    }

    private static int ring(String phoneToken, String sender) throws Exception {
        return get("/v1/webhooks/centrex/ring.html", m("t", phoneToken, "kind", "1", "sender", sender));
    }

    /** A keyphone at the consultant's desk; its callback token. */
    private String phone(String number) throws Exception {
        Res r = app.call("POST", "/v1/admin/call-desk/phones", admin.token(), Json.obj("number", number, "label", "1번 자리", "staff_id", consultant.id().toString()));
        assertEquals(201, r.status(), r.toString());
        return (String) r.at("callback_token");
    }

    private static long count(String sql, Object... args) { return app.count(sql, args); }

    // ------------------------------------------------------------------ fail closed

    @Test
    void everyRefusalStoresNothing() throws Exception {
        String t = phone("07011110001");
        Features.set(app.db, Features.CALL_DESK, false);
        assertEquals(404, start("C0", "01011112222", kst(0)), "switch off");
        assertEquals(404, ring(t, "01011112222"));
        Features.set(app.db, Features.CALL_DESK, true);
        assertEquals(401, get("/v1/webhooks/delphicom/call-start", m("t", "wrong-token-wrong-token-0000", "callid", "C1", "vn", VN)), "unknown token");
        assertEquals(401, get("/v1/webhooks/delphicom/call-start", m("callid", "C1", "vn", VN)), "no token");
        assertEquals(401, ring("not-a-phone-token", "01011112222"), "unknown keyphone");
        card("delphicom", Json.obj("webhook_token", TOKEN, "allowed_ips", List.of("203.0.113.7")));
        assertEquals(401, start("C2", "01011112222", kst(0)), "sender not on the list");
        app.db.sql("DELETE FROM integration_settings WHERE section IN ('delphicom', 'centrex')").update();
        assertEquals(503, start("C3", "01011112222", kst(0)), "no vendor key");
        assertEquals(503, ring(t, "01011112222"));
        card("centrex", Json.obj("allowed_ips", List.of()));
        assertEquals(503, ring(t, "01011112222"), "an empty sender list is not a card");
        assertEquals(0, count("SELECT count(*) FROM call_events"));
        assertEquals(0, count("SELECT count(*) FROM calls"));
    }

    @Test
    void anAcceptedSignalWithoutItsFieldsIsLoggedNotMerged() throws Exception {
        String t = phone("07011110002");
        assertEquals(200, get("/v1/webhooks/delphicom/call-start", m("t", TOKEN, "vn", VN)));
        assertEquals(200, get("/v1/webhooks/centrex/ring.html", m("t", t, "kind", "2", "sender", "01011112222")), "an SMS callback");
        assertEquals(2, count("SELECT count(*) FROM call_events WHERE result = 'rejected'"));
        assertEquals(0, count("SELECT count(*) FROM calls"));
        assertEquals(0, count("SELECT count(*) FROM call_events WHERE raw->>'t' IS NOT NULL"), "the token is never stored");
    }

    // ------------------------------------------------------------------ merge orders

    @Test
    void startRingEndIsOneAnsweredCallAtTheDeskThatRang() throws Exception {
        long brand = Sql.on(app.db, "INSERT INTO brands (name) VALUES ('콜테스트') ON CONFLICT (name) DO UPDATE SET active = true RETURNING id").query(Long.class).single();
        assertEquals(200, app.call("PUT", "/v1/admin/call-desk/numbers/" + VN, admin.token(), Json.obj("brand_id", brand)).status());
        String t = phone("07011110003");
        String sdt = kst(20);
        assertEquals(200, start("C10", "010-2222-3333", sdt));
        assertEquals(200, ring(t, "01022223333"));
        assertEquals(200, end("S10", "01022223333", sdt, kst(10)));
        assertEquals(1, count("SELECT count(*) FROM calls"));
        Object[] c = Sql.on(app.db, "SELECT status, brand_name, brand_source, answered_by::text, delphicom_callid, delphicom_seq FROM calls")
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)}).single();
        assertEquals(List.of("answered", "콜테스트", "auto", consultant.id().toString(), "C10", "S10"), List.of(c));
        // A later mapping change leaves the logged call as it was.
        app.call("PUT", "/v1/admin/call-desk/numbers/" + VN, admin.token(), Json.obj());
        assertEquals("콜테스트", Sql.on(app.db, "SELECT brand_name FROM calls").query(String.class).single());
    }

    @Test
    void aRingBeforeTheCdrIsJoinedAndAResentCdrAppliesOnce() throws Exception {
        String t = phone("07011110004");
        assertEquals(200, ring(t, "01033334444"));
        String sdt = kst(5);
        assertEquals(200, start("C20", "01033334444", sdt));
        assertEquals(200, start("C20", "01033334444", sdt));
        assertEquals(1, count("SELECT count(*) FROM calls"));
        assertEquals(3, count("SELECT count(*) FROM call_events WHERE result = 'processed'"));
        assertEquals(VN, Sql.on(app.db, "SELECT virtual_number FROM calls").query(String.class).single());
    }

    @Test
    void anEndCdrBeforeItsStartIsFilledNotSplit() throws Exception {
        String sdt = kst(30);
        assertEquals(200, end("S30", "01044445555", sdt, null));
        assertEquals(200, start("C30", "01044445555", sdt));
        assertEquals(1, count("SELECT count(*) FROM calls"));
        assertEquals("missed", Sql.on(app.db, "SELECT status FROM calls WHERE delphicom_callid = 'C30' AND delphicom_seq = 'S30'").query(String.class).single());
    }

    @Test
    void aRedialAfterTheWindowAndARedialAfterACallidAreNewCalls() throws Exception {
        String a = phone("07011110005");
        String b = phone("07011110006");
        assertEquals(200, ring(a, "01055556666"));
        app.db.sql("UPDATE calls SET last_signal_at = now() - interval '200 seconds', started_at = now() - interval '200 seconds'").update();
        assertEquals(200, ring(b, "01055556666"));
        assertEquals(2, count("SELECT count(*) FROM calls"), "outside the window");
        assertEquals(200, start("C40", "01055556666", kst(0)));
        assertEquals(200, start("C41", "01055556666", kst(0)));
        assertEquals(3, count("SELECT count(*) FROM calls"), "a second callid never joins a call that has one");
    }

    @Test
    void aWithheldNumberJoinsOnlyWhenOneCallIsOpen() throws Exception {
        String t = phone("07011110007");
        assertEquals(200, ring(t, "anonymous"));
        assertEquals(200, start("C50", "", kst(0)));
        assertEquals(1, count("SELECT count(*) FROM calls WHERE caller IS NULL"));
        assertEquals(200, ring(t, ""));
        assertEquals(1, count("SELECT count(*) FROM calls"), "the open withheld call (no callid needed for a ring)");
    }

    @Test
    void signalsOfOneCallerRacingOnTwoConnectionsStayOneCall() throws Exception {
        String t = phone("07011110008");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> sent = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String caller = "0106666000" + i;
                sent.add(pool.submit(() -> ring(t, caller)));
                sent.add(pool.submit(() -> start("C6" + caller, caller, kst(0))));
            }
            for (Future<Integer> f : sent) assertEquals(200, f.get());
        } finally {
            pool.shutdownNow();
        }
        assertEquals(6, count("SELECT count(*) FROM calls"), "pg_advisory_xact_lock per caller: one call each");
        assertEquals(0, count("SELECT count(*) FROM call_events WHERE result <> 'processed'"));
    }

    // ------------------------------------------------------------------ CLEANUS bridge

    private static Res cleanus(String body, long ts, String secret) throws Exception {
        String sig = "v1=" + Telephony.cleanusSignature(secret, Long.toString(ts), body.getBytes(StandardCharsets.UTF_8));
        return app.call("POST", "/v1/webhooks/cleanus/orders", null, body, Telephony.CLEANUS_TIMESTAMP_HEADER, Long.toString(ts),
                Telephony.CLEANUS_SIGNATURE_HEADER, sig);
    }

    private static String order(long version, String status) {
        return "{\"version\":1,\"eventId\":\"e-" + version + "\",\"type\":\"ORDER_UPDATED\",\"order\":{\"uuid\":\"o-1\",\"version\":" + version
                + ",\"phoneHash\":\"" + "b".repeat(64) + "\",\"status\":\"" + status + "\",\"createdAt\":\"2026-12-01T10:00:00+09:00\",\"quoteAmount\":300000}}";
    }

    @Test
    void cleanusOrdersAreAttributionRowsLastWriterByVersion() throws Exception {
        long now = Instant.now().getEpochSecond();
        assertEquals(401, cleanus(order(1, "NEW"), now, CLEANUS_SECRET + "x").status(), "bad signature");
        assertEquals(401, cleanus(order(1, "NEW"), now - 600, CLEANUS_SECRET).status(), "stale time");
        assertEquals(0, count("SELECT count(*) FROM cleanus_order_links"));
        assertEquals(200, cleanus(order(2, "CONFIRMED"), now, CLEANUS_SECRET).status());
        assertEquals(200, cleanus(order(1, "NEW"), now, CLEANUS_SECRET).status(), "an older version is acknowledged and ignored");
        assertEquals("CONFIRMED", Sql.on(app.db, "SELECT status FROM cleanus_order_links WHERE uuid = 'o-1'").query(String.class).single());
        assertEquals(200, cleanus(order(3, "DONE"), now, CLEANUS_SECRET).status());
        assertEquals("DONE", Sql.on(app.db, "SELECT status FROM cleanus_order_links WHERE uuid = 'o-1'").query(String.class).single());
        assertEquals(400, cleanus("{\"version\":1}", now, CLEANUS_SECRET).status(), "signed but unreadable");
        assertEquals(0, count("SELECT count(*) FROM bookings WHERE number LIKE 'o-%'"), "no booking copy");
        app.db.sql("DELETE FROM integration_settings WHERE section = 'cleanus_bridge'").update();
        assertEquals(503, cleanus(order(4, "X"), now, CLEANUS_SECRET).status(), "no secret on file");
    }

    // ------------------------------------------------------------------ office side

    @Test
    void vendorKeysAreTheDevelopersWriteOnlyCards() throws Exception {
        app.db.sql("DELETE FROM integration_settings WHERE section = 'delphicom'").update();
        Map<String, Object> keys = Json.obj("webhook_token", TOKEN, "allowed_ips", "127.0.0.1");
        assertEquals(403, app.call("PUT", "/v1/admin/setup/delphicom", admin.token(), keys, "x-step-up", admin.stepup()).status(), "an admin");
        assertEquals(403, app.call("PUT", "/v1/admin/setup/delphicom", consultant.token(), keys).status());
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", admin.id()).update();
        assertEquals("secret_too_short", app.call("PUT", "/v1/admin/setup/delphicom", admin.token(), Json.obj("webhook_token", "short",
                "allowed_ips", "127.0.0.1"), "x-step-up", admin.stepup()).code());
        Res saved = app.call("PUT", "/v1/admin/setup/delphicom", admin.token(), keys, "x-step-up", admin.stepup());
        assertEquals(200, saved.status(), saved.toString());
        assertFalse(saved.toString().contains(TOKEN), "write-only: " + saved);
        assertEquals(200, start("C70", "01099990000", kst(0)), "the saved card lets the CDR in");
        assertFalse(app.call("GET", "/v1/admin/setup", admin.token(), null).toString().contains("\"delphicom\""), "the overview stays the wizard's list");
    }

    @Test
    void theCentrexPasswordIsTheDevelopersAndNeverReadBack() throws Exception {
        phone("07011110009");
        long id = count("SELECT id FROM desk_phones");
        String path = "/v1/admin/call-desk/phones/" + id + "/centrex-password";
        Map<String, Object> body = Json.obj("password", "keyphone-pass-1");
        assertEquals(403, app.call("PUT", path, admin.token(), body, "x-step-up", admin.stepup()).status(), "an admin is not the developer");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", admin.id()).update();
        assertEquals("stepup_required", app.call("PUT", path, admin.token(), body).code());
        Res ok = app.call("PUT", path, admin.token(), body, "x-step-up", admin.stepup());
        assertEquals(200, ok.status(), ok.toString());
        assertEquals(true, ok.at("password_set"));
        assertFalse(ok.toString().contains("keyphone-pass-1"));
        String stored = Sql.on(app.db, "SELECT centrex_pass_enc FROM desk_phones WHERE id = $1", id).query(String.class).single();
        assertFalse(stored.contains("keyphone-pass-1"), "encrypted at rest");
        assertEquals("keyphone-pass-1", Crypto.decrypt(app.cfg.dataKey(), Crypto.Aad.DESK_PHONE_PASSWORD, stored).orElseThrow());
        Res list = app.call("GET", "/v1/admin/call-desk/phones", admin.token(), null);
        assertFalse(list.toString().contains("keyphone-pass-1") || list.toString().contains("callback_token"), list.toString());
        // M4.2: a staff member sees the keyphone of their own desk (this one), never its password
        Res own = app.call("GET", "/v1/admin/call-desk/phones", consultant.token(), null);
        assertEquals(1, ((List<?>) own.at("items")).size(), own.toString());
        assertFalse(own.toString().contains("keyphone-pass-1"));
    }

    @Test
    void aMemoKeepsEveryRevisionAndRefusesAStaleEdit() throws Exception {
        String t = phone("07011110010");
        assertEquals(200, ring(t, "01077778888"));
        long call = count("SELECT id FROM calls");
        String path = "/v1/admin/calls/" + call + "/memo";
        assertEquals(1, ((Number) app.call("PUT", path, consultant.token(), Json.obj("body", "견적만 문의", "revision", 0)).at("memo_revision")).intValue());
        assertEquals("memo_changed", app.call("PUT", path, admin.token(), Json.obj("body", "덮어쓰기", "revision", 0)).code());
        for (long bad : List.of(-1L, (long) Integer.MAX_VALUE)) {
            assertEquals("invalid_revision", app.call("PUT", path, admin.token(), Json.obj("body", "x", "revision", bad)).code());
        }
        Res second = app.call("PUT", path, admin.token(), Json.obj("body", "예약 확정", "revision", 1));
        assertEquals(200, second.status(), second.toString());
        assertEquals("예약 확정", second.at("memo"));
        assertEquals(2, ((List<?>) second.at("memo_history")).size());
        assertEquals(2, count("SELECT count(*) FROM audit_log WHERE action = 'call.memo' AND target = $1", Long.toString(call)));
        List<?> items = (List<?>) app.call("GET", "/v1/admin/calls?caller=010-7777-8888", consultant.token(), null).at("items");
        assertEquals(1, items.size());
        assertTrue(((List<?>) app.call("GET", "/v1/admin/calls?caller=01000000000", consultant.token(), null).at("items")).isEmpty());
        assertTrue(app.call("GET", "/v1/admin/calls/" + call, consultant.token(), null).toString().contains("\"rings\":[{"));
    }

    @Test
    void cdrsPostedAsAFormOrJsonMergeLikeQueries() throws Exception {
        String sdt = kst(20);
        assertEquals(200, post("/v1/webhooks/delphicom/call-start", "application/x-www-form-urlencoded",
                query(m("t", TOKEN, "callid", "C80", "vn", VN, "fromn", "01080808080", "sdt", sdt)).substring(1)));
        assertEquals(200, post("/v1/webhooks/delphicom/call-end", "application/json", SerdeJson.write(Json.obj("t", TOKEN, "seq", "S80", "vn", VN,
                "fromn", "01080808080", "sdt", sdt, "swidt", kst(15), "edt", kst(0), "indur", 15))));
        assertEquals(1, count("SELECT count(*) FROM calls"));
        assertEquals("answered", Sql.on(app.db, "SELECT status FROM calls WHERE delphicom_callid = 'C80' AND delphicom_seq = 'S80'").query(String.class).single());
        assertEquals(0, count("SELECT count(*) FROM call_events WHERE raw->>'t' IS NOT NULL"), "a body token is not stored either");
        assertEquals(401, post("/v1/webhooks/delphicom/call-start", "application/json", "{\"t\":\"wrong-token-wrong-token-0000\",\"callid\":\"C81\"}"));
    }

    @Test
    void anUnreadableCallerSearchIsRefusedNotTheWholeLog() throws Exception {
        assertEquals(200, ring(phone("07011110020"), "01012121212"));
        assertEquals("invalid_caller", app.call("GET", "/v1/admin/calls?caller=abc", consultant.token(), null).code());
    }

    @Test
    void staffCorrectBrandAndAnswererAndALaterCdrKeepsIt() throws Exception {
        long brand = Sql.on(app.db, "INSERT INTO brands (name) VALUES ('수정브랜드') ON CONFLICT (name) DO UPDATE SET active = true RETURNING id").query(Long.class).single();
        String t = phone("07011110021");
        String sdt = kst(20);
        assertEquals(200, start("C90", "01090909090", sdt));
        assertEquals(200, ring(t, "01090909090"));
        long call = count("SELECT id FROM calls");
        String path = "/v1/admin/calls/" + call + "/attribution";
        assertEquals("invalid_brand", app.call("PUT", path, consultant.token(), Json.obj("brand_id", 999_999_999L)).code());
        Res fixed = app.call("PUT", path, consultant.token(), Json.obj("brand_id", brand, "answered_by", admin.id().toString()));
        assertEquals(200, fixed.status(), fixed.toString());
        assertEquals("수정브랜드", fixed.at("brand_name"));
        assertEquals(200, end("S90", "01090909090", sdt, kst(10)));
        Object[] c = Sql.on(app.db, "SELECT brand_source, answered_by::text, answered_by_source FROM calls WHERE id = $1", call)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3)}).single();
        assertEquals(List.of("manual", admin.id().toString(), "manual"), List.of(c));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'call.attribution' AND target = $1", Long.toString(call)));
        assertEquals(200, app.call("GET", "/v1/admin/call-desk/numbers", consultant.token(), null).status(), "staff read the 050 mapping");
        assertEquals(403, app.call("PUT", "/v1/admin/call-desk/numbers/" + VN, consultant.token(), Json.obj()).status());
    }

    @Test
    void retentionClosesStaleRingsAndDropsOldSignalsAndCalls() throws Exception {
        assertEquals(200, ring(phone("07011110022"), "01031313131"));
        long call = count("SELECT id FROM calls");
        app.db.sql("UPDATE calls SET last_signal_at = now() - interval '3 hours', started_at = now() - interval '3 hours'").update();
        app.db.sql("UPDATE call_events SET received_at = now() - interval '91 days'").update();
        malkkeum.api.jobs.Retention.purgeCalls(app.db);
        assertEquals("unknown", Sql.on(app.db, "SELECT status FROM calls WHERE id = $1", call).query(String.class).single());
        assertEquals(0, count("SELECT count(*) FROM call_events"));
        app.db.sql("UPDATE calls SET started_at = now() - interval '1096 days'").update();
        malkkeum.api.jobs.Retention.purgeCalls(app.db);
        assertEquals(0, count("SELECT count(*) FROM calls"));
        assertEquals(0, count("SELECT count(*) FROM call_rings"));
    }

    @Test
    void aDeletedCustomersCallsLoseTheNumberMemosAndSignals() throws Exception {
        MoneyApp.Customer who = app.customer();
        String number = Sql.on(app.db, "SELECT phone FROM users WHERE id = $1", who.id()).query(String.class).single();
        assertEquals(200, ring(phone("07011110023"), number));
        long call = count("SELECT id FROM calls");
        assertEquals(200, app.call("PUT", "/v1/admin/calls/" + call + "/memo", consultant.token(), Json.obj("body", "주소 메모", "revision", 0)).status());
        assertEquals(200, app.call("DELETE", "/v1/me", who.token(), null).status());
        assertEquals(1, count("SELECT count(*) FROM calls WHERE id = $1 AND caller IS NULL", call), "still counted, as a withheld call");
        assertEquals(0, count("SELECT count(*) FROM call_memos") + count("SELECT count(*) FROM call_memo_revisions"));
        assertEquals(0, count("SELECT count(*) FROM call_events WHERE call_id = $1", call));
    }
}
