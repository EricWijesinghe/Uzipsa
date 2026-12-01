package malkkeum.api.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.Social;
import malkkeum.api.integrations.SocialUnlink;
import malkkeum.api.privacy.PartnerDeletion;
import malkkeum.api.security.Crypto;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The retention purge and the deferred partner deletion on a migrated scratch database (TEST_DATABASE_URL). Ports of
 * tests/privacy.rs (retention_purge_removes_expired_rows_and_unreferenced_uploads, open_booking_keeps_its_address_until_finished),
 * tests/retention_uploads.rs (photos_named_by_any_record_survive_the_orphan_purge), tests/safety.rs (entry codes purged a day
 * after completion) and tests/account_deletion.rs (apple_account_delete_for_a_busy_partner_waits_then_completes, from the
 * retention side) and tests/retention_legacy_ai.rs. Fixtures are written with SQL.
 */
class RetentionDbTest {
    static final Map<String, String> ENV = Map.of(
            "DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x",
            "JWT_SECRET", "jwt-secret-for-tests-0000000000000000",
            "DATA_KEY", "07".repeat(32),
            "DEV_MODE", "1");
    private static TestDb t;
    private static JdbcClient db;
    @TempDir
    Path dir;
    private Config cfg;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("retention");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
    }

    @BeforeEach
    void clean() throws Exception {
        Map<String, String> env = new java.util.HashMap<>(ENV);
        env.put("UPLOAD_DIR", dir.toString());
        cfg = Config.from(env::get);
        for (String table : List.of("ai_usage", "chat_messages", "chat_threads", "completion_reports", "reviews", "settlements", "bookings", "contracts", "uploads", "otp_codes", "refresh_tokens",
                "social_tokens", "user_identities", "pro_profiles", "team_members", "pros", "content_items", "users", "services")) {
            db.sql("DELETE FROM " + table).update();
        }
        db.sql("DELETE FROM settings WHERE key IN ('business', 'reg.upload_orphan_days')").update();
        db.sql("INSERT INTO services (code, pricing) VALUES ('svc-test', '{}'::jsonb)").update();
    }

    private UUID user(String phone) { return Sql.on(db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", phone).query(UUID.class).single(); }

    private UUID booking(UUID user, int status) {
        return Sql.on(db, """
                INSERT INTO bookings (user_id, number, service_code, address, district_code, visit_date, start_hour, status, answers, visit_notes)
                         VALUES ($1, $2, 'svc-test', '{"road_address":"서울 강남구 테헤란로 1","size_pyeong":24,"kind":"apt"}'::jsonb, '11680',
                                 CURRENT_DATE + 3, 10, $3, '{"q":"a"}'::jsonb, '{"parking":"P1"}'::jsonb) RETURNING id""",
                user, "B" + UUID.randomUUID().toString().substring(0, 8), (short) status).query(UUID.class).single();
    }

    private UUID pro() { return db.sql("INSERT INTO pros (name) VALUES ('Pro') RETURNING id").query(UUID.class).single(); }

    private Retention.Report purge() throws Exception { return Retention.purge(db, cfg); }

    /** A single text column that may be NULL. */
    private static String text(String sql, Object... args) { return Sql.on(db, sql, args).query((rs, n) -> rs.getString(1)).list().get(0); }

    private void upload(UUID owner, String file, OffsetDateTime at) throws Exception {
        Files.writeString(dir.resolve(file), "photo");
        Sql.on(db, "INSERT INTO uploads (owner_role, owner_id, file, bytes, created_at) VALUES ('customer', $1, $2, 5, $3)", owner, file, at).update();
    }

    private static OffsetDateTime daysAgo(int d) { return OffsetDateTime.now(ZoneOffset.UTC).minus(Duration.ofDays(d)); }

    @Test
    void retentionPurgeRemovesExpiredRowsAndUnreferencedUploads() throws Exception {
        UUID user = user("01081000005");
        db.sql("INSERT INTO otp_codes (phone, code_hash, expires_at, created_at) VALUES ('01081000005', 'h', now(), now() - interval '2 days')").update();
        db.sql("INSERT INTO otp_codes (phone, code_hash, expires_at) VALUES ('01081000005', 'h', now())").update();
        Sql.on(db, "INSERT INTO refresh_tokens (token_hash, subject, role, family_id, expires_at) VALUES ('rt-expired', $1, 'customer', gen_random_uuid(), now() - interval '1 day')",
                user).update();
        String orphan = "0123456789abcdef0123456789abcdef.jpg";
        String kept = "fedcba9876543210fedcba9876543210.jpg";
        upload(user, orphan, daysAgo(60));
        upload(user, kept, daysAgo(60));
        Sql.on(db, "UPDATE users SET name = $2 WHERE id = $1", user, "/files/" + kept).update();

        Retention.Report r = purge();
        assertEquals(1, r.otpCodes(), "only the 2-day-old code");
        assertEquals(1, r.refreshTokens());
        assertEquals(1, r.uploads(), "only the unreferenced upload");
        assertEquals(List.of(kept), db.sql("SELECT file FROM uploads").query(String.class).list());
        assertFalse(Files.exists(dir.resolve(orphan)));
        assertTrue(Files.exists(dir.resolve(kept)));
    }

    @Test
    void photosNamedByAnyRecordSurviveTheOrphanPurge() throws Exception {
        UUID c = user("01050000701");
        UUID booking = booking(c, 1);
        UUID pro = pro();
        List<String> names = new java.util.ArrayList<>();
        for (int i = 1; i <= 7; i++) names.add("%032x.jpg".formatted(i));
        for (String n : names) upload(c, n, daysAgo(60));
        java.util.function.IntFunction<String> path = i -> "/files/" + names.get(i);
        Sql.on(db, "INSERT INTO completion_reports (booking_id, before_photos, after_photos, checklist, submitted_by) VALUES ($1, $2, $3, '{}'::jsonb, $4)",
                booking, new String[] {path.apply(0)}, new String[] {path.apply(1)}, c).update();
        Sql.on(db, "INSERT INTO reviews (booking_id, user_id, rating, body, photos) VALUES ($1, $2, 5, 'ok', $3::jsonb)",
                booking, c, "[\"" + path.apply(2) + "\"]").update();
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('business', $1::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                "{\"logo_url\": \"" + path.apply(3) + "\"}").update();
        Sql.on(db, "INSERT INTO pro_profiles (pro_id, photo_url) VALUES ($1, $2) ON CONFLICT (pro_id) DO UPDATE SET photo_url = EXCLUDED.photo_url", pro, path.apply(4)).update();
        Sql.on(db, "INSERT INTO content_items (kind, title, image_url) VALUES ('banner', '{}'::jsonb, $1)", path.apply(5)).update();

        assertEquals(1, purge().uploads(), "only the unreferenced photo is purged");
        assertEquals(names.subList(0, 6), db.sql("SELECT file FROM uploads ORDER BY file").query(String.class).list());
        assertFalse(Files.exists(dir.resolve(names.get(6))), "the unreferenced file is removed from disk");
        assertTrue(names.subList(0, 6).stream().allMatch(n -> Files.exists(dir.resolve(n))), "every referenced file stays on disk");
    }

    @Test
    void aContractDocumentSurvivesTheOrphanPurge() throws Exception {
        UUID owner = user("01050000702");
        upload(owner, "contract.pdf", daysAgo(60));
        UUID id = db.sql("SELECT id FROM uploads WHERE file = 'contract.pdf'").query(UUID.class).single();
        Sql.on(db, "INSERT INTO contracts (title, upload_id) VALUES ('Standard', $1)", id).update();
        assertEquals(0, purge().uploads(), "the contract names its file by upload id");
        assertTrue(Files.exists(dir.resolve("contract.pdf")));
    }

    @Test
    void fieldPhotosAndInspectionSignaturesSurviveTheOrphanPurge() throws Exception {
        UUID c = user("01050000703");
        UUID booking = booking(c, 3);
        String photo = "%032x.jpg".formatted(201), sign = "%032x.png".formatted(202), orphan = "%032x.jpg".formatted(203);
        for (String n : List.of(photo, sign, orphan)) upload(c, n, daysAgo(60));
        Sql.on(db, "INSERT INTO job_photos (booking_id, side, file, taken_by) VALUES ($1, 'before', $2, $3)", booking, "/files/" + photo, c).update();
        Sql.on(db, "INSERT INTO inspection_signs (booking_id, file, notice, signed_by) VALUES ($1, $2, '검수 확인', $3)", booking, "/files/" + sign, c).update();
        assertEquals(1, purge().uploads(), "only the unreferenced upload");
        assertEquals(List.of(photo, sign), db.sql("SELECT file FROM uploads ORDER BY file").query(String.class).list());
        assertTrue(Files.exists(dir.resolve(photo)) && Files.exists(dir.resolve(sign)));
    }

    @Test
    void aDeletedCustomersFieldRecordsLoseTheirFreeText() throws Exception {
        UUID c = user("01081000014");
        UUID done = booking(c, 3);
        Sql.on(db, "UPDATE bookings SET extra_amount = 30000, extra_note = '홍길동님 베란다' WHERE id = $1", done).update();
        Sql.on(db, "INSERT INTO booking_events (booking_id, kind, from_value, to_value, actor_role, data) VALUES ($1, 'money', '0', '30000', 'pro', '{\"extra\": 30000, \"note\": \"홍길동님 베란다\"}'::jsonb)",
                done).update();
        Sql.on(db, "INSERT INTO inspection_signs (booking_id, file, notice, signer_name, signed_by) VALUES ($1, $2, '검수 확인', '홍길동', $3)",
                done, "/files/" + "%032x.png".formatted(204), c).update();
        db.sql("UPDATE users SET deleted_at = now()").update();
        purge();
        assertNull(text("SELECT extra_note FROM bookings WHERE id = $1", done));
        assertNull(text("SELECT signer_name FROM inspection_signs WHERE booking_id = $1", done));
        assertEquals("{\"extra\": 30000}|0|30000", text("SELECT data::text || '|' || from_value || '|' || to_value FROM booking_events WHERE booking_id = $1 AND kind = 'money'", done),
                "the amounts stay, the reason goes");
        assertEquals(0, purge().closedBookings(), "a second purge changes nothing");
    }

    @Test
    void entryCodesAreErasedADayAfterCompletion() throws Exception {
        UUID c = user("01054000002");
        UUID id = booking(c, 3);
        Sql.on(db, "UPDATE bookings SET access_code_enc = $2, completed_at = now() WHERE id = $1", id, Crypto.encrypt(cfg.dataKey(), Crypto.Aad.ACCESS_CODE, "9999")).update();
        assertEquals(0, purge().entryCodes(), "still inside the 24h window");
        Sql.on(db, "UPDATE bookings SET completed_at = now() - interval '25 hours' WHERE id = $1", id).update();
        assertEquals(1, purge().entryCodes());
        assertNull(text("SELECT access_code_enc FROM bookings WHERE id = $1", id), "erased after completion + 24h");
    }

    @Test
    void aDeletedCustomersOpenBookingIsPseudonymisedOnceFinished() throws Exception {
        UUID c = user("01081000012");
        UUID open = booking(c, 1);
        Sql.on(db, "INSERT INTO message_archive (source, booking_id, phone_masked, body, sent_at, account_snapshot)"
                + " VALUES ('brain', $1, '010-****-0012', '홍길동님 방문 안내', now(), '{\"bank\": \"x\"}'::jsonb)", open).update();
        Sql.on(db, "UPDATE bookings SET depositor_name = '홍길동' WHERE id = $1", open).update();
        Sql.on(db, "INSERT INTO booking_events (booking_id, kind, to_value, actor_role, data) VALUES ($1, 'message', '홍길동님 입금 확인', 'staff', '{\"to\":\"010\"}'::jsonb)", open).update();
        Sql.on(db, "INSERT INTO booking_events (booking_id, kind, from_value, to_value, actor_role) VALUES ($1, 'stage', 'received', 'deposit_guided', 'staff')", open).update();
        Sql.on(db, "INSERT INTO booking_notes (booking_id, staff_id, body) VALUES ($1, $2, '홍길동님 오후 통화 원함')", open, UUID.randomUUID()).update();
        Sql.on(db, "INSERT INTO sms_sends (booking_id, user_id, kind, rendered_body, account_snapshot) VALUES ($1, $2, 'balance_request', '잔금 안내 ****5678', '{\"bank\": \"x\"}'::jsonb)",
                open, c).update();
        db.sql("UPDATE users SET deleted_at = now()").update();
        assertEquals(0, purge().closedBookings(), "an open booking keeps its address for the visit");
        Sql.on(db, "UPDATE bookings SET status = 3 WHERE id = $1", open).update();
        assertEquals(5, purge().closedBookings(), "the finished booking, its archived message, its message event, its office note and its office text are cleared by the purge");
        assertEquals("0", text("SELECT count(*)::text FROM booking_notes WHERE booking_id = $1", open));
        assertEquals("|true", text("SELECT rendered_body || '|' || (account_snapshot IS NULL) FROM sms_sends WHERE booking_id = $1", open));
        assertNull(text("SELECT depositor_name FROM bookings WHERE id = $1", open));
        assertEquals("{}||", text("SELECT data::text || '|' || coalesce(from_value, '') || '|' || coalesce(to_value, '') FROM booking_events WHERE booking_id = $1 AND kind = 'message'", open));
        assertEquals("deposit_guided", text("SELECT to_value FROM booking_events WHERE booking_id = $1 AND kind = 'stage'", open), "other events keep their values");
        assertNull(text("SELECT address->>'road_address' FROM bookings WHERE id = $1", open));
        assertEquals("|true|true", text("SELECT body || '|' || (phone_masked IS NULL) || '|' || (account_snapshot IS NULL) FROM message_archive WHERE booking_id = $1", open));
        assertEquals("11680", Sql.on(db, "SELECT address->>'district_code' FROM bookings WHERE id = $1", open).query(String.class).single());
        assertEquals(0, purge().closedBookings(), "a second purge changes nothing");
    }

    @Test
    void storedOrphanDaysAreRead() throws Exception {
        UUID c = user("01081000013");
        upload(c, "%032x.jpg".formatted(99), daysAgo(10));
        assertEquals(0, purge().uploads(), "the default window keeps a 10-day-old upload");
        db.sql("INSERT INTO settings (key, value) VALUES ('reg.upload_orphan_days', '7'::jsonb)").update();
        assertEquals(1, purge().uploads(), "the purge reads the stored value");
    }

    @Test
    void aBusyPartnersDeferredDeletionWaitsThenCompletes() throws Exception {
        Providers providers = new Providers(db, cfg);
        PartnerDeletion deletion = new PartnerDeletion(db, t.tx(), cfg, new SocialUnlink(providers, new Social(providers), cfg));
        UUID pro = pro();
        UUID identity = Sql.on(db, "INSERT INTO user_identities (provider, provider_user_id, role, subject_id) VALUES ('apple', 'apple-sub-5p', 'pro', $1) RETURNING id",
                pro).query(UUID.class).single();
        Sql.on(db, "INSERT INTO social_tokens (identity_id, client_id, refresh_token_enc) VALUES ($1, 'com.example.app', $2)", identity,
                Crypto.encrypt(cfg.dataKey(), Crypto.Aad.SOCIAL_TOKEN, "apple-refresh")).update();
        Sql.on(db, "INSERT INTO pro_profiles (pro_id, photo_url, bio) VALUES ($1, '/files/abc.jpg', 'bio')", pro).update();
        UUID c = user("01082000201");
        UUID booking = booking(c, 2);
        Sql.on(db, "UPDATE bookings SET pro_id = $2 WHERE id = $1", booking, pro).update();
        Sql.on(db, "UPDATE pros SET deletion_requested_at = now() WHERE id = $1", pro).update();

        assertEquals(0, deletion.finishPending(), "still busy");
        assertEquals(1, Sql.on(db, "SELECT count(*) FROM pros WHERE id = $1 AND deleted_at IS NULL AND deletion_requested_at IS NOT NULL", pro).query(Long.class).single());
        Sql.on(db, "UPDATE bookings SET status = 3 WHERE id = $1", booking).update();
        assertEquals(1, deletion.finishPending());
        assertEquals(1, Sql.on(db, "SELECT count(*) FROM pros WHERE id = $1 AND deleted_at IS NOT NULL AND phone IS NULL AND name = ''", pro).query(Long.class).single());
        assertEquals(0, Sql.on(db, "SELECT count(*) FROM user_identities WHERE subject_id = $1", pro).query(Long.class).single());
        assertNull(text("SELECT photo_url FROM pro_profiles WHERE pro_id = $1", pro));
        assertEquals(0, deletion.finishPending(), "nothing left");

        // The retention pass runs every step and reports success; the audit step seals old rows and checks the chain.
        db.sql("DELETE FROM settings WHERE key = 'audit_export'").update();
        TestDb.truncate(db, t.tx(), "audit_log"); // a younger row from another test would hold the seal back
        long audit = db.sql("INSERT INTO audit_log (actor_role, action, target, created_at) VALUES ('staff', 'x', 'T', now() - interval '1 hour') RETURNING id")
                .query(Long.class).single();
        Retention r = new Retention(db, cfg, deletion, new Providers(db, cfg));
        assertNotNull(Jobs.on(malkkeum.api.core.Db.target(t.url(), cfg.db())).run(Retention.JOB, r::pass).orElse(null));
        assertNotNull(text("SELECT row_hash FROM audit_log WHERE id = $1", audit), "the pass seals old audit rows");
        assertNotNull(text("SELECT value->>'at' FROM settings WHERE key = 'audit_export'"), "and runs the daily chain check");
    }

    private UUID thread(UUID user) {
        return Sql.on(db, "INSERT INTO chat_threads (audience, user_id, topic) VALUES ('customer', $1, 'support') RETURNING id", user).query(UUID.class).single();
    }

    /** One chat message {@code daysOld} days ago; {@code senderId} is set for humans, null for AI replies. */
    private void message(UUID thread, String sender, UUID senderId, String body, int daysOld) {
        Sql.on(db, "INSERT INTO chat_messages (thread_id, sender, sender_id, kind, body, created_at) VALUES ($1, $2, $3, 'text', $4::jsonb, now() - make_interval(days => $5))",
                thread, sender, senderId, body, daysOld).update();
    }

    private void aiReply(UUID thread, int daysOld) { message(thread, "staff", null, "{\"text\":\"legacy\",\"ai\":true}", daysOld); }

    private long messages(UUID thread) { return Sql.on(db, "SELECT count(*) FROM chat_messages WHERE thread_id = $1", thread).query(Long.class).single(); }

    @Test
    void oldAiRepliesArePurgedAndHumanMessagesInTheSameThreadStay() throws Exception {
        UUID c = user("01071000070");
        UUID t = thread(c);
        aiReply(t, 200);
        aiReply(t, 10);
        message(t, "customer", c, "{\"text\":\"hi\"}", 200);
        message(t, "staff", malkkeum.api.core.RequestId.uuidV7(), "{\"text\":\"human\"}", 200);
        // An old staff message with the ai flag but a staff id is human-written: kept.
        message(t, "staff", malkkeum.api.core.RequestId.uuidV7(), "{\"text\":\"x\",\"ai\":true}", 200);
        assertEquals(1, purge().legacyAiMessages());
        assertEquals(4, messages(t), "only the old AI reply goes");
    }

    @Test
    void oldCustomerMessagesInAThreadWithoutAiStay() throws Exception {
        UUID c = user("01071000071");
        UUID t = thread(c);
        message(t, "customer", c, "{\"text\":\"hi\"}", 200);
        assertEquals(0, purge().legacyAiMessages());
        assertEquals(1, messages(t));
    }

    @Test
    void recentAiRepliesAreKept() throws Exception {
        UUID t = thread(user("01071000072"));
        aiReply(t, 10);
        assertEquals(0, purge().legacyAiMessages());
        assertEquals(1, messages(t), "not old enough yet");
    }

    @Test
    void aFailedLegacyAiPurgeIsCountedAsZeroAndTheRestOfThePurgeRuns() throws Exception {
        UUID t = thread(user("01071000073"));
        aiReply(t, 200);
        UUID anon = malkkeum.api.core.RequestId.uuidV7();
        Sql.on(db, "INSERT INTO analytics_events (anon_id, name, created_at) VALUES ($1, 'app_open', now() - interval '10 years')", anon).update();
        db.sql("CREATE FUNCTION test_no_chat_delete() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'blocked'; END $$").update();
        db.sql("CREATE TRIGGER test_no_chat_delete BEFORE DELETE ON chat_messages FOR EACH ROW EXECUTE FUNCTION test_no_chat_delete()").update();
        try {
            Retention.Report r = purge();
            assertEquals(0, r.legacyAiMessages());
            assertEquals(1, messages(t), "the failed step deleted nothing");
            assertEquals(0L, Sql.on(db, "SELECT count(*) FROM analytics_events WHERE anon_id = $1", anon).query(Long.class).single(), "later steps still ran");
        } finally {
            db.sql("DROP TRIGGER test_no_chat_delete ON chat_messages").update();
            db.sql("DROP FUNCTION test_no_chat_delete()").update();
        }
    }
}
