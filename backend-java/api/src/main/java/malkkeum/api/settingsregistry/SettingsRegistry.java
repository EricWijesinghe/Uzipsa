package malkkeum.api.settingsregistry;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owner-editable settings. Resolution order per key: the stored row ({@code settings.key = 'reg.<key>'}), then the
 * env seed from {@link Config}, then the compiled default. Writes are validated against the registry as a whole (all
 * or nothing), the order rules are checked on the resulting values, and each changed key gets an audit row in the same
 * transaction. rust: settings_registry.rs.
 */
public final class SettingsRegistry {
    private static final Logger LOG = LoggerFactory.getLogger(SettingsRegistry.class);
    private static final String STORAGE_PREFIX = "reg.";

    private SettingsRegistry() {}

    /** When a change takes effect. */
    public enum Applies {
        INSTANT("instant"), STORE_MANUAL("store_manual"), REBUILD("rebuild");

        final String wire;

        Applies(String wire) { this.wire = wire; }
    }

    /** DOWN: may only be lowered (a marketing cap). UP: may only be raised (a free-disk alert that fires sooner). */
    public enum Tighten {
        DOWN("down"), UP("up");

        final String wire;

        Tighten(String wire) { this.wire = wire; }
    }

    enum Type { INT, BOOL, TEXT }

    /** One key. Integers carry bounds, text carries a length cap; {@code dflt} is the compiled default in stored form. */
    public record Spec(String key, String group, Type type, long min, long max, Object dflt, Tighten tighten, Applies applies, boolean readOnly) {
        public Object defaultValue() { return dflt; }
    }

    private static Spec integer(String key, String group, long min, long max, long dflt) {
        return new Spec(key, group, Type.INT, min, max, dflt, null, Applies.INSTANT, false);
    }

    private static Spec flag(String key, String group, boolean dflt) {
        return new Spec(key, group, Type.BOOL, 0, 0, dflt, null, Applies.INSTANT, false);
    }

    private static Spec text(String key, String group, long maxChars, String dflt) {
        return new Spec(key, group, Type.TEXT, 0, maxChars, dflt, null, Applies.INSTANT, false);
    }

    private static Spec tightened(Spec s, Tighten t) {
        return new Spec(s.key(), s.group(), s.type(), s.min(), s.max(), s.dflt(), t, s.applies(), s.readOnly());
    }

    /** The shortest non-zero stale_account_days. */
    public static final long STALE_MIN_DAYS = 30;

    public static final List<String> GROUPS = List.of("business", "marketing", "points", "quality", "ops", "cutover", "access");

