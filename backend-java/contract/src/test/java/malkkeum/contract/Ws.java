package malkkeum.contract;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;

/**
 * The live-event socket from the outside: the raw upgrade answer (as tests/realtime_ticket.rs::open_socket reads it)
 * and a client that collects text frames and the close frame. The JDK client answers pings itself.
 */
final class Ws implements WebSocket.Listener {
    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(WAIT).build();

    record Closed(int code, String reason) {}

    private final BlockingQueue<String> texts = new LinkedBlockingQueue<>();
    private final CompletableFuture<Closed> closed = new CompletableFuture<>();
    private final StringBuilder partial = new StringBuilder();
    private WebSocket socket;

    private Ws() {}

    /** The answer to a raw upgrade: status and, when it is not 101, the body (Content-Length bytes). */
    record Upgrade(int status, String body) {}

    /** Status code of a raw HTTP/1.1 upgrade to {@code /v1/ws?<query>} (101 when accepted); the connection is dropped after the head. */
    static int upgradeStatus(Target t, String query) { return upgrade(t, query).status(); }

    static Upgrade upgrade(Target t, String query) {
        URI u = URI.create(t.base());
        try (Socket s = new Socket(u.getHost(), u.getPort())) {
            s.setSoTimeout((int) WAIT.toMillis());
            String req = "GET /v1/ws?" + query + " HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n"
                    + "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
            InputStream in = s.getInputStream();
            StringBuilder head = new StringBuilder();
            while (!head.toString().contains("\r\n\r\n")) {
                int b = in.read();
                if (b < 0) throw new IllegalStateException("server closed before the response head: " + head);
                head.append((char) b);
            }
            int status = Integer.parseInt(head.toString().split(" ", 3)[1]);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?im)^content-length:[ \\t]*([0-9]+)").matcher(head);
            String body = status == 101 || !m.find() ? "" : new String(in.readNBytes(Integer.parseInt(m.group(1))), StandardCharsets.UTF_8);
            return new Upgrade(status, body);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Opens the socket with a ticket from POST /v1/realtime/ticket. */
    static Ws open(Target t, String ticket) {
        Ws ws = new Ws();
        URI uri = URI.create(t.base().replaceFirst("^http", "ws") + "/v1/ws?ticket=" + ticket);
        ws.socket = CLIENT.newWebSocketBuilder().connectTimeout(WAIT).buildAsync(uri, ws).orTimeout(WAIT.toSeconds(), TimeUnit.SECONDS).join();
        return ws;
    }

    /** A fresh ticket for an access token, then the socket. */
    static Ws openAs(Target t, String token) {
        Common.Res r = Common.call(t, "POST", "/v1/realtime/ticket", token, null);
        if (r.status() != 200) throw new IllegalStateException("ticket: " + r);
        return open(t, r.str("ticket"));
    }

    @Override
    public void onOpen(WebSocket ws) { ws.request(Long.MAX_VALUE); }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            texts.add(partial.toString());
            partial.setLength(0);
        }
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
        closed.complete(new Closed(code, reason));
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) { closed.completeExceptionally(error); }

    /** The next frame whose type is {@code type} within {@code wait}, skipping others; null when none came. */
    JsonNode next(String type, Duration wait) {
        long deadline = System.nanoTime() + wait.toNanos();
        try {
            while (true) {
                long left = deadline - System.nanoTime();
                String text = left <= 0 ? null : texts.poll(left, TimeUnit.NANOSECONDS);
                if (text == null) return null;
                JsonNode n = Common.JSON.readTree(text);
                if (type.equals(n.path("type").asString(""))) return n;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    JsonNode next(String type) { return next(type, WAIT); }

    /** Every frame received so far (and nothing more), as text. */
    java.util.List<String> drained() {
        java.util.List<String> out = new java.util.ArrayList<>();
        texts.drainTo(out);
        return out;
    }

    /** The close frame the server sent within {@code wait}. */
    Closed closed(Duration wait) { return closed.orTimeout(wait.toMillis(), TimeUnit.MILLISECONDS).join(); }

    /** Sends one text and one binary message of {@code size} bytes each (the server ignores what clients send). */
    void sendJunk(int size) {
        socket.sendText("x".repeat(size), true).orTimeout(WAIT.toSeconds(), TimeUnit.SECONDS).join();
        socket.sendBinary(java.nio.ByteBuffer.allocate(size), true).orTimeout(WAIT.toSeconds(), TimeUnit.SECONDS).join();
    }

    void close() {
        if (!socket.isOutputClosed()) socket.sendClose(WebSocket.NORMAL_CLOSURE, "");
        socket.abort();
    }
}
