package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Telephony;
import malkkeum.api.security.Auth;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The counselor desk's calls (M4.3, staff rank, behind feature.call_desk): the live snapshot, the call log and its
 * by-caller search, one call, the memo (one per call, the last save wins as on the desk, every text kept as a revision
 * of M4.1's memo history), brand and answered-by corrections, recording names, and the keyphone program's own
 * answered/ended signals (counselor CallProgramService), which M4.1 left to the desk.
 */
@RestController
public class DeskCallRoutes {
    static final int PAGE_DEFAULT = 50;
    static final int PAGE_MAX = 100;
    static final int GROUP_CALLS_MAX = 50;
    static final int QUERY_MAX = 50;
    static final int FILE_NAME_MAX = 200;
    /** The desk resends an unanswered "answered" for a while: a repeat inside this is the same report. */
    static final int REPEAT_WINDOW_SECS = 30;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final DeskRoutes desk;
    private final DeskEvents events;

    public DeskCallRoutes(JdbcClient db, TransactionTemplate tx, DeskRoutes desk, DeskEvents events) {
        this.db = db;
        this.tx = tx;
        this.desk = desk;
        this.events = events;
    }

    private Object json(String sql, Object... args) { return SerdeJson.parse(Sql.on(db, sql, args).query(String.class).single()); }

    private Object detail(Auth.Caller a, long id) { return DeskViews.detail(db, id, a).orElseThrow(ApiError::notFound); }

    private long existingCall(String idText) {
        long id = DeskRoutes.pathId(idText);
        if (Sql.on(db, "SELECT count(*) FROM calls WHERE id = $1", id).query(Long.class).single() == 0) throw ApiError.notFound();
        return id;
    }

    // ------------------------------------------------------------------ live

    /** What is ringing or talking now, and the cards of this desk among them (on connect and after a resync). */
    @GetMapping("/v1/desk/calls/live")
    public ResponseEntity<byte[]> live(HttpServletRequest req) {
        Auth.Caller a = desk.staff(req);
        return Http.json(200, json("""
                SELECT jsonb_build_object('server_time', now(),
                  'live', (SELECT COALESCE(jsonb_agg(%s ORDER BY c.id), '[]'::jsonb) FROM calls c WHERE %s),
                  'my_cards', (SELECT COALESCE(jsonb_agg(%s ORDER BY c.id), '[]'::jsonb) FROM calls c WHERE %s
                                 AND ((c.program_answered_at IS NOT NULL AND c.answered_by = $1::uuid)
                                      OR EXISTS (SELECT 1 FROM call_rings r WHERE r.call_id = c.id AND r.staff_id = $1::uuid))))::text"""
                .formatted(DeskViews.LIVE, DeskViews.IS_LIVE, DeskViews.card("$1"), DeskViews.IS_LIVE), a.id()));
    }

    // ------------------------------------------------------------------ log and search

    /** The WHERE of a log search with its arguments; counselor CallSearchCondition. */
    record Search(String where, List<Object> args) {}

    static Search search(Query q, UUID me) {
        List<String> and = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        java.util.function.Function<Object, String> arg = v -> {
            args.add(v);
            return "$" + args.size();
        };
        String text = q.opt("q").map(String::strip).filter(s -> !s.isEmpty()).orElse(null);
        if (text != null) {
            if (text.length() > QUERY_MAX) throw ApiError.badRequest("call_search_too_long");
            String digits = text.replaceAll("[^0-9]", "");
            if (text.matches("[0-9\\- ]+") && digits.length() >= 2) {
                String p = arg.apply("%" + digits + "%");
                and.add("(c.caller LIKE " + p + " OR c.virtual_number LIKE " + p + ")");
            } else {
                String p = arg.apply("%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
                and.add("(EXISTS (SELECT 1 FROM call_memos mm WHERE mm.call_id = c.id AND mm.body ILIKE " + p + " ESCAPE '!')"
                        + " OR c.brand_name ILIKE " + p + " ESCAPE '!' OR c.region_name ILIKE " + p + " ESCAPE '!' OR c.district ILIKE " + p + " ESCAPE '!'"
                        + " OR EXISTS (SELECT 1 FROM staff ss WHERE ss.id = c.answered_by AND ss.name ILIKE " + p + " ESCAPE '!'))");
            }
        }
        if (q.optBool("unbranded").orElse(false)) and.add("c.brand_id IS NULL");
        else q.optI64("brand_id").ifPresent(v -> and.add("c.brand_id = " + arg.apply(v)));
        Optional<UUID> answered = q.optBool("mine").orElse(false) ? Optional.of(me)
                : q.opt("answered_by_user_id").map(s -> Auth.parseUuid(s).orElseThrow(() -> ApiError.badRequest("invalid_user")));
        answered.ifPresent(v -> and.add("c.answered_by = " + arg.apply(v) + "::uuid"));
        q.opt("status").ifPresent(s -> {
            String st = s.toLowerCase(java.util.Locale.ROOT);
            if (!List.of("ringing", "answered", "missed", "unknown").contains(st)) throw ApiError.badRequest("invalid_status");
            and.add("c.status = " + arg.apply(st));
        });
        LocalDate from = date(q, "from");
        LocalDate to = date(q, "to");
        if (from != null && to != null && from.isAfter(to)) throw ApiError.badRequest("call_period_invalid");
        if (from != null) and.add("c.started_at >= (" + arg.apply(from) + "::date::timestamp AT TIME ZONE 'Asia/Seoul')");
        if (to != null) and.add("c.started_at < ((" + arg.apply(to) + "::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul')");
        q.opt("caller_number").filter(s -> !s.isBlank()).ifPresent(s -> {
            String caller = Telephony.normalizeCaller(s);
            if (caller == null) throw ApiError.badRequest("caller_number_invalid");
            and.add("c.caller = " + arg.apply(caller));
        });
        q.opt("region_id").filter(s -> !s.isBlank()).ifPresent(v -> and.add("c.region_code = " + arg.apply(v)));
        q.opt("district").map(String::strip).filter(s -> !s.isEmpty()).ifPresent(v -> and.add("c.district = " + arg.apply(v)));
        q.optI64("inflow_source_id").ifPresent(v -> and.add("c.inflow_source_id = " + arg.apply(v)));
        return new Search(and.isEmpty() ? "TRUE" : String.join(" AND ", and), args);
    }

    private static LocalDate date(Query q, String key) {
        try {
            return q.opt(key).filter(s -> !s.isBlank()).map(LocalDate::parse).orElse(null);
        } catch (DateTimeParseException e) {
            throw ApiError.badRequest("invalid_request");
        }
    }

    record Page(int page, int size) {
        static Page of(Query q) {
            long page = q.optI64("page").orElse(0L);
            long size = q.optI64("size").orElse((long) PAGE_DEFAULT);
            if (page < 0 || size < 1 || size > PAGE_MAX) throw ApiError.badRequest("invalid_request");
            return new Page((int) page, (int) size);
        }

        Map<String, Object> wrap(long total, Object content) {
            int pages = (int) ((total + size - 1) / size);
            return Json.obj("current_page", page, "total_pages", pages, "total_elements", total, "size", size, "first", page == 0,
                    "last", page >= pages - 1, "has_next", page < pages - 1, "has_previous", page > 0, "content", content);
        }
    }

    private Object[] withPaging(Search s, Page p) {
        List<Object> all = new ArrayList<>(s.args());
        all.add(p.size());
        all.add((long) p.page() * p.size());
        return all.toArray();
    }

    @GetMapping("/v1/desk/calls")
    public ResponseEntity<byte[]> calls(HttpServletRequest req) {
        Auth.Caller a = desk.staff(req);
        Query q = Query.parse(req.getQueryString());
        Search s = search(q, a.id());
        Page p = Page.of(q);
        long total = Sql.on(db, "SELECT count(*) FROM calls c WHERE " + s.where(), s.args().toArray()).query(Long.class).single();
        int n = s.args().size();
        Object content = json("SELECT COALESCE(jsonb_agg(" + DeskViews.SUMMARY + " ORDER BY c.id DESC), '[]'::jsonb)::text FROM (SELECT * FROM calls c WHERE "
                + s.where() + " ORDER BY c.id DESC LIMIT $" + (n + 1) + " OFFSET $" + (n + 2) + ") c", withPaging(s, p));
        return Http.json(200, p.wrap(total, content));
    }

    /** The log grouped by customer number, the group with the newest matching call first. */
    @GetMapping("/v1/desk/calls/by-caller")
    public ResponseEntity<byte[]> byCaller(HttpServletRequest req) {
        Auth.Caller a = desk.staff(req);
        Query q = Query.parse(req.getQueryString());
        Search s = search(q, a.id());
        Page p = Page.of(q);
        String matched = "matched AS (SELECT c.* FROM calls c WHERE " + s.where() + ")";
        long total = Sql.on(db, "WITH " + matched + " SELECT count(DISTINCT COALESCE(caller, '')) FROM matched", s.args().toArray()).query(Long.class).single();
        int n = s.args().size();
        Object content = json("WITH " + matched + """
                , g AS (SELECT caller, count(*) AS hits, max(id) AS last_id, max(started_at) AS last_at FROM matched GROUP BY caller)
                SELECT COALESCE(jsonb_agg(x.j ORDER BY x.last_id DESC), '[]'::jsonb)::text FROM (
                  SELECT g.last_id, jsonb_build_object('caller_number', g.caller,
                    'total_call_count', (SELECT count(*) FROM calls t WHERE t.caller IS NOT DISTINCT FROM g.caller),
                    'matched_count', g.hits, 'last_call_at', g.last_at,
                    'last_region_id', l.region_code, 'last_region_name', l.region_name, 'last_district', l.district,
                    'agent_names', (SELECT COALESCE(jsonb_agg(DISTINCT st.name), '[]'::jsonb) FROM matched mt JOIN staff st ON st.id = mt.answered_by
                                     WHERE mt.caller IS NOT DISTINCT FROM g.caller),
                    'calls', (SELECT COALESCE(jsonb_agg(%s ORDER BY c.id DESC), '[]'::jsonb)
                                FROM (SELECT * FROM matched mt WHERE mt.caller IS NOT DISTINCT FROM g.caller ORDER BY mt.id DESC LIMIT %d) c)) AS j
                    FROM g JOIN calls l ON l.id = g.last_id ORDER BY g.last_id DESC LIMIT $%d OFFSET $%d) x"""
                .formatted(DeskViews.SUMMARY, GROUP_CALLS_MAX, n + 1, n + 2), withPaging(s, p));
        return Http.json(200, p.wrap(total, content));
    }

    @GetMapping("/v1/desk/calls/{id}")
    public ResponseEntity<byte[]> call(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = desk.staff(req);
        return Http.json(200, detail(a, DeskRoutes.pathId(idText)));
    }

    // ------------------------------------------------------------------ edits

    @JsonNaming(SnakeCaseStrategy.class)
    record MemoInput(@Req String content) {}

    /**
     * The desk's memo save: the last save wins, as on the desk (it saves while the counselor types), and each text is a
     * new revision of M4.1's memo history, audited. Saves by the author of the latest revision within
     * {@link #MEMO_MERGE_SECONDS} of it rewrite that revision in place, unaudited: one typed memo is one revision, not
     * one per pause. A blank memo on a call without one stays none (answers null).
     */
    @PutMapping("/v1/desk/calls/{id}/memo")
    public ResponseEntity<byte[]> memo(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = desk.staff(req);
        long id = existingCall(idText);
        String body = StaffRoutes.strict(req, MemoInput.class).content().strip();
        if (body.codePointCount(0, body.length()) > CallDeskRoutes.MEMO_MAX) throw ApiError.badRequest("call_memo_too_long");
        Integer current = Sql.on(db, "SELECT revision FROM call_memos WHERE call_id = $1", id).query(Integer.class).list().stream().findFirst().orElse(null);
        if (current == null && body.isEmpty()) return Http.json(200, null);
        if (!continueRevision(id, body, a.id())) {
            // Two desks saving at once: the loser rereads the revision and saves over it (last write wins).
            boolean saved = false;
            for (int attempt = 0; attempt < 3 && !saved; attempt++) {
                int base = Sql.on(db, "SELECT revision FROM call_memos WHERE call_id = $1", id).query(Integer.class).list().stream().findFirst().orElse(0);
                saved = CallDeskRoutes.writeMemo(db, id, body, base, a.id());
            }
            if (!saved) throw ApiError.conflict("memo_changed");
            Ops.audit(db, a.role().asStr(), a.id(), "call.memo", Long.toString(id), Json.obj("via", "desk"));
        }
        events.updated(id);
        return Http.json(200, json("""
                SELECT jsonb_build_object('content', m.body, 'updated_by_user_id', COALESCE(m.updated_by::text, ''), 'updated_by_name', COALESCE(s.name, ''),
                         'updated_at', m.updated_at)::text FROM call_memos m LEFT JOIN staff s ON s.id = m.updated_by WHERE m.call_id = $1""", id));
    }

    static final int MEMO_MERGE_SECONDS = 60;

    /** Rewrites the latest revision when {@code by} wrote it less than {@link #MEMO_MERGE_SECONDS} ago; false otherwise. */
    private boolean continueRevision(long id, String body, UUID by) {
        return Sql.on(db, """
                WITH latest AS (UPDATE call_memo_revisions r SET body = $2
                                 WHERE r.call_id = $1 AND r.written_by = $3 AND r.written_at > now() - $4 * interval '1 second'
                                   AND r.revision = (SELECT revision FROM call_memos WHERE call_id = $1)
                                RETURNING r.call_id, r.revision)
                UPDATE call_memos m SET body = $2, updated_by = $3, updated_at = now() FROM latest
                 WHERE m.call_id = latest.call_id AND m.revision = latest.revision""",
                id, body, by, MEMO_MERGE_SECONDS).update() > 0;
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record BrandInput(@Req Long brandId) {}

    /** A person names the brand (a call that came round the 050s has none): kept over any later automatic one. */
    @PutMapping("/v1/desk/calls/{id}/brand")
    public ResponseEntity<byte[]> brand(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = desk.staff(req);
        long id = existingCall(idText);
        long brand = StaffRoutes.strict(req, BrandInput.class).brandId();
        int n = Sql.on(db, """
                UPDATE calls c SET brand_id = b.id, brand_name = b.name, brand_source = 'manual' FROM brands b
                 WHERE c.id = $1 AND b.id = $2 AND b.active""", id, brand).update();
        if (n == 0) throw ApiError.badRequest("brand_not_found");
        Ops.audit(db, a.role().asStr(), a.id(), "call.brand", Long.toString(id), Json.obj("brand_id", brand));
        events.updated(id);
        return Http.json(200, detail(a, id));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record AnsweredByInput(@Req String userId) {}

    @PutMapping("/v1/desk/calls/{id}/answered-by")
    public ResponseEntity<byte[]> answeredBy(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = desk.staff(req);
        long id = existingCall(idText);
        UUID staff = Auth.parseUuid(StaffRoutes.strict(req, AnsweredByInput.class).userId()).orElseThrow(() -> ApiError.badRequest("user_not_found"));
        if (Sql.on(db, "SELECT count(*) FROM staff WHERE id = $1", staff).query(Long.class).single() == 0) throw ApiError.badRequest("user_not_found");
        Sql.on(db, "UPDATE calls SET answered_by = $2, answered_by_source = 'manual' WHERE id = $1", id, staff).update();
        Ops.audit(db, a.role().asStr(), a.id(), "call.answered_by", Long.toString(id), Json.obj("staff_id", staff.toString()));
        events.updated(id);
        return Http.json(200, detail(a, id));
    }

    @JsonNaming(SnakeCaseStrategy.class)
    record RecordingInput(@Req Long phoneId, @Req String fileName) {}

    /** The desk saved this call's recording as {@code file_name} in its own folder; the server keeps the name only. */
    @PostMapping("/v1/desk/calls/{id}/recordings")
    public ResponseEntity<byte[]> recording(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = desk.staff(req);
        long id = existingCall(idText);
        RecordingInput in = StaffRoutes.strict(req, RecordingInput.class);
        long phone = DeskRoutes.ownPhone(db, a, Long.toString(in.phoneId()));
        String name = in.fileName().strip();
        if (name.isEmpty() || name.length() > FILE_NAME_MAX || name.matches(".*[\\\\/:*?\"<>|].*") || name.chars().anyMatch(Character::isISOControl)) {
            throw ApiError.badRequest("invalid_file_name");
        }
        Sql.on(db, "INSERT INTO call_recordings (call_id, phone_id, file_name, reported_by) VALUES ($1, $2, $3, $4) ON CONFLICT (call_id, file_name) DO NOTHING",
                id, phone, name, a.id()).update();
        return Http.json(200, Json.obj());
    }

    // ------------------------------------------------------------------ keyphone program signals

    @JsonNaming(SnakeCaseStrategy.class)
    record AnsweredInput(@Req Long phoneId, String callerNumber) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record EndedInput(@Req Long phoneId) {}

    private record Outcome(Long call, Long closedTalking, boolean answered) {}

    /**
     * The desk's keyphone picked up. Matched like counselor: the same caller's newest ringing call nobody answered, last
     * signal inside the window; a withheld number only when exactly one call rings on this keyphone. A keyphone talks to
     * one caller: a talking call left open is closed (its end was missed). No match is not an error: {call_id: null}.
     */
    @PostMapping("/v1/desk/signals/answered")
    public ResponseEntity<byte[]> answered(HttpServletRequest req) {
        Auth.Caller a = desk.staff(req);
        AnsweredInput in = StaffRoutes.strict(req, AnsweredInput.class);
        long phone = DeskRoutes.ownPhone(db, a, Long.toString(in.phoneId()));
        String caller = in.callerNumber() == null || in.callerNumber().isBlank() ? null : Telephony.normalizeCaller(in.callerNumber());
        Outcome o = tx.execute(s -> {
            lock(caller);
            return onAnswered(phone, caller);
        });
        if (o.closedTalking() != null) events.ended(o.closedTalking());
        if (o.answered()) events.answered(o.call(), answerer(o.call()));
        return Http.json(200, Json.obj("call_id", o.call()));
    }

    /** The desk's keyphone hung up: the call it said it answered ends now (answered, with the talk time). */
    @PostMapping("/v1/desk/signals/ended")
    public ResponseEntity<byte[]> ended(HttpServletRequest req) {
        Auth.Caller a = desk.staff(req);
        long phone = DeskRoutes.ownPhone(db, a, Long.toString(StaffRoutes.strict(req, EndedInput.class).phoneId()));
        // The end carries no caller: take the caller of the phone's last answered call for the lock, as counselor did.
        String caller = Sql.on(db, "SELECT caller FROM calls WHERE answered_phone_id = $1 AND program_answered_at IS NOT NULL ORDER BY program_answered_at DESC, id DESC LIMIT 1", phone)
                .query(String.class).list().stream().findFirst().orElse(null);
        Outcome o = tx.execute(s -> {
            lock(caller);
            return onEnded(phone);
        });
        if (o.answered()) events.ended(o.call());
        return Http.json(200, Json.obj("call_id", o.call()));
    }

    /** CallSignals' lock key: desk signals and vendor signals of one caller never interleave. */
    private void lock(String caller) {
        Sql.on(db, "SELECT pg_advisory_xact_lock(hashtext($1))", "call:" + (caller == null ? "" : caller)).query((rs, n) -> 0).single();
    }

    private UUID answerer(long call) {
        return Sql.on(db, "SELECT answered_by FROM calls WHERE id = $1 AND answered_by IS NOT NULL", call).query(UUID.class).list().stream().findFirst().orElse(null);
    }

    private Optional<Long> first(String sql, Object... args) { return Sql.on(db, sql, args).query(Long.class).list().stream().findFirst(); }

    Outcome onAnswered(long phone, String caller) {
        // The call this keyphone is talking on, as far as we know (a missed end leaves one behind).
        Optional<Long> talking = first("SELECT id FROM calls WHERE answered_phone_id = $1 AND program_answered_at IS NOT NULL AND status = 'ringing'"
                + " ORDER BY program_answered_at DESC, id DESC LIMIT 1", phone);
        if (talking.isPresent() && sameCaller(talking.get(), caller)
                && first("SELECT id FROM calls WHERE id = $1 AND program_answered_at >= now() - make_interval(secs => $2)", talking.get(), REPEAT_WINDOW_SECS).isPresent()) {
            return new Outcome(talking.get(), null, false);
        }
        Optional<Long> call = caller != null
                ? first("SELECT c.id FROM calls c WHERE c.caller = $1 AND c.status = 'ringing' AND c.program_answered_at IS NULL"
                        + " AND " + DeskViews.LAST_SIGNAL + " >= now() - make_interval(secs => $2) ORDER BY c.id DESC LIMIT 1", caller, CallSignals.MATCH_WINDOW_SECS)
                : onlyOne(Sql.on(db, """
                        SELECT DISTINCT c.id FROM call_rings r JOIN calls c ON c.id = r.call_id
                         WHERE r.phone_id = $1 AND r.rang_at >= now() - make_interval(secs => $2) AND c.status = 'ringing' AND c.program_answered_at IS NULL""",
                        phone, CallSignals.MATCH_WINDOW_SECS).query(Long.class).list());
        if (call.isEmpty()) {
            if (talking.isPresent() && caller != null && sameCaller(talking.get(), caller)) return new Outcome(talking.get(), null, false);
            // Another customer's call was picked up: the one left talking ended unseen.
            Long closed = talking.isPresent() && caller != null ? closeLeftTalking(talking.get()) : null;
            return new Outcome(null, closed, false);
        }
        Long closed = talking.map(this::closeLeftTalking).orElse(null);
        // Answered on a keyphone it never rang on while it rang elsewhere: picked up (당겨받기).
        Sql.on(db, """
                UPDATE calls c SET program_answered_at = now(), answered_phone_id = $2,
                       picked_up = NOT EXISTS (SELECT 1 FROM call_rings r WHERE r.call_id = c.id AND r.phone_id = $2)
                                   AND EXISTS (SELECT 1 FROM call_rings r WHERE r.call_id = c.id),
                       answered_by = CASE WHEN c.answered_by_source = 'manual' THEN c.answered_by ELSE (SELECT staff_id FROM desk_phones WHERE id = $2) END,
                       answered_by_source = CASE WHEN c.answered_by_source = 'manual' THEN 'manual' ELSE 'auto' END
                 WHERE c.id = $1""", call.get(), phone).update();
        return new Outcome(call.get(), closed, true);
    }

    Outcome onEnded(long phone) {
        Optional<Object[]> last = Sql.on(db, """
                SELECT id, status = 'ringing', ended_at >= now() - make_interval(secs => $2) FROM calls
                 WHERE answered_phone_id = $1 AND program_answered_at IS NOT NULL ORDER BY program_answered_at DESC, id DESC LIMIT 1""",
                phone, CallSignals.MATCH_WINDOW_SECS).query((rs, n) -> new Object[] {rs.getLong(1), rs.getBoolean(2), rs.getBoolean(3)}).list().stream().findFirst();
        if (last.isEmpty()) return new Outcome(null, null, false);
        long id = (Long) last.get()[0];
        if ((Boolean) last.get()[1]) {
            Sql.on(db, """
                    UPDATE calls SET status = 'answered', connected_at = COALESCE(connected_at, program_answered_at), ended_at = now(),
                           out_duration_sec = GREATEST(0, extract(epoch FROM now() - program_answered_at))::int
                     WHERE id = $1 AND status = 'ringing'""", id).update();
            return new Outcome(id, null, true);
        }
        // The end CDR closed it a moment before: nothing changes.
        return new Outcome((Boolean) last.get()[2] ? id : null, null, false);
    }

    private static Optional<Long> onlyOne(List<Long> ids) { return ids.size() == 1 ? Optional.of(ids.get(0)) : Optional.empty(); }

    private boolean sameCaller(long call, String caller) {
        return caller == null || first("SELECT id FROM calls WHERE id = $1 AND caller = $2", call, caller).isPresent();
    }

    /** A talking call whose end never came: answered (we know it was), end time unknown. */
    private Long closeLeftTalking(long call) {
        Sql.on(db, "UPDATE calls SET status = 'answered', connected_at = COALESCE(connected_at, program_answered_at) WHERE id = $1 AND status = 'ringing'", call).update();
        return call;
    }
}