    public static final List<Spec> SPECS = List.of(
            integer("upload_daily_quota", "business", 1, 10_000, 100),
            integer("max_open_quote_requests", "business", 1, 1_000, 3),
            // Consult-first booking (V1): every service starts as a consultation, staff send the price and visit slot in
            // the chat (a payment request), the customer pays it in full. Off: fixed services are paid at booking.
            flag("consult_first", "business", true),
            integer("payment_request_hours", "business", 1, 720, 48),
            // The start hours staff may give a visit in a payment request (inclusive).
            integer("visit_hour_start", "business", 0, 23, 7),
            integer("visit_hour_end", "business", 0, 23, 20),
            // A paid visit without a partner becomes completed the day after its visit date.
            flag("auto_complete_visits", "business", true),
            integer("max_threads_per_day", "business", 1, 1_000, 10),
            tightened(integer("review_report_threshold", "business", 1, 50, 3), Tighten.UP),
            integer("noshow_grace_minutes", "business", 10, 240, 30),
            integer("upload_orphan_days", "business", 7, 365, 30),
            // Tell the search engines (IndexNow) when service or region pages change. Seeded on only for a public address.
            flag("seo.indexnow", "business", false),
            new Spec("reconcile_interval_secs", "business", Type.INT, 10, 3_600, 60L, null, Applies.REBUILD, true),
            tightened(integer("freq_cap_per_week", "marketing", 1, 7, 2), Tighten.DOWN),
            integer("nudge_rebook_days", "marketing", 7, 180, 30),
            tightened(integer("points_adjust_max", "points", 1, 1_000_000, 100_000), Tighten.DOWN),
            integer("quality_window_days", "quality", 7, 365, 90),
            integer("quality_on_time_grace_min", "quality", 0, 60, 15),
            // Off until the owner has a way to publish training and partners can finish it; then offers wait on it.
            flag("training_gate_enabled", "quality", false),
            tightened(integer("backup_stale_hours", "ops", 1, 168, 36), Tighten.DOWN),
            tightened(integer("backup_late_hours", "ops", 1, 168, 26), Tighten.DOWN),
            tightened(integer("disk_low_pct", "ops", 1, 50, 10), Tighten.UP),
            tightened(integer("disk_warn_pct", "ops", 1, 80, 20), Tighten.UP),
            // Business alerts (ops_alerts): tighten-only like the other alert thresholds.
            tightened(integer("unassigned_alert_hours", "ops", 1, 168, 24), Tighten.DOWN),
            tightened(integer("same_day_cancel_alert_pct", "ops", 5, 100, 30), Tighten.DOWN),
            tightened(integer("tax_deadline_remind_days", "ops", 1, 14, 7), Tighten.UP),
            flag("maintenance_on", "ops", false),
            text("maintenance_message", "ops", 200, ""),
            // Hands an old company system's bookings to this server's jobs and customer notices (Automation.allowed reads
            // the stored row only, so there is no env seed). Off until that system's cutover is signed off.
            flag("feature.cutover.brain", "cutover", false),
            flag("feature.cutover.cleanus", "cutover", false),
            flag("feature.cutover.counselor", "cutover", false),
            // M10.2 minimum sign-in factor per role (SignInPolicy; read only while feature.sign_in_choices is on). The admin
            // minimum is the developer's (critical); team accounts sign in with a phone code on a bound phone, their minimum
            // is whether that phone must also hold a PIN or fingerprint unlock.
            text("auth_min_admin", "access", 16, "password"),
            text("auth_min_staff", "access", 16, "password"),
            text("auth_min_team", "access", 16, "device"),
            // M10.5 stale accounts (jobs/StaleAccounts, while feature.access_review is on): days without activity before a
            // staff account is switched off, 0 = never. Admins are included only when the developer allows it.
            integer("stale_account_days", "ops", 0, 3_650, 0),
            flag("stale_includes_admins", "ops", false),
            // What a payment request asks for: the whole price (full, today's behaviour), or deposit_percent of it now and
            // the rest (잔금) after the work (percent). A coupon comes off the 잔금 first; points pay the 잔금 only.
            text("deposit_mode", "business", 16, "full"),
            integer("deposit_percent", "business", 1, 100, 10),
            // The screen signing in opens in the console: the home dashboard (the owner's choice), or 상담함 as DODA's
            // design v1.9 had it (then the 홈 row is not listed).
            text("console_home", "business", 16, "dashboard"));

    /**
     * Text keys that take one of a fixed set of words. Consultants cannot hold a passkey, and a team minimum of passkey
     * would shut out older Android phones, so only the admin minimum offers it.
     */
    public static final Map<String, List<String>> CHOICES = Map.of(
            "auth_min_admin", List.of("password", "totp", "passkey"),
            "auth_min_staff", List.of("password", "totp"),
            "auth_min_team", List.of("device", "unlock"),
            "deposit_mode", List.of("full", "percent"),
            "console_home", List.of("dashboard", "inbox"));

    /** Pairs whose order drives the alert levels: the first must stay below the second. */
    static final String[][] ORDERED_PAIRS = {
        {"backup_late_hours", "backup_stale_hours"}, {"disk_low_pct", "disk_warn_pct"}, {"visit_hour_start", "visit_hour_end"},
    };

    /**
     * Keys only the developer writes (with a step-up): maintenance mode, the backup and disk alerts, and every feature
     * switch (the cutover group), the admin sign-in minimum (it can lock admins out) and whether the stale-accounts job
     * may switch admins off. The rest are business settings
     * an admin keeps.
     */
    public static boolean critical(String key) {
        return key.startsWith("maintenance_") || key.startsWith("backup_") || key.startsWith("disk_") || key.startsWith("feature.")
                || key.equals("auth_min_admin") || key.equals("stale_includes_admins");
    }

    public static Spec find(String key) {
        for (Spec s : SPECS) if (s.key().equals(key)) return s;
        return null;
    }

    /** The env seed for keys that Config carries; the rest fall back to the compiled default. */
    static Object seed(Config cfg, String key) {
        return switch (key) {
            case "consult_first" -> cfg.consultFirst();
            case "upload_daily_quota" -> cfg.uploadDailyQuota();
            case "max_open_quote_requests" -> cfg.maxOpenQuoteRequests();
            case "max_threads_per_day" -> cfg.maxThreadsPerDay();
            case "review_report_threshold" -> cfg.reviewReportThreshold();
            case "noshow_grace_minutes" -> cfg.noshowGraceMinutes();
            case "upload_orphan_days" -> cfg.uploadOrphanDays();
            case "reconcile_interval_secs" -> cfg.reconcileIntervalSecs();
            case "seo.indexnow" -> !Config.isPrivateUrl(cfg.publicBaseUrl()) && cfg.publicBaseUrl().startsWith("https://");
            default -> null;
        };
    }

