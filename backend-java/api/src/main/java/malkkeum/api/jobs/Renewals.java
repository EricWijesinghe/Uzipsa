package malkkeum.api.jobs;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import malkkeum.api.routes.Brand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Renewal calendar (갱신 일정): one SMS to the owner 30 days and one 7 days before each item; the yearly keys test is
 * derived from {@code key_bundle_checks.verified_at}. rust: renewals.rs, plus ops_alerts.rs::{load_prefs, business_phone}
 * (the alert phone only).
 */
// shortcut: the text is queued in notification_outbox and sent by the text outbox job, without the immediate attempt
// sms_outbox::send spawns (RenewalsDbTest reads the queued row); switch to SmsOutbox.send if the reminder must go at once.
@Component
public class Renewals {
    private static final Logger LOG = LoggerFactory.getLogger(Renewals.class);
    public static final String JOB = "renewals";
    public static final long EVERY_SECS = 3600;
    public static final List<String> KINDS = List.of("domain", "domain_alias", "hosting", "apple", "solapi", "storage", "other");
    /** Ascending: the first one a date has reached is the nearest. */
    static final long[] THRESHOLDS = {7, 30};
    public static final String KEYS_TEST_ID = "keys_test";
    static final String KEYS_TEST_NAME = "비밀 키 사본 시험 업로드 (연 1회)";
    static final long KEYS_TEST_DAYS = 365;
    static final int NAME_MAX_CHARS = 80;
    static final int YEAR_MIN = 2000;
    static final int YEAR_MAX = 2100;
    private static final long KST_OFFSET_SECS = 9 * 3600;
    private static final long U32_MAX = 0xFFFF_FFFFL;

    /** One calendar item; {@code id} is a renewal row id or KEYS_TEST_ID. */
    public record Due(String id, String kind, String name, LocalDate dueOn) {}

    public record Input(String kind, String name, LocalDate dueOn) {}

    /** A create/update body refused with a fixed code. */
    public static final class Invalid extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final String code;

