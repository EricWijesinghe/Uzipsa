package malkkeum.api.core;

import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The audit record, the ops failure log and the backup status. rust: routes/mod.rs::audit, ops.rs::{auth_abuse, record,
 * write_outcome, record_failure, backup_status, offsite_unset_since, prune}.
 */
public final class Ops {
    private static final Logger LOG = LoggerFactory.getLogger(Ops.class);
    /** settings key of the last backup run (written by `api backup-upload`, read by the status page and the alert rules). */
    public static final String BACKUP_STATUS_KEY = "backup_status";
    /** ops_health key of the photo archive's offsite upload, kept apart from the database dump's `backup`. */
    public static final String PHOTOS_INTEGRATION = "backup-uploads";

    private Ops() {}

    /**
     * The uniform record of a personal-data reveal ({@code pii.reveal}: actor, target, field, reason), written beside the
     * reveal's own audit row so one filter lists every reveal. Pass the reveal's transaction client.
     */
    public static void piiReveal(JdbcClient db, String actorRole, UUID actorId, String target, String field, String reason) {
        audit(db, actorRole, actorId, "pii.reveal", target, Json.obj("field", field, "reason", reason));
    }

    /** Writes an audit record for any staff or money-moving action. Pass the transaction's client to commit it with the action. */
    public static void audit(JdbcClient db, String actorRole, UUID actorId, String action, String target, Object data) {
        Sql.on(db, "INSERT INTO audit_log (actor_role, actor_id, action, target, data) VALUES ($1,$2,$3,$4,$5)",
                actorRole, actorId, action, target, Sql.jsonb(data)).update();
    }

    /** Appends to the failure log that the alert rules count over time windows. */
    public static void recordFailure(JdbcClient db, String integration, String code) {
        Sql.on(db, "INSERT INTO ops_failures (integration, code) VALUES ($1, $2)", integration, code).update();
    }

    /**
     * One auth-abuse event ({@code code} says which: lockout, refresh reuse). Feeds the auth_suspicious alert. Best
     * effort: a failed log write must not change the auth answer the caller is about to give.
     */
    public static void authAbuse(JdbcClient db, String code) {
        try {
            recordFailure(db, "auth_abuse", code);
        } catch (RuntimeException e) {
            LOG.warn("ops auth_abuse record failed code={}: {}", code, e.toString());
        }
    }

    /** One integration outcome ({@code failure} null for success), written before the caller answers. A write failure only logs. */
    public static void record(JdbcClient db, String integration, String failure) {
        try {
            writeOutcome(db, integration, failure);
        } catch (RuntimeException e) {
            LOG.warn("ops record failed integration={}: {}", integration, e.toString());
        }
    }

    /** Stores one provider outcome ({@code failure} null for success, else a short code such as `unreachable`). Throws on a database error. */
    public static void writeOutcome(JdbcClient db, String integration, String failure) {
        if (failure == null) {
            Sql.on(db, """
                    INSERT INTO ops_health (integration, last_ok_at) VALUES ($1, now())
                                 ON CONFLICT (integration) DO UPDATE SET last_ok_at = now()""", integration).update();
            return;
        }
        Sql.on(db, """
                INSERT INTO ops_health (integration, last_fail_at, last_error) VALUES ($1, now(), $2)
                                 ON CONFLICT (integration) DO UPDATE SET last_fail_at = now(), last_error = EXCLUDED.last_error""",
                integration, failure).update();
        recordFailure(db, integration, failure);
    }

    /** The last backup status the backup command stored, or null. */
    public static Object backupStatus(JdbcClient db) { return Json.setting(db, BACKUP_STATUS_KEY); }

    /**
     * Offsite setup state for the status the upload step writes: the first time it was seen unset is kept while it stays
     * unset, and null once it is set up.
     */
    public static Object offsiteUnsetSince(Object prior, boolean unset, Instant now) {
        if (!unset) return null;
        return Json.at(prior, "offsite_unset_since") instanceof String s ? s : now.toString();
    }

    /** Keeps the failure log small (the longest alert window is a day) and drops stale realtime rows. */
    public static void prune(JdbcClient db) {
        db.sql("DELETE FROM ops_failures WHERE at < now() - interval '3 days'").update();
        db.sql("DELETE FROM ops_http_errors WHERE hour < now() - interval '3 days'").update();
        db.sql("DELETE FROM realtime_events WHERE created_at < now() - interval '10 minutes'").update();
        db.sql("DELETE FROM realtime_tickets WHERE expires_at < now()").update();
    }
}
