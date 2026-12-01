package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.i18n.I18n;
import malkkeum.api.integrations.Sms;
import malkkeum.api.privacy.PartnerDeletion;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.postgresql.util.PGobject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Partner account: profile, preferences (services/areas/schedule), team, payout account, settlements, reviews, quality
 * card, threads and the data export. rust: routes/partner.rs (+ quality.rs::partner_read).
 */
@RestController
public class PartnerRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(PartnerRoutes.class);
    static final long MAX_TEAM = 30;
    static final int MAX_NAME_CHARS = 40;
    static final int MAX_SERVICES = 20;
    static final int DISTRICT_DIGITS = 5;
    static final int MIN_ACCOUNT_DIGITS = 8;
    static final int MAX_ACCOUNT_DIGITS = 20;
    static final int LAST_DIGITS = 4;
    /** rust: routes/me.rs::SUPPORTED_LOCALES. */
    static final List<String> SUPPORTED_LOCALES = List.of("ko", "en");

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final AuthRoutes auth;
    private final Sms sms;
    private final PartnerDeletion deletion;

    public PartnerRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, AuthRoutes auth, Sms sms, PartnerDeletion deletion) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.auth = auth;
        this.sms = sms;
        this.deletion = deletion;
    }

    private ResponseEntity<byte[]> scalar(String rustSql, Object... args) {
        return Http.json(200, SerdeJson.parse(Sql.on(db, rustSql, args).query(String.class).single()));
    }

    /** 열람 요구 for partners: profile, team, payout account (bank and last 4 only), jobs and settlements. */
    @GetMapping("/v1/partner/export")
    public ResponseEntity<byte[]> export(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        return scalar("""
                SELECT jsonb_build_object(
                          'exported_at', now(),
                          'profile', (SELECT jsonb_build_object('phone', phone, 'name', name, 'team_name', team_name, 'status', status, 'locale', locale, 'created_at', created_at) FROM pros WHERE id = $1),
                          'team', (SELECT COALESCE(jsonb_agg(jsonb_build_object('name', name, 'phone', phone, 'role', role, 'invite_status', invite_status, 'created_at', created_at)), '[]'::jsonb) FROM team_members WHERE pro_id = $1),
                          'payout_account', (SELECT jsonb_build_object('bank', bank, 'account_last4', account_last4, 'holder', holder) FROM payout_accounts WHERE pro_id = $1),
                          'jobs', (SELECT COALESCE(jsonb_agg(jsonb_build_object('number', b.number, 'service_code', b.service_code, 'visit_date', b.visit_date, 'status', b.status, 'final_price', b.final_price, 'created_at', b.created_at) ORDER BY b.created_at), '[]'::jsonb) FROM bookings b WHERE b.pro_id = $1),
                          'settlements', (SELECT COALESCE(jsonb_agg(to_jsonb(st) ORDER BY st.created_at), '[]'::jsonb) FROM settlements st WHERE st.pro_id = $1)
                        )""", a.id());
    }

    /** Refused while a job is assigned or money is still owed to them; history rows stay, personal data is wiped. */
    @DeleteMapping("/v1/partner/me")
    public ResponseEntity<byte[]> deleteAccount(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        deletion.deletePro(a.id());
        return Http.json(200, Json.obj("ok", true));
    }

    @GetMapping("/v1/partner/me")
    public ResponseEntity<byte[]> profile(HttpServletRequest req) { return profileOf(guard.pro(req).id()); }

    private ResponseEntity<byte[]> profileOf(UUID id) {
        return scalar("""
                SELECT jsonb_build_object('id', p.id, 'name', p.name, 'team_name', p.team_name, 'phone', p.phone, 'phone_verified', (p.phone IS NOT NULL), 'status', p.status, 'fee_bps', p.fee_bps, 'locale', p.locale,
                           'pending_payout', (SELECT COALESCE(sum(net), 0) FROM settlements WHERE pro_id = p.id AND state IN ('pending','waiting_balance')),
                           'rating', (SELECT round(avg(rating)::numeric, 2) FROM reviews WHERE pro_id = p.id AND NOT hidden),
                           'review_count', (SELECT count(*) FROM reviews WHERE pro_id = p.id AND NOT hidden)) FROM pros p WHERE p.id = $1""", id);
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record PhoneBind(@Req String phone, @Req String code) {}

    /** Binds a phone proven by a login code to the pro and to their owner team row. */
    @PostMapping("/v1/partner/me/phone")
    public ResponseEntity<byte[]> bindPhone(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        PhoneBind b = GrowthRoutes.body(req, PhoneBind.class);
        String phone = Auth.normalizePhone(b.phone()).orElseThrow(() -> ApiError.badRequest("invalid_phone"));
        auth.consumeOtp(phone, b.code());
        try {
            tx.executeWithoutResult(s -> {
                Sql.on(db, "UPDATE pros SET phone = $2 WHERE id = $1", a.id(), phone).update();
                Sql.on(db, "UPDATE team_members SET phone = $2 WHERE pro_id = $1 AND role = 'owner'", a.id(), phone).update();
            });
        } catch (DuplicateKeyException e) {
            throw ApiError.conflict("phone_taken");
        }
        return profileOf(a.id());
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record ProfilePatch(String name, String teamName, String locale) {}

    @PatchMapping("/v1/partner/me")
    public ResponseEntity<byte[]> updateProfile(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        ProfilePatch p = GrowthRoutes.body(req, ProfilePatch.class);
        if (tooLong(p.name()) || tooLong(p.teamName()) || (p.locale() != null && !SUPPORTED_LOCALES.contains(p.locale()))) {
            throw ApiError.badRequest("invalid_profile");
        }
        Sql.on(db, "UPDATE pros SET name = COALESCE($2, name), team_name = COALESCE($3, team_name), locale = COALESCE($4, locale) WHERE id = $1",
                a.id(), p.name(), p.teamName(), p.locale()).update();
        if (p.name() != null) Sql.on(db, "UPDATE team_members SET name = $2 WHERE pro_id = $1 AND role = 'owner'", a.id(), p.name()).update();
        return profileOf(a.id());
    }

    private static boolean tooLong(String v) { return v != null && v.codePointCount(0, v.length()) > MAX_NAME_CHARS; }

    @GetMapping("/v1/partner/prefs")
    public ResponseEntity<byte[]> getPrefs(HttpServletRequest req) { return prefsOf(guard.pro(req).id()); }

    private ResponseEntity<byte[]> prefsOf(UUID id) { return scalar("SELECT to_jsonb(pp) - 'pro_id' FROM partner_prefs pp WHERE pro_id = $1", id); }

    /** {@code notify: Value} is required but may be null (serde reads a present null as Value::Null). */
    @JsonNaming(SnakeCaseStrategy.class)
    record Prefs(@Req List<String> services, @Req List<String> districts, @Req List<Short> weekdays, @Req List<String> dayParts,
            @Req List<LocalDate> daysOff, @com.fasterxml.jackson.annotation.JsonProperty("notify") JsonNode notifySettings) {}

    @PutMapping("/v1/partner/prefs")
    public ResponseEntity<byte[]> putPrefs(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        Body.Parsed parsed = Body.struct(req, Prefs.class);
        Prefs p = Body.bind(parsed.node(), Prefs.class);
        if (!parsed.node().has("notify")) throw Body.invalid(); // serde: missing field `notify`
        boolean nulls = java.util.stream.Stream.of(p.services(), p.districts(), p.weekdays(), p.dayParts(), p.daysOff()).anyMatch(l -> l.contains(null));
        if (nulls) throw Body.invalid(); // serde: a null element of a Vec<String/i16/NaiveDate> is a type error
        parsed.end();
        boolean ok = p.weekdays().stream().allMatch(d -> d != null && d >= 0 && d < 7)
                && p.dayParts().stream().allMatch(d -> "morning".equals(d) || "afternoon".equals(d))
                && p.districts().stream().allMatch(d -> d != null && d.length() == DISTRICT_DIGITS && d.chars().allMatch(c -> c >= '0' && c <= '9'))
                && p.services().size() <= MAX_SERVICES
                && p.notifySettings() != null && p.notifySettings().isObject();
        if (!ok) throw ApiError.badRequest("invalid_prefs");
        Sql.on(db, "UPDATE partner_prefs SET services=$2, districts=$3, weekdays=$4, day_parts=$5, days_off=$6, notify=$7 WHERE pro_id=$1",
                a.id(), p.services().toArray(String[]::new), p.districts().toArray(String[]::new), p.weekdays().toArray(Short[]::new),
                p.dayParts().toArray(String[]::new), dateArray(p.daysOff()), Sql.jsonb(SerdeJson.parse(p.notifySettings().toString()))).update();
        return prefsOf(a.id());
    }

    /** A Vec&lt;NaiveDate&gt; bound as date[] (the JDBC driver has no LocalDate arrays). */
    static PGobject dateArray(List<LocalDate> days) {
        PGobject o = new PGobject();
        o.setType("date[]");
        try {
            o.setValue("{" + String.join(",", days.stream().map(LocalDate::toString).toList()) + "}");
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    @GetMapping("/v1/partner/team")
    public ResponseEntity<byte[]> team(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        return scalar("SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'name', name, 'phone', phone, 'role', role, 'invite_status', invite_status) ORDER BY role DESC, created_at), '[]') FROM team_members WHERE pro_id = $1 AND invite_status <> 'removed'",
                a.id());
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Invite(@Req String name, @Req String phone) {}

    @PostMapping("/v1/partner/team")
    public ResponseEntity<byte[]> invite(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        Invite i = GrowthRoutes.body(req, Invite.class);
        String phone = Auth.normalizePhone(i.phone()).orElseThrow(() -> ApiError.badRequest("invalid_phone"));
        if (RustStr.trim(i.name()).isEmpty() || i.name().codePointCount(0, i.name().length()) > MAX_NAME_CHARS) throw ApiError.badRequest("invalid_name");
        long count = Sql.on(db, "SELECT count(*) FROM team_members WHERE pro_id = $1 AND invite_status <> 'removed'", a.id()).query(Long.class).single();
        if (count >= MAX_TEAM) throw ApiError.conflict("team_full");
        // A new or revived invite waits for the platform owner; an already approved member keeps their approval.
        UUID id = Sql.on(db, """
                INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1,$2,$3,'member','pending_approval')
                         ON CONFLICT (pro_id, phone) DO UPDATE SET name = $2,
                           invite_status = CASE WHEN team_members.invite_status = 'active' THEN 'active' ELSE 'pending_approval' END
                         RETURNING id""", a.id(), RustStr.trim(i.name()), phone).query(UUID.class).single();
        String text = I18n.tr(I18n.localeOf(db, Recipient.pro(a.id())), "팀원으로 초대됐어요. 파트너 앱을 설치해 주세요.");
        sendText(phone, "team.invite", text, "team invite text not queued");
        return Http.json(200, Json.obj("id", id.toString()));
    }

    /** sms_outbox::send: queued as a due row; a failure is logged, never the request's. */
    // shortcut: no immediate attempt in the background; the notify_outbox job (not yet in Java) sends the row.
    void sendText(String phone, String kind, String text, String what) {
        try {
            sms.enqueue(Optional.empty(), phone, kind, text);
        } catch (RuntimeException e) {
            LOG.warn("{} error={}", what, e.toString());
        }
    }

    @DeleteMapping("/v1/partner/team/{id}")
    public ResponseEntity<byte[]> removeMember(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.pro(req);
        UUID id = AuthRoutes.pathUuid(idText);
        int r = Sql.on(db, "UPDATE team_members SET invite_status = 'removed' WHERE id = $1 AND pro_id = $2 AND role = 'member'", id, a.id()).update();
        if (r == 0) throw ApiError.notFound();
        // Ends the member's sessions: refresh is refused and an open socket closes at its next check.
        Sql.on(db, "UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND revoked_at IS NULL", id).update();
        Sql.on(db, "UPDATE bookings SET assignee_id = (SELECT id FROM team_members WHERE pro_id = $2 AND role = 'owner') WHERE assignee_id = $1 AND status = "
                + BookingStatus.TEAM_ASSIGNED.asI16(), id, a.id()).update();
        return Http.json(200, Json.obj("ok", true));
    }

    @GetMapping("/v1/partner/payout-account")
    public ResponseEntity<byte[]> getAccount(HttpServletRequest req) { return accountOf(guard.pro(req).id()); }

    private ResponseEntity<byte[]> accountOf(UUID id) {
        Optional<String> v = Sql.on(db, "SELECT jsonb_build_object('bank', bank, 'account_last4', account_last4, 'holder', holder, 'verified_at', verified_at) FROM payout_accounts WHERE pro_id = $1", id)
                .query(String.class).optional();
        return Http.json(200, v.map(SerdeJson::parse).orElse(null));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Account(@Req String bank, @Req String accountNumber, @Req String holder) {}

    /** A bank account as typed: bank and holder trimmed, the number as digits only (400 invalid_account otherwise). */
    record TypedAccount(String bank, String digits, String holder) {
        String last4() { return digits.substring(digits.length() - LAST_DIGITS); }
    }

    static TypedAccount typedAccount(String bank, String number, String holder) {
        String digits = number.chars().filter(c -> c >= '0' && c <= '9')
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        if (digits.length() < MIN_ACCOUNT_DIGITS || digits.length() > MAX_ACCOUNT_DIGITS || RustStr.trim(bank).isEmpty() || RustStr.trim(holder).isEmpty()) {
            throw ApiError.badRequest("invalid_account");
        }
        return new TypedAccount(RustStr.trim(bank), digits, RustStr.trim(holder));
    }

    /**
     * Stores a payee account change (M2.4 maker-checker): unverified until an admin other than {@code changedBy}
     * approves it with a step-up ({@link PayeeAccountRoutes}); payouts use it 24 h after that approval. {@code changedBy}
     * is the staff member who typed it, null when the payee did. Dev mode verifies at once.
     */
    static void storeAccountChange(JdbcClient db, Config cfg, UUID pro, TypedAccount t, UUID changedBy) {
        Instant verified = cfg.devMode() ? Instant.now() : null;
        Sql.on(db, """
                INSERT INTO payout_accounts (pro_id, bank, account_enc, account_last4, holder, verified_at, changed_at, changed_by) VALUES ($1,$2,$3,$4,$5,$6,now(),$7)
                                 ON CONFLICT (pro_id) DO UPDATE SET bank=$2, account_enc=$3, account_last4=$4, holder=$5, verified_at=$6,
                                    changed_at=now(), changed_by=$7, approved_by=NULL, approved_at=NULL""",
                pro, t.bank(), Crypto.encrypt(cfg.dataKey(), Crypto.Aad.PAYOUT_ACCOUNT, t.digits()), t.last4(), t.holder(), Bookings.odt(verified), changedBy).update();
    }

    /**
     * Changing the account clears verification until an admin approves it (maker-checker); dev mode verifies at once.
     * Uzipsa only: the cleared approval also stops customer texts naming the account until it is approved and 24 h have passed.
     */
    @PutMapping("/v1/partner/payout-account")
    public ResponseEntity<byte[]> putAccount(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        Account x = GrowthRoutes.body(req, Account.class);
        storeAccountChange(db, cfg, a.id(), typedAccount(x.bank(), x.accountNumber(), x.holder()), null);
        return accountOf(a.id());
    }

    /** Newest first; keyset cursor over (created_at, id). */
    @GetMapping("/v1/partner/settlements")
    public ResponseEntity<byte[]> settlements(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        Query q = Query.parse(req.getQueryString());
        long limit = Paging.pageLimit(q);
        Paging.TsId c = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        List<Object> rows = jsonRows("""
                SELECT to_jsonb(x) FROM (SELECT st.id, st.booking_id, st.gross, st.fee, st.net, st.payout_date, st.state, st.paid_at, st.created_at, b.service_code, b.visit_date, b.number
                         FROM settlements st JOIN bookings b ON b.id = st.booking_id WHERE st.pro_id = $1
                           AND ($2::timestamptz IS NULL OR (st.created_at, st.id) < ($2, $3)) ORDER BY st.created_at DESC, st.id DESC LIMIT $4) x ORDER BY x.created_at DESC, x.id DESC""",
                a.id(), Bookings.odt(c.ts()), c.id(), limit);
        return Paging.paged(rows, limit, r -> r, r -> jsonRowCursor(r, "created_at", "id"));
    }

    /** Newest first; keyset cursor over (created_at, booking_id). */
    @GetMapping("/v1/partner/reviews")
    public ResponseEntity<byte[]> reviews(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        Query q = Query.parse(req.getQueryString());
        long limit = Paging.pageLimit(q);
        Paging.TsId c = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        List<Object> rows = jsonRows("""
                SELECT to_jsonb(x) FROM (SELECT r.booking_id, r.rating, r.body, r.created_at, b.service_code FROM reviews r JOIN bookings b ON b.id = r.booking_id
                         WHERE r.pro_id = $1 AND NOT r.hidden AND ($2::timestamptz IS NULL OR (r.created_at, r.booking_id) < ($2, $3))
                         ORDER BY r.created_at DESC, r.booking_id DESC LIMIT $4) x ORDER BY x.created_at DESC, x.booking_id DESC""",
                a.id(), Bookings.odt(c.ts()), c.id(), limit);
        return Paging.paged(rows, limit, r -> r, r -> jsonRowCursor(r, "created_at", "booking_id"));
    }

    /** The signed-in partner's own quality card (read-only). rust: quality.rs::partner_read. */
    @GetMapping("/v1/partner/quality")
    public ResponseEntity<byte[]> quality(HttpServletRequest req) { return Http.json(200, Quality.read(db, guard.pro(req).id())); }

    @GetMapping("/v1/partner/threads")
    public ResponseEntity<byte[]> threads(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        return ChatRoutes.listThreadsFor(db, "partner", "pro_id", a.id(), Query.parse(req.getQueryString()));
    }

    List<Object> jsonRows(String rustSql, Object... args) {
        return Sql.on(db, rustSql, args).query((rs, n) -> SerdeJson.parse(rs.getString(1))).list();
    }

    /** rust: contract.rs::json_row_cursor: the row's sort timestamp and id as stored strings. */
    static String jsonRowCursor(Object row, String tsField, String idField) {
        String ts = Json.at(row, tsField) instanceof String s ? s : "";
        String id = Json.at(row, idField) instanceof String s ? s : "";
        return Paging.encodeCursor(ts, id);
    }
}
