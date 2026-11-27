package malkkeum.api.integrations;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPrivateCrtKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import org.bouncycastle.asn1.pkcs.RSAPrivateKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Push to devices through Firebase Cloud Messaging HTTP v1: service-account JWT (RS256) -> OAuth access token (cached
 * until 60 s before expiry) -> {@code projects/{id}/messages:send} once per device token. Dev mode only logs.
 * rust: providers.rs::push_collect, providers/fcm.rs.
 */
@Component
public class Push {
    private static final Logger LOG = LoggerFactory.getLogger(Push.class);
    static final String SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
    static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    static final String SEND_BASE = "https://fcm.googleapis.com/v1/projects";
    /** `urn:ietf:params:oauth:grant-type:jwt-bearer`, percent-encoded for the form body. */
    static final String GRANT_TYPE = "urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer";
    static final long ASSERTION_TTL_SECS = 3600;
    /** Refresh the access token once less than this much lifetime is left. */
    static final Duration REFRESH_MARGIN = Duration.ofSeconds(60);
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final int HTTP_NOT_FOUND = 404;

    /** Push failed as a whole (not configured, or the token exchange failed). */
    public static final class PushError extends Exception {
        private static final long serialVersionUID = 1L;
        private final boolean notConfigured;

        PushError(String message, boolean notConfigured) {
            super(message, null, false, false);
            this.notConfigured = notConfigured;
        }

        String outcome() { return notConfigured ? "not_configured" : "provider_error"; }
    }

    private record Cached(Map<String, Object> account, String token, long expiresAt) {}

    private final Providers providers;
    private final JdbcClient db;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();
    private Cached cache;

    public Push(Providers providers, JdbcClient db) {
        this.providers = providers;
        this.db = db;
    }

    /** Pushes to every token. Returns the tokens the push service reports as dead, for the caller to prune. */
    public List<String> pushCollect(List<String> tokens, String title, String body, Object data) throws PushError {
        if (tokens.isEmpty()) return List.of();
        if (providers.dev()) {
            LOG.info("fake_push push sent count={} title={} body={} data={}", tokens.size(), title, body, SerdeJson.write(data));
            return List.of();
        }
        Map<String, Object> account = providers.integ().fcm().orElse(null);
        if (account == null) throw new PushError("provider not configured: push", true);
        try {
            List<String> dead = send(account, tokens, title, body, data);
            Ops.record(db, "push", null);
            return dead;
        } catch (PushError e) {
            Ops.record(db, "push", e.outcome());
            throw e;
        }
    }

    private List<String> send(Map<String, Object> account, List<String> tokens, String title, String body, Object data) throws PushError {
        String access = accessToken(account);
        URI url = URI.create(SEND_BASE + "/" + Json.str(account, "project_id") + "/messages:send");
        List<String> dead = new ArrayList<>();
        for (String token : tokens) {
            HttpRequest req = HttpRequest.newBuilder(url).timeout(HTTP_TIMEOUT).header("authorization", "Bearer " + access)
                    .header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(SerdeJson.write(message(token, title, body, data)))).build();
            HttpResponse<String> res;
            try {
                res = http.send(req, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                LOG.warn("fcm send failed error={}", e.toString());
                continue;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                LOG.warn("fcm send failed error=interrupted");
                continue;
            }
            int status = res.statusCode();
            if (status >= 200 && status <= 299) continue;
            if (status == HTTP_NOT_FOUND || res.body().contains("UNREGISTERED")) dead.add(token);
            else LOG.warn("fcm rejected message status={}", status);
        }
        return dead;
    }

    /** Held across the refresh so concurrent sends trigger one token exchange, not many. */
    private synchronized String accessToken(Map<String, Object> account) throws PushError {
        long now = System.nanoTime();
        if (cache != null && cache.account.equals(account) && usable(cache.expiresAt, now)) return cache.token;
        Object[] t = exchange(account, Instant.now().getEpochSecond());
        cache = new Cached(account, (String) t[0], now + Duration.ofSeconds((Long) t[1]).toNanos());
        return cache.token;
    }

