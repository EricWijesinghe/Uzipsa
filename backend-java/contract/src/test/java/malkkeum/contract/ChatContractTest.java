package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * routes/chat.rs over HTTP. chatThreadsPageByCursorForCustomersAndPartners is rust: tests/hardening.rs
 * chat_threads_page_by_cursor_for_customers_and_partners with the partner side read from /v1/chat/threads (the
 * /v1/partner/threads half lands with the partner slice). The rest pins each handler's rules: topic and text bounds,
 * own threads only, staff replies notifying the member, unread counters, message paging and the daily thread quota.
 */
class ChatContractTest extends ChatSuite {
    record Page(int status, JsonNode body, String next) {}

    private Page page(String uri, String token) {
        Target.Response r = app.get(uri, "authorization", "Bearer " + token);
        return new Page(r.status(), Common.JSON.readTree(r.body()), r.header("x-next-cursor"));
    }

    /** hardening.rs::walk: every page at limit=2, the `key` of each row in order. */
    private List<String> walk(String base, String token, String key) {
        String sep = base.contains("?") ? "&" : "?";
        List<String> ids = new ArrayList<>();
        String cursor = null;
        for (int p = 0; p < 10; p++) {
            String uri = base + sep + "limit=2" + (cursor == null ? "" : "&cursor=" + cursor);
            Page pg = page(uri, token);
            assertEquals(200, pg.status(), uri + ": " + pg.body());
            assertTrue(pg.body().size() <= 2);
            pg.body().forEach(r -> ids.add(r.get(key).asString()));
            if (pg.next() == null) {
                assertTrue(p >= 1, base + ": 3 rows at limit 2 need a second page");
                return ids;
            }
            cursor = pg.next();
        }
        throw new AssertionError(base + ": the cursor never ended");
    }

    private void assertPages(String base, String token, String key, List<String> expected) {
        assertEquals(expected, walk(base, token, key), base);
        String sep = base.contains("?") ? "&" : "?";
        assertEquals(400, page(base + sep + "limit=0", token).status(), "limit 0 is refused");
        Page bad = page(base + sep + "cursor=not-a-cursor", token);
        assertEquals(400, bad.status());
        assertEquals("invalid_cursor", bad.body().path("error").path("code").asString(""));
        Page all = page(base, token);
        assertEquals(200, all.status());
        assertEquals(expected.size(), all.body().size(), "default page holds all three");
        assertNull(all.next(), "no cursor on a short page");
    }

    private String pro(String phone) {
        UUID id = UUID.randomUUID();
        Common.exec("INSERT INTO pros (id, name, phone, status) VALUES ($1, 'P', $2, 'verified')", id, Common.digits(phone));
        return Common.issueAccess(id, "pro", 0);
    }

    private String open(String token, String topic) {
        Common.Res r = call(app, "POST", "/v1/chat/threads", token, Map.of("topic", topic));
        assertEquals(200, r.status(), r.toString());
        return r.str("id");
    }