    /** Checks one proposed value and returns it in stored form. A failure carries a plain code the console maps to text. */
    public static Object validate(Spec spec, Object raw) {
        if (spec.readOnly()) throw ApiError.badRequest("read_only_setting");
        return switch (spec.type()) {
            case INT -> validateInt(spec, raw);
            case BOOL -> {
                if (raw instanceof Boolean b) yield b;
                throw ApiError.badRequest("invalid_input");
            }
            case TEXT -> {
                if (!(raw instanceof String s)) throw ApiError.badRequest("invalid_input");
                String t = RustStr.trim(s);
                if (t.codePointCount(0, t.length()) > spec.max()) throw ApiError.badRequest("out_of_range");
                if (CHOICES.containsKey(spec.key()) && !CHOICES.get(spec.key()).contains(t)) throw ApiError.badRequest("invalid_choice");
                yield t;
            }
        };
    }

    private static Object validateInt(Spec spec, Object raw) {
        if (!(raw instanceof Long n)) throw ApiError.badRequest("invalid_input"); // as_i64: no floats, nothing past i64
        if (n < spec.min() || n > spec.max()) throw ApiError.badRequest("out_of_range");
        // 0 turns the stale-accounts job off; anything else is at least a month, so an admin cannot use a short value
        // to switch off accounts (admins too, once the developer allowed that) that are merely away for a few days.
        if (spec.key().equals("stale_account_days") && n > 0 && n < STALE_MIN_DAYS) throw ApiError.badRequest("out_of_range");
        long dflt = (Long) spec.dflt();
        if (spec.tighten() == Tighten.DOWN && n > dflt) throw ApiError.badRequest("tighten_only");
        if (spec.tighten() == Tighten.UP && n < dflt) throw ApiError.badRequest("tighten_only");
        return n;
    }

    /** Where the value in use comes from. */
    enum Source { DB, ENV, DEFAULT }

    record Resolved(Object value, Source source) {}

    /** A stored value that no longer passes the registry is ignored (logged), so a hand-edited row cannot push a limit out of bounds. */
    static Resolved resolve(Spec spec, boolean hasStored, Object stored, Object seed) {
        if (hasStored) {
            try {
                return new Resolved(validate(spec, stored), Source.DB);
            } catch (ApiError e) {
                LOG.warn("stored setting fails the registry; using the fallback key={}", spec.key());
            }
        }
        return seed != null ? new Resolved(seed, Source.ENV) : new Resolved(spec.dflt(), Source.DEFAULT);
    }

    private static String storageKey(String key) { return STORAGE_PREFIX + key; }

    private static Object load(JdbcClient db, Config cfg, String key) {
        Spec spec = find(key);
        if (spec == null) throw ApiError.internal("unknown setting " + key, null);
        var raw = Sql.on(db, "SELECT value FROM settings WHERE key = $1", storageKey(key)).query(String.class).optional();
        return resolve(spec, raw.isPresent(), raw.map(SerdeJson::parse).orElse(null), seed(cfg, key)).value();
    }

    /** The effective integer value of one key, for handlers and jobs. */
    public static long getInt(JdbcClient db, Config cfg, String key) {
        if (load(db, cfg, key) instanceof Long n) return n;
        throw ApiError.internal("setting " + key + " is not an integer", null);
    }

    /** The effective on/off value of one flag key, for handlers and jobs. */
    public static boolean getFlag(JdbcClient db, Config cfg, String key) {
        if (load(db, cfg, key) instanceof Boolean b) return b;
        throw ApiError.internal("setting " + key + " is not a flag", null);
    }

    /** The effective text value of one text key, for handlers and jobs. */
    public static String getText(JdbcClient db, Config cfg, String key) {
        if (load(db, cfg, key) instanceof String s) return s;
        throw ApiError.internal("setting " + key + " is not text", null);
    }

    static List<Spec> groupSpecs(String group) {
        List<Spec> out = SPECS.stream().filter(s -> s.group().equals(group)).toList();
        if (out.isEmpty()) throw ApiError.notFound();
        return out;
    }

    private static String typeName(Type t) {
        return switch (t) {
            case INT -> "int";
            case BOOL -> "bool";
            case TEXT -> "text";
        };
    }

    static Map<String, Object> item(Spec spec, boolean hasStored, Object stored, Config cfg) {
        Resolved r = resolve(spec, hasStored, stored, seed(cfg, spec.key()));
        Map<String, Object> out = Json.obj("key", spec.key(), "type", typeName(spec.type()), "value", r.value(), "default", spec.dflt(),
                "tighten", spec.tighten() == null ? null : spec.tighten().wire, "applies", spec.applies().wire, "read_only", spec.readOnly(),
                "source", r.source().name().toLowerCase(java.util.Locale.ROOT));
        // Bounds as the console shows them: min/max for integers, max_length for text.
        if (spec.type() == Type.INT) {
            out.put("min", spec.min());
            out.put("max", spec.max());
        } else if (spec.type() == Type.TEXT) {
            out.put("max_length", spec.max());
            if (CHOICES.containsKey(spec.key())) out.put("choices", CHOICES.get(spec.key()));
        }
        return out;
    }

