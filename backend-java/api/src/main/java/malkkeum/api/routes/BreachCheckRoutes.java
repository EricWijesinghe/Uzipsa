package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.PwnedRange;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * M10.3 self-test of {@code feature.breach_check}: the developer looks up the literal {@code password}, which every
 * breach list holds. A hit proves this server reaches the range service and reads its answer; only then may the switch
 * go on (FeatureRoutes.set). Works with the switch off. Java only.
 */
@RestController
public class BreachCheckRoutes {
    static final String TESTED = "staff.breach_test";
    /** Known to every breach list; never a real account's password (the policy refuses it). */
    private static final String PROBE = "password";

    private final JdbcClient db;
    private final Guard guard;
    private final PwnedRange pwned;

    public BreachCheckRoutes(JdbcClient db, Guard guard, PwnedRange pwned) {
        this.db = db;
        this.guard = guard;
        this.pwned = pwned;
    }

    @PostMapping("/v1/admin/access/breach-test")
    public ResponseEntity<byte[]> test(HttpServletRequest req) {
        Auth.Caller a = guard.developerRank(req);
        PwnedRange.Result r = pwned.check(PROBE);
        boolean hit = r == PwnedRange.Result.HIT;
        Ops.audit(db, "staff", a.id(), TESTED, "breach_check", Json.obj("hit", hit));
        return Http.json(200, Json.obj("hit", hit, "reachable", r != PwnedRange.Result.UNKNOWN));
    }

    /** The switch's self-test: this developer's lookup of the probe answered a hit. */
    static boolean selfTested(JdbcClient db, UUID developer) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM audit_log WHERE action = $1 AND actor_id = $2 AND data->>'hit' = 'true')", TESTED, developer)
                .query(Boolean.class).single();
    }
}
