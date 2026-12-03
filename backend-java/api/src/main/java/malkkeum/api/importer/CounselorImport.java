package malkkeum.api.importer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.importer.Planner.Cur;
import malkkeum.api.importer.Planner.Staged;
import malkkeum.api.importer.Planner.Stats;
import malkkeum.api.importer.Planner.Tomb;
import malkkeum.api.integrations.Telephony;
import malkkeum.api.security.Codec;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * M7.2: the counselor desk (Flyway V1-V16) onto the call desk (9301, 9330) and price_matrix (9151). Each source table is
 * an entity in import_rows with the same re-diff, tombstones, hold-backs and revert as the booking import. A master row
 * Uzipsa already has (same brand, source, region or quick tag name, keyphone, 050 number, price combination) is joined
 * and updated, not doubled. Staff accounts are not created (D3), Centrex passwords and callback tokens never read (D1),
 * recordings come as names only (D2).
 */
final class CounselorImport {
    static final String SERVICE = "move_in";
    static final long MAX_PRICE = 10_000_000;
    private static final String KST = "::timestamp AT TIME ZONE 'Asia/Seoul'";
    /** A keyphone the import adds gets a callback token nobody knows: the admin issues a new one (CallDeskRoutes). */
    private static final String UNKNOWN_TOKEN_HASH = "encode(sha256(convert_to(gen_random_uuid()::text, 'UTF8')), 'hex')";

    /** A written column: its name and the SQL of its value, {@code ?} standing for the parameter. */
    record Col(String name, String sql) {}

    private static Col c(String name, String cast) { return new Col(name, "?" + cast); }

    /**
     * A destination table. {@code match} finds a row by its text id ({@code ?}), {@code key} gives that id; {@code extra}
     * columns are written on insert only. {@code updated}: the column that says the app changed the row after the
     * import (held), restored on revert; {@code touch}: an update sets it to now(). Fixed text, never built from input.
     */
    enum Target {
        BRANDS("brands", "id = ?::bigint", "id::text", null, false, List.of(), List.of(c("name", "::text"), c("active", "::boolean"))),
        SOURCES("inflow_sources", "id = ?::bigint", "id::text", null, false, List.of(), List.of(c("name", "::text"), c("active", "::boolean"))),
        REGIONS("regions", "code = ?", "code", null, false, List.of(c("code", "::text")),
                List.of(c("name", "::text"), c("sort", "::int"), c("active", "::boolean"))),
        QUICK_TAGS("call_quick_tags", "id = ?::bigint", "id::text", null, false, List.of(), List.of(c("name", "::text"), c("sort", "::int"))),
        ADJUSTMENTS("price_adjustments", "(kind, code) = (split_part(?, ':', 1), split_part(?, ':', 2))", "kind || ':' || code", "updated_at", true,
                List.of(), List.of(c("multiplier", "::numeric"))),
        PHONES("desk_phones", "id = ?::bigint", "id::text", "updated_at", true, List.of(new Col("callback_token_hash", UNKNOWN_TOKEN_HASH)),
                List.of(c("number", "::text"), c("exten", "::text"), c("label", "::text"), c("staff_id", "::uuid"), c("active", "::boolean"))),
        NUMBERS("virtual_numbers", "number = ?", "number", "updated_at", true, List.of(c("number", "::text")),
                List.of(c("brand_id", "::bigint"), c("region_code", "::text"), c("district", "::text"), c("inflow_source_id", "::bigint"),
                        c("memo", "::text"), c("active", "::boolean"))),
        PRICES("price_matrix", "id = ?::bigint", "id::text", "updated_at", true, List.of(c("service", "::text")),
                List.of(c("brand_id", "::bigint"), c("region_code", "::text"), c("inflow_source_id", "::bigint"), c("price_per_pyeong", "::bigint"),
                        c("active", "::boolean"))),
        CALLS("calls", "id = ?::bigint", "id::text", null, false, List.of(), List.of(c("caller", "::text"), c("virtual_number", "::text"),
                c("brand_id", "::bigint"), c("brand_name", "::text"), c("brand_source", "::text"), c("region_code", "::text"), c("region_name", "::text"),
                c("district", "::text"), c("inflow_source_id", "::bigint"), c("inflow_source_name", "::text"), c("status", "::text"),
                c("started_at", KST), c("connected_at", KST), c("ended_at", KST), c("in_duration_sec", "::int"), c("out_duration_sec", "::int"),
                c("closed_from", "::text"), c("end_cause", "::text"), c("answered_phone_id", "::bigint"), c("answered_by", "::uuid"),
                c("answered_by_source", "::text"), c("last_signal_at", KST), c("delphicom_callid", "::text"), c("delphicom_seq", "::text"),
                c("program_answered_at", KST), c("picked_up", "::boolean"), c("created_at", KST))),
        RINGS("call_rings", "(call_id, phone_id) = (split_part(?, '/', 1)::bigint, split_part(?, '/', 2)::bigint)", "call_id || '/' || phone_id", null,
                false, List.of(c("call_id", "::bigint"), c("phone_id", "::bigint")), List.of(c("staff_id", "::uuid"), c("rang_at", KST))),
        // Custom writes (insertSql/updateSql): the memo and its history revision together; values call, body, by, at.
        MEMOS("call_memos", "call_id = ?::bigint", "call_id::text", "updated_at", false, List.of(),
                List.of(c("call_id", "::bigint"), c("body", "::text"), c("updated_by", "::uuid"), c("updated_at", KST))),
        RECORDINGS("call_recordings", "id = ?::bigint", "id::text", null, false, List.of(),
                List.of(c("call_id", "::bigint"), c("phone_id", "::bigint"), c("file_name", "::text"), c("reported_at", KST))),
        // brain (M7.4, BrainImport): estimate options, the wallets' closing statement (9770) and the Drive photo index (9770).
        ADDONS("price_addons", "code = ?", "code", "updated_at", true, List.of(c("code", "::text")),
                List.of(c("name", "::text"), c("price", "::bigint"), c("active", "::boolean"))),
        STATEMENTS("import_wallet_statements", "brain_user_id = ?", "brain_user_id", null, false, List.of(c("brain_user_id", "::text")),
                List.of(c("worker_name", "::text"), c("role", "::text"), c("balance", "::bigint"), c("prev_balance", "::bigint"),
                        c("ledger_balance", "::bigint"), c("ledger_rows", "::int"), c("pending_requests", "::int"), c("pending_amount", "::bigint"),
                        c("rejected_amount", "::bigint"), c("mismatch", "::boolean"), c("closed", "::boolean"))),
        PHOTOS("import_photo_index", "id = ?::bigint", "id::text", null, false, List.of(),
                List.of(c("booking_id", "::uuid"), c("kind", "::text"), c("drive_file_id", "::text"), c("file_name", "::text"), c("mime_type", "::text"),
                        c("taken_at", "::timestamptz"), c("keep_until", "::date")));

