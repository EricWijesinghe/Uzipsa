package malkkeum.api.marketing;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.i18n.I18n;
import malkkeum.api.integrations.Sms;
import malkkeum.api.jobs.Automation;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.Brand;
import malkkeum.api.routes.Consents;
import malkkeum.api.settingsregistry.SettingsRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Marketing under 정보통신망법: campaigns from the console and lifecycle nudges. Every advertising send passes one gate,
 * in this order: marketing consent, quiet hours (21:00-08:00 KST, 제50조), and the weekly frequency cap. SMS ads carry
 * the (광고) prefix and a 무료수신거부 line. The day-before reminder is transactional, so it skips this gate. rust:
 * marketing.rs (everything but the routes, which are in routes/MarketingRoutes).
 */
@Component
public class Marketing {
    private static final Logger LOG = LoggerFactory.getLogger(Marketing.class);
    public static final String JOB = "marketing";
    public static final long EVERY_SECS = 300;
    public static final int QUIET_START_HOUR = 21;
    public static final int QUIET_END_HOUR = 8;
    public static final List<String> CHANNELS = List.of("push", "sms");
    private static final long KST_OFFSET_HOURS = 9;
    private static final long NUDGE_BATCH = 500;
    private static final long RETRY_MINUTES = 10;
    private static final long DUE_BATCH = 20;
    private static final List<String> SUPPORTED_LOCALES = List.of("ko", "en");
    /** rust: providers/sms.rs TPL_REMINDER. */
    private static final String TPL_REMINDER = "booking.reminder";
    public static final String CAMPAIGN_COLS = "id, name, channel, title, body, audience, optout_number, status, scheduled_at, sent_at, created_at";

    private final JdbcClient db;
    private final Config cfg;
    private final Sms sms;
    private final Notify notify;

    public Marketing(JdbcClient db, Config cfg, Sms sms, Notify notify) {
        this.db = db;
        this.cfg = cfg;
        this.sms = sms;
        this.notify = notify;
    }

    private static LocalDateTime kst(Instant t) { return LocalDateTime.ofInstant(t, ZoneOffset.UTC).plusHours(KST_OFFSET_HOURS); }

    /** True inside the 21:00-08:00 KST window, when advertising is not allowed. */
    public static boolean quietHours(Instant t) {
        int h = kst(t).getHour();
        return h < QUIET_END_HOUR || h >= QUIET_START_HOUR;
    }

    /** True when a notification of this kind must be held: marketing kinds inside quiet hours. */
    public static boolean adSuppressed(String kind, Instant now) { return Consents.isMarketing(kind) && quietHours(now); }

    /** {@code t} itself outside quiet hours, otherwise the next 08:00 KST. */
    public static Instant nextSendTime(Instant t) {
        if (!quietHours(t)) return t;
        LocalDateTime local = kst(t);
        var day = local.getHour() >= QUIET_START_HOUR ? local.toLocalDate().plusDays(1) : local.toLocalDate();
        return day.atTime(QUIET_END_HOUR, 0).minusHours(KST_OFFSET_HOURS).toInstant(ZoneOffset.UTC);
    }

    /** Whether one advertising message may go to one customer now: consent, quiet hours, cap. */
    public sealed interface Gate {
        record Send() implements Gate {}
        record NoConsent() implements Gate {}
        record Defer(Instant at) implements Gate {}
        record Capped() implements Gate {}
    }

    public static Gate gate(boolean consent, long sentLastWeek, Instant now, long weeklyCap) {
        if (!consent) return new Gate.NoConsent();
        if (quietHours(now)) return new Gate.Defer(nextSendTime(now));
        if (sentLastWeek >= weeklyCap) return new Gate.Capped();
        return new Gate.Send();
    }

    /** Korean SMS advertising format: (광고) with the sender's name, then the opt-out line. */
    public static String smsAdText(String sender, String body, String optout) { return "(광고)[" + sender + "] " + body + "\n무료수신거부 " + optout; }

    /** Opt-out numbers are digits with optional hyphens, 9 to 12 digits. */
    public static boolean validOptout(String num) {
        long digits = num.chars().filter(c -> c >= '0' && c <= '9').count();
        return num.chars().allMatch(c -> (c >= '0' && c <= '9') || c == '-') && digits >= 9 && digits <= 12;
    }