    /** Stored rows of these keys by bare key; a JSON null row is present with a null value (and then fails validation). */
    private static Map<String, Object> storedRows(JdbcClient db, List<Spec> specs) {
        String[] keys = specs.stream().map(s -> storageKey(s.key())).toArray(String[]::new);
        Map<String, Object> out = new HashMap<>();
        Sql.on(db, "SELECT key, value::text FROM settings WHERE key = ANY($1)", (Object) keys)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).list()
                .forEach(r -> out.put(r[0].substring(STORAGE_PREFIX.length()), SerdeJson.parse(r[1])));
        return out;
    }

    /** The console view of one group: every key with its value, bounds and where the value comes from. */
    public static Map<String, Object> groupView(JdbcClient db, Config cfg, String group) {
        List<Spec> specs = groupSpecs(group);
        Map<String, Object> stored = storedRows(db, specs);
        List<Object> items = new ArrayList<>();
        for (Spec s : specs) items.add(item(s, stored.containsKey(s.key()), stored.get(s.key()), cfg));
        return Json.obj("group", group, "items", items);
    }

    /** One planned change: the new stored value, or null to reset. */
    record Change(Spec spec, Object value) {}

    /** Maps each entry (in key order, as serde's map is) to its spec and validated value. Any failure rejects the whole group. */
    static List<Change> planChanges(List<Spec> specs, Map<String, Object> values) {
        List<Change> plan = new ArrayList<>();
        for (Map.Entry<String, Object> e : new java.util.TreeMap<>(values).entrySet()) {
            Spec spec = specs.stream().filter(s -> s.key().equals(e.getKey())).findFirst().orElseThrow(() -> ApiError.badRequest("unknown_setting"));
            plan.add(new Change(spec, e.getValue() == null ? null : validate(spec, e.getValue())));
        }
        return plan;
    }

    private static Map<String, Object> effectiveAfter(JdbcClient db, Config cfg, List<Spec> specs, List<Change> plan) {
        Map<String, Object> stored = storedRows(db, specs);
        Map<String, Object> after = new LinkedHashMap<>();
        for (Spec s : specs) after.put(s.key(), resolve(s, stored.containsKey(s.key()), stored.get(s.key()), seed(cfg, s.key())).value());
        for (Change c : plan) after.put(c.spec().key(), c.value() != null ? c.value() : resolve(c.spec(), false, null, seed(cfg, c.spec().key())).value());
        return after;
    }

    /** Rejects a group whose alert levels would never show: each lower threshold must stay below its pair. */
    static void checkOrder(Map<String, Object> after) {
        for (String[] pair : ORDERED_PAIRS) {
            if (after.get(pair[0]) instanceof Long lo && after.get(pair[1]) instanceof Long hi && lo >= hi) {
                throw ApiError.badRequest("threshold_order");
            }
        }
    }

    /** Applies one group's changes. null resets a key to its env seed or default. Nothing is written unless every entry passes. */
    public static Map<String, Object> saveGroup(JdbcClient db, TransactionTemplate tx, Config cfg, String group, UUID actor, Map<String, Object> values) {
        List<Spec> specs = groupSpecs(group);
        List<Change> plan = planChanges(specs, values);
        checkOrder(effectiveAfter(db, cfg, specs, plan));
        tx.executeWithoutResult(s -> {
            for (Change c : plan) {
                String skey = storageKey(c.spec().key());
                var old = Sql.on(db, "SELECT value::text FROM settings WHERE key = $1 FOR UPDATE", skey).query(String.class).optional().map(SerdeJson::parse);
                if (c.value() != null) {
                    Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = $2, updated_at = now()",
                            skey, Sql.jsonb(c.value())).update();
                } else {
                    Sql.on(db, "DELETE FROM settings WHERE key = $1", skey).update();
                }
                Map<String, Object> data = Json.obj("group", group, "old", old.orElse(null), "new", c.value());
                Sql.on(db, "INSERT INTO audit_log (actor_role, actor_id, action, target, data) VALUES ('staff', $1, 'settings.update', $2, $3)",
                        actor, c.spec().key(), Sql.jsonb(data)).update();
            }
        });
        return groupView(db, cfg, group);
    }

    /** Only staff admins may change limits; consultants may read them. */
    public static void ensureCanWrite(JdbcClient db, UUID actor) {
        if (Auth.liveStaffRole(db, actor) != Auth.Role.STAFF_ADMIN) throw ApiError.forbidden();
    }
}
