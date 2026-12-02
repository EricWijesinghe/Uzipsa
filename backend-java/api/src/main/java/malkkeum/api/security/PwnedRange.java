package malkkeum.api.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Pwned Passwords range lookup (k-anonymity): the SHA-1 of the password in upper-case hex, of which only the first five
 * characters leave the server; the answer lists every known suffix under that prefix and the match is made here.
 * {@code Add-Padding} makes the answer size say nothing about the prefix (padding rows carry a count of 0). Fail-open:
 * an unreachable or slow service (2 s) answers {@link Result#UNKNOWN} and never blocks a password.
 */
@Component
public class PwnedRange {
    private static final Logger LOG = LoggerFactory.getLogger(PwnedRange.class);
    public static final String API = "https://api.pwnedpasswords.com";
    static final Duration TIMEOUT = Duration.ofSeconds(2);
    static final int PREFIX_CHARS = 5;
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();

    public enum Result { HIT, MISS, UNKNOWN }

    private volatile String base = API;

    /** Sends lookups to {@code url} (a test stand-in) instead of the real service. */
    public PwnedRange withBase(String url) {
        base = url.replaceAll("/+$", "");
        return this;
    }

    public Result check(String password) {
        String hex = sha1Hex(password);
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/range/" + hex.substring(0, PREFIX_CHARS))).timeout(TIMEOUT)
                .header("Add-Padding", "true").header("User-Agent", "uzipsa-breach-check").GET().build();
        CompletableFuture<HttpResponse<String>> call = HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            // A hard bound on the whole answer, body included (the request timeout stops at the headers).
            HttpResponse<String> r = call.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            if (r.statusCode() != 200) {
                LOG.warn("breach check unavailable: status {}", r.statusCode());
                return Result.UNKNOWN;
            }
            return listed(r.body(), hex.substring(PREFIX_CHARS)) ? Result.HIT : Result.MISS;
        } catch (TimeoutException | ExecutionException e) {
            call.cancel(true);
            LOG.warn("breach check unavailable: {}", e.getClass().getSimpleName());
            return Result.UNKNOWN;
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            return Result.UNKNOWN;
        }
    }

    /** True when {@code suffix} is a row {@code SUFFIX:COUNT} with a count above 0 (padding rows have 0). */
    static boolean listed(String body, String suffix) {
        for (String line : body.split("\r?\n")) {
            int colon = line.indexOf(':');
            if (colon < 0 || !line.substring(0, colon).trim().equalsIgnoreCase(suffix)) continue;
            try {
                return Long.parseLong(line.substring(colon + 1).trim()) > 0;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return false;
    }

    /** SHA-1 is what the range API indexes by; it is a lookup key here, not a password hash. */
    static String sha1Hex(String password) {
        try {
            return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-1").digest(password.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 missing from the JDK", e);
        }
    }
}
