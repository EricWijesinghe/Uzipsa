package malkkeum.api.integrations;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;
import java.util.OptionalInt;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.security.Codec;

/**
 * The setup wizard's connection checks: one read-only call per provider with the saved keys, answered by its HTTP
 * status. Empty means the provider could not be reached. rust: providers/toss_payments.rs::{check, reads_order},
 * providers.rs::payout_balance_check, providers/sms.rs::check, providers/fcm.rs::exchange, address.rs::check.
 */
public final class SetupProbe {
    static final String TOSS_API = "https://api.tosspayments.com";
    /** An order that cannot exist: 404 means the secret key was accepted. */
    static final String SETUP_CHECK_ORDER = "dahae-setup-check";
    public static final String SOLAPI_BALANCE_URL = "https://api.solapi.com/cash/v1/balance";
    public static final String SOLAPI_SENDERS_URL = "https://api.solapi.com/senderid/v1/numbers";
    static final String EGRESS_IP_URL = "https://api.ipify.org";
    static final String FCM_TOKEN_URL = "https://oauth2.googleapis.com/token";
    static final String FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
    static final String FCM_GRANT_TYPE = "urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer";
    static final long ASSERTION_TTL_SECS = 3600;
    static final String JUSO_API = "https://business.juso.go.kr/addrlink/addrLinkApi.do";
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final int SALT_BYTES = 16;
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL).build();

    private SetupProbe() {}

    private static String basic(String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((secret + ":").getBytes(StandardCharsets.UTF_8));
    }

    /** Status of one request, or empty when it could not be sent or answered (reqwest's transport error). */
    private static OptionalInt status(HttpRequest.Builder b) {
        try {
            return OptionalInt.of(HTTP.send(b.timeout(HTTP_TIMEOUT).build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        } catch (IOException | IllegalArgumentException e) {
            return OptionalInt.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return OptionalInt.empty();
        }
    }

    private static String seg(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }

    /** Toss Payments: look up an order that cannot exist with this secret. */
    public static OptionalInt tossCheck(String secret) {
        return status(HttpRequest.newBuilder(URI.create(TOSS_API + "/v1/payments/orders/" + SETUP_CHECK_ORDER)).header("authorization", basic(secret)).GET());
    }

    /** Whether {@code secret} reads {@code orderId} (2xx): a changed key still belongs to the MID that order was paid on. Empty: unreachable. */
    public static java.util.Optional<Boolean> tossReadsOrder(String secret, String orderId) {
        OptionalInt s = status(HttpRequest.newBuilder(URI.create(TOSS_API + "/v1/payments/orders/" + seg(orderId))).header("authorization", basic(secret)).GET());
        return s.isPresent() ? java.util.Optional.of(s.getAsInt() / 100 == 2) : java.util.Optional.empty();
    }

    /** Toss: DELETE /v1/billing/{key} on the billing MID. True when done (2xx, or 404: already gone); anything else fails closed. */
    public static boolean tossDeleteBillingKey(String billingSecret, String billingKey) {
        OptionalInt s = status(HttpRequest.newBuilder(URI.create(TOSS_API + "/v1/billing/" + seg(billingKey))).header("authorization", basic(billingSecret)).DELETE());
        return s.isPresent() && (s.getAsInt() / 100 == 2 || s.getAsInt() == 404);
    }

    /** Toss payouts: GET /v2/balances (read-only) with the saved secret key. */
    public static OptionalInt payoutBalanceCheck(String secret) {
        return status(HttpRequest.newBuilder(URI.create(TOSS_API + "/v2/balances")).header("authorization", basic(secret)).GET());
    }

    /** One answer: its status and body. */
    public record Reply(int status, String body) {}

    /** A GET answered with its body, or empty when it could not be sent or answered. */
    private static java.util.Optional<Reply> fetch(HttpRequest.Builder b) {
        try {
            HttpResponse<String> r = HTTP.send(b.timeout(HTTP_TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofString());
            return java.util.Optional.of(new Reply(r.statusCode(), r.body()));
        } catch (IOException | IllegalArgumentException e) {
            return java.util.Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return java.util.Optional.empty();
        }
    }

    /** Solapi: one signed read ({@link #SOLAPI_BALANCE_URL}, {@link #SOLAPI_SENDERS_URL}); reads send nothing. */
    public static java.util.Optional<Reply> solapiGet(malkkeum.api.core.Config.Solapi cfg, String url) {
        String date = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        String auth = Sms.authHeader(cfg.apiKey(), cfg.apiSecret(), date, Codec.hex(Codec.random(SALT_BYTES)));
        return fetch(HttpRequest.newBuilder(URI.create(url)).header("authorization", auth));
    }

    /** This server's public (egress) address as outside services see it, or empty. Solapi sends only from allow-listed IPs. */
    public static java.util.Optional<String> egressIp() {
        return fetch(HttpRequest.newBuilder(URI.create(EGRESS_IP_URL))).filter(r -> r.status() / 100 == 2).map(r -> r.body().strip())
                .filter(ip -> ip.matches("[0-9.]{7,15}|[0-9a-fA-F:]{2,39}"));
    }

    /** FCM: trade a signed assertion for an access token; true on a 2xx answer with an access token. */
    public static boolean fcmExchange(Object account, long now) {
        String email = Json.str(account, "client_email");
        String pem = Json.str(account, "private_key");
        if (email == null || pem == null) return false;
        String jwt;
        try {
            jwt = signRs256(pem, SerdeJson.write(Json.obj("iss", email, "scope", FCM_SCOPE, "aud", FCM_TOKEN_URL, "iat", now, "exp", now + ASSERTION_TTL_SECS)));
        } catch (java.security.GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(FCM_TOKEN_URL)).timeout(HTTP_TIMEOUT).header("content-type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=" + FCM_GRANT_TYPE + "&assertion=" + jwt)).build();
        try {
            HttpResponse<String> r = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            return r.statusCode() / 100 == 2 && SerdeJson.parse(r.body()) instanceof Map<?, ?> m && m.get("access_token") instanceof String
                    && m.get("expires_in") instanceof Long;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** RS256 JWT over {@code claims} with a PKCS#8 PEM key (Google service-account keys are PKCS#8). */
    static String signRs256(String pem, String claims) throws java.security.GeneralSecurityException {
        String body = pem.replace("\\n", "\n").replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
        PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
        String msg = b64.encodeToString("{\"typ\":\"JWT\",\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + b64.encodeToString(claims.getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(key);
        s.update(msg.getBytes(StandardCharsets.US_ASCII));
        return msg + "." + b64.encodeToString(s.sign());
    }

    /** Outcome of the juso check: connected, the key refused (E0001, E0014), or another provider error. */
    public enum Juso { CONNECTED, INVALID_KEY, PROVIDER_ERROR }

    /** juso: a fixed keyword must return a clean response. */
    public static Juso jusoCheck(String key) {
        String url = JUSO_API + "?confmKey=" + seg(key) + "&currentPage=1&countPerPage=10&keyword=" + seg("세종대로") + "&resultType=json";
        try {
            HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(HTTP_TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 != 2) return Juso.PROVIDER_ERROR;
            Object v = SerdeJson.parse(r.body());
            Object root = Json.at(v, "results") instanceof Map<?, ?> res ? res : v;
            String code = Json.str(root, "common", "errorCode");
            if ("0".equals(code)) return Juso.CONNECTED;
            return "E0001".equals(code) || "E0014".equals(code) ? Juso.INVALID_KEY : Juso.PROVIDER_ERROR;
        } catch (IOException | IllegalArgumentException e) {
            return Juso.PROVIDER_ERROR;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Juso.PROVIDER_ERROR;
        }
    }
}
