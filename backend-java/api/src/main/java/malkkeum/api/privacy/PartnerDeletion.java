package malkkeum.api.privacy;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.SocialUnlink;
import malkkeum.api.jobs.Retention;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Partner account deletion: refused while a job is assigned or money is still owed, so nobody loses a visit or a payout.
 * History rows stay; personal data is wiped. Also the retention step that finishes deletions an Apple account-delete
 * had to defer. rust: routes/partner.rs::delete_pro, privacy.rs::finish_pending_partner_deletions.
 */
@Component
public class PartnerDeletion {
    private static final Logger LOG = LoggerFactory.getLogger(PartnerDeletion.class);

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final SocialUnlink unlink;

    public PartnerDeletion(JdbcClient db, TransactionTemplate tx, Config cfg, SocialUnlink unlink) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.unlink = unlink;
    }

    private record Deleted(List<SocialUnlink.Link> links, String photo) {}

    /** Deletes the partner {@code id}; 409 has_active_jobs / pending_payouts while work or money is open. */
    public void deletePro(UUID id) {
        Deleted d = tx.execute(s -> {
            Sql.on(db, "SELECT id FROM pros WHERE id = $1 FOR UPDATE", id).query((rs, n) -> 1).list();
            short assigned = BookingStatus.TEAM_ASSIGNED.asI16();
            boolean[] open = Sql.on(db, """
                    SELECT EXISTS (SELECT 1 FROM bookings WHERE pro_id = $1 AND status = %d),
                                    EXISTS (SELECT 1 FROM settlements WHERE pro_id = $1 AND state IN ('waiting_balance','pending','held'))""".formatted(assigned), id)
                    .query((rs, n) -> new boolean[] {rs.getBoolean(1), rs.getBoolean(2)}).single();
            if (open[0]) throw ApiError.conflict("has_active_jobs");
            if (open[1]) throw ApiError.conflict("pending_payouts");
            // Read before the identities are deleted below; the provider calls run after commit (no lock held over HTTP).
            List<SocialUnlink.Link> links = SocialUnlink.links(db, cfg.dataKey(), "pro", id);
            Sql.on(db, "UPDATE pros SET deleted_at = now(), status = 'suspended', name = '', team_name = '', phone = NULL WHERE id = $1", id).update();
            Sql.on(db, "DELETE FROM payout_accounts WHERE pro_id = $1", id).update();
            // The console profile and checklist: the pros row is only soft-deleted, so ON DELETE CASCADE never runs.
            // The payee number stays for the 지급명세서 of payouts already made.
            String photo = Sql.on(db, "SELECT photo_url FROM pro_profiles WHERE pro_id = $1", id)
                    .query((rs, n) -> rs.getString(1)).optional().orElse(null);
            Sql.on(db, "UPDATE pro_profiles SET photo_url = NULL, bio = '', emergency_contact_enc = NULL WHERE pro_id = $1", id).update();
            Sql.on(db, "DELETE FROM pro_verifications WHERE pro_id = $1", id).update();
            Sql.on(db, "DELETE FROM user_identities WHERE role = 'pro' AND subject_id = $1", id).update();
            Sql.on(db, """
                    UPDATE refresh_tokens SET revoked_at = now()
                             WHERE revoked_at IS NULL AND (subject = $1 OR subject IN (SELECT id FROM team_members WHERE pro_id = $1))""", id).update();
            Sql.on(db, "DELETE FROM push_tokens WHERE owner_id = $1 OR owner_id IN (SELECT id FROM team_members WHERE pro_id = $1)", id).update();
            Sql.on(db, """
                    DELETE FROM notifications WHERE (owner_role = 'pro' AND owner_id = $1) OR (owner_role = 'member' AND owner_id IN (SELECT id FROM team_members WHERE pro_id = $1))""",
                    id).update();
            Sql.on(db, "UPDATE team_members SET invite_status = 'removed', name = '', phone = '' WHERE pro_id = $1", id).update();
            return new Deleted(links, photo);
        });
        try {
            Retention.purgeProUploads(db, cfg.uploadDir(), id, d.photo());
        } catch (IOException | RuntimeException e) {
            LOG.warn("partner uploads not removed on deletion; the orphan purge retries them pro={} error={}", id, e.toString());
        }
        unlink.unlink("pro", id, d.links());
    }

    /**
     * Partners whose Apple ID was deleted while a job or payout was open are deleted once that clears. Still blocked ones
     * wait for the next run. Returns how many were deleted.
     */
    public long finishPending() {
        List<UUID> pending = db.sql("SELECT id FROM pros WHERE deletion_requested_at IS NOT NULL AND deleted_at IS NULL").query(UUID.class).list();
        long done = 0;
        for (UUID id : pending) {
            try {
                deletePro(id);
                done++;
            } catch (ApiError e) {
                if (e.status() != 409) throw e;
            }
        }
        return done;
    }
}
