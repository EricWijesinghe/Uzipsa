package malkkeum.api.routes;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Telephony.CallEnd;
import malkkeum.api.integrations.Telephony.CallStart;
import malkkeum.api.realtime.Notify;
import malkkeum.api.realtime.Recipient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Merges the vendor signals of one call (Delphicom start and end CDRs, Centrex rings) into one calls row, whatever
 * order they arrive in, and applies a resent signal once. Ported from counselor CallSignalService; its single-server
 * CallerLocks became pg_advisory_xact_lock(hashtext(caller)), held to commit, so a second API node waits for the first
 * one's row instead of splitting the call. The desk program's own answered/ended signals (M4.3, DeskCallRoutes) take the
 * same lock; a call the desk said it answered stays answered whatever the end CDR says, and keeps that keyphone.
 * Centrex inbound-history reconciliation is not ported: without the desk, answered/missed is the end CDR's connect time.
 */
@Component
public class CallSignals {
    private static final Logger LOG = LoggerFactory.getLogger(CallSignals.class);
    /** Signals of one caller within this long after the call's last signal (our clock) are the same call. */
    static final int MATCH_WINDOW_SECS = 90;
    /** An end CDR's call start and our call's start may differ by the ring delay and the two clocks. */
    static final int CDR_START_TOLERANCE_SECS = 120;
    /** Start and end CDR times are Delphicom's clock: a call starting a little after the end time is still the same. */
    static final int CLOCK_TOLERANCE_SECS = 60;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Notify notify;
    private final DeskEvents desk;

    public CallSignals(JdbcClient db, TransactionTemplate tx, Notify notify, DeskEvents desk) {
        this.db = db;
        this.tx = tx;
        this.notify = notify;
        this.desk = desk;
    }

    public enum Source {
        DELPHICOM_START("delphicom_start"), DELPHICOM_END("delphicom_end"), CENTREX_RING("centrex_ring");

        final String code;

        Source(String code) { this.code = code; }
    }

    public record Ring(long phoneId, String caller) {}

    /**
     * Logs the signal and merges it under the caller's lock in one transaction; the call id, or empty when the merge
     * failed. A failure still keeps the raw signal (result failed) so it can be replayed; the vendor is told OK either
     * way, as counselor did: the spec says nothing of resends.
     */
    public Optional<Long> apply(Source source, Map<String, String> raw, String ip, String caller, Long phoneId, Object signal) {
        Long call;
        try {
            call = tx.execute(s -> {
                lock("call:" + (caller == null ? "" : caller));
                // An end CDR whose caller differs from its start's (withheld on one, known on the other) takes another
                // caller lock; the CDR id lock keeps that pair apart too. Always taken second, so no lock-order cycle.
                switch (signal) {
                    case CallStart st -> lock("cdr:" + st.callid());
                    case CallEnd e -> lock("cdr:" + e.seq());
                    default -> { }
                }
                Long id = switch (signal) {
                    case CallStart st -> onStart(st);
                    case Ring r -> onRing(r);
                    case CallEnd e -> onEnd(e);
                    default -> throw new IllegalArgumentException("unknown signal");
                };
                event(source, raw, ip, id, phoneId, "processed", null);
                return id;
            });
        } catch (RuntimeException e) {
            LOG.error("call signal not merged source={}", source.code, e);
            event(source, raw, ip, null, phoneId, "failed", e.getClass().getSimpleName());
            return Optional.empty();
        }
        notify.send(Recipient.STAFF, "call.updated", Json.obj("call_id", call, "signal", source.code));
        // The counselor desk's ring card and live row, after the commit.
        desk.afterSignal(source, call, phoneId);
        return Optional.of(call);
    }

    private void lock(String key) { Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext($1))", key).query((rs, n) -> 0).single(); }

    /** An accepted request whose content was refused (a missing field, a switched-off keyphone): kept for the log. */
    public void rejected(Source source, Map<String, String> raw, String ip, Long phoneId, String why) {
        event(source, raw, ip, null, phoneId, "rejected", why);
    }

    private void event(Source source, Map<String, String> raw, String ip, Long call, Long phone, String result, String error) {
        Sql.on(db, "INSERT INTO call_events (source, raw, remote_ip, call_id, phone_id, result, error) VALUES ($1, $2, $3, $4, $5, $6, $7)",
                source.code, Sql.jsonb(raw), ip, call, phone, result, error).update();
    }

    Long onStart(CallStart s) {
        Optional<Long> dup = id("SELECT id FROM calls WHERE delphicom_callid = $1", s.callid());
        if (dup.isPresent()) return dup.get();
        // A hung-up-at-once call can have its end CDR merged first: fill that call rather than open a ringing one that
        // no end CDR would ever close.
        Optional<Long> ended = endedFirst(s);
        if (ended.isPresent()) {
            attachStart(ended.get(), s);
            return ended.get();
        }
        // Never onto a call that already has a callid: a customer who hangs up and redials is a new call.
        long call = openCall(s.caller(), true).orElseGet(() -> insert(s.caller(), s.startedAt()));
        attachStart(call, s);
        signalled(call);
        return call;
    }

