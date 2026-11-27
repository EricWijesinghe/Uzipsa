package malkkeum.api.jobs;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.RequestId;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Payments;
import malkkeum.api.integrations.Payments.PaymentInfo;
import malkkeum.api.integrations.Payments.ProviderError;
import malkkeum.api.integrations.Payments.SavedCard;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Notify.Recipient;
import malkkeum.api.routes.BookingCore;
import malkkeum.api.routes.RefundQueue;
import malkkeum.domain.DomainError;
import malkkeum.domain.Won;
import malkkeum.domain.pricing.Pricing;
import malkkeum.domain.schedule.Schedule;
import malkkeum.domain.subscription.Subscription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Subscription engine, one pass every five minutes: plans visits up to the horizon (preferred window first, then any
 * free one); charges each planned visit due tomorrow (booking and charge in one transaction, so a declined card leaves
 * no booking); retries a failed charge after RETRY_AFTER_HOURS and pauses after PAUSE_AFTER_FAILURES; marks visits whose
 * day came without a charge missed. rust: routes/subscription_engine.rs, plus bookings.rs::saved_card,
 * schedule.rs::{clash, lock_schedule} and partner_jobs.rs::VISIBLE.
 */
@Component
public class SubscriptionEngine {
    private static final Logger LOG = LoggerFactory.getLogger(SubscriptionEngine.class);
    public static final String JOB = "subscription_engine";
    static final long PASS_MINUTES = 5;
    public static final long EVERY_SECS = PASS_MINUTES * 60;
    static final long DUE_BATCH = 200;
    /** What a dev lookup reports as captured for its mock ids; the gateway reports the real amount. */
    static final long DEV_LOOKUP_TOTAL = 1;
    private static final long KST_HOURS = 9;
    private static final int SLOT_MINUTES = 60;
    private static final int U8_MAX = 255;
    static final String VISIBLE = """
            p.status = 'verified'
                AND b.service_code = ANY(pp.services) AND b.district_code = ANY(pp.districts)
                AND (EXTRACT(ISODOW FROM b.visit_date)::int - 1)::smallint = ANY(pp.weekdays)
                AND (CASE WHEN b.start_hour < 12 THEN 'morning' ELSE 'afternoon' END) = ANY(pp.day_parts)
                AND NOT (b.visit_date = ANY(pp.days_off))""";

    public record PassReport(long planned, long booked, long failed, long missed) {}

    record Due(UUID visitId, UUID subId, UUID userId, LocalDate visitDate, int startHour) {}

    record SubRow(UUID userId, String serviceCode, Short unitIndex, Short[] unitCounts, UUID addressId, UUID paymentMethodId, UUID preferredProId,
            short discountPercent) {}

    /** Why a charge did not book. Declines and blocked attempts both retry; only a decline is a card problem. */
    sealed interface Failure {
        record Declined(String code) implements Failure {}
        /** The slot was full before the card was charged: retried, never pauses. */
        record Full() implements Failure {}
        /** The slot filled after the charge went through: refunded, then retried like Full. */
        record FullRefunded() implements Failure {}
        /** The gateway captured another amount than today's price: refunded and retried. */
        record Repriced() implements Failure {}
        record Blocked() implements Failure {}
        /** CANCELLED for a charge the engine refunded itself after its booking step failed: retried without a notice. */
        record Refunded() implements Failure {}
    }

    /** Only a decline or a refused booking counts toward the pause. */
    static boolean counts(Failure f) { return f instanceof Failure.Declined || f instanceof Failure.Blocked; }

