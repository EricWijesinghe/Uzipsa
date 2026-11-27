package malkkeum.api.routes;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.Refunds;
import malkkeum.api.core.Refunds.QueuedRefund;
import malkkeum.api.core.Refunds.Refund;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.DevPg.PaymentInfo;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.ProviderError;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.TossPayments;
import malkkeum.api.integrations.TossPayments.ProviderPayment;
import malkkeum.api.routes.CheckoutRoutes.CheckoutRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Checkout recovery and listing: the reconciler pass (unfinished checkouts and queued refunds), the daily Toss diff and
 * the customer and console checkout lists. Settlement itself lives in {@link CheckoutRoutes}. rust: routes/checkout_recon.rs.
 */
@Component
public class CheckoutRecon {
    private static final Logger LOG = LoggerFactory.getLogger(CheckoutRecon.class);
    static final long RECON_BATCH = 20;
    static final long RECON_COOLDOWN_SECS = 300;
    static final long RECON_MIN_AGE_SECS = 120;
    static final long RECON_MAX_AGE_HOURS = 24;
    /** The stale sweep stops at this age: older unfinished checkouts are left alone so the provider is not re-polled forever. */
    static final long RECON_STALE_MAX_DAYS = 30;
    static final long REFUND_BATCH = 20;
    /** Provider states that mean money was received for a payment (paid, or paid and later cancelled). */
    static final List<String> RECEIVED = List.of("PAID", "PARTIAL_CANCELLED", "CANCELLED");
    static final String DIFF_STATE_KEY = "payment_diff";
    /** The diff waits until this KST hour so webhooks and deposits for the closed day have landed. */
    static final int DIFF_SETTLE_HOUR_KST = 3;
    /** Both sides of the diff window are widened by this much. */
    static final long DIFF_GRACE_MINS = 60;
    static final List<String> STATUSES = List.of("pending", "awaiting_deposit", "paid", "refund_pending", "refunded", "expired", "failed", "cancelled");
    private static final DateTimeFormatter KST_WALL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final JdbcClient db;
    private final Config cfg;
    private final Providers providers;
    private final Refunds refunds;
    private final CheckoutRoutes checkouts;

    public CheckoutRecon(JdbcClient db, Config cfg, Providers providers, Refunds refunds, CheckoutRoutes checkouts) {
        this.db = db;
        this.cfg = cfg;
        this.providers = providers;
        this.refunds = refunds;
        this.checkouts = checkouts;
    }

    private static OffsetDateTime utc(Instant t) { return OffsetDateTime.ofInstant(t, ZoneOffset.UTC); }

    /**
     * One reconciler pass: retry due refunds, sweep pending checkouts older than a day to 'expired', then claim a batch of
     * recent unfinished checkouts and settle each against the provider. Returns how many refunds and checkouts were checked.
     */
    public int reconcilePass() {
        int refundsTried = drainRefunds();
        Instant now = Instant.now();
        Sql.on(db, """
                UPDATE checkouts SET status = 'expired' WHERE id IN (
                            SELECT id FROM checkouts WHERE status = 'pending' AND created_at < $1
                            LIMIT 200 FOR UPDATE SKIP LOCKED)""", utc(now.minus(Duration.ofHours(RECON_MAX_AGE_HOURS)))).update();
        // Claim: the stamp is the lease. SKIP LOCKED keeps two replicas off the same rows.
        List<CheckoutRow> claimed = Sql.on(db, """
                UPDATE checkouts SET reconciled_at = now() WHERE id IN (
                            SELECT id FROM checkouts
                            WHERE status IN ('pending','awaiting_deposit','expired') AND created_at < $1 AND created_at > $2
                              AND (reconciled_at IS NULL OR reconciled_at < $3)
                            ORDER BY reconciled_at NULLS FIRST, created_at
                            LIMIT $4 FOR UPDATE SKIP LOCKED)
                         RETURNING\s""" + CheckoutRoutes.CHECKOUT_COLS,
                utc(now.minus(Duration.ofSeconds(RECON_MIN_AGE_SECS))), utc(now.minus(Duration.ofHours(RECON_MAX_AGE_HOURS))),
                utc(now.minus(Duration.ofSeconds(RECON_COOLDOWN_SECS))), RECON_BATCH).query((rs, n) -> CheckoutRoutes.row(rs)).list();
        for (CheckoutRow ck : claimed) reconcileOne(ck);
        return refundsTried + claimed.size();
    }

