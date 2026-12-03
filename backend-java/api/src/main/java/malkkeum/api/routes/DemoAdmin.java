package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.demo.Demo;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Console: sample data for demos and training. Load needs an admin and refuses over real data; clear also needs the
 * owner with a password step-up, the same gate as the keys bundle. rust: routes/demo_admin.rs.
 */
@RestController
public class DemoAdmin {
    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final TransactionTemplate tx;

    public DemoAdmin(JdbcClient db, Config cfg, Guard guard, TransactionTemplate tx) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.tx = tx;
    }

    private static ApiError failure(Demo.DemoError e) {
        return switch (e.kind()) {
            case ALREADY_LOADED -> ApiError.conflict("demo_already_loaded");
            case REAL_DATA -> ApiError.conflict("demo_real_data");
            default -> ApiError.internal("demo: " + e.getMessage(), e);
        };
    }

    @PostMapping("/v1/admin/demo/load")
    public ResponseEntity<byte[]> load(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        Demo.Report r;
        try {
            r = Demo.load(db, tx, cfg, false);
        } catch (Demo.DemoError e) {
            throw failure(e);
        }
        Ops.audit(db, "staff", a.id(), "demo.load", "demo", r.json());
        return Http.json(200, Json.obj("ok", true, "tables", r.json()));
    }

    @PostMapping("/v1/admin/demo/clear")
    public ResponseEntity<byte[]> clear(HttpServletRequest req) {
        Auth.Caller a = guard.developer(req);
        Demo.Report r;
        try {
            r = Demo.clear(db, tx, cfg);
        } catch (Demo.DemoError e) {
            throw failure(e);
        }
        Ops.audit(db, "staff", a.id(), "demo.clear", "demo", r.json());
        return Http.json(200, Json.obj("ok", true, "tables", r.json()));
    }

    // ---- k08e 샘플 데이터 지우기: the same clear for an admin (a password step-up), from 서비스 가격 › 고급 설정 ----

    /** How many sample bookings and customers there are (시험용 예약·고객 N건); 0 hides the row. */
    @GetMapping("/v1/admin/sample-data")
    public ResponseEntity<byte[]> sampleData(HttpServletRequest req) {
        guard.admin(req);
        long n = db.sql("SELECT count(*) FROM demo_rows WHERE tbl IN ('bookings', 'users')").query(Long.class).single();
        return Http.json(200, Json.obj("count", n));
    }

    record Confirm(@Req boolean confirm) {}

    /** Removes only the rows the demo load wrote (demo_rows); the body must say {@code confirm: true}, as the dialog does. */
    @PostMapping("/v1/admin/sample-data/clear")
    public ResponseEntity<byte[]> clearSampleData(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Body.Parsed p = Body.struct(req, Confirm.class);
        Confirm c = Body.bind(p.node(), Confirm.class);
        p.end();
        if (!c.confirm()) throw ApiError.badRequest("confirm_required");
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        Demo.Report r;
        try {
            r = Demo.clear(db, tx, cfg);
        } catch (Demo.DemoError e) {
            throw failure(e);
        }
        Ops.audit(db, "staff", a.id(), "demo.clear", "demo", Json.obj("via", "console", "tables", r.json()));
        return Http.json(200, Json.obj("ok", true, "tables", r.json()));
    }
}
