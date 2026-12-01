package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.integrations.SmsTemplates;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Console: the office text templates (admins edit, every staff member reads) and sending one to a booking's customer
 * with its snapshot log (M2.3). Java only: the Rust reference has no such routes.
 */
@RestController
public class SmsTemplateRoutes {
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final SmsOutbox outbox;

    public SmsTemplateRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, SmsOutbox outbox) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.outbox = outbox;
    }

    record TextInput(@Req String title, @Req String body) {}

    @GetMapping("/v1/admin/sms-templates")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.staff(req);
        return Http.json(200, Json.obj("enabled", Features.on(db, Features.SMS_CUSTOMER), "throttle_minutes", SmsTemplates.THROTTLE_MINUTES,
                "items", SmsTemplates.listing(db), "samples", SmsTemplates.samples()));
    }

    @PutMapping("/v1/admin/sms-templates/{kind}")
    public ResponseEntity<byte[]> save(HttpServletRequest req, @PathVariable("kind") String kind) {
        Auth.Caller st = guard.admin(req);
        Body.Parsed parsed = Body.struct(req, TextInput.class);
        TextInput t = Body.bind(parsed.node(), TextInput.class);
        parsed.end();
        String title = SmsTemplates.normalize(t.title());
        String body = SmsTemplates.normalize(t.body());
        SmsTemplates.problem(kind, title, body).ifPresent(code -> {
            throw ApiError.badRequest(code);
        });
        Sql.on(db, """
                INSERT INTO notify_templates (kind, locale, title, body, updated_at) VALUES ($1, $2, $3, $4, now())
                 ON CONFLICT (kind, locale) DO UPDATE SET title = EXCLUDED.title, body = EXCLUDED.body, updated_at = now()""",
                kind, SmsTemplates.LOCALE, title, body).update();
        Ops.audit(db, "staff", st.id(), "sms_template.update", kind, Map.of());
        return Http.json(200, Json.obj("ok", true, "preview", SmsTemplates.preview(body)));
    }

    /** The texts this booking's customer got from the office, newest first, each with its delivery state. */
    @GetMapping("/v1/admin/bookings/{id}/sms")
    public ResponseEntity<byte[]> log(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        List<Object> items = Sql.on(db, """
                SELECT s.id, s.kind, s.rendered_body, s.account_snapshot::text, COALESCE(st.name, NULLIF(btrim(p.team_name), ''), p.name), s.created_at,
                       CASE WHEN s.delivered_at IS NOT NULL THEN 'sent' WHEN o.id IS NULL OR o.dead_at IS NOT NULL THEN 'failed' ELSE 'pending' END
                  FROM sms_sends s LEFT JOIN notification_outbox o ON o.id = s.outbox_id LEFT JOIN staff st ON st.id = s.sent_by
                  LEFT JOIN pros p ON p.id = s.sent_by
                 WHERE s.booking_id = $1 ORDER BY s.created_at DESC, s.id DESC LIMIT 50""", id)
                .query((rs, n) -> (Object) Json.obj("id", rs.getLong(1), "kind", rs.getString(2), "body", rs.getString(3),
                        "account", rs.getString(4) == null ? null : SerdeJson.parse(rs.getString(4)), "sent_by_name", rs.getString(5),
                        "at", rs.getObject(6, OffsetDateTime.class).toInstant().toString(), "status", rs.getString(7)))
                .list();
        return Http.json(200, Json.obj("enabled", Features.on(db, Features.SMS_CUSTOMER), "items", items));
    }

    /**
     * The text as it would go now, with live values (the account number masked as in the log: any staff member may look,
     * and the full number stays behind the admin step-up reveal), and until when the throttle holds it; 409 with the
     * reason it cannot go.
     */
    @GetMapping("/v1/admin/bookings/{id}/sms/{kind}")
    public ResponseEntity<byte[]> preview(HttpServletRequest req, @PathVariable("id") String idText, @PathVariable("kind") String kind) {
        guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        SmsTemplates.Rendered r = SmsTemplates.render(db, cfg.dataKey(), id, kind, Map.of());
        return Http.json(200, Json.obj("body", r.logged(), "throttled_until", SmsTemplates.throttledUntil(db, r.userId(), kind).map(t -> t.toInstant().toString()).orElse(null)));
    }

    @PostMapping("/v1/admin/bookings/{id}/sms/{kind}")
    public ResponseEntity<byte[]> send(HttpServletRequest req, @PathVariable("id") String idText, @PathVariable("kind") String kind) {
        Auth.Caller st = guard.staff(req);
        UUID id = BookingRoutes.path(idText);
        long logId = SmsTemplates.send(db, tx, cfg.dataKey(), outbox, id, kind, st.id(), Map.of());
        Ops.audit(db, "staff", st.id(), "sms.send", id.toString(), Json.obj("kind", kind, "log_id", logId));
        return Http.json(200, Json.obj("ok", true, "id", logId));
    }
}
