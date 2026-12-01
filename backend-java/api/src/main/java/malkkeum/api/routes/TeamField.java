package malkkeum.api.routes;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Features;
import malkkeum.domain.Won;
import malkkeum.domain.booking.Booking.BookingStatus;
import malkkeum.domain.partner.Partner;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The team leader's field flow (M3.4), shared by the team app and console routes: the job's field state (photos with
 * counts, 검수 사인, 추가금, 잔금 request, 방문 안내, settle), the gates every write passes, and the daily settle's money.
 */
public final class TeamField {
    static final int MAX_PHOTOS_PER_SIDE = BookingCore.MAX_REPORT_PHOTOS;
    /** A field extra above this is a typo, not a charge. */
    static final long MAX_EXTRA = 5_000_000L;
    static final int MAX_NOTE_CHARS = 200;
    static final int MAX_SIGNER_CHARS = 40;
    static final List<String> SIDES = List.of("before", "after");
    /** What the customer agrees to by signing (CLEANUS V27 wording); stored with each signature as shown. */
    static final String INSPECTION_NOTICE = "검수를 마쳐 청소 결과를 확인했으며 계약 종료에 동의합니다. 이후에는 A/S를 신청할 수 없습니다.";
    static final String LEADER = "leader";
    static final String OFFICE = "office";

    private TeamField() {}

    /** The team app is off until the developer switches feature.team_app on; the console sections follow it. */
    static void enabled(JdbcClient db) {
        if (!Features.on(db, Features.TEAM_APP)) throw ApiError.notFound();
    }

    /** The leader's own job in the leader's scope (the store-review demo crew sees demo bookings only), else 404. */
    static BookingRow ownJob(JdbcClient db, UUID leader, UUID id) {
        BookingRow b = BookingRow.find(db, id).orElseThrow(ApiError::notFound);
        boolean sameScope = Sql.on(db, "SELECT b.demo = p.demo FROM bookings b, pros p WHERE b.id = $1 AND p.id = $2", id, leader)
                .query(Boolean.class).optional().orElse(false);
        if (!leader.equals(b.proId()) || !sameScope) throw ApiError.notFound();
        return b;
    }

    /** Field writes run on an assigned or done job from its visit day on, until the admin confirms the day's settle. */
    static void fieldOpen(JdbcClient db, BookingRow b) {
        boolean live = b.status() == BookingStatus.TEAM_ASSIGNED.asI16() || b.status() == BookingStatus.COMPLETED.asI16();
        if (!live) throw ApiError.conflict("job_not_active");
        if (b.visitDate().isAfter(RustTime.todayKst())) throw ApiError.conflict("job_not_started");
        if (approved(db, b.id())) throw ApiError.conflict("settle_locked");
    }

    /** What the customer still owes on the job, as the daily settle counts it. */
    static long owed(JdbcClient db, UUID booking) {
        return Sql.on(db, "SELECT GREATEST(0, COALESCE(final_price, list_price, 0) + extra_amount - discount - paid_amount) FROM bookings WHERE id = $1", booking)
                .query(Long.class).single();
    }

    /** A changed 추가금 voids the leader's settle of the job until it is settled again; a confirmed row is never touched. */
    static void unsettle(JdbcClient db, UUID booking) {
        Sql.on(db, "UPDATE settlements SET settled_at = NULL WHERE booking_id = $1 AND settle_approved_at IS NULL", booking).update();
    }

    static boolean approved(JdbcClient db, UUID booking) {
        return Sql.on(db, "SELECT EXISTS (SELECT 1 FROM settlements WHERE booking_id = $1 AND settle_approved_at IS NOT NULL)", booking)
                .query(Boolean.class).single();
    }

    /** A trimmed note of at most {@code max} characters, null when blank. */
    static String note(String raw, int max, String code) {
        if (raw == null) return null;
        String t = raw.strip();
        if (t.codePointCount(0, t.length()) > max || t.codePoints().anyMatch(Character::isISOControl)) throw ApiError.badRequest(code);
        return t.isEmpty() ? null : t;
    }

    /**
     * The stored /files/ paths of upload links, or null when one is not ours. The team app runs on the work host, whose
     * signed links carry that origin, so every allowed origin counts as ours next to the public and former domains.
     */
    static List<String> ownFiles(Config cfg, List<String> urls) {
        List<String> bases = new ArrayList<>(Domains.formerBases);
        bases.addAll(cfg.allowedOrigins());
        return Util.ownUploads(cfg.publicBaseUrl(), bases, urls);
    }

    static void checkExtra(long amount) {
        if (amount < 0 || amount > MAX_EXTRA) throw ApiError.badRequest("invalid_extra");
    }

    private static String at(OffsetDateTime t) { return t == null ? null : t.toInstant().toString(); }

