package malkkeum.api.importer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Write-behind for one commit's undo journal (import_log) and import map (import_rows): the rows are queued in their
 * original order and written as one multi-row insert each per {@link #CHUNK}, inside the commit's transaction, instead
 * of three statements per imported row. import_log ids keep the row-by-row order, so the revert replays exactly as before.
 * Whatever reads import_rows or writes import_log itself calls {@link #flush} first.
 */
final class Journal {
    static final int CHUNK = 1000;
    private static final ThreadLocal<Journal> OPEN = new ThreadLocal<>();
    /** Off only in the test that compares these writes with the row-by-row ones. */
    static volatile boolean enabled = true;

    private final JdbcClient db;
    private final UUID batch;
    private final Source source;
    /** kind, entity, src_key, dst_table, dst_id, before (JSON text); a 'map' row's before is read at flush, before the upserts. */
    private final List<String[]> log = new ArrayList<>();
    /** entity, src_key, dst_table, dst_id, checksum. */
    private final List<String[]> rows = new ArrayList<>();
    private final Set<String> queuedKeys = new HashSet<>();

    private Journal(JdbcClient db, UUID batch, Source source) {
        this.db = db;
        this.batch = batch;
        this.source = source;
    }

    /** Runs {@code body} with the journal open and writes what is left at the end. */
    static void run(JdbcClient db, UUID batch, Source source, Runnable body) {
        if (!enabled) {
            body.run();
            return;
        }
        Journal j = new Journal(db, batch, source);
        OPEN.set(j);
        try {
            body.run();
            j.write();
        } finally {
            OPEN.remove();
        }
    }

    private static Journal open(JdbcClient db, UUID batch) {
        Journal j = OPEN.get();
        return j != null && j.db == db && j.batch.equals(batch) ? j : null;
    }

    /** Writes the queued rows of the journal open on {@code db}, if any. */
    static void flush(JdbcClient db) {
        Journal j = OPEN.get();
        if (j != null && j.db == db) j.write();
    }

    /** Queues an import_log row; false when no journal is open (the caller writes it). */
    static boolean log(JdbcClient db, UUID batch, String kind, String entity, String key, String table, String id, Object before) {
        Journal j = open(db, batch);
        if (j == null) return false;
        j.log.add(new String[] {kind, entity, key, table, id, before == null ? null : SerdeJson.write(before)});
        j.full();
        return true;
    }

    /** Queues the map row and its 'map' log row; false when no journal is open for this source. */
    static boolean map(JdbcClient db, UUID batch, Source source, String entity, String key, String table, String id, String checksum) {
        Journal j = open(db, batch);
        if (j == null || j.source != source) return false;
        // The same key twice in one write would log its first upsert's state wrongly (and ON CONFLICT refuses it).
        if (!j.queuedKeys.add(entity + "\u0000" + key)) {
            j.write();
            j.queuedKeys.add(entity + "\u0000" + key);
        }
        j.log.add(new String[] {"map", entity, key, null, null, null});
        j.rows.add(new String[] {entity, key, table, id, checksum});
        j.full();
        return true;
    }

    private void full() {
        if (log.size() >= CHUNK || rows.size() >= CHUNK) write();
    }

    private void write() {
        if (!log.isEmpty()) {
            Sql.on(db, """
                    INSERT INTO import_log (batch_id, kind, entity, src_key, dst_table, dst_id, before)
                    SELECT $1, u.kind, u.entity, u.src_key, u.dst_table, u.dst_id,
                           CASE WHEN u.kind = 'map' THEN (SELECT to_jsonb(r) FROM import_rows r WHERE r.source = $2 AND r.entity = u.entity AND r.src_key = u.src_key)
                                ELSE u.before::jsonb END
                      FROM unnest($3::text[], $4::text[], $5::text[], $6::text[], $7::text[], $8::text[])
                           WITH ORDINALITY AS u(kind, entity, src_key, dst_table, dst_id, before, n)
                     ORDER BY u.n""", batch, source.wire(), column(log, 0), column(log, 1), column(log, 2), column(log, 3), column(log, 4), column(log, 5))
                    .update();
            log.clear();
        }
        if (!rows.isEmpty()) {
            Sql.on(db, """
                    INSERT INTO import_rows (source, entity, src_key, dst_table, dst_id, checksum, batch_id)
                    SELECT $1, u.entity, u.src_key, u.dst_table, u.dst_id, u.checksum, $2
                      FROM unnest($3::text[], $4::text[], $5::text[], $6::text[], $7::text[]) AS u(entity, src_key, dst_table, dst_id, checksum)
                    ON CONFLICT (source, entity, src_key) DO UPDATE SET dst_table = EXCLUDED.dst_table, dst_id = EXCLUDED.dst_id,
                        checksum = EXCLUDED.checksum, batch_id = EXCLUDED.batch_id, tombstoned_at = NULL""",
                    source.wire(), batch, column(rows, 0), column(rows, 1), column(rows, 2), column(rows, 3), column(rows, 4)).update();
            rows.clear();
        }
        queuedKeys.clear();
    }

    private static String[] column(List<String[]> rows, int i) {
        String[] out = new String[rows.size()];
        for (int r = 0; r < out.length; r++) out[r] = rows.get(r)[i];
        return out;
    }
}