    /** An audience segment (serde: internally tagged by "type", snake_case). */
    public sealed interface Segment {
        record LastBookingOlderThan(long days) implements Segment {}
        record NeverBooked() implements Segment {}
        record District(String code) implements Segment {}
        record Service(String code) implements Segment {}
        record Language(String locale) implements Segment {}
    }

    /** A segment list as serde reads Vec<Segment>; throws IllegalArgumentException on any shape error. */
    public static List<Segment> segments(Object v) {
        if (!(v instanceof List<?> l)) throw new IllegalArgumentException("audience");
        List<Segment> out = new ArrayList<>();
        for (Object e : l) {
            if (!(e instanceof Map<?, ?> m) || !(m.get("type") instanceof String type)) throw new IllegalArgumentException("segment");
            out.add(switch (type) {
                case "last_booking_older_than" -> {
                    if (!(m.get("days") instanceof Long d)) throw new IllegalArgumentException("days");
                    yield new Segment.LastBookingOlderThan(d);
                }
                case "never_booked" -> new Segment.NeverBooked();
                case "district" -> new Segment.District(str(m, "code"));
                case "service" -> new Segment.Service(str(m, "code"));
                case "language" -> new Segment.Language(str(m, "locale"));
                default -> throw new IllegalArgumentException("segment type");
            });
        }
        return out;
    }

    private static String str(Map<?, ?> m, String k) {
        if (!(m.get(k) instanceof String s)) throw new IllegalArgumentException(k);
        return s;
    }

    /** serde_json::to_value(Vec<Segment>). */
    public static List<Object> segmentsJson(List<Segment> segs) {
        List<Object> out = new ArrayList<>();
        for (Segment s : segs) {
            out.add(switch (s) {
                case Segment.LastBookingOlderThan x -> Json.obj("type", "last_booking_older_than", "days", x.days());
                case Segment.NeverBooked x -> Json.obj("type", "never_booked");
                case Segment.District x -> Json.obj("type", "district", "code", x.code());
                case Segment.Service x -> Json.obj("type", "service", "code", x.code());
                case Segment.Language x -> Json.obj("type", "language", "locale", x.locale());
            });
        }
        return out;
    }

    public static boolean segmentOk(Segment s) {
        return switch (s) {
            case Segment.LastBookingOlderThan x -> x.days() >= 1 && x.days() <= 3650;
            case Segment.NeverBooked x -> true;
            case Segment.District x -> codeOk(x.code());
            case Segment.Service x -> codeOk(x.code());
            case Segment.Language x -> SUPPORTED_LOCALES.contains(x.locale());
        };
    }

    private static boolean codeOk(String code) {
        int len = code.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        return len >= 1 && len <= 20 && code.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_');
    }

    /** SQL text and its binds, built as sqlx's QueryBuilder pushes them ($1, $2, ... in order). */
    public static final class Built {
        final StringBuilder sql = new StringBuilder();
        final List<Object> args = new ArrayList<>();

        public Built push(String s) {
            sql.append(s);
            return this;
        }

        public Built bind(Object v) {
            args.add(v);
            sql.append('$').append(args.size());
            return this;
        }

        public String sql() { return sql.toString(); }

        public Object[] args() { return args.toArray(); }
    }

    /** Base audience: live customers with a phone. Each segment narrows it with an AND. */
    public static void pushAudience(Built qb, List<Segment> segments) {
        qb.push("SELECT u.id, u.phone, u.locale FROM users u WHERE u.deleted_at IS NULL AND u.phone NOT LIKE 'deleted:%'");
        for (Segment seg : segments) {
            qb.push(" AND ");
            switch (seg) {
                case Segment.LastBookingOlderThan x -> qb.push(
                        "(SELECT max(b.visit_date) FROM bookings b WHERE b.user_id = u.id AND b.status BETWEEN 1 AND 3) < (now() AT TIME ZONE 'Asia/Seoul')::date - ")
                        .bind((int) x.days());
                case Segment.NeverBooked x -> qb.push("NOT EXISTS (SELECT 1 FROM bookings b WHERE b.user_id = u.id AND b.status BETWEEN 1 AND 3)");
                case Segment.District x -> qb.push("EXISTS (SELECT 1 FROM addresses a WHERE a.user_id = u.id AND a.deleted_at IS NULL AND a.district_code = ")
                        .bind(x.code()).push(")");
                case Segment.Service x -> qb.push("EXISTS (SELECT 1 FROM bookings b WHERE b.user_id = u.id AND b.service_code = ").bind(x.code()).push(")");
                // Archived languages read English, so the English segment covers every non-Korean account.
                case Segment.Language x when x.locale().equals("en") -> qb.push("u.locale <> 'ko'");
                case Segment.Language x -> qb.push("u.locale = ").bind(x.locale());
            }
        }
    }

