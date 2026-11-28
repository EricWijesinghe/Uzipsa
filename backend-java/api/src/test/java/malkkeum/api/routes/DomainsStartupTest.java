package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import org.junit.jupiter.api.Test;

/** domains.rs::startup, read half: the stored former domains join the origin list CORS and link signing read. */
class DomainsStartupTest {
    private static final Config.DbSettings SETTINGS = new Config.DbSettings(4, 30_000, 60_000, 500);

    private static Config cfg(String base) throws Config.ConfigError {
        return Config.from(Map.of("DATABASE_URL", "postgres://u:p@localhost:5433/x", "JWT_SECRET", "x".repeat(32), "DATA_KEY", "07".repeat(32),
                "PUBLIC_BASE_URL", base, "ALLOWED_ORIGINS", "https://shop.example.com,https://old.example.com", "HOST_JOBS_DIR", "./no-such-jobs-dir")::get);
    }

    @Test
    void formerDomainsBecomeAllowedOriginsOnce() throws Exception {
        Optional<TestDb> o = TestDb.open("domains");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        TestDb t = o.get();
        t.db().sql("DELETE FROM settings WHERE key = 'domains'").update();
        try (Connection c = Db.connect(Db.target(t.url(), SETTINGS))) {
            Config plain = cfg("https://shop.example.com");
            assertEquals(plain.allowedOrigins(), Domains.withFormerOrigins(plain, c).allowedOrigins(), "no row, no former domains");
            t.db().sql("INSERT INTO settings (key, value) VALUES ('domains', CAST(? AS jsonb)) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value")
                    .param("{\"current\":\"shop.example.com\",\"aliases\":[{\"host\":\"old.example.com\",\"since\":\"2026-01-01T00:00:00Z\"},"
                            + "{\"host\":\"older.example.com\",\"since\":\"2026-01-01T00:00:00Z\"}]}")
                    .update();
            assertEquals(List.of("https://shop.example.com", "https://old.example.com", "https://older.example.com"),
                    Domains.withFormerOrigins(plain, c).allowedOrigins());
            Config moved = cfg("https://new.example.com");
            assertEquals(List.of("https://shop.example.com", "https://old.example.com", "https://older.example.com"),
                    Domains.withFormerOrigins(moved, c).allowedOrigins(), "after a move the old current is a former domain too");
            Config dev = cfg("http://127.0.0.1:8080");
            assertEquals(dev.allowedOrigins(), Domains.withFormerOrigins(dev, c).allowedOrigins(), "a dev address has none");
        } finally {
            t.db().sql("DELETE FROM settings WHERE key = 'domains'").update();
        }
    }
}
