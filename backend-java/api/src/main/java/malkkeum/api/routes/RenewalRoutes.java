package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.Renewals;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/** Renewal calendar for the console (갱신 일정). Admins only; every write is audited. rust: routes/renewals.rs. */
@RestController
public class RenewalRoutes {
    private final JdbcClient db;
    private final Guard guard;

    public RenewalRoutes(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    private static Renewals.Input input(HttpServletRequest req) {
        Object body = Body.value(req);
        try {
            return Renewals.parseInput(body);
        } catch (Renewals.Invalid e) {
            throw ApiError.badRequest(e.code);
        }
    }

    @GetMapping("/v1/admin/renewals")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        LocalDate today = Renewals.kstToday(Instant.now());
        List<Object> items = Renewals.dueItems(db).stream().map(d -> (Object) Json.obj("id", d.id(), "kind", d.kind(), "name", d.name(), "due_on",
                d.dueOn().toString(), "days_left", Renewals.daysLeft(d.dueOn(), today))).toList();
        return Http.json(200, Json.obj("today", today.toString(), "items", items, "kinds", Renewals.KINDS));
    }

    @PostMapping("/v1/admin/renewals")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        Renewals.Input in = input(req);
        UUID id = Sql.on(db, "INSERT INTO renewals (kind, name, due_on) VALUES ($1, $2, $3) RETURNING id", in.kind(), in.name(), in.dueOn())
                .query(UUID.class).single();
        Ops.audit(db, a.role().asStr(), a.id(), "renewal.create", "renewals", Json.obj("id", id.toString(), "kind", in.kind()));
        return Http.json(200, Json.obj("id", id.toString()));
    }

    @PutMapping("/v1/admin/renewals/{id}")
    public ResponseEntity<byte[]> update(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Renewals.Input in = input(req);
        int done = Sql.on(db, "UPDATE renewals SET kind = $2, name = $3, due_on = $4, updated_at = now() WHERE id = $1", id, in.kind(), in.name(), in.dueOn())
                .update();
        if (done == 0) throw ApiError.notFound();
        Ops.audit(db, a.role().asStr(), a.id(), "renewal.update", "renewals", Json.obj("id", id.toString(), "kind", in.kind()));
        return Http.json(200, Json.obj("id", id.toString()));
    }

    @DeleteMapping("/v1/admin/renewals/{id}")
    public ResponseEntity<byte[]> remove(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        if (Sql.on(db, "DELETE FROM renewals WHERE id = $1", id).update() == 0) throw ApiError.notFound();
        Ops.audit(db, a.role().asStr(), a.id(), "renewal.delete", "renewals", Json.obj("id", id.toString()));
        return Http.json(200, Json.obj("deleted", true));
    }
}
