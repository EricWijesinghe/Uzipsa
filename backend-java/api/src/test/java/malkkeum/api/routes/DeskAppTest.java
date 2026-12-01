package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Hub;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M4.3 over HTTP: the counselor desk's own routes. A Centrex ring (M4.1 webhook) puts a card on the ringing desk and a
 * row on the live list; the desk's answered/ended signals; the Centrex password only to its own desk, each hand-out
 * logged; last-write-wins memos kept as revisions; the call log search; and the signed update feed only the developer
 * publishes (the signature itself is the desk's to check, see update-signature.test.ts).
 */
class DeskAppTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String SIG = "A".repeat(86) + "==";
    private static MoneyApp app;
    private Staff admin;
    private Staff deskA;
    private Staff deskB;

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
        for (String t : List.of("desk_password_deliveries", "desk_releases", "call_recordings", "call_events", "call_rings", "call_memo_revisions",
                "call_memos", "calls", "desk_phones")) {
            app.db.sql("DELETE FROM " + t).update();
        }
        app.db.sql("UPDATE staff SET is_owner = FALSE WHERE is_owner").update();
        // Counselor's six seeded quick tags (migration 9330), whatever an earlier test left.
        app.db.sql("DELETE FROM call_quick_tags").update();
        app.db.sql("INSERT INTO call_quick_tags (name, sort) VALUES ('견적만 문의', 1), ('예약 확정', 2), ('날짜 조율 필요', 3), ('할인 요청', 4),"
                + " ('문자로 견적서 요청', 5), ('다시 연락주기로 함', 6)").update();
        Features.set(app.db, Features.CALL_DESK, true);
        admin = app.staff("admin");
        deskA = app.staff("consultant");
        deskB = app.staff("consultant");
        String enc = Crypto.encrypt(app.cfg.dataKey(), Crypto.Aad.INTEGRATION, SerdeJson.write(Json.obj("allowed_ips", List.of("127.0.0.1"))));
        Sql.on(app.db, "INSERT INTO integration_settings (section, secret) VALUES ('centrex', $1) ON CONFLICT (section) DO UPDATE SET secret = EXCLUDED.secret", enc)
                .update();
    }

    private record Phone(long id, String token) {}

    private Phone phone(String number, Staff at) throws Exception {
        Res r = app.call("POST", "/v1/admin/call-desk/phones", admin.token(), Json.obj("number", number, "label", "자리 " + number.substring(9),
                "staff_id", at.id().toString()));
        assertEquals(201, r.status(), r.toString());
        return new Phone(((Number) r.at("phone", "id")).longValue(), (String) r.at("callback_token"));
    }

    private static int ring(Phone p, String sender) throws Exception {
        String q = "?t=" + URLEncoder.encode(p.token(), StandardCharsets.UTF_8) + "&kind=1&sender=" + sender;
        return HTTP.send(HttpRequest.newBuilder(URI.create(app.base + "/v1/webhooks/centrex/ring.html" + q)).GET().build(), HttpResponse.BodyHandlers.ofString())
                .statusCode();
    }

    private static Res as(Staff s, String method, String path, Object body) throws Exception { return app.call(method, path, s.token(), body); }

    private static long callId() { return Sql.on(app.db, "SELECT id FROM calls ORDER BY id DESC LIMIT 1").query(Long.class).single(); }

    // ------------------------------------------------------------------ Centrex password

    @Test
    void theCentrexPasswordGoesOnlyToItsOwnDeskAndEveryHandOutIsLogged() throws Exception {
        Phone a = phone("07022220001", deskA);
        assertEquals(409, as(deskA, "GET", "/v1/desk/phones/" + a.id() + "/centrex-login", null).status(), "no password set yet");
        Sql.on(app.db, "UPDATE desk_phones SET centrex_pass_enc = $2 WHERE id = $1", a.id(),
                Crypto.encrypt(app.cfg.dataKey(), Crypto.Aad.DESK_PHONE_PASSWORD, "pw-0001")).update();
        Res mine = as(deskA, "GET", "/v1/desk/phones/" + a.id() + "/centrex-login", null);
        assertEquals(200, mine.status(), mine.toString());
        assertEquals("pw-0001", mine.at("password"));
        assertEquals("07022220001", mine.at("number070"));
        assertEquals(404, as(deskB, "GET", "/v1/desk/phones/" + a.id() + "/centrex-login", null).status(), "another desk");
        assertEquals(404, as(admin, "GET", "/v1/desk/phones/" + a.id() + "/centrex-login", null).status(), "an admin without that seat");
        assertEquals(1, app.count("SELECT count(*) FROM desk_password_deliveries WHERE phone_id = $1 AND staff_id = $2", a.id(), deskA.id()));
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'call_desk.centrex_password_delivered' AND target = $1", Long.toString(a.id())));
        Res log = as(admin, "GET", "/v1/admin/call-desk/password-deliveries?phone_id=" + a.id(), null);
        assertEquals(200, log.status(), log.toString());
        assertEquals(1, ((List<?>) log.at("items")).size());
        assertFalse(SerdeJson.write(log.body()).contains("pw-0001"), "the log never carries the password");
        assertEquals(403, as(deskA, "GET", "/v1/admin/call-desk/password-deliveries", null).status());
        malkkeum.api.jobs.Retention.purgeCalls(app.db);
        assertEquals(1, app.count("SELECT count(*) FROM desk_password_deliveries WHERE phone_id = $1", a.id()), "kept for a year");
        Sql.on(app.db, "UPDATE desk_password_deliveries SET delivered_at = now() - interval '366 days'").update();
        malkkeum.api.jobs.Retention.purgeCalls(app.db);
        assertEquals(0, app.count("SELECT count(*) FROM desk_password_deliveries WHERE phone_id = $1", a.id()), "then purged");
        Features.set(app.db, Features.CALL_DESK, false);
        assertEquals(404, as(deskA, "GET", "/v1/desk/phones/" + a.id() + "/centrex-login", null).status(), "switch off");
    }

    @Test
    void anAdminWhoAssignsAPhoneToThemselvesStillCannotReadItsPassword() throws Exception {
        Phone own = phone("07022220019", admin);
        Sql.on(app.db, "UPDATE desk_phones SET centrex_pass_enc = $2 WHERE id = $1", own.id(),
                Crypto.encrypt(app.cfg.dataKey(), Crypto.Aad.DESK_PHONE_PASSWORD, "pw-0009")).update();
        Res r = as(admin, "GET", "/v1/desk/phones/" + own.id() + "/centrex-login", null);
        assertEquals(404, r.status(), "admins only ever write the Centrex password");
        assertFalse(SerdeJson.write(r.body()).contains("pw-0009"));
        assertEquals(0, app.count("SELECT count(*) FROM desk_password_deliveries WHERE phone_id = $1", own.id()));
    }

    // ------------------------------------------------------------------ ring, answer, end

    @Test
    void aRingCardsTheRingingDeskAndTheDeskReportsAnswerAndEnd() throws Exception {
        Phone a = phone("07022220002", deskA);
        List<Hub.Event> sent = Collections.synchronizedList(new ArrayList<>());
        java.util.function.Consumer<Hub.Event> tap = e -> { if (DeskEvents.KIND.equals(e.kind())) sent.add(e); };
        app.bean(Hub.class).subscribe(tap);
        try {
            assertEquals(200, ring(a, "01055556666"));
            long call = callId();
            Map<?, ?> ringCard = sent.stream().map(e -> (Map<?, ?>) e.data()).filter(d -> "CALL_RING".equals(d.get("type"))).findFirst().orElseThrow();
            assertEquals(deskA.id().toString(), ringCard.get("to_staff"));
            assertEquals(((Number) Json.at(ringCard, "payload", "call_id")).longValue(), call);
            assertTrue(sent.stream().anyMatch(e -> "LIVE_UPSERT".equals(((Map<?, ?>) e.data()).get("type"))), "the live row goes to everyone");

            Res live = as(deskA, "GET", "/v1/desk/calls/live", null);
            assertEquals(200, live.status(), live.toString());
            assertEquals(1, ((List<?>) live.at("live")).size());
            assertEquals(1, ((List<?>) live.at("my_cards")).size());
            assertEquals(0, ((List<?>) as(deskB, "GET", "/v1/desk/calls/live", null).at("my_cards")).size(), "not B's card");

            Res answered = as(deskA, "POST", "/v1/desk/signals/answered", Json.obj("phone_id", a.id(), "caller_number", "010-5555-6666"));
            assertEquals(200, answered.status(), answered.toString());
            assertEquals(call, ((Number) answered.at("call_id")).longValue());
            Object[] c = Sql.on(app.db, "SELECT answered_by::text, picked_up, program_answered_at IS NOT NULL, status FROM calls WHERE id = $1", call)
                    .query((rs, n) -> new Object[] {rs.getString(1), rs.getBoolean(2), rs.getBoolean(3), rs.getString(4)}).single();
            assertEquals(List.of(deskA.id().toString(), false, true, "ringing"), List.of(c), "talking until it ends");
            assertTrue(sent.stream().anyMatch(e -> "CALL_ANSWERED".equals(((Map<?, ?>) e.data()).get("type"))));

            Res ended = as(deskA, "POST", "/v1/desk/signals/ended", Json.obj("phone_id", a.id()));
            assertEquals(call, ((Number) ended.at("call_id")).longValue());
            assertEquals("answered", Sql.on(app.db, "SELECT status FROM calls WHERE id = $1", call).query(String.class).single());
            assertTrue(sent.stream().anyMatch(e -> "LIVE_REMOVE".equals(((Map<?, ?>) e.data()).get("type"))));
            assertEquals(0, ((List<?>) as(deskA, "GET", "/v1/desk/calls/live", null).at("live")).size());
        } finally {
            app.bean(Hub.class).unsubscribe(tap);
        }
    }

    @Test
    void answeringOnAKeyphoneTheCallNeverRangOnIsAPickUp() throws Exception {
        Phone a = phone("07022220003", deskA);
        Phone b = phone("07022220004", deskB);
        assertEquals(200, ring(a, "01077778888"));
        Res r = as(deskB, "POST", "/v1/desk/signals/answered", Json.obj("phone_id", b.id(), "caller_number", "01077778888"));
        assertEquals(callId(), ((Number) r.at("call_id")).longValue());
        assertTrue(Sql.on(app.db, "SELECT picked_up FROM calls").query(Boolean.class).single());
        assertEquals(deskB.id().toString(), Sql.on(app.db, "SELECT answered_by::text FROM calls").query(String.class).single());
        assertEquals(404, as(deskA, "POST", "/v1/desk/signals/answered", Json.obj("phone_id", b.id())).status(), "only from one's own keyphone");
    }

    @Test
    void aTalkingCallWhoseEndNeverCameIsClosedAsAnsweredByTheStaleSweep() throws Exception {
        Phone a = phone("07022220009", deskA);
        assertEquals(200, ring(a, "01066667777"));
        as(deskA, "POST", "/v1/desk/signals/answered", Json.obj("phone_id", a.id(), "caller_number", "01066667777"));
        Sql.on(app.db, "UPDATE calls SET started_at = now() - interval '3 hours', last_signal_at = now() - interval '3 hours',"
                + " program_answered_at = now() - interval '3 hours'").update();
        malkkeum.api.jobs.Retention.purgeCalls(app.db);
        assertEquals(List.of("answered", true), Sql.on(app.db, "SELECT status, connected_at IS NOT NULL FROM calls")
                .query((rs, n) -> List.<Object>of(rs.getString(1), rs.getBoolean(2))).single());
    }

    @Test
    void anAnswerWithNoRingingCallMatchesNothing() throws Exception {
        Phone a = phone("07022220005", deskA);
        Res r = as(deskA, "POST", "/v1/desk/signals/answered", Json.obj("phone_id", a.id(), "caller_number", "01012121212"));
        assertEquals(200, r.status(), r.toString());
        assertNull(r.at("call_id"));
        assertNull(as(deskA, "POST", "/v1/desk/signals/ended", Json.obj("phone_id", a.id())).at("call_id"));
    }

    // ------------------------------------------------------------------ memo, log, search

    @Test
    void memosAreLastWriteWinsAndEveryTextIsARevision() throws Exception {
        Phone a = phone("07022220006", deskA);
        assertEquals(200, ring(a, "01033332222"));
        long call = callId();
        Res blank = as(deskA, "PUT", "/v1/desk/calls/" + call + "/memo", Json.obj("content", "  "));
        assertEquals(200, blank.status(), blank.toString());
        assertNull(blank.body(), "nothing to keep");
        assertEquals("견적만 문의", as(deskA, "PUT", "/v1/desk/calls/" + call + "/memo", Json.obj("content", "견적만 문의")).at("content"));
        assertEquals("예약 확정", as(deskB, "PUT", "/v1/desk/calls/" + call + "/memo", Json.obj("content", "예약 확정")).at("content"));
        assertEquals(2, app.count("SELECT count(*) FROM call_memo_revisions WHERE call_id = $1", call));
        assertEquals("예약 확정 오전", as(deskB, "PUT", "/v1/desk/calls/" + call + "/memo", Json.obj("content", "예약 확정 오전")).at("content"));
        assertEquals(2, app.count("SELECT count(*) FROM call_memo_revisions WHERE call_id = $1", call), "the same author within a minute keeps one revision");
        assertEquals(2, app.count("SELECT count(*) FROM audit_log WHERE action = 'call.memo' AND target = $1", Long.toString(call)));
        assertEquals("예약 확정 오전", Sql.on(app.db, "SELECT body FROM call_memo_revisions WHERE call_id = $1 AND revision = 2", call).query(String.class).single());
        Sql.on(app.db, "UPDATE call_memo_revisions SET written_at = now() - interval '2 minutes' WHERE call_id = $1", call).update();
        assertEquals("예약 확정", as(deskB, "PUT", "/v1/desk/calls/" + call + "/memo", Json.obj("content", "예약 확정")).at("content"));
        assertEquals(3, app.count("SELECT count(*) FROM call_memo_revisions WHERE call_id = $1", call), "a minute later it is a new revision");
        Res detail = as(deskA, "GET", "/v1/desk/calls/" + call, null);
        assertEquals("예약 확정", detail.at("memo", "content"));
        assertEquals(deskB.id().toString(), detail.at("memo", "updated_by_user_id"));
        assertEquals(1, ((List<?>) detail.at("rings")).size());
    }

    @Test
    void aConsultantSeesOnlyTheirOwnDesksRecordingNames() throws Exception {
        Phone a = phone("07022220011", deskA);
        Phone b = phone("07022220012", deskB);
        assertEquals(200, ring(a, "01033334444"));
        long call = callId();
        assertEquals(200, as(deskA, "POST", "/v1/desk/calls/" + call + "/recordings", Json.obj("phone_id", a.id(), "file_name", "a-01033334444.wav")).status());
        assertEquals(200, as(deskB, "POST", "/v1/desk/calls/" + call + "/recordings", Json.obj("phone_id", b.id(), "file_name", "b-01033334444.wav")).status());
        List<?> mine = (List<?>) as(deskA, "GET", "/v1/desk/calls/" + call, null).at("recordings");
        assertEquals(1, mine.size());
        assertEquals("a-01033334444.wav", ((Map<?, ?>) mine.get(0)).get("file_name"));
        assertEquals(2, ((List<?>) as(admin, "GET", "/v1/desk/calls/" + call, null).at("recordings")).size(), "admins see every desk's");
    }

    @Test
    void theLogFindsCallsByNumberAndByMemoTextAndGroupsByCaller() throws Exception {
        Phone a = phone("07022220007", deskA);
        assertEquals(200, ring(a, "01044445555"));
        long call = callId();
        as(deskA, "PUT", "/v1/desk/calls/" + call + "/memo", Json.obj("content", "32평 견적"));
        assertEquals(1L, ((Number) as(deskA, "GET", "/v1/desk/calls?q=4445", null).at("total_elements")).longValue(), "number search");
        assertEquals(1L, ((Number) as(deskA, "GET", "/v1/desk/calls?q=" + URLEncoder.encode("32평", StandardCharsets.UTF_8), null).at("total_elements")).longValue());
        assertEquals(0L, ((Number) as(deskA, "GET", "/v1/desk/calls?q=9999", null).at("total_elements")).longValue());
        Res groups = as(deskA, "GET", "/v1/desk/calls/by-caller", null);
        assertEquals(200, groups.status(), groups.toString());
        assertEquals("01044445555", Json.at(((List<?>) groups.at("content")).get(0), "caller_number"));
        assertEquals(400, as(deskA, "GET", "/v1/desk/calls?size=1000", null).status());
    }

    // ------------------------------------------------------------------ signed update feed

    @Test
    void onlyTheDeveloperWithAStepUpPublishesTheSignedFeed() throws Exception {
        assertEquals(404, app.call("GET", "/v1/desk/update/manifest", null, null).status(), "nothing published");
        Map<String, Object> release = Json.obj("version", "1.2.0", "url", "https://downloads.example.com/uzipsa-desk-setup-1.2.0.exe",
                "sha512", "B".repeat(86) + "==", "size", 1234L, "signature", SIG);
        assertEquals(403, as(admin, "PUT", "/v1/admin/desk/update", release).status(), "an admin");
        Sql.on(app.db, "UPDATE staff SET is_owner = TRUE WHERE id = $1", admin.id()).update();
        assertEquals(403, as(admin, "PUT", "/v1/admin/desk/update", release).status(), "no step-up");
        Map<String, Object> bad = new java.util.TreeMap<>(release);
        bad.put("url", "http://plain.example.com/x.exe");
        assertEquals(400, app.call("PUT", "/v1/admin/desk/update", admin.token(), bad, "x-step-up", admin.stepup()).status(), "https only");
        Res ok = app.call("PUT", "/v1/admin/desk/update", admin.token(), release, "x-step-up", admin.stepup());
        assertEquals(200, ok.status(), ok.toString());
        Res manifest = app.call("GET", "/v1/desk/update/manifest", null, null);
        assertEquals("1.2.0", manifest.at("version"));
        assertEquals(SIG, manifest.at("signature"));
        HttpResponse<String> yml = HTTP.send(HttpRequest.newBuilder(URI.create(app.base + "/v1/desk/update/latest.yml")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, yml.statusCode());
        assertTrue(yml.body().startsWith("version: 1.2.0\n"), yml.body());
        assertTrue(yml.body().contains("sha512: " + "B".repeat(86) + "=="));
        assertEquals(200, app.call("DELETE", "/v1/admin/desk/update", admin.token(), null, "x-step-up", admin.stepup()).status());
        assertEquals(404, app.call("GET", "/v1/desk/update/manifest", null, null).status(), "withdrawn");
    }

    // ------------------------------------------------------------------ lists and quote

    @Test
    void theDeskReadsItsSeatAndPickLists() throws Exception {
        Phone a = phone("07022220008", deskA);
        Res me = as(deskA, "GET", "/v1/desk/me", null);
        assertEquals(200, me.status(), me.toString());
        assertEquals("AGENT", me.at("role"));
        assertEquals(1, ((List<?>) me.at("phones")).size());
        assertEquals(a.id(), ((Number) Json.at(((List<?>) me.at("phones")).get(0), "id")).longValue());
        assertEquals(6, ((List<?>) as(deskA, "GET", "/v1/desk/quick-tags", null).body()).size(), "counselor's six tags");
        assertEquals(200, as(deskA, "GET", "/v1/desk/brands", null).status());
        assertEquals(200, as(deskA, "GET", "/v1/desk/regions", null).status());
        assertEquals(200, as(deskA, "GET", "/v1/desk/inflow-sources", null).status());
        assertEquals(200, as(deskA, "GET", "/v1/desk/users", null).status());
        assertEquals(200, as(deskA, "GET", "/v1/desk/booking-board", null).status());
        assertEquals(403, as(deskA, "PUT", "/v1/admin/call-desk/quick-tags", Json.obj("names", List.of("x"))).status());
        Res tags = as(admin, "PUT", "/v1/admin/call-desk/quick-tags", Json.obj("names", List.of("견적만 문의", "재방문")));
        assertEquals(200, tags.status(), tags.toString());
        assertEquals(2, ((List<?>) tags.body()).size());
    }

    @Test
    void theQuoteSaysWhenNoPriceRowCoversTheCombination() throws Exception {
        long brand = Sql.on(app.db, "INSERT INTO brands (name) VALUES ('데스크견적') ON CONFLICT (name) DO UPDATE SET active = true RETURNING id").query(Long.class).single();
        Sql.on(app.db, "INSERT INTO regions (code, name) VALUES ('desk-test', '데스크시') ON CONFLICT (code) DO NOTHING").update();
        String q = "/v1/desk/quote?brand_id=" + brand + "&region_id=desk-test&pyeong=24&condition=OCCUPIED&housing_type=APARTMENT";
        Res none = as(deskA, "GET", q, null);
        assertEquals(200, none.status(), none.toString());
        assertNull(none.at("quote"));
        assertEquals("PRICE_POLICY_NOT_FOUND", none.at("unavailable_code"));
        long row = Sql.on(app.db, "INSERT INTO price_matrix (brand_id, region_code, price_per_pyeong) VALUES ($1, 'desk-test', 10000) RETURNING id", brand)
                .query(Long.class).single();
        Res priced = as(deskA, "GET", q, null);
        assertEquals(240000L, ((Number) priced.at("quote", "area_amount")).longValue());
        assertEquals(1, ((List<?>) priced.at("matrix")).size());
        assertEquals(400, as(deskA, "GET", q.replace("OCCUPIED", "WRONG"), null).status());
        Sql.on(app.db, "DELETE FROM price_matrix WHERE id = $1", row).update();
    }
}
