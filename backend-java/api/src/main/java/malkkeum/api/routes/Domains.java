package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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
import malkkeum.api.core.SerdeJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Caddy's on-demand TLS gate: 200 for a former domain (alias) or a move in progress, 404 otherwise, 503 when the
 * aliases cannot be read. No rate limit (RateLimitFilter exempts the path). rust: domains.rs::tls_ask (+ load, ask_allows,
 * pending_allowed) and host_jobs.rs::valid_domain. At startup the former domains join ALLOWED_ORIGINS
 * ({@link #withFormerOrigins}); writing the move into the row lands with the console phase.
 */
@RestController
public class Domains {
    private static final Logger LOG = LoggerFactory.getLogger(Domains.class);
    private static final String SETTINGS_KEY = "domains";
    private static final long ASK_TTL_NANOS = 60_000_000_000L;
    /** `dahae domain` writes the host it is about to move to here and checks it over HTTPS before switching. */
    private static final String PENDING_FILE = "out/domain-pending";
    /** `dahae domain` writes the host it tried here before it moves back. */
    private static final String ROLLED_BACK_FILE = "out/domain-rolled-back";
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

    /** The host of PUBLIC_BASE_URL when it is a public domain, else null (dev addresses have no former domains). */
    static String baseHost(String baseUrl) {
        String h;
        try {
            h = java.net.URI.create(baseUrl).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (h == null) return null;
        h = asciiLower(h);
        return validDomain(h) ? h : null;
    }

    /** Origins of the former domains, set once at start (rust: util.rs::FORMER_BASES): own_upload accepts links signed on them. */
    public static volatile List<String> formerBases = List.of();

    /**
     * The read half of domains.rs::startup: the stored row as with_current (or after_rollback) leaves it once the
     * service sits on PUBLIC_BASE_URL's host, its aliases added to ALLOWED_ORIGINS as {@code https://<alias>}. CORS and
     * response link signing both read that list. A database error is logged and the config is returned unchanged.
     */
    // shortcut: the row is not written back, so a fresh move is not recorded until the console phase ports the write half.
    public static Config withFormerOrigins(Config cfg, Connection c) {
        String host = baseHost(cfg.publicBaseUrl());
        if (host == null) return cfg;
        Object row;
        try (PreparedStatement st = c.prepareStatement("SELECT value::text FROM settings WHERE key = ?")) {
            st.setString(1, SETTINGS_KEY);
            try (ResultSet rs = st.executeQuery()) {
                row = rs.next() ? SerdeJson.parse(rs.getString(1)) : null;
            }
        } catch (SQLException | IllegalArgumentException e) {
            LOG.warn("service domains not recorded; former domains get no CORS: {}", e.toString());
            return cfg;
        }
        List<String> origins = new ArrayList<>(cfg.allowedOrigins());
        List<String> former = new ArrayList<>();
        for (String a : formerHosts(row, host, rolledBackFrom(cfg.hostJobsDir()))) {
            String o = "https://" + a;
            former.add(o);
            if (!origins.contains(o)) origins.add(o);
        }
        formerBases = List.copyOf(former);
        return cfg.withAllowedOrigins(origins);
    }

    /** rust: with_current, then after_rollback's removal of the host the service moved back from. */
    static List<String> formerHosts(Object row, String host, String failed) {
        List<String> aliases = new ArrayList<>(aliasesOf(row));
        Object current = row instanceof Map<?, ?> m && wellFormed(m) ? m.get("current") : null;
        if (host.equals(current)) return aliases;
        if (current instanceof String old && !aliases.contains(old)) aliases.add(old);
        aliases.removeIf(host::equals);
        if (current != null && current.equals(failed)) aliases.removeIf(failed::equals);
        return aliases;
    }

    private static String rolledBackFrom(Path jobsDir) {
        Path path = jobsDir.resolve(ROLLED_BACK_FILE);
        try {
            Duration age = Duration.between(Files.getLastModifiedTime(path).toInstant(), Instant.now());
            String h = RustStr.trim(Files.readString(path, StandardCharsets.UTF_8));
            return !age.isNegative() && age.compareTo(PENDING_TTL) < 0 && validDomain(h) ? h : null;
        } catch (IOException e) {
            return null;
        }
    }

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
