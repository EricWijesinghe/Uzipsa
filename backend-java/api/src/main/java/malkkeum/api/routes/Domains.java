package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Caddy's on-demand TLS gate: 200 for a former domain (alias) or a move in progress, 404 otherwise, 503 when the
 * aliases cannot be read. No rate limit (RateLimitFilter exempts the path). rust: domains.rs::tls_ask (+ load, ask_allows,
 * pending_allowed) and host_jobs.rs::valid_domain. Recording the current domain at startup lands with the console phase.
 */
@RestController
public class Domains {
    private static final Logger LOG = LoggerFactory.getLogger(Domains.class);
    private static final String SETTINGS_KEY = "domains";
    private static final long ASK_TTL_NANOS = 60_000_000_000L;
    /** `dahae domain` writes the host it is about to move to here and checks it over HTTPS before switching. */
    private static final String PENDING_FILE = "out/domain-pending";
    private static final Duration PENDING_TTL = Duration.ofMinutes(15);
    private static final int MAX_DOMAIN = 253;

    private record Cached(String db, long at, List<String> hosts) {}
    private static volatile Cached askCache;

    private final JdbcClient db;
    private final Config cfg;

    public Domains(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    /** The agent's DOMAIN_RE: lowercase labels, the last letters only or an `xn--` label, at most 253 characters, never `.local`. */
    static boolean validDomain(String d) {
        String[] labels = d.split("\\.", -1);
        String tld = labels[labels.length - 1];
        if (d.length() > MAX_DOMAIN || labels.length < 2 || !validTld(tld)) return false;
        for (int i = 0; i < labels.length - 1; i++) if (!validLabel(labels[i])) return false;
        return true;
    }

    private static boolean inner(char c) { return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'); }

    private static boolean validLabel(String l) {
        if (l.isEmpty() || l.length() > 63 || !inner(l.charAt(0)) || !inner(l.charAt(l.length() - 1))) return false;
        return l.chars().allMatch(c -> inner((char) c) || c == '-');
    }

    private static boolean validTld(String l) {
        if (l.startsWith("xn--")) {
            String p = l.substring(4);
            return !p.isEmpty() && p.length() <= 59 && p.chars().allMatch(c -> inner((char) c) || c == '-');
        }
        return l.length() >= 2 && l.length() <= 63 && l.chars().allMatch(c -> c >= 'a' && c <= 'z') && !l.equals("local");
    }

    /** Caddy may get a certificate for an alias or its `www.` form. */
    static boolean askAllows(List<String> aliases, String domain) {
        String d = domain;
        while (d.endsWith(".")) d = d.substring(0, d.length() - 1);
        d = asciiLower(d);
        String bare = d.startsWith("www.") ? d.substring(4) : d;
        for (String a : aliases) if (a.equals(d) || a.equals(bare)) return true;
        return false;
    }

    private static String asciiLower(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) out.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        return out.toString();
    }

    static boolean pendingAllows(String content, Duration age, String domain) {
        String host = RustStr.trim(content);
        return age.compareTo(PENDING_TTL) < 0 && validDomain(host) && askAllows(List.of(host), domain);
    }

    private boolean pendingAllowed(String domain) {
        Path path = cfg.hostJobsDir().resolve(PENDING_FILE);
        try {
            Duration age = Duration.between(Files.getLastModifiedTime(path).toInstant(), Instant.now());
            if (age.isNegative()) return false; // SystemTime::elapsed fails for a time in the future
            String content;
            try {
                content = Files.readString(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
                content = "";
            }
            return pendingAllows(content, age, domain);
        } catch (IOException e) {
            return false;
        }
    }

    /** Alias hosts of the `domains` row; an unreadable row counts as empty (logged). rust: domains.rs::load + parse. */
    static List<String> aliasesOf(Object v) {
        if (v == null) return List.of();
        if (!(v instanceof Map<?, ?> m) || !wellFormed(m)) {
            LOG.warn("domains row unreadable; treated as empty");
            return List.of();
        }
        List<String> hosts = new ArrayList<>();
        if (m.get("aliases") instanceof List<?> l) for (Object a : l) hosts.add((String) ((Map<?, ?>) a).get("host"));
        return hosts;
    }

    /** serde's Domains: every field optional, but a present field must have its type (entries need host and a time). */
    private static boolean wellFormed(Map<?, ?> m) {
        Object current = m.get("current");
        if (current != null && !(current instanceof String)) return false;
        if (!entries(m, "aliases", "since") || !entries(m, "retired", "at")) return false;
        if (m.containsKey("checklist")) {
            if (!(m.get("checklist") instanceof Map<?, ?> c) || !c.values().stream().allMatch(x -> x instanceof Boolean)) return false;
        }
        return true;
    }

    private static boolean entries(Map<?, ?> m, String key, String timeField) {
        if (!m.containsKey(key)) return true;
        if (!(m.get(key) instanceof List<?> l)) return false;
        for (Object e : l) {
            if (!(e instanceof Map<?, ?> em) || !(em.get("host") instanceof String) || !(em.get(timeField) instanceof String t)
                    || RustTime.parseUtc(t).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private List<String> aliasHosts() {
        String key = cfg.databaseUrl();
        Cached c = askCache;
        if (c != null && c.db.equals(key) && System.nanoTime() - c.at < ASK_TTL_NANOS) return c.hosts;
        List<String> hosts = aliasesOf(Json.setting(db, SETTINGS_KEY));
        askCache = new Cached(key, System.nanoTime(), hosts);
        return hosts;
    }

    /** Forget the cached aliases; called after the row changes. */
    public static void invalidate() { askCache = null; }

    @GetMapping("/internal/tls-ask")
    public ResponseEntity<Void> tlsAsk(HttpServletRequest req) {
        String domain = Query.parse(req.getQueryString()).req("domain");
        if (pendingAllowed(domain)) return ResponseEntity.ok().build();
        List<String> hosts;
        try {
            hosts = aliasHosts();
        } catch (RuntimeException e) {
            LOG.warn("tls-ask could not read the aliases: {}", e.toString());
            return ResponseEntity.status(503).build();
        }
        return askAllows(hosts, domain) ? ResponseEntity.ok().build() : ResponseEntity.status(404).build();
    }
}
