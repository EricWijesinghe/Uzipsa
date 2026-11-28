package malkkeum.api.integrations;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Codec;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Social sign-in: verifies a provider token server-side and returns the provider's stable user id. Dev mode accepts
 * {@code dev:<id>} for any provider without network. rust: providers/social.rs (verify, kakao, naver, the id-token
 * check and the JWKS cache).
 */
@Component
public class Social {
    static final String APPLE_ISS = "https://appleid.apple.com";
    static final String APPLE_KEYS_URL = "https://appleid.apple.com/auth/keys";
    static final String GOOGLE_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs";
    private static final List<String> GOOGLE_ISSUERS = List.of("accounts.google.com", "https://accounts.google.com");
    static final Duration KEYS_TTL = Duration.ofHours(6);
    /** An unknown kid may refetch the key set, but no more often than this (bogus kids must not hammer the provider). */
    static final Duration UNKNOWN_KID_REFETCH = Duration.ofMinutes(5);
    private static final int DEV_ID_MAX = 128;
    static final String NAVER_TOKEN_URL = "https://nid.naver.com/oauth2.0/token";
    static final String NAVER_PROFILE_URL = "https://openapi.naver.com/v1/nid/me";
    private static final String KAKAO_INFO_URL = "https://kapi.kakao.com/v1/user/access_token_info";
    private static final String KAKAO_ME_URL = "https://kapi.kakao.com/v2/user/me";
    private static final int NAVER_PARAM_MAX = 512;
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final int HTTP_SERVER_ERROR = 500;
    private static final int HTTP_OK_MIN = 200;
    private static final int HTTP_OK_MAX = 299;
    /** jsonwebtoken reads the header and claims with serde_json: duplicate keys and trailing text fail. */
    static final JsonMapper STRICT = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    /** The provider's answer: stable id, email, the app the id token was issued to, and Naver's refresh token. */
    public record SocialUser(String providerUserId, String email, String audience, String refreshToken) {}

    record Jwk(String kid, String n, String e) {}

    final HttpClient http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();
    private final Providers providers;
    final KeyCache appleKeys = new KeyCache(APPLE_KEYS_URL);
    private final KeyCache googleKeys = new KeyCache(GOOGLE_JWKS_URL);

    public Social(Providers providers) { this.providers = providers; }

    public SocialUser verify(String provider, String token, String nonce) {
        if (providers.dev() && token.startsWith("dev:")) {
            String id = token.substring(4);
            if (id.isEmpty() || Codec.utf8(id).length > DEV_ID_MAX) throw ApiError.badRequest("invalid_token");
            return new SocialUser(id, null, null, null);
        }
        return switch (provider) {
            case "kakao" -> kakao(token);
            case "naver" -> naver(token);
            case "google" -> verifyIdToken(googleKeys, token, GOOGLE_ISSUERS, providers.integ().googleClientIds(), nonce);
            case "apple" -> verifyIdToken(appleKeys, token, List.of(APPLE_ISS), providers.integ().appleClientIds(), nonce);
            default -> throw ApiError.badRequest("invalid_provider");
        };
    }

    /** Shared by the id-token providers: issuer, audience (our client id), and expiry all must hold. */
    static boolean idClaimsOk(boolean issuerOk, String audience, List<String> clientIds, long exp, long now) {
        return issuerOk && exp > now && clientIds.contains(audience);
    }

    /** Replay check: a token that carries a nonce must come with the raw nonce (or its SHA-256); a token without one passes. */
    static boolean nonceOk(String tokenNonce, String raw) {
        if (tokenNonce == null) return true;
        if (raw == null) return false;
        return tokenNonce.equals(raw) || tokenNonce.equals(Auth.sha256Hex(Codec.utf8(raw)));
    }

    /** serde_json Value as text: a string as is, a number in its JSON form, anything else empty. */
    static String jsonText(JsonNode v) {
        if (v == null) return "";
        if (v.isString()) return v.stringValue();
        if (v.isNumber()) return v.toString();
        return "";
    }

    static ApiError unreachable() { return ApiError.unavailable("provider_unreachable"); }

