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
// shortcut: only the keys the ported routes read (maintenance, upload_orphan_days and the booking-flow keys); no groups or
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

    /** Booking-flow flags (group business/quality): compiled default and, for consult_first, the env seed. */
    public static boolean getFlag(JdbcClient db, Config cfg, String key) {
        boolean fallback = switch (key) {
            case "consult_first" -> cfg.consultFirst();
            case "auto_complete_visits" -> true;
            case "training_gate_enabled" -> false;
            default -> getFlag(db, key);
        };
        Object stored = stored(db, key);
        if (stored != null) {
            if (stored instanceof Boolean b) return b;
            LOG.warn("stored setting fails the registry; using the fallback key={}", key);
        }
        return fallback;
    }

    /** min, max and fallback of the booking-flow integers. rust: SPECS + seed. */
    private static long[] intSpec(Config cfg, String key) {
        return switch (key) {
            case "max_open_quote_requests" -> new long[] {1, 1_000, cfg.maxOpenQuoteRequests()};
            case "payment_request_hours" -> new long[] {1, 720, 48};
            case "visit_hour_start" -> new long[] {0, 23, 7};
            case "visit_hour_end" -> new long[] {0, 23, 20};
            case "noshow_grace_minutes" -> new long[] {10, 240, cfg.noshowGraceMinutes()};
            case "upload_orphan_days" -> new long[] {ORPHAN_DAYS_MIN, ORPHAN_DAYS_MAX, cfg.uploadOrphanDays()};
            case "upload_daily_quota" -> new long[] {1, 10_000, cfg.uploadDailyQuota()};
            case "max_threads_per_day" -> new long[] {1, 1_000, cfg.maxThreadsPerDay()};
            default -> null;
        };
    }

    /**
     * The effective integer value of one key: the booking-flow integers, upload_orphan_days 7..=365 (env
     * UPLOAD_ORPHAN_DAYS), upload_daily_quota 1..=10000 (env UPLOAD_DAILY_QUOTA), max_threads_per_day 1..=1000 (env
     * MAX_CHAT_THREADS_PER_DAY).
     */
    public static long getInt(JdbcClient db, Config cfg, String key) {
        long[] bounds = intSpec(cfg, key);
        if (bounds == null) throw ApiError.internal("unknown setting " + key, null);
        Object stored = stored(db, key);
        if (stored != null) {
            if (stored instanceof Long n && n >= bounds[0] && n <= bounds[1]) return n;
            LOG.warn("stored setting fails the registry; using the fallback key={}", key);
        }
        return bounds[2];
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

    /** An integer key: bounds, default and the move a stored value may make from the default (tighten). */
    private record IntSpec(long min, long max, long fallback, int tighten) {}

    /** rust: settings_registry.rs SPECS (the keys the partner, review-report and quality paths read). */
    private static final java.util.Map<String, IntSpec> INTS = java.util.Map.of(
            "review_report_threshold", new IntSpec(1, 50, 3, 1),
            "quality_window_days", new IntSpec(7, 365, 90, 0),
            "quality_on_time_grace_min", new IntSpec(0, 60, 15, 0));

    /** rust: settings_registry::get_flag (the booking-flow flags, consult_first seeded from CONSULT_FIRST). */
    public static boolean flag(JdbcClient db, Config cfg, String key) { return getFlag(db, cfg, key); }

    /** rust: settings_registry::get for the keys in INTS (validate_int on the stored value, then the seed, then the default). */
    public static long number(JdbcClient db, Config cfg, String key) {
        IntSpec spec = INTS.get(key);
        if (spec == null) throw ApiError.internal("unknown setting " + key, null);
        Object stored = stored(db, key);
        if (stored != null) {
            boolean tightened = stored instanceof Long n && (spec.tighten() == 0 || (spec.tighten() > 0 ? n >= spec.fallback() : n <= spec.fallback()));
            if (stored instanceof Long n && n >= spec.min() && n <= spec.max() && tightened) return n;
            LOG.warn("stored setting fails the registry; using the fallback key={}", key);
        }
        return key.equals("review_report_threshold") ? cfg.reviewReportThreshold() : spec.fallback();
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
