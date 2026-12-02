package malkkeum.api.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import malkkeum.api.TestDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Db;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.BookingRow;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The import on a migrated scratch database, one synthetic fixture per source loaded into its own schema and read
 * over JDBC like the MySQL container: counts reconcile, a re-run changes nothing, a changed and a deleted source row
 * come through as an update and a tombstone, revert restores, and no import writes a text, push, case, payment,
 * points, settlement or payout row.
 */
class ImportDbTest {
    private static final Config.DbSettings ONE = new Config.DbSettings(1, 30_000, 60_000, 500);
    private static final UUID DEV = UUID.randomUUID();
    private static final String SHA = "ab".repeat(32);
    private static final String SERVICE = "import_test";
    private static final Long DODA = 1L;
    private static final Map<Integer, byte[]> KEYS = Transform.parseKeys("2=" + TransformTest.KEY_B64);
    private static final List<String> SIDE_EFFECTS = List.of("notification_outbox", "notifications", "alert_sends", "cases", "payments", "points_ledger",
            "settlements", "payouts");
    private static TestDb t;
    private static JdbcClient db;
    private static Importer importer;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("import");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
        importer = new Importer(db, t.tx());
    }

    @BeforeEach
    void clean() {
        TestDb.truncate(db, t.tx(), "import_log, import_rows, booking_aliases, import_stage_brain_rows, import_stage_cleanus_rows, import_stage_counselor_rows,"
                + " import_batches, message_archive, user_consents, " + String.join(", ", SIDE_EFFECTS) + ", booking_tags, tags, bookings, users");
        Sql.on(db, "INSERT INTO services (code, pricing) VALUES ($1, '{}'::jsonb) ON CONFLICT DO NOTHING", SERVICE).update();
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = ImportDbTest.class.getResourceAsStream("/import/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<String> statements(String sql) {
        String body = sql.lines().filter(l -> !l.startsWith("--")).reduce("", (a, b) -> a + b + "\n");
        return java.util.Arrays.stream(body.split(";\\s*\n")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /** A fresh schema holding the source's fixture, and a connection that sees only it. */
    private static Connection source(Source s) throws Exception {
        Connection c = Db.connect(Db.target(t.url(), ONE));
        String schema = "src_" + s.wire();
        try (Statement st = c.createStatement()) {
            st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            st.execute("CREATE SCHEMA " + schema);
        }
        c.setSchema(schema);
        String sql = resource(s.wire() + ".sql");
        Matcher m = Pattern.compile("@ENC:([^@]+)@").matcher(sql);
        sql = m.replaceAll(r -> TransformTest.encryptCleanus(r.group(1), TransformTest.KEY_B64, 2));
        try (Statement st = c.createStatement()) {
            for (String x : statements(sql)) st.execute(x);
        }
        return c;
    }

    private static void exec(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    /** Stage, dry run, approve and commit; returns the batch id and the dry-run view. */
    private record Run(UUID id, Map<String, Object> view) {}

    private static UUID stage(Source s, Connection src) { return importer.stage(s, src, null, SHA, s == Source.CLEANUS ? DODA : null, DEV); }

    private static Run importAll(Source s, Connection src, Map<Integer, byte[]> keys) {
        UUID id = stage(s, src);
        Map<String, Object> view = importer.dryRun(id, s == Source.COUNSELOR ? null : SERVICE, keys, DEV);
        importer.approve(id, (String) view.get("report_hash"), DEV);
        assertEquals("committed", importer.commit(id, keys, DEV).get("state"));
        return new Run(id, view);
    }

    private static long n(Object view, String... path) {
        String[] full = new String[path.length + 1];
        full[0] = "report";
        System.arraycopy(path, 0, full, 1, path.length);
        return (Long) Json.at(view, full);
    }

    private static long count(String sql, Object... args) { return Sql.on(db, sql, args).query(Long.class).single(); }

    private void assertNoSideEffects() {
        for (String table : SIDE_EFFECTS) assertEquals(0, count("SELECT count(*) FROM " + table), table + " must stay empty after an import");
    }

    @Test
    void brainReconcilesIsIdempotentDiffsAndReverts() throws Exception {
        try (Connection src = source(Source.BRAIN)) {
            Run first = importAll(Source.BRAIN, src, Map.of());
            Map<String, Object> v = first.view();
            assertEquals(5, n(v, "entities", "orders", "source_rows"));
            assertEquals(4, n(v, "entities", "orders", "new"));
            assertEquals(1, n(v, "entities", "orders", "dropped", "phone_invalid"));
            assertEquals(Boolean.TRUE, Json.at(v, "report", "entities", "orders", "balanced"));
            assertEquals(3, n(v, "users", "new"));
            assertEquals(1, n(v, "duplicates", "phones_with_several_orders"));
            assertEquals(200_000, n(v, "money_by_month", "2026-09", "quote"));
            assertEquals(300_000, n(v, "money_by_month", "2026-10", "paid"), "the cancelled order's kept deposit is not in paid");
            assertEquals(1, n(v, "money_by_month", "2026-10", "cancelled"));
            assertEquals(1, n(v, "flagged", "visit_date_defaulted_to_order_date"));
            assertEquals(4, n(v, "flagged", "brain_status_provisional"));
            List<?> tables = (List<?>) Json.at(v, "report", "tables");
            assertTrue(tables.contains(Json.obj("table", "users", "rows", 2L, "status", "pending_target", "target", "staff / pros(kind=crew) / team_members",
                    "staged", 2L)), tables.toString());
            assertTrue(tables.stream().anyMatch(x -> Json.obj("table", "ip_consultation_limits_weekly", "rows", 1L, "status", "dropped", "target", null,
                    "staged", 0L).equals(x)));
            assertNotNull(v.get("summary_ko"));

            assertEquals(4, count("SELECT count(*) FROM bookings WHERE channel = 'import' AND source_system = 'brain' AND payment_mode = 'offline' AND pre_v1"));
            assertEquals(3, count("SELECT count(*) FROM users"));
            assertEquals(4, count("SELECT count(*) FROM booking_aliases"));
            assertEquals(300_000, count("SELECT paid_amount FROM bookings b JOIN booking_aliases a ON a.booking_id = b.id WHERE a.alias = 'B-0001' AND b.status = 3"));
            assertEquals(0, count("SELECT count(*) FROM import_stage_brain_rows WHERE src_table = 'orders'"), "mapped rows leave staging at commit");
            assertEquals(2, count("SELECT count(*) FROM import_stage_brain_rows WHERE src_table = 'users'"), "pending-target rows stay for Phase 1-3");
            assertEquals(0, count("SELECT count(*) FROM import_stage_brain_rows WHERE (data -> 'hashed_password') IS NOT NULL"));
            assertNoSideEffects();

            UUID ib1 = Sql.on(db, "SELECT id FROM bookings WHERE number = 'IB-1'").query(UUID.class).single();
            UUID customer = Sql.on(db, "SELECT user_id FROM bookings WHERE id = $1", ib1).query(UUID.class).single();
            assertEquals(404, assertThrows(ApiError.class, () -> BookingRow.owned(db, customer, ib1)).status(),
                    "an imported booking is not the customer's to open or cancel while the old office runs it");

            Run again = importAll(Source.BRAIN, src, Map.of());
            assertEquals(4, n(again.view(), "entities", "orders", "unchanged"));
            assertEquals(0, n(again.view(), "entities", "orders", "new") + n(again.view(), "entities", "orders", "changed"));
            assertEquals(4, count("SELECT count(*) FROM bookings"));
            assertEquals(0, count("SELECT count(*) FROM import_log WHERE batch_id = $1", again.id()));

            exec(src, "UPDATE orders SET estimate_amount = 320000 WHERE id = 3");
            exec(src, "UPDATE orders SET counselor_notes = '바뀐 메모' WHERE id = 1");
            exec(src, "DELETE FROM orders WHERE id = 5");
            Sql.on(db, "UPDATE bookings SET status = -1, cancelled_at = clock_timestamp(), updated_at = clock_timestamp() WHERE id = $1", ib1).update();
            Run delta = importAll(Source.BRAIN, src, Map.of());
            assertEquals(1, n(delta.view(), "entities", "orders", "changed"));
            assertEquals(1, n(delta.view(), "entities", "orders", "dropped", "changed_in_app"));
            assertEquals(1, n(delta.view(), "entities", "orders", "tombstoned"));
            assertEquals(-1, count("SELECT status::bigint FROM bookings WHERE id = $1", ib1), "the app's cancel stands");
            assertEquals(320_000, count("SELECT estimate FROM bookings WHERE number = 'IB-3'"));
            assertEquals(1, count("SELECT count(*) FROM import_rows WHERE src_key = '5' AND tombstoned_at IS NOT NULL"));
            assertEquals(4, count("SELECT count(*) FROM bookings"), "a tombstone keeps the Uzipsa booking");

            ApiError order = assertThrows(ApiError.class, () -> importer.revert(first.id(), DEV));
            assertEquals("import_revert_newer_first", order.code());
            importer.revert(delta.id(), DEV);
            assertEquals(250_000, count("SELECT estimate FROM bookings WHERE number = 'IB-3'"));
            assertEquals(0, count("SELECT count(*) FROM import_rows WHERE tombstoned_at IS NOT NULL"));
            importer.revert(again.id(), DEV);
            Sql.on(db, "INSERT INTO user_consents (user_id, kind, version, granted) VALUES ($1, 'terms', 'v1', TRUE)", customer).update();
            importer.revert(first.id(), DEV);
            assertEquals(0, count("SELECT count(*) FROM bookings") + count("SELECT count(*) FROM booking_aliases") + count("SELECT count(*) FROM import_rows"));
            assertEquals(1, count("SELECT count(*) FROM users WHERE id = $1", customer), "a customer who signed up since keeps the account");
            assertEquals(1, count("SELECT count(*) FROM users"));
            assertEquals(1, count("SELECT count(*) FROM user_consents"));
            assertNoSideEffects();
        }
    }

    @Test
    void cleanusNeedsTheKeyDedupesByPhoneAndArchivesMessages() throws Exception {
        try (Connection brain = source(Source.BRAIN); Connection src = source(Source.CLEANUS)) {
            importAll(Source.BRAIN, brain, Map.of());

            assertEquals("cleanus_company_id_missing", assertThrows(ApiError.class, () -> importer.stage(Source.CLEANUS, src, null, SHA, null, DEV)).code());
            UUID noKey = stage(Source.CLEANUS, src);
            assertEquals(0, count("SELECT count(*) FROM import_stage_cleanus_rows WHERE data->>'order_id' IN ('3', '99') OR data->>'owner_company_id' = '2'"
                    + " AND data->>'executor_company_id' = '2'"), "no other company's order or message is staged");
            assertEquals(2, count("SELECT count(*) FROM import_stage_cleanus_rows WHERE batch_id = $1 AND src_table = 'order_status_histories'", noKey));
            assertEquals(0, count("SELECT count(*) FROM import_stage_cleanus_rows WHERE (data -> 'intake_token') IS NOT NULL"));
            assertEquals(0, count("SELECT count(*) FROM import_stage_cleanus_rows WHERE src_table = 'balance_requests' AND (data -> 'account_number') IS NOT NULL"),
                    "a balance request's account is never staged");
            Map<String, Object> v = importer.dryRun(noKey, SERVICE, Map.of(), DEV);
            assertEquals(3, n(v, "flagged", "phone_needs_key"));
            assertEquals(0, n(v, "entities", "orders", "new"));
            importer.approve(noKey, (String) v.get("report_hash"), DEV);
            ApiError changed = assertThrows(ApiError.class, () -> importer.commit(noKey, KEYS, DEV));
            assertEquals("import_report_changed", changed.code(), "a key at commit changes the plan, so the approved report no longer holds");

            Run run = importAll(Source.CLEANUS, src, KEYS);
            v = run.view();
            assertEquals(4, n(v, "entities", "orders", "source_rows"), "DODA's orders only");
            assertEquals(2, n(v, "entities", "orders", "new"));
            assertEquals(1, n(v, "entities", "orders", "dropped", "subcontract_q3"));
            assertEquals(1, n(v, "entities", "orders", "dropped", "phone_undecryptable"));
            assertEquals(2, n(v, "entities", "order_message_logs", "new"));
            assertEquals(1, n(v, "entities", "order_message_logs", "dropped", "order_not_imported"));
            assertEquals(Boolean.TRUE, Json.at(v, "report", "entities", "order_message_logs", "balanced"));
            assertEquals(0, n(v, "orphans", "order_message_logs"));
            assertEquals(1, n(v, "users", "existing"), "the brain customer with the same phone is reused");
            assertEquals(1, n(v, "users", "new"));
            assertEquals(4, count("SELECT count(*) FROM users"));
            assertEquals(420_000, count("SELECT paid_amount FROM bookings WHERE number = 'IC-1' AND status = 3 AND balance_paid AND completed_at IS NOT NULL"));
            assertEquals(2, count("SELECT count(*) FROM bookings b JOIN users u ON u.id = b.user_id WHERE u.phone = '01000001111' AND b.source_system = 'brain'"));
            assertEquals(1, count("SELECT count(*) FROM bookings b JOIN users u ON u.id = b.user_id WHERE u.phone = '01000001111' AND b.source_system = 'cleanus'"));
            assertEquals(2, count("SELECT count(*) FROM message_archive WHERE source = 'cleanus' AND booking_id IS NOT NULL"));
            assertEquals(1, count("SELECT count(*) FROM message_archive WHERE phone_masked = '010****1111'"));
            assertEquals(2, count("SELECT count(*) FROM booking_aliases WHERE alias IN ('11-AAA', '00000000-0000-4000-8000-000000000001')"));
            assertCleanusColumnsPrivacyAndTags(v);
            assertNoSideEffects();

            Run again = importAll(Source.CLEANUS, src, KEYS);
            assertEquals(2, n(again.view(), "entities", "order_message_logs", "unchanged"));
            assertEquals(2, count("SELECT count(*) FROM message_archive"));
            assertEquals(2, n(again.view(), "entities", "company_tag_values", "unchanged"));

            importer.revert(again.id(), DEV);
            importer.revert(run.id(), DEV);
            assertEquals(0, count("SELECT count(*) FROM message_archive") + count("SELECT count(*) FROM bookings WHERE source_system = 'cleanus'"));
            assertEquals(0, count("SELECT count(*) FROM tags") + count("SELECT count(*) FROM booking_tags"), "the revert takes the imported tags too");
            assertEquals(3, count("SELECT count(*) FROM users"), "the brain customers stay; only the one CLEANUS created goes");
        }
    }

    /** M7.3: the booking columns the first import left out, account digits cut to 4, and two-level tags. */
    private static void assertCleanusColumnsPrivacyAndTags(Map<String, Object> v) {
        assertEquals(1, count("""
                SELECT count(*) FROM bookings WHERE number = 'IC-1' AND time_slot = 'morning' AND stage IS NULL AND balance_collect = 'office'
                   AND depositor_name = '시험입금' AND legal_dong_code = '1111010100' AND area_pyeong = 32 AND extra_amount = 20000
                   AND intake_submitted_at = '2026-10-02 09:00:00+09' AND balance_requested_at = '2026-10-20 17:30:00+09'
                   AND contract_agreed_at = '2026-10-02 09:00:00+09' AND contract_snapshot -> 'contract' ->> 'title' = '시험 계약서'"""));
        assertEquals(1, count("SELECT count(*) FROM bookings WHERE number = 'IC-2' AND time_slot = 'between' AND start_hour = 9 AND stage = 'deposit_guided'"),
                "BETWEEN maps instead of failing the dry run");
        assertEquals(0, count("SELECT count(*) FROM message_archive WHERE body ~ '999-?111111' OR (account_snapshot -> 'account_number') IS NOT NULL"));
        assertEquals(2, count("SELECT count(*) FROM message_archive WHERE account_snapshot ->> 'account_last4' = '3333' AND body LIKE '%3333%'"));
        assertEquals(1, count("SELECT count(*) FROM message_archive WHERE account_snapshot ->> 'kind' = 'bank_guide'"));
        assertEquals(1, count("SELECT count(*) FROM message_archive WHERE account_snapshot ->> 'kind' = 'deposit_guide'"));
        assertEquals(3, n(v, "entities", "company_tag_values", "source_rows"), "DODA's tag values only");
        assertEquals(2, n(v, "entities", "company_tag_values", "new"));
        assertEquals(1, n(v, "entities", "company_tag_values", "dropped", "same_name_in_group"));
        assertEquals(Boolean.TRUE, Json.at(v, "report", "entities", "company_tag_values", "balanced"));
        assertEquals(Boolean.FALSE, Json.at(v, "report", "decisions", "d1_import_soft_deleted_orders"));
        assertEquals(1, count("""
                SELECT count(*) FROM tags WHERE tag_group = '브랜드' AND name = '시험브랜드' AND color = '#007AFF' AND representative AND NOT multi
                   AND active AND visible_roles = '{admin,staff,team_leader}' AND sort = 1002"""));
        assertEquals(1, count("SELECT count(*) FROM tags WHERE tag_group = '청소종류' AND name = '입주' AND NOT active AND visible_customer"));
        assertEquals(2, count("SELECT count(*) FROM booking_tags bt JOIN bookings b ON b.id = bt.booking_id WHERE b.number = 'IC-1'"),
                "the deleted value's order carries the live value of the same name");
    }

    @Test
    void counselorStagesPendingTablesOnly() throws Exception {
        try (Connection src = source(Source.COUNSELOR)) {
            UUID id = stage(Source.COUNSELOR, src);
            assertEquals(3, count("SELECT count(*) FROM import_stage_counselor_rows WHERE batch_id = $1", id));
            Map<String, Object> v = importer.dryRun(id, null, Map.of(), DEV);
            assertTrue(((List<?>) Json.at(v, "report", "blocking")).isEmpty());
            assertTrue(((Map<?, ?>) Json.at(v, "report", "entities")).isEmpty());
            List<?> tables = (List<?>) Json.at(v, "report", "tables");
            assertTrue(tables.contains(Json.obj("table", "calls", "rows", 2L, "status", "pending_target", "target", "calls", "staged", 2L)), tables.toString());
            assertTrue(tables.contains(Json.obj("table", "call_memos", "rows", 1L, "status", "pending_target", "target", "call_memo_revisions", "staged", 1L)));
            assertTrue(tables.stream().anyMatch(x -> "dropped".equals(Json.at(x, "status")) && "conversion_state".equals(Json.at(x, "table"))));
            importer.approve(id, (String) v.get("report_hash"), DEV);
            importer.commit(id, Map.of(), DEV);
            assertEquals(3, count("SELECT count(*) FROM import_stage_counselor_rows WHERE batch_id = $1", id), "pending-target rows stay staged");
            Run again = importAll(Source.COUNSELOR, src, Map.of());
            assertEquals(v.get("report_hash"), again.view().get("report_hash"), "the same dump gives the same report");
            assertEquals("reverted", importer.revert(again.id(), DEV).get("state"));
            assertEquals(0, count("SELECT count(*) FROM users") + count("SELECT count(*) FROM bookings"));
            assertNoSideEffects();
        }
    }

    @Test
    void approvalNeedsTheExactHashAndNoBlockers() throws Exception {
        try (Connection src = source(Source.BRAIN)) {
            UUID id = stage(Source.BRAIN, src);
            Map<String, Object> v = importer.dryRun(id, "no_such_service", Map.of(), DEV);
            assertEquals(List.of("service_code_unknown"), Json.at(v, "report", "blocking"));
            assertEquals("import_report_blocked", assertThrows(ApiError.class, () -> importer.approve(id, (String) v.get("report_hash"), DEV)).code());
            Map<String, Object> ok = importer.dryRun(id, SERVICE, Map.of(), DEV);
            assertEquals("import_report_hash_mismatch", assertThrows(ApiError.class, () -> importer.approve(id, "00".repeat(32), DEV)).code());
            assertEquals("import_not_approved", assertThrows(ApiError.class, () -> importer.commit(id, Map.of(), DEV)).code());
            importer.approve(id, (String) ok.get("report_hash"), DEV);
            UUID next = stage(Source.BRAIN, src);
            assertEquals("superseded", importer.view(id).get("state"), "a newer dump of the same source closes the open batch");
            assertEquals("import_not_approved", assertThrows(ApiError.class, () -> importer.commit(id, Map.of(), DEV)).code());
            assertEquals("staged", importer.view(next).get("state"));
        }
    }

    @Test
    void aDumpWithoutTheMappedTablesCannotBeApproved() throws Exception {
        try (Connection wrong = source(Source.COUNSELOR)) {
            UUID id = stage(Source.BRAIN, wrong);
            Map<String, Object> v = importer.dryRun(id, SERVICE, Map.of(), DEV);
            assertEquals(List.of("mapped_table_missing:orders"), Json.at(v, "report", "blocking"));
            assertEquals("import_report_blocked", assertThrows(ApiError.class, () -> importer.approve(id, (String) v.get("report_hash"), DEV)).code());
        }
    }
}