    /** Latest marketing consent row is a grant for the current policy version. */
    public static void pushConsented(Built qb) {
        qb.push("EXISTS (SELECT 1 FROM (SELECT DISTINCT ON (kind) kind, granted, version FROM user_consents WHERE user_id = u.id ORDER BY kind, created_at DESC, id DESC) c WHERE c.kind = 'marketing' AND c.granted AND c.version = ");
        qb.bind(Consents.CONSENT_VERSION);
        qb.push(")");
    }

    record Target(UUID id, String phone) {}

    private List<Target> audience(List<Segment> segments) {
        Built qb = new Built();
        pushAudience(qb, segments);
        return Sql.on(db, qb.sql(), qb.args()).query((rs, n) -> new Target(rs.getObject(1, UUID.class), rs.getString(2))).list();
    }

    /** Copy for one advertising message. {@code kind} must start with {@code marketing.}. */
    record Copy(String kind, String title, String body, String optout) {}

    private long sentLastWeek(UUID user) {
        return Sql.on(db, "SELECT count(*) FROM marketing_sends WHERE user_id = $1 AND status = 'sent' AND created_at > now() - interval '7 days'", user)
                .query(Long.class).single();
    }

    /**
     * Runs the gate for one customer and one channel. Idempotent: a recorded dedupe key is never sent again. Capped
     * customers are not recorded, so a later pass can still reach them. Returns the deferral time, or null when done.
     */
    private Instant advertise(Target t, String channel, String scope, UUID campaign, Copy copy, Instant seam) {
        String key = scope + ":" + t.id() + ":" + channel;
        if (Sql.on(db, "SELECT 1::bigint FROM marketing_sends WHERE dedupe_key = $1", key).query(Long.class).optional().isPresent()) return null;
        boolean consent = Consents.marketingAllowed(db, t.id());
        long weekly = sentLastWeek(t.id());
        long cap = SettingsRegistry.getInt(db, cfg, "freq_cap_per_week");
        // Read the clock per customer: a long pass must not send at a time that was quiet when it started.
        Instant now = seam != null ? seam : Instant.now();
        String status;
        boolean send;
        switch (gate(consent, weekly, now, cap)) {
            case Gate.Defer d -> { return d.at(); }
            case Gate.Capped c -> { return null; }
            case Gate.NoConsent c -> { status = "skipped_consent"; send = false; }
            case Gate.Send s -> { status = "sent"; send = true; }
        }
        // Claim before sending: the unique key is the lock, so two passes never reach the same customer twice.
        int claimed = Sql.on(db, """
                INSERT INTO marketing_sends (dedupe_key, campaign_id, user_id, channel, status) VALUES ($1, $2, $3, $4, $5) ON CONFLICT (dedupe_key) DO NOTHING""",
                key, campaign, t.id(), channel, status).update();
        if (claimed == 1 && send) {
            String code = deliver(t, channel, copy, now);
            if (code != null) Sql.on(db, "UPDATE marketing_sends SET status = 'failed', error = $2 WHERE dedupe_key = $1", key, code).update();
        }
        return null;
    }

    /** Sends through the channel's provider; returns a fixed error code on failure, null on success. */
    private String deliver(Target t, String channel, Copy copy, Instant now) {
        switch (channel) {
            case "push" -> {
                // Advertising push carries the (광고) marker and how to opt out (정보통신망법 제50조).
                notify.notifyAt(Recipient.user(t.id()), copy.kind(), "(광고) " + copy.title(), copy.body() + "\n광고 수신은 설정 > 알림에서 끌 수 있어요",
                        Json.obj("marketing", true), now);
                return null;
            }
            case "sms" -> {
                try {
                    sms.send(t.phone(), smsAdText(Brand.shortBrand(db), copy.body(), copy.optout()));
                    return null;
                } catch (RuntimeException e) {
                    return "sms_failed";
                }
            }
            default -> {
                return "unknown_channel";
            }
        }
    }

