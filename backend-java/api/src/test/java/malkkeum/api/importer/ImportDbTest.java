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
import malkkeum.api.security.Codec;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The import on a migrated scratch database, one synthetic fixture per source loaded into its own schema and read
 * over JDBC like the MySQL container: counts reconcile, a re-run changes nothing, a changed and a deleted source row
 * come through as an update and a tombstone, revert restores, and no import writes a text, push, case, payment,
 * points, settlement or payout row. The counselor fixture checks the call desk and price rows too (M7.2).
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
    /** The call desk tables the counselor import writes (price_adjustments are fixed rows, reset instead). */
    private static final String DESK = "call_recordings, call_memo_revisions, call_memos, call_rings, calls, virtual_numbers, desk_phones, price_tiers,"
            + " price_matrix, call_quick_tags, brands, inflow_sources, region_dongs, regions, staff";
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
                + " import_batches, message_archive, user_consents, import_photo_index, import_wallet_statements, price_addons, "
                + String.join(", ", SIDE_EFFECTS) + ", booking_tags, tags, import_files, pro_aliases,"
                + " bookings, contracts, pros, users, " + DESK);
        Sql.on(db, "UPDATE price_adjustments SET multiplier = 1.150 WHERE kind = 'condition' AND code = 'occupied'").update();
        Sql.on(db, "UPDATE price_adjustments SET multiplier = 1.050 WHERE kind = 'housing' AND code = 'villa'").update();
        Features.set(db, Features.IMPORT_COUNSELOR, false);
        Features.set(db, Features.IMPORT_BRAIN, true);
        Features.set(db, Features.IMPORT_CLEANUS, false);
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
            assertEquals(1, n(v, "flagged", "brain_never_filled"));
            List<?> tables = (List<?>) Json.at(v, "report", "tables");
            assertTrue(tables.contains(Json.obj("table", "users", "rows", 3L, "status", "pending_target", "target", "staff / pros(kind=crew) / team_members",
                    "staged", 3L)), tables.toString());
            assertTrue(tables.stream().anyMatch(x -> Json.obj("table", "ip_consultation_limits_weekly", "rows", 1L, "status", "dropped", "target",
                    "b4: spam limits keyed by visitor address", "staged", 0L).equals(x)));
            assertBrainPricesWalletsPhotos(v, first.id());
            assertNotNull(v.get("summary_ko"));

            assertEquals(4, count("SELECT count(*) FROM bookings WHERE channel = 'import' AND source_system = 'brain' AND payment_mode = 'offline' AND pre_v1"));
            assertEquals(3, count("SELECT count(*) FROM users"));
            assertEquals(4, count("SELECT count(*) FROM booking_aliases"));
            assertEquals(300_000, count("SELECT paid_amount FROM bookings b JOIN booking_aliases a ON a.booking_id = b.id WHERE a.alias = 'B-0001' AND b.status = 3"));
            assertEquals(0, count("SELECT count(*) FROM import_stage_brain_rows WHERE src_table = 'orders'"), "mapped rows leave staging at commit");
            assertEquals(3, count("SELECT count(*) FROM import_stage_brain_rows WHERE src_table = 'users'"), "pending-target rows stay for Phase 1-3");
            assertEquals(0, count("SELECT count(*) FROM import_stage_brain_rows WHERE (data -> 'hashed_password') IS NOT NULL"));
            assertEquals(0, count("SELECT count(*) FROM import_stage_brain_rows WHERE (data -> 'account_number') IS NOT NULL"), "no bank account is staged");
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
            exec(src, "UPDATE pricing_policies SET price_per_area = 13500 WHERE id = 3");
            Sql.on(db, "UPDATE bookings SET status = -1, cancelled_at = clock_timestamp(), updated_at = clock_timestamp() WHERE id = $1", ib1).update();
            Run delta = importAll(Source.BRAIN, src, Map.of());
            assertEquals(1, n(delta.view(), "entities", "orders", "changed"));
            assertEquals(1, n(delta.view(), "entities", "orders", "dropped", "changed_in_app"));
            assertEquals(1, n(delta.view(), "entities", "orders", "tombstoned"));
            assertEquals(-1, count("SELECT status::bigint FROM bookings WHERE id = $1", ib1), "the app's cancel stands");
            assertEquals(320_000, count("SELECT estimate FROM bookings WHERE number = 'IB-3'"));
            assertEquals(1, count("SELECT count(*) FROM import_rows WHERE src_key = '5' AND tombstoned_at IS NOT NULL"));
            assertEquals(4, count("SELECT count(*) FROM bookings"), "a tombstone keeps the Uzipsa booking");
            assertEquals(1, n(delta.view(), "entities", BrainImport.PRICES, "changed"));
            assertEquals(1, count("SELECT count(*) FROM price_tiers WHERE multiplier = 0.900000"));

            ApiError order = assertThrows(ApiError.class, () -> importer.revert(first.id(), DEV));
            assertEquals("import_revert_newer_first", order.code());
            importer.revert(delta.id(), DEV);
            assertEquals(250_000, count("SELECT estimate FROM bookings WHERE number = 'IB-3'"));
            assertEquals(1, count("SELECT count(*) FROM price_tiers WHERE multiplier = 0.866667"), "the revert puts the old bands back");
            assertEquals(0, count("SELECT count(*) FROM import_rows WHERE tombstoned_at IS NOT NULL"));
            importer.revert(again.id(), DEV);
            assertEquals("import_revert_edited", assertThrows(ApiError.class, () -> importer.revert(first.id(), DEV)).code(),
                    "the office cancelled IB-1 after the first import: the revert would delete that edit");
            Sql.on(db, "UPDATE bookings b SET (status, cancelled_at) = (SELECT r.status, r.cancelled_at FROM jsonb_populate_record(NULL::bookings, l.after) r)"
                    + " FROM import_log l WHERE l.batch_id = $1 AND l.dst_id = b.id::text AND b.id = $2", first.id(), ib1).update();
            Sql.on(db, "INSERT INTO user_consents (user_id, kind, version, granted) VALUES ($1, 'terms', 'v1', TRUE)", customer).update();
            importer.revert(first.id(), DEV);
            assertEquals(0, count("SELECT count(*) FROM bookings") + count("SELECT count(*) FROM booking_aliases") + count("SELECT count(*) FROM import_rows"));
            assertEquals(0, count("SELECT count(*) FROM price_matrix") + count("SELECT count(*) FROM price_tiers") + count("SELECT count(*) FROM price_addons")
                    + count("SELECT count(*) FROM regions") + count("SELECT count(*) FROM import_wallet_statements") + count("SELECT count(*) FROM import_photo_index"));
            assertEquals(1, count("SELECT count(*) FROM users WHERE id = $1", customer), "a customer who signed up since keeps the account");
            assertEquals(1, count("SELECT count(*) FROM users"));
            assertEquals(1, count("SELECT count(*) FROM user_consents"));
            assertNoSideEffects();
        }
    }

    /** brain's prices, estimate options, wallets' closing statement and Drive photo index after the first import. */
    private static void assertBrainPricesWalletsPhotos(Map<String, Object> v, UUID batch) {
        assertEquals(3, n(v, "entities", BrainImport.PRICES, "new"), "one row per region x service");
        assertEquals(Boolean.TRUE, Json.at(v, "report", "entities", BrainImport.PRICES, "balanced"));
        assertEquals(2, n(v, "entities", "regions", "new"));
        assertEquals(2, n(v, "entities", "additional_options", "new"));
        assertEquals(1, n(v, "entities", "additional_options", "dropped", "name_blank"));
        assertEquals(2, n(v, "entities", "wallets", "new"));
        assertEquals(2, n(v, "entities", "drive_files", "new"));
        assertEquals(1, n(v, "entities", "drive_files", "dropped", "not_before_after"));
        assertEquals(1, n(v, "entities", "drive_files", "dropped", "folder_unmatched"));
        assertEquals(1, n(v, "flagged", "price_lowest_band_starts_above_zero"));
        assertEquals(2, n(v, "wallets", "wallets"));
        assertEquals(1, n(v, "wallets", "open"));
        assertEquals(100_000, n(v, "wallets", "balance_total"));
        assertEquals(1, n(v, "wallets", "ledger_mismatches"));
        assertEquals(20_000, n(v, "wallets", "pending_amount"));
        assertEquals(1, n(v, "wallets", "rejected_not_refunded"));
        assertEquals(0, n(v, "wallets", "paid_out"));
        assertEquals(1, n(v, "flagged", "wallet_balance_open"));
        assertEquals(1, n(v, "flagged", "wallet_ledger_mismatch"));
        assertEquals(1, n(v, "settlements_by_leader", "L1", "paid"));
        assertEquals(Boolean.FALSE, Json.at(v, "report", "decisions", "b_d6_wallet_payout"));

        assertEquals(15_000, count("SELECT price_per_pyeong FROM price_matrix WHERE region_code = 'brain-1' AND service = 'move_in' AND brand_id IS NULL"));
        assertEquals(3, count("SELECT count(*) FROM price_tiers t JOIN price_matrix m ON m.id = t.matrix_id WHERE m.region_code = 'brain-1' AND m.service = 'move_in'"));
        assertEquals(1, count("SELECT count(*) FROM price_tiers t JOIN price_matrix m ON m.id = t.matrix_id WHERE m.service = 'move_in' AND m.region_code = 'brain-1'"
                + " AND t.max_pyeong = 29 AND t.multiplier = 0.933333"));
        assertEquals(1, count("SELECT count(*) FROM price_tiers t JOIN price_matrix m ON m.id = t.matrix_id WHERE m.service = 'move_in' AND m.region_code = 'brain-1'"
                + " AND t.max_pyeong IS NULL AND t.multiplier = 0.866667"));
        assertEquals(20_000, count("SELECT price_per_pyeong FROM price_matrix WHERE service = 'move_in_villa'"));
        assertEquals(1, count("SELECT count(*) FROM price_matrix WHERE region_code = 'brain-2'"));
        assertEquals(1, count("SELECT count(*) FROM regions WHERE code = 'brain-1' AND name = '시험구'"));
        assertEquals(1, count("SELECT count(*) FROM price_addons WHERE code = 'brain_opt_3' AND NOT active AND price = 50000"));
        assertEquals(1, count("SELECT count(*) FROM import_wallet_statements WHERE brain_user_id = 'W1' AND balance = 100000 AND NOT closed AND pending_requests = 1"
                + " AND worker_name = '작업자시험' AND NOT mismatch"));
        assertEquals(1, count("SELECT count(*) FROM import_wallet_statements WHERE brain_user_id = 'W2' AND mismatch AND ledger_balance = 10000 AND rejected_amount = 50000"));
        assertEquals(2, count("SELECT count(*) FROM import_photo_index p JOIN bookings b ON b.id = p.booking_id WHERE b.number = 'IB-1'"
                + " AND p.keep_until = DATE '2029-10-05'"));
        assertEquals(1, count("SELECT count(*) FROM import_photo_index WHERE kind = 'after' AND drive_file_id = 'fileA2'"));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'import.wallet_closeout' AND target = $1", batch.toString()));
    }

    @Test
    void brainKeepsJoinedRegionSettingsAndPutsNoPhotoOnAGoneBooking() throws Exception {
        try (Connection src = source(Source.BRAIN)) {
            Sql.on(db, "INSERT INTO regions (code, name, sort, active) VALUES ('test-east', '시험동', 7, false)").update();
            importAll(Source.BRAIN, src, Map.of());
            assertEquals(1, count("SELECT count(*) FROM regions WHERE code = 'test-east' AND sort = 7 AND NOT active"), "a joined region keeps its order and off");
            assertEquals(0, count("SELECT count(*) FROM regions WHERE code = 'brain-2'"));

            Sql.on(db, "DELETE FROM bookings WHERE number = 'IB-3'").update();
            exec(src, "INSERT INTO drive_files VALUES ('fileC1', '20261102_시험시_시험로_1', 'before', 'c1.jpg', 'image/jpeg', '2026-11-02 01:00:00')");
            Run next = importAll(Source.BRAIN, src, Map.of());
            assertEquals(2, n(next.view(), "entities", "drive_files", "dropped", "folder_unmatched"), "a booking deleted in Uzipsa gets no photos");
            assertEquals(0, count("SELECT count(*) FROM import_photo_index WHERE drive_file_id = 'fileC1'"));
        }
    }

    @Test
    void brainCommitWaitsForItsSwitchAndPaidDeletionsBlock() throws Exception {
        try (Connection src = source(Source.BRAIN)) {
            Features.set(db, Features.IMPORT_BRAIN, false);
            UUID id = stage(Source.BRAIN, src);
            Map<String, Object> v = importer.dryRun(id, SERVICE, Map.of(), DEV);
            importer.approve(id, (String) v.get("report_hash"), DEV);
            assertEquals("import_switched_off", assertThrows(ApiError.class, () -> importer.commit(id, Map.of(), DEV)).code());
            assertEquals(0, count("SELECT count(*) FROM bookings") + count("SELECT count(*) FROM price_matrix"));

            exec(src, "UPDATE orders SET deleted_at = '2026-10-20 09:00:00' WHERE id = 1");
            exec(src, "INSERT INTO pricing_policies VALUES (7, 2, 1, 2, 0, 10, 20000)");
            exec(src, "INSERT INTO pricing_policies VALUES (8, 2, 1, 2, 12, 30, 19000)");
            exec(src, "DROP TABLE drive_files");
            UUID next = stage(Source.BRAIN, src);
            Map<String, Object> bad = importer.dryRun(next, SERVICE, Map.of(), DEV);
            assertEquals(1, n(bad, "unmapped", "brain_flags:deleted_but_settled"));
            assertEquals(1, n(bad, "unmapped", "price_bands_gap"));
            assertEquals(1, n(bad, "flagged", "drive_listing_missing"), "the import goes on without the Drive listing");
            assertEquals(List.of("unmapped_values"), Json.at(bad, "report", "blocking"));
        }
    }

    @Test
    void cleanusNeedsTheKeyDedupesByPhoneAndArchivesMessages() throws Exception {
        try (Connection brain = source(Source.BRAIN); Connection src = source(Source.CLEANUS)) {
            importAll(Source.BRAIN, brain, Map.of());
            Sql.on(db, "INSERT INTO pros (phone, name) VALUES ('01000003333', '시험파트너')").update();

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
            assertTrue(((List<?>) Json.at(v, "report", "blocking")).contains(Planner.CLEANUS_KEY_BLOCK), "a run without the key imports nothing: never approvable");
            String noKeyHash = (String) v.get("report_hash");
            assertEquals("import_report_blocked", assertThrows(ApiError.class, () -> importer.approve(noKey, noKeyHash, DEV)).code());
            Map<String, Object> wrong = importer.dryRun(noKey, SERVICE, Transform.parseKeys("2=" + Codec.b64(Codec.sha256(Codec.utf8("not the key")))), DEV);
            assertTrue(((List<?>) Json.at(wrong, "report", "blocking")).contains(Planner.CLEANUS_KEY_BLOCK), "a key that opens no phone is as bad as none");
            Map<String, Object> keyed = importer.dryRun(noKey, SERVICE, KEYS, DEV);
            importer.approve(noKey, (String) keyed.get("report_hash"), DEV);
            assertEquals("import_switched_off", assertThrows(ApiError.class, () -> importer.commit(noKey, KEYS, DEV)).code(),
                    "the owner signs the report before the developer lets a CLEANUS commit through");
            Features.set(db, Features.IMPORT_CLEANUS, true);
            assertEquals(0, count("SELECT count(*) FROM import_stage_cleanus_rows WHERE (data -> 'password_hash') IS NOT NULL OR (data -> 'phone_hash') IS NOT NULL"
                    + " OR src_table = 'user_auths'"), "no credential or CLEANUS hash is staged");
            assertEquals(0, count("SELECT count(*) FROM import_stage_cleanus_rows WHERE src_table IN ('company_members', 'users', 'contracts', 'files')"
                    + " AND data::text LIKE '%남의%' OR data->>'storage_key' = 'contracts/other-company.pdf'"), "no other company's member, contract or file");
            assertEquals(2, n(v, "flagged", "leader_phone_needs_key"));
            ApiError changed = assertThrows(ApiError.class, () -> importer.commit(noKey, Map.of(), DEV));
            assertEquals("import_report_changed", changed.code(), "a commit without the key changes the plan, so the approved report no longer holds");

            Run run = importAll(Source.CLEANUS, src, KEYS);
            v = run.view();
            assertEquals(5, n(v, "entities", "orders", "source_rows"), "DODA's orders only");
            assertEquals(2, n(v, "entities", "orders", "new"));
            assertEquals(1, n(v, "entities", "orders", "dropped", "subcontract_q3"));
            assertEquals(1, n(v, "entities", "orders", "dropped", "subcontract_in_flight"));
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
            assertCleanusPeopleContractsAndSigns(v);
            assertNoSideEffects();

            Run again = importAll(Source.CLEANUS, src, KEYS);
            assertEquals(1, n(again.view(), "entities", "company_members", "unchanged"));
            assertEquals(1, n(again.view(), "entities", "order_inspection_signs", "unchanged"));
            assertEquals(1, n(again.view(), "entities", "contracts", "unchanged"));
            assertEquals(2, count("SELECT count(*) FROM pros"), "a re-run adds no leader");
            assertEquals(2, count("SELECT count(*) FROM import_files"), "a re-run adds no file row");
            assertEquals(2, n(again.view(), "entities", "order_message_logs", "unchanged"));
            assertEquals(2, count("SELECT count(*) FROM message_archive"));
            assertEquals(2, n(again.view(), "entities", "company_tag_values", "unchanged"));

            try (Statement st = src.createStatement()) {
                st.executeUpdate("UPDATE company_members SET status = 'CLOSED' WHERE id = 1");
            }
            Run left = importAll(Source.CLEANUS, src, KEYS);
            assertEquals(1, n(left.view(), "flagged", "leaders_gone_from_cleanus_suspended"));
            assertEquals(1, count("SELECT count(*) FROM pros WHERE phone = '01000002222' AND status = 'suspended'"),
                    "a leader who left CLEANUS after the import loses the team app");
            assertEquals(1, count("SELECT count(*) FROM bookings WHERE number = 'IC-1' AND pro_id IS NULL"));
            importer.revert(left.id(), DEV);
            assertEquals(1, count("SELECT count(*) FROM pros WHERE phone = '01000002222' AND status = 'verified'"), "the revert lets the leader back in");

            importer.revert(again.id(), DEV);
            importer.revert(run.id(), DEV);
            assertEquals(0, count("SELECT count(*) FROM message_archive") + count("SELECT count(*) FROM bookings WHERE source_system = 'cleanus'"));
            assertEquals(0, count("SELECT count(*) FROM tags") + count("SELECT count(*) FROM booking_tags"), "the revert takes the imported tags too");
            assertEquals(0, count("SELECT count(*) FROM pros WHERE kind = 'crew'") + count("SELECT count(*) FROM pro_aliases") + count("SELECT count(*) FROM contracts")
                    + count("SELECT count(*) FROM import_files") + count("SELECT count(*) FROM brands"), "the revert takes the leaders, contracts, file list and brand");
            assertEquals(1, count("SELECT count(*) FROM pros WHERE phone = '01000003333' AND kind = 'partner'"), "the partner who was there before stays");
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

    /** M7.3 leftovers: the leader as a crew pro, brand, contract and leader on the booking, the sign indexed by its R2 key. */
    private static void assertCleanusPeopleContractsAndSigns(Map<String, Object> v) {
        assertEquals(4, n(v, "entities", "company_members", "source_rows"), "DODA's members only");
        assertEquals(1, n(v, "entities", "company_members", "new"));
        assertEquals(1, n(v, "entities", "company_members", "dropped", "office_member_invite_by_hand"));
        assertEquals(1, n(v, "entities", "company_members", "dropped", "member_closed"));
        assertEquals(1, n(v, "entities", "company_members", "dropped", "phone_used_by_another_pro"));
        assertEquals(Boolean.TRUE, Json.at(v, "report", "entities", "company_members", "balanced"));
        assertEquals(1, n(v, "flagged", "leader_phone_used_by_another_pro"));
        assertEquals(1, n(v, "flagged", "assigned_leader_not_imported"), "the closed leader's order keeps no leader");
        assertEquals(1, count("SELECT count(*) FROM pros WHERE kind = 'crew' AND status = 'verified' AND phone = '01000002222' AND name = '시험팀장'"));
        assertEquals(1, count("SELECT count(*) FROM pro_aliases a JOIN pros p ON p.id = a.pro_id WHERE a.alias = '00000000-0000-4000-8000-0000000000e1'"
                + " AND a.source = 'cleanus' AND p.phone = '01000002222'"));
        assertEquals(1, count("""
                SELECT count(*) FROM bookings b JOIN pros p ON p.id = b.pro_id JOIN brands br ON br.id = b.brand_id JOIN contracts c ON c.id = b.contract_id
                 WHERE b.number = 'IC-1' AND p.phone = '01000002222' AND br.name = '시험브랜드' AND c.title = '시험 계약서' AND c.active"""));
        assertEquals(1, count("SELECT count(*) FROM bookings WHERE number = 'IC-2' AND pro_id IS NULL AND brand_id IS NULL AND contract_id IS NULL"));
        assertEquals(1, n(v, "brands", "new"));
        assertEquals(1, n(v, "entities", "contracts", "new"));
        assertEquals(1, count("SELECT count(*) FROM import_files f JOIN contracts c ON c.id = f.contract_id WHERE f.kind = 'contract_doc'"
                + " AND f.storage_key = 'contracts/test-contract-0001.pdf' AND f.bytes = 4096 AND f.copied_at IS NULL"));
        assertEquals(2, n(v, "entities", "order_inspection_signs", "source_rows"));
        assertEquals(1, n(v, "entities", "order_inspection_signs", "new"));
        assertEquals(1, n(v, "entities", "order_inspection_signs", "dropped", "order_not_imported"));
        assertEquals(Boolean.TRUE, Json.at(v, "report", "entities", "order_inspection_signs", "balanced"));
        assertEquals(1, count("""
                SELECT count(*) FROM import_files f JOIN bookings b ON b.id = f.booking_id JOIN pros p ON p.id::text = f.meta ->> 'signed_by'
                 WHERE b.number = 'IC-1' AND f.kind = 'inspection_sign' AND f.storage_key = 'signs/test-sign-0001.png' AND f.content_type = 'image/png'
                   AND f.meta ->> 'notice' = '(CLEANUS 기록: 고지 문구 없이 받은 사인)' AND f.meta ->> 'signed_at' = '2026-10-20T17:40+09:00'
                   AND f.copied_to IS NULL"""));
        assertEquals(0, count("SELECT count(*) FROM inspection_signs"), "signs wait for the R2 copy (D7)");
        assertEquals(Json.obj("contract_files_waiting_for_r2", 1L, "inspection_sign_files_waiting_for_r2", 1L, "office_members_to_invite", 1L,
                "subcontracts_in_flight_kept_in_cleanus", 1L), Json.at(v, "report", "later"));
        assertEquals("keep_in_cleanus_until_done", Json.at(v, "report", "decisions", "d8_subcontract_in_flight"));
        assertTrue(((String) v.get("summary_ko")).contains("R2 열람 권한"));
    }

    /** Uzipsa as the office set it up before the import: a staff list, a brand, a region, a quick tag and a call of its own. */
    private static UUID deskBefore() {
        UUID a = Sql.on(db, "INSERT INTO staff (email, name, password_hash, role) VALUES ('a@test.local', '시험상담사A', 'x', 'consultant') RETURNING id")
                .query(UUID.class).single();
        Sql.on(db, "INSERT INTO staff (email, name, password_hash, role) VALUES ('b1@test.local', '시험상담사B', 'x', 'consultant'),"
                + " ('b2@test.local', '시험상담사B', 'x', 'consultant')").update();
        Sql.on(db, "INSERT INTO brands (name) VALUES ('시험브랜드')").update();
        Sql.on(db, "INSERT INTO regions (code, name, sort) VALUES ('test-city', '시험시', 1)").update();
        Sql.on(db, "INSERT INTO call_quick_tags (name, sort) VALUES ('견적만 문의', 1)").update();
        Sql.on(db, "INSERT INTO calls (caller, status, started_at, delphicom_callid) VALUES ('01000009999', 'answered', now(), 'cid-live')").update();
        return a;
    }

    @Test
    void counselorFillsTheCallDeskAndPricesDiffsAndReverts() throws Exception {
        try (Connection src = source(Source.COUNSELOR)) {
            UUID staffA = deskBefore();
            UUID id = stage(Source.COUNSELOR, src);
            assertEquals(0, count("SELECT count(*) FROM import_stage_counselor_rows WHERE (data -> 'centrex_pass_enc') IS NOT NULL"
                    + " OR (data -> 'callback_token') IS NOT NULL OR (data -> 'password_hash') IS NOT NULL OR (data -> 'login_id') IS NOT NULL"),
                    "no password, token or login is staged");
            assertEquals(0, count("SELECT count(*) FROM import_stage_counselor_rows WHERE src_table IN ('call_events', 'refresh_tokens', 'inquiries')"));
            Map<String, Object> v = importer.dryRun(id, null, Map.of(), DEV);
            assertEquals(List.of(), Json.at(v, "report", "blocking"));
            assertCounselorReport(v);
            importer.approve(id, (String) v.get("report_hash"), DEV);
            assertEquals("import_switched_off", assertThrows(ApiError.class, () -> importer.commit(id, Map.of(), DEV)).code());
            Features.set(db, Features.IMPORT_COUNSELOR, true);
            importer.commit(id, Map.of(), DEV);
            assertCounselorDesk(staffA);
            assertNoSideEffects();

            Run again = importAll(Source.COUNSELOR, src, Map.of());
            assertEquals(3, n(again.view(), "entities", "calls", "unchanged"));
            assertEquals(0, count("SELECT count(*) FROM import_log WHERE batch_id = $1", again.id()), "the same dump writes nothing");

            long call1 = count("SELECT id FROM calls WHERE delphicom_callid = 'cid-0001'");
            long call2 = count("SELECT id FROM calls WHERE delphicom_callid = 'cid-0002'");
            exec(src, "UPDATE call_memos SET content = '바뀐 메모' WHERE call_id = 1");
            exec(src, "UPDATE call_memos SET content = '원본에서 바뀜' WHERE call_id = 2");
            exec(src, "DELETE FROM recordings WHERE id = 1");
            Sql.on(db, "UPDATE call_memos SET body = '앱에서 고침', revision = revision + 1, updated_at = clock_timestamp() WHERE call_id = $1", call2).update();
            Run delta = importAll(Source.COUNSELOR, src, Map.of());
            assertEquals(1, n(delta.view(), "entities", "call_memos", "changed"));
            assertEquals(1, n(delta.view(), "entities", "call_memos", "dropped", "changed_in_app"));
            assertEquals(1, n(delta.view(), "entities", "recordings", "tombstoned"));
            assertEquals(1, count("SELECT count(*) FROM call_memos WHERE call_id = $1 AND body = '바뀐 메모' AND revision = 2", call1));
            assertEquals(2, count("SELECT count(*) FROM call_memo_revisions WHERE call_id = $1", call1), "the old text stays in the history");
            assertEquals(1, count("SELECT count(*) FROM call_memos WHERE call_id = $1 AND body = '앱에서 고침'", call2), "the app's edit stands");
            assertEquals(1, count("SELECT count(*) FROM call_recordings"), "a tombstone keeps the Uzipsa row");

            importer.revert(delta.id(), DEV);
            assertEquals(1, count("SELECT count(*) FROM call_memos WHERE call_id = $1 AND body = '[견적만 문의] 시험 메모' AND revision = 1", call1));
            assertEquals(1, count("SELECT count(*) FROM call_memo_revisions WHERE call_id = $1", call1));
            assertEquals(0, count("SELECT count(*) FROM import_rows WHERE tombstoned_at IS NOT NULL"));
            importer.revert(again.id(), DEV);
            importer.revert(id, DEV);
            assertEquals(1, count("SELECT count(*) FROM calls"), "only the call Uzipsa had stays");
            assertEquals(0, count("SELECT count(*) FROM desk_phones") + count("SELECT count(*) FROM virtual_numbers") + count("SELECT count(*) FROM price_matrix")
                    + count("SELECT count(*) FROM call_memos") + count("SELECT count(*) FROM import_rows"));
            assertEquals(1, count("SELECT count(*) FROM brands") + count("SELECT count(*) FROM inflow_sources"), "the joined brand stays, the new ones go");
            assertEquals(1, count("SELECT count(*) FROM regions WHERE code = 'test-city' AND name = '시험시' AND sort = 1"));
            assertEquals(1, count("SELECT count(*) FROM regions"));
            assertEquals(1, count("SELECT count(*) FROM call_quick_tags WHERE name = '견적만 문의' AND sort = 1"));
            assertEquals(1, count("SELECT count(*) FROM call_quick_tags"));
            assertEquals(1, count("SELECT count(*) FROM price_adjustments WHERE kind = 'condition' AND code = 'occupied' AND multiplier = 1.150"));
            assertEquals(3, count("SELECT count(*) FROM staff"), "no staff account is created or removed");
            assertNoSideEffects();
        }
    }

    private static void assertCounselorReport(Map<String, Object> v) {
        assertEquals(4, n(v, "entities", "calls", "source_rows"));
        assertEquals(3, n(v, "entities", "calls", "new"));
        assertEquals(1, n(v, "entities", "calls", "dropped", "already_in_uzipsa"));
        assertEquals(2, n(v, "entities", "call_rings", "new"));
        assertEquals(1, n(v, "entities", "call_rings", "dropped", "parent_not_imported"));
        assertEquals(1, n(v, "entities", "recordings", "new"));
        assertEquals(1, n(v, "entities", "recordings", "dropped", "same_file_name"));
        assertEquals(1, n(v, "entities", "recordings", "dropped", "file_name_invalid"));
        assertEquals(1, n(v, "entities", "phones", "dropped", "number_invalid"));
        assertEquals(1, n(v, "entities", "brands", "joined"));
        assertEquals(1, n(v, "entities", "brands", "new"));
        assertEquals(1, n(v, "entities", "regions", "joined"));
        assertEquals(1, n(v, "entities", "quick_tags", "joined"));
        assertEquals(2, n(v, "entities", "price_adjustments", "joined"));
        assertEquals(2, n(v, "entities", "price_policies", "new"));
        Map<?, ?> entities = (Map<?, ?>) Json.at(v, "report", "entities");
        entities.forEach((name, e) -> assertEquals(Boolean.TRUE, ((Map<?, ?>) e).get("balanced"), name + " balances"));
        assertEquals(1, n(v, "flagged", "ringing_call_as_unknown"));
        assertEquals(1, n(v, "flagged", "answered_on_mobile_not_kept"));
        assertEquals(1, n(v, "flagged", "memo_cut_on_call"));
        assertEquals(2, n(v, "flagged", "desk_phones_need_password_and_callback"));
        assertEquals(Map.of("counselor_users", 3L, "linked", 1L, "not_linked", 2L), Json.at(v, "report", "staff"));
        assertEquals(Boolean.FALSE, Json.at(v, "report", "decisions", "d1_import_centrex_passwords"));
        List<?> tables = (List<?>) Json.at(v, "report", "tables");
        assertEquals(23, tables.size(), "every counselor table is listed: " + tables);
        for (Object x : tables) assertTrue(List.of("mapped", "dropped").contains(Json.at(x, "status")), x.toString());
        assertTrue(tables.contains(Json.obj("table", "call_events", "rows", 1L, "status", "dropped", "target", "d4: raw vendor signals (hold old callback tokens)",
                "staged", 0L)), tables.toString());
        assertTrue(((String) v.get("summary_ko")).contains("상담사 계정 3개"));
    }

    private static void assertCounselorDesk(UUID staffA) {
        long brand = count("SELECT id FROM brands WHERE name = '시험브랜드'");
        long phone1 = count("SELECT id FROM desk_phones WHERE number = '07000000001' AND exten = '101' AND label = '1번 자리' AND active"
                + " AND centrex_pass_enc IS NULL AND staff_id = $1", staffA);
        assertEquals(2, count("SELECT count(*) FROM desk_phones WHERE centrex_pass_enc IS NULL"), "the admin enters each Centrex password again");
        assertEquals(1, count("""
                SELECT count(*) FROM calls WHERE delphicom_callid = 'cid-0001' AND caller = '01000001111' AND brand_id = $1 AND brand_source = 'auto'
                   AND region_code = 'test-city' AND status = 'answered' AND answered_by = $2 AND answered_phone_id = $3 AND in_duration_sec = 180
                   AND started_at = '2026-10-01 09:00:00+09' AND program_answered_at = '2026-10-01 09:00:05+09'""", brand, staffA, phone1));
        assertEquals(1, count("SELECT count(*) FROM calls WHERE delphicom_callid = 'cid-0002' AND caller = '01000002222' AND answered_by IS NULL"
                + " AND brand_source IS NULL AND answered_by_source = 'manual'"), "two staff share the name, so nobody is linked");
        assertEquals(1, count("SELECT count(*) FROM calls WHERE delphicom_callid = 'cid-0003' AND status = 'unknown' AND caller IS NULL"));
        assertEquals(1, count("SELECT count(*) FROM call_rings WHERE staff_id = $1", staffA));
        assertEquals(1, count("SELECT count(*) FROM call_memos m JOIN calls c ON c.id = m.call_id WHERE c.delphicom_callid = 'cid-0002'"
                + " AND length(m.body) = 2000 AND m.revision = 1 AND m.updated_by IS NULL"));
        assertEquals(1, count("SELECT count(*) FROM call_memo_revisions WHERE length(body) = 2001"), "the history keeps the full memo");
        assertEquals(1, count("SELECT count(*) FROM call_recordings WHERE file_name = '20261001-0900.wav' AND phone_id = $1", phone1));
        assertEquals(1, count("""
                SELECT count(*) FROM virtual_numbers WHERE number = '05000000001' AND brand_id = $1 AND region_code = 'test-city' AND district = '시험동'
                   AND inflow_source_id IS NOT NULL AND memo = '시험 광고'""", brand));
        assertEquals(1, count("SELECT count(*) FROM virtual_numbers WHERE number = '05000000002' AND brand_id IS NULL AND memo = ''"));
        assertEquals(1, count("SELECT count(*) FROM regions WHERE code = 'counselor-2' AND name = '시험군'"));
        assertEquals(1, count("SELECT count(*) FROM brands WHERE name = '옛시험브랜드' AND NOT active"));
        long row = count("""
                SELECT id FROM price_matrix WHERE brand_id = $1 AND region_code = 'test-city' AND inflow_source_id IS NULL AND service = 'move_in'
                   AND price_per_pyeong = 30000""", brand);
        assertEquals(2, count("SELECT count(*) FROM price_tiers WHERE matrix_id = $1 AND (max_pyeong = 20 AND multiplier = 1 OR max_pyeong IS NULL"
                + " AND multiplier = 1.1)", row));
        assertEquals(1, count("SELECT count(*) FROM price_matrix WHERE region_code = 'counselor-2' AND inflow_source_id IS NOT NULL"));
        assertEquals(1, count("SELECT count(*) FROM price_adjustments WHERE kind = 'condition' AND code = 'occupied' AND multiplier = 1.200"));
        assertEquals(2, count("SELECT count(*) FROM call_quick_tags"));
        assertEquals(0, count("SELECT count(*) FROM import_stage_counselor_rows WHERE src_table = 'calls'"), "mapped rows leave staging at commit");
    }

    @Test
    void revertNeverTakesWhatTheOfficeAddedOrAnythingAfterTheSwitchOver() throws Exception {
        try (Connection src = source(Source.BRAIN)) {
            Run first = importAll(Source.BRAIN, src, Map.of());
            assertEquals(4, count("SELECT count(*) FROM import_log WHERE batch_id = $1 AND dst_table = 'bookings' AND after IS NOT NULL", first.id()),
                    "the commit keeps each booking as it left it");
            UUID ib3 = Sql.on(db, "SELECT id FROM bookings WHERE number = 'IB-3'").query(UUID.class).single();

            Sql.on(db, "INSERT INTO settings (key, value) VALUES ('reg.feature.cutover.brain', 'true'::jsonb)"
                    + " ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value").update();
            try {
                assertEquals("import_revert_after_cutover", assertThrows(ApiError.class, () -> importer.revert(first.id(), DEV)).code(),
                        "after the switch-over Uzipsa is the only live copy");
            } finally {
                Sql.on(db, "DELETE FROM settings WHERE key = 'reg.feature.cutover.brain'").update();
            }

            Sql.on(db, "INSERT INTO booking_notes (booking_id, staff_id, body) VALUES ($1, $2, '고객이 일정 변경 요청')", ib3, DEV).update();
            assertEquals("import_revert_in_use", assertThrows(ApiError.class, () -> importer.revert(first.id(), DEV)).code(),
                    "the office's note would go with the booking by cascade");
            assertEquals(1, count("SELECT count(*) FROM booking_notes"));
            assertEquals(4, count("SELECT count(*) FROM bookings"), "the refused revert changed nothing");
            assertEquals("committed", importer.view(first.id()).get("state"));

            Sql.on(db, "DELETE FROM booking_notes").update();
            importer.revert(first.id(), DEV);
            assertEquals(0, count("SELECT count(*) FROM bookings"));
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
            assertTrue(((List<?>) Json.at(v, "report", "blocking")).contains("mapped_table_missing:orders"), String.valueOf(Json.at(v, "report", "blocking")));
            assertEquals("import_report_blocked", assertThrows(ApiError.class, () -> importer.approve(id, (String) v.get("report_hash"), DEV)).code());
        }
    }

    /**
     * 3,000 made-up orders (copies of order 1, each with its own id, number, address and phone) commit the same through the
     * batched journal writes as row by row: the same rows, the same import map and the same undo journal in the same
     * order; both revert to nothing. The time bound is generous: it catches a return to one round trip per statement on
     * a slow runner, not a regression of a few percent.
     */
    @Test
    void batchedWritesMatchRowByRowAndRevert() throws Exception {
        try (Connection src = source(Source.BRAIN)) {
            exec(src, """
                    INSERT INTO orders SELECT (jsonb_populate_record(NULL::orders, to_jsonb(o) || jsonb_build_object('id', 1000 + g,
                        'order_number', 'BX-' || g, 'address', '시험시 시험로 ' || (1000 + g), 'phone_number', '0103' || lpad(g::text, 7, '0')))).*
                      FROM orders o, generate_series(1, 3000) g WHERE o.id = 1""");
            String rowByRow;
            Journal.enabled = false;
            try {
                Run old = importAll(Source.BRAIN, src, Map.of());
                rowByRow = fingerprint();
                importer.revert(old.id(), DEV);
                assertRevertedToNothing();
            } finally {
                Journal.enabled = true;
            }
            clean();
            long start = System.nanoTime();
            Run batched = importAll(Source.BRAIN, src, Map.of());
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertEquals(3004, count("SELECT count(*) FROM bookings"));
            assertEquals(rowByRow, fingerprint(), "batched writes must leave exactly what the row-by-row writes left");
            assertTrue(ms < 120_000, "3,000 orders took " + ms + " ms to stage, plan and commit");
            importer.revert(batched.id(), DEV);
            assertRevertedToNothing();
        }
    }

    private void assertRevertedToNothing() {
        for (String table : List.of("bookings", "users", "booking_aliases", "import_rows", "price_matrix", "price_tiers", "price_addons", "regions",
                "import_wallet_statements", "import_photo_index")) {
            assertEquals(0, count("SELECT count(*) FROM " + table), table + " after the revert");
        }
    }

    /** What an import leaves, without generated ids: rows, import map, and the undo journal in id order. */
    private static String fingerprint() {
        return Sql.on(db, """
                SELECT concat_ws(' | ',
                  (SELECT count(*) || ':' || md5(string_agg(concat_ws('/', kind, entity, src_key, dst_table, before IS NULL), ',' ORDER BY id)) FROM import_log),
                  (SELECT count(*) || ':' || md5(string_agg(concat_ws('/', entity, src_key, dst_table, checksum, tombstoned_at IS NULL), ','
                      ORDER BY entity, src_key)) FROM import_rows),
                  (SELECT count(*) || ':' || md5(string_agg(concat_ws('/', b.number, b.status, b.estimate, b.final_price, b.deposit, b.paid_amount,
                      b.visit_date, b.address::text, b.team_memo, b.area_pyeong, b.stage, b.time_slot, u.phone, u.name), ',' ORDER BY b.number))
                     FROM bookings b JOIN users u ON u.id = b.user_id),
                  (SELECT count(*) || ':' || md5(string_agg(a.alias || '>' || b.number, ',' ORDER BY a.alias)) FROM booking_aliases a JOIN bookings b ON b.id = a.booking_id),
                  (SELECT count(*) || ':' || md5(string_agg(concat_ws('/', max_pyeong, multiplier), ',' ORDER BY max_pyeong NULLS LAST, multiplier)) FROM price_tiers),
                  (SELECT count(*) FROM users))""").query(String.class).single();
    }
}
