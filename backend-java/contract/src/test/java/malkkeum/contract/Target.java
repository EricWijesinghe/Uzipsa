package malkkeum.contract;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.json.JsonMapper;

/** One server reached over HTTP/1.1 by base URL. Nothing here knows which implementation answers. */
public final class Target {
    private static final String HEAD_END = "\r\n\r\n";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();

    private final String base;
    private final Duration timeout;

    private Target(String base) { this(base, TIMEOUT); }

    private Target(String base, Duration timeout) {
        this.base = base.replaceAll("/+$", "");
        this.timeout = timeout;
    }

    /** The same server with another per-request timeout (a call that waits on an outside host, e.g. a failing DNS lookup). */
    public Target withTimeout(Duration t) { return new Target(base, t); }

    /** The server under test. Fails loudly when CONTRACT_BASE_URL is missing. */
    public static Target underTest() {
        String url = System.getenv("CONTRACT_BASE_URL");
        if (url == null || url.isBlank()) throw new IllegalStateException("set CONTRACT_BASE_URL to the server under test");
        return new Target(url);
    }

    public static Optional<Target> reference() {
        String url = System.getenv("CONTRACT_REFERENCE_URL");
        return url == null || url.isBlank() ? Optional.empty() : Optional.of(new Target(url));
    }

    /** A server at a URL known only at run time (the stop/drain test's containers). */
    public static Target at(String url) { return new Target(url); }

    public String base() { return base; }

    private static final long CONFIG_CACHE_WAIT_NANOS = 35_000_000_000L;
    private static final long CONFIG_POLL_MILLIS = 500;

    /**
     * Waits (at most one 30 s cache lifetime) until both servers stamp the same x-brand-version. Each keeps the config
     * document 30 s in process, so a settings row another suite changed in SQL reaches the two copies at different times.
     */
    public static void awaitSameBrand(Target a, Target b) {
        long until = System.nanoTime() + CONFIG_CACHE_WAIT_NANOS;
        while (!java.util.Objects.equals(a.send("GET", "/v1/config", null).header("x-brand-version"),
                b.send("GET", "/v1/config", null).header("x-brand-version")) && System.nanoTime() < until) {
            try {
                Thread.sleep(CONFIG_POLL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    public record Response(int status, Map<String, List<String>> headers, byte[] body) {
        public String text() { return new String(body, StandardCharsets.UTF_8); }
        /** The body as plain Java (Map, List, String, Number, Boolean, null). */
        public Object json() { return JSON.readValue(body, Object.class); }

        @SuppressWarnings("unchecked")
        public Map<String, Object> object() { return (Map<String, Object>) json(); }
        /** First value of a header, or null. Names are case-insensitive (the JDK lower-cases them). */
        public String header(String name) {
            List<String> v = headers.get(name.toLowerCase(java.util.Locale.ROOT));
            return v == null || v.isEmpty() ? null : v.get(0);
        }
    }

    /**
     * The one recorded header difference (03-tests-deploy-contract.md): Tomcat adds `Connection: close` to every 400,
     * 408, 411, 413, 414, 500, 501 and 503 (Http11Processor.statusDropsConnection, not configurable) where hyper keeps
     * the connection open. Caddy sits in front of the API, so clients keep their own connection either way. True when
     * that is the only difference in {@code connection} between two answers of the same status.
     */
    public static boolean knownConnectionClose(Response a, Response b) {
        String ca = a.header("connection");
        String cb = b.header("connection");
        return a.status() == b.status() && CLOSING.contains(a.status()) && (ca == null) != (cb == null)
                && "close".equalsIgnoreCase(ca == null ? cb : ca);
    }

    private static final java.util.Set<Integer> CLOSING = java.util.Set.of(400, 408, 411, 413, 414, 500, 501, 503);

    public Response get(String path, String... headers) { return send("GET", path, null, headers); }

    /**
     * A request written byte for byte on a fresh socket, for targets the JDK client refuses to send (`|`, broken
     * percent-encoding, a false Content-Length). {@code head} is the request line plus headers, without the blank line;
     * Host and Connection: close are added. The body is not sent, and the server must answer without it.
     */
    public Response raw(String head) {
        URI u = URI.create(base);
        int port = u.getPort() < 0 ? 80 : u.getPort();
        try (Socket s = new Socket(u.getHost(), port)) {
            s.setSoTimeout((int) TIMEOUT.toMillis());
            String req = head + "\r\nhost: " + u.getHost() + ":" + port + "\r\nconnection: close\r\n\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            return readResponse(s.getInputStream());
        } catch (IOException e) {
            throw new IllegalStateException("raw " + head.lines().findFirst().orElse("") + ": " + e, e);
        }
    }

    /**
     * Reads one response: up to the end of the head, then Content-Length body bytes (or to EOF without one). Never waits
     * for the server to close: Tomcat keeps a connection open while it tries to swallow a body that was never sent.
     */
    private static Response readResponse(java.io.InputStream in) throws IOException {
        java.io.ByteArrayOutputStream got = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) >= 0; ) {
            got.write(buf, 0, n);
            if (complete(got.toByteArray())) break;
        }
        return parse(got.toByteArray());
    }

    private static boolean complete(byte[] all) {
        String text = new String(all, StandardCharsets.ISO_8859_1);
        int end = text.indexOf(HEAD_END);
        if (end < 0) return false;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?im)^content-length:\\s*(\\d+)").matcher(text.substring(0, end));
        return m.find() && all.length - end - HEAD_END.length() >= Long.parseLong(m.group(1));
    }

    /** status line, headers (lower-cased names), then the body cut at Content-Length. */
    private static Response parse(byte[] all) {
        String text = new String(all, StandardCharsets.ISO_8859_1);
        int end = text.indexOf("\r\n\r\n");
        if (end < 0) throw new IllegalStateException("no response head in: " + text);
        String[] lines = text.substring(0, end).split("\r\n");
        int status = Integer.parseInt(lines[0].split(" ", 3)[1]);
        Map<String, List<String>> h = new java.util.TreeMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            h.computeIfAbsent(lines[i].substring(0, colon).strip().toLowerCase(java.util.Locale.ROOT), k -> new java.util.ArrayList<>())
                    .add(lines[i].substring(colon + 1).strip());
        }
        byte[] body = java.util.Arrays.copyOfRange(all, end + 4, all.length);
        List<String> len = h.get("content-length");
        if (len != null) body = java.util.Arrays.copyOf(body, Math.min(body.length, Integer.parseInt(len.get(0))));
        return new Response(status, h, body);
    }

    /** headers: alternating name, value. body: null for none. */
    public Response send(String method, String path, String body, String... headers) {
        return sendBytes(method, path, body == null ? null : body.getBytes(StandardCharsets.UTF_8), headers);
    }

    /** {@link #send(String, String, String, String...)} with the body as raw bytes (not necessarily UTF-8). */
    public Response sendBytes(String method, String path, byte[] body, String... headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        for (int i = 0; i + 1 < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        try {
            HttpResponse<byte[]> r = CLIENT.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
            Map<String, List<String>> h = new java.util.TreeMap<>();
            r.headers().map().forEach((k, v) -> h.put(k.toLowerCase(java.util.Locale.ROOT), v));
            return new Response(r.statusCode(), h, r.body());
        } catch (IOException e) {
            throw new IllegalStateException(method + " " + base + path + ": " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
