package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.core.Struct;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Won;
import malkkeum.domain.finance.Finance;
import malkkeum.domain.finance.Finance.Cell;
import malkkeum.domain.finance.Finance.DateRange;
import malkkeum.domain.finance.Finance.Grain;
import malkkeum.domain.tax.Tax;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner finance: period summary, time series, per-partner and per-service tables, accountant CSV exports, and the
 * partner's own earnings. Money is integer won. One event query feeds every owner report, so the numbers on each screen
 * and in each export agree. rust: routes/finance.rs.
 */
@RestController
public class FinanceRoutes {
    private static final int SERIES_DEFAULT_DAYS = 30;
    private static final int SERIES_MIN_DAYS = 7;
    private static final int SERIES_MAX_DAYS = 90;
    private static final int SERIES_BUCKETS = 12;
    private static final int NET_REVENUE_WINDOW_DAYS = 29;

    /**
     * Every owner event, one row per (day, partner, service, kind). $1..$2 is the inclusive KST date range. Kinds:
     * booking, cancelled, booking_value, discount (bookings by creation day); gross, refund (payments); job, settled_gross,
     * fee (settlements by creation day, held excluded); paid (by payout day); pending, held (settlements by creation day).
     */
    static final String EVENTS_SQL = """

            WITH ev AS (
              SELECT (b.created_at AT TIME ZONE 'Asia/Seoul')::date AS d, NULL::uuid AS pro, b.service_code AS svc, 'booking' AS kind, 1::bigint AS v
                FROM bookings b WHERE b.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND b.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (b.created_at AT TIME ZONE 'Asia/Seoul')::date, NULL::uuid, b.service_code, 'cancelled', 1::bigint
                FROM bookings b WHERE b.status = -1 AND b.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND b.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (b.created_at AT TIME ZONE 'Asia/Seoul')::date, NULL::uuid, b.service_code, 'booking_value', COALESCE(b.final_price, b.list_price, 0)
                FROM bookings b WHERE b.status <> -1 AND b.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND b.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (b.created_at AT TIME ZONE 'Asia/Seoul')::date, NULL::uuid, b.service_code, 'discount', b.discount
                FROM bookings b WHERE b.status <> -1 AND b.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND b.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (p.created_at AT TIME ZONE 'Asia/Seoul')::date, NULL::uuid, b.service_code, 'gross', p.amount
                FROM payments p JOIN bookings b ON b.id = p.booking_id
                WHERE p.status IN ('paid','partially_refunded','refunded') AND p.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND p.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (COALESCE(b.cancelled_at, p.created_at) AT TIME ZONE 'Asia/Seoul')::date, NULL::uuid, b.service_code, 'refund', p.refunded_amount
                FROM payments p JOIN bookings b ON b.id = p.booking_id
                WHERE p.refunded_amount > 0 AND COALESCE(b.cancelled_at, p.created_at) >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND COALESCE(b.cancelled_at, p.created_at) < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (st.created_at AT TIME ZONE 'Asia/Seoul')::date, st.pro_id, b.service_code, 'job', 1::bigint
                FROM settlements st JOIN bookings b ON b.id = st.booking_id
                WHERE st.state <> 'held' AND st.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND st.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (st.created_at AT TIME ZONE 'Asia/Seoul')::date, st.pro_id, b.service_code, 'settled_gross', st.gross
                FROM settlements st JOIN bookings b ON b.id = st.booking_id
                WHERE st.state <> 'held' AND st.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND st.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (st.created_at AT TIME ZONE 'Asia/Seoul')::date, st.pro_id, b.service_code, 'fee', st.fee
                FROM settlements st JOIN bookings b ON b.id = st.booking_id
                WHERE st.state <> 'held' AND st.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND st.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (st.paid_at AT TIME ZONE 'Asia/Seoul')::date, st.pro_id, b.service_code, 'paid', st.net
                FROM settlements st JOIN bookings b ON b.id = st.booking_id
                WHERE st.state = 'paid' AND st.paid_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND st.paid_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (st.created_at AT TIME ZONE 'Asia/Seoul')::date, st.pro_id, b.service_code, 'pending', st.net
                FROM settlements st JOIN bookings b ON b.id = st.booking_id
                WHERE st.state IN ('pending','waiting_balance') AND st.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND st.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
              UNION ALL
              SELECT (st.created_at AT TIME ZONE 'Asia/Seoul')::date, st.pro_id, b.service_code, 'held', st.net
                FROM settlements st JOIN bookings b ON b.id = st.booking_id
                WHERE st.state = 'held' AND st.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND st.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
            )
            """;

