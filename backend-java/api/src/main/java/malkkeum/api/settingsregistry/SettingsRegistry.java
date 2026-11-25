package malkkeum.api.settingsregistry;

import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.SerdeJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Owner-editable settings stored under {@code reg.<key>} in {@code settings}: a stored value that still passes the
 * registry wins, else the compiled default. rust: settings_registry.rs (load / resolve / validate).
 */
// shortcut: only the keys the public routes read (maintenance_on, maintenance_message, upload_orphan_days); no groups or
// writes. Port SPECS whole with the console phase.
public final class SettingsRegistry {
    private static final Logger LOG = LoggerFactory.getLogger(SettingsRegistry.class);
    private static final String STORAGE_PREFIX = "reg.";
    private static final int MAINTENANCE_MESSAGE_MAX = 200;
    private static final long ORPHAN_DAYS_MIN = 7;
    private static final long ORPHAN_DAYS_MAX = 365;

    private SettingsRegistry() {}

    public static boolean getFlag(JdbcClient db, String key) {
        if (!key.equals("maintenance_on")) throw ApiError.internal("unknown setting " + key, null);
        Object stored = stored(db, key);
        if (stored != null) {
            if (stored instanceof Boolean b) return b;
            LOG.warn("stored setting fails the registry; using the fallback key={}", key);
        }
        return false;
    }

    /** The effective integer value of one key. upload_orphan_days: 7..=365, env seed UPLOAD_ORPHAN_DAYS, default 30. */
    public static long getInt(JdbcClient db, Config cfg, String key) {
        if (!key.equals("upload_orphan_days")) throw ApiError.internal("unknown setting " + key, null);
        Object stored = stored(db, key);
        if (stored != null) {
            if (stored instanceof Long n && n >= ORPHAN_DAYS_MIN && n <= ORPHAN_DAYS_MAX) return n;
            LOG.warn("stored setting fails the registry; using the fallback key={}", key);
        }
        return cfg.uploadOrphanDays();
    }

    public static String getText(JdbcClient db, String key) {
        if (!key.equals("maintenance_message")) throw ApiError.internal("unknown setting " + key, null);
        Object stored = stored(db, key);
        if (stored != null) {
            if (stored instanceof String s) {
                String t = s.strip();
                if (t.codePointCount(0, t.length()) <= MAINTENANCE_MESSAGE_MAX) return t;
            }
            LOG.warn("stored setting fails the registry; using the fallback key={}", key);
        }
        return "";
    }

    /** The stored JSON value, or null when the row is missing. A JSON null counts as stored (and fails validation). */
    private static Object stored(JdbcClient db, String key) {
        var raw = db.sql("SELECT value FROM settings WHERE key = ?").param(STORAGE_PREFIX + key).query(String.class).optional();
        if (raw.isEmpty()) return null;
        Object v = SerdeJson.parse(raw.get());
        return v == null ? JSON_NULL : v;
    }

    private static final Object JSON_NULL = new Object();
}
