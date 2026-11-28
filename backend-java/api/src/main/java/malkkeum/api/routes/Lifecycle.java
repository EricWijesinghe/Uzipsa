package malkkeum.api.routes;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import malkkeum.api.core.Http;
import malkkeum.api.migrate.SqlxMigrator;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Liveness and readiness probes. rust: lifecycle.rs::{live, ready, migrations_applied}. */
@RestController
public class Lifecycle {
    private static final long PROBE_TIMEOUT_MS = 2_000;
    /** Release version baked in at build (-PappVersion / APP_VERSION); `dev` for local builds. */
    public static final String APP_VERSION = versionFromManifest();

    private final JdbcClient db;
    private final long latestMigration;

    public Lifecycle(JdbcClient db) throws IOException {
        this.db = db;
        this.latestMigration = SqlxMigrator.embedded().stream().mapToLong(SqlxMigrator.Migration::version).max().orElse(Long.MIN_VALUE);
    }

    private static String versionFromManifest() {
        String v = Lifecycle.class.getPackage().getImplementationVersion();
        return v == null || v.isBlank() ? "dev" : v;
    }

    /** The process answers. Never touches the database, so a DB outage does not restart the container. */
    @GetMapping("/health")
    public ResponseEntity<byte[]> live() {
        return Http.json(200, Map.of("ok", true, "version", APP_VERSION));
    }

    /** The database answers and every shipped migration is applied. */
    @GetMapping("/ready")
    public ResponseEntity<byte[]> ready() {
        boolean dbOk;
        try {
            dbOk = CompletableFuture.supplyAsync(() -> db.sql("SELECT 1").query(Integer.class).single(), Thread::startVirtualThread)
                    .get(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS) == 1;
        } catch (Exception ex) {
            dbOk = false;
        }
        boolean migrated = dbOk && migrationsApplied();
        boolean ready = dbOk && migrated;
        return Http.json(ready ? 200 : 503, Map.of("ready", ready, "db", dbOk, "migrations", migrated));
    }

    private boolean migrationsApplied() {
        if (latestMigration == Long.MIN_VALUE) return true;
        try {
            Long applied = db.sql("SELECT MAX(version) FROM _sqlx_migrations WHERE success").query(Long.class).single();
            return applied != null && applied >= latestMigration;
        } catch (RuntimeException ex) {
            return false; // a missing bookkeeping table (never migrated) is a failed probe, not a crash
        }
    }
}
