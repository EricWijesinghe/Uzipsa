package malkkeum.api.backup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Optional;
import malkkeum.api.TestDb;
import malkkeum.api.core.AuditChain;
import malkkeum.api.core.Sql;
import malkkeum.api.ops.OpsAlerts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The daily audit chain check (no offsite storage set up here; the upload itself goes through S3.putFile). */
class AuditExportDbTest {
    private static TestDb t;
    private static JdbcClient db;
    private static final byte[] KEY = new byte[32];

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("auditexport");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
    }

    @BeforeEach
    void clean() {
        TestDb.truncate(db, t.tx(), "audit_log, ops_failures, ops_health");
        db.sql("DELETE FROM settings WHERE key = 'audit_export'").update();
    }

    private static long row() {
        return db.sql("INSERT INTO audit_log (actor_role, action, target, created_at) VALUES ('staff', 'x', 'T', now() - interval '1 hour') RETURNING id")
                .query(Long.class).single();
    }

    private static List<String> alerts() { return OpsAlerts.auditFindings(db).stream().map(OpsAlerts.Finding::rule).toList(); }

    @Test
    void anIntactChainIsCheckedOnceADay() throws Exception {
        row();
        AuditChain.seal(db);
        AuditExport.daily(db, Optional.empty(), KEY);
        assertNotNull(Sql.on(db, "SELECT last_ok_at FROM ops_health WHERE integration = $1", AuditExport.CHAIN).query(Object.class).single());
        assertEquals(List.of(), alerts());
        db.sql("DELETE FROM ops_health").update();
        AuditExport.daily(db, Optional.empty(), KEY);
        assertEquals(0L, db.sql("SELECT count(*) FROM ops_health").query(Long.class).single(), "the second call the same day does nothing");
    }

    @Test
    void aRewrittenRowRaisesTheOwnerAlert() throws Exception {
        long a = row();
        row();
        AuditChain.seal(db);
        t.tx().executeWithoutResult(s -> {
            db.sql("SET LOCAL session_replication_role = replica").update();
            Sql.on(db, "UPDATE audit_log SET target = 'X' WHERE id = $1", a).update();
        });
        AuditExport.daily(db, Optional.empty(), KEY);
        assertEquals(List.of("audit_chain_broken"), alerts());
    }
}