    /** The customer notice as (kind, title, body); null for the engine's own refund. */
    static String[] notice(Failure f) {
        return switch (f) {
            case Failure.Declined d -> new String[] {"subscription.payment_failed", "정기 청소 결제가 실패했어요", "카드 정보를 확인해 주세요"};
            case Failure.Full x -> new String[] {"subscription.slot_full", "정기 청소 시간이 가득 찼어요", "빈자리가 생기면 다시 예약을 시도할게요"};
            case Failure.FullRefunded x -> new String[] {"subscription.slot_full_refunded", "정기 청소 시간이 가득 찼어요",
                    "결제된 금액은 환불해 드려요. 빈자리가 생기면 다시 예약을 시도할게요"};
            case Failure.Repriced x -> new String[] {"subscription.price_changed", "정기 청소 금액이 바뀌었어요", "먼저 결제된 금액은 환불해 드려요"};
            case Failure.Blocked x -> new String[] {"subscription.visit_blocked", "정기 청소 예약을 진행하지 못했어요", "주소와 결제 수단을 확인해 주세요"};
            case Failure.Refunded x -> null;
        };
    }

    /** Booked(id), Failed(failure), Pending (outcome unknown; checked next pass) or Skipped (state changed meanwhile). */
    record Attempt(String kind, UUID booking, Failure failure) {
        static Attempt booked(UUID id) { return new Attempt("booked", id, null); }
        static Attempt failed(Failure f) { return new Attempt("failed", null, f); }
        static final Attempt PENDING = new Attempt("pending", null, null);
        static final Attempt SKIPPED = new Attempt("skipped", null, null);
    }

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Payments payments;
    private final RefundQueue refunds;

    public SubscriptionEngine(JdbcClient db, TransactionTemplate tx, Payments payments, RefundQueue refunds) {
        this.db = db;
        this.tx = tx;
        this.payments = payments;
        this.refunds = refunds;
    }

    /** One full pass. Each step logs its own errors so a bad row cannot stop the others. */
    public PassReport pass() { return passAt(Instant.now()); }

    /** {@link #pass} with the clock that schedules retries passed in. */
    public PassReport passAt(Instant now) {
        long planned = plan();
        long[] charged = chargeDue(now);
        long missed = expire();
        return new PassReport(planned, charged[0], charged[1], missed);
    }

    private long plan() {
        long added = 0;
        for (UUID sub : db.sql("SELECT id FROM subscriptions WHERE status = 'active'").query(UUID.class).list()) {
            try {
                added += planSubscription(sub);
            } catch (RuntimeException e) {
                LOG.warn("planning a subscription failed subscription={}: {}", sub, e.toString());
            }
        }
        return added;
    }

    /** Plans one active subscription's visits inside the horizon. Used on create and on every pass. */
    public long planSubscription(UUID sub) {
        record Row(short weeks, LocalDate anchor, short hour, UUID user) {}
        Optional<Row> row = Sql.on(db, "SELECT cadence_weeks, anchor_date, start_hour, user_id FROM subscriptions WHERE id = $1 AND status = 'active'", sub)
                .query((rs, n) -> new Row(rs.getShort(1), rs.getObject(2, LocalDate.class), rs.getShort(3), rs.getObject(4, UUID.class))).optional();
        if (row.isEmpty()) return 0;
        Subscription.Cadence cadence = Subscription.Cadence.fromWeeks(row.get().weeks());
        LocalDate today = RustTime.todayKst();
        long added = 0;
        for (LocalDate date : Subscription.visitDates(row.get().anchor(), cadence, today.plusDays(1), today.plusDays(Subscription.HORIZON_DAYS))) {
            if (planVisit(sub, row.get().user(), date, row.get().hour() & U8_MAX)) added++;
        }
        return added;
    }

    /** Adds one planned visit; only a newly added visit is announced. */
    private boolean planVisit(UUID sub, UUID user, LocalDate date, int preferred) {
        Integer[] placed = new Integer[1];
        Integer inserted = tx.execute(s -> {
            placed[0] = freeHour(date, preferred);
            return Sql.on(db,
                    "INSERT INTO subscription_visits (subscription_id, visit_date, start_hour) VALUES ($1, $2, $3) ON CONFLICT (subscription_id, visit_date) DO NOTHING",
                    sub, date, (short) (placed[0] == null ? preferred : placed[0])).update();
        });
        boolean added = inserted != null && inserted == 1;
        if (added) announcePlacement(user, sub, date, preferred, placed[0]);
        return added;
    }

