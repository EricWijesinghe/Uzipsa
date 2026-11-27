package malkkeum.api.routes;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.Sql;
import malkkeum.api.uploads.Uploads;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Booking helpers shared by the booking routes and jobs. rust: util.rs (the booking part). */
public final class Util {
    private static final Logger LOG = LoggerFactory.getLogger(Util.class);
    /** SQL equivalent of today_kst; never bare current_date (it follows the DB timezone). */
    public static final String KST_TODAY = "(now() AT TIME ZONE 'Asia/Seoul')::date";
    /** SQL: when a booking's visit starts (its date and start hour, KST), as a timestamptz. */
    public static final String VISIT_START = "((visit_date + make_interval(hours => start_hour::int)) AT TIME ZONE 'Asia/Seoul')";
    /** SQL: an open payment request that can no longer be paid: past its deadline, or its visit has started. Never NULL. */
    public static final String PAY_REQUEST_LAPSED =
            "(COALESCE(pay_due_at <= now(), FALSE) OR ((visit_date + make_interval(hours => start_hour::int)) AT TIME ZONE 'Asia/Seoul') <= now())";
    /** Whether booking b holds a seat in its slot: paid (and later) bookings, and payment requests still payable. */
    public static final String HOLDS_SEAT = "(b.status >= 1 OR (b.status = 0 AND b.final_price IS NOT NULL AND (b.pay_due_at IS NULL OR b.pay_due_at > now())))";
    static final int MAX_NOTE_CHARS = 300;
    static final List<String> NOTE_KEYS = List.of("entry", "parking", "other");
    private static final long U32_MAX = 0xFFFF_FFFFL;
    /** Origins of the former domains, set once at start (Domains.withFormerOrigins). rust: FORMER_BASES. */
    static volatile List<String> formerBases = List.of();

    private Util() {}

    /** Seats used and the slot capacity (null: no limit). */
    public record SlotCount(long used, Long capacity) {}

    /** A post-commit side effect: a failure is logged, never returned. rust: best_effort. */
    public static void bestEffort(String what, Runnable f) {
        try {
            f.run();
        } catch (RuntimeException e) {
            LOG.warn("post-commit side effect failed what={} error={}", what, e.toString());
        }
    }

    /**
     * Takes the slot lock for the rest of the transaction and counts what holds seats: live bookings, planned
     * subscription visits and waitlist offers. {@code except} leaves out one booking or subscription visit id.
     */
    public static SlotCount lockAndCountSlot(JdbcClient tx, LocalDate date, int hour, UUID except) {
        Sql.on(tx, "SELECT pg_advisory_xact_lock(hashtext($1))", "slot:" + date + ":" + hour).query(String.class).optional();
        long used = Sql.on(tx, "SELECT count(*) FROM bookings b WHERE b.visit_date = $1 AND b.start_hour = $2 AND " + HOLDS_SEAT
                + " AND ($3::uuid IS NULL OR b.id <> $3)", date, (short) hour, except).query(Long.class).single();
        long planned = Sql.on(tx, """
                SELECT count(*) FROM subscription_visits v JOIN subscriptions s ON s.id = v.subscription_id
                         WHERE v.state = 'planned' AND s.status = 'active' AND v.visit_date = $1 AND v.start_hour = $2 AND ($3::uuid IS NULL OR v.id <> $3)""",
                date, (short) hour, except).query(Long.class).single();
        long holds = Sql.on(tx, """
                SELECT count(*) FROM waitlist_entries WHERE status = 'offered' AND offer_expires_at > now()
                           AND visit_date = $1 AND start_hour <= $2 AND end_hour > $2""", date, (short) hour).query(Long.class).single();
        Long cap = Sql.on(tx, "SELECT capacity FROM slot_capacity WHERE start_hour = $1", (short) hour)
                .query((rs, n) -> {
                    long c = rs.getLong(1);
                    return rs.wasNull() ? null : (Long) Math.max(c, 0L);
                }).optional().orElse(null);
        return new SlotCount(Math.min(used + planned + holds, U32_MAX), cap);
    }

    /** Keeps only the known note fields, as bounded trimmed strings; null when any is not a short string. */
    public static Map<String, Object> sanitizeNotes(Object v) {
        Map<String, Object> out = new TreeMap<>();
        for (String key : NOTE_KEYS) {
            Object x = v instanceof Map<?, ?> m ? m.get(key) : null;
            if (x == null) continue;
            if (!(x instanceof String s) || s.codePointCount(0, s.length()) > MAX_NOTE_CHARS) return null;
            out.put(key, malkkeum.api.core.RustStr.trim(s));
        }
        return out;
    }

    /** Stored form of one of our upload URLs (/files/<32 hex>.<ext>), or null. rust: own_upload. */
    public static String ownUpload(String base, List<String> former, String url) {
        String path = url;
        if (url.startsWith(base)) {
            path = url.substring(base.length());
        } else {
            for (String b : former) {
                if (url.startsWith(b)) {
                    path = url.substring(b.length());
                    break;
                }
            }
        }
        if (path.startsWith("/v1")) path = path.substring(3);
        if (!path.startsWith("/files/")) return null;
        String name = path.substring("/files/".length());
        int q = name.indexOf('?');
        if (q >= 0) name = name.substring(0, q);
        int dot = name.indexOf('.');
        if (dot < 0) return null;
        String stem = name.substring(0, dot);
        String ext = name.substring(dot + 1);
        boolean ok = stem.length() == 32 && stem.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))
                && Uploads.IMAGE_EXTS.contains(ext);
        return ok ? "/files/" + name : null;
    }

    /** Stored paths for a list of upload URLs; null if any entry is not one of ours. */
    public static List<String> ownUploads(String base, List<String> urls) { return ownUploads(base, formerBases, urls); }

    public static List<String> ownUploads(String base, List<String> former, List<String> urls) {
        List<String> out = new ArrayList<>(urls.size());
        for (String u : urls) {
            String p = ownUpload(base, former, u);
            if (p == null) return null;
            out.add(p);
        }
        return out;
    }

    /** uploads::owned: every named file exists and (with an owner) belongs to it. */
    public static boolean uploadsOwned(JdbcClient db, UUID owner, List<String> paths) {
        String[] names = paths.stream().map(p -> p.startsWith("/files/") ? p.substring(7) : p).distinct().toArray(String[]::new);
        long found = Sql.on(db, "SELECT count(DISTINCT file) FROM uploads WHERE file = ANY($1) AND ($2::uuid IS NULL OR owner_id = $2)", names, owner)
                .query(Long.class).single();
        return found == names.length;
    }

    /** uploads::owned_by_team: files uploaded by the pro or by anyone on the pro's team. */
    public static boolean uploadsOwnedByTeam(JdbcClient db, UUID pro, List<String> paths) {
        String[] names = paths.stream().map(p -> p.startsWith("/files/") ? p.substring(7) : p).distinct().toArray(String[]::new);
        long found = Sql.on(db, """
                SELECT count(DISTINCT file) FROM uploads WHERE file = ANY($1)
                           AND (owner_id = $2 OR owner_id IN (SELECT id FROM team_members WHERE pro_id = $2))""", names, pro)
                .query(Long.class).single();
        return found == names.length;
    }
}
