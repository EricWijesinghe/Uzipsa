package malkkeum.api.jobs;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Features;
import malkkeum.api.security.Owner;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * M10.5 stale accounts, once a day, one replica at a time, while feature.access_review is on and the setting
 * {@code stale_account_days} is above 0: a staff account with no sign-in, password change or session refresh for that
 * many days is switched off ({@code disabled_reason = 'stale'}), its sessions end, and the audit row
 * {@code staff.auto_disabled} names it. Never the developer, never an invite without a password, an admin only while the
 * developer allows it ({@code stale_includes_admins}). An admin switches the account back on with the usual
 * {@code POST /v1/admin/staff/{id}/active}. Team accounts are listed in the review but never switched off here.
 */
public final class StaleAccounts {
    public static final String JOB = "stale_accounts";
    public static final long EVERY_SECS = 86_400;
    public static final String DAYS_KEY = "stale_account_days";
    public static final String ADMINS_KEY = "stale_includes_admins";
    public static final String REASON = "stale";
    public static final String AUDIT = "staff.auto_disabled";

    /** The account's latest sign-in, password change or token refresh; its creation when it has none. NULLs are skipped. */
    public static final String LAST_ACTIVE = """
            GREATEST(s.created_at, s.last_login_at, s.password_changed_at,
                     (SELECT max(r.created_at) FROM refresh_tokens r WHERE r.subject = s.id))""";
    /** $1 days, $2 admins allowed. */
    private static final String STALE = "s.active AND NOT s.is_owner AND s.password_hash <> '' AND (s.role = 'consultant' OR ($2 AND s.role = 'admin')) AND "
            + LAST_ACTIVE + " < now() - make_interval(days => $1)";

    /** One account a pass would switch off. */
    public record Stale(UUID id, String name, String role, OffsetDateTime lastActive) {}

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;

    public StaleAccounts(JdbcClient db, Config cfg, TransactionTemplate tx) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
    }

    /** The accounts past {@code days} without activity, oldest first; none for 0 days. Reads only. */
    public static List<Stale> candidates(JdbcClient db, long days, boolean admins) {
        if (days <= 0) return List.of();
        return Sql.on(db, "SELECT s.id, s.name, s.role, " + LAST_ACTIVE + " FROM staff s WHERE " + STALE + " ORDER BY 4, 1", (int) days, admins)
                .query((rs, n) -> new Stale(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, OffsetDateTime.class))).list();
    }

    public static long days(JdbcClient db, Config cfg) { return SettingsRegistry.getInt(db, cfg, DAYS_KEY); }

    public static boolean admins(JdbcClient db, Config cfg) { return SettingsRegistry.getFlag(db, cfg, ADMINS_KEY); }

    /**
     * One pass. {@code dryRun} lists what it would switch off and changes nothing. Each account is switched off in its own
     * transaction with the rule checked again under the row lock, so a sign-in after the read keeps the account.
     */
    public List<Stale> pass(boolean dryRun) {
        if (!Features.on(db, Features.ACCESS_REVIEW)) return List.of();
        long days = days(db, cfg);
        boolean admins = admins(db, cfg);
        List<Stale> due = candidates(db, days, admins);
        if (dryRun) return due;
        List<Stale> done = new ArrayList<>();
        for (Stale s : due) {
            Boolean off = tx.execute(t -> {
                int n = Sql.on(db, "UPDATE staff s SET active = FALSE, disabled_reason = $4 WHERE s.id = $3 AND " + STALE, (int) days, admins, s.id(), REASON).update();
                if (n == 0) return false;
                Owner.endSessionsTx(db, s.id());
                return true;
            });
            if (!Boolean.TRUE.equals(off)) continue;
            Ops.audit(db, "system", null, AUDIT, s.id().toString(), Json.obj("days", days, "role", s.role(),
                    "last_active_at", s.lastActive() == null ? null : s.lastActive().toInstant().toString()));
            done.add(s);
        }
        return done;
    }
}
