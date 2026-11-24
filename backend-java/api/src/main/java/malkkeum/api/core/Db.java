package malkkeum.api.core;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.TimeZone;

/**
 * Postgres connections with the session settings rust: db.rs::connect gives every connection (statement and
 * idle-in-transaction timeouts) plus sqlx's startup parameter TimeZone=UTC. pgjdbc sends its own TimeZone startup
 * parameter from the JVM default zone, which beats {@code options -c TimeZone}, so {@link #useUtc} must run first.
 */
public final class Db {
    private static final long ACQUIRE_TIMEOUT_MS = 5_000;
    private static final String UTC = "UTC";

    private Db() {}

    /** A DATABASE_URL (postgres://user:pass@host:port/db?params) as a JDBC URL plus connection properties. */
    public record Target(String jdbcUrl, Properties props) {}

    public static Target target(String databaseUrl, Config.DbSettings s) {
        URI u;
        try {
            u = new URI(databaseUrl);
        } catch (URISyntaxException ex) {
            throw new IllegalArgumentException("DATABASE_URL is not a URL");
        }
        if (!"postgres".equals(u.getScheme()) && !"postgresql".equals(u.getScheme())) {
            throw new IllegalArgumentException("DATABASE_URL must start with postgres://");
        }
        String host = u.getHost() == null ? "localhost" : u.getHost();
        int port = u.getPort() < 0 ? 5432 : u.getPort();
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        String dbName = path.startsWith("/") ? decode(path.substring(1)) : decode(path);
        Properties p = new Properties();
        if (u.getRawUserInfo() != null) {
            String info = u.getRawUserInfo();
            int colon = info.indexOf(':');
            p.setProperty("user", decode(colon < 0 ? info : info.substring(0, colon)));
            if (colon >= 0) p.setProperty("password", decode(info.substring(colon + 1)));
        }
        if (u.getRawQuery() != null) {
            for (String kv : u.getRawQuery().split("&")) {
                int eq = kv.indexOf('=');
                if (eq > 0) p.setProperty(decode(kv.substring(0, eq)), decode(kv.substring(eq + 1)));
            }
        }
        p.setProperty("options", "-c statement_timeout=" + s.statementTimeoutMs()
                + " -c idle_in_transaction_session_timeout=" + s.idleTxTimeoutMs() + " -c TimeZone=UTC");
        p.setProperty("connectTimeout", String.valueOf(ACQUIRE_TIMEOUT_MS / 1000));
        String hostPart = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        return new Target("jdbc:postgresql://" + hostPart + ":" + port + "/" + dbName, p);
    }

    /** Migrations: one connection, no statement timeout, simple query protocol (each file is one Query message, as in sqlx). */
    public static Target migrationTarget(String databaseUrl, Config.DbSettings s) {
        Target t = target(databaseUrl, s.forMigrations());
        t.props().setProperty("preferQueryMode", "simple");
        return t;
    }

    /** The JVM default zone becomes the session TimeZone pgjdbc sends; call before the first connection. */
    public static void useUtc() { TimeZone.setDefault(TimeZone.getTimeZone(UTC)); }

    /** Refuses a session whose TimeZone is not UTC (date arithmetic in SQL assumes it, as under sqlx). */
    public static void requireUtc(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SHOW timezone")) {
            rs.next();
            String zone = rs.getString(1);
            if (!UTC.equals(zone)) throw new SQLException("database session timezone is " + zone + ", not " + UTC);
        }
    }

    private static String decode(String s) { return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8); }

    /** One plain connection (migrations, probes). */
    public static Connection connect(Target t) throws SQLException { return DriverManager.getConnection(t.jdbcUrl(), t.props()); }

    // shortcut: DB_SLOW_QUERY_MS slow-statement warnings are not logged yet; add a JDBC proxy/listener with the first SQL-heavy module.
    public static HikariDataSource pool(Target t, Config.DbSettings s) {
        HikariConfig c = new HikariConfig();
        c.setJdbcUrl(t.jdbcUrl());
        c.setDataSourceProperties(t.props());
        c.setMaximumPoolSize((int) Math.min(Integer.MAX_VALUE, s.maxConnections()));
        c.setMinimumIdle(0);
        c.setConnectionTimeout(ACQUIRE_TIMEOUT_MS);
        c.setPoolName("api");
        return new HikariDataSource(c);
    }
}