    /** True while the cached token still has more than the refresh margin left at `now` (nanoTime). */
    static boolean usable(long expiresAt, long now) { return expiresAt - now > REFRESH_MARGIN.toNanos(); }

    /** Claims of the JWT assertion sent to the token endpoint (one hour, Google's maximum). */
    static Map<String, Object> assertionClaims(String clientEmail, long now) {
        return Json.obj("iss", clientEmail, "scope", SCOPE, "aud", TOKEN_URL, "iat", now, "exp", now + ASSERTION_TTL_SECS);
    }

    static String signAssertion(Map<String, Object> account, long now) throws PushError {
        Map<String, Object> c = assertionClaims(Json.str(account, "client_email"), now);
        // jsonwebtoken writes the struct in field order.
        String claims = "{\"iss\":" + SerdeJson.write(c.get("iss")) + ",\"scope\":" + SerdeJson.write(SCOPE) + ",\"aud\":" + SerdeJson.write(TOKEN_URL)
                + ",\"iat\":" + now + ",\"exp\":" + (now + ASSERTION_TTL_SECS) + "}";
        String input = b64("{\"typ\":\"JWT\",\"alg\":\"RS256\"}") + "." + b64(claims);
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(rsaKey(Json.str(account, "private_key")));
            sig.update(input.getBytes(StandardCharsets.US_ASCII));
            return input + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new PushError("provider not configured: fcm", true);
        }
    }

    /** A PEM RSA key, PKCS#8 (`PRIVATE KEY`, what Google issues) or PKCS#1 (`RSA PRIVATE KEY`). */
    static PrivateKey rsaKey(String pem) throws GeneralSecurityException {
        boolean pkcs1 = pem.contains("BEGIN RSA PRIVATE KEY");
        String b64 = pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        byte[] der = Base64.getDecoder().decode(b64);
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (!pkcs1) return kf.generatePrivate(new PKCS8EncodedKeySpec(der));
        RSAPrivateKey k = RSAPrivateKey.getInstance(der);
        return kf.generatePrivate(new RSAPrivateCrtKeySpec(k.getModulus(), k.getPublicExponent(), k.getPrivateExponent(), k.getPrime1(),
                k.getPrime2(), k.getExponent1(), k.getExponent2(), k.getCoefficient()));
    }

    private static String b64(String s) { return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8)); }

    /** Trades a signed assertion for an access token: [token, lifetime in seconds]. */
    Object[] exchange(Map<String, Object> account, long now) throws PushError {
        String jwt = signAssertion(account, now);
        HttpRequest req = HttpRequest.newBuilder(URI.create(TOKEN_URL)).timeout(HTTP_TIMEOUT).header("content-type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=" + GRANT_TYPE + "&assertion=" + jwt)).build();
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new PushError(e.toString(), false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PushError("interrupted", false);
        }
        if (res.statusCode() < 200 || res.statusCode() > 299) throw new PushError("fcm token exchange: " + res.statusCode(), false);
        Object t;
        try {
            t = SerdeJson.parse(res.body());
        } catch (IllegalArgumentException e) {
            throw new PushError(e.getMessage(), false);
        }
        if (!(Json.at(t, "access_token") instanceof String token) || !(Json.at(t, "expires_in") instanceof Long ttl) || ttl < 0) {
            throw new PushError("fcm token response unreadable", false);
        }
        return new Object[] {token, ttl};
    }

    /** FCM v1 message: `notification` shows in the OS tray, `data` reaches the app (values must be strings). */
    static Map<String, Object> message(String token, String title, String body, Object data) {
        return Json.obj("message", Json.obj("token", token, "notification", Json.obj("title", title, "body", body), "data", stringData(data),
                "android", Json.obj("priority", "HIGH"), "apns", Json.obj("payload", Json.obj("aps", Json.obj("sound", "default")))));
    }

    /** FCM data values must be strings: non-string JSON values are serialized. */
    static Map<String, Object> stringData(Object data) {
        Map<String, Object> out = new TreeMap<>();
        if (data instanceof Map<?, ?> m) m.forEach((k, v) -> out.put((String) k, v instanceof String s ? s : SerdeJson.write(v)));
        return out;
    }

}
