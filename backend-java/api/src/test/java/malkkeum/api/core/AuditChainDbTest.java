package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Optional;
import malkkeum.api.TestDb;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The audit hash chain (migration 9076) on a migrated scratch database. */
class AuditChainDbTest {
    private static TestDb t;
    private static JdbcClient db;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("auditchain");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
    }

    @BeforeEach
    void clean() {
        TestDb.truncate(db, t.tx(), "audit_log");
        db.sql("DELETE FROM demo_rows").update();
    }

    private static long row(String action, String age) {
        return Sql.on(db, "INSERT INTO audit_log (actor_role, action, target, data, created_at) VALUES ('staff', $1, 'T', '{\"k\":1}'::jsonb, now() - $2::interval) RETURNING id",
                action, age).query(Long.class).single();
    }

    /** Runs {@code sql} with the append-only triggers off, the way an attacker owning the table could. */
    private static void tamper(String sql) {
        t.tx().executeWithoutResult(s -> {
            db.sql("SET LOCAL session_replication_role = replica").update();
            db.sql(sql).update();
        });
    }

    @Test
    void sealsOldRowsInIdOrderAndStopsAtTheFirstYoungRow() {
        long a = row("a", "1 hour");
        long b = row("b", "1 hour");
        long young = row("c", "0 seconds");
        row("d", "1 hour");
        assertEquals(2, AuditChain.seal(db));
        assertNull(Sql.on(db, "SELECT row_hash FROM audit_log WHERE id = $1", young).query(String.class).list().get(0), "a young row waits");
        assertNull(Sql.on(db, "SELECT prev_hash FROM audit_log WHERE id = $1", a).query(String.class).list().get(0), "the first row starts the chain");
        assertEquals(Sql.on(db, "SELECT row_hash FROM audit_log WHERE id = $1", a).query(String.class).single(),
                Sql.on(db, "SELECT prev_hash FROM audit_log WHERE id = $1", b).query(String.class).single());
        assertEquals(new AuditChain.Report(2, null, 0), AuditChain.verify(db));

        assertEquals(2, AuditChain.seal(db, "0 seconds"), "the rest seals once old enough");
        assertTrue(AuditChain.verify(db).intact());
        assertEquals(0, AuditChain.seal(db, "0 seconds"), "sealing again is a no-op");
    }

    @Test
    void anEditMadeWithTheTriggersOffBreaksTheChain() {
        row("a", "1 hour");
        long b = row("b", "1 hour");
        row("c", "1 hour");
        AuditChain.seal(db);
        tamper("UPDATE audit_log SET target = 'X' WHERE id = " + b);
        assertEquals(b, AuditChain.verify(db).brokenId());
    }

    @Test
    void aDeletedRowBreaksTheChainAtTheNextOne() {
        long a = row("a", "1 hour");
        long b = row("b", "1 hour");
        long c = row("c", "1 hour");
        AuditChain.seal(db);
        tamper("DELETE FROM audit_log WHERE id = " + b);
        assertEquals(c, AuditChain.verify(db).brokenId());
        tamper("DELETE FROM audit_log WHERE id = " + a);
        assertEquals(c, AuditChain.verify(db).brokenId(), "removing the head shows too");
    }

    @Test
    void aRowLandingBelowTheSealedTipCountsAsLate() {
        row("a", "1 hour");
        long gap = db.sql("SELECT nextval('audit_log_id_seq')").query(Long.class).single();
        row("b", "1 hour");
        AuditChain.seal(db);
        Sql.on(db, "INSERT INTO audit_log (id, actor_role, action, target, created_at) VALUES ($1, 'staff', 'late', 'T', now() - interval '1 hour')", gap)
                .update();
        assertEquals(new AuditChain.Report(2, null, 1), AuditChain.verify(db));
        assertFalse(AuditChain.verify(db).intact());
    }

    @Test
    void theGuardStillRefusesEditsAndLetsOnlyASealThrough() {
        long a = row("a", "1 hour");
        assertThrows(RuntimeException.class, () -> db.sql("UPDATE audit_log SET action = 'x' WHERE id = " + a).update());
        assertThrows(RuntimeException.class, () -> db.sql("UPDATE audit_log SET row_hash = 'h', action = 'x' WHERE id = " + a).update(),
                "a seal may not change the row");
        assertThrows(RuntimeException.class, () -> db.sql("DELETE FROM audit_log WHERE id = " + a).update());
        db.sql("UPDATE audit_log SET row_hash = 'h' WHERE id = " + a).update();
        assertThrows(RuntimeException.class, () -> db.sql("UPDATE audit_log SET row_hash = 'g' WHERE id = " + a).update(), "a sealed row stays sealed");
        assertEquals(a, AuditChain.verify(db).brokenId(), "a forged seal does not verify");
    }
    @Test
    void demoRowsAreNeverSealedSoClearingThemKeepsTheChain() {
        row("a", "1 hour");
        long demo = row("demo", "1 hour");
        Sql.on(db, "INSERT INTO demo_rows (tbl, row_key) VALUES ('audit_log', $1)", Long.toString(demo)).update();
        row("b", "1 hour");
        assertEquals(2, AuditChain.seal(db), "the demo row is skipped");
        assertTrue(AuditChain.verify(db).intact(), "an unsealed demo row is not late");
        // demo clear: triggers off, the listed rows deleted
        tamper("DELETE FROM audit_log WHERE id = " + demo);
        db.sql("DELETE FROM demo_rows").update();
        assertTrue(AuditChain.verify(db).intact());
    }

    @Test
    void nothingIsSealedWhileAnOlderWriteTransactionIsOpen() throws Exception {
        row("a", "1 hour");
        try (java.sql.Connection other = Db.connect(Db.target(t.url(), new Config.DbSettings(1, 0, 60_000, 500)));
             java.sql.Statement st = other.createStatement()) {
            other.setAutoCommit(false);
            st.execute("INSERT INTO demo_rows (tbl, row_key) VALUES ('probe', 'open-tx')"); // takes a transaction id
            Thread.sleep(20);
            assertEquals(0, AuditChain.seal(db, "0 seconds"), "its audit rows could still land below the tip");
            other.rollback();
        }
        assertEquals(1, AuditChain.seal(db, "0 seconds"));
    }
}
