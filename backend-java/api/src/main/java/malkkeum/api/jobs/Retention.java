package malkkeum.api.jobs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import malkkeum.api.backup.AuditExport;
import malkkeum.api.backup.S3;
import malkkeum.api.core.AuditChain;
import malkkeum.api.core.Config;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.privacy.PartnerDeletion;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Retention purge (PIPA 제21조 파기), hourly. Each run is idempotent; a failed step is logged and the next run retries
 * it. rust: retention.rs, safety.rs::purge_codes, client_errors.rs::prune, privacy.rs::pseudonymise_closed_bookings.
 */
@Component
public class Retention {
    private static final Logger LOG = LoggerFactory.getLogger(Retention.class);
    public static final String JOB = "retention";
    public static final long EVERY_SECS = 60 * 60;
    /**
     * Tables that can hold a reference to an upload URL. A file named in any of them is not orphaned.
     * shortcut: hand-kept list (as in Rust); a new column that stores a `/files/` URL must be added here and in retention.rs.
     */
    static final List<String> UPLOAD_REFERENCE_TABLES = List.of("bookings", "chat_messages", "pros", "users", "cases", "completion_reports",
            "reviews", "pro_profiles", "content_items", "settings", "services", "service_groups");
    /** rust: analytics.rs::RETENTION_DAYS (bound as int4). */
    static final int ANALYTICS_RETENTION_DAYS = 90;
    /** rust: client_errors.rs::RETENTION_DAYS. */
    static final int CLIENT_ERROR_RETENTION_DAYS = 14;
    /** rust: safety.rs::CODE_RETENTION_HOURS. */
    static final int CODE_RETENTION_HOURS = 24;
    private static final long U32_MAX = 0xFFFF_FFFFL;
    /** AI chat was removed; the replies it wrote (staff sender with no staff id and body.ai) keep the 180-day limit it used. rust: retention.rs::LEGACY_AI_RETENTION_DAYS. */
    static final int LEGACY_AI_RETENTION_DAYS = 180;
    /** Leads that never became a booking (plan Q9: one year; the public consult page says so). */
    static final int LEAD_RETENTION_DAYS = 365;
    /** Call desk (plan §10 Q9): raw vendor signals 90 days; calls with their rings and memos 3 years. */
    static final int CALL_EVENT_RETENTION_DAYS = 90;
    static final int PASSWORD_DELIVERY_RETENTION_DAYS = 365;
    static final int CALL_RETENTION_DAYS = 3 * 365;
    /**
     * A call still ringing this long after its last signal never got its end CDR (counselor's 2 h): unknown, or answered
     * when the desk program said it picked up (M4.3; that end signal was lost).
     */
    static final int STALE_RING_HOURS = 2;

    /** Rows (and files) each rule removed or rewrote in one pass. */
    public record Report(long otpCodes, long refreshTokens, long uploads, long entryCodes, long analyticsEvents, long checkoutSnapshots,
            long closedBookings, long legacyAiMessages) {}

    private final JdbcClient db;
    private final Config cfg;
    private final PartnerDeletion partners;
    private final Providers providers;

    public Retention(JdbcClient db, Config cfg, PartnerDeletion partners, Providers providers) {
        this.db = db;
        this.cfg = cfg;
        this.partners = partners;
        this.providers = providers;
    }

