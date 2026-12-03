package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.regex.Pattern;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * M6.1: which customer web build /app/ serves ({@code feature.customer_web_expo}). Caddy asks {@link #pick} before every
 * file under /app/ and serves the Expo export for {@code expo}, the Flutter build otherwise. The developer's check reads
 * the Expo export through the web server's internal check site (deploy/Caddyfile, port 2023, never published): its shell
 * must load the bundle from /app/_expo/ and its health page must answer; only then may the switch go on
 * (FeatureRoutes.set). Works with the switch off. Java only.
 */
@RestController
public class CustomerWebRoutes {
    static final String CHECKED = "staff.customer_web_check";
    /** Caddy copies this header into the request (forward_auth copy_headers); always sent, so a client's own copy is replaced. */
    public static final String HEADER = "X-Customer-Web";
    /** The web server's check site, inside the compose network only. */
    static final String CHECK_SITE = "http://web:2023";
    static final int SELFTEST_HOURS = 24;
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
    private static final Pattern EXPO_SCRIPT = Pattern.compile("<script[^>]+src=\"/app/_expo/");
    private static final Pattern HEALTH = Pattern.compile("\"app\"\\s*:\\s*\"customer\"");

    private final JdbcClient db;
    private final Guard guard;
    private volatile String site = CHECK_SITE;

    public CustomerWebRoutes(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    /** Sends the check to {@code url} (a test stand-in) instead of the web server. */
    public CustomerWebRoutes withSite(String url) {
        site = url.replaceAll("/+$", "");
        return this;
    }

    /** Caddy's forward_auth for /app/* (deploy/Caddyfile): always 204, the header names the build. */
    @GetMapping("/internal/customer-web")
    public ResponseEntity<Void> pick() {
        return ResponseEntity.status(204).header(HEADER, Features.on(db, Features.CUSTOMER_WEB_EXPO) ? "expo" : "flutter").build();
    }

    @PostMapping("/v1/admin/customer-web/check")
    public ResponseEntity<byte[]> check(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        boolean shell = shellOk(fetch("/app/"));
        boolean health = healthOk(fetch("/app/health.json"));
        boolean ok = shell && health;
        Ops.audit(db, "staff", a.id(), CHECKED, Features.CUSTOMER_WEB_EXPO, Json.obj("ok", ok));
        return Http.json(200, Json.obj("ok", ok, "shell", shell, "health", health));
    }

    /** The switch's self-test: this developer's check passed within the last day (a later image could lack the build). */
    static boolean selfTested(JdbcClient db, UUID developer) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM audit_log WHERE action = $1 AND actor_id = $2 AND data->>'ok' = 'true' "
                + "AND created_at > now() - make_interval(hours => $3))", CHECKED, developer, SELFTEST_HOURS).query(Boolean.class).single();
    }

    /** The Expo shell: a 200 page whose scripts load from /app/_expo/ (the Flutter shell has none). */
    static boolean shellOk(String body) { return body != null && EXPO_SCRIPT.matcher(body).find(); }

    /** apps-expo/apps/customer/public/health.json, copied into the export. */
    static boolean healthOk(String body) { return body != null && HEALTH.matcher(body).find(); }

    /** The body of a 200 answer, or null (any other status, timeout or no web server). */
    private String fetch(String path) {
        HttpRequest r = HttpRequest.newBuilder(URI.create(site + path)).timeout(TIMEOUT).GET().build();
        try {
            HttpResponse<String> res = HTTP.send(r, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return res.statusCode() == 200 ? res.body() : null;
        } catch (java.io.IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }
}
