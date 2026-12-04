package malkkeum.api.routes;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.jobs.Automation;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.routes.BookingCore.BookingBody;
import malkkeum.api.routes.BookingCore.Prepared;
import malkkeum.api.routes.BookingMoney.Actor;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import malkkeum.api.settingsregistry.SettingsRegistry;
import malkkeum.domain.Serde;
import malkkeum.domain.Won;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.coupon.Coupon;
import malkkeum.domain.peak.Peak;
import malkkeum.domain.pricing.Pricing;
import malkkeum.domain.quote.Quote;
import malkkeum.domain.schedule.Schedule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Consult-first booking (Uzipsa V1). Every service starts as a consultation request with no payment; staff answer with a
 * payment request (final price, visit date and start hour) that holds the slot's seat until it is paid or expires. A
 * minute pass cancels unpaid requests at their deadline, closes unpriced requests the day after their wished date, and
 * completes paid visits without a partner the day after the visit. rust: routes/consult.rs, routes/bookings.rs::{create_core, create_paid}.
 */
@Component
public class Consult {
    private static final Logger LOG = LoggerFactory.getLogger(Consult.class);
    public static final String JOB = "booking_lifecycle";
    public static final long EVERY_SECS = 60;
    /** Services priced from the move questionnaire: their request must carry the answers. */
    static final List<String> ANSWERS_REQUIRED = List.of("move_out", "move_in");
    /** Bookings one pass handles per rule; the rest wait for the next minute. */
    static final int BATCH = 200;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Notify notify;
    private final ChatRoutes chat;
    private final Bookings bookings;
    private final BookingMoney money;
    private final WaitlistOffers waitlist;

    public Consult(JdbcClient db, TransactionTemplate tx, Config cfg, Notify notify, Bookings bookings, BookingMoney money, WaitlistOffers waitlist, ChatRoutes chat) {
        this.chat = chat;
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.notify = notify;
        this.bookings = bookings;
        this.money = money;
        this.waitlist = waitlist;
    }

    /** Whether the consult-first flow is on (owner setting consult_first). */
    public static boolean enabled(JdbcClient db, Config cfg) { return SettingsRegistry.getFlag(db, cfg, "consult_first"); }

    public boolean enabled() { return enabled(db, cfg); }

    /** Hours a new payment request stays payable (owner setting payment_request_hours). */
    public long requestHours() { return SettingsRegistry.getInt(db, cfg, "payment_request_hours"); }

    /**
     * The share of the price a new payment request asks for now (owner settings deposit_mode and deposit_percent), or
     * null when it asks for the whole price (deposit_mode full, the default).
     */
    public Integer depositPercent() {
        if (!"percent".equals(SettingsRegistry.getText(db, cfg, "deposit_mode"))) return null;
        return (int) SettingsRegistry.getInt(db, cfg, "deposit_percent");
    }

    /** {@code percent} of the price rounded to 100 won, at least 100 won and never more than the price. */
    public static Won depositFor(Won price, long percent) {
        Won share = price.timesBps(percent * 100).round100();
        return share.value() < 100 ? new Won(Math.min(100, price.value())) : share.min(price);
    }

    /**
     * Amount due now once a coupon of {@code discount} is on a request sent with {@code percent}: the coupon comes off the
     * 잔금 first, and only the part larger than the 잔금 lowers the deposit.
     */
    public static long depositAfterCoupon(long price, long percent, long discount) {
        return Math.max(0, Math.min(depositFor(new Won(price), percent).value(), price - discount));
    }

    /** What a request asks for, priced as an estimate only. */
    record Ask(Quote.QuoteAnswers answers, Long estimate, Integer minutes, long peak, short[] unitCounts) {}

    Ask ask(BookingBody b, Prepared prep) {
        var service = prep.service();
        if (!service.isQuote()) {
            long peak = BookingCore.fixedPeakBps(db, b.visitDate(), b.startHour());
            Pricing.PriceBreakdown price = Pricing.priceBookingWith(service, b.unit(), b.counts(), null, peak, Instant.now());
            if (price.minutes() > Integer.MAX_VALUE) throw ApiError.badRequest("invalid_request");
            return new Ask(null, price.total().value(), (int) price.minutes(), 0, BookingCore.storedCounts(service, b));
        }
        if (b.answers() == null) {
            if (ANSWERS_REQUIRED.contains(service.code())) throw ApiError.badRequest("answers_required");
            return new Ask(null, null, null, 0, null);
        }
        Quote.QuoteAnswers answers = Quote.fixedAnswersFor(service.code(), b.answers().withHomeBuilding());
        var addons = CatalogRoutes.addonLines(db, answers);
        Instant start = Peak.kstToUtc(b.visitDate(), b.startHour()).orElseThrow(() -> ApiError.badRequest("invalid_slot"));
        Peak.PeakSurcharge peak = Peak.peakSurcharge(CatalogRoutes.loadPeakConfig(db), start);
        Quote.Estimate est = CatalogRoutes.loadFormula(db).estimateWithAddons(answers, peak.bps(), addons);
        return new Ask(answers, est.total().value(), null, est.peak().value(), null);
    }

