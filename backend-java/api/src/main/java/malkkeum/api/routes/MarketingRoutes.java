package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Sms;
import malkkeum.api.marketing.Marketing;
import malkkeum.api.marketing.Marketing.Segment;
import malkkeum.api.ops.OpsAlerts;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Replayable;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** Campaigns in the console: list, create (and schedule), detail, schedule, cancel, audience preview, test text. rust: marketing.rs (routes). */
@RestController
public class MarketingRoutes {
    /** Test texts per admin per hour; each one costs a real SMS. */
    private static final long TEST_SEND_PER_HOUR = 5;
    private static final int MAX_NAME = 60;
    private static final int MAX_BODY = 500;

    private final JdbcClient db;
    private final Guard guard;
    private final Sms sms;

    public MarketingRoutes(JdbcClient db, Guard guard, Sms sms) {
        this.db = db;
        this.guard = guard;
        this.sms = sms;
    }

    private static int chars(String s) { return s.codePointCount(0, s.length()); }

    @JsonNaming(SnakeCaseStrategy.class)
    record NewCampaign(@Req String name, @Req String channel, @Req String title, @Req String body, JsonNode audience, String optoutNumber,
            JsonNode schedule) {}

    record ScheduleBody(String at) {}

    record PreviewBody(JsonNode audience) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record TestBody(@Req String phone, @Req String body, @Req String optoutNumber) {}

    /** {@code #[serde(default)] audience: Vec<Segment>}: absent is empty; a shape error is 422. */
    private static List<Segment> audience(JsonNode n) {
        if (n == null) return List.of();
        try {
            return Marketing.segments(SerdeJson.parse(n.toString()));
        } catch (IllegalArgumentException e) {
            throw Body.invalid();
        }
    }

    /** {@code Option<ScheduleBody>} with {@code at: Option<DateTime<Utc>>}: absent or null is none; a bad time is 422. */
    private static Instant[] schedule(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (!n.isObject()) throw Body.invalid();
        return new Instant[] {at(n.get("at"))};
    }

    private static Instant at(JsonNode at) {
        if (at == null || at.isNull()) return null;
        if (!at.isString()) throw Body.invalid();
        return RustTime.parseUtc(at.stringValue()).orElseThrow(Body::invalid);
    }

    /** None sends as soon as the next pass runs (within 5 minutes); never in the past. */
    private static Instant sendAt(Instant at) {
        Instant now = Instant.now();
        Instant t = at == null ? now : at;
        return t.isAfter(now) ? t : now;
    }

    private static void validate(NewCampaign c, List<Segment> audience) {
        if (!Marketing.CHANNELS.contains(c.channel())) throw ApiError.badRequest("channel");
        int name = chars(RustStr.trim(c.name()));
        int title = chars(c.title());
        if (name < 1 || name > MAX_NAME || title < 1 || title > MAX_NAME) throw ApiError.badRequest("name_or_title");
        int body = chars(c.body());
        if (body < 1 || body > MAX_BODY) throw ApiError.badRequest("body");
        if (c.channel().equals("sms") && (c.optoutNumber() == null || !Marketing.validOptout(c.optoutNumber()))) throw ApiError.badRequest("optout_number");
        if (!audience.stream().allMatch(Marketing::segmentOk)) throw ApiError.badRequest("audience");
    }

