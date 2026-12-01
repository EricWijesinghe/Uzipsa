package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.domain.Req;
import malkkeum.domain.partner.Partner;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * 팀장 정산 (M3.4): at the end of the day the leader says, per finished job, who took the 잔금 (the leader in cash or to
 * their account, or the office) and any 지출 for it. That rewrites the job's settlement: office rows stay payout rows,
 * cash the leader kept becomes an offset row (a receivable, never paid out). The admin then confirms the day, which
 * locks it; until then the leader may settle it again.
 */
@RestController
public class TeamSettleRoutes {
    static final int MAX_ITEMS = 50;
    static final long MAX_EXPENSE = 1_000_000L;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Guard guard;
    private final Notify notify;

    public TeamSettleRoutes(JdbcClient db, TransactionTemplate tx, Guard guard, Notify notify) {
        this.db = db;
        this.tx = tx;
        this.guard = guard;
        this.notify = notify;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record Item(@Req UUID bookingId, @Req String collect, Long expenseAmount, String expenseNote) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record SettleIn(@Req String date, @Req List<Item> items) {}

    /** One job's settlement under its row lock, with what the settle needs from the booking. */
    private record Row(UUID settlement, LocalDate visit, long base, long extra, long discount, long paid, long tip, long feeBps, String state,
            boolean inPayout, boolean approved) {}

    static LocalDate date(String text) { return RustTime.parseNaiveDate(text).orElseThrow(Body::invalid); }

    /** The leader's finished jobs on a day, each with its booking money and settlement. */
    static List<Map<String, Object>> dayRows(JdbcClient db, UUID leader, LocalDate day) {
        return Sql.on(db, "SELECT " + TeamField.SETTLE_COLS + """
                , b.id, b.number, b.district_code, b.start_hour, COALESCE(b.final_price, b.list_price, 0), b.extra_amount, b.extra_note,
                       b.deposit, b.discount, b.paid_amount, b.balance_collect
                  FROM settlements st JOIN bookings b ON b.id = st.booking_id
                 WHERE st.pro_id = $1 AND b.pro_id = $1 AND b.visit_date = $2 ORDER BY b.start_hour, b.number""", leader, day)
                .query((rs, n) -> {
                    Map<String, Object> m = TeamField.settleJson(rs);
                    long base = rs.getLong(18);
                    long extra = rs.getLong(19);
                    m.putAll(Json.obj("booking_id", rs.getObject(14, UUID.class).toString(), "number", rs.getString(15), "district_code", rs.getString(16),
                            "start_hour", (long) rs.getShort(17), "price", base, "extra_amount", extra, "extra_note", rs.getString(20),
                            "deposit", rs.getObject(21, Long.class), "discount", rs.getLong(22), "paid_amount", rs.getLong(23),
                            "owed", Math.max(0, base + extra - rs.getLong(22) - rs.getLong(23)), "balance_collect", rs.getString(24)));
                    return m;
                }).list();
    }

    /** Sums for a day's rows: what the leader kept, owes the office, spent, and the office still pays out. */
    static Map<String, Object> totals(List<Map<String, Object>> rows) {
        long collected = 0, due = 0, expense = 0, payout = 0;
        for (Map<String, Object> r : rows) {
            collected += (Long) r.get("collected");
            due += (Long) r.get("office_due");
            expense += (Long) r.get("expense_amount");
            if (!"leader_collected".equals(r.get("settle_kind"))) payout += (Long) r.get("net");
        }
        return Json.obj("collected", collected, "office_due", due, "expense", expense, "payout", payout);
    }

    private ResponseEntity<byte[]> day(UUID leader, LocalDate d) {
        List<Map<String, Object>> rows = dayRows(db, leader, d);
        boolean approved = !rows.isEmpty() && rows.stream().allMatch(r -> r.get("approved_at") != null);
        return Http.json(200, Json.obj("date", d.toString(), "items", rows, "totals", totals(rows), "approved", approved));
    }

    /** {@code ?date=YYYY-MM-DD} (default today, KST). */
    @GetMapping("/v1/team/settle")
    public ResponseEntity<byte[]> view(HttpServletRequest req) {
        Auth.Caller a = guard.teamLeader(req);
        TeamField.enabled(db);
        String text = Query.parse(req.getQueryString()).opt("date").orElse(null);
        return day(a.id(), text == null ? RustTime.todayKst() : date(text));
    }

    /** Settles the listed jobs of one day, all or nothing. */
    @PostMapping("/v1/team/settle")
    public ResponseEntity<byte[]> settle(HttpServletRequest req) {
        Auth.Caller a = guard.teamLeader(req);
        TeamField.enabled(db);
        SettleIn in = BookingRoutes.strictBody(req, SettleIn.class);
        LocalDate d = date(in.date());
        if (d.isAfter(RustTime.todayKst())) throw ApiError.conflict("job_not_started");
        if (in.items().isEmpty() || in.items().size() > MAX_ITEMS) throw ApiError.badRequest("invalid_items");
        if (new HashSet<>(in.items().stream().map(Item::bookingId).toList()).size() != in.items().size()) throw ApiError.badRequest("invalid_items");
        for (Item i : in.items()) checkItem(i);
        tx.executeWithoutResult(s -> {
            for (Item i : in.items()) apply(a.id(), d, i);
        });
        notify.send(Recipient.STAFF, "settle.updated", Json.obj("pro_id", a.id().toString(), "date", d.toString()));
        return day(a.id(), d);
    }

    static void checkItem(Item i) {
        if (!i.collect().equals(TeamField.LEADER) && !i.collect().equals(TeamField.OFFICE)) throw ApiError.badRequest("invalid_collect");
        long expense = i.expenseAmount() == null ? 0 : i.expenseAmount();
        if (expense < 0 || expense > MAX_EXPENSE) throw ApiError.badRequest("invalid_expense");
        String note = TeamField.note(i.expenseNote(), TeamField.MAX_NOTE_CHARS, "invalid_note");
        if (expense > 0 && note == null) throw ApiError.badRequest("note_required");
    }

    private void apply(UUID leader, LocalDate d, Item i) {
        Row r = Sql.on(db, """
                SELECT st.id, b.visit_date, COALESCE(b.final_price, b.list_price, 0), b.extra_amount, b.discount, b.paid_amount, st.tip, p.fee_bps,
                       st.state, st.payout_id IS NOT NULL, st.settle_approved_at IS NOT NULL
                  FROM settlements st JOIN bookings b ON b.id = st.booking_id JOIN pros p ON p.id = st.pro_id
                 WHERE st.booking_id = $1 AND st.pro_id = $2 AND b.pro_id = $2 FOR UPDATE OF st""", i.bookingId(), leader)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                        rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getString(9), rs.getBoolean(10), rs.getBoolean(11)))
                .optional().orElseThrow(ApiError::notFound);
        if (!r.visit().equals(d)) throw ApiError.badRequest("not_on_day");
        if (r.inPayout() || r.approved() || !List.of("pending", "waiting_balance", "offset").contains(r.state())) throw ApiError.conflict("settle_locked");
        TeamField.Settled m = TeamField.settle(r.base(), r.extra(), r.discount(), r.paid(), r.feeBps(), r.tip(), i.collect().equals(TeamField.LEADER));
        long expense = i.expenseAmount() == null ? 0 : i.expenseAmount();
        // Only a row moving to pending takes it (the CASE below); always set, so the parameter is never an untyped null.
        LocalDate payoutOn = Partner.payoutDate(RustTime.todayKst());
        Sql.on(db, """
                UPDATE settlements SET gross = $2, fee = $3, net = $4, settle_kind = $5, state = $6, collected_amount = $7, office_due = $8,
                                       expense_amount = $9, expense_note = $10, settled_by = $11, settled_at = now(),
                                       payout_date = CASE WHEN $6 = 'pending' THEN COALESCE(payout_date, $12) END
                 WHERE id = $1""", r.settlement(), m.gross(), m.fee(), m.net(), m.kind(), m.state(), m.collected(), m.officeDue(), expense,
                TeamField.note(i.expenseNote(), TeamField.MAX_NOTE_CHARS, "invalid_note"), leader, payoutOn).update();
        BookingEvents.append(db, i.bookingId(), "money", r.state(), m.state(), "pro", leader, null,
                Json.obj("settle_kind", m.kind(), "net", m.net(), "collected", m.collected(), "expense", expense));
    }
}