    private void reconcileOne(CheckoutRow ck) {
        // Payment id = checkout id, as the app pays with it.
        String paymentId = ck.id().toString();
        PaymentInfo info;
        try {
            info = providers.payment(ck.gateway(), paymentId, ck.charge());
        } catch (ProviderError e) {
            if (!e.is(ProviderError.Kind.NOT_FOUND)) {
                LOG.warn("reconcile: provider lookup failed checkout={}: {}", ck.id(), e.getMessage());
                return;
            }
            info = null;
        }
        try {
            checkouts.apply(ck, paymentId, info);
        } catch (RuntimeException e) {
            LOG.debug("reconcile: checkout left as it is checkout={}: {}", ck.id(), e.toString());
        }
    }

    /**
     * Retries due compensating refunds (lease + SKIP LOCKED). A refund that lands moves its checkout from 'refund_pending'
     * to 'refunded' and tells the customer, once. Returns how many were tried.
     */
    public int drainRefunds() {
        List<QueuedRefund> due = Sql.on(db, """
                UPDATE refund_queue SET next_at = now() + make_interval(mins => $2) WHERE id IN (
                            SELECT id FROM refund_queue WHERE done_at IS NULL AND NOT review_required AND next_at <= now()
                            ORDER BY next_at LIMIT $1 FOR UPDATE SKIP LOCKED)
                         RETURNING\s""" + Refunds.REFUND_COLS, REFUND_BATCH, Refunds.REFUND_LEASE_MINS).query((rs, n) -> Refunds.row(rs)).list();
        for (QueuedRefund r : due) {
            if (refunds.retryRefund(r) == Refund.DONE && r.checkoutId() != null) {
                try {
                    checkouts.findById(r.checkoutId()).ifPresent(ck -> checkouts.refundLate(ck, null, Refund.DONE));
                } catch (RuntimeException e) {
                    LOG.error("refund landed but the checkout still says refund_pending checkout={}: {}", r.checkoutId(), e.toString());
                }
            }
        }
        return due.size();
    }

    /**
     * Checkouts with a provider payment that stayed unfinished for more than a day. Each one Toss reports as paid raises the
     * owner's payment_stuck alert and gets one more fulfil attempt. Returns how many were checked.
     */
    public int reconcileStale() {
        Instant now = Instant.now();
        List<CheckoutRow> claimed = Sql.on(db, """
                UPDATE checkouts SET reconciled_at = now() WHERE id IN (
                            SELECT id FROM checkouts
                            WHERE provider_payment_id IS NOT NULL AND status IN ('pending','awaiting_deposit','expired')
                              AND created_at < $1 AND created_at > $2 AND (reconciled_at IS NULL OR reconciled_at < $3)
                            ORDER BY reconciled_at NULLS FIRST, created_at
                            LIMIT $4 FOR UPDATE SKIP LOCKED)
                         RETURNING\s""" + CheckoutRoutes.CHECKOUT_COLS,
                utc(now.minus(Duration.ofHours(RECON_MAX_AGE_HOURS))), utc(now.minus(Duration.ofDays(RECON_STALE_MAX_DAYS))),
                utc(now.minus(Duration.ofSeconds(RECON_COOLDOWN_SECS))), RECON_BATCH).query((rs, n) -> CheckoutRoutes.row(rs)).list();
        for (CheckoutRow ck : claimed) reconcileStaleOne(ck);
        return claimed.size();
    }

    private void reconcileStaleOne(CheckoutRow ck) {
        String paymentId = ck.providerPaymentId();
        if (paymentId == null) return;
        PaymentInfo info;
        try {
            info = providers.payment(ck.gateway(), paymentId, ck.charge());
        } catch (ProviderError e) {
            if (!e.is(ProviderError.Kind.NOT_FOUND)) LOG.warn("stale reconcile: provider lookup failed checkout={}: {}", ck.id(), e.getMessage());
            return;
        }
        if (info.status().equals("PAID")) Ops.record(db, "payment_stuck", "paid_unfulfilled_after_day");
        try {
            checkouts.apply(ck, paymentId, info);
        } catch (RuntimeException e) {
            LOG.debug("stale reconcile: checkout left as it is checkout={}: {}", ck.id(), e.toString());
        }
    }

    // ------------------------------------------------------------------ daily diff

    /** One local record: money was received locally (checkout paid or refunded, or a payment row exists), and its amount. */
    public record LocalPayment(String id, boolean received, long amount) {}

    /** One disagreement between Toss and local records. {@code code} is the ops failure code the owner alert counts. */
    public record Mismatch(String id, String code) {}