    /** The job's field state; photo paths come out signed (SignJson) under the before / after / photo keys. */
    static Map<String, Object> view(JdbcClient db, UUID booking) {
        Map<String, List<String>> photos = Map.of("before", new ArrayList<>(), "after", new ArrayList<>());
        Sql.on(db, "SELECT side, file FROM job_photos WHERE booking_id = $1 ORDER BY id", booking)
                .query((rs, n) -> photos.get(rs.getString(1)).add(rs.getString(2))).list();
        Object sign = Sql.on(db, "SELECT file, notice, signer_name, signed_at FROM inspection_signs WHERE booking_id = $1", booking)
                .query((rs, n) -> (Object) Json.obj("photo", rs.getString(1), "notice", rs.getString(2), "signer_name", rs.getString(3),
                        "signed_at", at(rs.getObject(4, OffsetDateTime.class))))
                .optional().orElse(null);
        Map<String, Object> out = Sql.on(db, """
                SELECT b.extra_amount, b.extra_note, b.balance_requested_at, b.balance_collect,
                       (SELECT max(e.at) FROM booking_events e WHERE e.booking_id = b.id AND e.kind = 'message' AND e.to_value = 'visit_guide')
                  FROM bookings b WHERE b.id = $1""", booking)
                .query((rs, n) -> Json.obj("extra_amount", rs.getLong(1), "extra_note", rs.getString(2),
                        "balance_requested_at", at(rs.getObject(3, OffsetDateTime.class)), "balance_collect", rs.getString(4),
                        "visit_guide_sent_at", at(rs.getObject(5, OffsetDateTime.class))))
                .single();
        out.put("photos", photos);
        out.put("photo_counts", Json.obj("before", (long) photos.get("before").size(), "after", (long) photos.get("after").size()));
        out.put("inspection", sign);
        out.put("inspection_notice", INSPECTION_NOTICE);
        out.put("settlement", Sql.on(db, "SELECT " + SETTLE_COLS + " FROM settlements st WHERE st.booking_id = $1", booking)
                .query((rs, n) -> (Object) settleJson(rs)).optional().orElse(null));
        return out;
    }

    static final String SETTLE_COLS = """
            st.settle_kind, st.state, st.gross, st.fee, st.net, st.tip, st.collected_amount, st.office_due, st.expense_amount, st.expense_note,
                st.settled_at, st.settle_approved_at, st.payout_id IS NOT NULL""";

    /** One settlement row as SETTLE_COLS reads it (columns 1..13). */
    static Map<String, Object> settleJson(java.sql.ResultSet rs) throws java.sql.SQLException {
        return Json.obj("settle_kind", rs.getString(1), "state", rs.getString(2), "gross", rs.getLong(3), "fee", rs.getLong(4), "net", rs.getLong(5),
                "tip", rs.getLong(6), "collected", rs.getLong(7), "office_due", rs.getLong(8), "expense_amount", rs.getLong(9),
                "expense_note", rs.getString(10), "settled_at", at(rs.getObject(11, OffsetDateTime.class)),
                "approved_at", at(rs.getObject(12, OffsetDateTime.class)), "in_payout", rs.getBoolean(13));
    }

    /** A settled job's money: what the leader's row now says, and the kind and state it moves to. */
    public record Settled(long gross, long fee, long net, long collected, long officeDue, String kind, String state) {}

    /**
     * The daily settle of one job. gross is the job price plus the field extra, the fee is the leader's rate on it, and
     * what the customer still owes is gross less the discount and everything already paid to the office.
     * <ul>
     * <li>office: the office collects (or has) it; the row stays a payout row (office_collected), pending once nothing is
     * owed, else waiting for the balance.</li>
     * <li>leader: the leader kept the cash. The row is a receivable (leader_collected, state offset, never paid out): net is
     * the leader's share less the cash kept, office_due what the leader owes when that is negative. Nothing owed means
     * nothing was collected: 409, so a slip of the finger cannot turn a payout into an offset.</li>
     * </ul>
     */
    public static Settled settle(long base, long extra, long discount, long paid, long feeBps, long tip, boolean leader) {
        long gross = base + extra;
        Partner.Payout p = Partner.payout(new Won(gross), feeBps);
        long share = p.net().value() + tip;
        long owed = Math.max(0, gross - discount - paid);
        if (!leader) return new Settled(gross, p.fee().value(), share, 0, 0, "office_collected", owed == 0 ? "pending" : "waiting_balance");
        if (owed == 0) throw ApiError.conflict("nothing_to_collect");
        long net = share - owed;
        return new Settled(gross, p.fee().value(), net, owed, Math.max(0, -net), "leader_collected", "offset");
    }
}
