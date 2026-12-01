package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Apple;
import malkkeum.api.integrations.Social;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.Serde;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonNaming;

/** Kakao, Naver, Google and Apple sign-in, and Sign in with Apple server notifications. rust: routes/auth.rs (social_login, apple_notifications). */
@RestController
public class SocialRoutes {
    static final List<String> PROVIDERS = List.of("kakao", "naver", "google", "apple");
    static final int MAX_SOCIAL_TOKEN = 4096;
    static final String IDENTITY_SQL = "SELECT subject_id FROM user_identities WHERE provider = $1 AND provider_user_id = $2 AND role = $3";
    /** Largest notification body accepted; Apple's JWS is a few hundred bytes. */
    static final int MAX_APPLE_NOTIFICATION = 16 * 1024;
    /** serde_json::from_slice::<Value>: one value, nothing after it; a repeated key keeps the last. */
    private static final tools.jackson.databind.json.JsonMapper VALUE = tools.jackson.databind.json.JsonMapper.builder()
            .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final JdbcClient db;
    private final Config cfg;
    private final TransactionTemplate tx;
    private final Social social;
    private final Apple apple;
    private final AuthRoutes auth;
    private final malkkeum.api.privacy.Privacy privacy;
    private final malkkeum.api.privacy.PartnerDeletion partners;

