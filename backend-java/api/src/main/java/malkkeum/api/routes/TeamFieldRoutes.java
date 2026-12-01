package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.integrations.SmsTemplates;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.uploads.Uploads;
import malkkeum.domain.Req;
import malkkeum.domain.booking.Booking.BookingStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Team app field flow for a leader's own job (M3.4, feature.team_app): 방문 안내 by the office sender or the leader's own
 * phone, 추가금, 잔금 request (the office text naming the leader's verified account), before/after photos with counts, and
 * the customer's 검수 사인 on the leader's phone. Every change lands in booking_events and pings the office consoles.
 */
@RestController
public class TeamFieldRoutes {
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final SmsOutbox outbox;
    private final Notify notify;

    public TeamFieldRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, SmsOutbox outbox, Notify notify) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.outbox = outbox;
        this.notify = notify;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record PhotosIn(@Req String side, @Req List<String> photos) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record InspectionIn(@Req String photo, String signerName) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record ExtraIn(@Req long amount, String note) {}

    /** via: "server" (the office sender, default) or "device" (the leader texts from their own phone; only logged here). */
    @JsonNaming(SnakeCaseStrategy.class)
    record GuideIn(String via) {}

    /** collect: who takes the 잔금, "leader" (default: the text names the leader's verified account) or "office". */
    @JsonNaming(SnakeCaseStrategy.class)
    record BalanceIn(String collect) {}

    private record Job(Auth.Caller leader, BookingRow b) {}

    private Job job(HttpServletRequest req, String idText) {
        Auth.Caller a = guard.teamLeader(req);
        TeamField.enabled(db);
        return new Job(a, TeamField.ownJob(db, a.id(), AuthRoutes.pathUuid(idText)));
    }

    /** The leader's copy of the field state: the signer's name masked once the customer's details close (done + 2 h). */
    private ResponseEntity<byte[]> leaderView(BookingRow b) {
        Map<String, Object> view = TeamField.view(db, b.id());
        BookingRow now = BookingRow.load(db, b.id());
        boolean open = TeamRoutes.customerOpen(now.visitDate(), now.status(), now.completedAt(), Instant.now());
        if (!open && view.get("inspection") instanceof Map<?, ?> sign && sign.get("signer_name") instanceof String name) {
            Map<String, Object> masked = new java.util.TreeMap<>();
            sign.forEach((k, v) -> masked.put((String) k, v));
            masked.put("signer_name", Auth.maskName(name));
            view.put("inspection", masked);
        }
        return Http.json(200, view);
    }

    /** The job's field state, with the office consoles told something moved. */
    private ResponseEntity<byte[]> changed(BookingRow b) {
        notify.send(Recipient.STAFF, "job.updated", Json.obj("booking_id", b.id().toString()));
        return leaderView(b);
    }

    @GetMapping("/v1/team/jobs/{id}/field")
    public ResponseEntity<byte[]> field(HttpServletRequest req, @PathVariable("id") String idText) {
        return leaderView(job(req, idText).b());
    }

    /**
     * Adds photos the leader uploaded (POST /v1/uploads) to one side. A retry of the same photo adds nothing, so the
     * offline queue can resend; at most MAX_PHOTOS_PER_SIDE per side.
     */
    @PostMapping("/v1/team/jobs/{id}/photos")
    public ResponseEntity<byte[]> addPhotos(HttpServletRequest req, @PathVariable("id") String idText) {
        Job j = job(req, idText);
        PhotosIn in = BookingRoutes.strictBody(req, PhotosIn.class);
        if (!TeamField.SIDES.contains(in.side())) throw ApiError.badRequest("invalid_side");
        if (in.photos().isEmpty() || in.photos().size() > TeamField.MAX_PHOTOS_PER_SIDE) throw ApiError.badRequest("invalid_photos");
        List<String> files = TeamField.ownFiles(cfg, in.photos());
        if (files == null || !Uploads.owned(db, j.leader().id(), files)) throw ApiError.badRequest("invalid_photos");
        TeamField.fieldOpen(db, j.b());
        UUID id = j.b().id();
        tx.executeWithoutResult(s -> {
            Sql.on(db, "SELECT id FROM bookings WHERE id = $1 FOR UPDATE", id).query(UUID.class).single();
            for (String f : files) {
                Sql.on(db, "INSERT INTO job_photos (booking_id, side, file, taken_by) VALUES ($1, $2, $3, $4) ON CONFLICT (booking_id, file) DO NOTHING",
                        id, in.side(), f, j.leader().id()).update();
            }
            long n = Sql.on(db, "SELECT count(*) FROM job_photos WHERE booking_id = $1 AND side = $2", id, in.side()).query(Long.class).single();
            if (n > TeamField.MAX_PHOTOS_PER_SIDE) throw ApiError.conflict("too_many_photos");
        });
        return changed(j.b());
    }

    /** Takes one photo off the job while it is not done yet. */
    @DeleteMapping("/v1/team/jobs/{id}/photos/{name}")
    public ResponseEntity<byte[]> removePhoto(HttpServletRequest req, @PathVariable("id") String idText, @PathVariable("name") String name) {
        Job j = job(req, idText);
        if (!Uploads.safeName(name)) throw ApiError.notFound();
        if (j.b().status() != BookingStatus.TEAM_ASSIGNED.asI16()) throw ApiError.conflict("job_not_active");
        if (Sql.on(db, "DELETE FROM job_photos WHERE booking_id = $1 AND file = $2", j.b().id(), "/files/" + name).update() == 0) throw ApiError.notFound();
        return changed(j.b());
    }

    /** The customer's 검수 사인 (an image the leader's app uploaded) with the notice they agreed to; a new one replaces it. */
    @PutMapping("/v1/team/jobs/{id}/inspection")
    public ResponseEntity<byte[]> inspection(HttpServletRequest req, @PathVariable("id") String idText) {
        Job j = job(req, idText);
        InspectionIn in = BookingRoutes.strictBody(req, InspectionIn.class);
        String signer = TeamField.note(in.signerName(), TeamField.MAX_SIGNER_CHARS, "invalid_signer");
        List<String> file = TeamField.ownFiles(cfg, List.of(in.photo()));
        if (file == null || !Uploads.owned(db, j.leader().id(), file)) throw ApiError.badRequest("invalid_signature");
        TeamField.fieldOpen(db, j.b());
        UUID id = j.b().id();
        tx.executeWithoutResult(s -> {
            Sql.on(db, """
                    INSERT INTO inspection_signs (booking_id, file, notice, signer_name, signed_by) VALUES ($1, $2, $3, $4, $5)
                     ON CONFLICT (booking_id) DO UPDATE SET file = EXCLUDED.file, notice = EXCLUDED.notice, signer_name = EXCLUDED.signer_name,
                                                            signed_by = EXCLUDED.signed_by, signed_at = now()""",
                    id, file.get(0), TeamField.INSPECTION_NOTICE, signer, j.leader().id()).update();
            BookingEvents.append(db, id, "progress", null, "inspection_signed", "pro", j.leader().id(), null, Json.obj());
        });
        return changed(j.b());
    }

    /** 추가금 for work found on site, with its reason; it goes into the 잔금 text, so it is fixed once that text went out. */
    @PutMapping("/v1/team/jobs/{id}/extra")
    public ResponseEntity<byte[]> extra(HttpServletRequest req, @PathVariable("id") String idText) {
        Job j = job(req, idText);
        ExtraIn in = BookingRoutes.strictBody(req, ExtraIn.class);
        TeamField.checkExtra(in.amount());
        String note = TeamField.note(in.note(), TeamField.MAX_NOTE_CHARS, "invalid_note");
        if (in.amount() > 0 && note == null) throw ApiError.badRequest("note_required");
        TeamField.fieldOpen(db, j.b());
        UUID id = j.b().id();
        tx.executeWithoutResult(s -> {
            Long before = Sql.on(db, "SELECT extra_amount FROM bookings WHERE id = $1 AND balance_requested_at IS NULL FOR UPDATE", id)
                    .query(Long.class).optional().orElseThrow(() -> ApiError.conflict("balance_already_requested"));
            Sql.on(db, "UPDATE bookings SET extra_amount = $2, extra_note = $3, updated_at = now() WHERE id = $1", id, in.amount(), note).update();
            TeamField.unsettle(db, id);
            BookingEvents.append(db, id, "money", String.valueOf(before), String.valueOf(in.amount()), "pro", j.leader().id(), null,
                    Json.obj("extra", in.amount(), "note", note));
        });
        return changed(j.b());
    }

    /** The 방문 안내 text as it would go now, the customer's phone while the leader may see it (for a text from their own phone). */
    @GetMapping("/v1/team/jobs/{id}/visit-guide")
    public ResponseEntity<byte[]> visitGuide(HttpServletRequest req, @PathVariable("id") String idText) {
        Job j = job(req, idText);
        SmsTemplates.Rendered r = SmsTemplates.render(db, cfg.dataKey(), j.b().id(), "visit_guide", Map.of());
        boolean open = TeamRoutes.customerOpen(j.b().visitDate(), j.b().status(), j.b().completedAt(), Instant.now());
        return Http.json(200, Json.obj("body", r.logged(), "phone", open ? r.phone() : null,
                "throttled_until", SmsTemplates.throttledUntil(db, r.userId(), "visit_guide").map(t -> t.toInstant().toString()).orElse(null)));
    }

    @PostMapping("/v1/team/jobs/{id}/visit-guide")
    public ResponseEntity<byte[]> sendVisitGuide(HttpServletRequest req, @PathVariable("id") String idText) {
        Job j = job(req, idText);
        GuideIn in = Body.optional(req, GuideIn.class);
        String via = in == null || in.via() == null ? "server" : in.via();
        if (!via.equals("server") && !via.equals("device")) throw ApiError.badRequest("invalid_via");
        BookingRow b = j.b();
        if (b.status() != BookingStatus.TEAM_ASSIGNED.asI16()) throw ApiError.conflict("job_not_active");
        Long logId = null;
        if (via.equals("server")) {
            logId = SmsTemplates.send(db, tx, cfg.dataKey(), outbox, b.id(), "visit_guide", j.leader().id(), Map.of());
        } else {
            // The leader's own phone: the same checks as a send (automation, deleted customer), and only while the phone is shown.
            SmsTemplates.render(db, cfg.dataKey(), b.id(), "visit_guide", Map.of());
            if (!TeamRoutes.customerOpen(b.visitDate(), b.status(), b.completedAt(), Instant.now())) throw ApiError.conflict("customer_closed");
        }
        BookingEvents.append(db, b.id(), "message", null, "visit_guide", "pro", j.leader().id(), null, Json.obj("via", via, "log_id", logId));
        Ops.audit(db, "pro", j.leader().id(), "sms.send", b.id().toString(), Json.obj("kind", "visit_guide", "via", via, "log_id", logId));
        return changed(b);
    }

    /** The 잔금 text as it would go now (the account masked) and until when the 15-minute throttle holds it. */
    @GetMapping("/v1/team/jobs/{id}/balance-request")
    public ResponseEntity<byte[]> balancePreview(HttpServletRequest req, @PathVariable("id") String idText) {
        Job j = job(req, idText);
        String collect = collect(Query.parse(req.getQueryString()).opt("collect").orElse(null));
        SmsTemplates.Rendered r = SmsTemplates.render(db, cfg.dataKey(), j.b().id(), "balance_request", Map.of(), collect);
        return Http.json(200, Json.obj("body", r.logged(), "account", r.account(),
                "throttled_until", SmsTemplates.throttledUntil(db, r.userId(), "balance_request").map(t -> t.toInstant().toString()).orElse(null)));
    }

    /**
     * 잔금 request: sets who collects, then sends the office's balance_request text (to the leader's verified account only,
     * never an account typed here) and moves the booking to balance_requested. A failed send changes nothing.
     */
    @PostMapping("/v1/team/jobs/{id}/balance-request")
    public ResponseEntity<byte[]> requestBalance(HttpServletRequest req, @PathVariable("id") String idText) {
        Job j = job(req, idText);
        BalanceIn in = Body.optional(req, BalanceIn.class);
        String collect = collect(in == null ? null : in.collect());
        TeamField.fieldOpen(db, j.b());
        UUID id = j.b().id();
        if (TeamField.owed(db, id) == 0) throw ApiError.conflict("nothing_to_collect");
        long extra = Sql.on(db, "SELECT extra_amount FROM bookings WHERE id = $1", id).query(Long.class).single();
        // Who collects, the lock against a later 추가금 and the queued text commit together, and only for the 추가금 read here,
        // so the amount texted is the one locked.
        long logId = SmsTemplates.send(db, tx, cfg.dataKey(), outbox, id, "balance_request", j.leader().id(), Map.of(), collect, s -> {
            int locked = Sql.on(db, """
                    UPDATE bookings SET balance_collect = $2, balance_requested_at = now(), stage = 'balance_requested', updated_at = now()
                     WHERE id = $1 AND extra_amount = $3""", id, collect, extra).update();
            if (locked == 0) throw ApiError.conflict("extra_changed");
        });
        BookingEvents.append(db, id, "message", null, "balance_request", "pro", j.leader().id(), null, Json.obj("collect", collect, "log_id", logId));
        Ops.audit(db, "pro", j.leader().id(), "sms.send", id.toString(), Json.obj("kind", "balance_request", "collect", collect, "log_id", logId));
        return changed(j.b());
    }

    /** leader (the default) or office. */
    private static String collect(String text) {
        String collect = text == null ? TeamField.LEADER : text;
        if (!collect.equals(TeamField.LEADER) && !collect.equals(TeamField.OFFICE)) throw ApiError.badRequest("invalid_collect");
        return collect;
    }
}