    /** Every step always runs and logs its own outcome. The pass fails when any did. */
    public Boolean pass() throws Exception {
        boolean purged = true;
        try {
            LOG.info("retention purge done r={}", purge(db, cfg));
        } catch (Exception e) {
            purged = false;
            LOG.warn("retention purge failed error={}", e.toString());
        }
        boolean sealed = true;
        try {
            int n = AuditChain.seal(db);
            // The tip goes to the log as well, so the newest hash also exists outside the database.
            if (n > 0) AuditChain.tip(db).ifPresent(t -> LOG.info("audit rows sealed n={} tip_id={} tip_hash={}", n, t.id(), t.hash()));
            AuditExport.daily(db, providers.integ().backup(), cfg.dataKey());
        } catch (S3.Fail | RuntimeException e) {
            sealed = false;
            LOG.warn("audit chain step failed error={}", e.toString());
        }
        boolean deleted = true;
        try {
            long n = partners.finishPending();
            if (n > 0) LOG.info("pending partner deletions completed n={}", n);
        } catch (RuntimeException e) {
            deleted = false;
            LOG.warn("pending partner deletions failed error={}", e.toString());
        }
        if (!purged || !sealed || !deleted) throw new IllegalStateException("a retention step failed");
        return Boolean.TRUE;
    }

    /** One pass over every purge rule. Stops at the first error so the run is retried whole. */
    public static Report purge(JdbcClient db, Config cfg) throws IOException {
        long orphanDays = SettingsRegistry.getInt(db, cfg, "upload_orphan_days");
        if (orphanDays < 0 || orphanDays > U32_MAX) throw new IllegalArgumentException("upload_orphan_days out of range");
        long otp = db.sql("DELETE FROM otp_codes WHERE created_at < now() - interval '1 day'").update();
        long refresh = db.sql("DELETE FROM refresh_tokens WHERE expires_at < now() OR revoked_at < now() - interval '1 day'").update();
        Ops.prune(db);
        Sql.on(db, "DELETE FROM client_errors WHERE at < now() - make_interval(days => $1)", CLIENT_ERROR_RETENTION_DAYS).update();
        // A failure here is logged and the rest of the purge still runs; the next hourly pass retries it.
        long legacyAi;
        try {
            legacyAi = purgeLegacyAi(db);
        } catch (RuntimeException e) {
            LOG.warn("legacy AI message purge failed error={}", e.toString());
            legacyAi = 0;
        }
        long codes = Sql.on(db, """
                UPDATE bookings SET access_code_enc = NULL
                         WHERE access_code_enc IS NOT NULL AND COALESCE(completed_at, cancelled_at) < now() - make_interval(hours => $1)""",
                CODE_RETENTION_HOURS).update();
        long uploads = purgeOrphanUploads(db, cfg.uploadDir(), (int) orphanDays);
        long analytics = Sql.on(db, "DELETE FROM analytics_events WHERE created_at < now() - make_interval(days => $1)", ANALYTICS_RETENTION_DAYS).update();
        long leads = purgeLeads(db);
        if (leads > 0) LOG.info("unconverted leads purged n={}", leads);
        purgeCalls(db);
        // Java only (the import has no Rust side): brain's Drive photo index rows past their retention period (plan Q9).
        long photos = db.sql("DELETE FROM import_photo_index WHERE keep_until < current_date").update();
        if (photos > 0) LOG.info("imported photo index rows purged n={}", photos);
        // Deleted customers' unpaid checkouts keep their booking snapshot only while a late payment could still land.
        long snapshots = db.sql("""
                UPDATE checkouts c SET draft = NULL, virtual_account = NULL FROM users u
                         WHERE u.id = c.user_id AND u.deleted_at IS NOT NULL AND c.status <> 'paid' AND c.created_at < now() - interval '30 days'
                           AND (c.draft IS NOT NULL OR c.virtual_account IS NOT NULL)""").update();
        // A deleted customer's booking that was still open at deletion loses its personal fields once it is completed or cancelled.
        long closed = pseudonymiseClosedBookings(db, null);
        return new Report(otp, refresh, uploads, codes, analytics, snapshots, closed, legacyAi);
    }

    /** A lead without a booking goes after a year whatever its status: "converted" alone, or a deleted booking, keeps nothing. */
    public static long purgeLeads(JdbcClient db) {
        return Sql.on(db, "DELETE FROM leads WHERE booking_id IS NULL AND created_at < now() - make_interval(days => $1)",
                LEAD_RETENTION_DAYS).update();
    }

