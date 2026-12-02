package malkkeum.api.routes;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Edge;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Ip;
import malkkeum.api.security.Lockout;
import malkkeum.api.security.Owner;
import malkkeum.api.security.PasswordHygiene;
import malkkeum.api.security.Passwords;
import malkkeum.api.security.RateLimit;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Phone sign-in codes, token refresh and rotation, sign-out, signed-in devices and staff password sign-in.
 * rust: routes/auth.rs (social sign-in and Apple notifications are in {@link SocialRoutes}).
 */
@RestController
public class AuthRoutes {
    static final long OTP_TTL_SECS = 180;
    /** Minimum gap between code requests for one number (resend cooldown). */
    static final long OTP_RESEND_COOLDOWN_SECS = 60;
    static final int OTP_MAX_ATTEMPTS = 5;
    static final long OTP_MAX_PER_HOUR = 5;
    static final int MAX_PASSWORD_BYTES = 256;
    /** rust: ops_alerts.rs — the global hard ceiling is 10x the owner's warning level (3000 an hour). */
    static final long OTP_GLOBAL_CEILING_PER_HOUR = 30_000;
    static final long OTP_MAX_PER_IP_PER_HOUR = 100;
    static final long OTP_MAX_PER_IPV4_NET_PER_HOUR = 1_000;
    static final long OTP_MAX_PER_IPV6_NET_PER_HOUR = 300;
    /** rust: contract.rs::AUTH_BODY_LIMIT — login and OTP bodies are tiny. */
    static final int AUTH_BODY_LIMIT = 16 * 1024;
    private static final long REFRESH_TTL_SECS = Auth.REFRESH_TTL_DAYS * 24 * 60 * 60;
    /** The web console's refresh token (M1.2): HttpOnly, Secure, SameSite=Strict, host-only. */
    static final String REFRESH_COOKIE = "__Host-uzipsa_rt";
    /**
     * Sent by the web console on sign-in, refresh and sign-out. A custom header also means a cross-origin page cannot
     * send it without a CORS preflight, which the work host never grants.
     */
    static final String TRANSPORT_HEADER = "x-refresh-transport";

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Lockout lockout;
    private final Sms sms;
    private final PasswordHygiene hygiene;