        final String table;
        final String match;
        final String key;
        final String updated;
        final boolean touch;
        final List<Col> extra;
        final List<Col> cols;

        Target(String table, String match, String key, String updated, boolean touch, List<Col> extra, List<Col> cols) {
            this.table = table;
            this.match = match;
            this.key = key;
            this.updated = updated;
            this.touch = touch;
            this.extra = extra;
            this.cols = cols;
        }

        static Optional<Target> of(String table) {
            for (Target t : values()) if (t.table.equals(table)) return Optional.of(t);
            return Optional.empty();
        }

        private static String names(List<Col> cols) { return String.join(", ", cols.stream().map(Col::name).toList()); }

        /** The columns' value SQL with each {@code ?} numbered from {@code first}. */
        private static String numbered(List<Col> cols, int first) {
            List<String> out = new ArrayList<>();
            int n = first;
            for (Col col : cols) out.add(col.sql().contains("?") ? col.sql().replace("?", "$" + n++) : col.sql());
            return String.join(", ", out);
        }

        private static long params(List<Col> cols) { return cols.stream().filter(col -> col.sql().contains("?")).count(); }

        String at(int n) { return match.replace("?", "$" + n); }

        String insertSql() {
            if (this == MEMOS) {
                return "WITH m AS (INSERT INTO call_memos (call_id, body, revision, updated_by, updated_at) VALUES ($1::bigint, left($2::text, "
                        + Decisions.Counselor.MEMO_MAX + "), 1, $3::uuid, $4" + KST + ") RETURNING call_id, revision, updated_by, updated_at)"
                        + " INSERT INTO call_memo_revisions (call_id, revision, body, written_by, written_at)"
                        + " SELECT call_id, revision, $2::text, updated_by, updated_at FROM m RETURNING call_id::text";
            }
            List<Col> all = new ArrayList<>(extra);
            all.addAll(cols);
            return "INSERT INTO " + table + " (" + names(all) + ") VALUES (" + numbered(all, 1) + ") RETURNING " + key;
        }

        /** Values first, then the row's id. */
        String updateSql() {
            if (this == MEMOS) {
                return "WITH m AS (UPDATE call_memos SET (body, revision, updated_by, updated_at) = ROW(left($2::text, " + Decisions.Counselor.MEMO_MAX
                        + "), revision + 1, $3::uuid, $4" + KST + ") WHERE " + at(5) + " RETURNING call_id, revision, updated_by, updated_at)"
                        + " INSERT INTO call_memo_revisions (call_id, revision, body, written_by, written_at)"
                        + " SELECT call_id, revision, $2::text, updated_by, updated_at FROM m RETURNING call_id::text";
            }
            int id = (int) params(cols) + 1;
            return "UPDATE " + table + " SET (" + names(cols) + (touch ? ", " + updated : "") + ") = ROW(" + numbered(cols, 1) + (touch ? ", now()" : "")
                    + ") WHERE " + at(id) + " RETURNING " + key;
        }

