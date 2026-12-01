package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.routes.MoneyApp.Staff;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M4.2 over HTTP: the live board, the call log search, own-desk keyphones, the 050 list staff may read, the numbers
 * with CLEANUS order attribution, the step-up CSV and the call desk cards. Calls are inserted as the M4.1 merge leaves
 * them; the dates are in January 2026, far from any other test's calls.
 */
class CallBoardAppTest {
    private static final String SECRET = "cleanus-secret-for-tests-00000000000";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final String RANGE = "?from=2026-01-10&to=2026-01-16";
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
            app.close();
        }
    }

    @BeforeEach
    void fresh() {
        for (String t : List.of("call_events", "call_rings", "call_memo_revisions", "call_memos", "calls", "desk_phones", "virtual_numbers", "cleanus_order_links")) {
            app.db.sql("DELETE FROM " + t).update();
        }
        app.db.sql("DELETE FROM integration_settings WHERE section IN ('delphicom', 'centrex', 'cleanus_bridge')").update();
        Features.set(app.db, Features.CALL_DESK, true);
        admin = app.staff("admin");
        consultant = app.staff("consultant");
        String enc = Crypto.encrypt(app.cfg.dataKey(), Crypto.Aad.INTEGRATION, SerdeJson.write(Json.obj("webhook_secret", SECRET)));
        Sql.on(app.db, "INSERT INTO integration_settings (section, secret) VALUES ('cleanus_bridge', $1)", enc).update();
    }

    private static OffsetDateTime kst(String local) { return java.time.LocalDateTime.parse(local).atOffset(KST); }

    private static long phone(String number, UUID staff) {
        return Sql.on(app.db, "INSERT INTO desk_phones (number, label, staff_id, callback_token_hash) VALUES ($1, $2, $3, $4) RETURNING id", number,
                number.substring(7) + "번", staff, UUID.randomUUID().toString()).query(Long.class).single();
    }

    /** A call; {@code ended} null keeps it open. */
    private static long call(String caller, String status, OffsetDateTime started, OffsetDateTime ended, Integer talk, UUID answeredBy) {
        return Sql.on(app.db, """
                INSERT INTO calls (caller, virtual_number, brand_name, inflow_source_name, status, started_at, connected_at, ended_at, out_duration_sec, answered_by)
                VALUES ($1, '05011112222', '도다청소', '네이버', $2, $3, CASE WHEN $2 = 'answered' THEN $3 END, $4, $5, $6) RETURNING id""",
                caller, status, started, ended, talk, answeredBy).query(Long.class).single();
    }

    private static void ring(long call, long phone, UUID staff) {
        Sql.on(app.db, "INSERT INTO call_rings (call_id, phone_id, staff_id) VALUES ($1, $2, $3)", call, phone, staff).update();
    }

    private static void order(String uuid, String caller, OffsetDateTime at, long quote, boolean canceled) {
        Sql.on(app.db, """
                INSERT INTO cleanus_order_links (uuid, version, event_id, event_type, phone_hash, status, ordered_at, quote_amount, creator_name, canceled_at)
                VALUES ($1, 1, $1, 'order.created', $2, 'RECEIVED', $3, $4, '박실장', CASE WHEN $5 THEN now() END)""",
                uuid, CallStats.phoneHash(SECRET, caller), at, quote, canceled).update();
    }

    private static List<?> items(Res r) { return (List<?>) r.at("items"); }

    @Test
    void theLiveBoardShowsOpenCallsAndMarksMyDesk() throws Exception {
        long mine = phone("07011112001", consultant.id());
        long other = phone("07011112002", admin.id());
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        call("01022223333", "answered", now.minusDays(2), now.minusDays(2).plusMinutes(1), 40, admin.id()); // the number called before
        long ringing = call("01022223333", "ringing", now.minusMinutes(1), null, null, null);
        ring(ringing, other, admin.id());
        ring(ringing, mine, consultant.id());
        long talking = call("01044445555", "answered", now.minusMinutes(3), null, null, admin.id());
        ring(talking, other, admin.id());
        call("01066667777", "missed", now.minusMinutes(2), now.minusMinutes(1), null, null);
        call("01088889999", "ringing", now.minusHours(3), null, null, null); // lost its end signal: off the board

        Res r = app.call("GET", "/v1/admin/calls/live", consultant.token(), null);
        assertEquals(200, r.status(), r.toString());
        List<?> live = items(r);
        assertEquals(2, live.size());
        assertEquals(ringing, ((Number) Json.at(live.get(0), "id")).longValue());
        assertEquals(true, Json.at(live.get(0), "at_my_desk"));
        assertEquals(1, ((Number) Json.at(live.get(0), "earlier_calls")).intValue());
        assertEquals(2, ((List<?>) Json.at(live.get(0), "rings")).size());
        assertEquals(false, Json.at(live.get(1), "at_my_desk"));
        assertEquals("j7a", Json.at(live.get(1), "answered_by_name"));

        assertEquals(403, app.call("GET", "/v1/admin/calls/live", app.customer().token(), null).status());
        Features.set(app.db, Features.CALL_DESK, false);
        assertEquals(404, app.call("GET", "/v1/admin/calls/live", consultant.token(), null).status());
        for (String path : List.of("/v1/admin/calls/stats?from=2026-01-01&to=2026-01-07", "/v1/admin/calls/attribution?from=2026-01-01&to=2026-01-07")) {
            assertEquals(404, app.call("GET", path, consultant.token(), null).status(), path);
        }
        assertEquals(404, app.call("GET", "/v1/admin/call-desk/cards", admin.token(), null).status());
    }

    @Test
    void theCallLogSearchesNumbersMemosAndMyDeskPageByPage() throws Exception {
        long mine = phone("07011112003", consultant.id());
        OffsetDateTime at = kst("2026-01-11T10:00:00");
        long a = call("01022223333", "answered", at, at.plusMinutes(2), 120, consultant.id());
        long b = call("01055556666", "missed", at.plusMinutes(5), at.plusMinutes(6), null, null);
        ring(b, mine, consultant.id());
        long c = call("01077778888", "answered", at.plusMinutes(9), at.plusMinutes(10), 30, admin.id());
        assertEquals(200, app.call("PUT", "/v1/admin/calls/" + c + "/memo", admin.token(), Json.obj("body", "이사 청소 견적", "revision", 0)).status());

        assertEquals(List.of(a), ids(app.call("GET", "/v1/admin/calls?caller=2223", consultant.token(), null)));
        assertEquals(List.of(c), ids(app.call("GET", "/v1/admin/calls?q=" + enc("견적"), consultant.token(), null)));
        assertEquals(List.of(b, a), ids(app.call("GET", "/v1/admin/calls?mine=true", consultant.token(), null)));
        assertEquals(List.of(b), ids(app.call("GET", "/v1/admin/calls?status=missed&from=2026-01-11&to=2026-01-11", consultant.token(), null)));
        assertTrue(ids(app.call("GET", "/v1/admin/calls?from=2026-01-12&to=2026-01-12", consultant.token(), null)).isEmpty());
        Res page = app.call("GET", "/v1/admin/calls?before=" + c, consultant.token(), null);
        assertEquals(List.of(b, a), ids(page));
        assertNull(page.at("next"));
        assertEquals("j7a", Json.at(items(app.call("GET", "/v1/admin/calls?caller=7778", consultant.token(), null)).get(0), "answered_by_name"));
        assertEquals("invalid_caller", app.call("GET", "/v1/admin/calls?caller=12", consultant.token(), null).code());

        Res detail = app.call("GET", "/v1/admin/calls/" + c, consultant.token(), null);
        assertEquals("j7a", Json.at(((List<?>) detail.at("memo_history")).get(0), "written_by_name"));
    }

    private static String enc(String s) { return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8); }

    private static List<Long> ids(Res r) {
        assertEquals(200, r.status(), r.toString());
        return items(r).stream().map(i -> ((Number) Json.at(i, "id")).longValue()).toList();
    }

    @Test
    void staffSeeOnlyTheirOwnDeskAndReadThe050List() throws Exception {
        phone("07011112004", consultant.id());
        phone("07011112005", admin.id());
        Sql.on(app.db, "INSERT INTO virtual_numbers (number, memo) VALUES ('05011112222', '네이버 광고')").update();
        assertEquals(2, items(app.call("GET", "/v1/admin/call-desk/phones", admin.token(), null)).size());
        List<?> own = items(app.call("GET", "/v1/admin/call-desk/phones", consultant.token(), null));
        assertEquals(1, own.size());
        assertEquals("07011112004", Json.at(own.get(0), "number"));
        Res nums = app.call("GET", "/v1/admin/call-desk/numbers", consultant.token(), null);
        assertEquals(200, nums.status(), nums.toString());
        assertEquals(1, items(nums).size());
        assertTrue(nums.at("brands") instanceof List<?> && nums.at("sources") instanceof List<?> && nums.at("regions") instanceof List<?>);
        assertEquals(403, app.call("PUT", "/v1/admin/call-desk/numbers/05011112222", consultant.token(), Json.obj("memo", "x")).status());
        assertEquals(403, app.call("POST", "/v1/admin/call-desk/phones", consultant.token(), Json.obj("number", "07011112006")).status());
    }

    @Test
    @SuppressWarnings("unchecked")
    void statsCountEveryCallAndPutEachOrderOnTheCallThatBroughtIt() throws Exception {
        long desk = phone("07011112007", consultant.id());
        long first = call("01022223333", "answered", kst("2026-01-10T10:00:00"), kst("2026-01-10T10:01:00"), 60, consultant.id());
        long again = call("01022223333", "missed", kst("2026-01-12T15:00:00"), kst("2026-01-12T15:01:00"), null, null);
        ring(again, desk, consultant.id());
        call("01055556666", "answered", kst("2026-01-13T09:00:00"), kst("2026-01-13T09:02:00"), 120, admin.id());
        call("01077778888", "answered", kst("2026-01-20T09:00:00"), kst("2026-01-20T09:01:00"), 10, admin.id()); // after the range
        order("o-1", "010-2222-3333", kst("2026-01-15T11:00:00"), 300_000, false);
        order("o-2", "01055556666", kst("2026-01-14T11:00:00"), 999_000, true); // cancelled: never booked
        order("o-3", "01099990000", kst("2026-01-14T12:00:00"), 50_000, false); // no call led to it

        Res r = app.call("GET", "/v1/admin/calls/stats" + RANGE, consultant.token(), null);
        assertEquals(200, r.status(), r.toString());
        assertEquals(true, r.at("attribution"));
        Map<String, Object> total = (Map<String, Object>) r.at("total");
        assertEquals(3L, ((Number) total.get("received")).longValue());
        assertEquals(2L, ((Number) total.get("answered")).longValue());
        assertEquals(1L, ((Number) total.get("missed")).longValue());
        assertEquals(90L, ((Number) total.get("avg_talk_sec")).longValue());
        assertEquals(2L, ((Number) total.get("leads")).longValue());
        assertEquals(1L, ((Number) total.get("booked")).longValue());
        assertEquals(300_000L, ((Number) total.get("revenue")).longValue());
        List<Map<String, Object>> staff = (List<Map<String, Object>>) r.at("by_staff");
        Map<String, Object> mine = staff.stream().filter(s -> consultant.id().toString().equals(s.get("id"))).findFirst().orElseThrow();
        assertEquals(2L, ((Number) mine.get("received")).longValue(), "answered by them, and missed at their desk");
        assertEquals(1L, ((Number) mine.get("booked")).longValue());

        Res attr = app.call("GET", "/v1/admin/calls/attribution" + RANGE, consultant.token(), null);
        assertEquals(200, attr.status(), attr.toString());
        assertEquals(2L, ((Number) attr.at("matched")).longValue());
        assertEquals(1L, ((Number) attr.at("unmatched")).longValue());
        Object o1 = items(attr).stream().filter(i -> "o-1".equals(Json.at(i, "uuid"))).findFirst().orElseThrow();
        assertEquals(first, ((Number) Json.at(o1, "first_call", "id")).longValue());

        // without the bridge key there are no orders to count
        app.db.sql("DELETE FROM integration_settings WHERE section = 'cleanus_bridge'").update();
        Res bare = app.call("GET", "/v1/admin/calls/stats" + RANGE, consultant.token(), null);
        assertEquals(false, bare.at("attribution"));
        assertEquals(0L, ((Number) Json.at(bare.body(), "total", "booked")).longValue());
        assertEquals(false, app.call("GET", "/v1/admin/calls/attribution" + RANGE, consultant.token(), null).at("configured"));

        assertEquals("range_too_large", app.call("GET", "/v1/admin/calls/stats?from=2026-01-01&to=2026-06-01", consultant.token(), null).code());
        assertEquals(403, app.call("GET", "/v1/admin/calls/stats" + RANGE, app.customer().token(), null).status());
    }

    @Test
    void theCsvAsksForAStepUpAndCarriesNoCallerNumber() throws Exception {
        call("01022223333", "answered", kst("2026-01-10T10:00:00"), kst("2026-01-10T10:01:00"), 60, consultant.id());
        String path = "/v1/admin/calls/stats/export" + RANGE;
        assertEquals("stepup_required", app.call("GET", path, consultant.token(), null).code());
        HttpResponse<String> csv = HTTP.send(HttpRequest.newBuilder(URI.create(app.base + path)).header("authorization", "Bearer " + consultant.token())
                .header("x-step-up", consultant.stepup()).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, csv.statusCode(), csv.body());
        assertTrue(csv.headers().firstValue("content-type").orElse("").startsWith("text/csv"));
        assertTrue(csv.body().contains("전체"), csv.body());
        assertFalse(csv.body().contains("01022223333") || csv.body().contains("2222-3333"), "no caller number in the file");
        assertEquals(1L, app.count("SELECT count(*) FROM audit_log WHERE action = 'call.stats_export' AND actor_id = $1", consultant.id()));
    }

    @Test
    void theCallDeskCardsAreAdminReadOnlyAndNeverCarryTheSecret() throws Exception {
        Res r = app.call("GET", "/v1/admin/call-desk/cards", admin.token(), null);
        assertEquals(200, r.status(), r.toString());
        List<?> cards = (List<?>) r.at("cards");
        assertEquals(List.of("delphicom", "centrex", "cleanus_bridge"), cards.stream().map(c -> Json.at(c, "code")).toList());
        assertFalse(r.toString().contains(SECRET), "write-only");
        assertTrue(((String) r.at("webhooks", "centrex_ring")).endsWith("/v1/webhooks/centrex/ring.html"));
        assertEquals(403, app.call("GET", "/v1/admin/call-desk/cards", consultant.token(), null).status());
    }
}
