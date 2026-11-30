package malkkeum.api.migrate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * sqlx 0.8.6 {@code Migrator::run} with {@code set_ignore_missing(true)}, on the same {@code _sqlx_migrations} table,
 * checksums and advisory lock, so Rust and Java can migrate the same database in either order.
 * rust: lib.rs::migrate; sqlx-core migrate/{migrator,source,migration}.rs; sqlx-postgres migrate.rs.
 */
public final class SqlxMigrator {
    private static final Logger LOG = LoggerFactory.getLogger(SqlxMigrator.class);
    private static final String INDEX = "db/migrations/index.txt";
    private static final String NO_TX = "-- no-transaction";
    private static final long LOCK_SEED = 0x3d32ad9eL;
    /** Postgres lock_not_available: a migration's SET LOCAL lock_timeout ran out while a reader held the table. */
    private static final String LOCK_NOT_AVAILABLE = "55P03";
    /** Tries of a migration that times out on a lock, and the wait between them. Uzipsa only: sqlx does not retry. */
    static final int LOCK_TRIES = 12;
    static final Duration LOCK_RETRY_WAIT = Duration.ofSeconds(10);

    public record Migration(long version, String description, String sql, byte[] checksum, boolean noTx) {}

    public static final class MigrateError extends Exception {
        private static final long serialVersionUID = 1L;
        MigrateError(String message, Throwable cause) { super(message, cause); }
    }

    private SqlxMigrator() {}

    /** The migrations packaged in the jar, ascending by version. */
    public static List<Migration> embedded() throws IOException {
        ClassLoader cl = SqlxMigrator.class.getClassLoader();
        List<Migration> out = new ArrayList<>();
        try (InputStream idx = cl.getResourceAsStream(INDEX)) {
            if (idx == null) throw new IOException("missing " + INDEX);
            for (String name : new String(idx.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                if (name.isBlank()) continue;
                try (InputStream in = cl.getResourceAsStream("db/migrations/" + name)) {
                    if (in == null) throw new IOException("missing migration " + name);
                    Migration m = parse(name, in.readAllBytes());
                    if (m != null) out.add(m);
                }
            }
        }
        out.sort(Comparator.comparingLong(Migration::version));
        return List.copyOf(out);
    }

    /** sqlx source.rs: `<version>_<description>.sql`; other names are ignored (null). */
    static Migration parse(String fileName, byte[] bytes) throws IOException {
        int us = fileName.indexOf('_');
        if (us < 0 || !fileName.substring(us + 1).endsWith(".sql")) return null;
        long version;
        try {
            version = Long.parseLong(fileName.substring(0, us));
        } catch (NumberFormatException ex) {
            throw new IOException("error parsing migration filename \"" + fileName + "\"; expected integer version prefix (e.g. `01_foo.sql`)");
        }
        String rest = fileName.substring(us + 1);
        if (rest.endsWith(".down.sql")) return null; // reversible down migrations never run forward
        String suffix = rest.endsWith(".up.sql") ? ".up.sql" : ".sql";
        while (rest.endsWith(suffix)) rest = rest.substring(0, rest.length() - suffix.length()); // trim_end_matches
        String sql = new String(bytes, StandardCharsets.UTF_8);
        return new Migration(version, rest.replace('_', ' '), sql, sha384(sql.getBytes(StandardCharsets.UTF_8)), sql.startsWith(NO_TX));
    }

    static byte[] sha384(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-384").digest(b);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** sqlx-postgres generate_lock_id: 0x3d32ad9e * crc32(current_database()). */
    static long lockId(String databaseName) {
        CRC32 crc = new CRC32();
        crc.update(databaseName.getBytes(StandardCharsets.UTF_8));
        return LOCK_SEED * crc.getValue();
    }

    /** Applies every embedded migration the database lacks. The connection is used alone and closed by the caller. */
    public static void run(Connection c, List<Migration> migrations) throws MigrateError { run(c, migrations, LOCK_RETRY_WAIT); }

    static void run(Connection c, List<Migration> migrations, Duration lockRetryWait) throws MigrateError {
        try {
            c.setAutoCommit(true);
            long lock = lockId(scalarString(c, "SELECT current_database()"));
            exec(c, "SELECT pg_advisory_lock(?)", lock);
            exec(c, """
                    CREATE TABLE IF NOT EXISTS _sqlx_migrations (
                        version BIGINT PRIMARY KEY,
                        description TEXT NOT NULL,
                        installed_on TIMESTAMPTZ NOT NULL DEFAULT now(),
                        success BOOLEAN NOT NULL,
                        checksum BYTEA NOT NULL,
                        execution_time BIGINT NOT NULL
                    );""");
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SELECT version FROM _sqlx_migrations WHERE success = false ORDER BY version LIMIT 1")) {
                if (rs.next()) throw new MigrateError("migration " + rs.getLong(1) + " is partially applied; try repairing the database", null);
            }
            Map<Long, byte[]> applied = new HashMap<>();
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SELECT version, checksum FROM _sqlx_migrations ORDER BY version")) {
                while (rs.next()) applied.put(rs.getLong(1), rs.getBytes(2));
            }
            // ignore_missing: applied versions without a local file are left alone (rollback to an older binary).
            for (Migration m : migrations) {
                byte[] have = applied.get(m.version());
                if (have == null) {
                    applyRetryingLocks(c, m, lockRetryWait);
                } else if (!Arrays.equals(have, m.checksum())) {
                    throw new MigrateError("migration " + m.version() + " was previously applied but has been modified", null);
                }
            }
            exec(c, "SELECT pg_advisory_unlock(?)", lock);
        } catch (SQLException ex) {
            throw new MigrateError("while executing migrations: " + ex.getMessage(), ex);
        }
    }

