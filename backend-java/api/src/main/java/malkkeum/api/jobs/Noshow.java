package malkkeum.api.jobs;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.BookingRow;
import malkkeum.api.routes.Cases;
import malkkeum.api.routes.Consult;
import malkkeum.api.routes.ProSchedule;
import malkkeum.api.routes.Util;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.DomainError;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.coupon.Coupon;
import malkkeum.domain.training.Training;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * No-show watch: an assigned partner who has not checked in noshow_grace_minutes after the arrival window starts opens
 * a no-show case and alerts staff. Staff can move the job to another partner who matches the partner's prefs (same rule
 * as the feed). rust: noshow.rs (+ quality.rs::check_offer_gate, partner_jobs.rs::VISIBLE).
 */
@Component
public class Noshow {
    private static final Logger LOG = LoggerFactory.getLogger(Noshow.class);
    public static final String JOB = "noshow";
    public static final long EVERY_SECS = 5 * 60;
    /** rust: partner_jobs.rs::VISIBLE (the job feed's match rule; the partner slice owns the feed). */
    public static final String VISIBLE = """
            p.status = 'verified' AND p.kind = 'partner'
                AND b.service_code = ANY(pp.services) AND b.district_code = ANY(pp.districts)
                AND (EXTRACT(ISODOW FROM b.visit_date)::int - 1)::smallint = ANY(pp.weekdays)
                AND (CASE WHEN b.start_hour < 12 THEN 'morning' ELSE 'afternoon' END) = ANY(pp.day_parts)
                AND NOT (b.visit_date = ANY(pp.days_off))""";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Notify notify;

