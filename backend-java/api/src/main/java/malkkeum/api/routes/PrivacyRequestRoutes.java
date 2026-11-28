package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.privacy.Privacy;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import malkkeum.domain.finance.Finance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Console privacy requests: find a customer by phone, export their data (JSON or CSV), delete the account, and the
 * outcome log. Export and deletion need the live admin role and a password step-up. rust: routes/privacy_requests.rs.
 */
@RestController
public class PrivacyRequestRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(PrivacyRequestRoutes.class);
    static final long LIST_LIMIT = 200;

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final Privacy privacy;

    public PrivacyRequestRoutes(JdbcClient db, Config cfg, Guard guard, Privacy privacy) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.privacy = privacy;
    }

    /** Live customers with this phone number (one at most in practice; deleted accounts keep no phone). */
    @GetMapping("/v1/admin/privacy/customers")
    public ResponseEntity<byte[]> lookup(HttpServletRequest req) {
        Auth.Caller st = guard.admin(req);
        String raw = Query.parse(req.getQueryString()).req("phone");
        Auth.liveAdmin(db, st.id());
        String phone = Auth.normalizePhone(raw).orElseThrow(() -> ApiError.badRequest("invalid_phone"));
        Ops.audit(db, "staff", st.id(), "privacy.lookup", "users", Map.of());
        List<Object> rows = Sql.on(db, """
                SELECT u.id, u.name, u.phone, u.created_at, (SELECT count(*) FROM bookings b WHERE b.user_id = u.id) AS bookings
                 FROM users u WHERE u.phone = $1 AND u.deleted_at IS NULL""", phone)
                .query((rs, n) -> (Object) Json.obj("id", rs.getObject(1, UUID.class).toString(), "name", rs.getString(2), "phone", rs.getString(3),
                        "created_at", rs.getTimestamp(4).toInstant().toString(), "bookings", rs.getLong(5)))
                .list();
        return Http.json(200, rows);
    }

    /** The phone of a live customer; a deleted or unknown id is 404. */
    private String livePhone(UUID id) {
        return Sql.on(db, "SELECT phone FROM users WHERE id = $1 AND deleted_at IS NULL", id).query(String.class).optional().orElseThrow(ApiError::notFound);
    }

    /** Records the outcome after the work committed; a failed insert is logged, never returned. Ids and the result only. */
    private <T> T recorded(String kind, UUID customer, UUID staff, Supplier<T> work) {
        T out;
        try {
            out = work.get();
        } catch (RuntimeException e) {
            record(kind, customer, staff, "failed");
            throw e;
        }
        record(kind, customer, staff, "done");
        return out;
    }

    private void record(String kind, UUID customer, UUID staff, String status) {
        try {
            Sql.on(db, "INSERT INTO privacy_requests (kind, customer_id, staff_id, status) VALUES ($1,$2,$3,$4)", kind, customer, staff, status).update();
        } catch (RuntimeException e) {
            LOG.error("privacy request outcome not recorded kind={} customer={} error={}", kind, customer, e.toString());
        }
    }

    /** Flattens the export into {@code section, detail} rows: one row per item, the item as JSON text. */
    static List<List<Finance.Cell>> csvRows(Object doc) {
        List<List<Finance.Cell>> rows = new ArrayList<>();
        rows.add(List.of(Finance.Cell.text("section"), Finance.Cell.text("detail")));
        if (!(doc instanceof Map<?, ?> sections)) return rows;
        for (Map.Entry<?, ?> e : new java.util.TreeMap<>(sections).entrySet()) {
            String section = (String) e.getKey();
            if (e.getValue() instanceof List<?> items) {
                for (Object item : items) rows.add(List.of(Finance.Cell.text(section), Finance.Cell.text(SerdeJson.write(item))));
            } else {
                rows.add(List.of(Finance.Cell.text(section), Finance.Cell.text(SerdeJson.write(e.getValue()))));
            }
        }
        return rows;
    }

    /** rust: finance.rs::csv_response — a CSV download that is never cached. */
    static ResponseEntity<byte[]> csvResponse(String name, String body) {
        return ResponseEntity.ok().header("content-type", "text/csv; charset=utf-8").header("cache-control", "no-store")
                .header("content-disposition", "attachment; filename=\"" + name + ".csv\"").body(body.getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/v1/admin/privacy/customers/{id}/export")
    public ResponseEntity<byte[]> export(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        String asked = Query.parse(req.getQueryString()).opt("format").orElse(null);
        Auth.liveAdmin(db, st.id());
        StepUp.requireRecentStepup(db, cfg, st, req.getHeader(StepUp.STEP_UP_HEADER));
        String format = asked == null || asked.equals("json") ? "json" : asked.equals("csv") ? "csv" : null;
        if (format == null) throw ApiError.badRequest("invalid_format");
        livePhone(id);
        Ops.audit(db, "staff", st.id(), "customer.export", id.toString(), Json.obj("format", format));
        Object doc = recorded("export", id, st.id(), () -> privacy.exportDoc(id));
        if (format.equals("csv")) return csvResponse("customer-" + id, Finance.csvDocument(csvRows(doc)));
        return Http.json(200, doc);
    }

    /** The customer's phone, typed again by the admin: a deletion needs this confirmation. */
    record DeleteBody(@Req String phone) {}

    @PostMapping("/v1/admin/privacy/customers/{id}/delete")
    public ResponseEntity<byte[]> delete(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        malkkeum.api.core.Body.Parsed p = malkkeum.api.core.Body.struct(req, DeleteBody.class);
        DeleteBody body = malkkeum.api.core.Body.bind(p.node(), DeleteBody.class);
        p.end();
        Auth.liveAdmin(db, st.id());
        StepUp.requireRecentStepup(db, cfg, st, req.getHeader(StepUp.STEP_UP_HEADER));
        String phone = livePhone(id);
        String typed = Auth.normalizePhone(body.phone()).orElseThrow(() -> ApiError.badRequest("invalid_phone"));
        if (!typed.equals(phone)) throw ApiError.badRequest("phone_confirmation_mismatch");
        Ops.audit(db, "staff", st.id(), "customer.delete", id.toString(), Map.of());
        recorded("delete", id, st.id(), () -> {
            privacy.deleteAccount(id);
            return true;
        });
        return Http.json(200, Json.obj("ok", true));
    }

    @GetMapping("/v1/admin/privacy/requests")
    public ResponseEntity<byte[]> listRequests(HttpServletRequest req) {
        guard.staff(req);
        List<Object> rows = Sql.on(db, """
                SELECT r.id, r.kind, r.customer_id, r.status, st.name AS staff_name, r.created_at
                 FROM privacy_requests r LEFT JOIN staff st ON st.id = r.staff_id
                 ORDER BY r.created_at DESC, r.id DESC LIMIT $1""", LIST_LIMIT)
                .query((rs, n) -> (Object) Json.obj("id", rs.getLong(1), "kind", rs.getString(2), "customer_id", rs.getObject(3, UUID.class).toString(),
                        "status", rs.getString(4), "staff_name", rs.getString(5), "created_at", rs.getTimestamp(6).toInstant().toString()))
                .list();
        return Http.json(200, rows);
    }
}