    /** A transactional migration that gave up on a lock is rolled back whole, so it is safe to run again. */
    private static void applyRetryingLocks(Connection c, Migration m, Duration wait) throws SQLException, MigrateError {
        for (int attempt = 1;; attempt++) {
            try {
                apply(c, m);
                return;
            } catch (MigrateError e) {
                boolean lockWait = !m.noTx() && e.getCause() instanceof SQLException sql && LOCK_NOT_AVAILABLE.equals(sql.getSQLState());
                if (!lockWait || attempt >= LOCK_TRIES) throw e;
                LOG.warn("migration {} waited too long for a table lock; retrying attempt={}", m.version(), attempt);
                try {
                    Thread.sleep(wait.toMillis());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private static void apply(Connection c, Migration m) throws SQLException, MigrateError {
        long start = System.nanoTime();
        try {
            if (m.noTx()) {
                c.setAutoCommit(true);
                execute(c, m);
            } else {
                c.setAutoCommit(false);
                execute(c, m);
                c.commit();
            }
        } catch (SQLException ex) {
            if (!c.getAutoCommit()) c.rollback();
            throw new MigrateError("while executing migration " + m.version() + ": " + ex.getMessage(), ex);
        } finally {
            c.setAutoCommit(true);
        }
        try (PreparedStatement ps = c.prepareStatement("""

                    UPDATE _sqlx_migrations
                    SET execution_time = ?
                    WHERE version = ?
                """)) {
            ps.setLong(1, System.nanoTime() - start);
            ps.setLong(2, m.version());
            ps.executeUpdate();
        }
    }

    private static void execute(Connection c, Migration m) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.setEscapeProcessing(false); // the file goes to Postgres as written; no JDBC {fn …} rewriting
            s.execute(m.sql());
        }
        try (PreparedStatement ps = c.prepareStatement("""

                    INSERT INTO _sqlx_migrations ( version, description, success, checksum, execution_time )
                    VALUES ( ?, ?, TRUE, ?, -1 )
                """)) {
            ps.setLong(1, m.version());
            ps.setString(2, m.description());
            ps.setBytes(3, m.checksum());
            ps.executeUpdate();
        }
    }

    private static String scalarString(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static void exec(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.execute();
        }
    }
}
