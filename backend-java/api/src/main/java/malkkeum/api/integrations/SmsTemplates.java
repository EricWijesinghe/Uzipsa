package malkkeum.api.integrations;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.i18n.I18n;
import malkkeum.api.jobs.Automation;
import malkkeum.api.routes.Brand;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Office texts to a booking's customer (M2.3, migration 9120). Each kind has one Korean template in notify_templates and
 * an allow-list of {변수}. Bank details reach a text only through {은행} {계좌번호} {예금주}, filled at send time from a
 * verified account; a body holding an account-like run of digits is refused on save (and the seeds are checked in CI).
 */
public final class SmsTemplates {
    private SmsTemplates() {}

    public static final String LOCALE = "ko";
    public static final int MAX_TITLE_CHARS = 40;
    public static final int MAX_BODY_CHARS = 1000;
    public static final int THROTTLE_MINUTES = 15;
    /** Outbox kind prefix, so the status page can tell office texts from the alert texts. */
    public static final String OUTBOX_PREFIX = "sms.";

    public static final String BRAND = "업체명";
    public static final String CUSTOMER = "고객명";
    public static final String NUMBER = "예약번호";
    public static final String SCHEDULE = "청소일시";
    public static final String LEADER = "팀장명";
    public static final String DEPOSIT = "예약금";
    public static final String BALANCE = "잔금";
    public static final String EXTRA = "추가금";
    public static final String TOTAL = "총청구액";
    public static final String BANK = "은행";
    public static final String ACCOUNT = "계좌번호";
    public static final String HOLDER = "예금주";
    /** Server-made only (the intake token, M2.2); the console send has no value for it. */
    public static final String INTAKE_LINK = "기재사항링크";

    static final List<String> BASE = List.of(BRAND, CUSTOMER, NUMBER, SCHEDULE, LEADER, DEPOSIT, BALANCE, EXTRA, TOTAL);
    public static final List<String> ACCOUNT_VARS = List.of(BANK, ACCOUNT, HOLDER);
    static final List<String> MONEY_VARS = List.of(DEPOSIT, BALANCE, EXTRA, TOTAL);

    /** Kind -> its allowed variables, in console order. Account variables only where money is asked for. */
    public static final Map<String, List<String>> KINDS = kinds();

    private static Map<String, List<String>> kinds() {
        List<String> withAccount = Stream.concat(BASE.stream(), ACCOUNT_VARS.stream()).toList();
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("deposit_guide", withAccount);
        m.put("intake_request", Stream.concat(BASE.stream(), Stream.of(INTAKE_LINK)).toList());
        m.put("visit_guide", BASE);
        m.put("clean_info", BASE);
        m.put("inspection_request", BASE);
        m.put("balance_request", withAccount);
        m.put("complete", BASE);
        m.put("addon_promo", BASE);
        return java.util.Collections.unmodifiableMap(m);
    }

