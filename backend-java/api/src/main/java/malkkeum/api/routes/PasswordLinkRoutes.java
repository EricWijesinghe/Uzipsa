package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Features;
import malkkeum.api.security.Owner;
import malkkeum.api.security.PasswordHygiene;
import malkkeum.api.security.Passwords;
import malkkeum.domain.Req;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * k01a 비밀번호 재설정 (switch {@code feature.password_link}): a staff member types the account's email and gets a link
 * that sets a new password. The server has no mail sending, so the link goes by SMS to the phone on the account. A link
 * works once, for 30 minutes; a newer link replaces the older ones. The answer never says whether the email has an
 * account. The owner keeps the server-code reset (OwnerRoutes); an account without a phone gets nothing. Both routes sit
 * in the durable sign-in rate bucket (/v1/auth/), and one account gets at most one link a minute and five a day.
 * Java only: the Rust reference has no such routes.
 */
@RestController
public class PasswordLinkRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(PasswordLinkRoutes.class);
    static final long LINK_TTL_SECS = 30 * 60;
    static final long LINK_COOLDOWN_SECS = 60;
    static final long LINK_MAX_PER_DAY = 5;
    static final int TOKEN_BYTES = 32;
    static final int MAX_TOKEN_CHARS = 100;
    /** Where the console opens the link (app.config.ts baseUrl /admin, app/reset-password.tsx). */
    static final String CONSOLE_PATH = "/admin/reset-password?token=";

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Sms sms;
    private final PasswordHygiene hygiene;

    public PasswordLinkRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Sms sms, PasswordHygiene hygiene) {
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.sms = sms;
        this.hygiene = hygiene;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record LinkRequest(@Req String email) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record LinkRedeem(@Req String token, @Req String password) {}

    private record Target(UUID id, String phone) {}

    private void requireOn() {
        if (!Features.on(db, Features.PASSWORD_LINK)) throw ApiError.notFound();
    }

    private static <T> T body(HttpServletRequest req, Class<T> type) {
        Body.Parsed p = Body.struct(req, type);
        T v = Body.bind(p.node(), type);
        p.end();
        return v;
    }

    String tokenHash(String token) { return Auth.otpHash(cfg.jwtSecret(), "staff-link", token); }

    /** Same 200 for every well-formed email: a known account (live, set, not the owner, with a phone) gets the SMS. */
    @PostMapping("/v1/auth/staff/password-link")
    public ResponseEntity<byte[]> request(HttpServletRequest req) {
        requireOn();
        LinkRequest r = body(req, LinkRequest.class);
        String email = RustStr.toLowercase(RustStr.trim(r.email()));
        if (email.isEmpty() || !email.contains("@") || Codec.utf8(email).length > StaffSmsRoutes.MAX_EMAIL_BYTES) throw ApiError.badRequest("invalid_email");
        Optional<Target> t = Sql.on(db, """
                SELECT id, phone FROM staff WHERE lower(email) = $1 AND active AND password_hash <> '' AND phone IS NOT NULL
                   AND NOT is_owner AND deleted_at IS NULL""", email).query((rs, n) -> new Target(rs.getObject(1, UUID.class), rs.getString(2))).optional();
        t.ifPresent(this::issue);
        return Http.json(200, Json.obj("ok", true));
    }

    /** Stores and texts a new link unless the account had one within the cooldown or five today (silently: no 429 to tell). */
    private void issue(Target t) {
        String token = Codec.b64url(Codec.random(TOKEN_BYTES));
        Boolean stored = tx.execute(s -> {
            Sql.on(db, "SELECT id FROM staff WHERE id = $1 FOR UPDATE", t.id()).query(UUID.class).single();
            Object[] c = Sql.on(db, """
                    SELECT EXISTS (SELECT 1 FROM staff_password_links WHERE staff_id = $1 AND created_at > now() - make_interval(secs => $2)),
                           (SELECT count(*) FROM staff_password_links WHERE staff_id = $1 AND created_at > now() - interval '1 day')""",
                    t.id(), (double) LINK_COOLDOWN_SECS).query((rs, n) -> new Object[] {rs.getBoolean(1), rs.getLong(2)}).single();
            if ((Boolean) c[0] || (Long) c[1] >= LINK_MAX_PER_DAY) return false;
            // A newer link replaces the older ones (they are kept, used, for the day's count).
            Sql.on(db, "UPDATE staff_password_links SET used_at = now() WHERE staff_id = $1 AND used_at IS NULL", t.id()).update();
            Sql.on(db, "INSERT INTO staff_password_links (staff_id, token_hash, expires_at) VALUES ($1, $2, $3)", t.id(), tokenHash(token),
                    OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(LINK_TTL_SECS)).update();
            return true;
        });
        if (!Boolean.TRUE.equals(stored)) {
            Ops.audit(db, "system", null, "staff.password_link_skipped", t.id().toString(), Json.obj("reason", "rate_limited"));
            return;
        }
        String text = smsText(Brand.shortBrand(db), ConfigRoutes.stripTrailing(cfg.publicBaseUrl(), '/') + CONSOLE_PATH + token);
        Ops.audit(db, "system", null, "staff.password_link_sent", t.id().toString(), Json.obj("channel", "sms"));
        // Off the request thread: an answer that waited on the SMS provider would time out which emails have accounts.
        // Not the outbox: a stored row would keep the live token.
        Thread.ofVirtual().start(() -> {
            try {
                sms.send(t.phone(), text);
            } catch (RuntimeException e) {
                LOG.warn("password link sms failed staff_id={} error={}", t.id(), e.toString());
                Ops.audit(db, "system", null, "staff.password_link_failed", t.id().toString(), Json.obj("channel", "sms"));
            }
        });
    }

    static String smsText(String brand, String link) {
        return "[" + brand + "] 비밀번호 재설정 링크예요. 30분 동안 한 번 쓸 수 있어요. 본인이 요청하지 않았으면 무시해 주세요. " + link;
    }

    /** Sets the password from a live link: the link is burned, the lock and sign-in lockout clear, every session ends. */
    @PostMapping("/v1/auth/staff/password-link/redeem")
    public ResponseEntity<byte[]> redeem(HttpServletRequest req) {
        requireOn();
        LinkRedeem r = body(req, LinkRedeem.class);
        if (r.token().isEmpty() || r.token().length() > MAX_TOKEN_CHARS) throw ApiError.badRequest("link_invalid");
        Passwords.checkPasswordPolicy(r.password()).ifPresent(code -> { throw ApiError.badRequest(code); });
        String hash = tokenHash(r.token());
        UUID staff = Sql.on(db, """
                SELECT l.staff_id FROM staff_password_links l JOIN staff s ON s.id = l.staff_id
                 WHERE l.token_hash = $1 AND l.used_at IS NULL AND l.expires_at > now() AND s.active AND s.deleted_at IS NULL""", hash)
                .query(UUID.class).optional().orElseThrow(() -> ApiError.badRequest("link_invalid"));
        List<String> warnings = hygiene.checkNew(Optional.of(staff), r.password());
        hygiene.refuseReused(staff, r.password());
        String newHash = Passwords.hashPasswordBlocking(r.password());
        tx.executeWithoutResult(s -> {
            int used = Sql.on(db, "UPDATE staff_password_links SET used_at = now() WHERE token_hash = $1 AND used_at IS NULL AND expires_at > now()", hash).update();
            if (used != 1) throw ApiError.badRequest("link_invalid");
            PasswordHygiene.replacingTx(db, staff);
            int set = Sql.on(db, """
                    UPDATE staff SET password_hash = $2, failed_logins = 0, locked_until = NULL, must_change_password = FALSE,
                                     temp_password_expires_at = NULL, temp_password_issued_by = NULL, password_changed_at = now()
                             WHERE id = $1 AND active AND deleted_at IS NULL""", staff, newHash).update();
            if (set != 1) throw ApiError.badRequest("link_invalid");
            Sql.on(db, """
                    DELETE FROM auth_lockouts USING staff WHERE staff.id = $1
                         AND (key = 'staff:' || lower(staff.email) OR (starts_with(key, 'staff-ip:') AND substr(key, strpos(key, '|') + 1) = lower(staff.email)))""",
                    staff).update();
            Owner.endSessionsTx(db, staff);
        });
        Ops.audit(db, "staff", staff, "staff.password_link_redeemed", staff.toString(), Json.obj());
        return Http.json(200, warnings.isEmpty() ? Json.obj("ok", true) : Json.obj("ok", true, "warnings", warnings));
    }
}
