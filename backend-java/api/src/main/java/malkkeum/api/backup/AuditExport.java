package malkkeum.api.backup;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import malkkeum.api.core.AuditChain;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.S3Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Once a day (from the hourly retention pass): checks the audit hash chain, and copies the rows sealed since the last
 * copy to the offsite backup storage as encrypted JSON lines under {@code malkkeum/audit/}. Backup pruning takes only
 * {@code .enc} objects, so these stay. The chain has no secret key, so this copy is what shows a rewrite made with the
 * triggers off and the chain sealed again. A broken chain or a failed copy is an ops failure, which raises the owner
 * alert. Uzipsa only.
 */
public final class AuditExport {
    private static final Logger LOG = LoggerFactory.getLogger(AuditExport.class);
    /** ops_health keys the owner alerts read. */
    public static final String CHAIN = "audit_chain";
    public static final String OFFSITE = "audit_offsite";
    /** settings row: {at, last_id} of the last complete pass. */
    static final String KEY = "audit_export";
    static final String PREFIX = S3.PREFIX_OBJECT + "audit/";
    static final String SUFFIX = ".jsonl.mkb";
    /** Under a day, so a broken chain's failure never ages out of the 24-hour alert window between two checks. */
    static final Duration EVERY = Duration.ofHours(23);
    /** Rows per object; a backlog goes up in several objects in one pass. */
    static final int BATCH = 10_000;

    private AuditExport() {}

    /** Runs when the last complete pass is older than {@link #EVERY}; a failed copy is tried again on the next hourly pass. */
    public static void daily(JdbcClient db, Optional<S3Config> s3, byte[] dataKey) throws S3.Fail {
        Object state = Json.setting(db, KEY);
        String at = Json.str(state, "at");
        if (at != null && Instant.parse(at).isAfter(Instant.now().minus(EVERY))) return;
        AuditChain.Report r = AuditChain.verify(db);
        Ops.writeOutcome(db, CHAIN, r.intact() ? null : "audit_chain_broken");
        if (!r.intact()) LOG.error("audit chain not intact sealed={} broken_id={} late={}", r.sealed(), r.brokenId(), r.late());
        long last = Json.at(state, "last_id") instanceof Long l ? l : 0L;
        if (s3.isPresent()) {
            try {
                last = copy(db, s3.get(), dataKey, last);
            } catch (S3.Fail e) {
                Ops.writeOutcome(db, OFFSITE, e.code());
                throw e;
            }
            Ops.writeOutcome(db, OFFSITE, null);
        }
        store(db, Instant.now(), last);
        AuditChain.tip(db).ifPresent(t -> LOG.info("audit chain checked intact={} tip_id={} tip_hash={}", r.intact(), t.id(), t.hash()));
    }

    private record Row(long id, String json) {}

    /** Uploads the sealed rows after {@code after}, one object per {@link #BATCH}; returns the last id copied. */
    static long copy(JdbcClient db, S3Config s3, byte[] dataKey, long after) throws S3.Fail {
        long last = after;
        while (true) {
            List<Row> rows = Sql.on(db, "SELECT id, to_jsonb(a)::text FROM audit_log a WHERE a.row_hash IS NOT NULL AND a.id > $1 ORDER BY a.id LIMIT $2",
                    last, BATCH).query((rs, n) -> new Row(rs.getLong(1), rs.getString(2))).list();
            if (rows.isEmpty()) return last;
            ByteArrayOutputStream lines = new ByteArrayOutputStream();
            for (Row row : rows) lines.writeBytes((row.json() + "\n").getBytes(StandardCharsets.UTF_8));
            long first = rows.get(0).id();
            long end = rows.get(rows.size() - 1).id();
            upload(s3, dataKey, objectName(first, end), lines.toByteArray());
            last = end;
            // Progress is kept per object, so a failure later in the backlog does not send these rows again.
            store(db, null, last);
            if (rows.size() < BATCH) return last;
        }
    }

    static String objectName(long first, long last) { return PREFIX + "%019d-%019d".formatted(first, last) + SUFFIX; }

    private static void upload(S3Config s3, byte[] dataKey, String name, byte[] plain) throws S3.Fail {
        Path tmp = BackupCli.tempDir().resolve("malkkeum-audit-" + ProcessHandle.current().pid() + ".enc");
        try {
            try (OutputStream dst = Files.newOutputStream(tmp)) {
                Mkb1.encrypt(Mkb1.fileKey(dataKey), new ByteArrayInputStream(plain), dst);
            } catch (IOException e) {
                throw S3.Fail.io(e);
            }
            S3.putFile(s3, name, tmp);
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // a leftover temp file is overwritten by the next run of this pid
            }
        }
    }

    /** {@code at} null keeps the stored time: only a complete pass moves it. */
    private static void store(JdbcClient db, Instant at, long lastId) {
        Map<String, Object> v = new TreeMap<>();
        v.put("at", at == null ? Json.str(Json.setting(db, KEY), "at") : at.toString());
        v.put("last_id", lastId);
        Sql.on(db, """
                INSERT INTO settings (key, value) VALUES ($1, $2)
                         ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()""", KEY, Sql.jsonb(v)).update();
    }
}
