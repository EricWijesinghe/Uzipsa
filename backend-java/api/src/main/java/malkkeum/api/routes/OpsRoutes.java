package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.ops.OpsAlerts;
import malkkeum.api.ops.OpsStatus;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/** The console's status page and the owner's alert settings. Staff read; only an admin changes alert settings. rust: routes/ops.rs. */
@RestController
public class OpsRoutes {
    private final JdbcClient db;
    private final Guard guard;
    private final OpsStatus status;

    public OpsRoutes(JdbcClient db, Guard guard, OpsStatus status) {
        this.db = db;
        this.guard = guard;
        this.status = status;
    }

    @GetMapping("/v1/admin/ops/status")
    public ResponseEntity<byte[]> status(HttpServletRequest req) {
        guard.staff(req);
        return Http.json(200, status.status());
    }

    @GetMapping("/v1/admin/ops/alerts")
    public ResponseEntity<byte[]> getAlerts(HttpServletRequest req) {
        guard.staff(req);
        return Http.json(200, Json.obj("prefs", OpsAlerts.loadPrefs(db).toJson(), "rules", OpsAlerts.RULES,
                "default_phone", OpsAlerts.businessPhone(db), "cooldown_hours", OpsAlerts.COOLDOWN_HOURS));
    }

    @PutMapping("/v1/admin/ops/alerts")
    public ResponseEntity<byte[]> putAlerts(HttpServletRequest req) {
        // Developer only: switching off the backup, disk or security alerts would undo the developer-only thresholds.
        Auth.Caller a = guard.developerRank(req);
        Object input = Body.value(req);
        OpsAlerts.Prefs prefs;
        try {
            prefs = OpsAlerts.parseInput(input);
        } catch (IllegalArgumentException e) {
            throw ApiError.badRequest(e.getMessage());
        }
        guard.developer(req, a);
        OpsAlerts.savePrefs(db, prefs);
        Ops.audit(db, a.role().asStr(), a.id(), "ops.alerts", "ops_alerts", Json.obj("rules", (long) prefs.rules().size()));
        return Http.json(200, Json.obj("prefs", prefs.toJson()));
    }
}
