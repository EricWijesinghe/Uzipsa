package malkkeum.api.integrations;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Crypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Disconnects an account's social sign-ins at the providers when the account is deleted: Apple revoke (5.1.1(v)), Kakao
 * unlink, Naver token delete. Google keeps no stored token. Best effort: a missing key or a provider error is logged
 * without token values and never undoes the deletion. rust: providers/social.rs::{links, unlink, kakao_unlink,
 * naver_delete}, providers/apple.rs::revoke.
 */
@Component
public class SocialUnlink {
    private static final Logger LOG = LoggerFactory.getLogger(SocialUnlink.class);
    static final String KAKAO_UNLINK_URL = "https://kapi.kakao.com/v1/user/unlink";
    static final String FORM = "application/x-www-form-urlencoded";

    /** One social sign-in of an account, read inside the deletion transaction so it can be unlinked after commit. */
    public record Link(String provider, String userId, String clientId, String token) {
        @Override public String toString() { return "Link[provider=" + provider + "]"; }
    }

    private final Providers providers;
    private final Social social;
    private final Config cfg;

    public SocialUnlink(Providers providers, Social social, Config cfg) {
        this.providers = providers;
        this.social = social;
        this.cfg = cfg;
    }

    /** The account's sign-ins with their decrypted stored tokens (a token that does not decrypt is treated as absent). */
    public static List<Link> links(JdbcClient tx, byte[] dataKey, String role, UUID subject) {
        return Sql.on(tx, """
                SELECT i.provider, i.provider_user_id, t.client_id, t.refresh_token_enc
                         FROM user_identities i LEFT JOIN social_tokens t ON t.identity_id = i.id WHERE i.role = $1 AND i.subject_id = $2""", role, subject)
                .query((rs, n) -> {
                    String enc = rs.getString(4);
                    String token = enc == null ? null : Crypto.decrypt(dataKey, Crypto.Aad.SOCIAL_TOKEN, enc).orElse(null);
                    return new Link(rs.getString(1), rs.getString(2), rs.getString(3), token);
                }).list();
    }

    public void unlink(String role, UUID subject, List<Link> links) {
        for (Link l : links) {
            String failed;
            if (cfg.devMode()) {
                LOG.info("social sign-in unlinked provider={} has_token={}", l.provider(), l.token() != null);
                failed = null;
            } else {
                failed = switch (l.provider()) {
                    case "apple" -> appleRevoke(l.clientId(), l.token());
                    case "kakao" -> kakaoUnlink(l.userId());
                    case "naver" -> naverDelete(l.token());
                    default -> "unsupported";
                };
            }
            if (failed != null) LOG.warn("social sign-in not unlinked at the provider provider={} role={} subject={} reason={}", l.provider(), role, subject, failed);
        }
    }

    /** Form POST to a provider: the JSON reply on 2xx (null when not JSON), else throws the reason as an IllegalStateException. */
    private JsonNode postForm(String url, String auth, String form) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).header("content-type", FORM).POST(HttpRequest.BodyPublishers.ofString(form));
        if (auth != null) req.header("authorization", auth);
        HttpResponse<byte[]> r;
        try {
            r = social.send(req.build());
        } catch (ApiError e) {
            throw new IllegalStateException("provider_unreachable");
        }
        if (r.statusCode() / 100 != 2) throw new IllegalStateException("provider_error");
        return Social.json(r.body()).orElse(null);
    }

    private String appleRevoke(String clientId, String token) {
        var key = providers.integ().appleSignin();
        if (key.isEmpty()) return "not_configured";
        if (clientId == null || token == null) return "no_token";
        String secret = Apple.clientSecret(key.get(), clientId, Instant.now().getEpochSecond());
        if (secret == null) return "invalid_key";
        String form = Social.formBody("client_id", clientId, "client_secret", secret, "token", token, "token_type_hint", "refresh_token");
        return attempt(() -> postForm(Social.APPLE_ISS + "/auth/revoke", null, form));
    }

    private String kakaoUnlink(String userId) {
        var admin = providers.integ().kakaoAdminKey();
        if (admin.isEmpty()) return "not_configured";
        String form = Social.formBody("target_id_type", "user_id", "target_id", userId);
        return attempt(() -> postForm(KAKAO_UNLINK_URL, "KakaoAK " + admin.get(), form));
    }

    /** Naver: trade the stored refresh token for an access token, then delete it (this disconnects the app). */
    private String naverDelete(String refresh) {
        if (refresh == null) return "no_token";
        Integrations integ = providers.integ();
        if (integ.naverClientId().isEmpty() || integ.naverClientSecret().isEmpty()) return "not_configured";
        String id = integ.naverClientId().get();
        String secret = integ.naverClientSecret().get();
        try {
            JsonNode reply = postForm(Social.NAVER_TOKEN_URL, null,
                    Social.formBody("grant_type", "refresh_token", "client_id", id, "client_secret", secret, "refresh_token", refresh));
            String access;
            try {
                access = Social.naverAccessToken(reply);
            } catch (ApiError e) {
                return "token_expired";
            }
            JsonNode done = postForm(Social.NAVER_TOKEN_URL, null, Social.formBody("grant_type", "delete", "client_id", id, "client_secret", secret,
                    "access_token", access, "service_provider", "NAVER"));
            JsonNode result = done == null ? null : done.get("result");
            return result != null && result.isString() && result.stringValue().equals("success") ? null : "provider_error";
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
    }

    private static String attempt(Runnable call) {
        try {
            call.run();
            return null;
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
    }
}
