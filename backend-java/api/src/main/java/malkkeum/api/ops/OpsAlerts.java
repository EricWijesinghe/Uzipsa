package malkkeum.api.ops;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.backup.AuditExport;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations.Section;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.Sms;
import malkkeum.api.jobs.Jobs;
import malkkeum.api.routes.Brand;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Owner alerts. A pass every few minutes checks a handful of rules over the ops failure log, the backup status and
 * free disk. A firing rule goes to the owner's phone (SMS) and staff devices, then sits out a cooldown so one incident
 * sends one message per cooldown. Quiet hours (KST) hold everything until they end. rust: ops_alerts.rs.
 */
@Component
public class OpsAlerts {
    private static final Logger LOG = LoggerFactory.getLogger(OpsAlerts.class);
    public static final String JOB = "ops_alerts";
    public static final long EVERY_SECS = 300;
    public static final List<String> RULES = List.of("sms_failing", "push_failing", "payment_failing", "payment_stuck", "payment_mismatch",
            "social_failing", "auth_suspicious", "otp_volume", "backup_stale", "backup_offsite_failing", "backup_offsite_not_configured",
            "backup_uploads_failing", "disk_low", "unassigned_stale", "same_day_cancel", "tax_deadline", "payout_unconfirmed");
    public static final long COOLDOWN_HOURS = 6;
    private static final double OFFSITE_UNSET_ALERT_HOURS = 48.0;
    /** Hourly sign-in code sends (all numbers) that raise the owner's otp_volume alert. */
    public static final long OTP_GLOBAL_WARN_PER_HOUR = 3_000;
    /** Hard stop on hourly sign-in code sends: 10x the warn level. */
    public static final long OTP_GLOBAL_CEILING_PER_HOUR = 10 * OTP_GLOBAL_WARN_PER_HOUR;
    private static final String PREFS_KEY = "ops_alerts";
    private static final long SMS_WINDOW_MIN = 15;
    private static final long SMS_FAILURES = 3;
    private static final long PUSH_WINDOW_MIN = 30;
    private static final long PUSH_FAILURES = 5;
    private static final long PAYMENT_WINDOW_MIN = 15;
    private static final long PAYMENT_FAILURES = 3;
    private static final long STUCK_WINDOW_MIN = 60;
    private static final long MISMATCH_WINDOW_MIN = 24 * 60;
    private static final long DEAD_LETTER_WINDOW_MIN = 60;
    private static final long SOCIAL_WINDOW_MIN = 30;
    private static final long SOCIAL_FAILURES = 5;
    private static final List<String> SOCIAL_PROVIDERS = List.of("kakao", "naver", "google", "apple");
    private static final long AUTH_WINDOW_MIN = 60;
    private static final long AUTH_EVENTS = 5;
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final long CANCEL_MIN_BOOKINGS = 5;
    private static final int[] VAT_MONTHS = {1, 4, 7, 10};
    private static final int VAT_DAY = 25;
    /** rust: payout_sync.rs ALERT_AFTER_HOURS, UNCONFIRMED_AFTER_MINS. */

    private final JdbcClient db;
    private final Config cfg;
    private final Providers providers;
    private final Sms sms;

    public OpsAlerts(JdbcClient db, Config cfg, Providers providers, Sms sms) {
        this.db = db;
        this.cfg = cfg;
        this.providers = providers;
        this.sms = sms;
    }

    /** What the owner chose on the console's alert card. A missing rule is on. */
    public record Prefs(TreeMap<String, Boolean> rules, long quietStart, long quietEnd, String alertPhone) {
        public static Prefs defaults() { return new Prefs(new TreeMap<>(), 22, 7, null); }

        public boolean enabled(String rule) { return rules.getOrDefault(rule, true); }

        public Map<String, Object> toJson() { return Json.obj("rules", rules, "quiet_start", quietStart, "quiet_end", quietEnd, "alert_phone", alertPhone); }
    }