    /** Closes calls stuck ringing, then drops raw vendor signals and calls past their retention (rings and memos cascade). */
    public static void purgeCalls(JdbcClient db) {
        long stale = Sql.on(db, """
                UPDATE calls SET status = CASE WHEN program_answered_at IS NOT NULL THEN 'answered' ELSE 'unknown' END,
                                 connected_at = COALESCE(connected_at, program_answered_at)
                         WHERE status = 'ringing'
                           AND GREATEST(COALESCE(last_signal_at, started_at), program_answered_at) < now() - make_interval(hours => $1)""",
                STALE_RING_HOURS).update();
        long events = Sql.on(db, "DELETE FROM call_events WHERE received_at < now() - make_interval(days => $1)", CALL_EVENT_RETENTION_DAYS).update();
        long calls = Sql.on(db, "DELETE FROM calls WHERE started_at < now() - make_interval(days => $1)", CALL_RETENTION_DAYS).update();
        // The Centrex password hand-out log carries staff PC addresses and user agents: a year, like leads.
        long deliveries = Sql.on(db, "DELETE FROM desk_password_deliveries WHERE delivered_at < now() - make_interval(days => $1)",
                PASSWORD_DELIVERY_RETENTION_DAYS).update();
        if (stale + events + calls + deliveries > 0) {
            LOG.info("call desk retention stale_rings={} events={} calls={} password_deliveries={}", stale, events, calls, deliveries);
        }
    }

    /**
     * Only the replies the AI wrote: a staff message with no staff id and {@code body.ai}. Human staff, customer and
     * partner messages in the same thread never match. rust: retention.rs::purge_legacy_ai.
     */
    static long purgeLegacyAi(JdbcClient db) {
        return Sql.on(db, """
                DELETE FROM chat_messages WHERE sender = 'staff' AND sender_id IS NULL AND body ->> 'ai' = 'true'
                           AND created_at < now() - make_interval(days => $1)""", LEGACY_AI_RETENTION_DAYS).update();
    }

    /** What an erased manual-refund account reads as: never decrypted, so its reveal answers 404. */
    public static final String ERASED_ACCOUNT = "erased";

