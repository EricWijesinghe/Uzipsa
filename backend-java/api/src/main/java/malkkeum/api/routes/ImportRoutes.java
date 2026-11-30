package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.hostjobs.HostJobs.Kind;
import malkkeum.api.importer.Importer;
import malkkeum.api.importer.Source;
import malkkeum.api.importer.Transform;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Developer-only import of the old company systems (PLAN-final §9): register a staged dump, dry run, read the report,
 * approve its hash, commit, revert. Uzipsa only (no Rust route). Guarded by owner + step-up until the developer role
 * (eco/m0-2, guard.developer()) lands. The CLEANUS AES keys come with each dry run and commit and are never stored.
 */
@RestController
public class ImportRoutes {
    private static final int SOURCE_PORT = 3306;
    private static final java.util.regex.Pattern HOST = java.util.regex.Pattern.compile("[A-Za-z0-9._-]{1,63}");

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Importer importer;

    public ImportRoutes(JdbcClient db, Config cfg, Guard guard, TransactionTemplate tx) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.importer = new Importer(db, tx);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record StageBody(@Req String source, @Req String jobId, @Req String dumpSha256) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record DryRunBody(String serviceCode, Long cleanusCompanyId, String cleanusAesKeys) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record ApproveBody(@Req String reportHash) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record CommitBody(String cleanusAesKeys) {}

    @GetMapping("/v1/admin/import/batches")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.owner(req);
        return Http.json(200, Json.obj("batches", importer.list()));
    }

    @GetMapping("/v1/admin/import/batches/{id}")
    public ResponseEntity<byte[]> detail(HttpServletRequest req, @PathVariable("id") String id) {
        guard.owner(req);
        return Http.json(200, importer.view(AuthRoutes.pathUuid(id)));
    }

    /** Stages the dump the {@code import <source>} host job loaded into its MySQL container. */
    @PostMapping("/v1/admin/import/batches")
    public ResponseEntity<byte[]> stage(HttpServletRequest req) {
        Auth.Caller a = guard.owner(req);
        StageBody b = bind(req, StageBody.class);
        Source source = Source.parse(b.source()).orElseThrow(() -> ApiError.badRequest("unknown_import_source"));
        UUID job = AuthRoutes.pathUuid(b.jobId());
        try (Connection src = connect(job, source)) {
            UUID batch = importer.stage(source, src, job, b.dumpSha256(), a.id());
            return Http.json(201, importer.view(batch));
        } catch (SQLException e) {
            throw ApiError.conflict("import_source_unreachable");
        }
    }

    @PostMapping("/v1/admin/import/batches/{id}/dry-run")
    public ResponseEntity<byte[]> dryRun(HttpServletRequest req, @PathVariable("id") String id) {
        Auth.Caller a = guard.owner(req);
        DryRunBody b = bind(req, DryRunBody.class);
        return Http.json(200, importer.dryRun(AuthRoutes.pathUuid(id), new Importer.Options(b.serviceCode(), b.cleanusCompanyId()),
                keys(b.cleanusAesKeys()), a.id()));
    }

    @PostMapping("/v1/admin/import/batches/{id}/approve")
    public ResponseEntity<byte[]> approve(HttpServletRequest req, @PathVariable("id") String id) {
        Auth.Caller a = guard.owner(req);
        UUID batch = AuthRoutes.pathUuid(id);
        importer.approve(batch, bind(req, ApproveBody.class).reportHash(), a.id());
        return Http.json(200, importer.view(batch));
    }

    @PostMapping("/v1/admin/import/batches/{id}/commit")
    public ResponseEntity<byte[]> commit(HttpServletRequest req, @PathVariable("id") String id) {
        Auth.Caller a = guard.owner(req);
        CommitBody b = bind(req, CommitBody.class);
        return Http.json(200, importer.commit(AuthRoutes.pathUuid(id), keys(b.cleanusAesKeys()), a.id()));
    }

    @PostMapping("/v1/admin/import/batches/{id}/revert")
    public ResponseEntity<byte[]> revert(HttpServletRequest req, @PathVariable("id") String id) {
        Auth.Caller a = guard.owner(req);
        return Http.json(200, importer.revert(AuthRoutes.pathUuid(id), a.id()));
    }

    private static <T> T bind(HttpServletRequest req, Class<T> type) {
        Body.Parsed p = Body.struct(req, type);
        T out = Body.bind(p.node(), type);
        p.end();
        return out;
    }

    /** A key text that is present but unreadable is refused, so a typo never looks like "no key". */
    private static Map<Integer, byte[]> keys(String spec) {
        if (spec == null || spec.isBlank()) return Map.of();
        Map<Integer, byte[]> k = Transform.parseKeys(spec);
        if (k.isEmpty()) throw ApiError.badRequest("invalid_cleanus_aes_keys");
        return k;
    }

    /**
     * The import container the agent started for this job: {@code out/<token>} holds {"host","database","password"}.
     * The password is used for this connection only and never logged or stored.
     */
    private Connection connect(UUID job, Source source) throws SQLException {
        String token = Sql.on(db, "SELECT progress_token FROM host_jobs WHERE id = $1 AND kind = $2 AND arg = $3", job, Kind.IMPORT.wire(), source.wire())
                .query(String.class).optional().orElseThrow(() -> ApiError.badRequest("import_job_unknown"));
        String text = HostJobsRoutes.readOutput(cfg.hostJobsDir(), token);
        if (text == null) throw ApiError.conflict("import_source_not_ready");
        Object out;
        try {
            out = SerdeJson.parse(text);
        } catch (IllegalArgumentException e) {
            throw ApiError.conflict("import_source_not_ready");
        }
        String host = Json.str(out, "host");
        String database = Json.str(out, "database");
        String password = Json.str(out, "password");
        if (host == null || database == null || password == null || !HOST.matcher(host).matches() || !HOST.matcher(database).matches())
            throw ApiError.conflict("import_source_not_ready");
        Properties p = new Properties();
        p.setProperty("user", "root");
        p.setProperty("password", password);
        p.setProperty("sslMode", "disable"); // container on the compose network only, no published port
        p.setProperty("allowPublicKeyRetrieval", "true");
        p.setProperty("connectTimeout", "10000");
        Connection c = DriverManager.getConnection("jdbc:mariadb://" + host + ":" + SOURCE_PORT + "/" + database, p);
        c.setReadOnly(true);
        return c;
    }
}
