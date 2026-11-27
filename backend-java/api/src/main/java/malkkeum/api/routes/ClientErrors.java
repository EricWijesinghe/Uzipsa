package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.hostjobs.HostJobs;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.redact.Redact;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Client error reports from every app: {@code POST /v1/client-errors} stores a capped, PII-scrubbed row; the console
 * lists the latest ones. rust: client_errors.rs (report, list; prune lives in the retention job).
 */
@RestController
public class ClientErrors {
    private static final List<String> APPS = List.of("web", "windows", "console", "android", "ios", "partner_android", "partner_ios");
    private static final int MAX_MESSAGE_CHARS = 1000;
    private static final int MAX_STACK_CHARS = 4000;
    private static final int MAX_VERSION_CHARS = 40;
    /** Global, not per IP: a flood of reports must not fill the table. */
    private static final int MAX_PER_MINUTE = 60;
    private static final long WINDOW_NANOS = 60_000_000_000L;
    private static final long LIST_DEFAULT = 50;
    private static final long LIST_MAX = 200;
    /** rust: routes/mod.rs INGEST_BODY_LIMIT (client-errors and events). */
    static final int INGEST_BODY_LIMIT = 64 * 1024;

    private static final Object LOCK = new Object();
    private static long windowStart;
    private static boolean windowOpen;
    private static int windowCount;

    private final JdbcClient db;
    private final Guard guard;

    public ClientErrors(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    record Report(@Req String app, @Req String version, @Req String message, String stack) {}

    /** Blanks out e-mail addresses (full-width forms too) and phone-like digit runs; dates, booking numbers and hex tokens stay. */
    public static String scrub(String text) {
        return Redact.maskDigitRuns(Redact.maskWords(text, "[redacted]", ClientErrors::isEmail), 9, "[redacted]", true);
    }

    private static boolean isEmail(String w) {
        int at = w.indexOf('@');
        return at > 0 && w.substring(at + 1).contains(".");
    }

    /** Validates and normalises one report: (app, version, message, stack). */
    static String[] clean(Report r) {
        if (!APPS.contains(r.app())) throw ApiError.badRequest("invalid_app");
        String version = RustStr.trim(r.version());
        if (version.isEmpty() || version.codePointCount(0, version.length()) > MAX_VERSION_CHARS) throw ApiError.badRequest("invalid_version");
        String message = scrub(HostJobs.capChars(RustStr.trim(r.message()), MAX_MESSAGE_CHARS));
        if (message.isEmpty()) throw ApiError.badRequest("invalid_input");
        String stack = scrub(HostJobs.capChars(r.stack() == null ? "" : r.stack(), MAX_STACK_CHARS));
        return new String[] {r.app(), HostJobs.capChars(version, MAX_VERSION_CHARS), message, stack};
    }

    /** Fixed one-minute window. False once the global budget for this minute is spent. */
    static boolean admit(long now) {
        synchronized (LOCK) {
            if (!windowOpen || now - windowStart >= WINDOW_NANOS) {
                windowOpen = true;
                windowStart = now;
                windowCount = 0;
            }
            if (windowCount >= MAX_PER_MINUTE) return false;
            windowCount++;
            return true;
        }
    }

    // rust: client_errors.rs::report
    @PostMapping("/v1/client-errors")
    public ResponseEntity<byte[]> report(HttpServletRequest req) {
        Body.Parsed p = Body.struct(req, INGEST_BODY_LIMIT, Report.class);
        Report r = Body.bind(p.node(), Report.class);
        p.end();
        String[] row = clean(r);
        if (!admit(System.nanoTime())) throw ApiError.rateLimited();
        Sql.on(db, "INSERT INTO client_errors (app, version, message, stack) VALUES ($1, $2, $3, $4)", (Object[]) row).update();
        return ResponseEntity.status(204).build();
    }

    // rust: client_errors.rs::list
    @GetMapping("/v1/admin/client-errors")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        long limit = Math.clamp(Query.parse(req.getQueryString()).optI64("limit").orElse(LIST_DEFAULT), 1, LIST_MAX);
        List<Map<String, Object>> rows = Sql.on(db, "SELECT id, at, app, version, message, stack FROM client_errors ORDER BY at DESC LIMIT $1", limit)
                .query((rs, n) -> Json.obj("id", rs.getLong(1), "at", rs.getObject(2, OffsetDateTime.class).toInstant().toString(), "app", rs.getString(3),
                        "version", rs.getString(4), "message", rs.getString(5), "stack", rs.getString(6)))
                .list();
        return Http.json(200, Json.obj("items", rows));
    }
}