    /**
     * Matches provider payments to local records by payment id and reports every disagreement: paid at Toss but never
     * recorded, received locally but not listed, a differing amount, or a received flag that disagrees.
     */
    public static List<Mismatch> diffPayments(List<ProviderPayment> provider, List<LocalPayment> local) {
        Map<String, LocalPayment> byId = new HashMap<>();
        for (LocalPayment l : local) byId.put(l.id(), l); // HashMap collect: a repeated id keeps the last
        Set<String> listed = new HashSet<>();
        for (ProviderPayment p : provider) listed.add(p.id());
        List<Mismatch> out = new ArrayList<>();
        for (ProviderPayment p : provider) {
            boolean received = RECEIVED.contains(p.status());
            LocalPayment l = byId.get(p.id());
            String code;
            if (l == null) code = p.status().equals("PAID") ? "missing_locally" : null;
            else if (l.received() != received) code = "status_differs";
            else if (received && l.amount() != p.total()) code = "amount_differs";
            else code = null;
            if (code != null) out.add(new Mismatch(p.id(), code));
        }
        for (LocalPayment l : local) if (l.received() && !listed.contains(l.id())) out.add(new Mismatch(l.id(), "missing_at_provider"));
        return out;
    }

    /** The UTC range [start, end) of one KST calendar day (KST is UTC+9 with no daylight time). */
    public static Instant[] kstDayBounds(LocalDate day) {
        Instant start = day.atStartOfDay().toInstant(ZoneOffset.UTC).minus(Duration.ofHours(9));
        return new Instant[] {start, start.plus(Duration.ofDays(1))};
    }

    /** The KST day the daily pass reconciles at {@code now}: always the day before today in KST. */
    static LocalDate previousKstDay(Instant now) {
        return LocalDate.ofInstant(now.plus(Duration.ofHours(9)), ZoneOffset.UTC).minusDays(1);
    }

    /** The window both sides are read over: the KST day widened by DIFF_GRACE_MINS at each end. */
    public static Instant[] diffWindow(LocalDate day) {
        Instant[] b = kstDayBounds(day);
        Duration grace = Duration.ofMinutes(DIFF_GRACE_MINS);
        return new Instant[] {b[0].minus(grace), b[1].plus(grace)};
    }

    /** Pass state in settings: the last KST day fully reconciled, and when an attempt last started. */
    record DiffState(LocalDate doneDay, Instant attemptedAt) {
        static final DiffState NEVER = new DiffState(null, null);

        Map<String, Object> json() {
            return Json.obj("done_day", doneDay == null ? null : doneDay.toString(), "attempted_at", attemptedAt == null ? null : attemptedAt.toString());
        }
    }

    /** True when the day's pass should run at {@code now}: past the settle hour, not already done, not attempted within interval. */
    static boolean diffDue(Instant now, LocalDate day, DiffState st, Duration interval) {
        int kstHour = LocalDateTime.ofInstant(now.plus(Duration.ofHours(9)), ZoneOffset.UTC).getHour();
        return kstHour >= DIFF_SETTLE_HOUR_KST && !day.equals(st.doneDay())
                && !(st.attemptedAt() != null && Duration.between(st.attemptedAt(), now).compareTo(interval) < 0);
    }

    /** An unreadable state reads as "never ran": at worst the day is diffed again. */
    DiffState loadDiffState() {
        Optional<String> raw = Sql.on(db, "SELECT value FROM settings WHERE key = $1", DIFF_STATE_KEY).query(String.class).optional();
        if (raw.isEmpty()) return DiffState.NEVER;
        try {
            Object v = SerdeJson.parse(raw.get());
            if (!(v instanceof Map<?, ?>)) return DiffState.NEVER;
            Object d = Json.at(v, "done_day");
            Object a = Json.at(v, "attempted_at");
            LocalDate day = null;
            Instant at = null;
            if (d != null) day = d instanceof String s ? RustTime.parseNaiveDate(s).orElse(null) : null;
            if (a != null) at = a instanceof String s ? RustTime.parseUtc(s).orElse(null) : null;
            if ((d != null && day == null) || (a != null && at == null)) return DiffState.NEVER;
            return new DiffState(day, at);
        } catch (RuntimeException e) {
            return DiffState.NEVER;
        }
    }

    void saveDiffState(DiffState st) {
        Sql.on(db, """
                INSERT INTO settings (key, value) VALUES ($1, $2)
                         ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()""", DIFF_STATE_KEY, Sql.jsonb(st.json())).update();
    }

    private static String kst(Instant t) { return KST_WALL.format(LocalDateTime.ofInstant(t.plus(Duration.ofHours(9)), ZoneOffset.UTC)); }