    /** Ten or more digits in a row, single spaces, dots or dashes between them allowed: an account (or phone) number. */
    public static final Pattern LITERAL_ACCOUNT = Pattern.compile("\\p{Nd}(?:[\\s.\\-]?\\p{Nd}){9,}");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]*)}");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M월 d일(E)", Locale.KOREAN);

    /** Values the console's live preview fills in. No sample has ten digits, so a preview never looks like a refusal. */
    public static Map<String, String> samples() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(BRAND, "우집사");
        m.put(CUSTOMER, "홍길동");
        m.put(NUMBER, "A1B2C3");
        m.put(SCHEDULE, "12월 5일(금) 9시");
        m.put(LEADER, "김팀장");
        m.put(DEPOSIT, "50,000");
        m.put(BALANCE, "250,000");
        m.put(EXTRA, "30,000");
        m.put(TOTAL, "280,000");
        m.put(BANK, "국민은행");
        m.put(ACCOUNT, "123-45-****");
        m.put(HOLDER, "김팀장");
        m.put(INTAKE_LINK, "https://example.com/i/sample");
        return m;
    }

    /** The {변수} names a text uses, in order of first use. */
    public static Set<String> used(String text) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = PLACEHOLDER.matcher(text);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /** One line ending, no other control characters. */
    public static String normalize(String text) { return text.replace("\r\n", "\n").replace('\r', '\n').strip(); }

    /** Why a template may not be saved, or empty when it may. Both texts already {@link #normalize}d. */
    public static Optional<String> problem(String kind, String title, String body) {
        List<String> allowed = KINDS.get(kind);
        if (allowed == null) return Optional.of("unknown_kind");
        if (title.isEmpty() || body.isEmpty()) return Optional.of("text_empty");
        if (title.codePointCount(0, title.length()) > MAX_TITLE_CHARS || body.codePointCount(0, body.length()) > MAX_BODY_CHARS)
            return Optional.of("text_too_long");
        if (title.contains("\n") || controls(title) || controls(body)) return Optional.of("invalid_text");
        if (LITERAL_ACCOUNT.matcher(title).find() || LITERAL_ACCOUNT.matcher(body).find()) return Optional.of("literal_account");
        Map<String, String> values = new LinkedHashMap<>();
        for (String v : allowed) values.put(v, v);
        try {
            I18n.fill(title, Map.of());
            I18n.fill(body, values);
        } catch (I18n.TemplateError e) {
            return Optional.of(e.code());
        }
        return Optional.empty();
    }

    private static boolean controls(String s) { return s.codePoints().anyMatch(c -> c != '\n' && Character.getType(c) == Character.CONTROL); }

    /** Fills a template with the samples (the console preview), or the template error code. */
    public static String preview(String body) {
        try {
            return I18n.fill(body, samples());
        } catch (I18n.TemplateError e) {
            throw ApiError.badRequest(e.code());
        }
    }

    /**
     * A text ready to queue: who gets it, the text, the text as logged (account masked), the account used, and the outbox
     * data that lets delivery put the number back ({@link SmsOutbox#ACCOUNT_ENC}).
     */
    public record Rendered(UUID userId, String phone, String text, String logged, Map<String, Object> account, Map<String, Object> outboxData) {}

    private record Facts(UUID userId, String phone, String name, boolean deleted, String number, LocalDate visitDate, int startHour, Long deposit,
            Long total, long extra, long discount, long paid, UUID proId, String balanceCollect, String brand, String leader, boolean allowed) {
        Facts collecting(String collect) {
            return collect == null ? this : new Facts(userId, phone, name, deleted, number, visitDate, startHour, deposit, total, extra, discount, paid,
                    proId, collect, brand, leader, allowed);
        }
    }

    /** The verified account a balance request may name: the assigned team leader's, approved and out of its cooldown. */
    static final String VERIFIED_LEADER_ACCOUNT = """
            SELECT pa.bank, pa.account_enc, pa.account_last4, pa.holder FROM payout_accounts pa JOIN pros p ON p.id = pa.pro_id
             WHERE pa.pro_id = $1 AND p.kind = 'crew' AND p.status <> 'suspended' AND pa.verified_at IS NOT NULL
               AND (pa.changed_at IS NULL OR (pa.approved_at >= pa.changed_at AND pa.approved_at <= now() - interval '24 hours'))""";

    /**
     * The booking's text of {@code kind}, filled with live values. {@code links} carries server-made links (intake). Fails
     * with a conflict code when the booking may not get it or a used value is missing.
     */
    public static Rendered render(JdbcClient db, byte[] dataKey, UUID booking, String kind, Map<String, String> links) {
        return render(db, dataKey, booking, kind, links, null);
    }

    /** As above, rendered as if {@code collect} (leader or office) collected the balance; null keeps the booking's own. */
    public static Rendered render(JdbcClient db, byte[] dataKey, UUID booking, String kind, Map<String, String> links, String collect) {
        List<String> allowed = Optional.ofNullable(KINDS.get(kind)).orElseThrow(() -> ApiError.badRequest("unknown_kind"));
        Facts f = facts(db, booking).collecting(collect);
        if (!f.allowed()) throw ApiError.conflict("automation_blocked");
        if (f.deleted()) throw ApiError.conflict("customer_deleted");
        String body = Sql.on(db, "SELECT body FROM notify_templates WHERE kind = $1 AND locale = $2", kind, LOCALE).query(String.class).optional()
                .orElseThrow(() -> ApiError.conflict("template_missing"));
        Set<String> used = used(body);
        Map<String, String> values = values(db, f, links);
        Map<String, Object> account = null;
        String fullNumber = null;
        Map<String, Object> outboxData = Map.of();
        if (used.stream().anyMatch(ACCOUNT_VARS::contains)) {
            String[] a = account(db, kind, f).orElseThrow(() -> ApiError.conflict("account_unverified"));
            fullNumber = Crypto.decrypt(dataKey, Crypto.Aad.PAYOUT_ACCOUNT, a[1]).orElseThrow(() -> ApiError.internal("cannot decrypt payout account", null));
            values.put(BANK, a[0]);
            values.put(ACCOUNT, fullNumber);
            values.put(HOLDER, a[3]);
            outboxData = Json.obj(SmsOutbox.ACCOUNT_ENC, a[1], SmsOutbox.ACCOUNT_MASK, maskOf(fullNumber));
            account = Json.obj("pro_id", f.proId().toString(), "bank", a[0], "account_last4", a[2], "holder", a[3]);
        }
        for (String v : used) {
            if (!allowed.contains(v)) throw ApiError.conflict("template_invalid");
            if (!values.containsKey(v)) throw ApiError.conflict(missing(v));
            // A leader's own profile name (or any other filled value) must not smuggle in an unchecked account number.
            if (!ACCOUNT_VARS.contains(v) && !v.equals(INTAKE_LINK) && LITERAL_ACCOUNT.matcher(values.get(v)).find())
                throw ApiError.conflict("value_invalid");
        }
        String text;
        try {
            text = I18n.fill(body, values);
        } catch (I18n.TemplateError e) {
            throw ApiError.conflict("template_invalid");
        }
        // LMS holds 2000 bytes (1000 Korean characters); a longer text would only dead-letter at Solapi.
        if (text.codePointCount(0, text.length()) > MAX_BODY_CHARS) throw ApiError.conflict("text_too_long");
        return new Rendered(f.userId(), f.phone(), text, mask(text, fullNumber), account, outboxData);
    }

    /** The conflict code for a used variable with no value. */
    static String missing(String variable) {
        if (variable.equals(LEADER)) return "leader_missing";
        if (MONEY_VARS.contains(variable)) return "amount_missing";
        if (variable.equals(INTAKE_LINK)) return "link_unavailable";
        return "template_invalid";
    }

    /** The text with the account number cut to its last four digits, for the log. */
    static String mask(String text, String account) {
        if (account == null || account.isEmpty()) return text;
        return text.replace(account, maskOf(account));
    }

    /** "****" and the account's last four digits. */
    static String maskOf(String account) {
        String digits = account.replaceAll("\\D", "");
        return "****" + (digits.length() <= 4 ? digits : digits.substring(digits.length() - 4));
    }

    private static Facts facts(JdbcClient db, UUID booking) {
        return Sql.on(db, """
                SELECT b.user_id, u.phone, u.name, u.deleted_at IS NOT NULL, b.number, b.visit_date, b.start_hour, b.deposit, COALESCE(b.final_price, b.list_price, b.estimate),
                       b.extra_amount, b.discount, b.paid_amount, b.pro_id, b.balance_collect, br.name, COALESCE(NULLIF(btrim(p.name), ''), NULLIF(btrim(p.team_name), '')),"""
                + Automation.allowed("b") + """
                  FROM bookings b JOIN users u ON u.id = b.user_id LEFT JOIN brands br ON br.id = b.brand_id LEFT JOIN pros p ON p.id = b.pro_id
                 WHERE b.id = $1""", booking)
                .query((rs, n) -> new Facts(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getString(5),
                        rs.getObject(6, LocalDate.class), rs.getInt(7), rs.getObject(8, Long.class), rs.getObject(9, Long.class), rs.getLong(10),
                        rs.getLong(11), rs.getLong(12), rs.getObject(13, UUID.class), rs.getString(14), rs.getString(15), rs.getString(16), rs.getBoolean(17)))
                .optional().orElseThrow(ApiError::notFound);
    }

    private static Map<String, String> values(JdbcClient db, Facts f, Map<String, String> links) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put(BRAND, f.brand() != null ? f.brand() : Brand.brandNameFor(db, LOCALE));
        v.put(CUSTOMER, f.name() == null ? "" : f.name());
        v.put(NUMBER, f.number());
        v.put(SCHEDULE, DAY.format(f.visitDate()) + " " + f.startHour() + "시");
        if (f.leader() != null) v.put(LEADER, f.leader());
        if (f.deposit() != null) v.put(DEPOSIT, won(f.deposit()));
        if (f.total() != null) {
            // What is still owed, as the daily settle counts it; a deposit not paid yet already counts as asked for.
            long credited = f.discount() + Math.max(f.paid(), f.deposit() == null ? 0 : f.deposit());
            v.put(BALANCE, won(Math.max(0, f.total() - credited)));
            v.put(TOTAL, won(Math.max(0, f.total() + f.extra() - credited)));
        }
        v.put(EXTRA, won(f.extra()));
        String link = links.get(INTAKE_LINK);
        if (link != null) v.put(INTAKE_LINK, link);
        return v;
    }

    /** [bank, account_enc, last4, holder] of the account this kind may name, if verified. Deposits wait for M2.4's office account. */
    private static Optional<String[]> account(JdbcClient db, String kind, Facts f) {
        boolean leaderCollects = f.balanceCollect() == null || f.balanceCollect().equals("leader");
        if (!kind.equals("balance_request") || !leaderCollects || f.proId() == null) return Optional.empty();
        return Sql.on(db, VERIFIED_LEADER_ACCOUNT, f.proId())
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)}).optional();
    }

    private static String won(long amount) { return String.format(Locale.ROOT, "%,d", amount); }

    /**
     * The one way an office text goes out: feature.sms.customer on, the booking passes {@link Automation}, the recipient
     * has not had this kind in the last {@value #THROTTLE_MINUTES} minutes. Queues the outbox row and the log row in one
     * transaction, then attempts the send. Returns the log row id.
     */
    public static long send(JdbcClient db, TransactionTemplate tx, byte[] dataKey, SmsOutbox outbox, UUID booking, String kind, UUID sentBy,
            Map<String, String> links) {
        return send(db, tx, dataKey, outbox, booking, kind, sentBy, links, null, s -> {});
    }

    /**
     * As above, rendered for {@code collect} (see render), with {@code inTx} run first in the send's transaction: what it
     * writes commits only with the queued text, and what it throws sends nothing.
     */
    public static long send(JdbcClient db, TransactionTemplate tx, byte[] dataKey, SmsOutbox outbox, UUID booking, String kind, UUID sentBy,
            Map<String, String> links, String collect, Consumer<TransactionStatus> inTx) {
        if (!Features.on(db, Features.SMS_CUSTOMER)) throw ApiError.conflict("sms_customer_off");
        Rendered r = render(db, dataKey, booking, kind, links, collect);
        long[] ids = tx.execute(s -> {
            inTx.accept(s);
            Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext($1))", "sms_send:" + r.userId() + ":" + kind).query((rs, n) -> 0).single();
            if (throttledUntil(db, r.userId(), kind).isPresent()) throw ApiError.quota("sms_throttled");
            long outboxId;
            try {
                // The outbox keeps the masked text and the number's ciphertext; the number is filled in only at delivery.
                outboxId = outbox.enqueue(Optional.of(r.userId()), r.phone(), OUTBOX_PREFIX + kind, new SmsOutbox.Message.Text(r.logged(), r.outboxData()));
            } catch (Sms.SmsError e) {
                throw ApiError.unavailable("sms_unconfigured");
            }
            long logId = Sql.on(db, """
                    INSERT INTO sms_sends (booking_id, user_id, kind, rendered_body, account_snapshot, outbox_id, sent_by)
                    VALUES ($1, $2, $3, $4, $5, $6, $7) RETURNING id""",
                    booking, r.userId(), kind, r.logged(), r.account() == null ? null : Sql.jsonb(r.account()), outboxId, sentBy).query(Long.class).single();
            return new long[] {outboxId, logId};
        });
        outbox.attempt(ids[0]);
        return ids[1];
    }

    /** When the recipient may next get {@code kind}, if a send in the last {@value #THROTTLE_MINUTES} minutes still holds it. */
    public static Optional<OffsetDateTime> throttledUntil(JdbcClient db, UUID user, String kind) {
        return Sql.on(db, """
                SELECT max(created_at) + make_interval(mins => $3) FROM sms_sends
                 WHERE user_id = $1 AND kind = $2 AND created_at > now() - make_interval(mins => $3)""", user, kind, THROTTLE_MINUTES)
                .query((rs, n) -> Optional.ofNullable(rs.getObject(1, OffsetDateTime.class))).single();
    }

    /** Kinds in order, each with its saved title and body and allowed variables (console list). */
    public static List<Map<String, Object>> listing(JdbcClient db) {
        List<String[]> rows = Sql.on(db, "SELECT kind, title, body FROM notify_templates WHERE locale = $1", LOCALE)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).list();
        List<Map<String, Object>> out = new ArrayList<>();
        KINDS.forEach((kind, vars) -> {
            String[] t = rows.stream().filter(r -> r[0].equals(kind)).findFirst().orElse(new String[3]);
            out.add(Json.obj("kind", kind, "title", t[1], "body", t[2], "variables", vars));
        });
        return out;
    }
}