        Invalid(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    private final JdbcClient db;
    private final Sms sms;

    public Renewals(JdbcClient db, Sms sms) {
        this.db = db;
        this.sms = sms;
    }

    /** Validates a create or update body (any JSON value). */
    public static Input parseInput(Object v) {
        String kind = Json.str(v, "kind");
        if (kind == null || !KINDS.contains(kind)) throw new Invalid("invalid_kind");
        String raw = Json.str(v, "name");
        String name = raw == null ? null : RustStr.trim(raw);
        if (name == null || name.isEmpty() || name.codePointCount(0, name.length()) > NAME_MAX_CHARS) throw new Invalid("invalid_name");
        String d = Json.str(v, "due_on");
        Optional<LocalDate> due = d == null ? Optional.empty() : parseYmd(d);
        if (due.isEmpty() || due.get().getYear() < YEAR_MIN || due.get().getYear() > YEAR_MAX) throw new Invalid("invalid_due_on");
        return new Input(kind, name, due.get());
    }

    /** chrono `NaiveDate::parse_from_str(d, "%Y-%m-%d")`: %m and %d take one or two digits, %Y a signed year. */
    static Optional<LocalDate> parseYmd(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([+-]?\\d{1,9})-(\\d{1,2})-(\\d{1,2})").matcher(s);
        if (!m.matches()) return Optional.empty();
        try {
            return Optional.of(LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))));
        } catch (java.time.DateTimeException | NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** Calendar date in KST. */
    public static LocalDate kstToday(Instant now) { return LocalDate.ofInstant(now.plusSeconds(KST_OFFSET_SECS), ZoneOffset.UTC); }

    public static long daysLeft(LocalDate due, LocalDate today) { return ChronoUnit.DAYS.between(today, due); }

    /** The first threshold the date has reached that is not yet recorded as sent; null when none. */
    static Long thresholdDue(long left, List<Long> sent) {
        for (long t : THRESHOLDS) if (left <= t && !sent.contains(t)) return t;
        return null;
    }

    public static LocalDate keysTestDue(Instant verifiedAt) { return kstToday(verifiedAt).plusDays(KEYS_TEST_DAYS); }

    /** Every item on the calendar now: the renewal rows and, once a test has passed, the keys test. */
    public static List<Due> dueItems(JdbcClient db) {
        List<Due> items = new ArrayList<>(db.sql("SELECT id::text, kind, name, due_on FROM renewals ORDER BY due_on, created_at")
                .query((rs, n) -> new Due(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class))).list());
        db.sql("SELECT verified_at FROM key_bundle_checks WHERE id = 1").query((rs, n) -> rs.getObject(1, OffsetDateTime.class)).optional()
                .ifPresent(at -> items.add(new Due(KEYS_TEST_ID, KEYS_TEST_ID, KEYS_TEST_NAME, keysTestDue(at.toInstant()))));
        return items;
    }

    /** ops_alerts Prefs.alert_phone: the stored prefs decoded with serde defaults; prefs that do not decode count as unset. */
    static Optional<String> alertPhone(Object prefs) {
        if (!(prefs instanceof Map<?, ?> m)) return Optional.empty();
        Object rules = m.get("rules");
        if (rules != null && !(rules instanceof Map<?, ?> r && r.values().stream().allMatch(x -> x instanceof Boolean))) return Optional.empty();
        for (String k : List.of("quiet_start", "quiet_end")) {
            Object q = m.get(k);
            if (m.containsKey(k) && !(q instanceof Long n && n >= 0 && n <= U32_MAX)) return Optional.empty();
        }
        Object phone = m.get("alert_phone");
        if (phone != null && !(phone instanceof String)) return Optional.empty();
        return Optional.ofNullable((String) phone);
    }

    /** The business support phone, digits only; empty when unset. rust: ops_alerts::business_phone. */
    static Optional<String> businessPhone(JdbcClient db) {
        String p = Json.str(Json.setting(db, "business"), "support_phone");
        if (p == null) return Optional.empty();
        String digits = p.chars().filter(c -> c >= '0' && c <= '9').collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        return digits.isEmpty() ? Optional.empty() : Optional.of(digits);
    }

    private Optional<String> ownerPhone() {
        Optional<String> alert = alertPhone(Json.setting(db, "ops_alerts"));
        return alert.isPresent() ? alert : businessPhone(db);
    }

    static String whenText(long left) {
        if (left < 0) return "기한이 지났어요";
        if (left == 0) return "오늘이 기한이에요";
        return left + "일 남았어요";
    }

    private boolean remind(String phone, Due item, LocalDate today) {
        long left = daysLeft(item.dueOn(), today);
        List<Long> sent = Sql.on(db, "SELECT days::BIGINT FROM renewal_reminders WHERE item = $1 AND due_on = $2", item.id(), item.dueOn()).query(Long.class).list();
        Long threshold = thresholdDue(left, sent);
        if (threshold == null) return false;
        String text = "[" + Brand.brandName(db) + "] 갱신 알림: " + item.name() + " (" + item.dueOn() + ", " + whenText(left) + ")";
        sms.enqueue(Optional.empty(), phone, "renewal.due", text);
        for (long days : THRESHOLDS) {
            if (days < threshold) continue;
            Sql.on(db, "INSERT INTO renewal_reminders (item, due_on, days) VALUES ($1, $2, $3) ON CONFLICT DO NOTHING", item.id(), item.dueOn(), (short) days).update();
        }
        return true;
    }

    /** One pass. Without an owner phone nothing is sent or recorded. A failing item is logged and the rest still run. */
    public long runOnce() {
        Optional<String> phone = ownerPhone();
        if (phone.isEmpty()) return 0;
        LocalDate today = kstToday(Instant.now());
        long queued = 0;
        for (Due item : dueItems(db)) {
            try {
                if (remind(phone.get(), item, today)) queued++;
            } catch (RuntimeException e) {
                LOG.warn("renewal reminder failed item={}: {}", item.id(), e.toString());
            }
        }
        return queued;
    }
}
