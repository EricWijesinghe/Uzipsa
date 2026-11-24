package malkkeum.api.migrate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import org.junit.jupiter.api.Test;

class SqlxMigratorTest {
    private static final Path SOURCE = Path.of(System.getProperty("migrations.source", "../../backend/migrations"));

    @Test
    void checksumAndLockIdMatchSqlx() throws Exception {
        SqlxMigrator.Migration first = SqlxMigrator.embedded().get(0);
        assertEquals(1, first.version());
        assertEquals("init", first.description());
        assertEquals("aec90ac2be07d2a898a34e4b8b92e8e9e8de02ba95f298333d8ba51eb31321270e99c01e2e8b68002593cd57165017fa",
                HexFormat.of().formatHex(first.checksum()));
        assertEquals(1092510302221084334L, SqlxMigrator.lockId("cleaning"));
    }

    @Test
    void packagedFilesAreByteForByteTheSourceFiles() throws Exception {
        List<SqlxMigrator.Migration> embedded = SqlxMigrator.embedded();
        List<Path> files = new ArrayList<>();
        try (var s = Files.list(SOURCE)) {
            s.filter(p -> p.toString().endsWith(".sql")).sorted().forEach(files::add);
        }
        assertEquals(files.size(), embedded.size());
        long noTx = 0;
        for (int i = 0; i < files.size(); i++) {
            byte[] src = Files.readAllBytes(files.get(i));
            assertArrayEquals(SqlxMigrator.sha384(src), embedded.get(i).checksum(), files.get(i).toString());
            if (embedded.get(i).noTx()) noTx++;
        }
        assertEquals(23, noTx, "files starting with -- no-transaction (00-plan.md §1)");
    }

    @Test
    void filenamesParseLikeSqlx() throws Exception {
        byte[] sql = "-- no-transaction\nSELECT 1;".getBytes(StandardCharsets.UTF_8);
        SqlxMigrator.Migration m = SqlxMigrator.parse("0041_pro_visit_index.sql", sql);
        assertEquals(41, m.version());
        assertEquals("pro visit index", m.description());
        assertTrue(m.noTx());
        assertFalse(SqlxMigrator.parse("7_x.sql", " -- no-transaction".getBytes(StandardCharsets.UTF_8)).noTx());
        assertNull(SqlxMigrator.parse("README.md", sql));
        assertNull(SqlxMigrator.parse("0001.sql", sql));
        assertNull(SqlxMigrator.parse("0002_x.down.sql", sql));
        assertEquals("x", SqlxMigrator.parse("0002_x.up.sql", sql).description());
        assertThrows(java.io.IOException.class, () -> SqlxMigrator.parse("v1_x.sql", sql));
    }

    /** Runs against a scratch database when TEST_DATABASE_URL points at one (it is dropped and recreated). */
    @Test
    void migratesAFreshDatabaseOnceAndRefusesTamperedHistory() throws Exception {
        String url = System.getenv("TEST_DATABASE_URL");
        assumeFalse(url == null || url.isBlank(), "TEST_DATABASE_URL not set");
        Config.DbSettings s = new Config.DbSettings(1, 0, 60_000, 500);
        List<SqlxMigrator.Migration> all = SqlxMigrator.embedded();
        try (Connection c = Db.connect(Db.target(url, s)); Statement st = c.createStatement()) {
            st.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public; DROP TABLE IF EXISTS _sqlx_migrations");
            SqlxMigrator.run(c, all);
            SqlxMigrator.run(c, all); // second run applies nothing
            try (ResultSet rs = st.executeQuery("SELECT count(*), bool_and(success), min(execution_time) FROM _sqlx_migrations")) {
                rs.next();
                assertEquals(all.size(), rs.getInt(1));
                assertTrue(rs.getBoolean(2));
                assertTrue(rs.getLong(3) > 0, "execution_time recorded in nanoseconds");
            }
            // A version from a newer binary is ignored (rollback safety)...
            st.execute("INSERT INTO _sqlx_migrations (version, description, success, checksum, execution_time) VALUES (999999, 'future', TRUE, '\\x00', 1)");
            SqlxMigrator.run(c, all);
            // ...but a changed checksum of a shipped version is fatal.
            st.execute("UPDATE _sqlx_migrations SET checksum = '\\x00' WHERE version = 1");
            SqlxMigrator.MigrateError e = assertThrows(SqlxMigrator.MigrateError.class, () -> SqlxMigrator.run(c, all));
            assertTrue(e.getMessage().contains("migration 1 was previously applied but has been modified"), e.getMessage());
            st.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public; DROP TABLE IF EXISTS _sqlx_migrations");
        }
    }
}