    @GetMapping("/v1/admin/campaigns")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        List<Map<String, Object>> rows = db.sql("SELECT " + Marketing.CAMPAIGN_COLS + " FROM campaigns ORDER BY created_at DESC LIMIT 100")
                .query((rs, n) -> Marketing.campaignRow(rs)).list();
        return Http.json(200, rows);
    }

    @PostMapping("/v1/admin/campaigns")
    @Replayable(nest = "/v1/admin")
    public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Auth.Caller st = guard.admin(req);
        Body.Parsed p = Body.struct(req, NewCampaign.class);
        NewCampaign c = Body.bind(p.node(), NewCampaign.class);
        List<Segment> audience = audience(p.node().get("audience"));
        Instant[] sched = schedule(p.node().get("schedule"));
        p.end();
        validate(c, audience);
        Instant at = sched == null ? null : sendAt(sched[0]);
        Map<String, Object> row = Sql.on(db, "INSERT INTO campaigns (name, channel, title, body, audience, optout_number, created_by, status, scheduled_at) "
                + "         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9) RETURNING " + Marketing.CAMPAIGN_COLS,
                RustStr.trim(c.name()), c.channel(), c.title(), c.body(), Sql.jsonb(Marketing.segmentsJson(audience)), c.optoutNumber(), st.id(),
                at != null ? "scheduled" : "draft", at == null ? null : at.atOffset(ZoneOffset.UTC)).query((rs, n) -> Marketing.campaignRow(rs)).single();
        Ops.audit(db, "staff", st.id(), "campaign.create", (String) row.get("id"), Json.obj("channel", row.get("channel"), "at", at == null ? null : at.toString()));
        return Http.json(200, row);
    }

    @GetMapping("/v1/admin/campaigns/{id}")
    public ResponseEntity<byte[]> detail(HttpServletRequest req, @PathVariable("id") String idText) {
        guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Map<String, Object> row = Sql.on(db, "SELECT " + Marketing.CAMPAIGN_COLS + " FROM campaigns WHERE id = $1", id)
                .query((rs, n) -> Marketing.campaignRow(rs)).optional().orElseThrow(ApiError::notFound);
        Map<String, Object> stats = new TreeMap<>();
        Sql.on(db, "SELECT status, count(*) FROM marketing_sends WHERE campaign_id = $1 GROUP BY status", id).query((rs, n) -> {
            stats.put(rs.getString(1), rs.getLong(2));
            return null;
        }).list();
        return Http.json(200, Json.obj("campaign", row, "stats", stats));
    }

    @PostMapping("/v1/admin/campaigns/{id}/schedule")
    public ResponseEntity<byte[]> schedule(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Body.Parsed p = Body.struct(req, ScheduleBody.class);
        Instant at = sendAt(at(p.node().get("at")));
        p.end();
        Map<String, Object> row = Sql.on(db, "UPDATE campaigns SET status = 'scheduled', scheduled_at = $2 WHERE id = $1 AND status IN ('draft', 'scheduled') RETURNING "
                + Marketing.CAMPAIGN_COLS, id, at.atOffset(ZoneOffset.UTC)).query((rs, n) -> Marketing.campaignRow(rs)).optional()
                .orElseThrow(() -> ApiError.conflict("campaign_closed"));
        Ops.audit(db, "staff", st.id(), "campaign.schedule", id.toString(), Json.obj("at", at.toString()));
        return Http.json(200, row);
    }

    @PostMapping("/v1/admin/campaigns/{id}/cancel")
    public ResponseEntity<byte[]> cancel(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller st = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        int done = Sql.on(db, "UPDATE campaigns SET status = 'cancelled' WHERE id = $1 AND status IN ('draft', 'scheduled')", id).update();
        if (done == 0) throw ApiError.conflict("campaign_closed");
        Ops.audit(db, "staff", st.id(), "campaign.cancel", id.toString(), Map.of());
        return Http.json(200, Json.obj("ok", true));
    }

    /** Audience size before sending: everyone matching the segments, and how many of them hold marketing consent. */
    @PostMapping("/v1/admin/campaigns/preview")
    public ResponseEntity<byte[]> preview(HttpServletRequest req) {
        guard.admin(req);
        Body.Parsed p = Body.struct(req, PreviewBody.class);
        List<Segment> audience = audience(p.node().get("audience"));
        p.end();
        if (!audience.stream().allMatch(Marketing::segmentOk)) throw ApiError.badRequest("audience");
        Marketing.Built qb = new Marketing.Built();
        qb.push("SELECT count(*), count(*) FILTER (WHERE ");
        Marketing.pushConsented(qb);
        qb.push(") FROM (");
        Marketing.pushAudience(qb, audience);
        qb.push(") u");
        long[] r = Sql.on(db, qb.sql(), qb.args()).query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
        return Http.json(200, Json.obj("total", r[0], "consented", r[1]));
    }

    /**
     * Test send to the operator's own phone, SMS format. Not logged as a campaign and not a customer send, so it skips
     * consent and the frequency cap. Only the owner's alert phone may receive it.
     */
    @PostMapping("/v1/admin/campaigns/test")
    public ResponseEntity<byte[]> testSend(HttpServletRequest req) {
        Auth.Caller st = guard.admin(req);
        Body.Parsed p = Body.struct(req, TestBody.class);
        TestBody b = Body.bind(p.node(), TestBody.class);
        p.end();
        String phone = b.phone().chars().filter(c -> c >= '0' && c <= '9').collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        if (phone.length() < 10 || phone.length() > 11 || !phone.startsWith("0")) throw ApiError.badRequest("phone");
        int body = chars(b.body());
        if (!Marketing.validOptout(b.optoutNumber()) || body < 1 || body > MAX_BODY) throw ApiError.badRequest("body_or_optout");
        String own = OpsAlerts.loadPrefs(db).alertPhone();
        if (own == null || own.isEmpty() || !own.equals(phone)) throw ApiError.badRequest("phone_not_own");
        long recent = Sql.on(db, "SELECT count(*) FROM audit_log WHERE actor_id = $1 AND action = 'campaign.test_send' AND created_at > now() - interval '1 hour'",
                st.id()).query(Long.class).single();
        if (recent >= TEST_SEND_PER_HOUR) throw ApiError.rateLimited();
        try {
            sms.send(phone, Marketing.smsAdText(Brand.shortBrand(db), b.body(), b.optoutNumber()));
        } catch (RuntimeException e) {
            throw ApiError.unavailable("sms");
        }
        Ops.audit(db, "staff", st.id(), "campaign.test_send", "self", Json.obj("channel", "sms"));
        return Http.json(200, Json.obj("ok", true));
    }
}
