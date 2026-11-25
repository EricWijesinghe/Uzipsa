package malkkeum.api.routes;

import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public first-run state. rust: routes/setup.rs::state (the other setup routes land with the console phase). */
@RestController
public class SetupRoutes {
    private final JdbcClient db;
    private final Config cfg;

    public SetupRoutes(JdbcClient db, Config cfg) {
        this.db = db;
        this.cfg = cfg;
    }

    @GetMapping("/v1/setup")
    public ResponseEntity<byte[]> state() {
        boolean hasStaff = Boolean.TRUE.equals(db.sql(Setup.REAL_STAFF_EXISTS).query(Boolean.class).single());
        return Http.json(200, Json.obj("needs_admin", !hasStaff, "dev_mode", cfg.devMode()));
    }
}