        /** What a revert puts back: the written columns and the change time. */
        String restoreCols() {
            List<String> out = new ArrayList<>(this == MEMOS ? List.of("body", "revision", "updated_by") : cols.stream().map(Col::name).toList());
            if (updated != null) out.add(updated);
            return String.join(", ", out);
        }

        String logBeforeSql() {
            return "INSERT INTO import_log (batch_id, kind, dst_table, dst_id, before) SELECT $1, 'dst_update', $2, $3, to_jsonb(t) FROM (SELECT "
                    + restoreCols() + " FROM " + table + " WHERE " + at(3) + ") t";
        }

        String deleteSql() {
            if (this == MEMOS) return "WITH r AS (DELETE FROM call_memo_revisions WHERE " + at(1) + ") DELETE FROM call_memos WHERE " + at(1);
            return "DELETE FROM " + table + " WHERE " + at(1);
        }

        /** {@code $1} the logged row, {@code $2} its id. A memo also loses the revisions written after it. */
        String restoreSql() {
            String cols = restoreCols();
            String set = "UPDATE " + table + " SET (" + cols + ") = (SELECT r." + cols.replace(", ", ", r.") + " FROM jsonb_populate_record(NULL::" + table
                    + ", $1) r) WHERE " + at(2);
            if (this != MEMOS) return set;
            return "WITH m AS (" + set + " RETURNING call_id, revision) DELETE FROM call_memo_revisions h USING m WHERE h.call_id = m.call_id"
                    + " AND h.revision > m.revision";
        }

        /** Imported rows of the entity a re-diff must not overwrite: the row is gone, or the app changed it since. */
        String heldSql() {
            return "SELECT r.src_key, CASE WHEN t.here IS NULL THEN 'target_gone' ELSE 'changed_in_app' END FROM import_rows r"
                    + " JOIN import_batches ib ON ib.id = r.batch_id LEFT JOIN LATERAL (SELECT 1 AS here, " + (updated == null ? "NULL::timestamptz" : updated)
                    + " AS u FROM " + table + " WHERE " + match.replace("?", "r.dst_id") + ") t ON true"
                    + " WHERE r.source = $1 AND r.entity = $2 AND (t.here IS NULL OR t.u > ib.committed_at)";
        }
    }

    /** A source row's id in another entity, resolved to its Uzipsa id at commit. */
    record Ref(String entity, String key) {}

    /** One row to write: values for {@code target.cols}, insert-only {@code extra}, size bands for a price row. */
    record Op(Target target, String entity, String srcKey, String checksum, Object[] values, Object[] extra, String dstId, List<Object[]> tiers) {}

    /** What the dry run adds: the rows to write and, in {@code extra}, report sections (counselor staff, brain wallets). */
    record Result(List<Op> ops, Map<String, Object> entities, Map<String, Long> kept, List<Tomb> tombs, Map<String, Object> extra) {}

    /** A mapped source row, or why not. {@code natural}: the key of an Uzipsa row to join; {@code lookups}: links read from Uzipsa. */
    record Row(Object[] values, Object[] extra, String natural, String lookups, List<Object[]> tiers, String drop, String unmapped) {
        static Row of(Object[] values, Object[] extra, String natural, String lookups) { return new Row(values, extra, natural, lookups, null, null, null); }

        static Row drop(String why) { return new Row(null, null, null, null, null, why, null); }

        static Row unknown(String what) { return new Row(null, null, null, null, null, null, what); }

        Row tiers(List<Object[]> t) { return new Row(values, extra, natural, lookups, t, drop, unmapped); }
    }

    // ---- pure mappings (TransformTest) ----

    /** Counselor call status; a call still ringing in a frozen dump is over, so it is unknown. Empty for an unknown value. */
    static Optional<String> callStatus(Object s) {
        return switch (Transform.text(s)) {
            case "ANSWERED" -> Optional.of("answered");
            case "MISSED" -> Optional.of("missed");
            case "RINGING", "UNKNOWN" -> Optional.of("unknown");
            default -> Optional.empty();
        };
    }

    /** AUTO/MANUAL as the desk writes them; null stays null, anything else is empty. */
    static Optional<String> how(Object s) {
        if (s == null) return Optional.of("");
        String v = Transform.text(s);
        return "AUTO".equals(v) || "MANUAL".equals(v) ? Optional.of(v.toLowerCase(Locale.ROOT)) : Optional.empty();
    }

