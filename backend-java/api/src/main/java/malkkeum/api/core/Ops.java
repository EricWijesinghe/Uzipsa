package malkkeum.api.core;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The audit record and the ops failure log. rust: routes/mod.rs::audit, ops.rs::{auth_abuse, record, write_outcome, record_failure}. */
public final class Ops {
    private static final Logger LOG = LoggerFactory.getLogger(Ops.class);

    private Ops() {}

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
            if (failure == null) {
                Sql.on(db, """
                        INSERT INTO ops_health (integration, last_ok_at) VALUES ($1, now())
                                     ON CONFLICT (integration) DO UPDATE SET last_ok_at = now()""", integration).update();
            } else {
                Sql.on(db, """
                        INSERT INTO ops_health (integration, last_fail_at, last_error) VALUES ($1, now(), $2)
                                         ON CONFLICT (integration) DO UPDATE SET last_fail_at = now(), last_error = EXCLUDED.last_error""",
                        integration, failure).update();
                recordFailure(db, integration, failure);
            }
        } catch (RuntimeException e) {
            LOG.warn("ops record failed integration={}: {}", integration, e.toString());
        }
    }
}
