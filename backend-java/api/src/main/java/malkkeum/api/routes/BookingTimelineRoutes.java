package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.RateLimit;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer app 3.1 (M6.2), each behind its own switch, off by default. The progress timeline of the customer's own
 * booking from its event log (feature.booking_timeline), with the before/after photos the completion report shares; and
 * the lookup of an imported booking by its old CLEANUS or brain order number plus the account's phone
 * (feature.alias_lookup). Java only: the Rust reference has no event log or aliases.
 */
@RestController
public class BookingTimelineRoutes {
    static final long LOOKUPS_PER_MINUTE = 5;
    static final int MAX_ALIAS = 64;
    // shortcut: per server process, so N servers allow N x the limit; move to the durable rate_limits table if that matters.
    private static final RateLimit.UserLimiter LOOKUPS = new RateLimit.UserLimiter();

    /** One logged change as the timeline reads it. */
    record Event(String kind, String to, Instant at) {}

    /** The customer-facing steps in order, and the event (kind, to value) that marks each; assign is matched on any crew. */
    static final List<String[]> STEPS = List.of(new String[] {"assigned", "assign", null}, new String[] {"on_the_way", "message", "visit_guide"},
            new String[] {"arrived", "progress", "arrived"}, new String[] {"started", "progress", "started"},
            new String[] {"inspection", "progress", "inspection_signed"}, new String[] {"done", "progress", "done"});

    private final JdbcClient db;
    private final Guard guard;

    public BookingTimelineRoutes(JdbcClient db, Guard guard) {
        this.db = db;
        this.guard = guard;
    }

    /**
     * The steps reached, oldest event first in, each at its latest time. An unassignment (assign to nothing) takes the
     * assigned step away again. Nothing else from the log reaches the customer: no money, messages, actors or notes.
     */
    static List<Map<String, Object>> steps(List<Event> events) {
        Map<String, Instant> at = new LinkedHashMap<>();
        for (Event e : events) {
            for (String[] step : STEPS) {
                if (!step[1].equals(e.kind())) continue;
                if (step[2] == null) {
                    if (e.to() == null) at.remove(step[0]);
                    else at.put(step[0], e.at());
                } else if (step[2].equals(e.to())) {
                    at.put(step[0], e.at());
                }
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (String[] step : STEPS) if (at.containsKey(step[0])) out.add(Json.obj("step", step[0], "at", at.get(step[0]).toString()));
        return out;
    }

    @GetMapping("/v1/bookings/{id}/timeline")
    public ResponseEntity<byte[]> timeline(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = BookingRoutes.path(idText);
        if (!Features.on(db, Features.BOOKING_TIMELINE)) throw ApiError.notFound();
        BookingRow.owned(db, a.id(), id);
        List<Event> events = Sql.on(db,
                "SELECT kind, to_value, at FROM booking_events WHERE booking_id = $1 AND kind IN ('assign', 'message', 'progress') ORDER BY id", id)
                .query((rs, n) -> new Event(rs.getString(1), rs.getString(2), BookingRow.ts(rs, 3))).list();
        // The photos the team shares with the customer: the completion report's lists (signed on the way out).
        Object photos = Sql.on(db, "SELECT jsonb_build_object('before', before_photos, 'after', after_photos) FROM completion_reports WHERE booking_id = $1", id)
                .query((rs, n) -> BookingRow.json(rs, 1)).optional().orElse(null);
        return Http.json(200, Json.obj("steps", steps(events), "photos", photos));
    }

    record Lookup(@Req String number, @Req String phone) {}

    /**
     * An imported booking by its old order number and the account's own phone. Imported bookings stay out of the
     * customer's list ({@link BookingRow#NOT_IMPORTED}): a reused phone number is no proof, the old number on top is.
     * Only a booking on the caller's own account with the phone the account holds is found; an unknown number, another
     * customer's booking or another phone all answer the same 404, and the caller has five tries a minute.
     */
    @PostMapping("/v1/bookings/alias-lookup")
    public ResponseEntity<byte[]> lookup(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        if (!Features.on(db, Features.ALIAS_LOOKUP)) throw ApiError.notFound();
        if (!LOOKUPS.admit(a.id(), LOOKUPS_PER_MINUTE, System.nanoTime())) throw ApiError.rateLimited();
        Lookup in = StaffRoutes.strict(req, Lookup.class);
        String alias = in.number().trim();
        Optional<String> phone = Auth.normalizePhone(in.phone());
        if (alias.isEmpty() || alias.length() > MAX_ALIAS || phone.isEmpty()) throw ApiError.notFound();
        Map<String, Object> found = Sql.on(db, """
                SELECT b.number, x.source, b.service_code, b.visit_date, b.start_hour, b.status, b.address->>'road_address'
                  FROM booking_aliases x JOIN bookings b ON b.id = x.booking_id JOIN users u ON u.id = b.user_id
                 WHERE x.alias = $1 AND b.user_id = $2 AND u.phone = $3""", alias, a.id(), phone.get())
                .query((rs, n) -> Json.obj("number", rs.getString(1), "old_number", alias, "source", rs.getString(2), "service_code", rs.getString(3),
                        "visit_date", String.valueOf(rs.getObject(4, LocalDate.class)), "start_hour", (long) rs.getShort(5), "status", (long) rs.getShort(6),
                        "road_address", rs.getString(7)))
                .optional().orElseThrow(ApiError::notFound);
        return Http.json(200, found);
    }
}