    /** The Uzipsa price_adjustments row (kind:code) of a counselor adjustment. */
    static Optional<String> adjustment(Object kind, Object code) {
        String k = switch (Transform.text(kind)) {
            case "CONDITION" -> "condition";
            case "HOUSING_TYPE" -> "housing";
            default -> null;
        };
        String c = switch (Transform.text(code)) {
            case "NEW_BUILD" -> "new";
            case "OCCUPIED" -> "occupied";
            case "APARTMENT" -> "apartment";
            case "VILLA" -> "villa";
            case "DETACHED_HOUSE" -> "detached";
            case "COMMERCIAL" -> "commercial";
            default -> null;
        };
        return k == null || c == null ? Optional.empty() : Optional.of(k + ":" + c);
    }

    /** The recording's file name without the seat PC's folder; empty when the desk could not store it. */
    static Optional<String> recordingName(Object path) {
        String p = Transform.text(path);
        String name = p.substring(Math.max(p.lastIndexOf('\\'), p.lastIndexOf('/')) + 1).strip();
        return name.isEmpty() || name.length() > 200 || name.matches(".*[\\\\/:*?\"<>|].*") ? Optional.empty() : Optional.of(name);
    }

    /**
     * A price row's bands in the counselor's order as (max_pyeong, multiplier). Counselor takes the first band by
     * sort_order, Uzipsa by size, so the bounds must rise in that order with only the last one open; else empty.
     */
    static Optional<List<Object[]>> tiers(List<Map<String, Object>> rows) {
        List<Map<String, Object>> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparingLong((Map<String, Object> r) -> Transform.num(r.get("sort_order"))).thenComparingLong(r -> Transform.num(r.get("id"))));
        List<Object[]> out = new ArrayList<>();
        Long last = null;
        for (int i = 0; i < sorted.size(); i++) {
            Object max = sorted.get(i).get("max_pyeong");
            Object mult = sorted.get(i).get("multiplier");
            if (max == null ? i != sorted.size() - 1 : Transform.num(max) <= 0 || last != null && Transform.num(max) <= last) return Optional.empty();
            if (mult == null || new java.math.BigDecimal(mult.toString()).signum() <= 0) return Optional.empty();
            last = max == null ? null : Transform.num(max);
            out.add(new Object[] {max == null ? null : Transform.num(max), mult.toString()});
        }
        return Optional.of(out);
    }

    private static String cut(Object v, int max) {
        String s = v == null ? null : v.toString();
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    // ---- the dry run ----

    private final JdbcClient db;
    private final Source source;
    private final Map<String, List<Staged>> staged;
    private final Map<String, Map<String, Cur>> current;
    private final Map<String, Long> tables;
    private final Map<String, Object> flagged;
    private final Map<String, Object> unmapped;
    private final List<Op> ops = new ArrayList<>();
    private final Map<String, Object> entities = new TreeMap<>();
    private final Map<String, Set<String>> kept = new HashMap<>();
    /** Plan-time Uzipsa id of each kept row (null while new). */
    private final Map<String, Map<String, String>> dst = new HashMap<>();
    private final Map<String, String> staffOf = new HashMap<>();
    private final List<Tomb> tombs = new ArrayList<>();

    /** The entity engine for {@code source}; brain's price, statement and photo rows use it too (BrainImport). */
    CounselorImport(JdbcClient db, Source source, Map<String, List<Staged>> staged, Map<String, Map<String, Cur>> current, Map<String, Long> tables,
            Map<String, Object> flagged, Map<String, Object> unmapped) {
        this.db = db;
        this.source = source;
        this.staged = staged;
        this.current = current;
        this.tables = tables;
        this.flagged = flagged;
        this.unmapped = unmapped;
    }

    static Result plan(JdbcClient db, Map<String, List<Staged>> staged, Map<String, Map<String, Cur>> current, Map<String, Long> tables,
            Map<String, Object> flagged, Map<String, Object> unmapped) {
        CounselorImport p = new CounselorImport(db, Source.COUNSELOR, staged, current, tables, flagged, unmapped);
        Map<String, Object> staff = p.staff();
        p.masters();
        p.desk();
        p.calls();
        return p.result(staff);
    }

    /** D3: counselor user id to the one active staff member of the same name. */
    private Map<String, Object> staff() {
        Map<String, List<String>> byName = new HashMap<>();
        db.sql("SELECT name, id::text FROM staff WHERE active ORDER BY id").query((rs, i) -> byName.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                .add(rs.getString(2))).list();
        long users = 0;
        for (Staged u : staged.getOrDefault("users", List.of())) {
            users++;
            List<String> ids = byName.getOrDefault(Transform.text(u.data().get("name")).strip(), List.of());
            if (ids.size() == 1) staffOf.put(u.key(), ids.get(0));
        }
        return Map.of("counselor_users", users, "linked", (long) staffOf.size(), "not_linked", users - staffOf.size());
    }

    private String staffId(Object user) { return user == null ? null : staffOf.get(Transform.text(user)); }

    Map<String, String> pairs(String sql) {
        Map<String, String> out = new HashMap<>();
        db.sql(sql).query((rs, i) -> out.putIfAbsent(rs.getString(1), rs.getString(2))).list();
        return out;
    }

    private void masters() {
        entity("brands", Target.BRANDS, pairs("SELECT name, id::text FROM brands"), CounselorImport::named);
        entity("inflow_sources", Target.SOURCES, pairs("SELECT name, id::text FROM inflow_sources"), CounselorImport::named);
        entity("regions", Target.REGIONS, pairs("SELECT name, code FROM regions ORDER BY name, code"), d -> {
            String name = Transform.text(d.get("name")).strip();
            if (name.isEmpty()) return Row.drop("name_blank");
            return Row.of(new Object[] {name, Transform.num(d.get("sort_order")), Transform.bool(d.get("is_active"))},
                    new Object[] {"counselor-" + Transform.num(d.get("id"))}, name, "");
        });
        entity("quick_tags", Target.QUICK_TAGS, pairs("SELECT name, id::text FROM call_quick_tags"), d -> {
            String name = Transform.text(d.get("name")).strip();
            if (name.isEmpty() || name.length() > 20) return Row.drop("name_invalid");
            return Row.of(new Object[] {name, Transform.num(d.get("sort_order"))}, new Object[0], name, "");
        });
        Map<String, String> adjustments = pairs("SELECT kind || ':' || code, kind || ':' || code FROM price_adjustments");
        entity("price_adjustments", Target.ADJUSTMENTS, adjustments, d -> {
            String key = adjustment(d.get("kind"), d.get("code")).filter(adjustments::containsKey).orElse(null);
            if (key == null) return Row.unknown("price_adjustment:" + Transform.text(d.get("kind")) + "/" + Transform.text(d.get("code")));
            return Row.of(new Object[] {Transform.text(d.get("multiplier"))}, new Object[0], key, "");
        });
    }

    private static Row named(Map<String, Object> d) {
        String name = Transform.text(d.get("name")).strip();
        if (name.isEmpty()) return Row.drop("name_blank");
        return Row.of(new Object[] {name, Transform.bool(d.get("is_active"))}, new Object[0], name, "");
    }

    private void desk() {
        Set<String> phones = new HashSet<>();
        entity("phones", Target.PHONES, pairs("SELECT number, id::text FROM desk_phones"), d -> {
            String number = Telephony.digitsOnly(Transform.text(d.get("number_070")));
            if (number == null || !number.matches("[0-9]{8,12}")) return Row.drop("number_invalid");
            if (!phones.add(number)) return Row.drop("same_number");
            String exten = Transform.text(d.get("exten")).strip();
            String label = Transform.text(d.get("label")).strip();
            if (label.length() > 40) flagged.merge("desk_phone_label_cut", 1L, CounselorImport::sum);
            String staff = staffId(d.get("assigned_user_id"));
            return Row.of(new Object[] {number, exten.matches("[0-9]{1,8}") ? exten : null, cut(label, 40), staff, Transform.bool(d.get("is_active"))},
                    new Object[0], number, Transform.text(staff));
        });
        Set<String> numbers = new HashSet<>();
        entity("virtual_numbers", Target.NUMBERS, pairs("SELECT number, number FROM virtual_numbers"), d -> {
            String number = Telephony.digitsOnly(Transform.text(d.get("number")));
            if (number == null || !number.matches("[0-9]{8,13}")) return Row.drop("number_invalid");
            if (!numbers.add(number)) return Row.drop("same_number");
            return Row.of(new Object[] {soft("brands", d.get("brand_id")), soft("regions", d.get("region_id")), cut(d.get("district"), 30),
                    soft("inflow_sources", d.get("inflow_source_id")), Transform.text(cut(d.get("memo"), 200)), Transform.bool(d.get("is_active"))},
                    new Object[] {number}, number, "");
        });
        Map<String, List<Map<String, Object>>> bands = new HashMap<>();
        for (Staged t : staged.getOrDefault("price_tiers", List.of())) {
            bands.computeIfAbsent(Transform.text(t.data().get("price_policy_id")), k -> new ArrayList<>()).add(t.data());
        }
        entity("price_policies", Target.PRICES, pairs("""
                SELECT COALESCE(brand_id::text, '') || '/' || COALESCE(region_code, '') || '/' || COALESCE(inflow_source_id::text, '') || '/' || service,
                       id::text FROM price_matrix"""), d -> price(d, bands.getOrDefault(Transform.text(d.get("id")), List.of())));
    }

    /** One price_matrix row; a source the row names must come through, or the row would price every source. */
    private Row price(Map<String, Object> d, List<Map<String, Object>> bands) {
        Object brand = soft("brands", d.get("brand_id"));
        Object region = soft("regions", d.get("region_id"));
        Object source = d.get("inflow_source_id") == null ? null : soft("inflow_sources", d.get("inflow_source_id"));
        if (brand == null || region == null || d.get("inflow_source_id") != null && source == null) return Row.drop("parent_not_imported");
        long per = Transform.num(d.get("price_per_pyeong"));
        if (per <= 0 || per > MAX_PRICE) return Row.drop("price_invalid");
        List<Object[]> t = tiers(bands).orElse(null);
        if (t == null) return Row.unknown("price_tiers");
        String natural = String.join("/", dstOf(brand), dstOf(region), source == null ? "" : dstOf(source), SERVICE);
        StringBuilder sum = new StringBuilder();
        for (Object[] b : t) sum.append(b[0]).append('x').append(b[1]).append(';');
        return Row.of(new Object[] {brand, region, source, per, true}, new Object[] {SERVICE}, natural(natural), sum.toString()).tiers(t);
    }

    /** A natural key built from parents' ids, or null when a parent is still new (nothing in Uzipsa can match it). */
    static String natural(String key) { return key.contains("\0") ? null : key; }

    /** The plan-time Uzipsa id of a kept parent; a NUL when it is still new (so no natural key matches). */
    String dstOf(Object ref) {
        Ref r = (Ref) ref;
        String id = dst.getOrDefault(r.entity(), Map.of()).get(r.key());
        return id == null ? "\0" : id;
    }

    /** A reference to a kept parent row, or null (no parent, or the parent is not imported). */
    Ref soft(String entity, Object srcId) {
        if (srcId == null) return null;
        String key = Transform.text(srcId);
        return kept.getOrDefault(entity, Set.of()).contains(key) ? new Ref(entity, key) : null;
    }

    private void calls() {
        Set<String> callIds = new HashSet<>(db.sql("""
                SELECT delphicom_callid FROM calls WHERE delphicom_callid IS NOT NULL
                   AND id::text NOT IN (SELECT dst_id FROM import_rows WHERE source = 'counselor' AND entity = 'calls')""").query(String.class).list());
        Set<String> seqs = new HashSet<>(db.sql("""
                SELECT delphicom_seq FROM calls WHERE delphicom_seq IS NOT NULL
                   AND id::text NOT IN (SELECT dst_id FROM import_rows WHERE source = 'counselor' AND entity = 'calls')""").query(String.class).list());
        entity("calls", Target.CALLS, Map.of(), d -> call(d, callIds, seqs));
        // A ring, memo or recording the Uzipsa desk already holds on a joined call is joined too, never doubled.
        entity("call_rings", Target.RINGS, pairs("SELECT call_id || '/' || phone_id, call_id || '/' || phone_id FROM call_rings"), d -> {
            Ref call = soft("calls", d.get("call_id"));
            Ref phone = soft("phones", d.get("phone_id"));
            if (call == null || phone == null) return Row.drop("parent_not_imported");
            String staff = staffId(d.get("user_id"));
            return Row.of(new Object[] {staff, Transform.text(d.get("rang_at"))}, new Object[] {call, phone}, natural(dstOf(call) + "/" + dstOf(phone)),
                    Transform.text(staff));
        });
        entity("call_memos", Target.MEMOS, pairs("SELECT call_id::text, call_id::text FROM call_memos"), d -> {
            Ref call = soft("calls", d.get("call_id"));
            if (call == null) return Row.drop("parent_not_imported");
            String body = Transform.text(d.get("content"));
            if (body.length() > Decisions.Counselor.MEMO_MAX) flagged.merge("memo_cut_on_call", 1L, CounselorImport::sum);
            String staff = staffId(d.get("updated_by"));
            return Row.of(new Object[] {call, body, staff, Transform.text(d.get("updated_at"))}, new Object[0], natural(dstOf(call)), Transform.text(staff));
        });
        Set<String> files = new HashSet<>();
        entity("recordings", Target.RECORDINGS, pairs("SELECT call_id || '/' || file_name, id::text FROM call_recordings"), d -> {
            Ref call = soft("calls", d.get("call_id"));
            if (call == null) return Row.drop("parent_not_imported");
            String name = recordingName(d.get("file_name")).orElse(null);
            if (name == null) return Row.drop("file_name_invalid");
            if (!files.add(call.key() + "/" + name)) return Row.drop("same_file_name");
            return Row.of(new Object[] {call, soft("phones", d.get("phone_id")), name, Transform.text(d.get("reported_at"))}, new Object[0],
                    natural(dstOf(call) + "/" + name), "");
        });
    }

    private Row call(Map<String, Object> d, Set<String> callIds, Set<String> seqs) {
        String callid = cut(d.get("delphicom_callid"), 38);
        String seq = cut(d.get("delphicom_seq"), 38);
        if (callid != null && callIds.contains(callid) || seq != null && seqs.contains(seq)) return Row.drop("already_in_uzipsa");
        String status = callStatus(d.get("status")).orElse(null);
        if (status == null) return Row.unknown("call_status:" + Transform.text(d.get("status")));
        String brandHow = how(d.get("brand_source")).orElse(null);
        String answeredHow = how(d.get("answered_by_source")).orElse(null);
        if (brandHow == null || answeredHow == null) return Row.unknown("call_source:" + d.get("brand_source") + "/" + d.get("answered_by_source"));
        if ("RINGING".equals(d.get("status"))) flagged.merge("ringing_call_as_unknown", 1L, CounselorImport::sum);
        if ("MOBILE".equals(d.get("answered_via"))) flagged.merge("answered_on_mobile_not_kept", 1L, CounselorImport::sum);
        String staff = staffId(d.get("answered_by_user_id"));
        return Row.of(new Object[] {Telephony.normalizeCaller(Transform.text(d.get("caller_number"))),
                Telephony.digitsOnly(Transform.text(d.get("virtual_number"))), soft("brands", d.get("brand_id")), d.get("brand_name"),
                brandHow.isEmpty() ? null : brandHow, soft("regions", d.get("region_id")), d.get("region_name"), cut(d.get("district"), 30),
                soft("inflow_sources", d.get("inflow_source_id")), d.get("inflow_source_name"), status, d.get("started_at"), d.get("connected_at"),
                d.get("ended_at"), seconds(d.get("in_duration_sec")), seconds(d.get("out_duration_sec")), cut(d.get("closed_from"), 4),
                cut(d.get("end_cause"), 10), soft("phones", d.get("answered_phone_id")), staff, answeredHow.isEmpty() ? null : answeredHow,
                d.get("last_signal_at"), callid, seq, d.get("program_answered_at"), Transform.bool(d.get("picked_up")), d.get("created_at")},
                new Object[0], null, Transform.text(staff));
    }

    private static Long seconds(Object v) { return v == null || Transform.num(v) < 0 ? null : Transform.num(v); }

    private static Object sum(Object a, Object b) { return (Long) a + (Long) b; }

    /** One source table as an entity: map, compare with the last import, plan the write; then its tombstones and counts. */
    void entity(String table, Target target, Map<String, String> existing, Function<Map<String, Object>, Row> map) {
        entity(table, target, existing, map, tables.getOrDefault(table, 0L));
    }

    /** {@code sourceRows}: what the entity's rows must add up to (a grouped entity counts its groups). */
    void entity(String table, Target target, Map<String, String> existing, Function<Map<String, Object>, Row> map, long sourceRows) {
        Map<String, Cur> cur = current.getOrDefault(table, Map.of());
        Map<String, String> held = new HashMap<>();
        Sql.on(db, target.heldSql(), source.wire(), table).query((rs, i) -> held.put(rs.getString(1), rs.getString(2))).list();
        Set<String> keep = kept.computeIfAbsent(table, k -> new HashSet<>());
        Map<String, String> ids = dst.computeIfAbsent(table, k -> new HashMap<>());
        Stats st = new Stats();
        for (Staged s : staged.getOrDefault(table, List.of())) {
            st.rows++;
            Row r = map.apply(s.data());
            if (r.unmapped() != null) {
                unmapped.merge(r.unmapped(), 1L, CounselorImport::sum);
                st.drop("unmapped");
                continue;
            }
            if (r.drop() != null) {
                st.drop(r.drop());
                continue;
            }
            String checksum = r.lookups().isEmpty() ? s.checksum() : Codec.sha256Hex(Codec.utf8(s.checksum() + "|" + r.lookups()));
            Cur c = cur.get(s.key());
            boolean same = c != null && !c.tombstoned() && c.checksum().equals(checksum);
            String why = held.get(s.key());
            if (c != null && "target_gone".equals(why)) {
                // Deleted in Uzipsa (privacy retention, an admin): not brought back, and nothing new may point at it.
                st.drop(why);
                continue;
            }
            boolean moved = c != null && target == Target.NUMBERS && !c.dstId().equals(r.extra()[0]);
            if (!same && c != null && (why != null || moved)) {
                st.drop(moved ? "number_changed" : why);
                if (!c.tombstoned()) {
                    keep.add(s.key());
                    ids.put(s.key(), c.dstId());
                }
                continue;
            }
            keep.add(s.key());
            String joined = c == null && r.natural() != null ? existing.get(r.natural()) : null;
            String to = c != null ? c.dstId() : joined;
            ids.put(s.key(), to);
            if (same) st.unchanged++;
            else {
                if (c != null) st.changed++;
                else if (joined != null) st.joined++;
                else st.created++;
                ops.add(new Op(target, table, s.key(), checksum, r.values(), r.extra(), to, r.tiers()));
            }
        }
        if (target == Target.PHONES) {
            long fresh = ops.stream().filter(o -> o.target() == Target.PHONES && o.dstId() == null).count();
            if (fresh > 0) flagged.put("desk_phones_need_password_and_callback", fresh);
        }
        long tombed = Planner.tombs(cur, keep, table, tombs);
        entities.put(table, st.json(tombed, sourceRows));
    }

    /** Source keys of another importer's entity (brain orders) that rows here may point at with {@link #soft}. */
    void known(String entity, Set<String> keys) { kept.put(entity, new HashSet<>(keys)); }

    /** What the engine planned, without the entities it was only told about. */
    Result result(Map<String, Object> staff, String... except) {
        Map<String, Long> keptCounts = new TreeMap<>();
        kept.forEach((entity, keys) -> keptCounts.put(entity, (long) keys.size()));
        for (String e : except) keptCounts.remove(e);
        return new Result(ops, entities, keptCounts, tombs, staff);
    }

    // ---- the commit and its undo ----

    static void apply(JdbcClient db, UUID batch, Source source, List<Op> ops) {
        Map<String, Map<String, String>> ids = new HashMap<>();
        Journal.flush(db);
        Sql.on(db, "SELECT entity, src_key, dst_id FROM import_rows WHERE source = $1", source.wire())
                .query((rs, i) -> ids.computeIfAbsent(rs.getString(1), k -> new HashMap<>()).put(rs.getString(2), rs.getString(3))).list();
        for (Op op : ops) {
            Target t = op.target();
            Object[] v = resolve(ids, op.values());
            String id;
            if (op.dstId() == null) {
                id = Sql.on(db, t.insertSql(), Importer.Apply.concat(resolve(ids, op.extra()), v)).query(String.class).single();
                Importer.Apply.log(db, batch, "dst_insert", null, null, t.table, id, null);
            } else {
                Journal.flush(db);
                Sql.on(db, t.logBeforeSql(), batch, t.table, op.dstId()).update();
                id = Sql.on(db, t.updateSql(), Importer.Apply.concat(v, op.dstId())).query(String.class).optional()
                        .orElseThrow(() -> ApiError.conflict("import_target_missing"));
            }
            if (op.tiers() != null) tiers(db, batch, id, op.tiers(), op.dstId() == null);
            Importer.Apply.map(db, batch, source, op.entity(), op.srcKey(), t.table, id, op.checksum());
            ids.computeIfAbsent(op.entity(), k -> new HashMap<>()).put(op.srcKey(), id);
        }
    }

    private static Object[] resolve(Map<String, Map<String, String>> ids, Object[] values) {
        Object[] out = values.clone();
        for (int i = 0; i < out.length; i++) {
            if (!(out[i] instanceof Ref r)) continue;
            out[i] = ids.getOrDefault(r.entity(), Map.of()).get(r.key());
            if (out[i] == null) throw ApiError.internal("import parent missing " + r, null);
        }
        return out;
    }

    /** Replaces the row's size bands; on an update the old bands are logged whole first, so a revert puts them back. */
    private static void tiers(JdbcClient db, UUID batch, String matrix, List<Object[]> tiers, boolean fresh) {
        if (!fresh) {
            Journal.flush(db);
            Sql.on(db, "INSERT INTO import_log (batch_id, kind, dst_table, dst_id, before) SELECT $1, 'dst_update', 'price_tiers', $2,"
                    + " COALESCE(jsonb_agg(to_jsonb(p)), '[]'::jsonb) FROM price_tiers p WHERE p.matrix_id = $2::bigint", batch, matrix).update();
            Sql.on(db, "DELETE FROM price_tiers WHERE matrix_id = $1::bigint", matrix).update();
        }
        if (!tiers.isEmpty()) {
            Sql.on(db, "INSERT INTO price_tiers (matrix_id, max_pyeong, multiplier) SELECT $1::bigint, u.p::int, u.m::numeric FROM unnest($2::text[], $3::text[]) AS u(p, m)",
                    matrix, tiers.stream().map(t -> t[0] == null ? null : t[0].toString()).toArray(String[]::new),
                    tiers.stream().map(t -> t[1].toString()).toArray(String[]::new)).update();
        }
    }

    /** Undoes one logged write on a desk table; false when the table is not this import's. */
    static boolean undo(JdbcClient db, String kind, String table, String id, String before) {
        if ("price_tiers".equals(table)) {
            Sql.on(db, "DELETE FROM price_tiers WHERE matrix_id = $1::bigint", id).update();
            Sql.on(db, "INSERT INTO price_tiers SELECT * FROM jsonb_populate_recordset(NULL::price_tiers, $1)", Sql.jsonb(SerdeJson.parse(before))).update();
            return true;
        }
        Target t = table == null ? null : Target.of(table).orElse(null);
        if (t == null) return false;
        if ("dst_insert".equals(kind)) Sql.on(db, t.deleteSql(), id).update();
        else Sql.on(db, t.restoreSql(), Sql.jsonb(SerdeJson.parse(before)), id).update();
        return true;
    }
}