    /** Shared by the direct create and a waitlist offer accept. Returns the new booking id. */
    public UUID createCore(UUID user, BookingBody body, UUID paymentMethodId, Long expectedTotal) {
        Prepared prep = BookingCore.prepare(db, user, body);
        boolean consultFirst = enabled();
        // An app built for consult-first (store builds before pay-now) books with no payment method: it stays a
        // consultation instead of failing. The web pays through /v1/checkouts and never reaches this branch.
        // Pay-now: a quote service would need a price set later by staff, so it is not bookable at all.
        if (!consultFirst && prep.service().isQuote()) throw ApiError.badRequest("quote_not_bookable");
        boolean legacyApp = !consultFirst && paymentMethodId == null;
        // M6.3 (pay_now_discounts, off by default): the app says a coupon covers the whole price with expected_total 0 and
        // no method. Booked as paid only if the server's price is 0 too (else price_changed); nothing is charged.
        if (legacyApp && expectedTotal != null && expectedTotal == 0 && Features.on(db, Features.PAY_NOW_DISCOUNTS)) {
            return createPaid(user, body, null, expectedTotal, prep);
        }
        if (consultFirst || legacyApp) return create(user, body, prep);
        return createPaid(user, body, paymentMethodId, expectedTotal, prep);
    }

    /** Fixed and unit services with consult-first off: priced on the server and paid in full now. */
    UUID createPaid(UUID user, BookingBody b, UUID method, Long expectedTotal, Prepared prep) {
        // A null method only for a total of 0: checkExpectedTotal below refuses any other price before a charge.
        if (method == null && !Long.valueOf(0).equals(expectedTotal)) throw ApiError.badRequest("payment_method_required");
        UUID id = RequestId.uuidV7();
        Object[] out = new Object[3];
        try {
            tx.executeWithoutResult(s -> {
                BookingCore.lockSlot(db, b.visitDate(), b.startHour(), null);
                Pricing.PriceBreakdown price = BookingCore.priceFor(db, user, prep, b, true);
                BookingCore.checkExpectedTotal(expectedTotal, price);
                out[0] = BookingCore.insertPaid(db, cfg.dataKey(), id, user, prep, b, price);
                out[2] = price.total().value();
                if (price.total().value() > 0) out[1] = money.charge(db, user, method, id, price.total().value(), "full");
            });
        } catch (org.springframework.transaction.TransactionException e) {
            // Charged but not saved: give the money back before reporting the failure.
            if (out[1] instanceof BookingMoney.Charged c) money.refundOrAlert(c.provider(), c.paymentId(), (Long) out[2]);
            throw e;
        }
        afterBookingCreated(id, (String) out[0]);
        return id;
    }

    /** Partner offers and staff alert once a paid booking exists. rust: booking_core.rs::after_booking_created. */
    void afterBookingCreated(UUID id, String number) { BookingCore.afterBookingCreated(notify, id, number); }