    @Test
    void chatThreadsPageByCursorForCustomersAndPartners() {
        String pro = pro("010-5420-0101");
        String c = Common.login(app, "010-5420-0001", "customer")[0];
        List<String> mine = new ArrayList<>();
        List<String> theirs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            mine.add(open(c, "topic " + i));
            theirs.add(open(pro, "pro topic " + i));
        }
        Collections.reverse(mine);
        Collections.reverse(theirs);
        assertPages("/v1/chat/threads", c, "id", mine);
        assertPages("/v1/chat/threads", pro, "id", theirs);
    }

    @Test
    void topicsAreBoundedAndOnlyMembersOpenThreads() {
        String c = Common.login(app, "010-5420-0002", "customer")[0];
        for (String topic : new String[] {"", "   ", "가".repeat(61)}) {
            Common.Res r = call(app, "POST", "/v1/chat/threads", c, Map.of("topic", topic));
            assertEquals(400, r.status(), topic);
            assertEquals("invalid_topic", r.code());
        }
        String id = open(c, " " + "가".repeat(59));
        assertEquals("가".repeat(59), Common.one("SELECT topic FROM chat_threads WHERE id = $1", UUID.fromString(id)), "stored trimmed");
        assertEquals(400, call(app, "POST", "/v1/chat/threads", c, Map.of("topic", " " + "가".repeat(60))).status(), "the bound counts the untrimmed topic");
        String staff = (String) Common.staffToken("staff_consultant")[0];
        assertEquals(403, call(app, "POST", "/v1/chat/threads", staff, Map.of("topic", "x")).status());
        assertEquals(403, call(app, "GET", "/v1/chat/threads", staff, null).status());
        assertEquals(401, call(app, "GET", "/v1/chat/threads", null, null).status());
        Common.Res notMine = call(app, "POST", "/v1/chat/threads", c, Map.of("topic", "예약", "booking_id", UUID.randomUUID().toString()));
        assertEquals(404, notMine.status(), "a booking that is not the caller's");
        assertEquals(422, call(app, "POST", "/v1/chat/threads", c, Map.of("booking_id", UUID.randomUUID().toString())).status(), "topic is required");
    }

    @Test
    void membersReachOnlyTheirOwnThreadsAndStaffReachAll() {
        String c = Common.login(app, "010-5420-0003", "customer")[0];
        String other = Common.login(app, "010-5420-0004", "customer")[0];
        String staff = (String) Common.staffToken("staff_consultant")[0];
        String t = open(c, "문의");
        Map<String, Object> text = Map.of("kind", "text", "text", "hi");
        assertEquals(404, call(app, "GET", "/v1/chat/threads/" + t + "/messages", other, null).status());
        assertEquals(404, call(app, "POST", "/v1/chat/threads/" + t + "/messages", other, text).status());
        assertEquals(404, call(app, "POST", "/v1/chat/threads/" + t + "/read", other, null).status());
        assertEquals(404, call(app, "GET", "/v1/chat/threads/" + UUID.randomUUID() + "/messages", c, null).status());
        assertEquals(200, call(app, "GET", "/v1/chat/threads/" + t + "/messages", staff, null).status());
        assertEquals(400, call(app, "GET", "/v1/chat/threads/not-a-uuid/messages", c, null).status());
    }

    @Test
    void outgoingMessagesAreValidated() {
        String c = Common.login(app, "010-5420-0005", "customer")[0];
        String t = open(c, "문의");
        String uri = "/v1/chat/threads/" + t + "/messages";
        for (Object body : List.<Object>of(Map.of("kind", "text", "text", "  "), Map.of("kind", "text", "text", "a".repeat(2001)),
                Map.of("kind", "photo", "url", "https://evil.example/files/0123456789abcdef0123456789abcdef.jpg"),
                Map.of("kind", "photo", "url", "/files/0123456789abcdef0123456789abcdef.gif"))) {
            Common.Res r = call(app, "POST", uri, c, body);
            assertEquals(400, r.status(), body.toString());
            assertEquals("invalid_message", r.code());
        }
        assertEquals(422, call(app, "POST", uri, c, Map.of("kind", "video", "url", "x")).status(), "unknown kind");
        assertEquals(422, call(app, "POST", uri, c, Map.of("text", "no kind")).status(), "missing tag");
        assertEquals(400, call(app, "POST", uri, c, Map.of("kind", "text", "text", " " + "😀".repeat(2000))).status(), "the bound counts the untrimmed text");
        assertEquals("x", call(app, "POST", uri, c, Map.of("kind", "text", "text", " x ")).body().path("body").path("text").asString(), "stored trimmed");
        Common.Res ok = call(app, "POST", uri, c, Map.of("kind", "text", "text", "😀".repeat(2000)));
        assertEquals(200, ok.status(), "2000 characters, counted as characters");
        assertEquals("😀".repeat(2000), ok.body().path("body").path("text").asString());
        assertEquals(Common.JSON.createArrayNode().add("body").add("created_at").add("id").add("kind").add("sender").add("thread_id"),
                fieldNames(ok.body()), "MessageRow fields, keys sorted (the sign_json layer rewrites every JSON body)");
        assertEquals("customer", ok.str("sender"));
        assertEquals("text", ok.str("kind"));
    }

    @Test
    void staffRepliesNotifyTheMemberAndUnreadCountersFollowEachSide() {
        String[] c = Common.login(app, "010-5420-0006", "customer");
        String staff = (String) Common.staffToken("staff_consultant")[0];
        String t = open(c[0], "문의");
        UUID tid = UUID.fromString(t);
        call(app, "POST", "/v1/chat/threads/" + t + "/messages", c[0], Map.of("kind", "text", "text", "one"));
        call(app, "POST", "/v1/chat/threads/" + t + "/messages", c[0], Map.of("kind", "text", "text", "two"));
        assertEquals(List.of(0, 2), counters(tid));
        Common.Res reply = call(app, "POST", "/v1/chat/threads/" + t + "/messages", staff, Map.of("kind", "text", "text", "답변 " + "x".repeat(100)));
        assertEquals(200, reply.status(), reply.toString());
        assertEquals("staff", reply.str("sender"));
        assertEquals(List.of(1, 2), counters(tid));
        List<List<Object>> inbox = Common.rows("SELECT kind, data->>'title', data->>'body' FROM notifications WHERE owner_role = 'customer' AND owner_id = $1", UUID.fromString(c[1]));
        assertEquals(1, inbox.size(), "one inbox row for the member");
        assertEquals("chat.message", inbox.get(0).get(0));
        assertEquals("상담팀", inbox.get(0).get(1));
        assertEquals("답변 " + "x".repeat(77), inbox.get(0).get(2), "preview: the first 80 characters");
        assertEquals(200, call(app, "POST", "/v1/chat/threads/" + t + "/read", c[0], null).status());
        assertEquals(List.of(0, 2), counters(tid));
        Common.Res read = call(app, "POST", "/v1/chat/threads/" + t + "/read", staff, null);
        assertEquals("{\"ok\":true}", read.body().toString());
        assertEquals(List.of(0, 0), counters(tid));

        Page threads = page("/v1/chat/threads", c[0]);
        JsonNode row = threads.body().get(0);
        assertEquals(Common.JSON.createArrayNode().add("audience").add("booking_id").add("closed").add("id").add("last_message").add("last_message_at")
                .add("pro_id").add("topic").add("unread_member").add("unread_staff").add("user_id"), fieldNames(row), "ThreadRow fields, keys sorted");
        assertEquals("staff", row.path("last_message").path("sender").asString());
        assertEquals("customer", row.path("audience").asString());
    }

    @Test
    void messagesPageBackwardsByCreatedAt() {
        String c = Common.login(app, "010-5420-0007", "customer")[0];
        String t = open(c, "문의");
        List<String> sent = new ArrayList<>();
        for (int i = 0; i < 5; i++) sent.add(call(app, "POST", "/v1/chat/threads/" + t + "/messages", c, Map.of("kind", "text", "text", "m" + i)).str("id"));
        Common.Res last = call(app, "GET", "/v1/chat/threads/" + t + "/messages?limit=2", c, null);
        assertEquals(sent.subList(3, 5), ids(last.body()), "the newest page, oldest first");
        String before = last.body().get(0).get("created_at").asString();
        Common.Res older = call(app, "GET", "/v1/chat/threads/" + t + "/messages?limit=2&before=" + java.net.URLEncoder.encode(before, java.nio.charset.StandardCharsets.UTF_8), c, null);
        assertEquals(sent.subList(1, 3), ids(older.body()));
        assertEquals(400, call(app, "GET", "/v1/chat/threads/" + t + "/messages?limit=0", c, null).status());
        assertEquals(400, call(app, "GET", "/v1/chat/threads/" + t + "/messages?before=yesterday", c, null).status());
    }

    @Test
    void customersOpenALimitedNumberOfFreeThreadsPerDay() {
        String c = Common.login(app, "010-5420-0008", "customer")[0];
        String pro = pro("010-5420-0102");
        Common.exec("INSERT INTO settings (key, value) VALUES ('reg.max_threads_per_day', '2'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value");
        open(c, "1");
        open(c, "2");
        Common.Res third = call(app, "POST", "/v1/chat/threads", c, Map.of("topic", "3"));
        assertEquals(429, third.status(), third.toString());
        assertEquals("thread_quota", third.code());
        for (int i = 0; i < 3; i++) open(pro, "partner " + i);
    }

    private static List<Integer> counters(UUID thread) {
        List<Object> r = Common.rows("SELECT unread_member, unread_staff FROM chat_threads WHERE id = $1", thread).get(0);
        return List.of(((Number) r.get(0)).intValue(), ((Number) r.get(1)).intValue());
    }

    private static List<String> ids(JsonNode rows) {
        List<String> out = new ArrayList<>();
        rows.forEach(r -> out.add(r.get("id").asString()));
        return out;
    }

    private static JsonNode fieldNames(JsonNode n) {
        var a = Common.JSON.createArrayNode();
        n.propertyNames().forEach(a::add);
        return a;
    }
}
