package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Differential check of chat, uploads, files and the socket route on one database: each request goes to the reference
 * server, then to the server under test; status, contract headers and body must match (request ids normalised, and in
 * the write answers the new ids, times and file names).
 */
class ChatParityTest extends ChatSuite {
    private static final List<String> HEADERS = List.of("content-type", "cache-control", "vary", "allow", "x-brand-version", "x-next-cursor",
            "content-disposition", "x-content-type-options", "access-control-expose-headers", "connection");
    private static final Set<String> RANDOM = Set.of("id", "created_at", "url", "last_message_at");
    private static final String JSON = "application/json";
    private Target ref;

    record Case(String method, String path, byte[] body, String[] headers) {
        @Override public String toString() {
            String text = body == null ? null : new String(body, StandardCharsets.UTF_8);
            return method + " " + path + (text == null ? "" : " " + text.substring(0, Math.min(80, text.length())));
        }
    }

    @BeforeEach
    void needsTwoServers() {
        ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
        Target.awaitSameBrand(app, ref);
    }

    private static Case as(String token, String method, String path, String body, String... more) {
        List<String> h = new ArrayList<>();
        if (token != null) h.addAll(List.of("authorization", "Bearer " + token));
        if (body != null) h.addAll(List.of("content-type", JSON));
        h.addAll(List.of(more));
        return new Case(method, path, body == null ? null : body.getBytes(StandardCharsets.UTF_8), h.toArray(String[]::new));
    }

    private static Case multipart(String token, byte[] data, String type) {
        String boundary = "XBOUNDARY";
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"p\"\r\nContent-Type: " + type + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        b.writeBytes(data);
        b.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return new Case("POST", "/v1/uploads", b.toByteArray(), new String[] {"authorization", "Bearer " + token, "content-type", "multipart/form-data; boundary=" + boundary});
    }

    private String diff(Case c, boolean normaliseRandom) {
        Target.Response b = ref.sendBytes(c.method(), c.path(), c.body(), c.headers());
        Target.Response a = app.sendBytes(c.method(), c.path(), c.body(), c.headers());
        if (a.status() != b.status()) return c + ": status " + a.status() + " vs reference " + b.status() + " (" + a.text() + " | " + b.text() + ")";
        Map<String, List<String>> ha = headers(a);
        Map<String, List<String>> hb = headers(b);
        if (Target.knownConnectionClose(a, b)) {
            ha.remove("connection");
            hb.remove("connection");
        }
        if (!ha.equals(hb)) return c + ": headers " + ha + " vs " + hb;
        String na = normalised(a, normaliseRandom);
        String nb = normalised(b, normaliseRandom);
        return na.equals(nb) ? null : c + ": body " + na + " vs " + nb;
    }

    private static Map<String, List<String>> headers(Target.Response r) {
        Map<String, List<String>> out = new TreeMap<>();
        for (String h : HEADERS) if (r.headers().containsKey(h)) out.put(h, r.headers().get(h));
        return out;
    }

    private static String normalised(Target.Response r, boolean normaliseRandom) {
        String id = r.header("x-request-id");
        String text = id == null ? r.text() : r.text().replace(id, "<request-id>");
        if (!normaliseRandom || text.isEmpty() || !"application/json".equals(r.header("content-type"))) return text;
        return scrub(Common.JSON.readTree(text)).toString();
    }

    private static JsonNode scrub(JsonNode n) {
        if (n instanceof ObjectNode o) {
            for (String k : RANDOM) if (o.has(k) && !o.get(k).isNull()) o.put(k, "<" + k + ">");
            o.properties().forEach(e -> scrub(e.getValue()));
        } else if (n.isArray()) n.forEach(ChatParityTest::scrub);
        return n;
    }

    private void same(List<Case> cases, boolean normaliseRandom) {
        List<String> diffs = new ArrayList<>();
        for (Case c : cases) {
            String d = diff(c, normaliseRandom);
            if (d != null) diffs.add(d);
        }
        assertEquals(List.of(), diffs);
    }