    /** Validates the console's input. Unknown rule keys are dropped; hours must be 0..=23. Throws the error code. */
    public static Prefs parseInput(Object v) {
        TreeMap<String, Boolean> rules = new TreeMap<>();
        for (String rule : RULES) if (Json.at(v, "rules", rule) instanceof Boolean on) rules.put(rule, on);
        Long start = hour(Json.at(v, "quiet_start"));
        Long end = hour(Json.at(v, "quiet_end"));
        if (start == null || end == null) throw new IllegalArgumentException("invalid_quiet_hours");
        String phone = null;
        String raw = Json.str(v, "alert_phone");
        if (raw != null && !RustStr.trim(raw).isEmpty()) {
            raw = RustStr.trim(raw);
            StringBuilder digits = new StringBuilder();
            boolean allowed = true;
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c >= '0' && c <= '9') digits.append(c);
                else if (c != '-' && c != ' ') allowed = false;
            }
            String d = digits.toString();
            // Korean mobiles only (010, 011, 016-019): never premium-rate 060 or landlines.
            boolean mobile = d.startsWith("01") && d.length() > 2 && "016789".indexOf(d.charAt(2)) >= 0;
            if (!allowed || !mobile || d.length() < 10 || d.length() > 11) throw new IllegalArgumentException("invalid_phone");
            phone = d;
        }
        return new Prefs(rules, start, end, phone);
    }

    private static Long hour(Object v) { return v instanceof Long h && h >= 0 && h <= 23 ? h : null; }

    /** True when {@code hour} is inside [start, end). A window such as 22..7 wraps midnight; equal bounds mean none. */
    public static boolean inQuietHours(long hour, long start, long end) {
        if (start == end) return false;
        if (start < end) return hour >= start && hour < end;
        return hour >= start || hour < end;
    }

    /** A rule may fire again only after the cooldown since its last message. */
    public static boolean due(Instant now, Instant lastSent) {
        return lastSent == null || Duration.between(lastSent, now).compareTo(Duration.ofHours(COOLDOWN_HOURS)) >= 0;
    }

    public record Finding(String rule, String title, String body) {}

    /** The rules that should fire now, before cooldown. */
    public static List<Finding> select(List<Finding> findings, Prefs prefs, Map<String, Instant> last, Instant now, boolean quiet) {
        if (quiet) return List.of();
        return findings.stream().filter(f -> prefs.enabled(f.rule()) && due(now, last.get(f.rule()))).toList();
    }

    private long count(List<String> integrations, long minutes) { return OpsStatus.failuresWithin(db, integrations, minutes); }

    /** Evaluates every rule against current data. */
    public List<Finding> evaluate() {
        List<Finding> out = new ArrayList<>();
        if (count(List.of("solapi"), SMS_WINDOW_MIN) >= SMS_FAILURES) {
            out.add(new Finding("sms_failing", "문자 발송이 계속 실패해요", "설정 > 문자(Solapi)에서 키와 발신번호를 확인하고 연결 테스트를 해 주세요."));
        }
        if (count(List.of("push"), PUSH_WINDOW_MIN) >= PUSH_FAILURES) {
            out.add(new Finding("push_failing", "앱 알림(푸시)이 계속 실패해요", "설정 > 앱 알림(Firebase) 키 파일을 확인하고 연결 테스트를 해 주세요."));
        }
        if (count(List.of("tosspayments", "tosspayments_webhook"), PAYMENT_WINDOW_MIN) >= PAYMENT_FAILURES) {
            out.add(new Finding("payment_failing", "결제 연동에 문제가 생겼어요", "설정 > 결제(토스페이먼츠)의 키와 웹훅 설정을 확인하세요. 고객 결제가 실패할 수 있어요."));
        }
        if (count(List.of("payment_stuck"), STUCK_WINDOW_MIN) >= 1) {
            out.add(new Finding("payment_stuck", "결제는 됐지만 자동 처리가 안 됐어요",
                    "토스페이먼츠 상점관리자 화면에서 해당 결제를 찾아 예약 생성 또는 환불 여부를 직접 확인하세요."));
        }
        if (count(List.of("sms_dead_letter"), DEAD_LETTER_WINDOW_MIN) >= 1) {
            out.add(new Finding("sms_dead_letter", "문자 발송이 끝내 실패했어요",
                    "고객에게 가지 못한 문자가 있어요. 설정 > 문자(Solapi)에서 키와 발신번호를 확인하고 연결 테스트를 해 주세요."));
        }
        if (count(List.of("payment_mismatch"), MISMATCH_WINDOW_MIN) >= 1) {
            out.add(new Finding("payment_mismatch", "PG 결제 내역이 우리 기록과 달라요",
                    "토스페이먼츠 상점관리자 화면에서 어제 결제 목록을 확인하고, 예약·결제 내역과 금액이 맞지 않는 건을 직접 확인하세요."));
        }
        if (count(SOCIAL_PROVIDERS, SOCIAL_WINDOW_MIN) >= SOCIAL_FAILURES) {
            out.add(new Finding("social_failing", "소셜 로그인이 계속 실패해요", "설정에서 카카오·네이버·구글·애플 로그인 키(클라이언트 ID)를 확인하세요."));
        }
        if (count(List.of("auth_abuse"), AUTH_WINDOW_MIN) >= AUTH_EVENTS) {
            out.add(new Finding("auth_suspicious", "로그인 시도가 비정상적으로 많아요",
                    "직원 로그인 또는 인증 번호에 반복 실패가 있어 잠금이 걸렸어요. 감사 로그에서 대상 계정과 시간을 확인하고, 본인이 아니면 비밀번호를 바꾸세요."));
        }
        out.addAll(otpVolume(db));
        out.addAll(payoutFindings(db));
        out.addAll(businessFindingsOrSkip());
        Finding job = jobFinding();
        if (job != null) out.add(job);
        Object backup = Ops.backupStatus(db);
        Double age = OpsStatus.backupAgeHours(backup, Instant.now());
        OpsStatus.Thresholds t = OpsStatus.thresholds(db, cfg);
        if (OpsStatus.backupLevel(age, t) == OpsStatus.Level.RED) {
            out.add(new Finding("backup_stale", "자동 백업이 기준 시간보다 오래 없어요",
                    "개발사에 백업 확인을 요청하세요. 외부 백업을 켜 두었다면 설정 > 외부 백업 (S3 호환)에서 연결 상태를 확인하세요."));
        }
        out.addAll(offsiteBackupFindings(db, providers.integ().has(Section.BACKUP)));
        out.addAll(auditFindings(db));
        OpsStatus.Disk disk = OpsStatus.diskUsage(cfg.uploadDir());
        if (disk != null && OpsStatus.diskLevel(disk.freePct(), t) == OpsStatus.Level.RED) {
            out.add(new Finding("disk_low", "서버 디스크 여유 공간이 기준보다 적어요", "오래된 백업 파일을 정리하거나 서버 디스크를 늘려 주세요."));
        }
        return out;
    }

    /** Sign-in code sends in the last hour across all numbers, at or over the warn level. */
    public static List<Finding> otpVolume(JdbcClient db) {
        long sent = db.sql("SELECT count(*) FROM otp_codes WHERE created_at > now() - interval '1 hour'").query(Long.class).single();
        if (sent < OTP_GLOBAL_WARN_PER_HOUR) return List.of();
        if (sent >= OTP_GLOBAL_CEILING_PER_HOUR) {
            return List.of(new Finding("otp_volume", "인증 번호 발송이 상한에 닿아 모든 로그인을 멈췄어요",
                    "한 시간 동안 인증 번호가 상한만큼 나가서, 지금은 가입한 고객과 파트너를 포함해 모든 번호에 인증 번호를 보내지 않아요. 한 시간이 지나 발송 수가 상한 아래로 내려가면 다시 보내요. 같은 IP나 번호에서 반복 요청이 없는지 확인하세요."));
        }
        return List.of(new Finding("otp_volume", "인증 번호 발송이 평소보다 많아요",
                "한 시간 동안 인증 번호가 아주 많이 나갔어요. 같은 IP나 번호에서 반복 요청이 없는지 확인하세요. 계속되면 문자 비용이 늘어나요."));
    }

    /** Business rules fail soft: a failed KPI query is logged and skipped, so the infrastructure alerts still run. */
    private List<Finding> businessFindingsOrSkip() {
        try {
            return businessFindings(db, cfg);
        } catch (RuntimeException e) {
            LOG.warn("business alert rules skipped: {}", e.toString());
            return List.of();
        }
    }

    /** Both offsite uploads: each rule is the status page's red rule as an owner alert; never set up is its own rule. */
    public static List<Finding> offsiteBackupFindings(JdbcClient db, boolean backupConfigured) {
        List<Finding> out = new ArrayList<>();
        Double unset = OpsStatus.offsiteUnsetHours(Ops.backupStatus(db), Instant.now());
        if (!backupConfigured && unset != null && unset > OFFSITE_UNSET_ALERT_HOURS) {
            out.add(new Finding("backup_offsite_not_configured", "외부 백업을 아직 설정하지 않았어요",
                    "설정 > 외부 백업 (S3 호환) 에서 저장소를 연결하고 연결 테스트를 해 주세요. 지금은 백업이 서버 안에만 있어요."));
        }
        offsiteFailure(db, out, Ops.PHOTOS_INTEGRATION, "backup_uploads_failing", "사진 외부 백업이 실패했어요",
                "설정 > 외부 백업에서 연결을 확인하고 연결 테스트를 해 주세요. 사진 파일이 아직 외부 저장소에 복사되지 않았어요.");
        offsiteFailure(db, out, "backup", "backup_offsite_failing", "데이터베이스 외부 백업이 실패했어요",
                "설정 > 외부 백업에서 연결을 확인하고 연결 테스트를 해 주세요. 데이터베이스 백업이 아직 외부 저장소에 복사되지 않았어요.");
        return out;
    }

    /**
     * The daily audit chain check and its offsite copy (AuditExport). Not in {@link #RULES}, so the owner cannot switch
     * them off, and the console's rule list stays the Rust one. Uzipsa only.
     */
    public static List<Finding> auditFindings(JdbcClient db) {
        List<Finding> out = new ArrayList<>();
        offsiteFailure(db, out, AuditExport.CHAIN, "audit_chain_broken", "감사 기록이 바뀌었을 수 있어요",
                "감사 기록의 해시 연결이 맞지 않아요. 누군가 데이터베이스에서 감사 기록을 고치거나 지웠을 수 있어요. 외부 저장소의 감사 기록 사본과 비교하도록 바로 개발사에 알려 주세요.");
        offsiteFailure(db, out, AuditExport.OFFSITE, "audit_offsite_failing", "감사 기록 외부 복사가 실패했어요",
                "설정 > 외부 백업에서 연결을 확인하고 연결 테스트를 해 주세요. 새 감사 기록이 아직 외부 저장소에 복사되지 않았어요.");
        return out;
    }

    private static void offsiteFailure(JdbcClient db, List<Finding> out, String integration, String rule, String title, String body) {
        Instant[] o = OpsStatus.lastOutcome(db, integration);
        if (OpsStatus.integrationLevel(true, o[0], o[1], Instant.now()) == OpsStatus.Level.RED) out.add(new Finding(rule, title, body));
    }

    /** Owner-toggleable business rules: unassigned confirmed bookings, a bad same-day cancel rate, and the VAT deadline. */
    // shortcut: VAT only, on the corporate quarterly months for everyone; withholding dates depend on the filing cycle.
    public static List<Finding> businessFindings(JdbcClient db, Config cfg) {
        List<Finding> out = new ArrayList<>();
        long hours = SettingsRegistry.getInt(db, cfg, "unassigned_alert_hours");
        if (OpsStatus.unassignedOlderThan(db, hours) > 0) {
            out.add(new Finding("unassigned_stale", "기사님이 정해지지 않은 예약이 있어요",
                    "확정된 예약 중 오래 배정되지 않은 건이 있어요. 예약 목록에서 기사님이나 팀을 지정해 주세요."));
        }
        long[] sameDay = OpsStatus.sameDayCancels(db);
        long pct = SettingsRegistry.getInt(db, cfg, "same_day_cancel_alert_pct");
        if (sameDayCancelHigh(sameDay[0], sameDay[1], pct)) {
            out.add(new Finding("same_day_cancel", "오늘 당일 취소가 많아요",
                    "오늘 방문 예정 예약의 당일 취소 비율이 기준보다 높아요. 취소 사유를 확인하고 기사님 배정을 점검하세요."));
        }
        long days = SettingsRegistry.getInt(db, cfg, "tax_deadline_remind_days");
        if (vatDeadlineDue(LocalDate.ofInstant(Instant.now(), KST), days)) {
            out.add(new Finding("tax_deadline", "부가가치세 신고 기한이 다가와요",
                    "부가가치세 신고 기한이 다가와요. 날짜는 사업자 유형에 따라 달라요. 법인은 1·4·7·10월 25일, 개인 일반과세자는 보통 1·7월 25일이에요. 세무 담당자와 확인하세요."));
        }
        return out;
    }

    /** Same-day cancels above the threshold percent, once the day has enough bookings for a rate to mean something. */
    public static boolean sameDayCancelHigh(long cancelled, long total, long thresholdPct) {
        return total >= CANCEL_MIN_BOOKINGS && cancelled * 100 > total * thresholdPct;
    }

    /** True on a VAT filing day or within {@code daysBefore} days ahead of one (same year's dates; the setting caps at 14). */
    public static boolean vatDeadlineDue(LocalDate today, long daysBefore) {
        for (int m : VAT_MONTHS) {
            long ahead = ChronoUnit.DAYS.between(today, LocalDate.of(today.getYear(), m, VAT_DAY));
            if (ahead >= 0 && ahead <= daysBefore) return true;
        }
        return false;
    }

    /** Payout alerts; stuck and failed are not owner-toggleable. rust: payout_sync.rs::{alert_counts, unconfirmed_count}. */
    static List<Finding> payoutFindings(JdbcClient db) {
        long[] counts = malkkeum.api.jobs.PayoutSync.alertCounts(db);
        long unconfirmed = malkkeum.api.jobs.PayoutSync.unconfirmedCount(db);
        List<Finding> out = new ArrayList<>();
        if (counts[0] > 0) {
            out.add(new Finding("payout_stuck", "정산 송금이 24시간 넘게 끝나지 않았어요",
                    "정산 > 송금 목록에서 해당 건을 찾아 상태 동기화를 눌러 주세요. 계속 대기 중이면 PG 관리자 화면을 확인하세요."));
        }
        if (unconfirmed > 0) {
            out.add(new Finding("payout_unconfirmed", "토스 정산 송금 결과를 확인하지 못했어요",
                    "정산 > 지급 내역에서 'Toss에서 확인하기'를 눌러 주세요. 확인되지 않으면 토스 상점관리자의 지급대행 내역을 보고 '송금되지 않았음을 확인'을 누를 수 있어요."));
        }
        if (counts[1] > 0) {
            out.add(new Finding("payout_failed", "정산 송금이 실패했어요", "정산 > 송금 목록에서 실패 사유와 기사님 계좌를 확인한 뒤 재시도하세요."));
        }
        return out;
    }

    /** Background job alert, not owner-toggleable: a stalled job means bookings, charges or notifications stop silently. */
    private static Finding jobFinding() {
        List<String> stalled = Jobs.stalled(Instant.now().getEpochSecond());
        if (stalled.isEmpty()) return null;
        LOG.error("background jobs stalled jobs={}", stalled);
        return new Finding("job_stalled", "자동 작업이 멈췄어요",
                "정기 결제, 알림, 노쇼 확인 같은 자동 작업이 한동안 성공하지 못했어요. 서버 로그를 확인한 뒤 서버를 다시 시작해 주세요.");
    }

    /** The saved prefs; a row serde cannot read gives the defaults. */
    public static Prefs loadPrefs(JdbcClient db) {
        Object v = Json.setting(db, PREFS_KEY);
        if (!(v instanceof Map<?, ?> m)) return Prefs.defaults();
        Prefs d = Prefs.defaults();
        TreeMap<String, Boolean> rules = d.rules();
        if (m.containsKey("rules")) {
            if (!(m.get("rules") instanceof Map<?, ?> r)) return Prefs.defaults();
            rules = new TreeMap<>();
            for (Map.Entry<?, ?> e : r.entrySet()) {
                if (!(e.getValue() instanceof Boolean b)) return Prefs.defaults();
                rules.put((String) e.getKey(), b);
            }
        }
        Long start = u32(m, "quiet_start", d.quietStart());
        Long end = u32(m, "quiet_end", d.quietEnd());
        if (start == null || end == null) return Prefs.defaults();
        Object phone = m.get("alert_phone");
        if (phone != null && !(phone instanceof String)) return Prefs.defaults();
        return new Prefs(rules, start, end, (String) phone);
    }

    /** A serde-default u32 field: absent is the default, anything but a u32 fails the whole row (null here). */
    private static Long u32(Map<?, ?> m, String k, long dflt) {
        if (!m.containsKey(k)) return dflt;
        return m.get(k) instanceof Long n && n >= 0 && n <= 0xFFFF_FFFFL ? n : null;
    }

    public static void savePrefs(JdbcClient db, Prefs prefs) {
        Sql.on(db, """
                INSERT INTO settings (key, value) VALUES ($1, $2)
                         ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()""", PREFS_KEY, Sql.jsonb(prefs.toJson())).update();
    }

    /** Business support phone (digits), the default alert number. */
    public static String businessPhone(JdbcClient db) {
        String p = Json.str(Json.setting(db, "business"), "support_phone");
        if (p == null) return null;
        String digits = p.chars().filter(c -> c >= '0' && c <= '9').collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        return digits.isEmpty() ? null : digits;
    }

    private Map<String, Instant> lastSent() {
        Map<String, Instant> out = new HashMap<>();
        db.sql("SELECT alert_key, last_sent_at FROM ops_alerts").query((rs, n) -> {
            out.put(rs.getString(1), rs.getObject(2, OffsetDateTime.class).toInstant());
            return null;
        }).list();
        return out;
    }

    private void markSent(String rule, Instant now) {
        Sql.on(db, """
                INSERT INTO ops_alerts (alert_key, last_sent_at) VALUES ($1, $2)
                         ON CONFLICT (alert_key) DO UPDATE SET last_sent_at = EXCLUDED.last_sent_at""", rule, now.atOffset(ZoneOffset.UTC)).update();
    }

    /** SMS to the owner (and, in Rust, the staff inbox event and push). Each channel logs its own failure. */
    // shortcut: no live staff event and no staff push yet; both need the realtime hub and FCM (phase 5). Add them with it.
    private void deliver(String phone, Finding f) {
        String brand = Brand.brandName(db);
        if (phone != null) {
            try {
                sms.send(phone, "[" + brand + "] " + f.title() + "\n" + f.body());
            } catch (RuntimeException e) {
                LOG.warn("ops alert sms failed rule={}: {}", f.rule(), e.toString());
            }
        }
    }

    /** One pass: evaluate, select, deliver, stamp. Returns how many rules fired. */
    public int runOnce() {
        Instant now = Instant.now();
        Prefs prefs = loadPrefs(db);
        if (inQuietHours(now.atOffset(KST).getHour(), prefs.quietStart(), prefs.quietEnd())) return 0;
        Ops.prune(db);
        List<Finding> findings = evaluate();
        List<Finding> chosen = select(findings, prefs, lastSent(), now, false);
        if (chosen.isEmpty()) return 0;
        String phone = prefs.alertPhone() != null ? prefs.alertPhone() : businessPhone(db);
        for (Finding f : chosen) {
            deliver(phone, f);
            markSent(f.rule(), now);
        }
        return chosen.size();
    }

    /** The job's pass: errors are logged and the loop goes on. Not leader-locked, as in Rust. */
    public boolean pass() {
        try {
            int fired = runOnce();
            if (fired > 0) LOG.warn("owner alerts sent fired={}", fired);
            return true;
        } catch (RuntimeException e) {
            LOG.warn("ops alert pass failed: {}", e.toString());
            return false;
        }
    }

    static String json(Prefs p) { return SerdeJson.write(p.toJson()); }
}
