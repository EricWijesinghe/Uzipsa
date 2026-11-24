package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;

class DbTest {
    private static final Config.DbSettings SETTINGS = new Config.DbSettings(20, 30_000, 60_000, 500);
    private static final String URL = "postgres://u:p%40ss@db.example:5433/cleaning?sslmode=disable";

    @Test
    void migrationsUseOneSimpleProtocolConnectionWithoutStatementTimeout() {
        Db.Target t = Db.migrationTarget(URL, SETTINGS);
        assertEquals("jdbc:postgresql://db.example:5433/cleaning", t.jdbcUrl());
        assertEquals("simple", t.props().getProperty("preferQueryMode"));
        assertEquals("p@ss", t.props().getProperty("password"));
        assertTrue(t.props().getProperty("options").startsWith("-c statement_timeout=0 "), t.props().getProperty("options"));
        assertNull(Db.target(URL, SETTINGS).props().getProperty("preferQueryMode"), "the pool keeps the extended protocol");
    }

    /**
     * The defect this guards: pgjdbc's own TimeZone startup parameter (the JVM zone) beats {@code options -c TimeZone=UTC}.
     * Needs TEST_DATABASE_URL; nothing is written.
     */
    @Test
    void sessionFollowsTheJvmZoneSoStartupForcesUtcAndChecksIt() throws Exception {
        String url = System.getenv("TEST_DATABASE_URL");
        assumeFalse(url == null || url.isBlank(), "TEST_DATABASE_URL not set");
        TimeZone before = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
            try (Connection c = Db.connect(Db.migrationTarget(url, SETTINGS))) {
                SQLException e = assertThrows(SQLException.class, () -> Db.requireUtc(c));
                assertEquals("database session timezone is Asia/Seoul, not UTC", e.getMessage());
            }
            Db.useUtc();
            try (Connection c = Db.connect(Db.target(url, SETTINGS))) {
                assertDoesNotThrow(() -> Db.requireUtc(c));
            }
        } finally {
            TimeZone.setDefault(before);
        }
    }
}