    private void announcePlacement(UUID user, UUID sub, LocalDate date, int preferred, Integer placed) {
        Map<String, Object> data = Json.obj("subscription_id", sub.toString(), "visit_date", date.toString());
        if (placed != null && placed != preferred) {
            Map<String, Object> moved = Json.obj("subscription_id", sub.toString(), "visit_date", date.toString(), "start_hour", (long) placed);
            Notify.notify(db, Recipient.user(user), "subscription.visit_moved", "정기 청소 시간이 바뀌었어요", "요청하신 시간이 가득 차 가까운 시간으로 옮겼어요", moved);
        } else if (placed == null) {
            Notify.notify(db, Recipient.user(user), "subscription.visit_unplaced", "정기 청소 시간을 잡지 못했어요", "고객센터로 문의해 주세요", data);
            Notify.notify(db, Recipient.STAFF, "subscription.capacity_full", "정기 청소 정원이 가득 찼어요", "배정 시간을 확인해 주세요", data);
        }
    }

    /** The customer's window when it has room, else the first standard window that does; null when every window is full. */
    private Integer freeHour(LocalDate date, int preferred) {
        List<Integer> order = Stream.concat(Stream.of(preferred), Schedule.STANDARD_SLOTS.stream().filter(h -> h != preferred)).toList();
        for (int hour : order) {
            if (BookingCore.hasSeat(BookingCore.lockAndCountSlot(db, date, hour, null))) return hour;
        }
        return null;
    }

