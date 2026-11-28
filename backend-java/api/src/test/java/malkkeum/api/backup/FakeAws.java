package malkkeum.api.backup;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * A fake EC2 metadata service and S3 bucket on one local port, like the fake in backup.rs tests. Keeps every request
 * head (lowercase "method path?query" then "name: value" lines). Role mode answers as the Rust fake does; the {@code bkt}
 * bucket is a small in-memory S3 for the static-key tests.
 */
final class FakeAws implements AutoCloseable {
    record Obj(byte[] body, Instant modified) {}

    final HttpServer server;
    final String base;
    final List<String> heads = new CopyOnWriteArrayList<>();
    final Map<String, Obj> objects = new ConcurrentHashMap<>();
    /** Upload id handed out for multipart uploads; the '/' and '+' must be escaped in the later queries. */
    static final String UPLOAD_ID = "up/1+x";
    record Part(int number, long size, String sha256) {}
    final List<Part> parts = new CopyOnWriteArrayList<>();
    final List<String> completed = new CopyOnWriteArrayList<>();
    /** A part number answered with 500, or 0 for none. */
    volatile int failPart;
    private final Instant roleExpires;

    FakeAws(Instant roleExpires) throws IOException {
        this.roleExpires = roleExpires;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::answer);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() { server.stop(0); }

    long count(String start) { return heads.stream().filter(h -> h.startsWith(start)).count(); }

    String first(String start) { return heads.stream().filter(h -> h.startsWith(start)).findFirst().orElseThrow(); }

    String roleDoc() {
        return "{\"Code\":\"Success\",\"AccessKeyId\":\"ASIAFAKE\",\"SecretAccessKey\":\"fake-secret\",\"Token\":\"fake-session\",\"Expiration\":\""
                + roleExpires + "\"}";
    }

    private void answer(HttpExchange x) throws IOException {
        byte[] body = x.getRequestBody().readAllBytes();
        String method = x.getRequestMethod().toLowerCase();
        String raw = x.getRequestURI().getRawPath() + (x.getRequestURI().getRawQuery() == null ? "" : "?" + x.getRequestURI().getRawQuery());
        StringBuilder head = new StringBuilder(method + " " + raw + "\n");
        new TreeMap<>(x.getRequestHeaders()).forEach((k, v) -> head.append(k.toLowerCase()).append(": ").append(String.join(",", v)).append('\n'));
        String h = head.toString().toLowerCase();
        heads.add(h);
        boolean tokenOk = h.contains("x-aws-ec2-metadata-token: tok-1");
        String path = x.getRequestURI().getRawPath();
        String query = x.getRequestURI().getRawQuery();
        int status = 404;
        byte[] out = new byte[0];
        Map<String, String> extra = new TreeMap<>();
        if (method.equals("put") && path.equals("/latest/api/token") && h.contains("x-aws-ec2-metadata-token-ttl-seconds:")) {
            status = 200;
            out = bytes("tok-1");
        } else if (method.equals("get") && path.equals("/latest/meta-data/iam/security-credentials/") && tokenOk) {
            status = 200;
            out = bytes("dahae-main-instancerole\n");
        } else if (method.equals("get") && path.equals("/latest/meta-data/iam/security-credentials/dahae-main-instancerole") && tokenOk) {
            status = 200;
            out = bytes(roleDoc());
        } else if (path.startsWith("/latest/")) {
            status = 401;
        } else if (method.equals("get") && path.equals("/dahae-bkt") && query != null) {
            status = 200;
            out = bytes("<ListBucketResult></ListBucketResult>");
        } else if (method.equals("put") && path.startsWith("/dahae-bkt/")) {
            status = 200;
        } else if (method.equals("get") && path.equals("/dahae-denied")) {
            status = 403;
        } else if (path.equals("/bkt") && method.equals("get")) {
            status = 200;
            out = bytes(listing());
        } else if (path.startsWith("/bkt/") && query != null) {
            // Multipart: parts are kept as size and hash only, so a test can send hundreds of MiB.
            java.util.regex.Matcher part = java.util.regex.Pattern.compile("partNumber=(\\d+)").matcher(query);
            if (method.equals("post") && query.equals("uploads=")) {
                status = 200;
                out = bytes("<InitiateMultipartUploadResult><UploadId>" + UPLOAD_ID + "</UploadId></InitiateMultipartUploadResult>");
            } else if (method.equals("put") && part.find()) {
                int n = Integer.parseInt(part.group(1));
                if (n == failPart) {
                    status = 500;
                } else {
                    parts.add(new Part(n, body.length, malkkeum.api.security.Codec.sha256Hex(body)));
                    extra.put("etag", "\"p" + n + "\"");
                    status = 200;
                }
            } else if (method.equals("post") && query.startsWith("uploadId=")) {
                completed.add(new String(body, StandardCharsets.UTF_8));
                status = 200;
                out = bytes("<CompleteMultipartUploadResult></CompleteMultipartUploadResult>");
            } else if (method.equals("delete") && query.startsWith("uploadId=")) {
                status = 204;
            }
        } else if (path.startsWith("/bkt/")) {
            String key = java.net.URLDecoder.decode(path.substring("/bkt/".length()), StandardCharsets.UTF_8);
            switch (method) {
                case "put" -> {
                    objects.put(key, new Obj(body, Instant.now()));
                    extra.put("etag", "\"e\"");
                    status = 200;
                }
                case "get" -> {
                    Obj o = objects.get(key);
                    if (o != null) {
                        status = 200;
                        out = o.body();
                    }
                }
                case "delete" -> {
                    objects.remove(key);
                    status = 204;
                }
                default -> status = 405;
            }
        }
        extra.forEach((k, v) -> x.getResponseHeaders().add(k, v));
        x.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
        if (out.length > 0) x.getResponseBody().write(out);
        x.close();
    }

    private String listing() {
        StringBuilder sb = new StringBuilder("<ListBucketResult>");
        List<String> keys = new ArrayList<>(objects.keySet());
        keys.sort(null);
        for (String k : keys) {
            if (!k.startsWith("malkkeum/")) continue;
            sb.append("<Contents><Key>").append(k).append("</Key><LastModified>").append(objects.get(k).modified()).append("</LastModified></Contents>");
        }
        return sb.append("</ListBucketResult>").toString();
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
