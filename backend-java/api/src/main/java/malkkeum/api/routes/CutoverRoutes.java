package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.importer.Importer;
import malkkeum.api.jobs.Automation;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Edge;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.StepUp;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * M7.5 cutover per old system (Cutover): the developer's checklist and flip, the owner's sign-off of the final import
 * run's report, the staged old-domain 301 list, and Caddy's question for each request on a former-domain host
 * ({@code /internal/old-domain}, deploy/Caddyfile). Uzipsa only (no Rust route). The sign-off screen and the 301s wait
 * for feature.cutover_tools; the flip gate holds always, since a flip starts texting that system's customers
 * (Automation.allowed).
 */
@RestController
public class CutoverRoutes {
    private static final long CACHE_NANOS = 60_000_000_000L;
    private static final List<String> STEPS = List.of("announce", "freeze");

    private record Cached(long at, List<Cutover.Served> served) {}
    private static volatile Cached cache;

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;
    private final TransactionTemplate tx;
    private final Edge edge;
    private final Importer importer;

    public CutoverRoutes(JdbcClient db, Config cfg, Guard guard, Owner owner, TransactionTemplate tx, Edge edge) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
        this.tx = tx;
        this.edge = edge;
        this.importer = new Importer(db, tx);
    }

    record Tick(@Req Boolean done) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record SignOff(@Req String batchId, @Req String reportHash) {}

    // ------------------------------------------------------------------ developer checklist

    @GetMapping("/v1/admin/cutover")
    public ResponseEntity<byte[]> view(HttpServletRequest req) {
        guard.developerRank(req);
        return Http.json(200, document());
    }

    /** The developer ticks (or clears) "announced" or "writes frozen in the old system". */
    @PutMapping("/v1/admin/cutover/{source}/steps/{step}")
    public ResponseEntity<byte[]> tick(HttpServletRequest req, @PathVariable("source") String source, @PathVariable("step") String step) {
        Auth.Caller a = guard.developerRank(req);
        if (!Cutover.source(source) || !STEPS.contains(step)) throw ApiError.notFound();
        Tick t = StaffRoutes.strict(req, Tick.class);
        guard.developer(req, a);
        String col = step.equals("announce") ? "announced" : "frozen";
        Sql.on(db, "INSERT INTO cutover_steps (source) VALUES ($1) ON CONFLICT (source) DO NOTHING", source).update();
        Sql.on(db, "UPDATE cutover_steps SET " + col + "_at = CASE WHEN $2 THEN clock_timestamp() END, " + col + "_by = CASE WHEN $2 THEN $3::uuid END WHERE source = $1",
                source, t.done(), a.id()).update();
        Ops.audit(db, "staff", a.id(), "cutover." + step, source, Json.obj("done", t.done()));
        return Http.json(200, document());
    }

    /** Turns feature.cutover.<source> on once every step is done; refused with the first missing step otherwise. */
    @PostMapping("/v1/admin/cutover/{source}/flip")
    public ResponseEntity<byte[]> flip(HttpServletRequest req, @PathVariable("source") String source) {
        Auth.Caller a = guard.developerRank(req);
        if (!Cutover.source(source)) throw ApiError.notFound();
        guard.developer(req, a);
        tx.executeWithoutResult(st -> {
            Sql.on(db, "INSERT INTO cutover_steps (source) VALUES ($1) ON CONFLICT (source) DO NOTHING", source).update();
            Sql.on(db, "SELECT 1 FROM cutover_steps WHERE source = $1 FOR UPDATE", source).query(Integer.class).single();
            List<String> missing = Cutover.missing(steps(source));
            if (!missing.isEmpty()) throw ApiError.conflict(missing.get(0));
            SettingsRegistry.ensureCanWrite(db, a.id());
            SettingsRegistry.saveGroup(db, tx, cfg, "cutover", a.id(), Map.of(Automation.cutoverKey(source), true));
            Sql.on(db, "UPDATE cutover_steps SET flipped_at = COALESCE(flipped_at, clock_timestamp()), flipped_by = COALESCE(flipped_by, $2) WHERE source = $1",
                    source, a.id()).update();
            Ops.audit(db, "staff", a.id(), "cutover.flip", source, Json.obj("batch", steps(source).lastBatch().toString()));
        });
        invalidate();
        return Http.json(200, document());
    }

    /** Replaces the staged 301 list (hosts, their system, the path here). Served only after that system's flip. */
    @PutMapping("/v1/admin/cutover/redirects")
    public ResponseEntity<byte[]> putRedirects(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        List<Cutover.Redirect> list = Cutover.parseRedirects(Json.at(Body.value(req), "redirects"), reservedHosts());
        guard.developer(req, a);
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()",
                Cutover.REDIRECTS_KEY, Sql.jsonb(list.stream().map(Cutover.Redirect::json).toList())).update();
        Ops.audit(db, "staff", a.id(), "cutover.redirects", Cutover.REDIRECTS_KEY, Json.obj("hosts", (long) list.size()));
        invalidate();
        return Http.json(200, document());
    }

    // ------------------------------------------------------------------ owner sign-off

    /** Each system's newest committed import run with its report summary, for the owner to read before signing. */
    @GetMapping("/v1/admin/cutover/sign-off")
    public ResponseEntity<byte[]> signOffView(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        requireTools(a);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String s : Cutover.SOURCES) out.add(signOffRow(s));
        return Http.json(200, Json.obj("sources", out));
    }

    /** The owner signs the reconciliation report of exactly this run (its hash), with a recent step-up; an audit row records it. */
    @PostMapping("/v1/admin/cutover/{source}/sign-off")
    public ResponseEntity<byte[]> signOff(HttpServletRequest req, @PathVariable("source") String source) {
        Auth.Caller a = guard.admin(req);
        requireTools(a);
        if (!Cutover.source(source)) throw ApiError.notFound();
        SignOff b = StaffRoutes.strict(req, SignOff.class);
        UUID batch = AuthRoutes.pathUuid(b.batchId());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        tx.executeWithoutResult(st -> {
            Cutover.Steps s = steps(source);
            if (!batch.equals(s.lastBatch())) throw ApiError.conflict("cutover_not_latest_import");
            String hash = Sql.on(db, "SELECT report_hash FROM import_batches WHERE id = $1", batch).query(String.class).single();
            if (hash == null || !hash.equals(b.reportHash())) throw ApiError.conflict("import_report_hash_mismatch");
            Sql.on(db, "INSERT INTO cutover_steps (source) VALUES ($1) ON CONFLICT (source) DO NOTHING", source).update();
            Sql.on(db, "UPDATE cutover_steps SET signed_batch = $2, signed_hash = $3, signed_at = clock_timestamp(), signed_by = $4 WHERE source = $1",
                    source, batch, hash, a.id()).update();
            Ops.audit(db, a.role().asStr(), a.id(), "cutover.sign_off", source, Json.obj("batch", batch.toString(), "report_hash", hash));
        });
        return Http.json(200, signOffRow(source));
    }

    // ------------------------------------------------------------------ edge

    /**
     * Caddy's forward_auth on the former-domain site (deploy/Caddyfile): a live old-domain host gets the 301 itself
     * (Caddy copies a non-2xx answer to the visitor); every other host 204 and goes on as before.
     */
    @GetMapping("/internal/old-domain")
    public ResponseEntity<Void> oldDomain(HttpServletRequest req) {
        String host = req.getHeader("X-Forwarded-Host");
        Cutover.Served s = Cutover.match(served(db, cfg.publicBaseUrl()), host == null ? req.getHeader("Host") : host);
        if (s == null) return ResponseEntity.noContent().build();
        // no-store like the former-domain 301: when the 12 months end, browsers stop following it.
        return ResponseEntity.status(301).header("Location", s.location()).header("Cache-Control", "no-store").build();
    }

    /** Whether Caddy may fetch a certificate for this host: a live old-domain redirect or its www. form (Domains.tlsAsk). */
    static boolean certAllowed(JdbcClient db, String baseUrl, String domain) {
        return Cutover.match(served(db, baseUrl), domain) != null;
    }

    static void invalidate() { cache = null; }

    // shortcut: a 60 s cache like the tls-ask aliases, so a flip or switch takes up to a minute on other API replicas.
    private static List<Cutover.Served> served(JdbcClient db, String baseUrl) {
        Cached c = cache;
        if (c != null && System.nanoTime() - c.at() < CACHE_NANOS) return c.served();
        List<Cutover.Served> s = render(db, baseUrl);
        cache = new Cached(System.nanoTime(), s);
        return s;
    }

    private static List<Cutover.Served> render(JdbcClient db, String baseUrl) {
        Map<String, Instant> flipped = new TreeMap<>();
        for (String src : Cutover.SOURCES) {
            Instant at = Sql.on(db, "SELECT c.flipped_at FROM cutover_steps c JOIN settings s ON s.key = 'reg.' || $2 AND s.value = 'true'::jsonb WHERE c.source = $1",
                    src, Automation.cutoverKey(src)).query(OffsetDateTime.class).optional().map(OffsetDateTime::toInstant).orElse(null);
            if (at != null) flipped.put(src, at);
        }
        return Cutover.render(Cutover.storedRedirects(Json.setting(db, Cutover.REDIRECTS_KEY)), flipped, Features.on(db, Features.CUTOVER_TOOLS), Instant.now(), baseUrl);
    }

    // ------------------------------------------------------------------ reads

    /** Off, the owner's routes answer 404 to all but the developer. */
    private void requireTools(Auth.Caller a) {
        if (!Features.on(db, Features.CUTOVER_TOOLS) && !owner.isOwner(a.id())) throw ApiError.notFound();
    }

    private Set<String> reservedHosts() {
        Set<String> out = new HashSet<>(Domains.aliasesOf(Json.setting(db, "domains")));
        String base = Domains.baseHost(cfg.publicBaseUrl());
        if (base != null) {
            out.add(base);
            out.add(base.startsWith("www.") ? base.substring(4) : "www." + base);
        }
        if (edge.workHost() != null) out.add(edge.workHost());
        return out;
    }

    private Cutover.Steps steps(String source) {
        Object[] row = Sql.on(db, "SELECT announced_at, frozen_at, signed_batch, flipped_at FROM cutover_steps WHERE source = $1", source)
                .query((rs, i) -> new Object[] {at(rs.getObject(1, OffsetDateTime.class)), at(rs.getObject(2, OffsetDateTime.class)),
                        rs.getObject(3, UUID.class), at(rs.getObject(4, OffsetDateTime.class))})
                .optional().orElse(new Object[4]);
        Object[] last = Sql.on(db, "SELECT id, committed_at FROM import_batches WHERE source = $1 AND state = 'committed' ORDER BY committed_at DESC, id DESC LIMIT 1", source)
                .query((rs, i) -> new Object[] {rs.getObject(1, UUID.class), at(rs.getObject(2, OffsetDateTime.class))})
                .optional().orElse(new Object[2]);
        return new Cutover.Steps((Instant) row[0], (Instant) row[1], (UUID) last[0], (Instant) last[1], (UUID) row[2], (Instant) row[3]);
    }

    private static Instant at(OffsetDateTime t) { return t == null ? null : t.toInstant(); }

    private static String iso(Instant t) { return t == null ? null : t.toString(); }

    private Map<String, Object> document() {
        List<Map<String, Object>> sources = new ArrayList<>();
        for (String s : Cutover.SOURCES) {
            Cutover.Steps st = steps(s);
            Map<String, Object> m = signOffRow(s);
            m.put("on", flagOn(s));
            m.put("announced_at", iso(st.announced()));
            m.put("frozen_at", iso(st.frozen()));
            m.put("flipped_at", iso(st.flipped()));
            m.put("missing", Cutover.missing(st));
            sources.add(m);
        }
        List<Map<String, Object>> redirects = render(db, cfg.publicBaseUrl()).stream().map(Cutover.Served::json).toList();
        return Json.obj("sources", sources, "redirects", redirects, "switch_on", Features.on(db, Features.CUTOVER_TOOLS),
                "keep_months", (long) Cutover.KEEP_MONTHS);
    }

    /** The newest committed run (id, time, report hash, Korean summary) and who signed which run when. */
    private Map<String, Object> signOffRow(String source) {
        Map<String, Object> m = Json.obj("source", source);
        UUID last = steps(source).lastBatch();
        Map<String, Object> run = last == null ? null : importer.view(last);
        m.put("last_import", run == null ? null : Json.obj("id", run.get("id"), "committed_at", run.get("committed_at"), "report_hash", run.get("report_hash"),
                "summary_ko", run.get("summary_ko")));
        m.put("signed", Sql.on(db, "SELECT c.signed_batch, c.signed_at, st.name FROM cutover_steps c LEFT JOIN staff st ON st.id = c.signed_by"
                + " WHERE c.source = $1 AND c.signed_batch IS NOT NULL", source).query((rs, i) -> Json.obj("batch_id", rs.getString(1),
                        "at", iso(at(rs.getObject(2, OffsetDateTime.class))), "by", rs.getString(3))).optional().orElse(null));
        return m;
    }

    private boolean flagOn(String source) { return flagOn(db, Automation.cutoverKey(source)); }

    /** Whether the cutover switch {@code key} is on now (SettingsRoutes refuses turning one on outside the flip). */
    static boolean flagOn(JdbcClient db, String key) {
        return Sql.on(db, "SELECT value = 'true'::jsonb FROM settings WHERE key = 'reg.' || $1", key).query(Boolean.class).optional().orElse(false);
    }
}
