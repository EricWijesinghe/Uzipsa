package malkkeum.api.core;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The audit log's hash chain (migration 9076). Rows are written without hashes; {@link #seal} links them in id order and
 * {@link #verify} walks the chain. {@code AuditExport} copies the sealed rows offsite each day, so a rewrite made with
 * the append-only triggers off no longer matches the copy. Uzipsa only: the Rust server never seals.
 */
public final class AuditChain {
    /** A row is sealed once it is this old, so a transaction still open when a later id commits is not skipped. */
    static final String GRACE = "15 minutes";
    /** Rows sealed per call; the hourly retention pass picks up the rest. */
    static final int BATCH = 5000;

    /** Sealed rows that hold, the first row that does not (null when none), and unsealed rows below the newest sealed one. */
    public record Report(long sealed, Long brokenId, long late) {
        public boolean intact() { return brokenId == null && late == 0; }
    }

    private AuditChain() {}

    /** Seals up to {@link #BATCH} rows older than {@link #GRACE}; returns how many. */
    public static int seal(JdbcClient db) { return seal(db, GRACE); }

    static int seal(JdbcClient db, String grace) {
        return Sql.on(db, "SELECT audit_chain_seal($1::interval, $2)", grace, BATCH).query(Integer.class).single();
    }

    /** The newest sealed row: its id and hash, logged after each seal and copied offsite each day. */
    public record Tip(long id, String hash) {}

    public static java.util.Optional<Tip> tip(JdbcClient db) {
        return db.sql("SELECT id, row_hash FROM audit_log WHERE row_hash IS NOT NULL ORDER BY id DESC LIMIT 1")
                .query((rs, n) -> new Tip(rs.getLong(1), rs.getString(2))).optional();
    }

    public static Report verify(JdbcClient db) {
        return db.sql("SELECT sealed, broken_id, late FROM audit_chain_verify()")
                .query((rs, n) -> new Report(rs.getLong(1), rs.getObject(2, Long.class), rs.getLong(3))).single();
    }
}