    /**
     * Local records for the window on one gateway leg: checkouts of {@code checkoutGateway} with a provider payment id, plus
     * payment rows of {@code providerCodes} no checkout covers. One entry per payment id; sample data never reached Toss.
     */
    List<LocalPayment> localPayments(Instant from, Instant until, List<String> providerCodes, String checkoutGateway) {
        List<LocalPayment> rows = new ArrayList<>(Sql.on(db, """
                SELECT provider_payment_id, status IN ('paid','refund_pending','refunded'), amount - points
                         FROM checkouts WHERE provider_payment_id IS NOT NULL AND created_at >= $1 AND created_at < $2 AND gateway = $3
                           AND NOT EXISTS (SELECT 1 FROM demo_rows d WHERE d.tbl = 'checkouts' AND d.row_key = checkouts.id::text)""",
                utc(from), utc(until), checkoutGateway).query((rs, n) -> new LocalPayment(rs.getString(1), rs.getBoolean(2), rs.getLong(3))).list());
        rows.addAll(Sql.on(db, """
                SELECT provider_tx_id, status IN ('paid','partially_refunded','refunded'), amount
                         FROM payments WHERE provider = ANY($3) AND provider_tx_id IS NOT NULL AND created_at >= $1 AND created_at < $2
                           AND NOT EXISTS (SELECT 1 FROM demo_rows d WHERE d.tbl = 'payments' AND d.row_key = payments.id::text)""",
                utc(from), utc(until), providerCodes.toArray(String[]::new))
                .query((rs, n) -> new LocalPayment(rs.getString(1), rs.getBoolean(2), rs.getLong(3))).list());
        Set<String> seen = new HashSet<>();
        List<LocalPayment> out = new ArrayList<>();
        for (LocalPayment l : rows) if (seen.add(l.id())) out.add(l);
        return out;
    }

    private record Diffed(List<Mismatch> found, boolean complete) {}

    /** One diff per configured Toss leg: the window MID, and the billing MID (saved-card charges only). */
    private Diffed diffDay(LocalDate day) {
        Instant[] w = diffWindow(day);
        Integrations integ = providers.integ();
        List<Mismatch> found = new ArrayList<>();
        boolean complete = true;
        Optional<Integrations.TossPayments> toss = integ.tossPayments();
        if (toss.isPresent()) {
            complete &= leg(day, Integrations.TOSS, found, () -> {
                List<ProviderPayment> provider = providers.tossTransactions(TossPayments.Mid.WINDOW, kst(w[0]), kst(w[1]));
                return diffLeg(day, Integrations.TOSS, provider, localPayments(w[0], w[1], List.of(Integrations.TOSS), Integrations.TOSS));
            });
            if (toss.get().billing()) {
                complete &= leg(day, Providers.TOSS_BILLING, found, () -> {
                    List<ProviderPayment> provider = providers.tossTransactions(TossPayments.Mid.BILLING, kst(w[0]), kst(w[1]));
                    return diffLeg(day, Providers.TOSS_BILLING, provider, localPayments(w[0], w[1], List.of(Providers.TOSS_BILLING), null));
                });
            }
        }
        return new Diffed(found, complete);
    }

    private static boolean leg(LocalDate day, String name, List<Mismatch> found, Supplier<List<Mismatch>> run) {
        try {
            found.addAll(run.get());
            return true;
        } catch (RuntimeException e) {
            LOG.error("payment diff leg failed; the day is tried again day={} leg={}: {}", day, name, e.getMessage());
            return false;
        }
    }

    private static List<Mismatch> diffLeg(LocalDate day, String leg, List<ProviderPayment> provider, List<LocalPayment> local) {
        List<Mismatch> found = diffPayments(provider, local);
        LOG.info("payment diff pass day={} leg={} listed={} mismatches={}", day, leg, provider.size(), found.size());
        return found;
    }

    /** Daily Toss pull: diffs the previous KST day and logs each mismatch as a payment_mismatch failure. */
    public int paymentDiffPass() { return paymentDiffAt(Instant.now()); }

    /** {@link #paymentDiffPass} as of {@code now}, so the schedule can be tested without the wall clock. */
    public int paymentDiffAt(Instant now) {
        LocalDate day = previousKstDay(now);
        DiffState st = loadDiffState();
        Duration interval = Duration.ofSeconds(cfg.paymentDiffIntervalSecs());
        if (!diffDue(now, day, st, interval)) return 0;
        st = new DiffState(st.doneDay(), now);
        saveDiffState(st);
        Diffed d = diffDay(day);
        for (Mismatch m : d.found()) Ops.recordFailure(db, "payment_mismatch", m.code());
        if (!d.complete()) {
            // Counted like a mismatch, so the owner's alert sees a gateway the diff cannot read.
            Ops.recordFailure(db, "payment_mismatch", "diff_leg_failed");
            return d.found().size();
        }
        saveDiffState(new DiffState(day, st.attemptedAt()));
        return d.found().size();
    }

