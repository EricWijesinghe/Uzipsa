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
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Edge;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.domain.Req;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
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
 * ({@link #withFormerOrigins}), after the move is recorded in the row. The owner console lists the domains, ticks the
 * after-move checklist and retires a former domain.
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
    private final Guard guard;
    private final Owner owner;
    private final TransactionTemplate tx;
    private final Edge edge;

    public Domains(JdbcClient db, Config cfg, Guard guard, Owner owner, TransactionTemplate tx, Edge edge) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
        this.tx = tx;
        this.edge = edge;
    }

    /** The agent's DOMAIN_RE: lowercase labels, the last letters only or an `xn--` label, at most 253 characters, never `.local`. */
    public static boolean validDomain(String d) {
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

    /** The stored row (settings `domains`). rust: domains.rs::Domains, Alias, Retired. */
    public record Model(String current, List<Alias> aliases, List<Retired> retired, TreeMap<String, Boolean> checklist) {
        static Model empty() { return new Model(null, List.of(), List.of(), new TreeMap<>()); }

        /** The row as serde writes it (times in chrono's RFC 3339 form). */
        Map<String, Object> toJson() {
            return Json.obj("current", current,
                    "aliases", aliases.stream().map(x -> (Object) Json.obj("host", x.host(), "since", x.since().toString())).toList(),
                    "retired", retired.stream().map(x -> (Object) Json.obj("host", x.host(), "at", x.at().toString())).toList(),
                    "checklist", checklist);
        }
    }

    public record Alias(String host, Instant since) {}

    public record Retired(String host, Instant at) {}

    /** Alias hosts of the `domains` row; an unreadable row counts as empty (logged). rust: domains.rs::load + parse. */
    static List<String> aliasesOf(Object v) { return parse(v).aliases().stream().map(Alias::host).toList(); }

    /** serde's Domains: every field optional, but a present field must have its type (entries need host and a time). */
    static Model parse(Object v) {
        if (v == null) return Model.empty();
        if (v instanceof Map<?, ?> m) {
            try {
                Object current = m.get("current");
                if (current != null && !(current instanceof String)) throw new IllegalArgumentException("current");
                List<Alias> aliases = entries(m, "aliases", "since").stream().map(e -> new Alias(e.getKey(), e.getValue())).toList();
                List<Retired> retired = entries(m, "retired", "at").stream().map(e -> new Retired(e.getKey(), e.getValue())).toList();
                TreeMap<String, Boolean> checklist = new TreeMap<>();
                Object c = m.get("checklist");
                if (c != null) {
                    if (!(c instanceof Map<?, ?> cm)) throw new IllegalArgumentException("checklist");
                    for (Map.Entry<?, ?> e : cm.entrySet()) {
                        if (!(e.getValue() instanceof Boolean b)) throw new IllegalArgumentException("checklist");
                        checklist.put((String) e.getKey(), b);
                    }
                }
                return new Model((String) current, aliases, retired, checklist);
            } catch (IllegalArgumentException e) {
                // fall through to the warning
            }
        }
        LOG.warn("domains row unreadable; treated as empty");
        return Model.empty();
    }

    private static List<Map.Entry<String, Instant>> entries(Map<?, ?> m, String key, String timeField) {
        Object v = m.get(key);
        if (v == null) return List.of();
        if (!(v instanceof List<?> l)) throw new IllegalArgumentException(key);
        List<Map.Entry<String, Instant>> out = new ArrayList<>();
        for (Object e : l) {
            if (!(e instanceof Map<?, ?> em) || !(em.get("host") instanceof String h) || !(em.get(timeField) instanceof String t)) {
                throw new IllegalArgumentException(key);
            }
            out.add(Map.entry(h, RustTime.parseUtc(t).orElseThrow(() -> new IllegalArgumentException(key))));
        }
        return out;
    }

    /** The row after the service moved to {@code host}: the old current becomes an alias (once), the checklist starts over. */
    static Model withCurrent(Model d, String host, Instant now) {
        if (host.equals(d.current())) return d;
        List<Alias> aliases = new ArrayList<>(d.aliases());
        TreeMap<String, Boolean> checklist = new TreeMap<>(d.checklist());
        if (d.current() != null) {
            String old = d.current();
            if (aliases.stream().noneMatch(a -> a.host().equals(old))) aliases.add(new Alias(old, now));
            checklist.clear();
        }
        aliases.removeIf(a -> a.host().equals(host));
        List<Retired> retired = new ArrayList<>(d.retired());
        retired.removeIf(r -> r.host().equals(host));
        return new Model(host, List.copyOf(aliases), List.copyOf(retired), checklist);
    }

    /** As withCurrent after `dahae domain` moved back from {@code failed}: the failed host never becomes a former domain. */
    static Model afterRollback(Model d, String host, String failed, Instant now) {
        boolean wasFailed = failed.equals(d.current());
        Model m = withCurrent(d, host, now);
        if (!wasFailed) return m;
        return new Model(m.current(), m.aliases().stream().filter(a -> !a.host().equals(failed)).toList(), m.retired(), m.checklist());
    }

    /** The aliases after startup records {@code host} (after a move back from {@code failed}, when not null). */
    static List<String> formerHosts(Object row, String host, String failed) {
        Model d = parse(row);
        Model m = failed != null ? afterRollback(d, host, failed, Instant.now()) : withCurrent(d, host, Instant.now());
        return m.aliases().stream().map(Alias::host).toList();
    }

    /** Moves {@code host} from the aliases to the retired list; null when it is not an alias. */
    static Model withoutAlias(Model d, String host, Instant now) {
        if (d.aliases().stream().noneMatch(a -> a.host().equals(host))) return null;
        List<Alias> aliases = new ArrayList<>(d.aliases());
        int i = 0;
        while (!aliases.get(i).host().equals(host)) i++;
        aliases.remove(i);
        List<Retired> retired = new ArrayList<>(d.retired());
        retired.removeIf(r -> r.host().equals(host));
        retired.add(new Retired(host, now));
        return new Model(d.current(), List.copyOf(aliases), List.copyOf(retired), d.checklist());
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
     * domains.rs::startup: records PUBLIC_BASE_URL's host as current under a row lock (a move turns the old current into
     * an alias; after a move back the failed host is dropped), then adds the aliases to ALLOWED_ORIGINS as
     * {@code https://<alias>}. CORS and response link signing both read that list. A database error is logged and the
     * config is returned unchanged.
     */
    public static Config withFormerOrigins(Config cfg, Connection c) {
        String host = baseHost(cfg.publicBaseUrl());
        if (host == null) return cfg;
        String failed = rolledBackFrom(cfg.hostJobsDir());
        Model d;
        try {
            d = updateOn(c, m -> failed != null ? afterRollback(m, host, failed, Instant.now()) : withCurrent(m, host, Instant.now()));
        } catch (SQLException | RuntimeException e) {
            LOG.warn("service domains not recorded; former domains get no CORS: {}", e.toString());
            return cfg;
        }
        List<String> origins = new ArrayList<>(cfg.allowedOrigins());
        List<String> former = new ArrayList<>();
        for (Alias a : d.aliases()) {
            String o = "https://" + a.host();
            former.add(o);
            if (!origins.contains(o)) origins.add(o);
        }
        formerBases = List.copyOf(former);
        return cfg.withAllowedOrigins(origins);
    }

    /** Read, change and write the row on {@code c} in one transaction under a row lock (rust: domains.rs::update). */
    private static Model updateOn(Connection c, UnaryOperator<Model> f) throws SQLException {
        boolean auto = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            try (PreparedStatement st = c.prepareStatement("INSERT INTO settings (key, value) VALUES (?, '{}'::jsonb) ON CONFLICT (key) DO NOTHING")) {
                st.setString(1, SETTINGS_KEY);
                st.executeUpdate();
            }
            Object row;
            try (PreparedStatement st = c.prepareStatement("SELECT value::text FROM settings WHERE key = ? FOR UPDATE")) {
                st.setString(1, SETTINGS_KEY);
                try (ResultSet rs = st.executeQuery()) {
                    rs.next();
                    row = SerdeJson.parse(rs.getString(1));
                }
            }
            Model before = parse(row);
            Model after = f.apply(before);
            if (!after.equals(before)) {
                try (PreparedStatement st = c.prepareStatement("UPDATE settings SET value = CAST(? AS jsonb), updated_at = now() WHERE key = ?")) {
                    st.setString(1, SerdeJson.write(after.toJson()));
                    st.setString(2, SETTINGS_KEY);
                    st.executeUpdate();
                }
            }
            c.commit();
            invalidate();
            return after;
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(auto);
        }
    }

    /** rust: domains.rs::update on the pool. {@code f} may throw an ApiError, which rolls the transaction back. */
    private Model update(UnaryOperator<Model> f) {
        Model d = tx.execute(st -> {
            Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, '{}'::jsonb) ON CONFLICT (key) DO NOTHING", SETTINGS_KEY).update();
            Model before = parse(SerdeJson.parse(Sql.on(db, "SELECT value::text FROM settings WHERE key = $1 FOR UPDATE", SETTINGS_KEY)
                    .query(String.class).single()));
            Model after = f.apply(before);
            if (!after.equals(before)) {
                Sql.on(db, "UPDATE settings SET value = $2, updated_at = now() WHERE key = $1", SETTINGS_KEY, Sql.jsonb(after.toJson())).update();
            }
            return after;
        });
        invalidate();
        return d;
    }

    /** Ids of the outside places to update after a move (labels live in the console, by id), with the value to paste. */
    static List<Map.Entry<String, String>> checklistItems(String cur, List<Alias> aliases) {
        String base = "https://" + cur;
        List<String> old = aliases.stream().map(Alias::host).toList();
        // native-keys.sh takes at most three hosts: the current one and the two newest former ones.
        List<String> linkHosts = new ArrayList<>(List.of(cur));
        for (int i = old.size() - 1; i >= 0 && linkHosts.size() < 3; i--) linkHosts.add(old.get(i));
        // shortcut: the API does not know the server IP, so this lists the hosts whose records to keep or add; the
        // console shows the IP from the domain-check result.
        List<String> keep = new ArrayList<>(old);
        keep.add("www." + cur);
        String store = base + "/privacy.html\n" + base + "/delete-account.html";
        return List.of(
                Map.entry("toss_payments_webhook", base + "/v1/webhooks/tosspayments"),
                Map.entry("toss_payouts_webhook", base + "/v1/webhooks/toss"),
                Map.entry("pg_site_url", base),
                Map.entry("naver_callback", base + AppLinks.NAVER_CALLBACK_PATH),
                Map.entry("naver_service_url", base),
                Map.entry("kakao_site_domain", base),
                Map.entry("google_consent", base + "/privacy.html"),
                Map.entry("search_console", base),
                Map.entry("naver_search_advisor", base),
                // Sign in with Apple sends account deletions here (App Store Review 5.1.1(v)).
                Map.entry("apple_notifications", base + "/v1/auth/apple/notifications"),
                Map.entry("app_store_urls", base + "/\n" + store),
                Map.entry("play_urls", store),
                Map.entry("ms_store_urls", store),
                Map.entry("github_store_vars", "API_BASE=" + base + "\nAPP_LINK_DOMAIN=" + String.join(",", linkHosts)),
                Map.entry("alimtalk_links", base),
                Map.entry("dns_keep_old", String.join(", ", keep)),
                // The console and staff host (`dahae workhost`): an A record to this server, then its certificate.
                Map.entry("work_host_dns", "work." + cur),
                Map.entry("version_floor", ""));
    }

    static Map<String, Object> document(Model d, String fallback) {
        String cur = d.current() != null ? d.current() : fallback != null ? fallback : "";
        List<Object> checklist = checklistItems(cur, d.aliases()).stream()
                .map(e -> (Object) Json.obj("id", e.getKey(), "value", e.getValue(), "done", d.checklist().getOrDefault(e.getKey(), false))).toList();
        return Json.obj("current", cur, "aliases", d.toJson().get("aliases"), "checklist", checklist);
    }

    private Model load() { return parse(Json.setting(db, SETTINGS_KEY)); }

    /**
     * The document, plus the host split (WORK_HOST, EDGE_SPLIT; `dahae workhost` / `dahae edge`) once a work host is
     * set. Without one the answer is the same as before.
     */
    private Map<String, Object> answer(Model d) {
        Map<String, Object> doc = document(d, baseHost(cfg.publicBaseUrl()));
        if (edge.workHost() != null) doc.put("edge", edgeJson(edge));
        return doc;
    }

    static Map<String, Object> edgeJson(Edge e) {
        return Json.obj("work_host", e.workHost(), "split", e.split().name().toLowerCase(java.util.Locale.ROOT));
    }

    // rust: domains.rs::list
    @GetMapping("/v1/admin/domains")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        return Http.json(200, answer(load()));
    }

    /** Owner step-up. The alias stops getting certificates; a cached one may answer until it expires, which is harmless. */
    @DeleteMapping("/v1/admin/domains/{host}")
    public ResponseEntity<byte[]> retire(HttpServletRequest req, @PathVariable("host") String hostText) {
        Auth.Caller a = guard.developerRank(req);
        String host = asciiLower(hostText);
        guard.developer(req, a);
        if (load().aliases().stream().noneMatch(x -> x.host().equals(host))) throw ApiError.notFound();
        Model d = update(m -> {
            Model r = withoutAlias(m, host, Instant.now());
            if (r == null) throw ApiError.notFound();
            return r;
        });
        Ops.audit(db, "staff", a.id(), "domains.retire", host, Map.of());
        owner.notify(a.id(), "owner.notice", "이전 주소를 정리했어요");
        return Http.json(200, answer(d));
    }

    record Tick(@Req Boolean done) {}

    // rust: domains.rs::tick
    @PutMapping("/v1/admin/domains/checklist/{id}")
    public ResponseEntity<byte[]> tick(HttpServletRequest req, @PathVariable("id") String id) {
        Auth.Caller a = guard.developer(req);
        Body.Parsed p = Body.struct(req, Tick.class);
        Tick body = Body.bind(p.node(), Tick.class);
        p.end();
        if (checklistItems("x.invalid", List.of()).stream().noneMatch(e -> e.getKey().equals(id))) throw ApiError.notFound();
        Model d = update(m -> {
            TreeMap<String, Boolean> checklist = new TreeMap<>(m.checklist());
            checklist.put(id, body.done());
            return new Model(m.current(), m.aliases(), m.retired(), checklist);
        });
        Ops.audit(db, "staff", a.id(), "domains.checklist", id, Json.obj("done", body.done()));
        return Http.json(200, answer(d));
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
            // M7.5: an old company domain gets a certificate while its 301 is live (CutoverRoutes).
            if (CutoverRoutes.certAllowed(db, cfg.publicBaseUrl(), domain)) return ResponseEntity.ok().build();
            hosts = aliasHosts();
        } catch (RuntimeException e) {
            LOG.warn("tls-ask could not read the aliases: {}", e.toString());
            return ResponseEntity.status(503).build();
        }
        return askAllows(hosts, domain) ? ResponseEntity.ok().build() : ResponseEntity.status(404).build();
    }
}
