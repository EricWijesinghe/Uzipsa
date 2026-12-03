package malkkeum.api.routes;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.uploads.ImageMeta;
import malkkeum.api.uploads.ImageSize;
import malkkeum.api.uploads.Uploads;
import malkkeum.domain.Req;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * M14.4 the website's before/after slider: the console (admin and up) pairs two uploaded photos of the same home, dusty
 * and clean, with a caption in Korean and English, and marks which pairs the website shows (several shown = the site
 * picks one per visit). Each photo is checked again here: our own upload, JPEG/PNG/WebP by its bytes, at most 3 MB,
 * readable size, and the container rewritten without EXIF, GPS or other metadata (pixels are never re-encoded). Files
 * of shown pairs are served without a signature ({@link UploadRoutes#serve}). Uzipsa only: no Rust counterpart.
 */
@RestController
public class ShowcaseRoutes {
    static final int MAX_PHOTO_BYTES = 3 * 1024 * 1024;
    static final int MIN_SIDE = 480;
    static final int MAX_SIDE = 8000;
    /** Before and after must have the same shape so the slider lines them up. */
    static final double ASPECT_TOLERANCE = 0.02;
    static final int MAX_PAIRS = 20;
    static final int MAX_CAPTION_CHARS = 120;
    private static final List<String> PHOTO_EXTS = List.of("jpg", "png", "webp");
    private static final String PUBLIC_CACHE = "public, max-age=300";
    private static final String FILES = "/files/";

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;

    public ShowcaseRoutes(JdbcClient db, Config cfg, Guard guard) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record PairInput(@Req String beforeUrl, @Req String afterUrl, String captionKo, String captionEn, @Req boolean shown) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record PairUpdate(@JsonProperty(required = true) String captionKo, @JsonProperty(required = true) String captionEn, @Req boolean shown) {}

    private static <T> T body(HttpServletRequest req, Class<T> type) {
        Body.Parsed p = Body.struct(req, type);
        T v = Body.bind(p.node(), type);
        p.end();
        return v;
    }

    /** Trimmed caption; 400 `invalid_caption` past MAX_CAPTION_CHARS. */
    static String caption(String text) {
        String c = text == null ? "" : text.strip();
        if (c.codePointCount(0, c.length()) > MAX_CAPTION_CHARS) throw ApiError.badRequest("invalid_caption");
        return c;
    }

    /** Size of a photo that passes; 400 with the reason otherwise (sizes as the photo shows). */
    static ImageSize.Size check(byte[] clean, String ext) {
        ImageSize.Size s = ImageSize.of(ext, clean);
        if (s == null) throw ApiError.badRequest("unsupported_image");
        if (Math.min(s.width(), s.height()) < MIN_SIDE || Math.max(s.width(), s.height()) > MAX_SIDE) throw ApiError.badRequest("invalid_dimensions");
        return s;
    }

    /**
     * The stored {@code /files/<name>} of a photo the caller uploaded, or 400 `invalid_showcase`. Only the caller's own:
     * a shown pair is public, so another account's file (a customer's job photo, a contract scan) can never be made so.
     */
    private String stored(UUID caller, String url) {
        String path = Util.ownUpload(cfg.publicBaseUrl(), Domains.formerBases, url);
        if (path == null || !Uploads.owned(db, caller, List.of(path))) throw ApiError.badRequest("invalid_showcase");
        return path;
    }

    /** Validates one stored photo and rewrites its file without metadata when it still has any. */
    private ImageSize.Size cleanPhoto(String path) {
        Path file = cfg.uploadDir().resolve(path.substring(FILES.length()));
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            throw ApiError.badRequest("invalid_showcase");
        }
        if (size > MAX_PHOTO_BYTES) throw ApiError.badRequest("file_too_large");
        byte[] bytes = UploadRoutes.readPart(file, (int) size);
        String ext = UploadRoutes.sniff(bytes);
        if (ext == null || !PHOTO_EXTS.contains(ext) || !path.endsWith("." + ext)) throw ApiError.badRequest("unsupported_image");
        byte[] clean = ImageMeta.strip(ext, bytes).orElseThrow(() -> ApiError.badRequest("unsupported_image"));
        ImageSize.Size s = check(clean, ext);
        // Uploads are stripped on the way in; a file stored before that (or by an import) is cleaned here.
        if (!Arrays.equals(clean, bytes)) {
            try {
                UploadRoutes.writeChunked(file, clean);
            } catch (IOException e) {
                throw ApiError.internal(e.toString(), e);
            }
        }
        return s;
    }

    @GetMapping("/v1/admin/showcase")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        // before/after are photo keys: the sign_json filter makes them signed URLs for the console's previews.
        List<Object> rows = db.sql("SELECT id, before_file, after_file, width, height, caption_ko, caption_en, shown, created_at FROM website_showcase ORDER BY created_at DESC")
                .query((rs, n) -> (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "before", rs.getString(2), "after", rs.getString(3),
                        "width", (long) rs.getInt(4), "height", (long) rs.getInt(5), "caption_ko", rs.getString(6), "caption_en", rs.getString(7),
                        "shown", rs.getBoolean(8), "created_at", rs.getObject(9, OffsetDateTime.class).toInstant().toString()))
                .list();
        return Http.json(200, rows);
    }

    @PostMapping("/v1/admin/showcase")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Auth.Caller st = guard.admin(req);
        PairInput in = body(req, PairInput.class);
        String ko = caption(in.captionKo());
        String en = caption(in.captionEn());
        String before = stored(st.id(), in.beforeUrl());
        String after = stored(st.id(), in.afterUrl());
        if (before.equals(after)) throw ApiError.badRequest("invalid_showcase");
        ImageSize.Size b = cleanPhoto(before);
        ImageSize.Size a = cleanPhoto(after);
        if (!ImageSize.sameAspect(b, a, ASPECT_TOLERANCE)) throw ApiError.badRequest("aspect_mismatch");
        List<UUID> id = Sql.on(db, """
                INSERT INTO website_showcase (before_file, after_file, width, height, caption_ko, caption_en, shown, created_by)
                SELECT $1, $2, $3, $4, $5, $6, $7, $8 WHERE (SELECT count(*) FROM website_showcase) < $9 RETURNING id""",
                before, after, b.width(), b.height(), ko, en, in.shown(), st.id(), MAX_PAIRS).query(UUID.class).list();
        if (id.isEmpty()) throw ApiError.conflict("too_many_pairs");
        Ops.audit(db, "staff", st.id(), "showcase.create", id.get(0).toString(), Json.obj("shown", in.shown()));
        return Http.json(200, Json.obj("id", id.get(0).toString()));
    }

    @PutMapping("/v1/admin/showcase/{id}")
    public ResponseEntity<byte[]> update(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        PairUpdate in = body(req, PairUpdate.class);
        int n = Sql.on(db, "UPDATE website_showcase SET caption_ko = $2, caption_en = $3, shown = $4 WHERE id = $1",
                id, caption(in.captionKo()), caption(in.captionEn()), in.shown()).update();
        if (n == 0) throw ApiError.notFound();
        Ops.audit(db, "staff", st.id(), "showcase.update", id.toString(), Json.obj("shown", in.shown()));
        return Http.json(200, Json.obj("ok", true));
    }

    /** The row goes; its two files are left to the orphan upload purge (Retention). */
    @DeleteMapping("/v1/admin/showcase/{id}")
    public ResponseEntity<byte[]> delete(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        if (Sql.on(db, "DELETE FROM website_showcase WHERE id = $1", id).update() == 0) throw ApiError.notFound();
        Ops.audit(db, "staff", st.id(), "showcase.delete", id.toString(), Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    /** The shown pairs, newest first; empty while none is uploaded (the website keeps its drawn placeholder). */
    @GetMapping("/v1/public/showcase")
    public ResponseEntity<byte[]> shown() {
        List<Object> pairs = db.sql("SELECT id, before_file, after_file, width, height, caption_ko, caption_en FROM website_showcase WHERE shown ORDER BY created_at DESC")
                .query((rs, n) -> (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "before_image", "/v1" + rs.getString(2),
                        "after_image", "/v1" + rs.getString(3), "width", (long) rs.getInt(4), "height", (long) rs.getInt(5),
                        "caption", Json.obj("ko", rs.getString(6), "en", rs.getString(7))))
                .list();
        return ResponseEntity.ok().header("cache-control", PUBLIC_CACHE).contentType(MediaType.APPLICATION_JSON).body(SerdeJson.bytes(Json.obj("pairs", pairs)));
    }

    /** True when {@code name} is a photo of a shown pair (served unsigned). */
    static boolean isPublicFile(JdbcClient db, String name) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM website_showcase WHERE shown AND $1 IN (before_file, after_file))", FILES + name)
                .query(Boolean.class).single();
    }
}