    // ------------------------------------------------------------------ lists

    static String checkedStatus(Optional<String> status) {
        if (status.isPresent() && !STATUSES.contains(status.get())) throw ApiError.badRequest("invalid_status");
        return status.orElse(null);
    }

    private static Object uuidText(UUID u) { return u == null ? null : u.toString(); }

    /** Newest first; keyset cursor over (created_at, id). {@code status} must be a known checkout status. */
    static ResponseEntity<byte[]> list(JdbcClient db, UUID user, Query q) {
        long limit = Paging.pageLimit(q);
        String status = checkedStatus(q.opt("status"));
        Paging.TsId k = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        Sql.on(db, "UPDATE checkouts SET status = 'expired' WHERE user_id = $1 AND status = 'pending' AND expires_at < now()", user).update();
        List<Object[]> rows = Sql.on(db, """
                SELECT id, kind, booking_id, method, amount, points, status, virtual_account, result_booking_id, expires_at, created_at
                         FROM checkouts WHERE user_id = $1 AND ($2::text IS NULL OR status = $2)
                           AND ($3::timestamptz IS NULL OR (created_at, id) < ($3, $4)) ORDER BY created_at DESC, id DESC LIMIT $5""",
                user, status, k.ts() == null ? null : utc(k.ts()), k.id(), limit).query((rs, n) -> {
                    String va = rs.getString("virtual_account");
                    long amount = rs.getLong("amount");
                    long points = rs.getLong("points");
                    Instant created = rs.getObject("created_at", OffsetDateTime.class).toInstant();
                    UUID id = rs.getObject("id", UUID.class);
                    // Stored as the gateway sent it; shown like the confirm answer, with what is left to deposit.
                    Map<String, Object> view = Json.obj("id", id.toString(), "kind", rs.getString("kind"),
                            "booking_id", uuidText(rs.getObject("booking_id", UUID.class)), "method", rs.getString("method"), "amount", amount,
                            "status", rs.getString("status"),
                            "virtual_account", va == null ? null : CheckoutRoutes.virtualAccountView(SerdeJson.parse(va), amount - points),
                            "result_booking_id", uuidText(rs.getObject("result_booking_id", UUID.class)),
                            "expires_at", rs.getObject("expires_at", OffsetDateTime.class).toInstant().toString(), "created_at", created.toString());
                    return new Object[] {view, created, id};
                }).list();
        return Paging.paged(rows, limit, r -> r[0], r -> Paging.encodeCursor(RustTime.tsKey((Instant) r[1]), r[2].toString()));
    }

    /** Console view of checkouts, newest first. Staff only. */
    static ResponseEntity<byte[]> adminList(JdbcClient db, Query q) {
        long limit = Paging.pageLimit(q);
        String status = checkedStatus(q.opt("status"));
        Paging.TsId k = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        List<Object[]> rows = Sql.on(db, """
                SELECT id, kind, method, amount, status, created_at, booking_id, result_booking_id, user_id
                         FROM checkouts WHERE ($1::text IS NULL OR status = $1)
                           AND ($2::timestamptz IS NULL OR (created_at, id) < ($2, $3)) ORDER BY created_at DESC, id DESC LIMIT $4""",
                status, k.ts() == null ? null : utc(k.ts()), k.id(), limit).query((rs, n) -> {
                    Instant created = rs.getObject("created_at", OffsetDateTime.class).toInstant();
                    UUID id = rs.getObject("id", UUID.class);
                    Map<String, Object> view = Json.obj("id", id.toString(), "kind", rs.getString("kind"), "method", rs.getString("method"),
                            "amount", rs.getLong("amount"), "status", rs.getString("status"), "created_at", created.toString(),
                            "booking_id", uuidText(rs.getObject("booking_id", UUID.class)),
                            "result_booking_id", uuidText(rs.getObject("result_booking_id", UUID.class)),
                            "user_id", rs.getObject("user_id", UUID.class).toString());
                    return new Object[] {view, created, id};
                }).list();
        return Paging.paged(rows, limit, r -> r[0], r -> Paging.encodeCursor(RustTime.tsKey((Instant) r[1]), r[2].toString()));
    }
}
