package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.StepUp;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The console call desk (M4.2, behind feature.call_desk): the live board (calls ringing or in progress; the console
 * refetches it on every {@code call.updated} event of the staff topic), the numbers per desk, source, brand, 050 and
 * hour with a CSV, and which call brought each CLEANUS order. Staff see all of it (plan 2.2: calls are staff work); the
 * CSV has no caller number and still asks for a step-up and lands in the audit log.
 */
@RestController
public class CallBoardRoutes {
    static final long MAX_RANGE_DAYS = 93;
    static final int LIVE_LIMIT = 50;
    static final int ATTRIBUTION_LIMIT = 500;
    /** A call still ringing or talking after this long missed its end signal: it leaves the board. */
    static final Duration LIVE_FOR = Duration.ofHours(2);
    /** Calls loaded before the range so a chain that started earlier is seen as such. */
    static final Duration LOOK_BACK = CallStats.WINDOW.plusDays(1);
    /** Orders after the range that may still go back to a call in it. shortcut: a chain longer than this is cut, widen if DODA's sales cycle is longer. */
    static final Duration LOOK_AHEAD = Duration.ofDays(MAX_RANGE_DAYS);
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;

    public CallBoardRoutes(JdbcClient db, Config cfg, Guard guard) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
    }

    private void requireOn() {
        if (!Features.on(db, Features.CALL_DESK)) throw ApiError.notFound();
    }

    /**
     * Calls ringing or in progress, newest first: where each rang (desk label, number, staff member), who answered, the
     * memo, how often the number called before, and {@code at_my_desk} when it rang on the caller's own keyphone.
     */
    @GetMapping("/v1/admin/calls/live")
    public ResponseEntity<byte[]> live(HttpServletRequest req) {
        Auth.Caller a = guard.staff(req);
        requireOn();
        String text = Sql.on(db, """
                SELECT COALESCE(jsonb_agg(x.j ORDER BY x.started_at DESC, x.id DESC), '[]')::text FROM (
                  SELECT c.id, c.started_at, jsonb_build_object('id', c.id, 'caller', c.caller, 'virtual_number', c.virtual_number,
                         'brand_name', c.brand_name, 'region_name', c.region_name, 'district', c.district, 'inflow_source_name', c.inflow_source_name,
                         'status', c.status, 'started_at', c.started_at, 'connected_at', c.connected_at, 'answered_by_name', s.name,
                         'memo', m.body, 'memo_revision', m.revision,
                         'earlier_calls', (SELECT count(*) FROM calls e WHERE c.caller IS NOT NULL AND e.caller = c.caller AND e.id < c.id),
                         'at_my_desk', EXISTS (SELECT 1 FROM call_rings r JOIN desk_phones p ON p.id = r.phone_id WHERE r.call_id = c.id AND p.staff_id = $1),
                         'rings', (SELECT COALESCE(jsonb_agg(jsonb_build_object('phone_id', r.phone_id, 'label', p.label, 'number', p.number,
                                   'staff_name', rs.name, 'rang_at', r.rang_at) ORDER BY r.rang_at), '[]')
                                     FROM call_rings r JOIN desk_phones p ON p.id = r.phone_id LEFT JOIN staff rs ON rs.id = r.staff_id
                                    WHERE r.call_id = c.id)) AS j
                    FROM calls c LEFT JOIN call_memos m ON m.call_id = c.id LEFT JOIN staff s ON s.id = c.answered_by
                   WHERE c.started_at > $2 AND c.ended_at IS NULL AND c.status IN ('ringing', 'answered')
                   ORDER BY c.started_at DESC, c.id DESC LIMIT $3) x""",
                a.id(), OffsetDateTime.now(ZoneOffset.UTC).minus(LIVE_FOR), LIVE_LIMIT).query(String.class).single();
        return Http.json(200, Json.obj("items", SerdeJson.parse(text)));
    }

    /** {@code ?from=&to=} KST dates, both included, at most 93 days apart. */
    static LocalDate[] range(HttpServletRequest req) {
        LocalDate[] r = PartnerJobsRoutes.range(Query.parse(req.getQueryString()));
        long days = ChronoUnit.DAYS.between(r[0], r[1]);
        if (days < 0 || days > MAX_RANGE_DAYS) throw ApiError.badRequest("range_too_large");
        return r;
    }

    private static Instant start(LocalDate d) { return d.atStartOfDay().toInstant(KST); }

    /** The CLEANUS bridge secret the phone hashes are keyed with; null while the card is missing or unusable. */
    private String bridgeSecret() {
        try {
            Map<String, Object> saved = Integrations.loadSection(db, cfg.dataKey(), Integrations.Section.CLEANUS_BRIDGE);
            return saved.isEmpty() ? null : Integrations.callDeskKeys(Integrations.Section.CLEANUS_BRIDGE, saved).secret();
        } catch (IllegalStateException | Integrations.Invalid e) {
            return null;
        }
    }

    private List<CallStats.Call> calls(Instant lo, Instant hi) {
        return Sql.on(db, """
                SELECT c.id, c.caller, c.started_at, extract(hour FROM c.started_at AT TIME ZONE 'Asia/Seoul')::int, c.status,
                       CASE WHEN c.status = 'answered' THEN COALESCE(c.out_duration_sec, c.in_duration_sec) END, w.id, w.name,
                       c.brand_id, COALESCE(b.name, c.brand_name), c.inflow_source_id, COALESCE(i.name, c.inflow_source_name), c.virtual_number
                  FROM calls c
                  LEFT JOIN staff w ON w.id = COALESCE(c.answered_by,
                       (SELECT r.staff_id FROM call_rings r WHERE r.call_id = c.id ORDER BY r.rang_at DESC LIMIT 1))
                  LEFT JOIN brands b ON b.id = c.brand_id LEFT JOIN inflow_sources i ON i.id = c.inflow_source_id
                 WHERE c.started_at >= $1 AND c.started_at < $2""", lo.atOffset(ZoneOffset.UTC), hi.atOffset(ZoneOffset.UTC))
                .query((rs, n) -> {
                    UUID staff = rs.getObject(7, UUID.class);
                    return new CallStats.Call(rs.getLong(1), rs.getString(2), rs.getObject(3, OffsetDateTime.class).toInstant(), rs.getInt(4),
                            rs.getString(5), (Integer) rs.getObject(6), staff == null ? null : staff.toString(), rs.getString(8),
                            (Long) rs.getObject(9), rs.getString(10), (Long) rs.getObject(11), rs.getString(12), rs.getString(13));
                }).list();
    }

    private List<CallStats.Order> orders(Instant lo, Instant hi) {
        return Sql.on(db, """
                SELECT phone_hash, ordered_at, COALESCE(quote_amount, 0), canceled_at IS NULL AND deleted_at IS NULL FROM cleanus_order_links
                 WHERE phone_hash IS NOT NULL AND ordered_at >= $1 AND ordered_at < $2 ORDER BY ordered_at""",
                lo.atOffset(ZoneOffset.UTC), hi.atOffset(ZoneOffset.UTC))
                .query((rs, n) -> new CallStats.Order(rs.getString(1), rs.getObject(2, OffsetDateTime.class).toInstant(), rs.getLong(3),
                        rs.getBoolean(4))).list();
    }

    /** {@code {from, to, attribution, total, by_staff, by_source, by_brand, by_number, by_hour}}; attribution false: no bridge key, no 예약. */
    Map<String, Object> stats(LocalDate[] r) {
        Instant from = start(r[0]);
        Instant to = start(r[1].plusDays(1));
        String secret = bridgeSecret();
        Instant until = Instant.now().isBefore(to.plus(LOOK_AHEAD)) ? Instant.now().plusSeconds(1) : to.plus(LOOK_AHEAD);
        List<CallStats.Call> all = calls(secret == null ? from : from.minus(LOOK_BACK), secret == null ? to : until);
        List<CallStats.Call> inRange = all.stream().filter(c -> !c.startedAt().isBefore(from) && c.startedAt().isBefore(to)).toList();
        Map<Long, long[]> booked = Map.of();
        if (secret != null) {
            List<CallStats.Order> orders = orders(from.minus(LOOK_BACK), until);
            booked = CallStats.booked(CallStats.firstCalls(all, orders, caller -> CallStats.phoneHash(secret, caller)), orders);
        }
        Map<String, Object> out = Json.obj("from", r[0].toString(), "to", r[1].toString(), "attribution", secret != null);
        out.putAll(CallStats.aggregate(inRange, booked));
        return out;
    }

    @GetMapping("/v1/admin/calls/stats")
    public ResponseEntity<byte[]> statsRoute(HttpServletRequest req) {
        guard.staff(req);
        requireOn();
        return Http.json(200, stats(range(req)));
    }

    private static final Map<String, String> UNNAMED = Map.of("by_staff", "수신 위치 미확인", "by_source", "유입 경로 없음", "by_brand", "브랜드 없음",
            "by_number", "050 없음");

    /** Step-up. The same numbers as a CSV, written to the audit log with the range. */
    @GetMapping("/v1/admin/calls/stats/export")
    public void export(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = guard.staff(req);
        requireOn();
        LocalDate[] r = range(req);
        StepUp.requireStaffStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
        Map<String, Object> stats = stats(r);
        Ops.audit(db, a.role().asStr(), a.id(), "call.stats_export", r[0] + ".." + r[1], Json.obj());
        CsvOut.download(res, "calls-" + r[0] + "-" + r[1], out -> out.rows(CallStats.csv(stats, UNNAMED)));
    }

    /**
     * CLEANUS orders placed in the range, newest first (at most 500), each with the call that brought the customer
     * ({@code first_call}, null when none matched) and how many calls led to it. {@code configured} false: no bridge key.
     */
    @GetMapping("/v1/admin/calls/attribution")
    public ResponseEntity<byte[]> attribution(HttpServletRequest req) {
        guard.staff(req);
        requireOn();
        LocalDate[] r = range(req);
        Instant from = start(r[0]);
        Instant to = start(r[1].plusDays(1));
        String secret = bridgeSecret();
        List<Object[]> rows = Sql.on(db, """
                SELECT uuid, status, ordered_at, scheduled_date::text, quote_amount, creator_name, canceled_at IS NOT NULL OR deleted_at IS NOT NULL, phone_hash
                  FROM cleanus_order_links WHERE ordered_at >= $1 AND ordered_at < $2 ORDER BY ordered_at DESC LIMIT $3""",
                from.atOffset(ZoneOffset.UTC), to.atOffset(ZoneOffset.UTC), ATTRIBUTION_LIMIT)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getObject(3, OffsetDateTime.class).toInstant(), rs.getString(4),
                        rs.getObject(5), rs.getString(6), rs.getBoolean(7), rs.getString(8)}).list();
        List<CallStats.Call> firsts = List.of();
        if (secret != null && !rows.isEmpty()) {
            // Earlier orders of the same customers end their chains, so they are matched alongside.
            List<CallStats.Order> orders = new ArrayList<>(orders(from.minus(LOOK_BACK).minus(LOOK_AHEAD), from));
            int earlier = orders.size();
            rows.forEach(o -> orders.add(new CallStats.Order((String) o[7], (Instant) o[2], 0, true)));
            List<CallStats.Call> all = calls(from.minus(LOOK_BACK).minus(LOOK_AHEAD), to);
            firsts = CallStats.firstCalls(all, orders, caller -> CallStats.phoneHash(secret, caller)).subList(earlier, orders.size());
        }
        List<Object> items = new ArrayList<>();
        long matched = 0;
        for (int i = 0; i < rows.size(); i++) {
            Object[] o = rows.get(i);
            CallStats.Call c = firsts.isEmpty() ? null : firsts.get(i);
            if (c != null) matched++;
            items.add(Json.obj("uuid", o[0], "status", o[1], "ordered_at", o[2].toString(), "scheduled_date", o[3], "quote_amount", o[4],
                    "creator_name", o[5], "canceled", o[6], "first_call", c == null ? null : Json.obj("id", c.id(), "caller", c.caller(),
                            "started_at", c.startedAt().toString(), "brand_name", c.brandName(), "inflow_source_name", c.sourceName(),
                            "virtual_number", c.number(), "staff_name", c.staffName())));
        }
        return Http.json(200, Json.obj("configured", secret != null, "matched", matched, "unmatched", rows.size() - matched, "items", items));
    }
}