    public Noshow(JdbcClient db, TransactionTemplate tx, Config cfg, Notify notify) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.notify = notify;
    }

    /** Opens a no-show case for every assigned job past its grace period with no check-in. Returns how many were opened. */
    public long scan() {
        long grace = SettingsRegistry.getInt(db, cfg, "noshow_grace_minutes");
        short assigned = BookingStatus.TEAM_ASSIGNED.asI16();
        record Due(UUID id, String number) {}
        List<Due> due = Sql.on(db, """
                SELECT b.id, b.number FROM bookings b
                         WHERE b.status = %d AND b.pro_id IS NOT NULL AND b.checked_in_at IS NULL AND b.visit_date <= %s
                           AND ((b.visit_date + make_interval(hours => b.start_hour::int)) AT TIME ZONE 'Asia/Seoul')
                               + make_interval(mins => $1) <= now()
                           AND NOT EXISTS (SELECT 1 FROM cases c WHERE c.booking_id = b.id AND c.kind = 'no_show') AND %s""".formatted(assigned, Util.KST_TODAY, Automation.allowed("b")),
                (int) grace).query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getString(2))).list();
        long opened = 0;
        for (Due d : due) {
            // Per booking: one that fails must not leave the rest of the batch without a case.
            try {
                UUID c = openCase(d.id());
                if (c == null) continue;
                opened++;
                LOG.warn("no-show case opened booking={}", d.number());
                notify.notify(Recipient.STAFF, "case.no_show", "도착 확인 없음", d.number(), Json.obj("booking_id", d.id().toString(), "case_id", c.toString()));
            } catch (RuntimeException e) {
                LOG.warn("no-show case not opened; the next scan retries booking={} error={}", d.number(), e.toString());
            }
        }
        return opened;
    }

    /** Opens the case unless the booking already has one; null when another scan won. */
    UUID openCase(UUID booking) {
        return tx.execute(s -> {
            Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext($1))", "no_show:" + booking).query(String.class).optional();
            boolean exists = Sql.on(db, "SELECT EXISTS (SELECT 1 FROM cases WHERE booking_id = $1 AND kind = 'no_show')", booking).query(Boolean.class).single();
            if (exists) return null;
            return Cases.insertNoShow(db, new Cases.NewCase(booking, "no_show", "no_show", "system", null, "partner has not checked in", List.of()));
        });
    }

    /**
     * Moves an unstarted job to the first partner (fewest jobs that day) whose prefs match and who is free that slot.
     * The old partner, the new partner and the customer are told. {@code coupon}: apology coupon amount (0 for none).
     */
    public UUID reassign(UUID booking, long coupon) {
        // Consult-first offers no job to partners on its own: staff pick the next partner by hand.
        if (Consult.enabled(db, cfg)) throw ApiError.conflict("reassign_by_hand");
        BookingRow b = BookingRow.load(db, booking);
        if (b.statusEnum() != BookingStatus.TEAM_ASSIGNED || b.checkedInAt() != null || b.visitDate().isBefore(RustTime.todayKst())) {
            throw ApiError.conflict("reassign_closed");
        }
        short assigned = BookingStatus.TEAM_ASSIGNED.asI16();
        UUID next = pickPartner(booking);
        tx.executeWithoutResult(s -> {
            ProSchedule.lockSchedule(db, next);
            int moved = Sql.on(db, """
                    UPDATE bookings SET pro_id = $2, assignee_id = (SELECT id FROM team_members WHERE pro_id = $2 AND role = 'owner'), accepted_at = now(), updated_at = now()
                             WHERE id = $1 AND status = %d AND checked_in_at IS NULL AND pro_id IS NOT DISTINCT FROM $3
                               AND NOT EXISTS (SELECT 1 FROM bookings o WHERE o.pro_id = $2 AND %s)
                               AND NOT EXISTS (SELECT 1 FROM partner_quality q WHERE q.pro_id = $2 AND q.status = 'paused')""".formatted(assigned, ProSchedule.clash("bookings")),
                    booking, next, b.proId()).update();
            if (moved == 0) throw ApiError.conflict("reassign_closed");
        });
        if (coupon > 0) {
            Sql.on(db, """
                    INSERT INTO coupons (user_id, name, amount, campaign, issued_at, expires_at)
                             VALUES ($1, '불편 사과 쿠폰', $2, 'no_show_apology', now(), now() + make_interval(days => $3))""",
                    b.userId(), coupon, (int) Coupon.COUPON_LIFETIME_DAYS).update();
        }
        if (b.proId() != null) {
            notify.notify(Recipient.pro(b.proId()), "job.updated", "배정이 변경됐어요", b.number(), Json.obj("booking_id", booking.toString()));
        }
        notify.notify(Recipient.pro(next), "job.assigned", "새 현장이 배정됐어요", b.number(), Json.obj("booking_id", booking.toString()));
        notify.notify(Recipient.user(b.userId()), "booking.status", "청소팀이 변경됐어요", "불편을 드려 죄송합니다. 다른 청소팀이 배정됐어요.",
                Json.obj("booking_id", booking.toString(), "status", 2L));
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", booking.toString()));
        return next;
    }

    /** First candidate who passes the offer gate; when nobody passes, the most specific reason. */
    UUID pickPartner(UUID booking) {
        List<UUID> candidates = Sql.on(db, """
                SELECT p.id FROM bookings b, pros p JOIN partner_prefs pp ON pp.pro_id = p.id
                         WHERE b.id = $1 AND p.id IS DISTINCT FROM b.pro_id AND %s
                           AND NOT EXISTS (SELECT 1 FROM bookings o WHERE o.pro_id = p.id AND %s)
                         ORDER BY (SELECT count(*) FROM bookings x WHERE x.pro_id = p.id AND x.visit_date = b.visit_date), p.id""".formatted(VISIBLE, ProSchedule.clash("b")),
                booking).query(UUID.class).list();
        String reason = null;
        for (UUID pro : candidates) {
            Optional<String> refused = offerGate(pro);
            if (refused.isEmpty()) return pro;
            reason = "quality_paused".equals(reason) ? reason : refused.get();
        }
        throw ApiError.conflict(reason == null ? "no_partner_available" : reason);
    }

    /** Empty when the partner may get offers, else the refusal code. rust: quality.rs::check_offer_gate. */
    // shortcut: the quality slice owns quality.rs; this is the gate only.
    Optional<String> offerGate(UUID pro) {
        Optional<String> status = Sql.on(db, "SELECT status FROM partner_quality WHERE pro_id = $1", pro).query(String.class).optional();
        if (status.isPresent() && status.get().equals("paused")) return Optional.of("quality_paused");
        if (!SettingsRegistry.getFlag(db, cfg, "training_gate_enabled")) return Optional.empty();
        List<Boolean> done = Sql.on(db, """
                SELECT tp.completed_at IS NOT NULL FROM training_modules m
                         LEFT JOIN training_progress tp ON tp.module_id = m.id AND tp.pro_id = $1
                         WHERE m.required AND m.published""", pro).query(Boolean.class).list();
        try {
            Training.checkCanReceiveJobs(done);
            return Optional.empty();
        } catch (DomainError e) {
            return Optional.of("training_required");
        }
    }
}