    /** Rows the driver holds per round trip in an export: inside a transaction the JDBC driver then reads through a cursor. */
    static final int EXPORT_FETCH_ROWS = 500;

    private final JdbcClient db;
    /** The same pool and transaction as {@code db}, with a fetch size so an export never holds its whole result set. */
    final JdbcClient exportDb;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;

    public FinanceRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, DataSource ds) {
        this.db = db;
        this.exportDb = exportClient(ds);
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
    }

    static JdbcClient exportClient(DataSource ds) {
        JdbcTemplate t = new JdbcTemplate(ds);
        t.setFetchSize(EXPORT_FETCH_ROWS);
        return JdbcClient.create(t);
    }

    /** {@code PeriodQuery}: period day | week | month | custom (default month), anchor (default today KST), from, to. */
    record PeriodQuery(String period, LocalDate anchor, LocalDate from, LocalDate to) {
        static PeriodQuery parse(Query q) {
            return new PeriodQuery(q.opt("period").orElse(null), date(q, "anchor"), date(q, "from"), date(q, "to"));
        }
    }

    /** {@code Option<NaiveDate>} from the query string; a value chrono does not read is 400. */
    static LocalDate date(Query q, String key) {
        return q.opt(key).map(v -> RustTime.parseNaiveDate(v).orElseThrow(Query::bad)).orElse(null);
    }

    static DateRange resolve(PeriodQuery q) {
        return Finance.period(q.period() != null ? q.period() : "month", q.anchor() != null ? q.anchor() : RustTime.todayKst(), q.from(), q.to());
    }

    /** Summed events of one group (day bucket or the whole range), partner and service. */
    record Agg(LocalDate key, UUID pro, String svc, String kind, long v) {}

    /** Sums the events in [from, to], grouped by {@code unit} (a date_trunc unit; "year" folds the whole range). */
    List<Agg> aggregate(LocalDate from, LocalDate to, String unit) {
        String sql = EVENTS_SQL
                + " SELECT date_trunc($3, ev.d::timestamp)::date AS key, ev.pro, ev.svc, ev.kind, SUM(ev.v)::bigint AS v FROM ev GROUP BY 1, 2, 3, 4";
        return Sql.on(db, sql, from, to, unit).query((rs, n) -> new Agg(rs.getObject(1, LocalDate.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getLong(5))).list();
    }

    /** Totals by kind for one group. */
    static final class Totals {
        long bookings;
        long cancelled;
        long bookingValue;
        long discount;
        long gross;
        long refunds;
        long jobs;
        long settledGross;
        long fee;
        long paid;
        long pending;
        long held;

        void add(String kind, long v) {
            switch (kind) {
                case "booking" -> bookings += v;
                case "cancelled" -> cancelled += v;
                case "booking_value" -> bookingValue += v;
                case "discount" -> discount += v;
                case "gross" -> gross += v;
                case "refund" -> refunds += v;
                case "job" -> jobs += v;
                case "settled_gross" -> settledGross += v;
                case "fee" -> fee += v;
                case "paid" -> paid += v;
                case "pending" -> pending += v;
                case "held" -> held += v;
                default -> { }
            }
        }

        long netRevenue() { return gross - refunds; }

        /** The reported figures ({@code Metrics} in declaration order). */
        Struct metrics() {
            long active = bookings - cancelled;
            return Struct.of("bookings", bookings, "cancelled", cancelled, "cancellation_bps", Finance.ratioBps(cancelled, bookings),
                    "avg_order_value", active > 0 ? bookingValue / active : 0L, "discount", discount, "gross", gross, "refunds", refunds,
                    "net_revenue", netRevenue(), "platform_fee", fee, "vat_estimate", Finance.vatEstimate(new Won(fee)).value(),
                    "payouts", Struct.of("paid", paid, "pending", pending, "held", held));
        }
    }

    /** Groups events by an optional key (rows with no key are skipped). */
    static <K extends Comparable<? super K>> TreeMap<K, Totals> foldBy(List<Agg> rows, Function<Agg, K> key) {
        TreeMap<K, Totals> out = new TreeMap<>();
        for (Agg r : rows) {
            K k = key.apply(r);
            if (k != null) out.computeIfAbsent(k, x -> new Totals()).add(r.kind(), r.v());
        }
        return out;
    }

    static Totals totalOf(List<Agg> rows) {
        Totals t = new Totals();
        rows.forEach(r -> t.add(r.kind(), r.v()));
        return t;
    }

    record MethodRow(String method, long count, long amount) {
        Struct json() { return Struct.of("method", method, "count", count, "amount", amount); }
    }

    List<MethodRow> paymentMethods(LocalDate from, LocalDate to) {
        return Sql.on(db, """
                SELECT method, count(*)::bigint AS count, COALESCE(SUM(amount), 0)::bigint AS amount FROM checkouts
                         WHERE status = 'paid' AND created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
                         GROUP BY method ORDER BY amount DESC""", from, to)
                .query((rs, n) -> new MethodRow(rs.getString(1), rs.getLong(2), rs.getLong(3))).list();
    }

    /**
     * Payments in the range by kind: full (paid at once), deposit (예약금) and balance (잔금, deposit_mode percent and older
     * quotes), each with its count, amount and refunded amount. Kinds with no payment are left out.
     */
    List<Struct> paymentKinds(LocalDate from, LocalDate to) {
        return Sql.on(db, """
                SELECT kind, count(*)::bigint, COALESCE(SUM(amount), 0)::bigint, COALESCE(SUM(refunded_amount), 0)::bigint FROM payments
                         WHERE kind IN ('full', 'deposit', 'balance') AND status IN ('paid','partially_refunded','refunded')
                           AND created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')
                         GROUP BY kind ORDER BY kind""", from, to)
                .query((rs, n) -> Struct.of("kind", rs.getString(1), "count", rs.getLong(2), "amount", rs.getLong(3), "refunded", rs.getLong(4))).list();
    }

    /**
     * Net revenue (gross minus refunds) over the last 30 KST days including today; the console dashboard tile uses this
     * so it agrees with the finance summary. rust: finance.rs::net_revenue_30d.
     */
    public long netRevenue30d() {
        LocalDate to = RustTime.todayKst();
        return totalOf(aggregate(to.minusDays(NET_REVENUE_WINDOW_DAYS), to, "year")).netRevenue();
    }

    private void admin(HttpServletRequest req) { guard.admin(req); }

    @GetMapping("/v1/admin/finance/summary")
    public ResponseEntity<byte[]> summary(HttpServletRequest req) {
        admin(req);
        DateRange r = resolve(PeriodQuery.parse(Query.parse(req.getQueryString())));
        List<Agg> rows = aggregate(r.from(), r.to(), "year");
        Struct body = Struct.of("from", r.from().toString(), "to", r.to().toString()).with(totalOf(rows).metrics());
        body.put("payment_methods", paymentMethods(r.from(), r.to()).stream().map(MethodRow::json).toList());
        body.put("payment_kinds", paymentKinds(r.from(), r.to()));
        body.put("recurring", RecurringMetrics.recurringMetrics(db, r.from(), r.to()));
        body.put("vat_basis", "platform_fee_10pct_estimate");
        return malkkeum.api.core.Http.json(200, body);
    }

    /** One point per bucket, zero-filled, oldest first. */
    List<Object[]> seriesPoints(Grain grain, LocalDate from, LocalDate to) {
        TreeMap<LocalDate, Totals> byKey = foldBy(aggregate(from, to, grain.truncUnit()), Agg::key);
        List<Object[]> out = new ArrayList<>();
        for (LocalDate key : Finance.buckets(grain, from, to)) out.add(new Object[] {key, byKey.getOrDefault(key, new Totals())});
        return out;
    }

    /** {@code Option<u32>} from the query string (u32::from_str: an optional plus sign, digits, in range). */
    static Long optU32(Query q, String key) {
        return q.opt(key).map(v -> {
            String d = v.startsWith("+") ? v.substring(1) : v;
            if (d.isEmpty() || !d.chars().allMatch(c -> c >= '0' && c <= '9') || d.length() > 10) throw Query.bad();
            long n = Long.parseLong(d);
            if (n > 0xFFFF_FFFFL) throw Query.bad();
            return n;
        }).orElse(null);
    }

    @GetMapping("/v1/admin/finance/series")
    public ResponseEntity<byte[]> series(HttpServletRequest req) {
        admin(req);
        Query q = Query.parse(req.getQueryString());
        String g = q.opt("grain").orElse(null);
        Long days = optU32(q, "days");
        Grain grain = g == null ? Grain.DAY : Grain.parse(g).orElseThrow(() -> ApiError.badRequest("invalid_grain"));
        long count = grain == Grain.DAY ? Math.clamp(days == null ? SERIES_DEFAULT_DAYS : days, SERIES_MIN_DAYS, SERIES_MAX_DAYS) : SERIES_BUCKETS;
        DateRange r = Finance.seriesRange(grain, RustTime.todayKst(), count);
        List<Object> points = seriesPoints(grain, r.from(), r.to()).stream()
                .map(p -> (Object) Struct.of("key", p[0].toString()).with(((Totals) p[1]).metrics())).toList();
        return malkkeum.api.core.Http.json(200, points);
    }

    @GetMapping("/v1/admin/finance/partners")
    public ResponseEntity<byte[]> partners(HttpServletRequest req) {
        admin(req);
        DateRange r = resolve(PeriodQuery.parse(Query.parse(req.getQueryString())));
        List<Agg> rows = aggregate(r.from(), r.to(), "year");
        Map<UUID, Totals> byPro = foldBy(rows, Agg::pro);
        UUID[] ids = byPro.keySet().toArray(UUID[]::new);
        List<Object[]> names = Sql.on(db, "SELECT id, name, team_name FROM pros WHERE id = ANY($1)", (Object) ids)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)}).list();
        List<Struct> out = new ArrayList<>();
        for (Object[] p : names) {
            Totals t = byPro.get((UUID) p[0]);
            if (t == null) continue;
            out.add(Struct.of("pro_id", p[0].toString(), "name", p[1], "team_name", p[2], "jobs", t.jobs, "settled_gross", t.settledGross,
                    "fee", t.fee, "net", t.settledGross - t.fee, "paid", t.paid, "pending", t.pending, "held", t.held));
        }
        out.sort(Comparator.comparingLong((Struct s) -> (Long) s.get("settled_gross")).reversed());
        return malkkeum.api.core.Http.json(200, out);
    }

    @GetMapping("/v1/admin/finance/services")
    public ResponseEntity<byte[]> services(HttpServletRequest req) {
        admin(req);
        DateRange r = resolve(PeriodQuery.parse(Query.parse(req.getQueryString())));
        TreeMap<String, Totals> bySvc = foldBy(aggregate(r.from(), r.to(), "year"), Agg::svc);
        List<Object[]> out = new ArrayList<>();
        bySvc.forEach((svc, t) -> out.add(new Object[] {svc, t}));
        out.sort(Comparator.comparingLong((Object[] o) -> ((Totals) o[1]).gross).reversed());
        return malkkeum.api.core.Http.json(200, out.stream().map(o -> (Object) Struct.of("service_code", o[0]).with(((Totals) o[1]).metrics())).toList());
    }

    /** Partner's own earnings: weekly or monthly buckets (12), the upcoming payout, and balances. Owner pros only. */
    @GetMapping("/v1/partner/earnings")
    public ResponseEntity<byte[]> partnerEarnings(HttpServletRequest req) {
        Auth.Caller a = guard.pro(req);
        String g = Query.parse(req.getQueryString()).opt("grain").orElse(null);
        Grain grain = g == null ? Grain.WEEK : Grain.parse(g).filter(x -> x != Grain.DAY).orElseThrow(() -> ApiError.badRequest("invalid_grain"));
        LocalDate today = RustTime.todayKst();
        LocalDate from = Finance.seriesRange(grain, today, SERIES_BUCKETS).from();
        Map<LocalDate, long[]> byKey = new TreeMap<>();
        Sql.on(db, """
                SELECT date_trunc($2, st.created_at AT TIME ZONE 'Asia/Seoul')::date AS key, COUNT(*)::bigint AS jobs,
                           COALESCE(SUM(st.gross), 0)::bigint AS gross, COALESCE(SUM(st.fee), 0)::bigint AS fee, COALESCE(SUM(st.net), 0)::bigint AS net
                         FROM settlements st WHERE st.pro_id = $1 AND st.state <> 'held' AND (st.created_at AT TIME ZONE 'Asia/Seoul')::date >= $3
                         GROUP BY 1""", a.id(), grain.truncUnit(), from)
                .query((rs, n) -> byKey.put(rs.getObject(1, LocalDate.class), new long[] {rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)})).list();
        List<Struct> series = new ArrayList<>();
        for (LocalDate key : Finance.buckets(grain, from, today)) {
            long[] r = byKey.getOrDefault(key, new long[4]);
            series.add(Struct.of("key", key.toString(), "jobs", r[0], "gross", r[1], "fee", r[2], "net", r[3]));
        }
        // Only what a payout run would pay: never a leader-collected offset (PayoutRoutes.PAYABLE).
        Object nextPayout = Sql.on(db, """
                SELECT st.payout_date AS date, COALESCE(SUM(st.net), 0)::bigint AS amount, COUNT(*)::bigint AS count
                         FROM settlements st WHERE st.pro_id = $1 AND %1$s
                           AND st.payout_date = (SELECT MIN(payout_date) FROM settlements WHERE pro_id = $1 AND %1$s)
                         GROUP BY st.payout_date""".formatted(PayoutRoutes.PAYABLE), a.id())
                .query((rs, n) -> Struct.of("date", rs.getObject(1, LocalDate.class).toString(), "amount", rs.getLong(2), "count", rs.getLong(3)))
                .optional().orElse(null);
        long pendingTotal = Sql.on(db, "SELECT COALESCE(SUM(net), 0)::bigint FROM settlements WHERE pro_id = $1 AND state IN ('pending','waiting_balance')", a.id())
                .query(Long.class).single();
        long paidTotal = Sql.on(db, "SELECT COALESCE(SUM(net), 0)::bigint FROM settlements WHERE pro_id = $1 AND state = 'paid'", a.id()).query(Long.class).single();
        String taxType = Sql.on(db, "SELECT tax_type FROM pros WHERE id = $1", a.id()).query(String.class).single();
        Tax.Withholding estimate = Tax.payoutWithholding(taxType, new Won(pendingTotal));
        return malkkeum.api.core.Http.json(200, Struct.of("next_payout", nextPayout, "pending_total", pendingTotal, "paid_total", paidTotal,
                "series", series, "tax_type", taxType, "estimated_income_tax", estimate.incomeTax().value(),
                "estimated_local_tax", estimate.localTax().value(), "estimated_net", estimate.net().value()));
    }

    // ---- CSV exports (owner only; UTF-8 with BOM, formula-guarded) ----

    static Cell text(String v) { return Cell.text(v); }

    static String exportName(String kind, LocalDate from, LocalDate to) { return kind + "-" + from + "_" + to; }

    Auth.Caller exporter(HttpServletRequest req) { return guard.admin(req); }

    /** Live admin and a fresh step-up for this caller, as every export needs. */
    void exportGate(HttpServletRequest req, Auth.Caller a) {
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
    }

    static Object range(LocalDate from, LocalDate to) { return Json.obj("from", from.toString(), "to", to.toString()); }

    @GetMapping("/v1/admin/finance/export/ledger")
    public void exportLedger(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = exporter(req);
        PeriodQuery pq = PeriodQuery.parse(Query.parse(req.getQueryString()));
        exportGate(req, a);
        DateRange r = resolve(pq);
        CsvOut.download(res, exportName("ledger", r.from(), r.to()), out -> tx.executeWithoutResult(s -> {
            out.row(List.of(text("결제일"), text("결제ID"), text("예약번호"), text("서비스"), text("구분"), text("결제수단"), text("PG거래번호"),
                    text("결제금액"), text("환불금액"), text("상태")));
            Sql.on(exportDb, """
                    SELECT (p.created_at AT TIME ZONE 'Asia/Seoul')::date AS day, p.id AS payment_id, b.number, b.service_code, p.kind,
                               p.provider, p.provider_tx_id, p.amount, p.refunded_amount, p.status
                             FROM payments p JOIN bookings b ON b.id = p.booking_id
                             WHERE p.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND p.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul') ORDER BY p.created_at, p.id""",
                    r.from(), r.to())
                    .query((RowCallbackHandler) rs -> out.row(List.of(text(rs.getObject(1, LocalDate.class).toString()), text(rs.getObject(2, UUID.class).toString()),
                            text(rs.getString(3)), text(rs.getString(4)), text(rs.getString(5)), text(rs.getString(6)),
                            text(rs.getString(7) == null ? "" : rs.getString(7)), Cell.number(rs.getLong(8)), Cell.number(rs.getLong(9)), text(rs.getString(10)))));
            Ops.audit(db, "staff", a.id(), "finance.export", "ledger", range(r.from(), r.to()));
        }));
    }

    static List<Cell> settlementHeader() {
        return List.of("정산ID", "정산일", "예약번호", "서비스", "방문일", "파트너", "팀명", "총액", "수수료", "지급액", "지급예정일", "지급일", "상태")
                .stream().map(FinanceRoutes::text).toList();
    }

    /** Settlements in the KST range, one row each, then a 합계 row summing gross, fee and net of those rows. */
    @GetMapping("/v1/admin/finance/export/settlements")
    public void exportSettlements(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = exporter(req);
        PeriodQuery pq = PeriodQuery.parse(Query.parse(req.getQueryString()));
        exportGate(req, a);
        DateRange r = resolve(pq);
        CsvOut.download(res, exportName("settlements", r.from(), r.to()), out -> tx.executeWithoutResult(s -> {
            out.row(settlementHeader());
            long[] sum = new long[3];
            Sql.on(exportDb, """
                    SELECT st.id, b.number, b.service_code, b.visit_date, p.name AS pro_name, p.team_name, st.gross, st.fee, st.net,
                               st.payout_date, st.state, (st.paid_at AT TIME ZONE 'Asia/Seoul')::date AS paid_day,
                               (st.created_at AT TIME ZONE 'Asia/Seoul')::date AS created_day
                             FROM settlements st JOIN bookings b ON b.id = st.booking_id JOIN pros p ON p.id = st.pro_id
                             WHERE st.created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul') AND st.created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul') ORDER BY st.created_at, st.id""",
                    r.from(), r.to())
                    .query((RowCallbackHandler) rs -> {
                        long gross = rs.getLong("gross");
                        long fee = rs.getLong("fee");
                        long net = rs.getLong("net");
                        sum[0] += gross;
                        sum[1] += fee;
                        sum[2] += net;
                        LocalDate payout = rs.getObject("payout_date", LocalDate.class);
                        LocalDate paid = rs.getObject("paid_day", LocalDate.class);
                        out.row(List.of(text(rs.getObject("id", UUID.class).toString()), text(rs.getObject("created_day", LocalDate.class).toString()),
                                text(rs.getString("number")), text(rs.getString("service_code")), text(rs.getObject("visit_date", LocalDate.class).toString()),
                                text(rs.getString("pro_name")), text(rs.getString("team_name")), Cell.number(gross), Cell.number(fee), Cell.number(net),
                                text(payout == null ? "" : payout.toString()), text(paid == null ? "" : paid.toString()), text(rs.getString("state"))));
                    });
            out.row(List.of(text("합계"), text(""), text(""), text(""), text(""), text(""), text(""), Cell.number(sum[0]), Cell.number(sum[1]),
                    Cell.number(sum[2]), text(""), text(""), text("")));
            Ops.audit(db, "staff", a.id(), "finance.export", "settlements", range(r.from(), r.to()));
        }));
    }

    static List<Cell> metricCells(Totals t) {
        Struct m = t.metrics();
        Struct p = (Struct) m.get("payouts");
        return List.of(Cell.number(t.bookings), Cell.number(t.cancelled), Cell.number(t.gross), Cell.number(t.refunds), Cell.number(t.netRevenue()),
                Cell.number(t.fee), Cell.number((Long) m.get("vat_estimate")), Cell.number((Long) p.get("paid")), Cell.number((Long) p.get("pending")),
                Cell.number((Long) p.get("held")));
    }

    /** Monthly summary for the accountant: one row per month and a total row (sums of the same events). */
    @GetMapping("/v1/admin/finance/export/monthly")
    public void exportMonthly(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = exporter(req);
        PeriodQuery pq = PeriodQuery.parse(Query.parse(req.getQueryString()));
        exportGate(req, a);
        DateRange r = resolve(pq);
        CsvOut.download(res, exportName("monthly", r.from(), r.to()), out -> tx.executeWithoutResult(s -> {
            List<Object[]> points = seriesPoints(Grain.MONTH, r.from(), r.to());
            Totals total = totalOf(aggregate(r.from(), r.to(), "year"));
            List<List<Cell>> rows = new ArrayList<>();
            rows.add(List.of(text("월"), text("예약건수"), text("취소건수"), text("총결제액"), text("환불액"), text("순매출"), text("플랫폼수수료"),
                    text("부가세추정(수수료의10%)"), text("파트너지급(완료)"), text("지급예정"), text("보류")));
            for (Object[] p : points) {
                LocalDate key = (LocalDate) p[0];
                List<Cell> row = new ArrayList<>();
                row.add(text(String.format("%04d-%02d", key.getYear(), key.getMonthValue())));
                row.addAll(metricCells((Totals) p[1]));
                rows.add(row);
            }
            List<Cell> totalRow = new ArrayList<>();
            totalRow.add(text("합계"));
            totalRow.addAll(metricCells(total));
            rows.add(totalRow);
            Ops.audit(db, "staff", a.id(), "finance.export", "monthly", range(r.from(), r.to()));
            out.rows(rows);
        }));
    }

    // ---- x03 결제 요청 만료 and x03a the monthly tax table ----

    /** Payment requests that lapsed unpaid in the range: cancelled past their deadline with nothing paid (Consult's expiry pass). */
    long expiredRequests(LocalDate from, LocalDate to) {
        return Sql.on(db, """
                SELECT count(*) FROM bookings WHERE status = -1 AND final_price IS NOT NULL AND paid_amount = 0 AND pay_due_at IS NOT NULL
                   AND cancelled_at >= pay_due_at AND cancelled_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul')
                   AND cancelled_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')""", from, to).query(Long.class).single();
    }

    /** x03 결제 요청 만료 for the period (its own read: the summary answers byte for byte as the Rust reference). */
    @GetMapping("/v1/admin/finance/expired-requests")
    public ResponseEntity<byte[]> expiredRequestsReport(HttpServletRequest req) {
        admin(req);
        DateRange r = resolve(PeriodQuery.parse(Query.parse(req.getQueryString())));
        return malkkeum.api.core.Http.json(200, Struct.of("from", r.from().toString(), "to", r.to().toString(), "count", expiredRequests(r.from(), r.to())));
    }

    /** Checkout methods paid on a card slip (card and the card-backed easy payments), and those paid as a bank transfer. */
    static final String[] CARD_METHODS = {"card", "kakaopay", "naverpay", "tosspay", "payco", "samsungpay", "applepay"};
    static final String[] TRANSFER_METHODS = {"transfer", "virtual_account"};

    /**
     * One month of x03a. {@code taxable} is what customers paid less refunds (VAT included, the summary's net revenue);
     * the VAT estimate is a tenth of the supply value (taxable / 11). The method split is paid checkouts by checkout day.
     */
    record TaxMonth(LocalDate month, long taxable, long refunds, long card, long transfer, long other, long cashReceipts) {
        long vat() { return taxable / 11; }

        long supply() { return taxable - vat(); }

        String label() { return String.format("%04d-%02d", month.getYear(), month.getMonthValue()); }

        Struct json() {
            return Struct.of("month", label(), "taxable", taxable, "supply", supply(), "vat", vat(), "card", card, "transfer", transfer,
                    "other", other, "refunds", refunds, "cash_receipts", cashReceipts);
        }

        List<Cell> cells() {
            return List.of(text(label()), Cell.number(taxable), Cell.number(supply()), Cell.number(vat()), Cell.number(card), Cell.number(transfer),
                    Cell.number(other), Cell.number(refunds), Cell.number(cashReceipts));
        }
    }

    static final List<String> TAX_MONTH_HEAD = List.of("월", "과세매출(부가세포함)", "공급가액", "부가세추정", "카드·간편결제", "계좌이체·가상계좌", "기타결제",
            "환불", "현금영수증(건)");

    /** The months of [from, to], newest first, zero-filled. */
    List<TaxMonth> taxMonths(LocalDate from, LocalDate to) {
        TreeMap<LocalDate, Totals> totals = foldBy(aggregate(from, to, "month"), Agg::key);
        Map<LocalDate, long[]> methods = new TreeMap<>();
        Sql.on(db, """
                SELECT date_trunc('month', created_at AT TIME ZONE 'Asia/Seoul')::date,
                       COALESCE(SUM(amount) FILTER (WHERE method = ANY($3)), 0)::bigint, COALESCE(SUM(amount) FILTER (WHERE method = ANY($4)), 0)::bigint,
                       COALESCE(SUM(amount) FILTER (WHERE NOT (COALESCE(method, '') = ANY($3) OR COALESCE(method, '') = ANY($4))), 0)::bigint
                  FROM checkouts WHERE status = 'paid' AND created_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul')
                   AND created_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul') GROUP BY 1""", from, to, CARD_METHODS, TRANSFER_METHODS)
                .query((rs, n) -> methods.put(rs.getObject(1, LocalDate.class), new long[] {rs.getLong(2), rs.getLong(3), rs.getLong(4)})).list();
        Map<LocalDate, Long> receipts = new TreeMap<>();
        Sql.on(db, """
                SELECT date_trunc('month', issued_at AT TIME ZONE 'Asia/Seoul')::date, count(*) FROM cash_receipts
                 WHERE state = 'issued' AND issued_at >= ($1::date::timestamp AT TIME ZONE 'Asia/Seoul')
                   AND issued_at < (($2::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul') GROUP BY 1""", from, to)
                .query((rs, n) -> receipts.put(rs.getObject(1, LocalDate.class), rs.getLong(2))).list();
        List<TaxMonth> out = new ArrayList<>();
        for (LocalDate m : Finance.buckets(Grain.MONTH, from, to)) {
            Totals t = totals.getOrDefault(m, new Totals());
            long[] mm = methods.getOrDefault(m, new long[3]);
            out.add(0, new TaxMonth(m, t.netRevenue(), t.refunds, mm[0], mm[1], mm[2], receipts.getOrDefault(m, 0L)));
        }
        return out;
    }

    /** The calendar month of {@code YYYY-MM}; anything else is 400. */
    static DateRange monthRange(String ym) {
        try {
            java.time.YearMonth m = java.time.YearMonth.parse(ym);
            return new DateRange(m.atDay(1), m.atEndOfMonth());
        } catch (java.time.format.DateTimeParseException e) {
            throw Query.bad();
        }
    }

    /** x03a: the last twelve KST months (this one included), newest first. */
    @GetMapping("/v1/admin/finance/tax-months")
    public ResponseEntity<byte[]> taxMonthsReport(HttpServletRequest req) {
        admin(req);
        DateRange r = Finance.seriesRange(Grain.MONTH, RustTime.todayKst(), SERIES_BUCKETS);
        return malkkeum.api.core.Http.json(200, Struct.of("months", taxMonths(r.from(), r.to()).stream().map(TaxMonth::json).toList(),
                "vat_basis", "taxable_div_11_estimate"));
    }

    /** x03a 엑셀 받기: one month ({@code month=YYYY-MM}) or the last twelve, as the table shows them. */
    @GetMapping("/v1/admin/finance/export/tax-months")
    public void exportTaxMonths(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = exporter(req);
        String month = Query.parse(req.getQueryString()).opt("month").orElse(null);
        DateRange r = month == null ? Finance.seriesRange(Grain.MONTH, RustTime.todayKst(), SERIES_BUCKETS) : monthRange(month);
        exportGate(req, a);
        CsvOut.download(res, exportName("tax-months", r.from(), r.to()), out -> tx.executeWithoutResult(s -> {
            List<List<Cell>> rows = new ArrayList<>();
            rows.add(TAX_MONTH_HEAD.stream().map(FinanceRoutes::text).toList());
            taxMonths(r.from(), r.to()).forEach(m -> rows.add(m.cells()));
            Ops.audit(db, "staff", a.id(), "finance.export", "tax-months", range(r.from(), r.to()));
            out.rows(rows);
        }));
    }

    /** {@code i32} / {@code u32} from the query string (required); anything else is 400. */
    static long requiredInt(Query q, String key, long min, long max) {
        String v = q.req(key);
        String d = v.startsWith("+") || (v.startsWith("-") && min < 0) ? v.substring(1) : v;
        if (d.isEmpty() || !d.chars().allMatch(c -> c >= '0' && c <= '9') || d.length() > 10) throw Query.bad();
        long n = Long.parseLong(d) * (v.startsWith("-") ? -1 : 1);
        if (n < min || n > max) throw Query.bad();
        return n;
    }

    /**
     * Quarterly VAT summary. The method split is paid checkouts by checkout day; fee and refunds come from the same event
     * aggregate as the summary, so held settlements are excluded; the VAT estimate is on the fee only.
     */
    @GetMapping("/v1/admin/finance/export/vat")
    public void exportVat(HttpServletRequest req, HttpServletResponse res) throws IOException {
        Auth.Caller a = exporter(req);
        Query q = Query.parse(req.getQueryString());
        int year = (int) requiredInt(q, "year", Integer.MIN_VALUE, Integer.MAX_VALUE);
        int quarter = (int) requiredInt(q, "quarter", 0, 0xFFFF_FFFFL);
        exportGate(req, a);
        DateRange r = Tax.quarterRange(year, quarter);
        CsvOut.download(res, exportName("vat", r.from(), r.to()), out -> tx.executeWithoutResult(s -> {
            List<MethodRow> methods = paymentMethods(r.from(), r.to());
            Totals totals = totalOf(aggregate(r.from(), r.to(), "year"));
            Tax.VatInput input = new Tax.VatInput(methods.stream().map(m -> new Tax.VatMethod(m.method(), m.count(), m.amount())).toList(),
                    new Won(totals.fee), new Won(totals.refunds));
            Ops.audit(db, "staff", a.id(), "finance.export", "vat", range(r.from(), r.to()));
            out.rows(Tax.vatDocument(input));
        }));
    }
}