    Long onRing(Ring r) {
        // Before the CDR it starts as a brand-unknown call and the CDR joins it; a call that bypassed the 050 stays so.
        long call = openCall(r.caller(), false).orElseGet(() -> insert(r.caller(), null));
        // One row per keyphone: a repeated callback, or the hunt group coming round again, keeps the first ring.
        Sql.on(db, """
                INSERT INTO call_rings (call_id, phone_id, staff_id) SELECT $1, id, staff_id FROM desk_phones WHERE id = $2
                ON CONFLICT (call_id, phone_id) DO NOTHING""", call, r.phoneId()).update();
        // A ring again is a signal too, or a long-ringing call would fall out of the window and split.
        signalled(call);
        return call;
    }

    Long onEnd(CallEnd e) {
        Optional<Long> dup = id("SELECT id FROM calls WHERE delphicom_seq = $1", e.seq());
        if (dup.isPresent()) return dup.get();
        // The spec does not say whether seq equals the start's callid: try it, but only on a call that cannot be another.
        long call = id("SELECT id FROM calls WHERE delphicom_callid = $1 AND delphicom_seq IS NULL AND " + SAME_CALL, e.seq(), e.caller(), e.virtualNumber())
                .or(() -> callToEnd(e))
                // Neither the start nor a ring arrived: keep the end CDR alone rather than lose a missed call.
                .orElseGet(() -> insert(e.caller(), e.startedAt()));
        fillNumber(call, e.virtualNumber());
        Sql.on(db, """
                UPDATE calls SET delphicom_seq = $2, connected_at = COALESCE($3::timestamptz, program_answered_at), ended_at = $4::timestamptz,
                       in_duration_sec = $5::int, out_duration_sec = COALESCE($6::int, out_duration_sec), closed_from = $7::text, end_cause = $8::text,
                       status = CASE WHEN $3::timestamptz IS NULL AND program_answered_at IS NULL THEN 'missed' ELSE 'answered' END
                 WHERE id = $1""", call, e.seq(), e.connectedAt(), e.endedAt(), e.inDurationSec(), e.outDurationSec(), e.closedFrom(), e.cause()).update();
        // The desk program reported which keyphone answered: that beats "where it rang last".
        boolean deskAnswered = Sql.on(db, "SELECT program_answered_at IS NOT NULL FROM calls WHERE id = $1", call).query(Boolean.class).single();
        if (e.connectedAt() != null && !deskAnswered) {
            // Answered where it rang last; a person's correction of who answered stays.
            Sql.on(db, """
                    UPDATE calls c SET answered_phone_id = r.phone_id,
                           answered_by = CASE WHEN c.answered_by_source = 'manual' THEN c.answered_by ELSE r.staff_id END,
                           answered_by_source = CASE WHEN c.answered_by_source = 'manual' THEN 'manual' ELSE 'auto' END
                      FROM (SELECT phone_id, staff_id FROM call_rings WHERE call_id = $1 ORDER BY rang_at DESC LIMIT 1) r
                     WHERE c.id = $1""", call).update();
        }
        return call;
    }

    /** Unknown on either side is not a difference (a withheld number, a 050 not yet known). Takes $2 caller, $3 number. */
    private static final String SAME_CALL = "($2::text IS NULL OR caller IS NULL OR caller = $2) AND ($3::text IS NULL OR virtual_number IS NULL OR virtual_number = $3)";

    /** Our clock's last signal: last_signal_at, else the latest ring after the start, else the start. */
    private static final String LAST_SIGNAL = """
            COALESCE(c.last_signal_at, (SELECT max(rang_at) FROM call_rings r WHERE r.call_id = c.id AND r.rang_at > c.started_at), c.started_at)""";

    /** The caller's ringing call whose last signal is inside the window; a withheld number only when exactly one is. */
    private Optional<Long> openCall(String caller, boolean withoutCallidOnly) {
        // Split by case so calls_ringing_idx serves both (IS NOT DISTINCT FROM cannot use an index).
        String who = caller == null ? "c.caller IS NULL AND $1::text IS NULL" : "c.caller = $1::text";
        var ids = Sql.on(db, "SELECT c.id FROM calls c WHERE " + who + " AND c.status = 'ringing'"
                + " AND (NOT $2 OR c.delphicom_callid IS NULL) AND " + LAST_SIGNAL + " >= now() - make_interval(secs => $3)"
                + " ORDER BY c.id DESC LIMIT 2", caller, withoutCallidOnly, MATCH_WINDOW_SECS).query(Long.class).list();
        if (caller == null && ids.size() != 1) return Optional.empty();
        return ids.stream().findFirst();
    }