    /** A campaigns row in serde form. */
    public static Map<String, Object> campaignRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return Json.obj("id", rs.getObject(1, UUID.class).toString(), "name", rs.getString(2), "channel", rs.getString(3), "title", rs.getString(4),
                "body", rs.getString(5), "audience", SerdeJson.parse(rs.getString(6)), "optout_number", rs.getString(7), "status", rs.getString(8),
                "scheduled_at", iso(rs, 9), "sent_at", iso(rs, 10), "created_at", iso(rs, 11));
    }

    private static String iso(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        OffsetDateTime t = rs.getObject(i, OffsetDateTime.class);
        return t == null ? null : t.toInstant().toString();
    }

    private Instant runCampaign(Map<String, Object> c, Instant seam) {
        List<Segment> segs;
        try {
            segs = segments(c.get("audience"));
        } catch (IllegalArgumentException e) {
            throw ApiError.internal("campaign audience", e);
        }
        UUID id = UUID.fromString((String) c.get("id"));
        Copy copy = new Copy("marketing.campaign", (String) c.get("title"), (String) c.get("body"), Optional.ofNullable((String) c.get("optout_number")).orElse(""));
        for (Target t : audience(segs)) {
            Instant at = advertise(t, (String) c.get("channel"), "campaign:" + id, id, copy, seam);
            if (at != null) return at;
        }
        return null;
    }

    private void reopen(UUID id, Instant at) {
        Sql.on(db, "UPDATE campaigns SET status = 'scheduled', scheduled_at = $2 WHERE id = $1", id, at.atOffset(ZoneOffset.UTC)).update();
    }

    /** Picks up due campaigns. One that hits quiet hours goes back to scheduled for 08:00 KST and resumes there. */
    public int dispatchDue() { return dispatchAt(null); }

    /** dispatchDue at an explicit instant ({@code seam}; null reads the clock), so quiet hours can be tested. */
    public int dispatchAt(Instant seam) {
        // A campaign still `sending` here was cut off by a crash or a deploy: the job runs one pass at a time, so re-open it.
        int resumed = db.sql("UPDATE campaigns SET status = 'scheduled' WHERE status = 'sending'").update();
        if (resumed > 0) LOG.warn("interrupted campaigns re-opened resumed={}", resumed);
        List<UUID> due = Sql.on(db, "SELECT id FROM campaigns WHERE status = 'scheduled' AND scheduled_at <= now() ORDER BY scheduled_at LIMIT 20")
                .query(UUID.class).list();
        int ran = 0;
        for (UUID id : due) {
            Optional<Map<String, Object>> claimed = Sql.on(db,
                    "UPDATE campaigns SET status = 'sending' WHERE id = $1 AND status = 'scheduled' RETURNING " + CAMPAIGN_COLS, id)
                    .query((rs, n) -> campaignRow(rs)).optional();
            if (claimed.isEmpty()) continue;
            ran++;
            try {
                Instant at;
                try {
                    at = runCampaign(claimed.get(), seam);
                } catch (RuntimeException e) {
                    LOG.warn("campaign run failed; retry in 10 minutes campaign={}: {}", id, e.toString());
                    reopen(id, Instant.now().plusSeconds(RETRY_MINUTES * 60));
                    continue;
                }
                if (at == null) Sql.on(db, "UPDATE campaigns SET status = 'sent', sent_at = now() WHERE id = $1", id).update();
                else reopen(id, at);
            } catch (RuntimeException e) {
                LOG.warn("campaign status update failed campaign={}: {}", id, e.toString());
            }
        }
        return ran;
    }

    public int runNudges() { return runNudgesAt(null); }

    /**
     * Re-booking nudge (N days after a completed visit, no later booking) and abandoned-quote nudge (requested 24-48 hours
     * ago, not paid). Push only, skipped in quiet hours ({@code seam} or the clock); the SQL windows use DB time.
     */
    public int runNudgesAt(Instant seam) {
        if (quietHours(seam != null ? seam : Instant.now())) return 0;
        long rebookDays = SettingsRegistry.getInt(db, cfg, "nudge_rebook_days");
        List<Target[]> rebook = Sql.on(db, """
                SELECT b.id, u.id, u.phone, u.locale FROM bookings b JOIN users u ON u.id = b.user_id
                         WHERE b.status = 3 AND b.visit_date = (now() AT TIME ZONE 'Asia/Seoul')::date - $1::int
                           AND u.deleted_at IS NULL AND u.phone NOT LIKE 'deleted:%'
                           AND NOT EXISTS (SELECT 1 FROM bookings n WHERE n.user_id = b.user_id AND n.status BETWEEN 0 AND 3 AND n.created_at > b.created_at)"""
                + " AND " + Automation.allowed("b") + " LIMIT $2", (int) rebookDays, NUDGE_BATCH).query((rs, n) -> nudgeRow(rs)).list();
        List<Target[]> quotes = Sql.on(db, """
                SELECT b.id, u.id, u.phone, u.locale FROM bookings b JOIN users u ON u.id = b.user_id
                         WHERE b.status = 0 AND b.created_at BETWEEN now() - interval '48 hours' AND now() - interval '24 hours'
                           AND u.deleted_at IS NULL AND u.phone NOT LIKE 'deleted:%'
                           AND NOT EXISTS (SELECT 1 FROM checkouts k WHERE k.booking_id = b.id AND k.status = 'paid')"""
                + " AND " + Automation.allowed("b") + " LIMIT $1", NUDGE_BATCH).query((rs, n) -> nudgeRow(rs)).list();
        int sent = 0;
        // Korean source text: the notice is translated into the recipient's language.
        Copy rebookCopy = new Copy("marketing.rebook", "다음 청소를 예약해 보세요", "지난번과 같은 조건으로 빠르게 예약할 수 있어요", "");
        Copy quoteCopy = new Copy("marketing.quote", "견적 요청이 아직 남아 있어요", "원하는 시간에 청소팀을 바로 받아 보세요", "");
        for (Target[] r : rebook) if (advertise(r[1], "push", "nudge:rebook:" + r[0].id(), null, rebookCopy, seam) == null) sent++;
        for (Target[] r : quotes) if (advertise(r[1], "push", "nudge:quote:" + r[0].id(), null, quoteCopy, seam) == null) sent++;
        return sent;
    }

    /** (booking id as a Target, customer). */
    private static Target[] nudgeRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Target[] {new Target(rs.getObject(1, UUID.class), null), new Target(rs.getObject(2, UUID.class), rs.getString(3))};
    }

    /**
     * Day-before reminder for confirmed or assigned bookings. Transactional, so no marketing gate. Claimed once per
     * booking through alert_sends. Korean customers get AlimTalk (SMS fallback); others get SMS.
     */
    // shortcut: the text is queued in the outbox; the immediate first attempt (sms_outbox::send's spawn) lands with the
    // notify_outbox job in phase 5.
    public int sendReminders() {
        record Due(UUID id, String number, String phone, String locale, UUID user) {}
        List<Due> rows = Sql.on(db, """
                SELECT b.id, b.number, u.phone, u.locale, b.user_id FROM bookings b JOIN users u ON u.id = b.user_id
                         WHERE b.status IN (1, 2) AND b.visit_date = (now() AT TIME ZONE 'Asia/Seoul')::date + 1
                           AND u.deleted_at IS NULL AND u.phone NOT LIKE 'deleted:%'
                           AND NOT EXISTS (SELECT 1 FROM alert_sends a WHERE a.dedupe_key = 'reminder:' || b.id::text)"""
                + " AND " + Automation.allowed("b") + " ORDER BY b.visit_date, b.start_hour LIMIT $1", NUDGE_BATCH)
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class))).list();
        int sent = 0;
        for (Due r : rows) {
            int claimed = Sql.on(db, "INSERT INTO alert_sends (dedupe_key) VALUES ($1) ON CONFLICT DO NOTHING", "reminder:" + r.id()).update();
            if (claimed == 0) continue;
            String title = I18n.tr(r.locale(), "내일 청소 예정이에요");
            try {
                if (r.locale().equals("ko")) {
                    sms.enqueueAlimtalk(Optional.of(r.user()), r.phone(), "booking.reminder", TPL_REMINDER, Brand.brandName(db), "내일 청소 예정이에요", r.number());
                } else {
                    sms.enqueue(Optional.of(r.user()), r.phone(), "booking.reminder", title + "\n" + r.number());
                }
                sent++;
            } catch (RuntimeException e) {
                LOG.warn("reminder not queued: {}", e.toString());
            }
        }
        return sent;
    }

    /** The job's pass: due campaigns, nudges, reminders. All three always run; the pass fails when any of them did. */
    public Void pass() {
        boolean ok = step("campaigns", this::dispatchDue) & step("nudges", this::runNudges) & step("reminders", this::sendReminders);
        if (!ok) throw new IllegalStateException("a marketing step failed");
        return null;
    }

    private static boolean step(String name, java.util.function.IntSupplier s) {
        try {
            s.getAsInt();
            return true;
        } catch (RuntimeException e) {
            LOG.warn("marketing step failed step={}: {}", name, e.toString());
            return false;
        }
    }
}
