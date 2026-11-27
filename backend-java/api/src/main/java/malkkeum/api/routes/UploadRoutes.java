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
 * expiry checks out. The current brand files are served unsigned. rust: routes/uploads.rs (upload, discard_upload, serve).
 */
@RestController
public class UploadRoutes {
    static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
    private static final int SERVE_CHUNK_BYTES = 64 * 1024;
    private static final String PRIVATE_CACHE = "private, max-age=3600";
    /** A changed brand image gets a new random name, so its URL never needs revalidating. */
    private static final String BRAND_CACHE = "public, max-age=31536000, immutable";
    private static final int NAME_BYTES = 16;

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
        byte[] bytes;
        try (InputStream in = req.getInputStream()) {
            bytes = Multipart.firstField(in.readAllBytes(), boundary).orElseThrow(() -> ApiError.badRequest("invalid_upload"));
        } catch (IOException e) {
            throw ApiError.badRequest("invalid_upload");
        }
        if (bytes.length > MAX_IMAGE_BYTES) throw ApiError.badRequest("file_too_large");
        String ext = sniff(bytes);
        if (ext == null) throw ApiError.badRequest("unsupported_image");
        // EXIF/GPS of a customer's home must not reach anyone holding a signed URL. HEIC cannot be rewritten, so it is refused.
        byte[] clean = ImageMeta.strip(ext, bytes).orElseThrow(() -> ApiError.badRequest("unsupported_image"));
        String file = Codec.hex(Codec.random(NAME_BYTES)) + "." + ext;
        // Quota check and row insert commit before the file exists: a failed commit leaves no file, and a failed write
        // removes its row. The purge only looks at rows, so a file without a committed row would never be removed.
        tx.executeWithoutResult(s -> {
            Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext($1))", "upload:" + a.id()).query((rs, n) -> 0).list();
            long used = Sql.on(db, "SELECT count(*) FROM uploads WHERE owner_role = $1 AND owner_id = $2 AND created_at > now() - interval '24 hours'",
                    a.role().asStr(), a.id()).query(Long.class).single();
            long quota = SettingsRegistry.getInt(db, cfg, "upload_daily_quota");
            if (!RateLimit.withinQuota(used, quota)) throw ApiError.quota("upload_quota");
            Sql.on(db, "INSERT INTO uploads (owner_role, owner_id, file, bytes) VALUES ($1, $2, $3, $4)", a.role().asStr(), a.id(), file, (long) clean.length).update();
        });
        try {
            Files.write(cfg.uploadDir().resolve(file), clean);
        } catch (IOException e) {
            discardUpload(file);
            throw ApiError.internal(e.toString(), e);
        }
        // Relative path; the sign_json filter makes it a signed absolute URL on the way out.
        return Http.json(200, Json.obj("url", "/files/" + file));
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
        } else if (exp.isEmpty() && sig.isEmpty() && Brand.isBrandFile(Business.cached(db, cfg.databaseUrl()), name)) {
            cache = BRAND_CACHE;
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

        /** The data of the first field, or empty when there is none or the body is malformed. */
        static Optional<byte[]> firstField(byte[] body, String boundary) {
            byte[] dash = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
            int start = indexOf(body, dash, 0);
            if (start < 0) return Optional.empty();
            int p = start + dash.length;
            if (p + 2 > body.length || (body[p] == '-' && body[p + 1] == '-')) return Optional.empty();
            if (body[p] != '\r' || body[p + 1] != '\n') return Optional.empty();
            int headersEnd = indexOf(body, "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1), p);
            if (headersEnd < 0) return Optional.empty();
            int dataStart = headersEnd + 4;
            byte[] delim = ("\r\n--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
            int dataEnd = indexOf(body, delim, dataStart);
            if (dataEnd < 0) return Optional.empty();
            return Optional.of(Arrays.copyOfRange(body, dataStart, dataEnd));
        }

        private static int indexOf(byte[] hay, byte[] needle, int from) {
            outer:
            for (int i = from; i <= hay.length - needle.length; i++) {
                for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
                return i;
            }
            return -1;
        }
    }
}
