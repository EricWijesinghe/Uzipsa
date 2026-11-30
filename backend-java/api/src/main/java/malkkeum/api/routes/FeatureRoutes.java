package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.security.Auth;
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
    private final Guard guard;
    private final Owner owner;

    public FeatureRoutes(JdbcClient db, Guard guard, Owner owner) {
        this.db = db;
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
        Features.set(db, name, t.on());
        Ops.audit(db, "staff", a.id(), "feature.set", name, Json.obj("on", t.on()));
        return Http.json(200, view(a));
    }
}
