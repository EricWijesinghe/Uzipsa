package malkkeum.api.backup;

import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.S3Config;
import malkkeum.api.security.Codec;

/**
 * S3 transport for the offsite backups: hand-written SigV4 over path-style URLs, IMDSv2 role credentials for the AWS
 * template's bucket, single PUT up to 5 GiB and multipart above, ListObjectsV2 by string scan, retention by age.
 * rust: backup.rs (role_creds .. check).
 */
public final class S3 {
    static final String PREFIX_OBJECT = "malkkeum/";
    static final String SUFFIX = ".enc";
    static final String CONNECTION_TEST_OBJECT = "malkkeum/connection-test.txt";
    public static final String EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    /** A single S3 PUT stops at 5 GiB; bigger archives (the photo tar) go up as multipart parts. */
    static final long SINGLE_PUT_MAX = 5L * 1024 * 1024 * 1024;
    static final long MIN_PART = 64L * 1024 * 1024;
    static final long MAX_PARTS = 10_000;
    private static final String IMDS_TOKEN_TTL_SECS = "21600";
    private static final Duration IMDS_TIMEOUT = Duration.ofSeconds(5);
    /** Role credentials are fetched again this long before they expire: a photo upload in parts can outlast them. */
    private static final long ROLE_REFRESH_MARGIN_SECS = 300;
    private static final String ROLE_CHARS = "+=,.@_-";
    private static final DateTimeFormatter AMZ_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final int HASH_BUF = 64 * 1024;
    /** A target that accepts the connection and then stalls must not hold the backup lock forever (Rust sets no timeout). */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration REQUEST_TIMEOUT_BASE = Duration.ofMinutes(2);
    /** Slowest upload rate a request body is given time for: a 64 MiB part gets about 10 min, a 5 GiB PUT about 11 h. */
    private static final long MIN_BYTES_PER_SEC = 128L * 1024;

    private S3() {}

    /** Why a remote call failed. {@link #code()} is what the status page and the wizard show. */
    public static final class Fail extends Exception {
        private static final long serialVersionUID = 1L;

        public enum Kind { UNREACHABLE, REJECTED, IO, CORRUPT, BAD_LISTING, INCOMPLETE, NO_ROLE }

        private final Kind kind;
        private final int status;

        Fail(Kind kind, int status, String message, Throwable cause) {
            super(message, cause, false, false);
            this.kind = kind;
            this.status = status;
        }

        static Fail of(Kind kind) {
            return switch (kind) {
                case UNREACHABLE -> new Fail(kind, 0, "backup target unreachable", null);
                case CORRUPT -> new Fail(kind, 0, "backup file damaged or wrong key", null);
                case BAD_LISTING -> new Fail(kind, 0, "invalid listing from backup target", null);
                case INCOMPLETE -> new Fail(kind, 0, "backup target did not finish the multipart upload", null);
                case NO_ROLE -> new Fail(kind, 0, "no instance role credentials from the metadata service", null);
                case REJECTED, IO -> throw new IllegalArgumentException(kind.name());
            };
        }

        static Fail rejected(int status) { return new Fail(Kind.REJECTED, status, "backup target answered " + status, null); }

        static Fail io(IOException e) { return new Fail(Kind.IO, 0, "local i/o: " + e.getMessage(), e); }

        public Kind kind() { return kind; }

        public String code() {
            return switch (kind) {
                case NO_ROLE -> "no_instance_role";
                case UNREACHABLE -> "unreachable";
                case REJECTED -> status == 401 || status == 403 ? "invalid_key" : "provider_error";
                case INCOMPLETE -> "provider_error";
                case IO, CORRUPT, BAD_LISTING -> "backup_failed";
            };
        }
    }

    /** Temporary credentials of the server's instance role. */
    record RoleCreds(String access, String secret, String token, Instant expires) {
        @Override public String toString() { return "RoleCreds[expires=" + expires + "]"; }
    }

    /** Role credentials by the metadata service they came from (one entry on a server; tests run fakes side by side). */
    private static final Map<String, RoleCreds> ROLE_CACHE = new TreeMap<>();