    /** Access-token lookup: 4xx means the token is bad, 5xx means the provider is down. */
    private JsonNode bearerJson(String url, String token) {
        HttpResponse<byte[]> r = send(HttpRequest.newBuilder(URI.create(url)).timeout(HTTP_TIMEOUT).header("authorization", "Bearer " + token).GET().build());
        if (r.statusCode() >= HTTP_SERVER_ERROR) throw unreachable();
        if (r.statusCode() < HTTP_OK_MIN || r.statusCode() > HTTP_OK_MAX) throw ApiError.unauthorized();
        return json(r.body()).orElseThrow(Social::unreachable);
    }

    HttpResponse<byte[]> send(HttpRequest req) {
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw unreachable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unreachable();
        }
    }

    static Optional<JsonNode> json(byte[] body) {
        try {
            return Optional.of(STRICT.readTree(body));
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    private SocialUser kakao(String token) {
        String appId = providers.integ().kakaoAppId().orElseThrow(() -> ApiError.unavailable("provider_not_configured"));
        JsonNode info = bearerJson(KAKAO_INFO_URL, token);
        if (!jsonText(info.get("app_id")).equals(appId)) throw ApiError.unauthorized();
        JsonNode me = bearerJson(KAKAO_ME_URL, token);
        String id = jsonText(me.get("id"));
        if (id.isEmpty()) throw ApiError.unauthorized();
        JsonNode account = me.get("kakao_account");
        JsonNode email = account == null ? null : account.get("email");
        return new SocialUser(id, email != null && email.isString() ? email.stringValue() : null, null, null);
    }

    /**
     * Naver tokens are issued per app and its profile call does not name the app, so the app sends the login code and
     * we redeem it with our own client id and secret: the access token we get back was issued to our app.
     */
    private SocialUser naver(String token) {
        String[] cs = splitNaverCode(token);
        if (cs == null) throw ApiError.badRequest("invalid_token");
        Integrations integ = providers.integ();
        if (integ.naverClientId().isEmpty() || integ.naverClientSecret().isEmpty()) throw ApiError.unavailable("provider_not_configured");
        // Form POST keeps client_secret out of the URL (proxy and access logs).
        String form = formBody("grant_type", "authorization_code", "client_id", integ.naverClientId().get(),
                "client_secret", integ.naverClientSecret().get(), "code", cs[0], "state", cs[1]);
        HttpResponse<byte[]> r = send(HttpRequest.newBuilder(URI.create(NAVER_TOKEN_URL)).timeout(HTTP_TIMEOUT)
                .header("content-type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build());
        if (r.statusCode() >= HTTP_SERVER_ERROR) throw unreachable();
        if (r.statusCode() < HTTP_OK_MIN || r.statusCode() > HTTP_OK_MAX) throw ApiError.unauthorized();
        JsonNode reply = json(r.body()).orElseThrow(Social::unreachable);
        String access = naverAccessToken(reply);
        SocialUser user = naverProfile(bearerJson(NAVER_PROFILE_URL, access));
        JsonNode refresh = reply.get("refresh_token");
        String rt = refresh != null && refresh.isString() && !refresh.stringValue().isEmpty() ? refresh.stringValue() : null;
        return new SocialUser(user.providerUserId(), user.email(), null, rt);
    }

    /** The app sends {@code code:state}. Both are opaque; neither may be empty or contain a colon. */
    static String[] splitNaverCode(String token) {
        int i = token.indexOf(':');
        if (i < 0) return null;
        String code = token.substring(0, i);
        String state = token.substring(i + 1);
        for (String s : new String[] {code, state}) {
            if (s.isEmpty() || Codec.utf8(s).length > NAVER_PARAM_MAX || s.contains(":")) return null;
        }
        return new String[] {code, state};
    }

    static String naverAccessToken(JsonNode v) {
        JsonNode t = v == null ? null : v.get("access_token");
        if (t == null || !t.isString() || t.stringValue().isEmpty()) throw ApiError.unauthorized();
        return t.stringValue();
    }

    static SocialUser naverProfile(JsonNode v) {
        JsonNode resp = v == null ? null : v.get("response");
        String id = jsonText(resp == null ? null : resp.get("id"));
        if (id.isEmpty()) throw ApiError.unauthorized();
        JsonNode email = resp.get("email");
        return new SocialUser(id, email != null && email.isString() ? email.stringValue() : null, null, null);
    }

    /** {@code application/x-www-form-urlencoded} body as the url crate's form serializer writes it (space as +). */
    static String formBody(String... kv) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i + 1 < kv.length; i += 2) parts.add(formEncode(kv[i]) + "=" + formEncode(kv[i + 1]));
        return String.join("&", parts);
    }

    private static String formEncode(String s) {
        // url's byte_serialize leaves *-._ and alphanumerics alone and writes space as +, like URLEncoder except for '~'.
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("~", "%7E");
    }

    /** Whether a cached key set may answer: a known kid for the full TTL, an unknown kid only until a refetch is allowed. */
    static boolean useCache(Duration age, boolean kidKnown) {
        return age.compareTo(kidKnown ? KEYS_TTL : UNKNOWN_KID_REFETCH) < 0;
    }

    /** A new fetch may start only once the last attempt is older than the unknown-kid wait. */
    static boolean mayRefetch(Duration lastAttemptAge) {
        return lastAttemptAge == null || lastAttemptAge.compareTo(UNKNOWN_KID_REFETCH) >= 0;
    }

    /** One provider's signing keys, cached process-wide, fetched one at a time. */
    final class KeyCache {
        private final String url;
        private volatile long storedAt;
        private volatile List<Jwk> stored;
        private volatile Long attemptAt;
        private final ReentrantLock fetching = new ReentrantLock();

        KeyCache(String url) { this.url = url; }

        private Duration age(long at) { return Duration.ofNanos(System.nanoTime() - at); }

        private Optional<Jwk> find(List<Jwk> keys, String kid) { return keys.stream().filter(k -> k.kid().equals(kid)).findFirst(); }

        /** The cache's answer for kid (a key, or 401 for an unknown kid), or empty when it is stale for this kid. */
        private Optional<Jwk> lookup(String kid) {
            List<Jwk> keys = stored;
            if (keys == null) return null;
            Optional<Jwk> known = find(keys, kid);
            if (!useCache(age(storedAt), known.isPresent())) return null;
            return known;
        }

        Jwk signingKey(String kid) {
            Optional<Jwk> r = lookup(kid);
            if (r != null) return r.orElseThrow(ApiError::unauthorized);
            fetching.lock();
            try {
                r = lookup(kid);
                if (r != null) return r.orElseThrow(ApiError::unauthorized);
                Long last = attemptAt;
                if (!mayRefetch(last == null ? null : age(last))) {
                    List<Jwk> keys = stored;
                    return (keys == null ? Optional.<Jwk>empty() : find(keys, kid)).orElseThrow(Social::unreachable);
                }
                return find(fetch(), kid).orElseThrow(ApiError::unauthorized);
            } finally {
                fetching.unlock();
            }
        }

        private List<Jwk> fetch() {
            attemptAt = System.nanoTime();
            HttpResponse<byte[]> r = send(HttpRequest.newBuilder(URI.create(url)).timeout(HTTP_TIMEOUT).GET().build());
            // reqwest's json() reads any status; a body that is not {keys: [{kid, n, e}]} counts as unreachable.
            JsonNode doc = json(r.body()).orElseThrow(Social::unreachable);
            JsonNode arr = doc.get("keys");
            if (arr == null || !arr.isArray()) throw unreachable();
            List<Jwk> keys = new ArrayList<>();
            for (JsonNode k : arr) {
                JsonNode kid = k.get("kid");
                JsonNode n = k.get("n");
                JsonNode e = k.get("e");
                if (kid == null || !kid.isString() || n == null || !n.isString() || e == null || !e.isString()) throw unreachable();
                keys.add(new Jwk(kid.stringValue(), n.stringValue(), e.stringValue()));
            }
            stored = List.copyOf(keys);
            storedAt = System.nanoTime();
            return stored;
        }
    }

    /** A verified RS256 JWS: header and claims as serde would read them. Any failure is 401. */
    record Rs256(JsonNode header, JsonNode claims) {}

    static String headerKid(String token) {
        int dot = token.indexOf('.');
        if (dot < 0) throw ApiError.unauthorized();
        JsonNode h = Codec.unb64url(token.substring(0, dot)).flatMap(Social::json).orElseThrow(ApiError::unauthorized);
        JsonNode kid = h.get("kid");
        JsonNode alg = h.get("alg");
        if (!h.isObject() || alg == null || !alg.isString() || kid == null || kid.isNull()) throw ApiError.unauthorized();
        if (!kid.isString()) throw ApiError.unauthorized();
        return kid.stringValue();
    }

    /** jsonwebtoken decode with Validation::new(RS256), exp/aud/required claims off: alg must be RS256 and the signature hold. */
    static JsonNode verifyRs256(String token, Jwk jwk) {
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) throw ApiError.unauthorized();
        JsonNode h = Codec.unb64url(parts[0]).flatMap(Social::json).orElseThrow(ApiError::unauthorized);
        JsonNode alg = h.isObject() ? h.get("alg") : null;
        if (alg == null || !alg.isString() || !alg.stringValue().equals("RS256")) throw ApiError.unauthorized();
        byte[] sig = Codec.unb64url(parts[2]).orElseThrow(ApiError::unauthorized);
        try {
            BigInteger n = new BigInteger(1, Codec.unb64url(jwk.n()).orElseThrow(ApiError::unauthorized));
            BigInteger e = new BigInteger(1, Codec.unb64url(jwk.e()).orElseThrow(ApiError::unauthorized));
            PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
            Signature v = Signature.getInstance("SHA256withRSA");
            v.initVerify(key);
            v.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!v.verify(sig)) throw ApiError.unauthorized();
        } catch (GeneralSecurityException ex) {
            throw ApiError.unauthorized();
        }
        JsonNode c = Codec.unb64url(parts[1]).flatMap(Social::json).orElseThrow(ApiError::unauthorized);
        if (!c.isObject()) throw ApiError.unauthorized();
        return c;
    }

    static String reqString(JsonNode c, String k) {
        JsonNode v = c.get(k);
        if (v == null || !v.isString()) throw ApiError.unauthorized();
        return v.stringValue();
    }

    static long reqI64(JsonNode c, String k) {
        JsonNode v = c.get(k);
        if (v == null || !v.isIntegralNumber() || !v.canConvertToLong()) throw ApiError.unauthorized();
        return v.longValue();
    }

    /** {@code Option<String>}: absent or null is None, a string is Some, anything else fails the decode. */
    static String optString(JsonNode c, String k) {
        JsonNode v = c.get(k);
        if (v == null || v.isNull()) return null;
        if (!v.isString()) throw ApiError.unauthorized();
        return v.stringValue();
    }

    /** id-token check shared by Apple and Google: RS256 against the provider's keys, then issuer, audience, expiry, nonce. */
    private SocialUser verifyIdToken(KeyCache cache, String token, List<String> issuers, List<String> ids, String nonce) {
        if (ids.isEmpty()) throw ApiError.unavailable("provider_not_configured");
        Jwk jwk = cache.signingKey(headerKid(token));
        JsonNode c = verifyRs256(token, jwk);
        String iss = reqString(c, "iss");
        String aud = reqString(c, "aud");
        String sub = reqString(c, "sub");
        long exp = reqI64(c, "exp");
        String email = optString(c, "email");
        String tokenNonce = optString(c, "nonce");
        if (!idClaimsOk(issuers.contains(iss), aud, ids, exp, Instant.now().getEpochSecond()) || !nonceOk(tokenNonce, nonce)) {
            throw ApiError.unauthorized();
        }
        return new SocialUser(sub, email, aud, null);
    }

    static String jsonOf(Object v) { return SerdeJson.write(v); }
}