    /**
     * Strips the personal fields of a deleted customer's completed or cancelled bookings, their archived messages and their message events. Idempotent: a row is matched
     * only while it still holds personal fields. {@code user} limits the sweep to one customer; null sweeps all.
     */
    public static long pseudonymiseClosedBookings(JdbcClient db, UUID user) {
        // An import's revert log must neither keep nor bring back an erased customer's booking fields.
        Sql.on(db, """
                DELETE FROM import_log l USING bookings b WHERE l.kind = 'dst_update' AND l.dst_table = 'bookings' AND l.dst_id = b.id::text
                           AND b.user_id IN (SELECT id FROM users WHERE deleted_at IS NOT NULL) AND ($1::uuid IS NULL OR b.user_id = $1)""", user).update();
        long bookings = Sql.on(db, """
                UPDATE bookings SET
                           address = jsonb_build_object('district_code', district_code, 'size_pyeong', address -> 'size_pyeong', 'kind', address -> 'kind'),
                           answers = CASE WHEN answers IS NULL THEN NULL ELSE '{}'::jsonb END,
                           visit_notes = '{}'::jsonb, household = '{}'::jsonb, team_memo = '', depositor_name = NULL, extra_note = NULL
                         WHERE status IN ($1, $2)
                           AND (answers IS NOT NULL AND answers <> '{}'::jsonb OR address ->> 'road_address' IS NOT NULL
                                OR visit_notes <> '{}'::jsonb OR household <> '{}'::jsonb OR team_memo <> '' OR depositor_name IS NOT NULL
                                OR extra_note IS NOT NULL)
                           AND user_id IN (SELECT id FROM users WHERE deleted_at IS NOT NULL)
                           AND ($3::uuid IS NULL OR user_id = $3)""",
                BookingStatus.COMPLETED.asI16(), BookingStatus.CANCELLED.asI16(), user).update();
        // The same bookings' imported message logs (9031) hold names, addresses and amounts in the text.
        long archived = Sql.on(db, """
                UPDATE message_archive SET body = '', phone_masked = NULL, account_snapshot = NULL
                         WHERE (body <> '' OR phone_masked IS NOT NULL OR account_snapshot IS NOT NULL)
                           AND booking_id IN (SELECT id FROM bookings WHERE status IN ($1, $2)
                                                AND user_id IN (SELECT id FROM users WHERE deleted_at IS NOT NULL)
                                                AND ($3::uuid IS NULL OR user_id = $3))""",
                BookingStatus.COMPLETED.asI16(), BookingStatus.CANCELLED.asI16(), user).update();
        // Uzipsa only: team and office messages in the booking event log (9070) carry free text.
        long events = Sql.on(db, """
                UPDATE booking_events SET data = '{}'::jsonb, from_value = NULL, to_value = NULL
                         WHERE kind = 'message' AND (data <> '{}'::jsonb OR from_value IS NOT NULL OR to_value IS NOT NULL)
                           AND booking_id IN (SELECT id FROM bookings WHERE status IN ($1, $2)
                                                AND user_id IN (SELECT id FROM users WHERE deleted_at IS NOT NULL)
                                                AND ($3::uuid IS NULL OR user_id = $3))""",
                BookingStatus.COMPLETED.asI16(), BookingStatus.CANCELLED.asI16(), user).update();
        // Uzipsa only: a 추가금 event (M3.4) keeps its amounts; its reason is free text.
        events += Sql.on(db, """
                UPDATE booking_events SET data = data - 'note'
                         WHERE kind = 'money' AND data -> 'note' IS NOT NULL
                           AND booking_id IN (SELECT id FROM bookings WHERE status IN ($1, $2)
                                                AND user_id IN (SELECT id FROM users WHERE deleted_at IS NOT NULL)
                                                AND ($3::uuid IS NULL OR user_id = $3))""",
                BookingStatus.COMPLETED.asI16(), BookingStatus.CANCELLED.asI16(), user).update();
        // Uzipsa only: office notes (9101) are free text about the customer.
        long notes = Sql.on(db, """
                DELETE FROM booking_notes
                         WHERE booking_id IN (SELECT id FROM bookings WHERE status IN ($1, $2)
                                                AND user_id IN (SELECT id FROM users WHERE deleted_at IS NOT NULL)
                                                AND ($3::uuid IS NULL OR user_id = $3))""",
                BookingStatus.COMPLETED.asI16(), BookingStatus.CANCELLED.asI16(), user).update();
        // M2.4: the bank account and holder typed for a decided manual refund (the marker keeps the row a manual refund).
        long refunds = Sql.on(db, """
                UPDATE refund_requests SET bank_enc = $4, holder = NULL
                         WHERE bank_enc IS NOT NULL AND bank_enc <> $4 AND state <> 'pending'
                           AND booking_id IN (SELECT id FROM bookings WHERE status IN ($1, $2)
                                                AND user_id IN (SELECT id FROM users WHERE deleted_at IS NOT NULL)
                                                AND ($3::uuid IS NULL OR user_id = $3))""",
                BookingStatus.COMPLETED.asI16(), BookingStatus.CANCELLED.asI16(), user, ERASED_ACCOUNT).update();
        // Uzipsa only: the office texts' snapshot log (9120) holds the sent text.
        long texts = Sql.on(db, """
                UPDATE sms_sends SET rendered_body = '', account_snapshot = NULL
                         WHERE (rendered_body <> '' OR account_snapshot IS NOT NULL)
                           AND booking_id IN (SELECT id FROM bookings WHERE status IN ($1, $2)
                                                AND user_id IN (SELECT id FROM users WHERE deleted_at IS NOT NULL)
                                                AND ($3::uuid IS NULL OR user_id = $3))""",
                BookingStatus.COMPLETED.asI16(), BookingStatus.CANCELLED.asI16(), user).update();
        // Uzipsa only: the 검수 signer's name (M3.4); the signature file stays with the booking's record.
        long signs = Sql.on(db, """
                UPDATE inspection_signs SET signer_name = NULL WHERE signer_name IS NOT NULL
                           AND booking_id IN (SELECT id FROM bookings WHERE status IN ($1, $2)
                                                AND user_id IN (SELECT id FROM users WHERE deleted_at IS NOT NULL)
                                                AND ($3::uuid IS NULL OR user_id = $3))""",
                BookingStatus.COMPLETED.asI16(), BookingStatus.CANCELLED.asI16(), user).update();
        return bookings + archived + events + notes + refunds + texts + signs;
    }