    public AuthRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Guard guard, Lockout lockout, Sms sms, PasswordHygiene hygiene) {
        this.db = db;
        this.hygiene = hygiene;
        this.cfg = cfg;
        this.tx = tx;
        this.guard = guard;
        this.lockout = lockout;
        this.sms = sms;
    }

    /** Who a phone or social sign-in is for. */
    public enum Audience {
        @JsonProperty("customer") CUSTOMER,
        @JsonProperty("partner") PARTNER;

        Auth.Role role() { return this == CUSTOMER ? Auth.Role.CUSTOMER : Auth.Role.PRO; }
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record OtpRequest(@Req String phone, @Body.Default String locale) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record VerifyRequest(@Req String phone, @Req String code, @Req Audience audience, @Body.Default JsonNode attribution,
            @Body.Default @JsonDeserialize(using = Serde.DefaultList.class) List<Consents.ConsentChange> consents) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record RefreshRequest(@Req String refreshToken) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record StaffLogin(@Req String email, @Req String password) {}

    /** Parses and binds a struct body under the auth routes' 16 KiB limit. */
    static <T> T body(HttpServletRequest req, Class<T> type) {
        Body.Parsed p = Body.struct(req, AUTH_BODY_LIMIT, type);
        T v = Body.bind(p.node(), type);
        p.end();
        return v;
    }

    /** The phone in 01012345678 form, or 400 invalid_phone. */
    static String phone(String raw) { return Auth.normalizePhone(raw).orElseThrow(() -> ApiError.badRequest("invalid_phone")); }

    // ------------------------------------------------------------------ sign-in codes

    @PostMapping("/v1/auth/otp")
    public ResponseEntity<byte[]> requestOtp(HttpServletRequest req) {
        Ip ip = guard.ip(req);
        OtpRequest r = body(req, OtpRequest.class);
        String phone = phone(r.phone());
        long recent = Sql.on(db, "SELECT count(*) FROM otp_codes WHERE phone = $1 AND created_at > now() - interval '1 hour'", phone).query(Long.class).single();
        // Global hard ceiling bounds all SMS spend. Past it every number gets the same refusal, account or not.
        long global = db.sql("SELECT count(*) FROM otp_codes WHERE created_at > now() - interval '1 hour'").query(Long.class).single();
        boolean cooling = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM otp_codes WHERE phone = $1 AND created_at > now() - ($2::float8 * interval '1 second'))",
                phone, OTP_RESEND_COOLDOWN_SECS).query(Boolean.class).single();
        if (recent >= OTP_MAX_PER_HOUR || cooling || global >= OTP_GLOBAL_CEILING_PER_HOUR) throw ApiError.rateLimited();
        if (!otpNetworkAdmit(ip)) throw ApiError.rateLimited();
        // Store-review demo number: the owner's fixed code, no SMS (reviewers are abroad).
        Optional<String> review = Review.codeForRequest(db, phone);
        String code = Auth.otpCode();
        String codeHash = review.orElseGet(() -> Auth.otpHash(cfg.otpKey(), phone, code));
        Sql.on(db, "INSERT INTO otp_codes (phone, code_hash, expires_at) VALUES ($1, $2, $3)", phone, codeHash,
                OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(OTP_TTL_SECS)).update();
        if (review.isEmpty()) {
            // Inline, not queued: the user is waiting on this code. One quick retry covers a blip.
            String text = "[" + otpLabel(r.locale() == null ? "ko" : r.locale()) + "] " + code;
            try {
                Sms.retryOnce(() -> sms.send(phone, text));
            } catch (Sms.SmsError e) {
                throw ApiError.internal(e.getMessage(), e);
            }
        }
        Map<String, Object> out = new TreeMap<>();
        out.put("expires_in", OTP_TTL_SECS);
        if (cfg.devMode() && review.isEmpty()) out.put("dev_code", code);
        return Http.json(200, out);
    }

    /** rust: i18n::tr(locale, "인증번호"): Korean for "ko", English for every other locale. */
    static String otpLabel(String locale) { return locale.equals("ko") ? "인증번호" : "Verification code"; }

    /** The sign-in code budget keys of a client: its canonical address and its network. */
    static String[] otpKeys(Ip ip) {
        Ip c = ip.toCanonical();
        return new String[] {RateLimit.OTP_KEY_PREFIX + "ip:" + c, RateLimit.OTP_KEY_PREFIX + "net:" + RateLimit.networkOf(c)};
    }

    /** Counts one code against the client's address and network; false once either hourly budget is spent. */
    private boolean otpNetworkAdmit(Ip ip) {
        String[] keys = otpKeys(ip);
        int byIp = RateLimit.windowHits(db, keys[0], RateLimit.OTP_WINDOW);
        int byNet = RateLimit.windowHits(db, keys[1], RateLimit.OTP_WINDOW);
        return byIp <= OTP_MAX_PER_IP_PER_HOUR && byNet <= networkCap(ip.toCanonical());
    }

    /** Hourly code budget of the client's network; {@code ip} is canonical, so an IPv4-mapped address counts as IPv4. */
    static long networkCap(Ip ip) { return ip.isV4() ? OTP_MAX_PER_IPV4_NET_PER_HOUR : OTP_MAX_PER_IPV6_NET_PER_HOUR; }

    @PostMapping("/v1/auth/verify")
    public ResponseEntity<byte[]> verifyOtp(HttpServletRequest req) {
        Ip ip = guard.ip(req);
        VerifyRequest r = body(req, VerifyRequest.class);
        String phone = phone(r.phone());
        // The store-review fixed code signs in only the review customer account, never a partner or member.
        checkCode(ip, phone, r.code(), r.audience() == Audience.CUSTOMER ? Review.Fixed.CUSTOMER : Review.Fixed.NONE);
        // With the team app on, DODA team leaders and workers sign in only through it, so their device binding holds.
        if (r.audience() == Audience.PARTNER && Features.on(db, Features.TEAM_APP) && TeamDevices.actorForPhone(db, phone).isPresent())
            throw ApiError.conflict("use_team_app");
        // Partner app: a phone that owns a team logs in as owner; otherwise an invited team member logs in as member.
        if (r.audience() == Audience.PARTNER && !ownerPhoneExists(phone)) {
            Optional<UUID> member = memberForPhone(phone);
            if (member.isPresent()) return Http.json(200, memberLogin(member.get()));
        }
        Auth.Role role = r.audience().role();
        Object[] account = openAccount(role, phone, r);
        return Http.json(200, issueTokens((UUID) account[0], role, (Boolean) account[1], null));
    }

    /**
     * Checks a sign-in code under the per-number and per-address lockout and burns it. {@code allowed} is the one fixed
     * (store-review) code this sign-in accepts; any other fixed code is a wrong code, counted like one.
     */
    void checkCode(Ip ip, String phone, String code, Review.Fixed allowed) {
        // Guessing across fresh codes for one number is stopped here, not only by the per-code attempt cap.
        List<Lockout.Key> keys = Lockout.keys("otp", ip, phone);
        lockout.delay(keys);
        lockout.check(keys);
        try {
            Review.Fixed fixed = Review.fixed(db, phone, burnHash(phone, code));
            if (fixed != Review.Fixed.NONE && fixed != allowed) throw ApiError.badRequest("otp_invalid");
            lockout.success(keys);
        } catch (ApiError e) {
            if (e.status() == HttpStatus.BAD_REQUEST.value() && lockout.failure(keys)) Ops.authAbuse(db, "otp_lockout");
            throw e;
        }
    }

    /** Finds or creates the account for a verified phone; a new account and its first rows commit together. Returns (id, is_new). */
    private Object[] openAccount(Auth.Role role, String phone, VerifyRequest r) {
        return tx.execute(s -> {
            // A phone-order guest (9100) signs in for the first time: the account opens now, as a new sign-up does.
            boolean guest = role == Auth.Role.CUSTOMER
                    && Sql.on(db, "UPDATE users SET guest = false WHERE phone = $1 AND guest RETURNING id", phone).query(UUID.class).optional().isPresent();
            Object[] row = role == Auth.Role.CUSTOMER
                    // A guest's first sign-in is its sign-up, so it records where the customer came from; other accounts keep the first touch.
                    ? Sql.on(db, """
                            INSERT INTO users (phone, acquisition) VALUES ($1, $2) ON CONFLICT (phone) DO UPDATE SET phone = EXCLUDED.phone,
                                       acquisition = CASE WHEN $3::boolean THEN COALESCE(users.acquisition, EXCLUDED.acquisition) ELSE users.acquisition END
                                     RETURNING id, (xmax = 0)""",
                            phone, Sql.jsonb(Acquisition.clean(r.attribution())), guest).query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getBoolean(2)}).single()
                    : Sql.on(db, "INSERT INTO pros (phone) VALUES ($1) ON CONFLICT (phone) DO UPDATE SET phone = EXCLUDED.phone RETURNING id, (xmax = 0)", phone)
                            .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getBoolean(2)}).single();
            if (guest) row[1] = true;
            if ((Boolean) row[1]) {
                if (role == Auth.Role.CUSTOMER) Consents.recordSignup(db, (UUID) row[0], r.consents());
                else seedPro(db, (UUID) row[0], phone);
            }
            return row;
        });
    }

    /** First rows of a new partner account: default preferences and the owner as its only team member. */
    static void seedPro(JdbcClient tx, UUID id, String phone) {
        Sql.on(tx, "INSERT INTO partner_prefs (pro_id) VALUES ($1) ON CONFLICT DO NOTHING", id).update();
        Sql.on(tx, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '', $2, 'owner', 'active')", id, phone).update();
    }

    private boolean ownerPhoneExists(String phone) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM pros WHERE phone = $1)", phone).query(Boolean.class).single();
    }

    /** Newest non-removed member invite for the phone (one session = one team). */
    private Optional<UUID> memberForPhone(String phone) {
        return Sql.on(db, """
                SELECT id FROM team_members WHERE phone = $1 AND role = 'member' AND invite_status <> 'removed'
                         ORDER BY last_login_at DESC NULLS LAST, created_at DESC LIMIT 1""", phone).query(UUID.class).optional();
    }

    /** Member sign-in: the session subject is the team_members row. Signing in does not approve the member. */
    private Map<String, Object> memberLogin(UUID member) {
        int r = Sql.on(db, "UPDATE team_members SET last_login_at = now() WHERE id = $1 AND invite_status <> 'removed'", member).update();
        if (r == 0) throw ApiError.unauthorized(); // removed between lookup and update: no session
        return issueTokens(member, Auth.Role.MEMBER, false, null);
    }

    /** Checks a login code and burns it, for binding a phone: a store-review fixed code proves nothing about who holds the number. */
    public void consumeOtp(String phone, String code) {
        if (Review.fixed(db, phone, burnHash(phone, code)) != Review.Fixed.NONE) throw ApiError.badRequest("otp_invalid");
    }

    /** Checks a login code and burns it: the attempt is counted before comparing, and a code works once. Returns its stored hash. */
    String burnHash(String phone, String code) {
        // Count the attempt before comparing, atomically: parallel guesses can't share one budget.
        String stored = Sql.on(db, """
                UPDATE otp_codes SET attempts = attempts + 1
                         WHERE id = (SELECT id FROM otp_codes WHERE phone = $1 AND expires_at > now() ORDER BY created_at DESC LIMIT 1)
                           AND attempts < $2
                         RETURNING code_hash""", phone, OTP_MAX_ATTEMPTS).query(String.class).optional()
                .orElseThrow(() -> ApiError.badRequest("otp_expired"));
        String given = RustStr.trim(code);
        boolean matches = cfg.otpKeys().stream().anyMatch(k -> Codec.ctEq(Codec.utf8(Auth.otpHash(k, phone, given)), Codec.utf8(stored)));
        if (!matches) throw ApiError.badRequest("otp_invalid");
        // Single use: only the request that deletes the code proceeds.
        int consumed = Sql.on(db, "DELETE FROM otp_codes WHERE phone = $1 AND code_hash = $2", phone, stored).update();
        if (consumed == 0) throw ApiError.badRequest("otp_expired");
        return stored;
    }

    // ------------------------------------------------------------------ tokens

    /** Issues a token pair. A rotation passes its existing family; a fresh sign-in starts a new one. */
    Map<String, Object> issueTokens(UUID id, Auth.Role role, boolean isNew, UUID family) { return issueTokens(db, cfg, id, role, isNew, family); }

    static Map<String, Object> issueTokens(JdbcClient db, Config cfg, UUID id, Auth.Role role, boolean isNew, UUID family) {
        return issueTokens(db, cfg, id, role, isNew, family, null);
    }

    /** {@code device}: the team app device the refresh family is bound to (device_bindings), or null. */
    static Map<String, Object> issueTokens(JdbcClient db, Config cfg, UUID id, Auth.Role role, boolean isNew, UUID family, String device) {
        Auth.OpaqueToken refresh = Auth.newRefreshToken();
        Sql.on(db, "INSERT INTO refresh_tokens (token_hash, subject, role, expires_at, family_id, device_id) VALUES ($1, $2, $3, $4, $5, $6)",
                refresh.hash(), id, role.asStr(), OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(REFRESH_TTL_SECS),
                family == null ? RequestId.uuidV7() : family, device).update();
        int epoch = role.isStaff() ? Auth.staffEpoch(db, id).orElse(0) : 0;
        // A fresh staff sign-in (not a rotation) is the console's "마지막 로그인".
        if (role.isStaff() && family == null) Sql.on(db, "UPDATE staff SET last_login_at = now() WHERE id = $1", id).update();
        return Json.obj("access_token", Auth.issueAccessEpoch(cfg.jwtSecret(), id, role, epoch, Edge.currentSite()), "refresh_token", refresh.token(),
                "role", role.asStr(), "subject", id.toString(), "is_new", isNew);
    }

    /** The web console asked for the cookie transport, from its own site. */
    static boolean cookieMode(HttpServletRequest req) {
        return "cookie".equals(req.getHeader(TRANSPORT_HEADER)) && !"cross-site".equals(req.getHeader("sec-fetch-site"));
    }

    /** The refresh token of this request: the cookie when the console sends no body, else the body (native apps). */
    private String presentedToken(HttpServletRequest req) {
        if (cookieMode(req) && req.getHeader("content-type") == null) {
            jakarta.servlet.http.Cookie[] cookies = req.getCookies();
            if (cookies != null) for (jakarta.servlet.http.Cookie c : cookies) if (REFRESH_COOKIE.equals(c.getName()) && !c.getValue().isEmpty()) return c.getValue();
            throw ApiError.unauthorized();
        }
        return body(req, RefreshRequest.class).refreshToken();
    }

    static String refreshCookie(String token, long maxAge) {
        return REFRESH_COOKIE + "=" + token + "; Path=/; Max-Age=" + maxAge + "; HttpOnly; Secure; SameSite=Strict";
    }

    /** A token answer: as is for native apps; for the console web the refresh token moves into the cookie. */
    static ResponseEntity<byte[]> tokenResponse(HttpServletRequest req, Map<String, Object> tokens) {
        if (!cookieMode(req)) return Http.json(200, tokens);
        Map<String, Object> body = new TreeMap<>(tokens);
        String refresh = (String) body.remove("refresh_token");
        return ResponseEntity.status(200).header("set-cookie", refreshCookie(refresh, REFRESH_TTL_SECS))
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(malkkeum.api.core.SerdeJson.bytes(body));
    }

    @PostMapping("/v1/auth/refresh")
    public ResponseEntity<byte[]> refresh(HttpServletRequest req) {
        String hash = Auth.sha256Hex(Codec.utf8(presentedToken(req)));
        // Rotation: the presented token is revoked as it is used, atomically.
        Optional<Object[]> row = Sql.on(db, """
                UPDATE refresh_tokens SET revoked_at = now(), rotated_at = now()
                         WHERE token_hash = $1 AND revoked_at IS NULL AND expires_at > now() RETURNING subject, role, family_id, device_id""", hash)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4)}).optional();
        if (row.isEmpty()) {
            rejectReuse(hash);
            throw ApiError.unauthorized();
        }
        UUID id = (UUID) row.get()[0];
        Auth.Role role = Auth.Role.parse((String) row.get()[1]).orElseThrow(ApiError::unauthorized);
        ensureActive(id, role);
        String device = (String) row.get()[3];
        if (!TeamDevices.refreshAllowed(db, id, role, device)) throw ApiError.unauthorized();
        // M10.2: a console phone's last use, for its account's phone list (SignInRoutes).
        if (role.isStaff()) Sql.on(db, "UPDATE staff_devices SET last_seen_at = now() WHERE family_id = $1", row.get()[2]).update();
        return tokenResponse(req, issueTokens(db, cfg, id, role, false, (UUID) row.get()[2], device));
    }

    /** A rotated token presented again means a copy was used: the whole family is revoked, thief and holder alike. */
    private void rejectReuse(String hash) {
        Optional<Object[]> reused = Sql.on(db, "SELECT subject, family_id, role FROM refresh_tokens WHERE token_hash = $1 AND rotated_at IS NOT NULL", hash)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)}).optional();
        if (reused.isEmpty()) return;
        UUID subject = (UUID) reused.get()[0];
        UUID family = (UUID) reused.get()[1];
        Sql.on(db, "UPDATE refresh_tokens SET revoked_at = now() WHERE family_id = $1 AND revoked_at IS NULL", family).update();
        Ops.audit(db, (String) reused.get()[2], subject, "auth.refresh_reuse", family.toString(), Map.of());
        Ops.authAbuse(db, "refresh_reuse");
    }

    /** Deleted customers and deactivated staff can't keep a session alive (suspended pros may sign in). */
    void ensureActive(UUID id, Auth.Role role) {
        String q = switch (role) {
            case CUSTOMER -> "SELECT EXISTS (SELECT 1 FROM users WHERE id = $1 AND deleted_at IS NULL)";
            case PRO -> "SELECT EXISTS (SELECT 1 FROM pros WHERE id = $1 AND deleted_at IS NULL)";
            case MEMBER -> "SELECT EXISTS (SELECT 1 FROM team_members WHERE id = $1 AND role = 'member' AND invite_status <> 'removed')";
            case STAFF_ADMIN, STAFF_CONSULTANT -> "SELECT EXISTS (SELECT 1 FROM staff WHERE id = $1 AND active)";
        };
        if (!Sql.on(db, q, id).query(Boolean.class).single()) throw ApiError.unauthorized();
    }

    /**
     * Moves the session epoch of the staff member whose refresh family {@code gone} just revoked, in the same statement:
     * a step-up token (reusable for 5 minutes) and the access token carry no family, so the epoch is what ends them when
     * one device signs out. The other devices' access tokens refresh on their next 401; their step-up tokens end too.
     */
    static final String BUMP_STAFF_EPOCH =
            "UPDATE staff SET session_epoch = session_epoch + 1 WHERE id IN (SELECT subject FROM gone WHERE role IN ('staff_admin', 'staff_consultant'))";

    /** Signs out this device: its whole rotation family is revoked, and for staff the epoch moves on. */
    @PostMapping("/v1/auth/logout")
    public ResponseEntity<byte[]> logout(HttpServletRequest req) {
        String token;
        try {
            token = presentedToken(req);
        } catch (ApiError e) {
            token = null; // a console sign-out with the cookie already gone: nothing to revoke, the cookie is cleared anyway
        }
        if (token != null) {
            Sql.on(db, "WITH gone AS (UPDATE refresh_tokens SET revoked_at = now() WHERE family_id = (SELECT family_id FROM refresh_tokens WHERE token_hash = $1) "
                    + "AND revoked_at IS NULL RETURNING subject, role) " + BUMP_STAFF_EPOCH, Auth.sha256Hex(Codec.utf8(token))).update();
        }
        if (cookieMode(req)) {
            return ResponseEntity.status(200).header("set-cookie", refreshCookie("", 0))
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(malkkeum.api.core.SerdeJson.bytes(Json.obj("ok", true)));
        }
        return Http.json(200, Json.obj("ok", true));
    }

    /** Signs out every device of the caller. Staff also move their session epoch, so access tokens and socket tickets die at once. */
    @PostMapping("/v1/auth/logout-all")
    public ResponseEntity<byte[]> logoutAll(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        tx.executeWithoutResult(s -> {
            if (a.role().isStaff()) Owner.endSessionsTx(db, a.id());
            else Sql.on(db, "UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND revoked_at IS NULL", a.id()).update();
        });
        return Http.json(200, Json.obj("ok", true));
    }

    /** Signed-in devices of the caller, most recently refreshed first. */
    @GetMapping("/v1/auth/sessions")
    public ResponseEntity<byte[]> sessions(HttpServletRequest req) {
        Auth.Caller a = guard.auth(req);
        List<Object> items = Sql.on(db, """
                SELECT family_id, min(created_at), max(created_at) FROM refresh_tokens
                         WHERE subject = $1 AND revoked_at IS NULL AND rotated_at IS NULL AND expires_at > now()
                         GROUP BY family_id ORDER BY max(created_at) DESC""", a.id())
                .query((rs, n) -> (Object) Json.obj("session_id", rs.getObject(1, UUID.class).toString(),
                        "signed_in_at", rs.getObject(2, OffsetDateTime.class).toInstant().toString(),
                        "last_refreshed_at", rs.getObject(3, OffsetDateTime.class).toInstant().toString()))
                .list();
        return Http.json(200, Json.obj("sessions", items));
    }

    /**
     * Signs one device out: its whole family is revoked, and for staff the epoch moves on (see BUMP_STAFF_EPOCH). Another
     * account's family looks like no family.
     */
    @DeleteMapping("/v1/auth/sessions/{family}")
    public ResponseEntity<byte[]> revokeSession(HttpServletRequest req, @PathVariable("family") String familyText) {
        Auth.Caller a = guard.auth(req);
        UUID family = pathUuid(familyText);
        long revoked = Sql.on(db, "WITH gone AS (UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND family_id = $2 AND revoked_at IS NULL "
                + "RETURNING subject, role), bumped AS (" + BUMP_STAFF_EPOCH + ") SELECT count(*) FROM gone", a.id(), family).query(Long.class).single();
        if (revoked == 0) throw ApiError.notFound();
        return Http.json(200, Json.obj("ok", true));
    }

    /** axum's {@code Path<Uuid>}: any form the uuid crate parses, else 400. */
    static UUID pathUuid(String text) {
        return Auth.parseUuid(text).orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST));
    }

    // ------------------------------------------------------------------ staff password sign-in

    /**
     * Staff sign-in with the password. With a second factor on the account (or one made mandatory by
     * {@code feature.staff_mfa}), the answer is {@code mfa_required} with a 5-minute sign-in token instead of a session;
     * StaffMfaRoutes finishes it. Sensitive actions later ask again (StaffStepUpRoutes).
     */
    @PostMapping("/v1/auth/staff/login")
    public ResponseEntity<byte[]> staffLogin(HttpServletRequest req) {
        Ip ip = guard.ip(req);
        StaffLogin r = body(req, StaffLogin.class);
        if (Codec.utf8(r.password()).length > MAX_PASSWORD_BYTES) throw ApiError.unauthorized();
        List<Lockout.Key> keys = Lockout.keys("staff", ip, r.email());
        lockout.delay(keys);
        lockout.check(keys);
        // No hard lock on the staff row: anyone could keep the developer out with five wrong tries. The per-IP pair lock
        // refuses and the account key only delays (Lockout.keys).
        Optional<Object[]> row = Sql.on(db, """
                SELECT id, password_hash, role, must_change_password, COALESCE(temp_password_expires_at <= now(), TRUE), sign_in_preferred
                  FROM staff WHERE lower(email) = lower($1) AND active""",
                RustStr.trim(r.email())).query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getBoolean(5),
                        rs.getString(6)})
                .list().stream().findFirst();
        // Verify against a dummy hash when the account is missing to keep timing uniform.
        String hash = row.map(x -> (String) x[1]).orElse(Passwords.DUMMY_HASH);
        boolean ok = Passwords.verifyPasswordBlocking(r.password(), hash);
        if (!ok && lockout.failure(keys)) Ops.authAbuse(db, "staff_lockout");
        if (row.isPresent() && !ok) recordStaffFailure(db, (UUID) row.get()[0], "staff.login_failed");
        if (row.isEmpty() || !ok) throw ApiError.unauthorized();
        UUID id = (UUID) row.get()[0];
        clearStaffFailures(db, id);
        lockout.success(keys);
        Auth.Role role = "admin".equals(row.get()[2]) ? Auth.Role.STAFF_ADMIN : Auth.Role.STAFF_CONSULTANT;
        // M10.1: a temporary password signs in to one thing only, setting the account's own (StaffAccessRoutes.change).
        if ((Boolean) row.get()[3]) {
            if ((Boolean) row.get()[4]) throw ApiError.unauthorized("temp_password_expired");
            return Http.json(200, changeRequired(db, cfg, id, "temporary"));
        }
        // M10.3: a breached password is marked here; the change is asked once the sign-in is complete (after the factor).
        boolean breached = hygiene.breachedAtSignIn(id, r.password());
        StaffMfa.Factors f = StaffMfa.factors(db, req, cfg, id);
        // M10.2: below the role's minimum (SignInPolicy) the account sets up TOTP here, as feature.staff_mfa asks admins to.
        boolean enrol = !f.any() && StaffMfa.required(db, (String) row.get()[2]);
        if (f.any() || enrol) {
            String token = Auth.issueMfa(cfg.jwtSecret(), id, Auth.staffEpoch(db, id).orElse(0));
            String min = SignInPolicy.minimum(db, (String) row.get()[2]);
            Map<String, Object> out = Json.obj("mfa_required", true, "mfa_token", token, "methods", enrol ? List.of() : SignInPolicy.methods(min, f, (String) row.get()[5]),
                    "enrol", enrol);
            if (SignInPolicy.passkeyDue(min, f)) out.put("passkey_due", true);
            return Http.json(200, out);
        }
        // No factor: the password alone would open a session, so a change token gives nothing more.
        if (breached) return Http.json(200, changeRequired(db, cfg, id, "breached"));
        return tokenResponse(req, issueTokens(id, role, false, null));
    }

    /**
     * In place of a session: the account sets its own password first (StaffAccessRoutes.change) with this 10-minute
     * token. {@code reason}: {@code temporary} (an admin's temporary password) or {@code breached} (M10.3).
     */
    static Map<String, Object> changeRequired(JdbcClient db, Config cfg, UUID id, String reason) {
        return Json.obj("password_change_required", true, "change_token", Auth.issuePwChange(cfg.jwtSecret(), id, Auth.staffEpoch(db, id).orElse(0)),
                "reason", reason);
    }

    /**
     * Records a wrong staff password or factor (sign-in or step-up). It counts but never locks the row: a lock anyone
     * can trigger by guessing would lock the developer out; {@link Lockout} keys do the slowing down.
     */
    static void recordStaffFailure(JdbcClient db, UUID id, String action) {
        Sql.on(db, "UPDATE staff SET failed_logins = failed_logins + 1 WHERE id = $1", id).update();
        Ops.audit(db, "staff", id, action, "staff", Map.of());
    }

    static void clearStaffFailures(JdbcClient db, UUID id) {
        Sql.on(db, "UPDATE staff SET failed_logins = 0, locked_until = NULL WHERE id = $1", id).update();
    }
}
