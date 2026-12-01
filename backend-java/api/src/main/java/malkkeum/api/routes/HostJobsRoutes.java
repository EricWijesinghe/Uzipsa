package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.Sql;
import malkkeum.api.hostjobs.HostJobs;
import malkkeum.api.hostjobs.HostJobs.JobSpec;
import malkkeum.api.hostjobs.HostJobs.Kind;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.Replayable;
import malkkeum.domain.Req;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Owner-queued server jobs ({@code /admin/host/jobs}). An accepted request writes one job file into the agent's inbox
 * and records a row; the live state is read back from the agent's status files. A job that publishes a result
 * (domain-check, keys-backup) is read back through {@code output}; the sealed key copy only once, and it is recorded as
 * kept off the server only when the owner says so after saving it ({@code kept}). rust: routes/host_jobs.rs.
 */
@RestController
public class HostJobsRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(HostJobsRoutes.class);
    private static final int LIST_LIMIT = 50;
    /** A job with no status file this long after it was queued never reached the agent. */
    private static final Duration QUEUED_WINDOW = Duration.ofMinutes(10);
    /** Results in {@code out/<token>} are root-written text; the console never needs more than this. */
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;
    private static final String COLS = "SELECT id, kind, arg, progress_token, created_at FROM host_jobs";

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;
    private final TransactionTemplate tx;
    /** queue() runs in a transaction of its own, as Rust's db.begin() inside kept's open transaction does. */
    private final TransactionTemplate ownTx;

    public HostJobsRoutes(JdbcClient db, Config cfg, Guard guard, Owner owner, TransactionTemplate tx) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
        this.tx = tx;
        this.ownTx = new TransactionTemplate(java.util.Objects.requireNonNull(tx.getTransactionManager()));
        this.ownTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    record EnqueueBody(@Req String kind, String arg) {}

    record JobRow(UUID id, String kind, String arg, String progressToken, Instant createdAt) {}

    private static JobRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new JobRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getObject(5, OffsetDateTime.class).toInstant());
    }

    // rust: routes/host_jobs.rs::enqueue
    @PostMapping("/v1/admin/host/jobs")
    @Replayable(nest = "/v1/admin")
    public ResponseEntity<byte[]> enqueue(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Body.Parsed p = Body.struct(req, EnqueueBody.class);
        EnqueueBody body = Body.bind(p.node(), EnqueueBody.class);
        JsonNode argNode = p.node().get("arg");
        if (argNode != null && argNode.isNull()) throw Body.invalid(); // serde default: absent is "", null is a type error
        p.end();
        String key = idempotencyKey(req);
        JobSpec spec;
        try {
            spec = HostJobs.validate(body.kind(), body.arg() == null ? "" : body.arg());
        } catch (HostJobs.Invalid e) {
            throw ApiError.badRequest(e.code());
        }
        Path dir = jobsDir();
        // Every job but a status refresh is the developer's (updates, backups, restore, keys, domains); admins read the status.
        boolean developerJob = spec.kind() != Kind.STATUS_REFRESH;
        if (developerJob) guard.developer(req, a);
        UUID id = RequestId.uuidV7();
        String token = HostJobs.newProgressToken();
        Instant createdAt = queue(dir, id, spec, token, key, a.id());
        if (developerJob) owner.notify(a.id(), "host_job.enqueue", "서버 작업이 요청됐어요: " + spec.kind().label());
        JobRow r = new JobRow(id, spec.kind().wire(), storedArg(spec), token, createdAt);
        return Http.json(202, jobJson(HostJobs.readStatus(cfg.hostJobsDir(), id), r));
    }

    /** What the database keeps of the argument: nothing for a secret one (it lives in the job file until the agent reads it). */
    private static String storedArg(JobSpec spec) { return spec.kind().secretArg() ? "" : spec.arg(); }

    /** The Idempotency-Key header as visible ASCII text (rust: HeaderValue::to_str), else 400. */
    private static String idempotencyKey(HttpServletRequest req) {
        String v = req.getHeader("idempotency-key");
        if (v == null || !v.chars().allMatch(c -> c == '\t' || (c >= 0x20 && c < 0x7f))) throw ApiError.badRequest("idempotency_key_required");
        return v;
    }

    /**
     * Writes the row, its audit entry and the job file in one transaction. The file rename is the point of no return:
     * once it succeeds the job runs, so a commit error after it is logged, not returned to the owner.
     */
    private Instant queue(Path dir, UUID id, JobSpec spec, String token, String key, UUID actor) {
        Instant[] queued = new Instant[1];
        try {
            ownTx.executeWithoutResult(st -> {
                Instant createdAt = Sql.on(db, """
                        INSERT INTO host_jobs (id, kind, arg, progress_token, requested_by, idempotency_key) VALUES ($1, $2, $3, $4, $5, $6) RETURNING created_at""",
                        id, spec.kind().wire(), storedArg(spec), token, actor, key)
                        .query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant()).single();
                Sql.on(db, "INSERT INTO audit_log (actor_role, actor_id, action, target, data) VALUES ('staff', $1, 'host_job.enqueue', $2, $3)",
                        actor, id.toString(), Sql.jsonb(Json.obj("kind", spec.kind().wire(), "arg", storedArg(spec)))).update();
                try {
                    writeInbox(dir, id + ".job", HostJobs.jobFile(id, spec, token));
                } catch (IOException e) {
                    // The rollback drops the row and the audit entry: a job never queued leaves no trace.
                    LOG.error("host job file not written: {}", e.toString());
                    throw ApiError.unavailable("host_queue_unwritable");
                }
                queued[0] = createdAt;
            });
        } catch (TransactionException e) {
            if (queued[0] == null) throw e;
            LOG.error("host job queued but its record was not saved job={}: {}", id, e.toString());
        }
        return queued[0];
    }

    @GetMapping("/v1/admin/host/jobs")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        List<JobRow> rows = Sql.on(db, COLS + " ORDER BY created_at DESC LIMIT $1", (long) LIST_LIMIT).query((rs, n) -> row(rs)).list();
        List<Object> jobs = rows.stream().map(r -> (Object) jobJson(HostJobs.readStatus(cfg.hostJobsDir(), r.id()), r)).toList();
        return Http.json(200, Json.obj("jobs", jobs));
    }

    @GetMapping("/v1/admin/host/jobs/{id}")
    public ResponseEntity<byte[]> detail(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        JobRow r = jobRow(id);
        return Http.json(200, jobJson(HostJobs.readStatus(cfg.hostJobsDir(), id), r));
    }

    private JobRow jobRow(UUID id) {
        return Sql.on(db, COLS + " WHERE id = $1", id).query((rs, n) -> row(rs)).optional().orElseThrow(ApiError::notFound);
    }

    /** The job's result file ({@code out/<token>}), capped and read as untrusted text. 404 once the agent has pruned it. */
    @GetMapping("/v1/admin/host/jobs/{id}/output")
    public ResponseEntity<byte[]> output(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        JobRow r = jobRow(id);
        if (r.kind().equals(Kind.KEYS_BACKUP.wire())) return takeKeyCopy(req, a, r);
        if (r.kind().equals(Kind.IMPORT.wire())) throw ApiError.notFound(); // holds the import database password: import routes only
        String text = readOutput(cfg.hostJobsDir(), r.progressToken());
        if (text == null) throw ApiError.notFound();
        return Http.json(200, Json.obj("text", text));
    }

    /** Only the owner who asked for this key copy may take it or say it is kept. */
    private void keyCopyOwner(UUID actor, JobRow r) {
        UUID requester = Sql.on(db, "SELECT requested_by FROM host_jobs WHERE id = $1", r.id()).query(UUID.class).single();
        if (!actor.equals(requester) || !owner.isOwner(actor)) throw ApiError.forbidden();
    }

    /** The sealed key copy, for the owner who asked for it and only once. The mark and its audit entry commit together. */
    private ResponseEntity<byte[]> takeKeyCopy(HttpServletRequest req, Auth.Caller a, JobRow r) {
        UUID actor = a.id();
        keyCopyOwner(actor, r);
        String text = readOutput(cfg.hostJobsDir(), r.progressToken());
        if (text == null) throw ApiError.notFound();
        guard.developer(req, a);
        tx.executeWithoutResult(st -> {
            // The passphrase never reaches the arg column, so for this kind it holds the one-time mark.
            boolean taken = Sql.on(db, "UPDATE host_jobs SET arg = 'downloaded' WHERE id = $1 AND arg = ''", r.id()).update() == 1;
            if (!taken) throw ApiError.conflict("key_copy_already_taken");
            Ops.audit(db, "staff", actor, "host_job.keys_download", r.id().toString(), Map.of());
        });
        return Http.json(200, Json.obj("text", text));
    }

    /**
     * Owner only, after the console saved the copy and the owner confirmed it is kept off the server. Records it once
     * (downloaded to kept) and queues the agent's keys-confirm.
     */
    @PostMapping("/v1/admin/host/jobs/{id}/kept")
    public ResponseEntity<byte[]> kept(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.developerRank(req);
        UUID id = AuthRoutes.pathUuid(idText);
        JobRow r = jobRow(id);
        if (!r.kind().equals(Kind.KEYS_BACKUP.wire())) throw ApiError.badRequest("not_a_key_copy");
        keyCopyOwner(a.id(), r);
        guard.developer(req, a);
        Path dir = jobsDir();
        try {
            tx.executeWithoutResult(st -> {
                boolean marked = Sql.on(db, "UPDATE host_jobs SET arg = 'kept' WHERE id = $1 AND arg = 'downloaded'", id).update() == 1;
                if (!marked) throw ApiError.conflict("key_copy_not_downloaded");
                Ops.audit(db, "staff", a.id(), "host_job.keys_kept", id.toString(), Map.of());
                // Queued before the mark commits: if it cannot be queued, the mark rolls back and the owner can try again.
                queue(dir, RequestId.uuidV7(), new JobSpec(Kind.KEYS_CONFIRM, ""), HostJobs.newProgressToken(), "keys-confirm:" + id, a.id());
            });
        } catch (TransactionException e) {
            LOG.error("key copy confirmation queued but its mark was not saved job={}: {}", id, e.toString());
        }
        return ResponseEntity.status(202).build();
    }

    static String readOutput(Path dir, String token) {
        if (token.length() != 32 || !token.chars().allMatch(c -> Character.digit(c, 16) >= 0 && c < 128)) return null;
        try (InputStream in = Files.newInputStream(dir.resolve("out").resolve(token))) {
            return lossyUtf8(in.readNBytes(MAX_OUTPUT_BYTES));
        } catch (IOException e) {
            return null;
        }
    }

    /** String::from_utf8_lossy: each maximal invalid sequence becomes one U+FFFD (the JDK decoder's REPLACE does the same). */
    private static String lossyUtf8(byte[] b) { return new String(b, StandardCharsets.UTF_8); }

    private Path jobsDir() {
        Path dir = cfg.hostJobsDir();
        if (Files.isDirectory(dir.resolve("inbox"))) return dir;
        throw ApiError.unavailable("host_queue_missing");
    }

    private static Map<String, Object> jobJson(HostJobs.HostStatus status, JobRow r) {
        return Json.obj("id", r.id().toString(), "kind", r.kind(), "arg", r.arg(), "progress_token", r.progressToken(),
                "created_at", r.createdAt().toString(), "state", stateOf(status, r.createdAt()), "step", status == null ? null : status.step());
    }

    /** No status file yet means queued, but only for a short window. Older than that, the agent never picked it up. */
    private static String stateOf(HostJobs.HostStatus status, Instant createdAt) {
        if (status != null) return status.state();
        return Duration.between(createdAt, Instant.now()).compareTo(QUEUED_WINDOW) <= 0 ? "queued" : "unknown";
    }

    /** Writes a uniquely named temp file exclusively, then renames it to {@code inbox/<name>}, so the agent never sees a partial file. */
    static void writeInbox(Path dir, String name, String body) throws IOException {
        Path inbox = dir.resolve("inbox");
        Path tmp = inbox.resolve(name + "." + HostJobs.newProgressToken().substring(0, 8) + ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            Files.move(tmp, inbox.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort, as Rust's `let _ = remove_file`
            }
            throw e;
        }
    }
}