    @Test
    void readsAndErrorAnswersMatch() {
        String[] c = Common.login(app, "010-7200-0001", "customer");
        String other = Common.login(app, "010-7200-0002", "customer")[0];
        String staff = (String) Common.staffToken("staff_consultant")[0];
        String thread = Common.call(app, "POST", "/v1/chat/threads", c[0], Map.of("topic", "비교")).str("id");
        for (int i = 0; i < 3; i++) Common.call(app, "POST", "/v1/chat/threads/" + thread + "/messages", c[0], Map.of("kind", "text", "text", "m" + i));
        Common.call(app, "POST", "/v1/chat/threads", c[0], Map.of("topic", "둘째"));
        String upload = UploadsContractTest.uploadPng(app, c[0]);
        String name = upload.substring(upload.indexOf("/v1/files/") + "/v1/files/".length()).split("\\?")[0];
        String msgs = "/v1/chat/threads/" + thread + "/messages";
        List<Case> cases = new ArrayList<>(List.of(
                as(c[0], "GET", "/v1/chat/threads", null),
                as(c[0], "GET", "/v1/chat/threads?limit=1", null),
                as(c[0], "GET", "/v1/chat/threads?limit=0", null),
                as(c[0], "GET", "/v1/chat/threads?limit=101", null),
                as(c[0], "GET", "/v1/chat/threads?limit=x", null),
                as(c[0], "GET", "/v1/chat/threads?cursor=not-a-cursor", null),
                as(staff, "GET", "/v1/chat/threads", null),
                as(null, "GET", "/v1/chat/threads", null),
                as(c[0], "GET", msgs, null),
                as(c[0], "GET", msgs + "?limit=2", null),
                as(c[0], "GET", msgs + "?before=2000-01-01T00:00:00Z", null),
                as(c[0], "GET", msgs + "?before=yesterday", null),
                as(staff, "GET", msgs, null),
                as(other, "GET", msgs, null),
                as(c[0], "GET", "/v1/chat/threads/" + UUID.randomUUID() + "/messages", null),
                as(c[0], "GET", "/v1/chat/threads/nope/messages", null),
                as(c[0], "POST", "/v1/chat/threads", "{\"topic\":\"\"}"),
                as(c[0], "POST", "/v1/chat/threads", "{\"topic\":\"" + "가".repeat(61) + "\"}"),
                as(c[0], "POST", "/v1/chat/threads", "{\"topic\":\"x\",\"booking_id\":\"" + UUID.randomUUID() + "\"}"),
                as(c[0], "POST", "/v1/chat/threads", "{\"topic\":\"x\",\"booking_id\":\"nope\"}"),
                as(c[0], "POST", "/v1/chat/threads", "{}"),
                as(c[0], "POST", "/v1/chat/threads", "{\"topic\":"),
                as(c[0], "POST", "/v1/chat/threads", "[\"x\"]", "content-type", "text/plain"),
                as(staff, "POST", "/v1/chat/threads", "{\"topic\":\"x\"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"text\",\"text\":\"  \"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"text\",\"text\":\"" + "a".repeat(2001) + "\"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"photo\",\"url\":\"https://evil.example/x.jpg\"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"photo\",\"url\":\"/files/ffffffffffffffffffffffffffffffff.jpg\"}"),
                as(other, "POST", msgs, "{\"kind\":\"photo\",\"url\":\"/files/" + name + "\"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"video\"}"),
                as(c[0], "POST", msgs, "{\"text\":\"x\"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"text\"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"text\",\"text\":1}"),
                as(other, "POST", msgs, "{\"kind\":\"text\",\"text\":\"x\"}"),
                as(other, "POST", "/v1/chat/threads/" + thread + "/read", null),
                as(c[0], "DELETE", msgs, null),
                as(c[0], "PUT", "/v1/chat/threads", "{}"),
                as(null, "GET", "/v1/files/" + name, null),
                as(null, "GET", "/v1/files/" + name + "?exp=1&sig=00", null),
                as(null, "GET", "/v1/files/" + name + "?exp=x&sig=00", null),
                as(null, "GET", "/v1/files/..%2Fsecret.png?exp=1&sig=00", null),
                as(null, "GET", "/v1/files/nothex.png?exp=1&sig=00", null),
                as(null, "GET", "/files/" + name, null),
                as(null, "POST", "/v1/files/" + name, null),
                as(null, "GET", "/v1/ws", null),
                as(null, "GET", "/v1/ws?ticket=nope", null),
                as(null, "POST", "/v1/ws", null),
                as(null, "POST", "/v1/uploads", null),
                as(c[0], "POST", "/v1/uploads", "{}"),
                as(c[0], "GET", "/v1/uploads", null),
                multipart(c[0], "hello".getBytes(StandardCharsets.UTF_8), "text/plain"),
                multipart(c[0], new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0x00, 0x40, 'E'}, "image/jpeg"),
                new Case("POST", "/v1/uploads", "--X--\r\n".getBytes(StandardCharsets.UTF_8), new String[] {"authorization", "Bearer " + c[0], "content-type", "multipart/form-data; boundary=X"}),
                new Case("POST", "/v1/uploads", new byte[0], new String[] {"authorization", "Bearer " + c[0], "content-type", "multipart/form-data"})));
        same(cases, false);
        for (String q : new String[] {"", "ticket=nope", "token=nope", "ticket=", "ticket=a&token=b"}) {
            Ws.Upgrade a = Ws.upgrade(app, q);
            Ws.Upgrade b = Ws.upgrade(ref, q);
            assertEquals(b.status(), a.status(), "upgrade ?" + q);
            assertEquals(b.body().replaceAll("\"request_id\":\"[^\"]*\"", ""), a.body().replaceAll("\"request_id\":\"[^\"]*\"", ""), "upgrade ?" + q);
        }
    }

    @Test
    void writeAnswersMatch() {
        String[] c = Common.login(app, "010-7200-0003", "customer");
        String staff = (String) Common.staffToken("staff_consultant")[0];
        String thread = Common.call(app, "POST", "/v1/chat/threads", c[0], Map.of("topic", "쓰기")).str("id");
        String msgs = "/v1/chat/threads/" + thread + "/messages";
        String upload = UploadsContractTest.uploadPng(app, c[0]);
        String path = upload.substring(upload.indexOf("/v1/files/") + 3).split("\\?")[0];
        same(List.of(
                as(c[0], "POST", "/v1/chat/threads", "{\"topic\":\"  새 상담  \"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"text\",\"text\":\"  안녕 \\\"하세요\\\" / 😀 \"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"photo\",\"url\":\"" + upload + "\"}"),
                as(c[0], "POST", msgs, "{\"kind\":\"photo\",\"url\":\"" + path + "\"}"),
                as(staff, "POST", msgs, "{\"kind\":\"text\",\"text\":\"답변\",\"extra\":1}"),
                as(c[0], "POST", "/v1/chat/threads/" + thread + "/read", null),
                as(staff, "POST", "/v1/chat/threads/" + thread + "/read", null),
                multipart(c[0], UploadsContractTest.PNG, "image/png"),
                multipart(c[0], UploadsContractTest.jpegWithGps(), "application/octet-stream")), true);
        // Both servers wrote the same rows: the reference's and this server's inbox rows for the staff reply are equal.
        List<List<String>> inbox = Common.rows("SELECT kind, data - 'data', (data #> '{data,message}') - 'id' - 'created_at' FROM notifications WHERE owner_id = $1 ORDER BY created_at",
                UUID.fromString(c[1])).stream().map(r -> List.of(String.valueOf(r.get(0)), String.valueOf(r.get(1)), String.valueOf(r.get(2)))).toList();
        assertEquals(2, inbox.size());
        assertEquals(inbox.get(0), inbox.get(1));
        List<List<Object>> bodies = Common.rows("SELECT sender, kind, body::text FROM chat_messages WHERE thread_id = $1 ORDER BY created_at", UUID.fromString(thread));
        assertEquals(8, bodies.size());
        for (int i = 0; i < 8; i += 2) assertEquals(bodies.get(i), bodies.get(i + 1), "stored message " + i / 2);
        // The uploaded files: the reference's and this server's stripped JPEGs are byte-equal.
        List<List<Object>> sizes = Common.rows("SELECT bytes FROM uploads WHERE owner_id = $1 ORDER BY created_at", UUID.fromString(c[1]));
        assertEquals(5, sizes.size());
        assertEquals(sizes.get(1), sizes.get(2));
        assertEquals(sizes.get(3), sizes.get(4));
    }
}
