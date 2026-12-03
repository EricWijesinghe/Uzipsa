package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Edge;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The company-merge switches ({@link Features}): every staff member may read them (the console hides what the viewer
 * cannot change), only the developer switches them. Java only: the Rust reference has no such routes.
 */
@RestController
public class FeatureRoutes {
    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;

    public FeatureRoutes(JdbcClient db, Config cfg, Guard guard, Owner owner) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
    }

    record Toggle(@Req boolean on) {}

    private Map<String, Object> view(Auth.Caller a) {
        Map<String, Object> features = new TreeMap<>();
        for (String name : Features.NAMES) features.put(name, Features.on(db, name));
        return Json.obj("features", features, "viewer_is_developer", a.role() == Auth.Role.STAFF_ADMIN && owner.isOwner(a.id()));
    }

    @GetMapping("/v1/admin/features")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        return Http.json(200, view(guard.staff(req)));
    }

    @PutMapping("/v1/admin/features/{name}")
    public ResponseEntity<byte[]> set(HttpServletRequest req, @PathVariable("name") String name) {
        Auth.Caller a = guard.developer(req);
        if (!Features.NAMES.contains(name)) throw ApiError.notFound();
        Toggle t = StaffRoutes.strict(req, Toggle.class);
        // The developer keeps an authenticator app before the rule goes on: it answers on every host, a passkey only on its own
        // (plan 7.5: passkey + TOTP recovery).
        if (name.equals(Features.STAFF_MFA) && t.on() && !StaffMfa.factors(db, a.id()).totp()) throw ApiError.conflict("mfa_not_enrolled");
        // Closing the former console is the developer host's self-test: only a request that came through it may do so.
        if (name.equals(Features.LEGACY_ADMIN_OFF) && t.on() && !Edge.throughDevHost(req.getHeader(Edge.HEADER))) throw ApiError.conflict("dev_host_required");
        // Account control's self-test: the developer issued a temporary password and that account set its own with it.
        if (name.equals(Features.ACCOUNT_CONTROL) && t.on() && !StaffAccessRoutes.selfTested(db, a.id())) throw ApiError.conflict("selftest_required");
        // Breach check's self-test: the developer's lookup of a known-breached word answered a hit (BreachCheckRoutes).
        if (name.equals(Features.BREACH_CHECK) && t.on() && !BreachCheckRoutes.selfTested(db, a.id())) throw ApiError.conflict("breach_selftest_required");
        // The vault's self-test: the developer created, revealed and rotated (audit trio).
        if (name.equals(Features.COMPANY_VAULT) && t.on() && !VaultRoutes.selfTested(db, a.id())) throw ApiError.conflict("vault_selftest_required");
        // Sign-in choices' self-test: the developer set up a phone unlock and already meets the admin minimum on this host.
        if (name.equals(Features.SIGN_IN_CHOICES) && t.on() && !SignInPolicy.selfTested(db, req, cfg, a.id())) throw ApiError.conflict("unlock_selftest_required");
        // Access review's self-test: the developer looked at who the stale-accounts job would switch off, within a day.
        if (name.equals(Features.ACCESS_REVIEW) && t.on() && !AccessReviewRoutes.selfTested(db, a.id())) throw ApiError.conflict("review_selftest_required");
        // The customer web switch's self-test: the developer's check of the Expo build inside the web server passed today.
        if (name.equals(Features.CUSTOMER_WEB_EXPO) && t.on() && !CustomerWebRoutes.selfTested(db, a.id())) throw ApiError.conflict("web_selftest_required");
        Features.set(db, name, t.on());
        if (name.equals(Features.CUTOVER_TOOLS)) CutoverRoutes.invalidate(); // the old-domain 301s follow the switch at once
        Ops.audit(db, "staff", a.id(), "feature.set", name, Json.obj("on", t.on()));
        return Http.json(200, view(a));
    }

    /** Caddy's forward_auth for /admin-legacy/* (deploy/Caddyfile): 204 serves the former console, 404 once it is switched off. */
    @GetMapping("/internal/legacy-admin")
    public ResponseEntity<Void> legacyAdmin() {
        return ResponseEntity.status(Features.on(db, Features.LEGACY_ADMIN_OFF) ? 404 : 204).build();
    }
}