    public SocialRoutes(JdbcClient db, Config cfg, TransactionTemplate tx, Social social, Apple apple, AuthRoutes auth,
            malkkeum.api.privacy.Privacy privacy, malkkeum.api.privacy.PartnerDeletion partners) {
        this.privacy = privacy;
        this.partners = partners;
        this.db = db;
        this.cfg = cfg;
        this.tx = tx;
        this.social = social;
        this.apple = apple;
        this.auth = auth;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record SocialLogin(@Req String provider, @Req String token, @Body.Default String nonce, @Body.Default String authorizationCode, @Req AuthRoutes.Audience audience,
            @Body.Default JsonNode attribution, @Body.Default @JsonDeserialize(using = Serde.DefaultList.class) List<Consents.ConsentChange> consents) {}

    @PostMapping("/v1/auth/social")
    public ResponseEntity<byte[]> socialLogin(HttpServletRequest req) {
        SocialLogin r = AuthRoutes.body(req, SocialLogin.class);
        if (!PROVIDERS.contains(r.provider())) throw ApiError.badRequest("invalid_provider");
        if (r.token().isEmpty() || Codec.utf8(r.token()).length > MAX_SOCIAL_TOKEN) throw ApiError.badRequest("invalid_token");
        String nonce = r.nonce() == null || r.nonce().isEmpty() ? null : r.nonce();
        Social.SocialUser user = social.verify(r.provider(), r.token(), nonce);
        Auth.Role role = r.audience().role();
        Map<String, Object> attribution = Acquisition.clean(r.attribution());
        Object[] found = findOrCreateIdentity(r.provider(), user, role, attribution, r.consents());
        UUID id = (UUID) found[0];
        auth.ensureActive(id, role);
        // As the phone sign-in (AuthRoutes.verify): with the team app on, a team leader signs in only there, bound to a device.
        if (role == Auth.Role.PRO && Features.on(db, Features.TEAM_APP) && Guard.isTeamLeader(db, id)) throw ApiError.conflict("use_team_app");
        String code = r.authorizationCode();
        boolean codeOk = code != null && !code.isEmpty() && Codec.utf8(code).length <= MAX_SOCIAL_TOKEN;
        String refresh = r.provider().equals("apple") && codeOk ? apple.exchangeCode(user.audience(), code, user.providerUserId()) : user.refreshToken();
        if (refresh != null) storeSocialToken(r.provider(), user, role, refresh);
        boolean needsPhone = Sql.on(db, "SELECT phone IS NULL FROM " + (role == Auth.Role.PRO ? "pros" : "users") + " WHERE id = $1", id)
                .query(Boolean.class).single();
        Map<String, Object> out = auth.issueTokens(id, role, (Boolean) found[1], null);
        out.put("needs_phone", needsPhone);
        return Http.json(200, out);
    }

    /** Keeps the newest provider refresh token for the identity, encrypted with DATA_KEY. */
    private void storeSocialToken(String provider, Social.SocialUser user, Auth.Role role, String token) {
        Sql.on(db, """
                INSERT INTO social_tokens (identity_id, client_id, refresh_token_enc)
                         SELECT id, $4, $5 FROM user_identities WHERE provider = $1 AND provider_user_id = $2 AND role = $3
                         ON CONFLICT (identity_id) DO UPDATE SET client_id = EXCLUDED.client_id, refresh_token_enc = EXCLUDED.refresh_token_enc, updated_at = now()""",
                provider, user.providerUserId(), role.asStr(), user.audience() == null ? "" : user.audience(),
                Crypto.encrypt(cfg.dataKey(), Crypto.Aad.SOCIAL_TOKEN, token)).update();
    }

    private Optional<UUID> findIdentity(String provider, Social.SocialUser user, Auth.Role role) {
        return Sql.on(db, IDENTITY_SQL, provider, user.providerUserId(), role.asStr()).query(UUID.class).optional();
    }

    /**
     * Finds the account behind a provider identity, or creates it with its identity row and sign-up consents in one
     * transaction, so a new customer refused for missing consents leaves no account or identity behind. (id, is_new).
     */
    private Object[] findOrCreateIdentity(String provider, Social.SocialUser user, Auth.Role role, Map<String, Object> attribution,
            List<Consents.ConsentChange> consents) {
        Optional<UUID> existing = findIdentity(provider, user, role);
        if (existing.isPresent()) return new Object[] {existing.get(), false};
        UUID created = tx.execute(s -> {
            UUID id = role == Auth.Role.PRO
                    ? db.sql("INSERT INTO pros DEFAULT VALUES RETURNING id").query(UUID.class).single()
                    : Sql.on(db, "INSERT INTO users (acquisition) VALUES ($1) RETURNING id", Sql.jsonb(attribution)).query(UUID.class).single();
            int linked = Sql.on(db, "INSERT INTO user_identities (provider, provider_user_id, role, subject_id, email) VALUES ($1,$2,$3,$4,$5) ON CONFLICT DO NOTHING",
                    provider, user.providerUserId(), role.asStr(), id, user.email()).update();
            if (linked == 0) {
                s.setRollbackOnly(); // a parallel first sign-in with the same identity won: use its account
                return null;
            }
            if (role == Auth.Role.PRO) {
                Sql.on(db, "INSERT INTO partner_prefs (pro_id) VALUES ($1) ON CONFLICT DO NOTHING", id).update();
                // Phone is unknown until verified; the owner row takes it when /partner/me/phone succeeds.
                Sql.on(db, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '', '', 'owner', 'active')", id).update();
            }
            if (role == Auth.Role.CUSTOMER) Consents.recordSignup(db, id, consents);
            return id;
        });
        if (created != null) return new Object[] {created, true};
        return new Object[] {findIdentity(provider, user, role).orElseThrow(() -> ApiError.internal("identity vanished", null)), false};
    }

    // ------------------------------------------------------------------ Apple server-to-server notifications

    /** The {@code payload} JWS from Apple's POST: a JSON object {"payload": ...}, or the same field form-encoded. */
    static String applePayload(byte[] body) {
        JsonNode v = null;
        try {
            v = VALUE.readTree(body);
        } catch (JacksonException e) {
            // not JSON: try the form below
        }
        if (v != null) {
            JsonNode p = v.isObject() ? v.get("payload") : null;
            return p != null && p.isString() ? p.stringValue() : null;
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(body)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
        return formField(text, "payload");
    }

    /** The first {@code name} value of "http://form.invalid/?{text}" parsed by the url crate (query up to '#', form decoding). */
    static String formField(String text, String name) {
        // The URL parser drops ASCII tab and newline anywhere and C0/space at the ends of the input.
        String t = text.replaceAll("[\t\n\r]", "").replaceAll("[\\x00-\\x20]+$", "");
        int hash = t.indexOf('#');
        String query = hash < 0 ? t : t.substring(0, hash);
        for (String pair : query.split("&", -1)) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = formDecode(eq < 0 ? pair : pair.substring(0, eq));
            if (k.equals(name)) return formDecode(eq < 0 ? "" : pair.substring(eq + 1));
        }
        return null;
    }

    /** application/x-www-form-urlencoded value: '+' is a space, %XX a byte, invalid UTF-8 replaced (form_urlencoded::parse). */
    static String formDecode(String s) {
        byte[] in = s.getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(in.length);
        for (int i = 0; i < in.length; i++) {
            byte b = in[i];
            if (b == '+') {
                out.write(' ');
            } else if (b == '%' && i + 2 < in.length && hex(in[i + 1]) >= 0 && hex(in[i + 2]) >= 0) {
                out.write(hex(in[i + 1]) * 16 + hex(in[i + 2]));
                i += 2;
            } else {
                out.write(b);
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static int hex(byte b) { return Character.digit(b, 16); }

    /**
     * Sign in with Apple server-to-server notifications (register this URL in the Apple developer account). Unsigned,
     * forged or foreign notifications get 401; a replayed one is acknowledged without acting again.
     */
    @PostMapping("/v1/auth/apple/notifications")
    public ResponseEntity<byte[]> appleNotifications(HttpServletRequest req) {
        byte[] body = Body.bytes(req, AuthRoutes.AUTH_BODY_LIMIT);
        if (body.length > MAX_APPLE_NOTIFICATION) throw ApiError.badRequest("invalid_payload");
        String jws = applePayload(body);
        if (jws == null || jws.isEmpty()) throw ApiError.badRequest("invalid_payload");
        Apple.Notification n = apple.verifyNotification(jws);
        appleNotification(db, privacy, partners, n);
        return Http.json(200, Json.obj("ok", true));
    }

    /** Acts on a verified notification once per jti (Apple may deliver it again); on any error the jti is released so Apple's retry is handled. */
    static void appleNotification(JdbcClient db, malkkeum.api.privacy.Privacy privacy, malkkeum.api.privacy.PartnerDeletion partners, Apple.Notification n) {
        Optional<String> claimed = Sql.on(db, "INSERT INTO apple_notifications (jti, event_type) VALUES ($1, $2) ON CONFLICT DO NOTHING RETURNING jti", n.jti(), n.kind())
                .query(String.class).optional();
        if (claimed.isEmpty()) return;
        try {
            handleAppleEvent(db, privacy, partners, n);
        } catch (RuntimeException e) {
            Sql.on(db, "DELETE FROM apple_notifications WHERE jti = $1", n.jti()).update();
            throw e;
        }
    }

    /**
     * account-delete: the accounts signed in with that Apple ID are deleted; a partner blocked by open work is marked and
     * deleted by the retention job later. consent-revoked: sessions end and the stored Apple token is dropped.
     * rust: privacy.rs::handle_apple_event.
     */
    private static void handleAppleEvent(JdbcClient db, malkkeum.api.privacy.Privacy privacy, malkkeum.api.privacy.PartnerDeletion partners,
            Apple.Notification n) {
        List<Object[]> accounts = Sql.on(db, "SELECT id, role, subject_id FROM user_identities WHERE provider = 'apple' AND provider_user_id = $1", n.sub())
                .query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class)}).list();
        boolean delete = n.kind().equals("account-delete") || n.kind().equals("account-deleted");
        for (Object[] a : accounts) {
            UUID subject = (UUID) a[2];
            if (delete && a[1].equals("customer")) {
                privacy.deleteAccount(subject);
            } else if (delete) {
                try {
                    partners.deletePro(subject);
                } catch (ApiError e) {
                    if (e.status() != 409) throw e;
                    Sql.on(db, "UPDATE pros SET deletion_requested_at = COALESCE(deletion_requested_at, now()) WHERE id = $1", subject).update();
                }
            } else if (n.kind().equals("consent-revoked")) {
                Sql.on(db, "DELETE FROM social_tokens WHERE identity_id = $1", a[0]).update();
                Sql.on(db, "UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND revoked_at IS NULL", subject).update();
            }
        }
    }
}