    /**
     * A consultation request: status 0, no price, no payment, no seat (only a full wished slot is refused). Opens the
     * customer's chat with the request card and tells staff. At most max_open_quote_requests open per customer.
     */
    UUID create(UUID user, BookingBody b, Prepared prep) {
        // Anything needing its own pool connection is read before the locks are taken.
        Ask ask = ask(b, prep);
        long limit = SettingsRegistry.getInt(db, cfg, "max_open_quote_requests");
        Map<String, Object> notes = new TreeMap<>(prep.notes());
        String code = Safety.takeEntry(notes);
        String accessCode = code == null ? null : Crypto.encrypt(cfg.dataKey(), Crypto.Aad.ACCESS_CODE, code);
        UUID id = RequestId.uuidV7();
        Object[] made = tx.execute(s -> {
            // Per-customer lock first: two concurrent requests cannot both pass the open-request count.
            Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext($1))", "quote-user:" + user).query(String.class).optional();
            long open = Sql.on(db, "SELECT count(*) FROM bookings WHERE user_id = $1 AND status = 0", user).query(Long.class).single();
            if (!(open < limit)) throw ApiError.conflict("too_many_open_requests");
            BookingCore.lockSlot(db, b.visitDate(), b.startHour(), null);
            String number = BookingCore.nextNumber(db);
            Object answers = ask.answers() == null ? null : SerdeJson.parse(Serde.MAPPER.writeValueAsString(ask.answers()));
            Sql.on(db, """
                    INSERT INTO bookings (id, number, user_id, service_code, unit_index, unit_counts, address, district_code, visit_date, start_hour, minutes, status,
                               answers, estimate, visit_notes, access_code_enc, household, peak_surcharge)
                             VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,0,$12,$13,$14,$15,$16,$17)""",
                    id, number, user, prep.service().code(), b.unitIndex() == null ? null : (short) (long) b.unitIndex(), ask.unitCounts(),
                    Sql.jsonb(prep.snapshot()), prep.districtCode(), b.visitDate(), (short) b.startHour(), ask.minutes(), Sql.jsonb(answers),
                    ask.estimate(), Sql.jsonb(notes), accessCode, Sql.jsonb(prep.household()), ask.peak()).update();
            UUID thread = ChatRoutes.bookingThread(db, "customer", user, id, prep.service().code());
            ChatRoutes.MessageRow sys = ChatRoutes.insertMessage(db, thread, "system", null, "system", Json.obj("code", "consultation_received"));
            List<Object> counts = ask.unitCounts() == null ? null : java.util.stream.IntStream.range(0, ask.unitCounts().length)
                    .mapToObj(i -> (Object) (long) ask.unitCounts()[i]).toList();
            ChatRoutes.MessageRow card = ChatRoutes.insertMessage(db, thread, "system", null, "card", Json.obj(
                    "booking_id", id.toString(), "service_code", prep.service().code(), "visit_date", b.visitDate().toString(),
                    "start_hour", (long) b.startHour(), "answers", answers, "estimate", ask.estimate(), "unit_index", b.unitIndex(), "counts", counts));
            return new Object[] {number, sys, card};
        });
        Util.bestEffort("broadcast", () -> chat.broadcastMessage((ChatRoutes.MessageRow) made[1]));
        Util.bestEffort("broadcast", () -> chat.broadcastMessage((ChatRoutes.MessageRow) made[2]));
        notify.notify(Recipient.STAFF, "booking.quote_requested", "상담 요청", (String) made[0], Json.obj("booking_id", id.toString()));
        return id;
    }

    /** A visit slot: the one staff give (date and hour together), else the requested one, checked against the visit hours. */
    public record Slot(LocalDate date, int hour) {}

    public Slot requestSlot(BookingRow b, LocalDate date, Integer hour, boolean consultFirst) {
        Slot slot;
        boolean given;
        if (date != null && hour != null) {
            slot = new Slot(date, hour);
            given = true;
        } else if (date == null && hour == null) {
            if (b.startHour() < 0 || b.startHour() > 255) throw ApiError.badRequest("invalid_slot");
            slot = new Slot(b.visitDate(), b.startHour());
            given = false;
        } else {
            throw ApiError.badRequest("invalid_slot");
        }
        // Always: a window that already started (a kept slot whose visit has begun) cannot take a payment.
        Schedule.checkDate(RustTime.todayKst(), slot.date());
        if (consultFirst || given) {
            long start = SettingsRegistry.getInt(db, cfg, "visit_hour_start");
            long end = SettingsRegistry.getInt(db, cfg, "visit_hour_end");
            if (slot.hour() < start || slot.hour() > end) throw ApiError.badRequest("invalid_slot");
        }
        return slot;
    }

    /**
     * POST /bookings/{id}/coupon: puts one of the customer's coupons on an open payment request (or takes it off). The
     * amount due becomes the price less the coupon (never below 0).
     */
    public BookingRow applyCoupon(UUID user, UUID id, UUID couponId) {
        BookingRow.owned(db, user, id);
        tx.executeWithoutResult(s -> {
            // One coupon change per customer at a time: two requests swapping coupons cannot deadlock on each other's rows.
            Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext($1))", "coupon-user:" + user).query(String.class).optional();
            record Row(short status, Long price, Long due, long discount, Instant payDue, String serviceCode, Short percent) {}
            Row r = Sql.on(db, "SELECT status, final_price, deposit, discount, pay_due_at, service_code, deposit_percent FROM bookings WHERE id = $1 FOR UPDATE", id)
                    .query((rs, n) -> new Row(rs.getShort(1), BookingRow.int8(rs, 2), BookingRow.int8(rs, 3), rs.getLong(4), BookingRow.ts(rs, 5), rs.getString(6),
                            BookingRow.short2(rs, 7)))
                    .single();
            if (r.status() != BookingStatus.CONSULTATION.asI16()) throw ApiError.conflict("already_confirmed");
            if (r.price() == null || r.due() == null) throw ApiError.conflict("quote_not_sent");
            if (r.payDue() != null && !r.payDue().isAfter(Instant.now())) throw ApiError.conflict("payment_request_expired");
            // A quote paid in two parts (deposit, then balance) takes no coupon, unless it was sent with deposit_mode percent.
            if (r.percent() == null && r.due() + r.discount() < r.price()) throw ApiError.conflict("coupon_not_allowed");
            Sql.on(db, "UPDATE coupons SET used_booking_id = NULL WHERE used_booking_id = $1", id).update();
            long discount = 0;
            if (couponId != null) {
                Coupon coupon = BookingCore.loadCoupon(db, user, couponId, true);
                discount = coupon.discountFor(new Won(r.price()), r.serviceCode(), Instant.now()).value();
                Sql.on(db, "UPDATE coupons SET used_booking_id = $2 WHERE id = $1", couponId, id).update();
            }
            long due = r.percent() == null ? r.price() - discount : depositAfterCoupon(r.price(), r.percent(), discount);
            Sql.on(db, "UPDATE bookings SET coupon_id = $2, discount = $3, deposit = $4, updated_at = now() WHERE id = $1", id, couponId, discount, due).update();
        });
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", id.toString()));
        return BookingRow.load(db, id);
    }

    /** Chat line, rewards and the review request once a visit is completed by staff or by the next-day pass. */
    public void finishVisit(BookingRow b) {
        Util.bestEffort("referral", () -> GrowthRoutes.rewardInOwnTx(db, tx, b.id()));
        if (b.threadId() != null) Util.bestEffort("chat", () -> chat.postSystem(b.threadId(), "job_completed", new TreeMap<>()));
        notify.notify(Recipient.user(b.userId()), "booking.completed", "청소가 끝났어요", "어떠셨나요? 후기를 남겨 주세요",
                Json.obj("booking_id", b.id().toString(), "status", (long) BookingStatus.COMPLETED.asI16()));
        BookingCore.requestBalance(notify, chat, b);
        notify.send(Recipient.STAFF, "booking.updated", Json.obj("booking_id", b.id().toString()));
    }

    /** Cancels each booking the way a staff cancel does, with {@code why} as the chat line. A booking changed since it was picked is skipped. */
    int cancelEach(List<UUID> ids, Bookings.SystemCancel why) {
        int done = 0;
        for (UUID id : ids) {
            try {
                BookingRow b = BookingRow.load(db, id);
                bookings.applyCancelAs(b, null, Actor.SYSTEM, why);
                done++;
                LOG.info("booking cancelled by the system booking_id={} reason={}", id, why.code());
                // A priced request held a seat: offer it to the waitlist like a customer cancel does.
                if (b.finalPrice() != null) Util.bestEffort("waitlist offer", () -> waitlist.offerForSlot(b.visitDate(), b.startHour()));
            } catch (ApiError e) {
                if (e.status() != 409) LOG.warn("system cancel failed; next pass retries booking_id={} error={} reason={}", id, e.code(), why.code());
            } catch (RuntimeException e) {
                LOG.warn("system cancel failed; next pass retries booking_id={} error={} reason={}", id, e.toString(), why.code());
            }
        }
        return done;
    }

    /** Imported and not-yet-cut-over bookings stay with staff: no rule cancels, closes or completes them. */
    private static final String AUTOMATED = Automation.allowed("bookings");

    /**
     * Lapsed for cancel: the deadline has passed, or (V1 rows only) the visit has started. A pre-V1 row whose visit has
     * started is left to its deadline, which 9003 clears when that visit is already past.
     */
    private static final String CANCEL_DUE = "(COALESCE(pay_due_at <= now(), FALSE) OR (NOT pre_v1 AND " + Util.VISIT_START + " <= now()))";

    /**
     * Unpaid payment requests past pay_due_at (or, on V1 rows, their visit start): cancelled, coupon given back, seat
     * freed. Pre-V1 rows (pre_v1, migration 9003) are cancelled by their deadline only.
     */
    public int expirePaymentRequests() {
        long hours = requestHours();
        if (hours > Integer.MAX_VALUE) throw ApiError.internal("payment_request_hours out of range", null);
        // A V1 price sent without a deadline (by an older release during a rollback) gets one now, instead of staying
        // payable and holding its seat forever. A pre-V1 request whose visit is past keeps no deadline (9003).
        Sql.on(db, "UPDATE bookings SET pay_due_at = LEAST(now() + make_interval(hours => $1), " + Util.VISIT_START + ")"
                + " WHERE status = 0 AND final_price IS NOT NULL AND pay_due_at IS NULL AND (NOT pre_v1 OR " + Util.VISIT_START + " > now()) AND " + AUTOMATED,
                (int) hours).update();
        String lapsed = "final_price IS NOT NULL AND " + CANCEL_DUE + " AND " + AUTOMATED;
        List<UUID> ids = Sql.on(db, "SELECT id FROM bookings WHERE status = 0 AND " + lapsed + " ORDER BY pay_due_at LIMIT $1", (long) BATCH)
                .query(UUID.class).list();
        return cancelEach(ids, new Bookings.SystemCancel("pay_request_expired", Json.obj("hours", hours), lapsed));
    }

    /** V1 requests staff never priced, once their wished date has passed (from the next KST day): closed. */
    public int closeStaleRequests() {
        String stale = "final_price IS NULL AND NOT pre_v1 AND visit_date < " + Util.KST_TODAY + " AND " + AUTOMATED;
        List<UUID> ids = Sql.on(db, "SELECT id FROM bookings WHERE status = 0 AND " + stale + " ORDER BY visit_date LIMIT $1", (long) BATCH).query(UUID.class).list();
        return cancelEach(ids, new Bookings.SystemCancel("request_expired", new TreeMap<>(), stale));
    }

    /**
     * Paid visits with no partner, from the day after the visit date: completed (owner setting auto_complete_visits).
     * Only bookings paid through a payment request (pay_due_at set) and paid in full qualify, or sent with deposit_mode
     * percent (their 잔금 request goes out on completion): older bookings, and an older deposit-only quote, stay with staff.
     */
    public int autoCompleteVisits() {
        if (!SettingsRegistry.getFlag(db, cfg, "auto_complete_visits")) return 0;
        String due = "status IN (1, 2) AND pro_id IS NULL AND pay_due_at IS NOT NULL AND visit_date < " + Util.KST_TODAY
                + " AND (balance_paid OR paid_amount + discount >= final_price OR deposit_percent IS NOT NULL) AND " + AUTOMATED;
        List<UUID> ids = Sql.on(db, "SELECT id FROM bookings WHERE " + due + " ORDER BY visit_date LIMIT $1", (long) BATCH).query(UUID.class).list();
        int done = 0;
        for (UUID id : ids) {
            Boolean moved = tx.execute(s -> {
                var from = Sql.on(db, "SELECT status FROM bookings WHERE id = $1 AND " + due + " FOR UPDATE", id).query(Short.class).optional();
                if (from.isEmpty()) return false;
                Sql.on(db, "UPDATE bookings SET status = 3, completed_at = now(), updated_at = now() WHERE id = $1", id).update();
                Ops.audit(db, "system", null, "booking.status", id.toString(), Json.obj("from", (long) from.get(), "to", 3L, "auto", true));
                return true;
            });
            if (!Boolean.TRUE.equals(moved)) continue;
            done++;
            LOG.info("visit completed the day after booking_id={}", id);
            finishVisit(BookingRow.load(db, id));
        }
        return done;
    }

    /** One pass of every rule. Each rule's failure is logged and does not stop the others. */
    public long pass() {
        long done = 0;
        String[] rules = {"expire", "close", "complete"};
        for (String rule : rules) {
            try {
                done += switch (rule) {
                    case "expire" -> expirePaymentRequests();
                    case "close" -> closeStaleRequests();
                    default -> autoCompleteVisits();
                };
            } catch (RuntimeException e) {
                LOG.warn("booking lifecycle rule failed; next pass retries rule={} error={}", rule, e.toString());
            }
        }
        return done;
    }

    static OffsetDateTime utc(Instant t) { return BookingCore.utc(t); }
}