    /** The open call an end CDR closes: same caller, no end yet, the same 050, and the nearest start within tolerance. */
    private Optional<Long> callToEnd(CallEnd e) {
        if (e.caller() == null) return Optional.empty();
        return id("""
                SELECT id FROM (SELECT * FROM calls WHERE caller = $1 AND delphicom_seq IS NULL ORDER BY id DESC LIMIT 5) c
                 WHERE c.status IN ('ringing', 'unknown') AND (c.virtual_number IS NULL OR c.virtual_number = $2)
                   AND ($3::timestamptz IS NULL OR c.started_at <= $3::timestamptz + make_interval(secs => $5))
                   AND ($4::timestamptz IS NULL OR abs(extract(epoch FROM c.started_at - $4::timestamptz)) <= $6)
                 ORDER BY CASE WHEN $4::timestamptz IS NULL THEN 0 ELSE abs(extract(epoch FROM c.started_at - $4::timestamptz)) END, c.id DESC
                 LIMIT 1""", e.caller(), e.virtualNumber(), e.endedAt(), e.startedAt(), CLOCK_TOLERANCE_SECS, CDR_START_TOLERANCE_SECS);
    }

    /** The call an end CDR closed before this start CDR: by seq = callid, else same caller ended after this start began. */
    private Optional<Long> endedFirst(CallStart s) {
        Optional<Long> bySeq = id("SELECT id FROM calls WHERE delphicom_seq = $1 AND delphicom_callid IS NULL AND " + SAME_CALL,
                s.callid(), s.caller(), s.virtualNumber());
        if (bySeq.isPresent() || s.caller() == null || s.startedAt() == null) return bySeq;
        return id("""
                SELECT id FROM (SELECT * FROM calls WHERE caller = $1 AND delphicom_callid IS NULL AND delphicom_seq IS NOT NULL ORDER BY id DESC LIMIT 5) c
                 WHERE (c.virtual_number IS NULL OR c.virtual_number = $2) AND c.ended_at IS NOT NULL AND $3::timestamptz <= c.ended_at
                   AND abs(extract(epoch FROM c.started_at - $3::timestamptz)) <= $4
                 ORDER BY abs(extract(epoch FROM c.started_at - $3::timestamptz)), c.id DESC LIMIT 1""", s.caller(), s.virtualNumber(), s.startedAt(), CDR_START_TOLERANCE_SECS);
    }

    private void attachStart(long call, CallStart s) {
        Sql.on(db, "UPDATE calls SET delphicom_callid = $2, started_at = LEAST(started_at, COALESCE($3::timestamptz, started_at)) WHERE id = $1",
                call, s.callid(), s.startedAt()).update();
        fillNumber(call, s.virtualNumber());
    }

    /**
     * The 050 and, from its current active mapping, brand, region (with district) and source: only values not yet set,
     * so an admin changing the mapping between the start and end CDR leaves one call with one set; a manual brand stays.
     */
    private void fillNumber(long call, String number) {
        Sql.on(db, """
                UPDATE calls c SET virtual_number = COALESCE(c.virtual_number, $2),
                       brand_id = CASE WHEN fill_brand THEN m.brand_id ELSE c.brand_id END,
                       brand_name = CASE WHEN fill_brand THEN m.brand_name ELSE c.brand_name END,
                       brand_source = CASE WHEN fill_brand THEN 'auto' ELSE c.brand_source END,
                       region_code = CASE WHEN fill_region THEN m.region_code ELSE c.region_code END,
                       region_name = CASE WHEN fill_region THEN m.region_name ELSE c.region_name END,
                       district = CASE WHEN fill_region THEN m.district ELSE c.district END,
                       inflow_source_id = CASE WHEN fill_source THEN m.source_id ELSE c.inflow_source_id END,
                       inflow_source_name = CASE WHEN fill_source THEN m.source_name ELSE c.inflow_source_name END
                  FROM (SELECT b.id AS brand_id, b.name AS brand_name, r.code AS region_code, r.name AS region_name, v.district,
                               s.id AS source_id, s.name AS source_name,
                               x.brand_source IS DISTINCT FROM 'manual' AND x.brand_name IS NULL AND b.id IS NOT NULL AS fill_brand,
                               x.region_name IS NULL AND r.code IS NOT NULL AS fill_region,
                               x.inflow_source_name IS NULL AND s.id IS NOT NULL AS fill_source
                          FROM calls x
                          LEFT JOIN virtual_numbers v ON v.number = $2 AND v.active
                          LEFT JOIN brands b ON b.id = v.brand_id
                          LEFT JOIN regions r ON r.code = v.region_code
                          LEFT JOIN inflow_sources s ON s.id = v.inflow_source_id
                         WHERE x.id = $1) m
                 WHERE c.id = $1""", call, number).update();
    }

    private long insert(String caller, OffsetDateTime startedAt) {
        return Sql.on(db, "INSERT INTO calls (caller, started_at) VALUES ($1::text, COALESCE($2::timestamptz, now())) RETURNING id", caller, startedAt)
                .query(Long.class).single();
    }

    /** A later-processed earlier signal never moves the time back. */
    private void signalled(long call) {
        Sql.on(db, "UPDATE calls SET last_signal_at = now() WHERE id = $1 AND (last_signal_at IS NULL OR last_signal_at < now())", call).update();
    }

    private Optional<Long> id(String sql, Object... args) { return Sql.on(db, sql, args).query(Long.class).optional(); }
}
