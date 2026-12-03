package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Guard;
import malkkeum.api.security.RateLimit;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.api.uploads.ImageMeta;
import malkkeum.api.uploads.Uploads;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Photo uploads (chat photos, completion photos): validated by magic bytes, stripped of EXIF/GPS, stored under random
 * names. Files are never mounted publicly: {@code /v1/files/<name>?exp=&sig=} serves them when the HMAC over name and
 * expiry checks out. The current brand files and service icons are served unsigned. rust: routes/uploads.rs (upload, discard_upload, serve).
 */
@RestController
public class UploadRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(UploadRoutes.class);
    static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
    private static final int SERVE_CHUNK_BYTES = 64 * 1024;
    private static final String PRIVATE_CACHE = "private, max-age=3600";
    /** A changed brand image or service icon gets a new random name, so its URL never needs revalidating. */
    private static final String BRAND_CACHE = "public, max-age=31536000, immutable";
    private static final String SHOWCASE_CACHE = "public, max-age=86400";
    private static final int NAME_BYTES = 16;
    /**
     * Uploads that hold an image in memory at once (read back, sniffed, stripped, stored: two copies of up to 10 MiB),
     * so a burst of large photos stays clear of an out-of-memory error in the 208 MiB image heap. The network read is
     * outside it: the body streams to a part file first, so a slow client holds no slot and no heap. Rust has no cap.
     */
    static final int MAX_IMAGES_IN_MEMORY = 3;
    /** How long an upload waits for a slot before 429 rate_limited (the slot work is disk and CPU only). */
    static final long SLOT_WAIT_SECS = 15;
    private static final Semaphore SLOTS = new Semaphore(MAX_IMAGES_IN_MEMORY, true);
    /**
     * Uploads whose body is being spooled or processed at once: each part file holds up to MAX_IMAGE_BYTES, so the disk
     * they take is capped before a byte of the body is read. Waits SLOT_WAIT_SECS, then 429 rate_limited.
     */
    static final int MAX_UPLOADS_IN_FLIGHT = 8;
    private static final Semaphore SPOOLS = new Semaphore(MAX_UPLOADS_IN_FLIGHT, true);
    private static final String PART_PREFIX = ".upload-";
    private static final String PART_SUFFIX = ".part";

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;

    public UploadRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
    }

    static String sniff(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "jpg";
        if (b.length >= 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
        if (b.length >= 12 && ascii(b, 0, "RIFF") && ascii(b, 8, "WEBP")) return "webp";
        if (b.length >= 12 && ascii(b, 4, "ftypheic")) return "heic";
        return null;
    }

    private static boolean ascii(byte[] b, int at, String s) { return Arrays.equals(b, at, at + s.length(), s.getBytes(StandardCharsets.ISO_8859_1), 0, s.length()); }

    static String mime(String name) {
        int dot = name.lastIndexOf('.');
        return switch (dot < 0 ? "" : name.substring(dot + 1)) {
            case "jpg" -> "image/jpeg";
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            case "heic" -> "image/heic";
            default -> "application/octet-stream";
        };
    }

    @PostMapping("/v1/uploads")
    public ResponseEntity<byte[]> upload(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        String boundary = Multipart.boundary(req.getContentType());
        // Checked before the body is read: a caller over quota spools nothing, and spooling is capped (see SPOOLS).
        if (!withinQuota(a)) throw ApiError.quota("upload_quota");
        acquire(SPOOLS);
        try {
            return spool(a, req, boundary);
        } finally {
            SPOOLS.release();
        }
    }

    private ResponseEntity<byte[]> spool(Auth.Caller a, HttpServletRequest req, String boundary) {
        // shortcut: a part file left by a JVM crash mid-upload stays in UPLOAD_DIR (never served: safeName refuses it);
        // add a sweep of old .upload-*.part files if crashes ever leave many.
        Path part = cfg.uploadDir().resolve(PART_PREFIX + Codec.hex(Codec.random(NAME_BYTES)) + PART_SUFFIX);
        try {
            return store(a, req, boundary, part);
        } finally {
            try {
                Files.deleteIfExists(part);
            } catch (IOException e) {
                LOG.warn("upload part file not removed: {}", e.toString());
            }
        }
    }

    private ResponseEntity<byte[]> store(Auth.Caller a, HttpServletRequest req, String boundary, Path part) {
        Multipart.Field f;
        try (InputStream in = req.getInputStream(); OutputStream out = Files.newOutputStream(part)) {
            // Streamed to the part file: at most MAX_IMAGE_BYTES of the first field, nothing after it is read (multer).
            f = Multipart.firstField(in, boundary, MAX_IMAGE_BYTES, out).orElseThrow(() -> ApiError.badRequest("invalid_upload"));
        } catch (Multipart.SinkFailed e) {
            throw ApiError.internal(e.getCause().toString(), e.getCause());
        } catch (IOException e) {
            throw ApiError.badRequest("invalid_upload");
        }
        if (f.tooLarge()) throw ApiError.badRequest("file_too_large");
        acquire(SLOTS);
        try {
            return keep(a, readPart(part, (int) f.length()));
        } finally {
            SLOTS.release();
        }
    }

    private static void acquire(Semaphore slots) {
        try {
            if (!slots.tryAcquire(SLOT_WAIT_SECS, TimeUnit.SECONDS)) throw ApiError.rateLimited();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiError.rateLimited();
        }
    }

    /**
     * The part file back in memory, read in CHUNK pieces: one large NIO read would take a direct buffer of the whole
     * image and keep it cached on the thread, and a few of those pass the image's 32 MiB direct-memory cap.
     */
    static byte[] readPart(Path part, int length) {
        byte[] out = new byte[length];
        try (InputStream in = Files.newInputStream(part)) {
            for (int at = 0, n; at < length; at += n) {
                n = in.read(out, at, Math.min(Multipart.CHUNK, length - at));
                if (n < 0) throw new IOException("part file ended at " + at + " of " + length + " bytes");
            }
        } catch (IOException e) {
            throw ApiError.internal(e.toString(), e);
        }
        return out;
    }

    /** Writes in CHUNK pieces, for the same direct-buffer reason as {@link #readPart}. */
    static void writeChunked(Path path, byte[] data) throws IOException {
        try (OutputStream out = Files.newOutputStream(path)) {
            for (int at = 0; at < data.length; at += Multipart.CHUNK) out.write(data, at, Math.min(Multipart.CHUNK, data.length - at));
        }
    }

    private ResponseEntity<byte[]> keep(Auth.Caller a, byte[] bytes) {
        String ext = sniff(bytes);
        if (ext == null) throw ApiError.badRequest("unsupported_image");
        // EXIF/GPS of a customer's home must not reach anyone holding a signed URL. HEIC cannot be rewritten, so it is refused.
        byte[] clean = ImageMeta.strip(ext, bytes).orElseThrow(() -> ApiError.badRequest("unsupported_image"));
        String file = Codec.hex(Codec.random(NAME_BYTES)) + "." + ext;
        // Quota check and row insert commit before the file exists: a failed commit leaves no file, and a failed write
        // removes its row. The purge only looks at rows, so a file without a committed row would never be removed.
        tx.executeWithoutResult(s -> {
            Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext($1))", "upload:" + a.id()).query((rs, n) -> 0).list();
            if (!withinQuota(a)) throw ApiError.quota("upload_quota");
            Sql.on(db, "INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ($1, $2, $3, $4)", a.role().asStr(), a.id(), file, (long) clean.length).update();
        });
        try {
            writeChunked(cfg.uploadDir().resolve(file), clean);
        } catch (IOException e) {
            discardUpload(file);
            throw ApiError.internal(e.toString(), e);
        }
        // Relative path; the sign_json filter makes it a signed absolute URL on the way out.
        return Http.json(200, Json.obj("url", "/files/" + file));
    }

    /** Uploads of the last 24 hours against the daily quota (inside keep's transaction, under its lock). */
    private boolean withinQuota(Auth.Caller a) {
        long used = Sql.on(db, "SELECT count(*) FROM uploads WHERE owner_role = $1 AND owner_id = $2 AND created_at > now() - interval '24 hours'",
                a.role().asStr(), a.id()).query(Long.class).single();
        return RateLimit.withinQuota(used, SettingsRegistry.getInt(db, cfg, "upload_daily_quota"));
    }

    /** Removes a failed upload's file (a partial write included) and then its row, so neither outlives it. */
    private void discardUpload(String file) {
        try {
            Files.deleteIfExists(cfg.uploadDir().resolve(file));
        } catch (IOException e) {
            throw ApiError.internal(e.toString(), e);
        }
        Sql.on(db, "DELETE FROM uploads WHERE file = $1", file).update();
    }

    @GetMapping("/v1/files/{name}")
    public void serve(HttpServletRequest req, HttpServletResponse res, @PathVariable("name") String name) throws IOException {
        Query q = Query.parse(req.getQueryString());
        Optional<Long> exp = q.optI64("exp");
        Optional<String> sig = q.opt("sig");
        if (!Uploads.safeName(name)) throw ApiError.notFound();
        String cache;
        if (exp.isPresent() && sig.isPresent() && Uploads.verify(Uploads.urlKey(cfg.dataKey()), name, exp.get(), sig.get(), Instant.now().getEpochSecond())) {
            cache = PRIVATE_CACHE;
        } else if (exp.isEmpty() && sig.isEmpty() && (Brand.isBrandFile(Business.cached(db, cfg.databaseUrl()), name) || ServiceIcons.inUse(db, name))) {
            cache = BRAND_CACHE;
        } else if (exp.isEmpty() && sig.isEmpty() && ShowcaseRoutes.isPublicFile(db, name)) {
            // Website before/after photos: a pair the owner hides (a customer withdrew consent) leaves caches within a day.
            cache = SHOWCASE_CACHE;
        } else {
            throw ApiError.forbidden();
        }
        Path path = cfg.uploadDir().resolve(name);
        InputStream in;
        try {
            in = Files.newInputStream(path);
        } catch (NoSuchFileException e) {
            throw ApiError.notFound();
        } catch (IOException e) {
            throw ApiError.notFound();
        }
        res.setStatus(HttpStatus.OK.value());
        res.setContentType(mime(name));
        res.setHeader("x-content-type-options", "nosniff");
        res.setHeader("cache-control", cache);
        // Streamed in chunks so a large photo is never held whole in memory.
        try (in; OutputStream out = res.getOutputStream()) {
            byte[] buf = new byte[SERVE_CHUNK_BYTES];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
    }

    /** The first part of a multipart/form-data body, as axum's Multipart (multer) reads it. */
    static final class Multipart {
        private Multipart() {}

        /** The boundary of a `multipart/form-data` content type; anything else is the extractor's 400. */
        static String boundary(String contentType) {
            if (contentType == null) throw bad();
            String[] parts = contentType.split(";");
            if (!parts[0].strip().toLowerCase(Locale.ROOT).equals("multipart/form-data")) throw bad();
            for (int i = 1; i < parts.length; i++) {
                String p = parts[i].strip();
                int eq = p.indexOf('=');
                if (eq < 0 || !p.substring(0, eq).strip().equalsIgnoreCase("boundary")) continue;
                String v = p.substring(eq + 1).strip();
                if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length() - 1);
                if (!v.isEmpty()) return v;
            }
            throw bad();
        }

        private static ResponseStatusException bad() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }

        /** The first field's length, or {@code tooLarge} when it ran past the kept maximum (the rest was not written). */
        record Field(long length, boolean tooLarge) {}

        /** Writing the field failed (our disk, not the client's body). */
        static final class SinkFailed extends IOException {
            private static final long serialVersionUID = 1L;

            SinkFailed(IOException cause) { super(cause); }
        }

        private static final byte[] HEADERS_END = "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
        static final int CHUNK = 64 * 1024;

        /** The data of the first field, or empty when there is none or the body is malformed. */
        static Optional<byte[]> firstField(byte[] body, String boundary) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try {
                return firstField(new java.io.ByteArrayInputStream(body), boundary, body.length, out).map(f -> out.toByteArray());
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        /**
         * The first field read from {@code in}, its first {@code max} bytes written to {@code out}: a longer field is
         * read to its end (so a cut-off body is still empty, as multer has it) and comes back {@code tooLarge}. Reading
         * stops at the delimiter after the field. A failed write to {@code out} is {@link SinkFailed}.
         */
        static Optional<Field> firstField(InputStream in, String boundary, int max, OutputStream out) throws IOException {
            Reader r = new Reader(in);
            byte[] dash = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
            if (!r.scan(dash, 0, null)) return Optional.empty();
            int c1 = r.read();
            int c2 = r.read();
            if (c1 < 0 || c2 < 0 || (c1 == '-' && c2 == '-')) return Optional.empty();
            if (c1 != '\r' || c2 != '\n') return Optional.empty();
            // The CRLF just read starts the search for the blank line, as the byte search from that offset did.
            if (!r.scan(HEADERS_END, 2, null)) return Optional.empty();
            byte[] delim = ("\r\n--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
            Sink data = new Sink(max, out);
            if (!r.scan(delim, 0, data)) return Optional.empty();
            return Optional.of(data.field());
        }

        /** Buffered byte reader over the request stream (no locking, unlike BufferedInputStream). */
        private static final class Reader {
            private final InputStream in;
            private final byte[] buf = new byte[CHUNK];
            private int pos;
            private int lim;

            Reader(InputStream in) { this.in = in; }

            int read() throws IOException {
                if (pos == lim) {
                    lim = in.read(buf, 0, buf.length);
                    pos = 0;
                    if (lim <= 0) {
                        lim = 0;
                        return -1;
                    }
                }
                return buf[pos++] & 0xFF;
            }

            /**
             * Reads up to and including the first {@code needle} (KMP, starting {@code k} bytes into a match) and hands
             * every byte before it to {@code out} (null: dropped). False at the end of the stream.
             */
            boolean scan(byte[] needle, int k, Sink out) throws IOException {
                int[] fail = failure(needle);
                for (int b; (b = read()) >= 0; ) {
                    while (k > 0 && (needle[k] & 0xFF) != b) {
                        int next = fail[k - 1];
                        if (out != null) out.write(needle, k - next);
                        k = next;
                    }
                    if ((needle[k] & 0xFF) == b) k++;
                    else if (out != null) out.write(b);
                    if (k == needle.length) return true;
                }
                return false;
            }

            private static int[] failure(byte[] p) {
                int[] f = new int[p.length];
                for (int i = 1, k = 0; i < p.length; i++) {
                    while (k > 0 && p[i] != p[k]) k = f[k - 1];
                    if (p[i] == p[k]) k++;
                    f[i] = k;
                }
                return f;
            }
        }

        /** Writes the first {@code max} bytes through a CHUNK buffer; past that it only notes the overflow. */
        private static final class Sink {
            private final int max;
            private final OutputStream out;
            private final byte[] buf = new byte[CHUNK];
            private int fill;
            private long len;
            private boolean over;

            Sink(int max, OutputStream out) {
                this.max = max;
                this.out = out;
            }

            void write(int b) throws SinkFailed {
                if (over) return;
                if (len == max) {
                    over = true;
                    return;
                }
                if (fill == CHUNK) flush();
                buf[fill++] = (byte) b;
                len++;
            }

            /** The first {@code n} bytes of a needle that turned out not to be the delimiter. */
            void write(byte[] needle, int n) throws SinkFailed {
                for (int i = 0; i < n; i++) write(needle[i] & 0xFF);
            }

            private void flush() throws SinkFailed {
                try {
                    out.write(buf, 0, fill);
                } catch (IOException e) {
                    throw new SinkFailed(e);
                }
                fill = 0;
            }

            Field field() throws SinkFailed {
                if (over) return new Field(len, true);
                flush();
                return new Field(len, false);
            }
        }
    }
}