    /** SQL condition: upload {@code u} is named in none of the reference tables. */
    static String unreferenced() {
        return UPLOAD_REFERENCE_TABLES.stream()
                .map(t -> "NOT EXISTS (SELECT 1 FROM " + t + " r WHERE to_jsonb(r)::text LIKE '%' || u.file || '%')")
                .collect(Collectors.joining(" AND "))
                // Uzipsa only: a contract names its document by upload id (9072), not by URL.
                + " AND NOT EXISTS (SELECT 1 FROM contracts c WHERE c.upload_id = u.id)"
                // Uzipsa only: the field flow's job photos and 검수 signatures (9240) name theirs by /files/ path.
                + " AND NOT EXISTS (SELECT 1 FROM job_photos r WHERE r.file = '/files/' || u.file)"
                + " AND NOT EXISTS (SELECT 1 FROM inspection_signs r WHERE r.file = '/files/' || u.file)"
                // Uzipsa only: the website's before/after photo pairs (9917).
                + " AND NOT EXISTS (SELECT 1 FROM website_showcase r WHERE '/files/' || u.file IN (r.before_file, r.after_file))";
    }

    private record UploadRow(UUID id, String file) {}

    /** Deletes uploads older than {@code days} that no record refers to. */
    static long purgeOrphanUploads(JdbcClient db, Path dir, int days) throws IOException {
        List<UploadRow> orphans = Sql.on(db, "SELECT u.id, u.file FROM uploads u WHERE u.created_at < now() - make_interval(days => $1) AND " + unreferenced(), days)
                .query((rs, n) -> new UploadRow(rs.getObject(1, UUID.class), rs.getString(2))).list();
        return removeUploads(db, dir, orphans);
    }

    /**
     * A deleted partner's own uploads and the profile photo the console put up for them, once nothing names them. Job
     * photos still in a completion report, case or chat stay with that record and its retention.
     */
    public static long purgeProUploads(JdbcClient db, Path dir, UUID pro, String photo) throws IOException {
        List<UploadRow> files = Sql.on(db, "SELECT u.id, u.file FROM uploads u WHERE ((u.owner_role = 'pro' AND u.owner_id = $1) OR $2 LIKE '%/' || u.file) AND "
                + unreferenced(), pro, photo).query((rs, n) -> new UploadRow(rs.getObject(1, UUID.class), rs.getString(2))).list();
        return removeUploads(db, dir, files);
    }

    /** The file goes first, then its row, so a failed file removal leaves the row for the next run. */
    private static long removeUploads(JdbcClient db, Path dir, List<UploadRow> files) throws IOException {
        long removed = 0;
        for (UploadRow f : files) {
            try {
                Files.delete(dir.resolve(f.file()));
            } catch (NoSuchFileException e) {
                // already gone: drop the row
            }
            Sql.on(db, "DELETE FROM uploads WHERE id = $1", f.id()).update();
            removed++;
        }
        return removed;
    }
}
