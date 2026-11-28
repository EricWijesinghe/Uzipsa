package malkkeum.api;

import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Optional;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import malkkeum.api.migrate.SqlxMigrator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A migrated scratch database next to TEST_DATABASE_URL's (named {@code <db>_<suffix>}, created on first use), so DB
 * tests never touch the database the migrator test wipes. Empty when TEST_DATABASE_URL is not set.
 */
public record TestDb(JdbcClient db, TransactionTemplate tx, String url) {
    private static final Config.DbSettings SETTINGS = new Config.DbSettings(4, 30_000, 60_000, 500);

    public static Optional<TestDb> open(String suffix) throws Exception {
        String url = System.getenv("TEST_DATABASE_URL");
        if (url == null || url.isBlank()) return Optional.empty();
        Db.useUtc();
        URI u = new URI(url);
        String name = u.getPath().substring(1) + "_" + suffix;
        String scratch = new URI(u.getScheme(), u.getRawUserInfo() == null ? null : u.getUserInfo(), u.getHost(), u.getPort(), "/" + name, u.getQuery(), null).toString();
        try (Connection c = Db.connect(Db.target(url, SETTINGS)); PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pg_database WHERE datname = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery(); Statement st = c.createStatement()) {
                if (!rs.next()) st.execute("CREATE DATABASE \"" + name + "\"");
            }
        }
        try (Connection c = Db.connect(Db.migrationTarget(scratch, SETTINGS))) {
            SqlxMigrator.run(c, SqlxMigrator.embedded());
        }
        Db.Target t = Db.target(scratch, SETTINGS);
        DriverManagerDataSource ds = new DriverManagerDataSource(t.jdbcUrl());
        ds.setConnectionProperties(t.props());
        return Optional.of(new TestDb(JdbcClient.create(ds), new TransactionTemplate(new DataSourceTransactionManager(ds)), scratch));
    }

    /** TRUNCATE ... CASCADE on one connection with triggers off, so the append-only tables in the cascade go too. */
    public static void truncate(JdbcClient db, TransactionTemplate tx, String tables) {
        tx.executeWithoutResult(s -> {
            db.sql("SET LOCAL session_replication_role = replica").update();
            db.sql("TRUNCATE " + tables + " CASCADE").update();
        });
    }
}