    /** Charges every planned visit due tomorrow (KST) whose retry time has come. Returns {booked, failed}. */
    private long[] chargeDue(Instant now) {
        List<Due> due = Sql.on(db, """
                SELECT v.id AS visit_id, s.id AS sub_id, s.user_id, v.visit_date, v.start_hour
                         FROM subscription_visits v JOIN subscriptions s ON s.id = v.subscription_id
                         WHERE v.state = 'planned' AND s.status = 'active' AND v.visit_date = %s + 1
                           AND (v.retry_at IS NULL OR v.retry_at <= now())
                         ORDER BY v.start_hour, v.id LIMIT $1""".formatted(BookingCore.KST_TODAY), DUE_BATCH)
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class),
                        rs.getShort(5) & U8_MAX)).list();
        long booked = 0;
        long failed = 0;
        for (Due d : due) {
            Attempt a;
            try {
                a = chargeVisit(d);
            } catch (RuntimeException e) {
                LOG.warn("subscription charge errored; retried next pass visit={}: {}", d.visitId(), e.toString());
                continue;
            }
            if (a.kind().equals("booked")) {
                booked++;
            } else if (a.kind().equals("failed")) {
                failed++;
                try {
                    recordFailure(d, a.failure(), now);
                } catch (RuntimeException e) {
                    LOG.warn("recording a failed charge failed visit={}: {}", d.visitId(), e.toString());
                }
            }
        }
        return new long[] {booked, failed};
    }

    /** Whether an error is a booking-side refusal (retried as Blocked) rather than an internal or database error. */
    static boolean refusal(RuntimeException e) {
        if (e instanceof DomainError) return true;
        return e instanceof ApiError a && a.status() != 500;
    }

    private Attempt blocked(RuntimeException e) {
        if (!refusal(e)) throw e;
        LOG.warn("subscription visit blocked: {}", e.getMessage());
        return Attempt.failed(new Failure.Blocked());
    }

    /** Everything one charge needs, read once per attempt. */
    record Charge(Due d, SubRow sub, BookingCore.Prepared prep, BookingCore.BookingBody body, Pricing.PriceBreakdown price, SavedCard card) {
        String provider() { return card.billingProvider(); }
    }

    /** The gateway payment id for one try: stable per visit and attempt count, so a retry cannot charge twice. */
    static String chargeRef(UUID visit, int attempts) { return "subvisit-" + visit + "-" + attempts; }

    static String paymentRefFor(String stored, UUID visit, int attempts) { return stored != null ? stored : chargeRef(visit, attempts); }

    /** How a charge call ended: Paid(tx), Declined(code) or Unknown (checked again next pass). */
    record Settled(String kind, String value) {}

    static Settled settle(String paidTx, ProviderError err) {
        if (err == null) return new Settled("paid", paidTx);
        if (err.kind() == ProviderError.Kind.DECLINED) return new Settled("declined", err.detail());
        return new Settled("unknown", null);
    }

    /** What the gateway's answer for a stored id means: Book, Refund(paid), Declined(code) or Open. */
    record Verdict(String kind, long refund, String code) {}

    static Verdict verdict(String status, long paid, long expected) {
        return switch (status) {
            case "PAID" -> paid == expected ? new Verdict("book", 0, null) : new Verdict("refund", paid, null);
            case "FAILED", "CANCELLED" -> new Verdict("declined", 0, "payment_" + status.toLowerCase(java.util.Locale.ROOT));
            default -> new Verdict("open", 0, null);
        };
    }

    /** When to retry, or null when no pass is left before the window closes at KST midnight of the visit (one pass interval early). */
    static Instant nextTry(Instant now, long hours, LocalDate visit) {
        Instant last = visit.atStartOfDay().toInstant(ZoneOffset.UTC).minus(Duration.ofHours(KST_HOURS)).minus(Duration.ofMinutes(PASS_MINUTES));
        Instant at = now.plus(Duration.ofHours(hours));
        if (last.isBefore(at)) at = last;
        return at.isAfter(now) ? at : null;
    }

    private Attempt chargeVisit(Due d) {
        SubRow sub = Sql.on(db,
                "SELECT user_id, service_code, unit_index, unit_counts, address_id, payment_method_id, preferred_pro_id, discount_percent FROM subscriptions WHERE id = $1",
                d.subId()).query((rs, n) -> {
                    Object unit = rs.getObject(3);
                    java.sql.Array arr = rs.getArray(4);
                    Short[] counts = null;
                    if (arr != null) {
                        Object[] raw = (Object[]) arr.getArray();
                        counts = new Short[raw.length];
                        for (int i = 0; i < raw.length; i++) counts[i] = ((Number) raw[i]).shortValue();
                    }
                    return new SubRow(rs.getObject(1, UUID.class), rs.getString(2), unit == null ? null : ((Number) unit).shortValue(), counts,
                            rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class), rs.getShort(8));
                }).single();
        BookingCore.BookingBody body = new BookingCore.BookingBody(sub.serviceCode(), sub.unitIndex() == null ? null : sub.unitIndex() & 0xFFFF,
                BookingCore.countsFromRow(sub.unitCounts()), sub.addressId(), d.visitDate(), d.startHour());
        BookingCore.Prepared prep;
        try {
            prep = BookingCore.prepare(db, sub.userId(), body);
        } catch (RuntimeException e) {
            return blocked(e);
        }
        long peak = BookingCore.fixedPeakBps(db, body.visitDate(), body.startHour());
        Pricing.PriceBreakdown list = Pricing.priceBookingWith(prep.service(), body.unitIndex(), body.counts(), null, peak, Instant.now());
        // The visit discount applies after the multi-item discount, which list.total already holds.
        int pct = sub.discountPercent() >= 0 && sub.discountPercent() <= U8_MAX ? sub.discountPercent() : 0;
        Subscription.VisitPrice vp = Subscription.visitPrice(list.total().value(), pct);
        Pricing.PriceBreakdown price = new Pricing.PriceBreakdown(list.listPrice(), list.multiDiscount(), new Won(vp.discount()), new Won(vp.total()), list.minutes());
        Optional<SavedCard> card = savedCard(db, sub.userId(), sub.paymentMethodId());
        if (card.isEmpty()) return Attempt.failed(new Failure.Blocked());
        Charge c = new Charge(d, sub, prep, body, price, card.get());
        if (price.total().value() == 0) return finalizeCharge(c, c.provider(), null, null);
        // A stored id stays on the gateway it was sent to (NULL: sent before Toss, so PortOne), whatever the card is now.
        record Sent(int attempts, String stored, String sentTo) {}
        Sent sent = Sql.on(db, "SELECT charge_attempts, payment_ref, COALESCE(payment_provider, 'portone') FROM subscription_visits WHERE id = $1", d.visitId())
                .query((rs, n) -> new Sent(rs.getInt(1), rs.getString(2), rs.getString(3))).single();
        String pid = paymentRefFor(sent.stored(), d.visitId(), sent.attempts());
        if (sent.stored() != null) return reconcile(c, pid, sent.sentTo());
        if (!seatFree(d)) return Attempt.failed(new Failure.Full());
        if (!persistRef(d.visitId(), pid, c.provider())) return Attempt.SKIPPED;
        return chargeOnce(c, pid);
    }

    /** rust: bookings.rs::saved_card. A card on a retired gateway is a payment failure (the customer adds it again). */
    static Optional<SavedCard> savedCard(JdbcClient db, UUID user, UUID method) {
        record Row(String sealed, String gateway, String customerKey) {}
        Optional<Row> row = Sql.on(db, "SELECT billing_key, gateway, customer_key FROM payment_methods WHERE id = $1 AND user_id = $2 AND deleted_at IS NULL",
                method, user).query((rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3))).optional();
        if (row.isEmpty()) return Optional.empty();
        String gw = Payments.parseGateway(row.get().gateway()).orElseThrow(() -> ApiError.paymentFailed("saved_card_gateway_retired"));
        return Optional.of(new SavedCard(gw, row.get().sealed(), row.get().customerKey()));
    }

    /** Whether the slot still has a seat, checked before the card so a full slot is never charged and refunded. */
    private boolean seatFree(Due d) {
        return Boolean.TRUE.equals(tx.execute(s -> BookingCore.hasSeat(BookingCore.lockAndCountSlot(db, d.visitDate(), d.startHour(), d.visitId()))));
    }

    /** Whether {@code pid} is a charge the engine itself queued a refund for. */
    private boolean refundedByUs(String provider, String pid) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM refund_queue WHERE provider = $2 AND tx_id = $1)", pid, provider).query(Boolean.class).single();
    }

    /** Saves the payment id and its gateway in its own commit before the gateway is called. */
    private boolean persistRef(UUID visit, String pid, String provider) {
        return Sql.on(db, """
                UPDATE subscription_visits SET payment_ref = $2, payment_provider = $3, updated_at = now()
                         WHERE id = $1 AND state = 'planned' AND payment_ref IS NULL""", visit, pid, provider).update() == 1;
    }

    /** An earlier pass already sent {@code pid} to {@code sentTo}: ask that gateway instead of charging again. */
    private Attempt reconcile(Charge c, String pid, String sentTo) {
        long total = c.price().total().value();
        PaymentInfo info;
        try {
            info = lookup(c.d().visitId(), sentTo, pid, total);
        } catch (ProviderError e) {
            if (e.kind() != ProviderError.Kind.NOT_FOUND) {
                LOG.warn("subscription payment lookup failed; checked again next pass payment={}: {}", pid, e.getMessage());
                return Attempt.PENDING;
            }
            // The card moved to another gateway (or the id went to retired PortOne): drop the id; the next pass charges a fresh one.
            if (!sentTo.equals(c.provider())) {
                Sql.on(db, """
                        UPDATE subscription_visits SET payment_ref = NULL, payment_provider = NULL, charge_attempts = charge_attempts + 1, updated_at = now()
                                 WHERE id = $1 AND payment_ref = $2""", c.d().visitId(), pid).update();
                return Attempt.PENDING;
            }
            // The gateway has no record of this id: nothing was charged, so sending it again is safe once a seat is free.
            if (!seatFree(c.d())) return Attempt.failed(new Failure.Full());
            return chargeOnce(c, pid);
        }
        Verdict v = verdict(info.status(), info.total(), total);
        return switch (v.kind()) {
            case "book" -> finalizeCharge(c, sentTo, pid, pid);
            case "refund" -> {
                // Captured at another price: give the money back; the next try charges today's price under a new id.
                refunds.refundOrAlert(sentTo, pid, v.refund());
                yield Attempt.failed(new Failure.Repriced());
            }
            case "declined" -> info.status().equals("CANCELLED") && refundedByUs(sentTo, pid) ? Attempt.failed(new Failure.Refunded())
                    : Attempt.failed(new Failure.Declined(v.code()));
            default -> {
                LOG.warn("subscription payment not settled; checked again next pass status={} payment={}", info.status(), pid);
                yield Attempt.PENDING;
            }
        };
    }

    /** Asks the gateway the charge was sent to; one sent to retired PortOne opens a staff case and answers as not found. */
    private PaymentInfo lookup(UUID visit, String sentTo, String pid, long devTotal) {
        if (!Payments.retiredGateway(sentTo)) return payments.payment(sentTo, pid, devTotal);
        String summary = "정기 청소 방문 " + visit + "의 결제 " + pid
                + "는 PortOne(이전 결제대행사)으로 요청되어 확인할 수 없습니다. PortOne 관리자 콘솔에서 결제 여부를 확인하고, 결제되었다면 직접 환불해 주세요. A subscription charge sent to PortOne cannot be checked here: look it up in the PortOne console and refund it there if it was paid.";
        RefundQueue.flagRetiredGateway(db, null, summary);
        throw ProviderError.notFound();
    }

    private Attempt chargeOnce(Charge c, String pid) {
        String txId = null;
        ProviderError err = null;
        try {
            txId = payments.chargeBilling(c.card(), c.price().total().value(), pid, "정기 청소", c.d().userId());
        } catch (ProviderError e) {
            err = e;
        }
        Settled s = settle(txId, err);
        return switch (s.kind()) {
            case "paid" -> finalizeCharge(c, c.provider(), pid, s.value());
            case "declined" -> Attempt.failed(new Failure.Declined(s.value()));
            default -> {
                LOG.warn("subscription charge unconfirmed; checked again next pass payment={}", pid);
                yield Attempt.PENDING;
            }
        };
    }

    /** Books the visit once the money is settled at {@code provider}; any outcome other than a booking refunds a charge. */
    private Attempt finalizeCharge(Charge c, String provider, String pid, String txId) {
        Attempt outcome;
        try {
            outcome = bookVisit(c, provider, pid, txId);
        } catch (RuntimeException e) {
            if (txId != null) refunds.refundOrAlert(provider, txId, c.price().total().value());
            throw e;
        }
        if (txId == null || outcome.kind().equals("booked")) return outcome;
        refunds.refundOrAlert(provider, txId, c.price().total().value());
        // The customer saw the charge, so a full slot now says the money comes back.
        return outcome.failure() instanceof Failure.Full ? Attempt.failed(new Failure.FullRefunded()) : outcome;
    }

    /** One transaction: lock the subscription, take the slot, insert the paid booking and its payment, then commit. */
    private Attempt bookVisit(Charge c, String provider, String pid, String txId) {
        UUID id = RequestId.uuidV7();
        String[] number = new String[1];
        Attempt a = tx.execute(s -> {
            Optional<String[]> live = Sql.on(db, """
                    SELECT s.status, v.state FROM subscription_visits v JOIN subscriptions s ON s.id = v.subscription_id
                             WHERE v.id = $1 FOR UPDATE OF s, v""", c.d().visitId()).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).optional();
            if (live.isEmpty() || !live.get()[0].equals("active") || !live.get()[1].equals("planned")) return Attempt.SKIPPED;
            try {
                BookingCore.lockSlot(db, c.d().visitDate(), c.d().startHour(), c.d().visitId());
            } catch (DomainError e) {
                if (e.kind() == DomainError.Kind.SLOT_FULL) return Attempt.failed(new Failure.Full());
                return blocked(e);
            } catch (ApiError e) {
                return blocked(e);
            }
            number[0] = BookingCore.insertPaid(db, id, c.d().userId(), c.prep(), c.body(), c.price());
            if (txId != null) BookingCore.recordPayment(db, id, c.price().total().value(), "full", provider, txId, pid);
            commitBooking(id, c.d(), c.sub());
            return Attempt.booked(id);
        });
        if (a != null && a.kind().equals("booked")) {
            Notify.notify(db, Recipient.STAFF, "booking.created", "새 예약", number[0], Json.obj("booking_id", id.toString()));
        }
        return a;
    }

    /** Links the booking to the subscription, pins the preferred partner when free, and marks the visit booked. */
    private void commitBooking(UUID id, Due d, SubRow sub) {
        Sql.on(db, "UPDATE bookings SET subscription_id = $2 WHERE id = $1", id, d.subId()).update();
        if (sub.preferredProId() != null) {
            UUID pro = sub.preferredProId();
            Sql.on(db, "SELECT pg_advisory_xact_lock(hashtextextended($1, 0))", pro.toString()).query((rs, n) -> 0).list();
            if (proFreeFor(id, pro)) {
                Sql.on(db, """
                        UPDATE bookings SET pro_id = $2, status = 2, accepted_at = now(), updated_at = now(),
                                   assignee_id = (SELECT id FROM team_members WHERE pro_id = $2 AND role = 'owner')
                                 WHERE id = $1""", id, pro).update();
            }
        }
        Sql.on(db, "UPDATE subscription_visits SET state = 'booked', booking_id = $2, charge_attempts = charge_attempts + 1, retry_at = NULL, payment_ref = NULL, payment_provider = NULL, updated_at = now() WHERE id = $1",
                d.visitId(), id).update();
        Sql.on(db, "UPDATE subscriptions SET consecutive_failures = 0, updated_at = now() WHERE id = $1", d.subId()).update();
    }

    /** SQL: booking o clashes with the booking aliased {@code cand}. rust: schedule.rs::clash. */
    static String clash(String cand) {
        return ("o.id <> %1$s.id AND o.visit_date = %1$s.visit_date AND o.status >= 0\n"
                + "           AND o.start_hour * 60 < %1$s.start_hour * 60 + COALESCE(%1$s.minutes, %2$d)\n"
                + "           AND %1$s.start_hour * 60 < o.start_hour * 60 + COALESCE(o.minutes, %2$d)").formatted(cand, SLOT_MINUTES);
    }

    /** Whether the preferred partner may take this booking: verified, prefs match, no live job overlapping its window. */
    private boolean proFreeFor(UUID booking, UUID pro) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM bookings b, pros p JOIN partner_prefs pp ON pp.pro_id = p.id\n"
                + "           WHERE b.id = $1 AND p.id = $2 AND " + VISIBLE + "\n"
                + "             AND NOT EXISTS (SELECT 1 FROM bookings o WHERE o.pro_id = p.id AND " + clash("b") + "))", booking, pro).query(Boolean.class).single();
    }

    /** Counts a failed attempt, schedules the retry, pauses after repeated failures, and tells the customer. */
    private void recordFailure(Due d, Failure failure, Instant now) {
        int failures = Sql.on(db, "UPDATE subscriptions SET consecutive_failures = consecutive_failures + $2, updated_at = now() WHERE id = $1 RETURNING consecutive_failures",
                d.subId(), counts(failure) ? 1 : 0).query(Integer.class).single();
        Subscription.Retry retry = Subscription.afterFailure(failures < 0 ? Long.MAX_VALUE : failures);
        boolean pause = retry instanceof Subscription.Retry.Pause;
        Instant due = retry instanceof Subscription.Retry.After after ? nextTry(now, after.hours(), d.visitDate()) : null;
        boolean lost = !pause && due == null;
        Sql.on(db, """
                UPDATE subscription_visits SET charge_attempts = charge_attempts + 1, payment_ref = NULL, payment_provider = NULL, retry_at = $2,
                           state = CASE WHEN $3 AND state = 'planned' THEN 'missed' ELSE state END, updated_at = now()
                         WHERE id = $1""", d.visitId(), due == null ? null : OffsetDateTime.ofInstant(due, ZoneOffset.UTC), lost).update();
        if (pause) pause(d, failure);
        Map<String, Object> data = Json.obj("subscription_id", d.subId().toString(), "visit_date", d.visitDate().toString());
        String[] n = notice(failure);
        // A full slot is retried at the same slot: the customer hears it once per visit, not on every retry.
        if (n != null && !(failure instanceof Failure.Full && alreadyTold(d.userId(), n[0], data))) {
            Notify.notify(db, Recipient.user(d.userId()), n[0], n[1], n[2], data);
        }
        if (lost) announceMissed(d.userId());
    }

    private boolean alreadyTold(UUID user, String kind, Object data) {
        return Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM notifications WHERE owner_id = $1 AND kind = $2 AND data->'data' = $3)
                             OR EXISTS (SELECT 1 FROM notification_outbox WHERE owner_id = $1 AND kind = $2 AND data = $3)""", user, kind, Sql.jsonb(data))
                .query(Boolean.class).single();
    }

    private void pause(Due d, Failure failure) {
        String reason = failure instanceof Failure.Declined ? "payment" : "booking";
        int paused = Sql.on(db, "UPDATE subscriptions SET status = 'paused', paused_reason = $2, updated_at = now() WHERE id = $1 AND status = 'active'",
                d.subId(), reason).update();
        if (paused == 1) {
            Notify.notify(db, Recipient.user(d.userId()), "subscription.paused", "정기 청소가 일시 정지됐어요", "결제 수단을 확인한 뒤 재개해 주세요",
                    Json.obj("subscription_id", d.subId().toString()));
        }
    }

    private void announceMissed(UUID user) {
        Notify.notify(db, Recipient.user(user), "subscription.visit_missed", "이번 정기 청소를 잡지 못했어요", "고객센터로 문의해 주세요", Map.of());
    }

    /** Planned visits whose day has arrived without a charge become missed; open charges are settled first. */
    private long expire() {
        settleOpenCharges();
        List<UUID> missed = db.sql("""
                UPDATE subscription_visits v SET state = 'missed', updated_at = now() FROM subscriptions s
                         WHERE s.id = v.subscription_id AND v.state = 'planned' AND v.visit_date <= %s AND v.payment_ref IS NULL
                         RETURNING s.user_id""".formatted(BookingCore.KST_TODAY)).query(UUID.class).list();
        for (UUID user : missed) announceMissed(user);
        return missed.size();
    }

    /** Visits still holding a charge id that will not be booked: a capture is refunded, a failure or unknown id clears it, open waits. */
    private void settleOpenCharges() {
        record Open(UUID visit, String pid, String provider) {}
        List<Open> open = db.sql("""
                SELECT v.id, v.payment_ref, COALESCE(v.payment_provider, 'portone') FROM subscription_visits v
                         WHERE v.payment_ref IS NOT NULL AND v.state <> 'booked' AND (v.state <> 'planned' OR v.visit_date <= %s)""".formatted(BookingCore.KST_TODAY))
                .query((rs, n) -> new Open(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))).list();
        for (Open o : open) {
            boolean done;
            try {
                // The visit does not store its price; the refund takes what the gateway says it captured.
                PaymentInfo info = lookup(o.visit(), o.provider(), o.pid(), DEV_LOOKUP_TOTAL);
                Verdict v = verdict(info.status(), info.total(), info.total());
                done = switch (v.kind()) {
                    case "book", "refund" -> {
                        refunds.refundOrAlert(o.provider(), o.pid(), info.total());
                        yield true;
                    }
                    case "declined" -> true;
                    default -> false;
                };
            } catch (ProviderError e) {
                if (e.kind() == ProviderError.Kind.NOT_FOUND) {
                    done = true;
                } else {
                    LOG.warn("open subscription payment lookup failed; checked again next pass payment={}: {}", o.pid(), e.getMessage());
                    done = false;
                }
            }
            if (done) {
                Sql.on(db, "UPDATE subscription_visits SET payment_ref = NULL, payment_provider = NULL, updated_at = now() WHERE id = $1 AND payment_ref = $2",
                        o.visit(), o.pid()).update();
            }
        }
    }
}
