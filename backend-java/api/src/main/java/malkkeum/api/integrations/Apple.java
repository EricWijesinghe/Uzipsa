package malkkeum.api.integrations;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Sign in with Apple server calls: the client secret, the authorization-code exchange (its refresh token is kept only
 * to revoke the sign-in on account deletion) and verification of Apple's server-to-server notifications.
 * rust: providers/apple.rs (client_secret, exchange_at, exchange_code, decode_notification, verify_notification).
 */
@Component
public class Apple {
    private static final Logger LOG = LoggerFactory.getLogger(Apple.class);
    /** Each client secret lives 5 minutes; a fresh one per call is never stored. */
    static final long CLIENT_SECRET_TTL = 300;
    /** Clock skew allowed on a notification's iat. */
    static final long MAX_SKEW = 300;
    /** Oldest notification accepted (seen ids are kept for good; this bounds replay against a fresh database). */
    static final long MAX_AGE = 7L * 24 * 60 * 60;
    private static final int HTTP_OK_MIN = 200;
    private static final int HTTP_OK_MAX = 299;

    /** A verified server-to-server notification: its JWS id, event type and the Apple user id. */
    public record Notification(String jti, String kind, String sub) {}

    private final Providers providers;
    private final Social social;

    public Apple(Providers providers, Social social) {
        this.providers = providers;
        this.social = social;
    }

    /** ES256 JWT signed with the .p8 key: iss team id, sub the app's bundle id, header kid the key id. Null when the key does not sign. */
    static String clientSecret(Config.AppleSignIn key, String clientId, long now) {
        String header = "{\"typ\":\"JWT\",\"alg\":\"ES256\",\"kid\":" + Social.jsonOf(key.keyId()) + "}";
        String claims = "{\"iss\":" + Social.jsonOf(key.teamId()) + ",\"iat\":" + now + ",\"exp\":" + (now + CLIENT_SECRET_TTL)
                + ",\"aud\":" + Social.jsonOf(Social.APPLE_ISS) + ",\"sub\":" + Social.jsonOf(clientId) + "}";
        String msg = Codec.b64url(Codec.utf8(header)) + "." + Codec.b64url(Codec.utf8(claims));
        try {
            String body = key.privateKey().replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
            PrivateKey pk = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
            Signature s = Signature.getInstance("SHA256withECDSAinP1363Format");
            s.initSign(pk);
            s.update(msg.getBytes(StandardCharsets.US_ASCII));
            return msg + "." + Codec.b64url(s.sign());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }

    /** sub of an id token Apple's token endpoint returned to us over TLS (no signature check needed for that). */
    static String idTokenSub(String idToken) {
        String[] parts = idToken.split("\\.", -1);
        if (parts.length < 2) return null;
        JsonNode c = Codec.unb64url(parts[1]).flatMap(Social::json).orElse(null);
        JsonNode sub = c == null ? null : c.get("sub");
        return sub != null && sub.isString() ? sub.stringValue() : null;
    }

    /** POST {base}/auth/token with the code; the refresh token only when Apple's id token names the same user. Else the reason. */
    String exchangeAt(String base, Config.AppleSignIn key, String clientId, String code, String sub, String[] reason) {
        String secret = clientSecret(key, clientId, Instant.now().getEpochSecond());
        if (secret == null) {
            reason[0] = "invalid_key";
            return null;
        }
        String form = Social.formBody("client_id", clientId, "client_secret", secret, "code", code, "grant_type", "authorization_code");
        HttpResponse<byte[]> r;
        try {
            r = social.send(HttpRequest.newBuilder(URI.create(base + "/auth/token")).header("content-type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build());
        } catch (ApiError e) {
            reason[0] = "provider_unreachable";
            return null;
        }
        if (r.statusCode() < HTTP_OK_MIN || r.statusCode() > HTTP_OK_MAX) {
            reason[0] = "provider_error";
            return null;
        }
        JsonNode reply = Social.json(r.body()).orElse(null);
        if (reply == null) {
            reason[0] = "provider_error";
            return null;
        }
        JsonNode idToken = reply.get("id_token");
        String got = idToken != null && idToken.isString() ? idTokenSub(idToken.stringValue()) : null;
        if (!sub.equals(got)) {
            reason[0] = "user_mismatch";
            return null;
        }
        JsonNode rt = reply.get("refresh_token");
        if (rt == null || !rt.isString() || rt.stringValue().isEmpty()) {
            reason[0] = "no_refresh_token";
            return null;
        }
        return rt.stringValue();
    }

    /** Refresh token for a sign-in, or null (logged) when the key is not set up or Apple refuses the code. Sign-in never fails here. */
    public String exchangeCode(String clientId, String code, String sub) {
        if (providers.dev()) return "dev-refresh-" + Auth.sha256Hex(Codec.utf8(code));
        String[] reason = {"not_configured"};
        String token = null;
        var key = providers.integ().appleSignin();
        if (key.isPresent() && clientId != null) token = exchangeAt(Social.APPLE_ISS, key.get(), clientId, code, sub, reason);
        if (token == null) LOG.warn("apple code not exchanged; this sign-in cannot be revoked on deletion reason={}", reason[0]);
        return token;
    }

    /** Signature (RS256, Apple's key), issuer, audience, iat not in the future or over a week old, exp when present, a typed event. */
    static Notification decodeNotification(String jws, Social.Jwk jwk, List<String> clientIds, long now) {
        JsonNode c = Social.verifyRs256(jws, jwk);
        String iss = Social.reqString(c, "iss");
        String aud = Social.reqString(c, "aud");
        long iat = Social.reqI64(c, "iat");
        JsonNode expNode = c.get("exp");
        Long exp = expNode == null || expNode.isNull() ? null : Social.reqI64(c, "exp");
        String jti = Social.reqString(c, "jti");
        JsonNode events = c.get("events");
        if (events == null) throw ApiError.unauthorized(); // serde: a missing Value field is an error
        boolean fresh = iat <= now + MAX_SKEW && iat >= now - MAX_AGE && (exp == null || exp > now);
        if (!iss.equals(Social.APPLE_ISS) || !clientIds.contains(aud) || !fresh || jti.isEmpty()) throw ApiError.unauthorized();
        if (events.isString()) events = Social.json(Codec.utf8(events.stringValue())).orElseThrow(ApiError::unauthorized);
        JsonNode kind = events.isObject() ? events.get("type") : null;
        JsonNode sub = events.isObject() ? events.get("sub") : null;
        if (kind == null || !kind.isString() || sub == null || !sub.isString() || sub.stringValue().isEmpty()) throw ApiError.unauthorized();
        String k = kind.stringValue().equals("account-deleted") ? "account-delete" : kind.stringValue();
        return new Notification(jti, k, sub.stringValue());
    }

    /** Verifies a notification JWS against Apple's published keys (cached). */
    public Notification verifyNotification(String jws) {
        String kid = Social.headerKid(jws);
        List<String> ids = providers.integ().appleClientIds();
        if (ids.isEmpty()) throw ApiError.unavailable("provider_not_configured");
        Social.Jwk jwk = social.appleKeys.signingKey(kid);
        return decodeNotification(jws, jwk, ids, Instant.now().getEpochSecond());
    }
}
