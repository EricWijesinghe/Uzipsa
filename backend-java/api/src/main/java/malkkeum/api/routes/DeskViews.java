package malkkeum.api.routes;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The shapes the counselor desk reads (M4.3), built in SQL over the M4.1 call tables: the ring card one desk sees, the
 * company-wide live row, the call detail and the call log row. Field names are counselor's DTOs in snake_case (the desk
 * camel-cases them); statuses and sources are upper case as the desk's enums. Timings are counselor's: a call without a
 * ring for 5 s is "unlocated", a ringing call leaves the live list 90 s after its last signal (CallSignals' window), a
 * call the desk answered stays "talking" up to 2 h without an end signal.
 */
final class DeskViews {
    static final int LOCATE_GRACE_SECS = 5;
    static final int STALE_AFTER_SECS = 2 * 60 * 60;
    static final int RECENT_PREVIOUS_MAX = 10;
    /** Calls older than this are never live (talking calls end by STALE_AFTER at the latest). */
    static final int LIVE_LOOKBACK_SECS = STALE_AFTER_SECS + 60 * 60;

    private DeskViews() {}

    /** Start of today on the office's calendar (Korea). */
    static final String TODAY_START = "(date_trunc('day', now() AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'Asia/Seoul')";

    static String phoneRef(String alias) {
        return "jsonb_build_object('id', " + alias + ".id, 'label', " + alias + ".label, 'number070', " + alias + ".number)";
    }

    /** Our clock's last signal of call c: CallSignals' last_signal_at, else its latest ring, else when it was logged. */
    static final String LAST_SIGNAL = "COALESCE(c.last_signal_at, (SELECT max(r.rang_at) FROM call_rings r WHERE r.call_id = c.id), c.created_at)";

    static final String ANSWERED_PHONE = "(SELECT " + phoneRef("ap") + " FROM desk_phones ap WHERE ap.id = c.answered_phone_id)";

    static final String ANSWERED_NAME = "(SELECT s.name FROM staff s WHERE s.id = c.answered_by)";

    /** The company-wide live row of call c (counselor LiveCall). */
    static final String LIVE = """
            jsonb_build_object('call_id', c.id, 'status', upper(c.status), 'caller_number', c.caller, 'virtual_number', c.virtual_number,
              'brand_name', c.brand_name, 'received_at', c.created_at,
              'unlocated_from', CASE WHEN c.program_answered_at IS NULL AND NOT EXISTS (SELECT 1 FROM call_rings r WHERE r.call_id = c.id)
                                     THEN c.created_at + make_interval(secs => %d) END,
              'visible_until', CASE WHEN c.program_answered_at IS NOT NULL THEN c.program_answered_at + make_interval(secs => %d)
                                    ELSE %s + make_interval(secs => %d) END,
              'current_phone_label', CASE WHEN c.program_answered_at IS NOT NULL THEN (SELECT ap.label FROM desk_phones ap WHERE ap.id = c.answered_phone_id)
                                          ELSE (SELECT p.label FROM call_rings r JOIN desk_phones p ON p.id = r.phone_id WHERE r.call_id = c.id ORDER BY r.rang_at DESC LIMIT 1) END,
              'current_user_name', CASE WHEN c.program_answered_at IS NOT NULL THEN %s
                                        ELSE (SELECT s.name FROM call_rings r JOIN staff s ON s.id = r.staff_id WHERE r.call_id = c.id ORDER BY r.rang_at DESC LIMIT 1) END,
              'answered_at', c.program_answered_at, 'picked_up', c.program_answered_at IS NOT NULL AND c.picked_up)"""
            .formatted(LOCATE_GRACE_SECS, STALE_AFTER_SECS, LAST_SIGNAL, CallSignals.MATCH_WINDOW_SECS, ANSWERED_NAME);

    /** Whether call c is on the live list now: still ringing (or talking) and not past its visible time. */
    static final String IS_LIVE = """
            c.status = 'ringing' AND c.created_at > now() - make_interval(secs => %d)
              AND CASE WHEN c.program_answered_at IS NOT NULL THEN c.program_answered_at + make_interval(secs => %d)
                       ELSE %s + make_interval(secs => %d) END > now()"""
            .formatted(LIVE_LOOKBACK_SECS, STALE_AFTER_SECS, LAST_SIGNAL, CallSignals.MATCH_WINDOW_SECS);

    /** One earlier call of the same number (counselor PreviousCall), from alias p. */
    private static final String PREVIOUS = """
            jsonb_build_object('call_id', p.id, 'started_at', p.started_at, 'status', upper(p.status),
              'answered_by_name', (SELECT s.name FROM staff s WHERE s.id = p.answered_by), 'brand_name', p.brand_name,
              'region_name', p.region_name, 'district', p.district, 'inflow_source_name', p.inflow_source_name,
              'memo', (SELECT m.body FROM call_memos m WHERE m.call_id = p.id))""";

    /** The ring card of call c for the staff member in parameter {ME} (counselor CallCard); see {@link #card(String)}. */
    private static final String CARD = """
            jsonb_build_object('call_id', c.id, 'status', upper(c.status), 'caller_number', c.caller, 'virtual_number', c.virtual_number,
              'brand_id', c.brand_id, 'brand_name', c.brand_name, 'region_id', c.region_code, 'region_name', c.region_name, 'district', c.district,
              'inflow_source_id', c.inflow_source_id, 'inflow_source_name', c.inflow_source_name, 'started_at', c.started_at,
              'my_phone', COALESCE((SELECT %s FROM call_rings r JOIN desk_phones p ON p.id = r.phone_id
                                     WHERE r.call_id = c.id AND r.staff_id = {ME}::uuid ORDER BY r.rang_at DESC LIMIT 1),
                                   CASE WHEN c.program_answered_at IS NOT NULL AND c.answered_by = {ME}::uuid THEN %s END),
              'answered_by_name', %s,
              'answered_via', CASE WHEN c.program_answered_at IS NOT NULL THEN 'KEYPHONE' END,
              'answered_at', c.program_answered_at,
              'answered_phone', CASE WHEN c.program_answered_at IS NOT NULL THEN %s END,
              'picked_up', c.picked_up,
              'today', jsonb_build_object(
                  'same_region_count', CASE WHEN c.region_code IS NOT NULL THEN
                      (SELECT count(*) FROM calls x WHERE x.region_code = c.region_code AND x.started_at >= %s) END,
                  'same_inflow_source_count', CASE WHEN c.inflow_source_id IS NOT NULL THEN
                      (SELECT count(*) FROM calls x WHERE x.inflow_source_id = c.inflow_source_id AND x.started_at >= %s) END),
              'history', CASE WHEN c.caller IS NOT NULL THEN jsonb_build_object(
                  'previous_call_count', (SELECT count(*) FROM calls x WHERE x.caller = c.caller AND x.id < c.id),
                  'recent', (SELECT COALESCE(jsonb_agg(%s ORDER BY p.id DESC), '[]'::jsonb)
                               FROM (SELECT * FROM calls x WHERE x.caller = c.caller AND x.id < c.id ORDER BY x.id DESC LIMIT %d) p)) END)"""
            .formatted(phoneRef("p"), ANSWERED_PHONE, ANSWERED_NAME, ANSWERED_PHONE, TODAY_START, TODAY_START, PREVIOUS, RECENT_PREVIOUS_MAX);

    /** The call log row of call c (counselor CallSummary). */
    static final String SUMMARY = """
            jsonb_build_object('call_id', c.id, 'status', upper(c.status), 'caller_number', c.caller, 'virtual_number', c.virtual_number,
              'brand_id', c.brand_id, 'brand_name', c.brand_name, 'brand_source', upper(c.brand_source),
              'region_id', c.region_code, 'region_name', c.region_name, 'district', c.district,
              'inflow_source_id', c.inflow_source_id, 'inflow_source_name', c.inflow_source_name,
              'started_at', c.started_at, 'connected_at', c.connected_at, 'ended_at', c.ended_at,
              'in_duration_sec', c.in_duration_sec, 'out_duration_sec', c.out_duration_sec,
              'answered_by_user_id', c.answered_by, 'answered_by_name', %s,
              'answered_via', CASE WHEN c.program_answered_at IS NOT NULL THEN 'KEYPHONE' END, 'picked_up', c.picked_up,
              'memo', (SELECT m.body FROM call_memos m WHERE m.call_id = c.id))""".formatted(ANSWERED_NAME);

    /** The full call of c (counselor CallDetail). */
    static final String DETAIL = """
            jsonb_build_object('call_id', c.id, 'status', upper(c.status), 'caller_number', c.caller, 'virtual_number', c.virtual_number,
              'brand_id', c.brand_id, 'brand_name', c.brand_name, 'brand_source', upper(c.brand_source),
              'region_id', c.region_code, 'region_name', c.region_name, 'district', c.district,
              'inflow_source_id', c.inflow_source_id, 'inflow_source_name', c.inflow_source_name,
              'started_at', c.started_at, 'connected_at', c.connected_at, 'ended_at', c.ended_at,
              'in_duration_sec', c.in_duration_sec, 'out_duration_sec', c.out_duration_sec, 'closed_from', c.closed_from,
              'answered_phone', %s, 'answered_by_user_id', c.answered_by, 'answered_by_name', %s,
              'answered_by_source', upper(c.answered_by_source),
              'answered_via', CASE WHEN c.program_answered_at IS NOT NULL THEN 'KEYPHONE' END,
              'inbound_confirmed', false, 'program_answered', c.program_answered_at IS NOT NULL, 'picked_up', c.picked_up,
              'rings', (SELECT COALESCE(jsonb_agg(jsonb_build_object('phone', %s, 'user_id', r.staff_id, 'user_name', s.name, 'rang_at', r.rang_at)
                                 ORDER BY r.rang_at), '[]'::jsonb)
                          FROM call_rings r JOIN desk_phones p ON p.id = r.phone_id LEFT JOIN staff s ON s.id = r.staff_id WHERE r.call_id = c.id),
              'recordings', (SELECT COALESCE(jsonb_agg(jsonb_build_object('id', g.id, 'phone', %s, 'file_name', g.file_name, 'reported_at', g.reported_at)
                                      ORDER BY g.id), '[]'::jsonb)
                               FROM call_recordings g JOIN desk_phones p ON p.id = g.phone_id
                              WHERE g.call_id = c.id AND ($2::uuid IS NULL OR p.staff_id = $2::uuid)),
              'memo', (SELECT jsonb_build_object('content', m.body, 'updated_by_user_id', COALESCE(m.updated_by::text, ''),
                                                 'updated_by_name', COALESCE(s.name, ''), 'updated_at', m.updated_at)
                         FROM call_memos m LEFT JOIN staff s ON s.id = m.updated_by WHERE m.call_id = c.id),
              'same_caller_count', CASE WHEN c.caller IS NULL THEN 0 ELSE (SELECT count(*) FROM calls x WHERE x.caller = c.caller) END)"""
            .formatted(ANSWERED_PHONE, ANSWERED_NAME, phoneRef("p"), phoneRef("p"));

    /**
     * The full call for {@code viewer}: a consultant sees only their own desk's recording names (plan 2.3; a name can
     * carry the caller's number), admins and the developer every desk's.
     */
    static Optional<Object> detail(JdbcClient db, long id, Auth.Caller viewer) {
        UUID own = viewer.role() == Auth.Role.STAFF_CONSULTANT ? viewer.id() : null;
        return Sql.on(db, "SELECT " + DETAIL + "::text FROM calls c WHERE c.id = $1", id, own).query(String.class).optional().map(SerdeJson::parse);
    }

    /** The card SQL with the staff member's id read from parameter {@code param} (e.g. "$2"). */
    static String card(String param) { return CARD.replace("{ME}", param); }

    static Optional<Object> card(JdbcClient db, long id, UUID staff) {
        return Sql.on(db, "SELECT " + card("$2") + "::text FROM calls c WHERE c.id = $1", id, staff).query(String.class).optional().map(SerdeJson::parse);
    }

    /** The live row of call c, empty when it is not on the live list. */
    static Optional<Object> live(JdbcClient db, long id) {
        return Sql.on(db, "SELECT " + LIVE + "::text FROM calls c WHERE c.id = $1 AND " + IS_LIVE, id).query(String.class).optional().map(SerdeJson::parse);
    }

    /** Staff whose desk this call rang on, oldest ring first. */
    static List<UUID> ringStaff(JdbcClient db, long id) {
        return Sql.on(db, "SELECT staff_id FROM call_rings WHERE call_id = $1 AND staff_id IS NOT NULL GROUP BY staff_id ORDER BY min(rang_at)", id)
                .query(UUID.class).list();
    }

    /** Staff holding a card of this call: every desk it rang on, and whoever answered it from the desk program. */
    static List<UUID> cardStaff(JdbcClient db, long id) {
        return Sql.on(db, """
                SELECT staff_id FROM (SELECT staff_id, min(rang_at) AS at FROM call_rings WHERE call_id = $1 AND staff_id IS NOT NULL GROUP BY staff_id
                                      UNION ALL
                                      SELECT answered_by, program_answered_at FROM calls WHERE id = $1 AND program_answered_at IS NOT NULL AND answered_by IS NOT NULL) x
                 GROUP BY staff_id ORDER BY min(at)""", id).query(UUID.class).list();
    }
}
