package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.BookingCore.BookingBody;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.DomainError;
import malkkeum.domain.Serde;
import malkkeum.domain.waitlist.Waitlist;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Waitlist for a full slot: join with the booking request, leave, and accept a 15-minute offer, which creates the
 * booking through the normal create path. Closed while consult-first is on. rust: routes/waitlist.rs (routes).
 */
@RestController
public class WaitlistRoutes {
    static final String WAIT_COLS = "id, service_code, visit_date, start_hour, status, offer_expires_at";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Consult consult;
    private final WaitlistOffers offers;

    public WaitlistRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Consult consult, WaitlistOffers offers) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.consult = consult;
        this.offers = offers;
    }

    static Object waitRow(ResultSet rs, int n) throws SQLException {
        Instant expires = BookingRow.ts(rs, 6);
        return Json.obj("id", rs.getObject(1, UUID.class).toString(), "service_code", rs.getString(2), "visit_date", rs.getObject(3, LocalDate.class).toString(),
                "start_hour", (long) rs.getShort(4), "status", rs.getString(5), "offer_expires_at", expires == null ? null : expires.toString());
    }

    /** Joins the queue for a slot that is full right now. Refused when the slot still has room. */
    @PostMapping("/v1/waitlist")
    public ResponseEntity<byte[]> join(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        BookingBody b = BookingCore.body(req);
        // Consult-first: an accepted offer would only become an unpriced consultation, which takes no seat.
        if (consult.enabled()) throw ApiError.badRequest("consultation_required");
        BookingCore.prepare(db, a.id(), b);
        Object row = tx.execute(s -> {
            try {
                BookingCore.lockSlot(db, b.visitDate(), b.startHour(), null);
                throw ApiError.conflict("slot_available");
            } catch (DomainError e) {
                if (e.kind() != DomainError.Kind.SLOT_FULL) throw e;
            }
            boolean dup = Sql.on(db, """
                    SELECT EXISTS (SELECT 1 FROM waitlist_entries WHERE user_id = $1 AND visit_date = $2 AND start_hour = $3 AND status IN ('waiting','offered'))""",
                    a.id(), b.visitDate(), (short) b.startHour()).query(Boolean.class).single();
            if (dup) throw ApiError.conflict("already_waiting");
            return Sql.on(db, "INSERT INTO waitlist_entries (id, user_id, service_code, visit_date, start_hour, end_hour, body)\n"
                    + "         VALUES ($1, $2, $3, $4, $5, $6, $7) RETURNING " + WAIT_COLS,
                    RequestId.uuidV7(), a.id(), b.serviceCode(), b.visitDate(), (short) b.startHour(), (short) (b.startHour() + 1), Sql.jsonb(b.json()))
                    .query(WaitlistRoutes::waitRow).single();
        });
        return Http.json(200, row);
    }

    @GetMapping("/v1/waitlist")
    public ResponseEntity<byte[]> mine(HttpServletRequest req) {
        Auth.Caller a = guard.customer(req);
        List<Object> rows = Sql.on(db, "SELECT " + WAIT_COLS + " FROM waitlist_entries WHERE user_id = $1 AND status IN ('waiting','offered') ORDER BY joined_at", a.id())
                .query(WaitlistRoutes::waitRow).list();
        return Http.json(200, rows);
    }

    /** Leaving a slot you were offered frees the seat, so the next waiter is offered it. */
    @DeleteMapping("/v1/waitlist/{id}")
    public ResponseEntity<byte[]> leave(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = BookingRoutes.path(idText);
        record Slot(LocalDate date, short hour) {}
        Slot s = Sql.on(db, """
                UPDATE waitlist_entries SET status = 'cancelled' WHERE id = $1 AND user_id = $2 AND status IN ('waiting','offered')
                         RETURNING visit_date, start_hour""", id, a.id())
                .query((rs, n) -> new Slot(rs.getObject(1, LocalDate.class), rs.getShort(2))).optional().orElseThrow(ApiError::notFound);
        Util.bestEffort("waitlist offer on leave", () -> offers.offerForSlot(s.date(), s.hour()));
        return Http.json(200, Json.obj("ok", true));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record AcceptBody(UUID paymentMethodId) {}

    /** Turns a live offer into a booking; a failed create puts the offer back if it is still open. */
    @PostMapping("/v1/waitlist/{id}/accept")
    public ResponseEntity<byte[]> accept(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.customer(req);
        UUID id = BookingRoutes.path(idText);
        AcceptBody body = req.getHeader("content-type") == null ? new AcceptBody(null) : BookingRoutes.strictBody(req, AcceptBody.class);
        record Entry(String body, Instant expires, String status, LocalDate date, short hour) {}
        Entry e = Sql.on(db, "SELECT body, offer_expires_at, status, visit_date, start_hour FROM waitlist_entries WHERE id = $1 AND user_id = $2", id, a.id())
                .query((rs, n) -> new Entry(rs.getString(1), BookingRow.ts(rs, 2), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getShort(5)))
                .optional().orElseThrow(ApiError::notFound);
        if (!e.status().equals("offered") || e.expires() == null) throw ApiError.conflict("offer_not_open");
        Waitlist.checkOfferOpen(e.expires(), Instant.now());
        int claimed = Sql.on(db, "UPDATE waitlist_entries SET status = 'accepted' WHERE id = $1 AND status = 'offered' AND offer_expires_at > now()", id).update();
        if (claimed == 0) throw ApiError.conflict("offer_expired");
        BookingBody booking;
        try {
            booking = Serde.read(e.body(), BookingBody.class);
        } catch (RuntimeException ex) {
            throw ApiError.internal(ex.toString(), ex);
        }
        try {
            UUID created = consult.createCore(a.id(), booking, body.paymentMethodId(), null);
            return Http.json(200, Map.of("booking_id", created.toString()));
        } catch (RuntimeException failed) {
            // The seat is free again: reopen this offer while it is live, else close it and pass the seat on.
            int reopened = Sql.on(db, "UPDATE waitlist_entries SET status = 'offered' WHERE id = $1 AND status = 'accepted' AND offer_expires_at > now()", id).update();
            if (reopened == 0) {
                Sql.on(db, "UPDATE waitlist_entries SET status = 'cancelled' WHERE id = $1 AND status = 'accepted'", id).update();
                Util.bestEffort("waitlist re-offer", () -> offers.offerForSlot(e.date(), e.hour()));
            }
            throw failed;
        }
    }
}