    static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT_TIMEOUT).build();

    /** Cached role credentials, fetched again from {@code base} when none are cached or they expire within the margin. */
    static RoleCreds roleCreds(String base) throws Fail {
        Instant freshUntil = Instant.now().plusSeconds(ROLE_REFRESH_MARGIN_SECS);
        synchronized (ROLE_CACHE) {
            RoleCreds c = ROLE_CACHE.get(base);
            if (c != null && c.expires().isAfter(freshUntil)) return c;
        }
        RoleCreds creds = fetchRoleCreds(base);
        synchronized (ROLE_CACHE) {
            ROLE_CACHE.put(base, creds);
        }
        return creds;
    }

    /** IMDSv2: a session token first (PUT), then the role name and its credentials with that token. */
    private static RoleCreds fetchRoleCreds(String base) throws Fail {
        String token = imdsText(HttpRequest.newBuilder(uri(base + "/latest/api/token"))
                .header("x-aws-ec2-metadata-token-ttl-seconds", IMDS_TOKEN_TTL_SECS).PUT(HttpRequest.BodyPublishers.noBody()));
        String path = base + "/latest/meta-data/iam/security-credentials/";
        String roles = imdsText(HttpRequest.newBuilder(uri(path)).header("x-aws-ec2-metadata-token", token).GET());
        String role = firstLine(roles);
        if (role == null) throw Fail.of(Fail.Kind.NO_ROLE);
        role = RustStr.trim(role);
        if (role.isEmpty() || !role.chars().allMatch(c -> (c < 128 && Character.isLetterOrDigit(c)) || ROLE_CHARS.indexOf(c) >= 0)) {
            throw Fail.of(Fail.Kind.NO_ROLE);
        }
        String body = imdsText(HttpRequest.newBuilder(uri(path + role)).header("x-aws-ec2-metadata-token", token).GET());
        RoleCreds c = parseRoleCreds(body);
        if (c == null) throw Fail.of(Fail.Kind.NO_ROLE);
        return c;
    }

    /** str::lines().next(): text up to the first LF, one trailing CR dropped; null for empty input. */
    static String firstLine(String s) {
        if (s.isEmpty()) return null;
        int nl = s.indexOf('\n');
        String line = nl < 0 ? s : s.substring(0, nl);
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    private static URI uri(String s) throws Fail {
        try {
            return URI.create(s);
        } catch (IllegalArgumentException e) {
            throw Fail.of(Fail.Kind.NO_ROLE);
        }
    }

    private static String imdsText(HttpRequest.Builder req) throws Fail {
        try {
            HttpResponse<byte[]> r = HTTP.send(req.timeout(IMDS_TIMEOUT).build(), HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() / 100 != 2) throw Fail.of(Fail.Kind.NO_ROLE);
            return new String(r.body(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw Fail.of(Fail.Kind.NO_ROLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw Fail.of(Fail.Kind.NO_ROLE);
        }
    }

    /** The metadata service's credentials document; anything but {@code "Code": "Success"} with all four fields is refused. */
    static RoleCreds parseRoleCreds(String body) {
        Object v;
        try {
            v = SerdeJson.parse(body);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!"Success".equals(Json.str(v, "Code"))) return null;
        String access = nonEmpty(Json.str(v, "AccessKeyId"));
        String secret = nonEmpty(Json.str(v, "SecretAccessKey"));
        String token = nonEmpty(Json.str(v, "Token"));
        String exp = nonEmpty(Json.str(v, "Expiration"));
        if (access == null || secret == null || token == null || exp == null) return null;
        Optional<Instant> expires = RustTime.parseRfc3339(exp);
        return expires.map(e -> new RoleCreds(access, secret, token, e)).orElse(null);
    }

    private static String nonEmpty(String s) { return s == null || s.isEmpty() ? null : s; }

    static String hex(byte[] b) { return Codec.hex(b); }

    /** AWS Signature V4 signing key for one date, region and service. */
    public static byte[] signingKey(String secret, String date, String region, String service) {
        byte[] k = Codec.hmacSha256(Codec.utf8("AWS4" + secret), Codec.utf8(date));
        k = Codec.hmacSha256(k, Codec.utf8(region));
        k = Codec.hmacSha256(k, Codec.utf8(service));
        return Codec.hmacSha256(k, Codec.utf8("aws4_request"));
    }

    /** Credentials and scope for one signed request. */
    public record Sigv4(String access, String secret, String region, String service) {
        @Override public String toString() { return "Sigv4[access=" + access + ", region=" + region + "]"; }
    }

    /** The {@code Authorization} header value. {@code headers} are (lowercase name, value) pairs sorted by name. */
    public static String authorization(Sigv4 c, String method, String canonicalUri, String query, List<String[]> headers, String payloadHash, String amzDate) {
        String date = amzDate.substring(0, 8);
        StringBuilder names = new StringBuilder();
        StringBuilder canon = new StringBuilder();
        for (String[] h : headers) {
            if (!names.isEmpty()) names.append(';');
            names.append(h[0]);
            canon.append(h[0]).append(':').append(RustStr.trim(h[1])).append('\n');
        }
        String canonical = method + "\n" + canonicalUri + "\n" + query + "\n" + canon + "\n" + names + "\n" + payloadHash;
        String scope = date + "/" + c.region() + "/" + c.service() + "/aws4_request";
        String toSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n" + Codec.sha256Hex(Codec.utf8(canonical));
        String sig = hex(Codec.hmacSha256(signingKey(c.secret(), date, c.region(), c.service()), Codec.utf8(toSign)));
        return "AWS4-HMAC-SHA256 Credential=" + c.access() + "/" + scope + ", SignedHeaders=" + names + ", Signature=" + sig;
    }

    /** RFC 3986 encoding of a path, keeping '/'. */
    static String encodePath(String s) {
        StringBuilder out = new StringBuilder();
        for (byte b : Codec.utf8(s)) {
            int c = b & 0xFF;
            boolean keep = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~' || c == '/';
            if (keep) out.append((char) c);
            else out.append('%').append(String.format("%02X", c));
        }
        return out.toString();
    }

    /** Percent-encodes a query value (upload ids can hold characters that need escaping). */
    static String encodeQuery(String s) { return encodePath(s).replace("/", "%2F"); }

    /** Host part of the endpoint, for the Host header and the signature. */
    static String hostOf(String endpoint) {
        String rest = endpoint.startsWith("https://") ? trimHttps(endpoint) : endpoint;
        int slash = rest.indexOf('/');
        return slash < 0 ? rest : rest.substring(0, slash);
    }

    /** str::trim_start_matches("https://"): every leading repeat. */
    private static String trimHttps(String s) {
        String out = s;
        while (out.startsWith("https://")) out = out.substring("https://".length());
        return out;
    }

    /** Path-style request to the bucket. {@code name} is an object key, or empty for the bucket itself. */
    record Req(S3Config cfg, String method, String name, String query, String payloadHash, HttpRequest.BodyPublisher body, long length) {
        static Req bodyless(S3Config cfg, String method, String name, String query) {
            return new Req(cfg, method, name, query, EMPTY_SHA256, null, -1);
        }
    }

    /** One signed request; the response body stream is the caller's to close. */
    static HttpResponse<InputStream> send(Req r) throws Fail {
        S3Config cfg = r.cfg();
        String path = r.name().isEmpty() ? "/" + cfg.bucket() : "/" + cfg.bucket() + "/" + r.name();
        String canonicalUri = encodePath(path);
        String amzDate = AMZ_DATE.format(Instant.now());
        String host = hostOf(cfg.endpoint());
        RoleCreds role = cfg.instanceRole().isPresent() ? roleCreds(cfg.instanceRole().get()) : null;
        String access = role == null ? cfg.accessKey() : role.access();
        String secret = role == null ? cfg.secretKey() : role.secret();
        List<String[]> headers = new ArrayList<>();
        headers.add(new String[] {"host", host});
        headers.add(new String[] {"x-amz-content-sha256", r.payloadHash()});
        headers.add(new String[] {"x-amz-date", amzDate});
        if (r.body() != null) headers.add(new String[] {"content-length", Long.toString(r.length())});
        // Temporary role credentials only work with their session token, signed like the other headers.
        if (role != null) headers.add(new String[] {"x-amz-security-token", role.token()});
        // The role may only create: the PUT of a whole file and the multipart completion say the object must not exist
        // yet, so nothing can be overwritten. Backup names carry their time.
        boolean createOnly = role != null && ((r.method().equals("PUT") && r.query().isEmpty())
                || (r.method().equals("POST") && r.query().startsWith("uploadId=")));
        if (createOnly) headers.add(new String[] {"if-none-match", "*"});
        headers.sort((a, b) -> a[0].compareTo(b[0]));
        String auth = authorization(new Sigv4(access, secret, cfg.region(), "s3"), r.method(), canonicalUri, r.query(), headers, r.payloadHash(), amzDate);
        String url = cfg.endpoint() + canonicalUri + (r.query().isEmpty() ? "" : "?" + r.query());
        HttpResponse<InputStream> resp;
        try {
            // A header value the client refuses (a pasted key with a non-Latin-1 or control character) is a request that
            // cannot be sent, which reqwest reports at send() as well.
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).timeout(requestTimeout(r.length()));
            req.header("x-amz-date", amzDate).header("x-amz-content-sha256", r.payloadHash()).header("authorization", auth);
            if (role != null) req.header("x-amz-security-token", role.token());
            if (createOnly) req.header("if-none-match", "*");
            req.method(r.method(), r.body() == null ? HttpRequest.BodyPublishers.noBody() : r.body());
            resp = HTTP.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (IllegalArgumentException e) {
            throw Fail.of(Fail.Kind.UNREACHABLE);
        } catch (IOException e) {
            throw Fail.of(Fail.Kind.UNREACHABLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw Fail.of(Fail.Kind.UNREACHABLE);
        }
        int status = resp.statusCode();
        if (status / 100 == 2) return resp;
        closeQuietly(resp.body());
        // No keys to get wrong in role mode: a refusal means the role lacks the bucket (old template or boundary).
        if (role != null && (status == 401 || status == 403)) throw Fail.of(Fail.Kind.NO_ROLE);
        throw Fail.rejected(status);
    }

    /** Time allowed until the response head: a fixed allowance plus the body at the slowest accepted rate (a timeout is unreachable). */
    static Duration requestTimeout(long bodyLength) {
        return REQUEST_TIMEOUT_BASE.plusSeconds(Math.max(0, bodyLength) / MIN_BYTES_PER_SEC);
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) return;
        try {
            in.close();
        } catch (IOException ignored) {
            // the response is already decided
        }
    }

    private static String text(HttpResponse<InputStream> resp) throws Fail {
        try (InputStream in = resp.body()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw Fail.of(Fail.Kind.UNREACHABLE);
        }
    }

    private static void discard(HttpResponse<InputStream> resp) { closeQuietly(resp.body()); }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Hashes a local file (streamed): hex sha256. */
    static String hashFile(Path path) throws Fail {
        MessageDigest h = sha256();
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buf = new byte[HASH_BUF];
            int n;
            while ((n = in.read(buf)) > 0) h.update(buf, 0, n);
        } catch (IOException e) {
            throw Fail.io(e);
        }
        return hex(h.digest());
    }

    static boolean needsMultipart(long len) { return len > SINGLE_PUT_MAX; }

    /** Part size for a multipart upload: at least 64 MiB, and small enough that the part count stays under 10 000. */
    static long partSize(long len) { return Math.max(MIN_PART, Math.ceilDiv(len, MAX_PARTS)); }

    /** {@code CompleteMultipartUpload} body listing every part's number and ETag. */
    static String completeXml(List<Map.Entry<Integer, String>> parts) {
        StringBuilder sb = new StringBuilder("<CompleteMultipartUpload>");
        for (Map.Entry<Integer, String> p : parts) {
            sb.append("<Part><PartNumber>").append(p.getKey()).append("</PartNumber><ETag>").append(p.getValue()).append("</ETag></Part>");
        }
        return sb.append("</CompleteMultipartUpload>").toString();
    }

    /** Uploads a local file as object {@code name}. Archives over 5 GiB go up in parts; a failed upload is aborted. */
    public static void putFile(S3Config cfg, String name, Path path) throws Fail { putFile(cfg, name, path, SINGLE_PUT_MAX); }

    /** {@link #putFile(S3Config, String, Path)} with the single-PUT limit as a parameter, so tests reach the multipart path. */
    static void putFile(S3Config cfg, String name, Path path, long singlePutMax) throws Fail {
        String hash = hashFile(path);
        long len;
        try {
            len = Files.size(path);
        } catch (IOException e) {
            throw Fail.io(e);
        }
        if (len > singlePutMax) {
            putMultipart(cfg, name, path, len);
            return;
        }
        HttpRequest.BodyPublisher body;
        try {
            body = HttpRequest.BodyPublishers.ofFile(path);
        } catch (java.io.FileNotFoundException e) {
            throw Fail.io(e);
        }
        discard(send(new Req(cfg, "PUT", name, "", hash, body, len)));
    }

    /** Multipart upload: start, one PUT per part (hashed, then streamed from the file), then complete. Any failure aborts the upload. */
    private static void putMultipart(S3Config cfg, String name, Path path, long len) throws Fail {
        String init = text(send(Req.bodyless(cfg, "POST", name, "uploads=")));
        String id = tag(init, "UploadId");
        if (id == null) throw Fail.of(Fail.Kind.BAD_LISTING);
        List<Map.Entry<Integer, String>> parts;
        try {
            parts = uploadParts(cfg, name, path, len, id);
        } catch (Fail | RuntimeException | Error e) {
            try {
                discard(send(Req.bodyless(cfg, "DELETE", name, "uploadId=" + encodeQuery(id))));
            } catch (Fail | RuntimeException ignored) {
                // the upload already failed; the abort is best effort
            }
            throw e;
        }
        finishMultipart(cfg, name, id, parts);
    }

    private static List<Map.Entry<Integer, String>> uploadParts(S3Config cfg, String name, Path path, long len, String id) throws Fail {
        long size = partSize(len);
        List<Map.Entry<Integer, String>> parts = new ArrayList<>();
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            int number = 1;
            for (long off = 0; off < len; off += size, number++) {
                long from = off;
                long take = Math.min(len - off, size);
                String hash = hashRange(ch, from, take);
                // Streamed in small reads: a whole part in memory does not fit the image's heap and direct-memory caps.
                HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.fromPublisher(
                        HttpRequest.BodyPublishers.ofInputStream(() -> slice(path, from, take)), take);
                String query = "partNumber=" + number + "&uploadId=" + encodeQuery(id);
                HttpResponse<InputStream> resp = send(new Req(cfg, "PUT", name, query, hash, body, take));
                discard(resp);
                String etag = resp.headers().firstValue("etag").orElseThrow(() -> Fail.of(Fail.Kind.INCOMPLETE));
                parts.add(Map.entry(number, etag));
            }
        } catch (IOException e) {
            throw Fail.io(e);
        }
        return parts;
    }

    /** Hex sha256 of {@code take} bytes of the file from {@code off}, read in 64 KiB slices. */
    static String hashRange(FileChannel ch, long off, long take) throws IOException {
        MessageDigest h = sha256();
        ByteBuffer buf = ByteBuffer.allocate(HASH_BUF);
        long done = 0;
        while (done < take) {
            buf.clear().limit((int) Math.min(HASH_BUF, take - done));
            int n = ch.read(buf, off + done);
            if (n < 0) throw new EOFException("early eof");
            h.update(buf.array(), 0, n);
            done += n;
        }
        return hex(h.digest());
    }

    /** The file's bytes {@code [from, from + take)} as a stream that ends there. */
    static InputStream slice(Path path, long from, long take) {
        InputStream in = null;
        try {
            in = Files.newInputStream(path);
            in.skipNBytes(from);
        } catch (IOException e) {
            closeQuietly(in);
            throw new UncheckedIOException(e);
        }
        return new FilterInputStream(in) {
            private long left = take;

            @Override public int read() throws IOException {
                if (left <= 0) return -1;
                int b = super.read();
                if (b >= 0) left--;
                return b;
            }

            @Override public int read(byte[] b, int off, int len) throws IOException {
                if (left <= 0) return -1;
                int n = super.read(b, off, (int) Math.min(len, left));
                if (n > 0) left -= n;
                return n;
            }
        };
    }

    private static void finishMultipart(S3Config cfg, String name, String id, List<Map.Entry<Integer, String>> parts) throws Fail {
        byte[] body = Codec.utf8(completeXml(parts));
        String answer = text(send(new Req(cfg, "POST", name, "uploadId=" + encodeQuery(id), Codec.sha256Hex(body),
                HttpRequest.BodyPublishers.ofByteArray(body), body.length)));
        // S3 can answer a failed completion with 200 and an <Error> body.
        if (answer.contains("<Error>")) throw Fail.of(Fail.Kind.INCOMPLETE);
    }

    /** Downloads object {@code name} into the local file {@code out}. */
    public static void getFile(S3Config cfg, String name, Path out) throws Fail {
        HttpResponse<InputStream> resp = send(Req.bodyless(cfg, "GET", name, ""));
        try (InputStream in = resp.body(); OutputStream file = Files.newOutputStream(out)) {
            byte[] buf = new byte[HASH_BUF];
            while (true) {
                int n;
                try {
                    n = in.read(buf);
                } catch (IOException e) {
                    throw Fail.of(Fail.Kind.UNREACHABLE);
                }
                if (n < 0) break;
                file.write(buf, 0, n);
            }
        } catch (IOException e) {
            throw Fail.io(e);
        }
    }

    static void deleteObject(S3Config cfg, String name) throws Fail { discard(send(Req.bodyless(cfg, "DELETE", name, ""))); }

    /** One object of a listing. */
    public record Listed(String key, Instant at) {}

    /** Object keys under our prefix (first page, up to 1000 objects). */
    public static List<Listed> listObjects(S3Config cfg) throws Fail {
        String xml = text(send(Req.bodyless(cfg, "GET", "", "list-type=2&prefix=malkkeum%2F")));
        List<Listed> out = parseListing(xml);
        if (out == null) throw Fail.of(Fail.Kind.BAD_LISTING);
        return out;
    }

    static String tag(String block, String name) {
        String open = "<" + name + ">";
        int start = block.indexOf(open);
        if (start < 0) return null;
        start += open.length();
        int end = block.indexOf("</" + name + ">", start);
        return end < 0 ? null : block.substring(start, end);
    }

    /** Reads the {@code <Contents>} blocks of a ListObjectsV2 response; null when one is malformed. */
    static List<Listed> parseListing(String xml) {
        List<Listed> out = new ArrayList<>();
        String sep = "<Contents>";
        int at = xml.indexOf(sep);
        while (at >= 0) {
            int from = at + sep.length();
            int next = xml.indexOf(sep, from);
            String block = next < 0 ? xml.substring(from) : xml.substring(from, next);
            String key = tag(block, "Key");
            String modified = tag(block, "LastModified");
            if (key == null || modified == null) return null;
            Optional<Instant> t = RustTime.parseRfc3339(modified);
            if (t.isEmpty()) return null;
            out.add(new Listed(key, t.get()));
            at = next;
        }
        return out;
    }

    /** Object keys older than the retention window. Only our own {@code .enc} backups are ever selected. */
    static List<String> expired(List<Listed> objects, Instant now, int retentionDays) {
        Instant cutoff = now.minus(Duration.ofDays(retentionDays));
        return objects.stream().filter(o -> o.key().startsWith(PREFIX_OBJECT) && o.key().endsWith(SUFFIX) && o.at().isBefore(cutoff))
                .map(Listed::key).toList();
    }

    /** Connection test: writes and removes a tiny object. The instance role cannot delete, so its bucket is proven with a listing. */
    public static void check(S3Config cfg) throws Fail {
        if (cfg.instanceRole().isPresent()) {
            listObjects(cfg);
            return;
        }
        byte[] body = Codec.utf8("malkkeum connection test");
        discard(send(new Req(cfg, "PUT", CONNECTION_TEST_OBJECT, "", Codec.sha256Hex(body), HttpRequest.BodyPublishers.ofByteArray(body), body.length)));
        deleteObject(cfg, CONNECTION_TEST_OBJECT);
    }

    /** Uploads {@code sealed} as {@code name}, then applies retention (static keys only: the role has no delete). */
    static void uploadAndPrune(S3Config cfg, String name, Path sealed) throws Fail {
        putFile(cfg, name, sealed);
        if (cfg.instanceRole().isPresent()) return;
        for (String old : expired(listObjects(cfg), Instant.now(), cfg.retentionDays())) deleteObject(cfg, old);
    }
}
