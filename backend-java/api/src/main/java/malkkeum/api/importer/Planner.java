package malkkeum.api.importer;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.importer.Importer.Options;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Codec;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The dry run: staged rows against the current import map, as the list of writes a commit would make and the
 * reconciliation report. The report holds counts and sums only (no phone, name or address) and is deterministic for
 * the same staging, map and users, so its hash is what the developer approves and what the commit re-checks.
 */
final class Planner {
    static final String ORDERS = "orders";
    static final String MESSAGES = "order_message_logs";

    private Planner() {}

    record BookingOp(String srcKey, String checksum, Transform.Booking b, String dstId) {}

    record MessageOp(String srcKey, String checksum, String orderKey, String body, LocalDateTime sentAt, Map<String, Object> account,
            String phoneMasked, String dstId) {}

    record Tomb(String entity, String srcKey) {}

    record Plan(List<BookingOp> bookings, List<MessageOp> messages, List<Tomb> tombs, Map<String, Long> kept, Map<String, Object> report,
            String hash) {}

    private record Staged(String key, Map<String, Object> data, String checksum) {}

    private record Cur(String dstId, String checksum, boolean tombstoned) {}

    /** Per-entity reconciliation counters. */
    private static final class Stats {
        long rows;
        long created;
        long changed;
        long unchanged;
        final Map<String, Object> dropped = new TreeMap<>();

        void drop(String why) { dropped.merge(why, 1L, (a, b) -> (Long) a + (Long) b); }

        /** {@code sourceRows}: the table's (scoped) count in the source; balanced when every one was staged and accounted for. */
        Map<String, Object> json(long tombstoned, long sourceRows) {
            long droppedSum = dropped.values().stream().mapToLong(v -> (Long) v).sum();
            Map<String, Object> m = new TreeMap<>();
            m.put("source_rows", rows);
            m.put("new", created);
            m.put("changed", changed);
            m.put("unchanged", unchanged);
            m.put("dropped", dropped);
            m.put("tombstoned", tombstoned);
            m.put("balanced", sourceRows == rows && rows == created + changed + unchanged + droppedSum);
            return m;
        }
    }

    static Plan plan(JdbcClient db, UUID batch, Source source, String dumpSha, Map<String, Long> tables, Options opt, Map<Integer, byte[]> keys) {
        Map<String, List<Staged>> staged = staged(db, batch, source);
        Map<String, Map<String, Cur>> current = current(db, source);
        Map<String, Object> unmapped = new TreeMap<>();
        Map<String, Object> flagged = new TreeMap<>();
        List<String> blocking = new ArrayList<>();
        Map<String, Map<String, Object>> money = new TreeMap<>();
        Map<String, Long> phones = new HashMap<>();
        Map<String, String> orderPhone = new HashMap<>();
        Set<String> keptOrders = new HashSet<>();
        List<BookingOp> bookings = new ArrayList<>();
        Stats os = new Stats();
        if (source == Source.CLEANUS && opt.cleanusCompanyId() == null) blocking.add("cleanus_company_id_missing");
        boolean service = opt.serviceCode() != null
                && Sql.on(db, "SELECT EXISTS (SELECT 1 FROM services WHERE code = $1)", opt.serviceCode()).query(Boolean.class).single();
        if (!service && source != Source.COUNSELOR) blocking.add("service_code_unknown");
        for (Source.Table t : source.tables()) {
            if (!t.mapped()) continue;
            Long n = tables.get(t.name());
            if (n == null) blocking.add("mapped_table_missing:" + t.name());
            else if (n == 0) blocking.add("mapped_table_empty:" + t.name());
        }
        if (tables.isEmpty()) blocking.add("dump_empty");
        Map<String, Cur> curOrders = current.getOrDefault(ORDERS, Map.of());
        Map<String, String> held = held(db, source);
        for (Staged s : staged.getOrDefault(ORDERS, List.of())) {
            os.rows++;
            Transform.Result r = transform(source, s.data(), opt, keys, flagged);
            if (r.unmapped() != null) unmapped.merge(r.unmapped(), 1L, (a, b) -> (Long) a + (Long) b);
            if (r.booking() == null) {
                os.drop(r.drop() != null ? r.drop() : "unmapped");
                continue;
            }
            Transform.Booking b = r.booking();
            Cur c = curOrders.get(s.key());
            boolean same = c != null && !c.tombstoned() && c.checksum().equals(s.checksum());
            if (!same && c != null && held.containsKey(s.key())) {
                // The app changed the booking or erased its customer since the import: the old system does not win.
                os.drop(held.get(s.key()));
                if (!c.tombstoned()) keptOrders.add(s.key());
                continue;
            }
            keptOrders.add(s.key());
            orderPhone.put(s.key(), b.phone());
            phones.merge(b.phone(), 1L, Long::sum);
            if (b.dateDefaulted()) flagged.merge("visit_date_defaulted_to_order_date", 1L, (x, y) -> (Long) x + (Long) y);
            addMoney(money, b);
            if (same) os.unchanged++;
            else {
                if (c == null) os.created++;
                else os.changed++;
                bookings.add(new BookingOp(s.key(), s.checksum(), b, c == null ? null : c.dstId()));
            }
        }
        Stats ms = new Stats();
        List<MessageOp> messages = new ArrayList<>();
        Set<String> keptMessages = new HashSet<>();
        long orphans = messages(staged, current, source, orderPhone, keptOrders, held, ms, messages, keptMessages);
        List<Tomb> tombs = new ArrayList<>();
        long orderTombs = tombs(curOrders, keptOrders, ORDERS, tombs);
        long msgTombs = tombs(current.getOrDefault(MESSAGES, Map.of()), keptMessages, MESSAGES, tombs);
        if (!unmapped.isEmpty()) blocking.add("unmapped_values");
        // shortcut: brain status reads the main flags only until M7.4's full table; Transform.VERSION re-maps every row then.
        if (source == Source.BRAIN && !keptOrders.isEmpty()) flagged.put("brain_status_provisional", (long) keptOrders.size());

        Map<String, Object> entities = new TreeMap<>();
        if (source.table(ORDERS).filter(Source.Table::mapped).isPresent()) entities.put(ORDERS, os.json(orderTombs, tables.getOrDefault(ORDERS, 0L)));
        if (source.table(MESSAGES).filter(Source.Table::mapped).isPresent()) entities.put(MESSAGES, ms.json(msgTombs, tables.getOrDefault(MESSAGES, 0L)));
        entities.forEach((name, e) -> {
            if (!Boolean.TRUE.equals(((Map<?, ?>) e).get("balanced"))) blocking.add("unbalanced:" + name);
        });
        Map<String, Object> report = new TreeMap<>();
        report.put("source", source.wire());
        report.put("dump_sha256", dumpSha);
        report.put("options", opt.json());
        report.put("tables", tableList(source, tables, staged));
        report.put("entities", entities);
        report.put("users", users(db, bookings));
        report.put("aliases", aliases(db, bookings, blocking));
        report.put("money_by_month", money);
        report.put("orphans", Map.of(MESSAGES, orphans));
        report.put("duplicates", Map.of("phones_with_several_orders", phones.values().stream().filter(n -> n > 1).count()));
        report.put("unmapped", unmapped);
        report.put("flagged", flagged);
        report.put("blocking", blocking);
        Map<String, Long> kept = Map.of(ORDERS, (long) keptOrders.size(), MESSAGES, (long) keptMessages.size());
        return new Plan(bookings, messages, tombs, kept, report, Codec.sha256Hex(Codec.utf8(SerdeJson.write(report))));
    }

    private static Transform.Result transform(Source source, Map<String, Object> d, Options opt, Map<Integer, byte[]> keys, Map<String, Object> flagged) {
        if (source == Source.BRAIN) return Transform.brain(d);
        Long doda = opt.cleanusCompanyId();
        long owner = Transform.num(d.get("owner_company_id"));
        long executor = Transform.num(d.get("executor_company_id"));
        if (doda == null || (owner != doda && executor != doda)) return Transform.Result.dropped("other_company");
        if (owner != executor) return Transform.Result.dropped("subcontract_q3");
        if (d.get("deleted_at") != null) return Transform.Result.dropped("deleted_in_source");
        if (keys.isEmpty()) {
            flagged.merge("phone_needs_key", 1L, (a, b) -> (Long) a + (Long) b);
            return Transform.Result.dropped("phone_needs_key");
        }
        String phone = Transform.decryptCleanus(Transform.text(d.get("customer_phone")), keys).orElse(null);
        if (phone == null) {
            flagged.merge("phone_undecryptable", 1L, (a, b) -> (Long) a + (Long) b);
            return Transform.Result.dropped("phone_undecryptable");
        }
        return Transform.cleanus(d, phone);
    }

    private static long messages(Map<String, List<Staged>> staged, Map<String, Map<String, Cur>> current, Source source, Map<String, String> orderPhone,
            Set<String> keptOrders, Map<String, String> held, Stats ms, List<MessageOp> out, Set<String> kept) {
        if (source != Source.CLEANUS) return 0;
        Set<String> stagedOrders = new HashSet<>();
        for (Staged o : staged.getOrDefault(ORDERS, List.of())) stagedOrders.add(o.key());
        Map<String, Cur> cur = current.getOrDefault(MESSAGES, Map.of());
        long orphans = 0;
        for (Staged s : staged.getOrDefault(MESSAGES, List.of())) {
            ms.rows++;
            String order = Transform.text(s.data().get("order_id"));
            if (!stagedOrders.contains(order)) {
                orphans++;
                ms.drop("orphan");
                continue;
            }
            if (!keptOrders.contains(order)) {
                ms.drop("order_not_imported");
                continue;
            }
            Cur c = cur.get(s.key());
            boolean same = c != null && !c.tombstoned() && c.checksum().equals(s.checksum());
            if (!same && held.containsKey(order)) {
                ms.drop("order_held");
                if (c != null && !c.tombstoned()) kept.add(s.key());
                continue;
            }
            kept.add(s.key());
            if (same) {
                ms.unchanged++;
                continue;
            }
            if (c == null) ms.created++;
            else ms.changed++;
            Map<String, Object> account = new TreeMap<>();
            for (String k : List.of("kind", "bank_code", "account_number", "holder_name")) account.put(k, s.data().get(k));
            out.add(new MessageOp(s.key(), s.checksum(), order, Transform.text(s.data().get("rendered_body")), Transform.time(s.data().get("created_at")),
                    account, Transform.maskPhone(orderPhone.get(order)), c == null ? null : c.dstId()));
        }
        return orphans;
    }

    private static long tombs(Map<String, Cur> cur, Set<String> kept, String entity, List<Tomb> out) {
        long n = 0;
        for (Map.Entry<String, Cur> e : new TreeMap<>(cur).entrySet()) {
            if (e.getValue().tombstoned() || kept.contains(e.getKey())) continue;
            out.add(new Tomb(entity, e.getKey()));
            n++;
        }
        return n;
    }

    private static void addMoney(Map<String, Map<String, Object>> money, Transform.Booking b) {
        Map<String, Object> m = money.computeIfAbsent(b.visitDate().toString().substring(0, 7), k -> new TreeMap<>());
        m.merge("bookings", 1L, (x, y) -> (Long) x + (Long) y);
        m.merge("quote", nz(b.estimate()), (x, y) -> (Long) x + (Long) y);
        m.merge("deposit", nz(b.deposit()), (x, y) -> (Long) x + (Long) y);
        m.merge("extra", nz(b.extra()), (x, y) -> (Long) x + (Long) y);
        // Cancelled bookings count apart: brain keeps a forfeited deposit as paid, CLEANUS has no paid flag on a cancel.
        if (b.status() == -1) m.merge("cancelled", 1L, (x, y) -> (Long) x + (Long) y);
        else m.merge("paid", b.paidAmount(), (x, y) -> (Long) x + (Long) y);
    }

    private static long nz(Long v) { return v == null ? 0 : v; }

    /** Every table in the dump, and every table the import expects but the dump lacks. */
    private static List<Object> tableList(Source source, Map<String, Long> tables, Map<String, List<Staged>> staged) {
        Map<String, Object> rows = new TreeMap<>();
        tables.forEach((name, n) -> {
            Source.Table t = source.table(name).orElse(null);
            String status = t == null ? "dropped" : t.mapped() ? "mapped" : "pending_target";
            rows.put(name, row(name, n, status, t == null ? null : t.target(), staged.getOrDefault(name, List.of()).size()));
        });
        for (Source.Table t : source.tables()) if (!tables.containsKey(t.name())) rows.put(t.name(), row(t.name(), 0L, "missing_in_dump", t.target(), 0));
        return new ArrayList<>(rows.values());
    }

    private static Map<String, Object> row(String name, Long n, String status, String target, int staged) {
        Map<String, Object> m = new TreeMap<>();
        m.put("table", name);
        m.put("rows", n);
        m.put("status", status);
        m.put("target", target);
        m.put("staged", (long) staged);
        return m;
    }

    private static Map<String, Object> users(JdbcClient db, List<BookingOp> ops) {
        List<String> distinct = ops.stream().map(o -> o.b().phone()).distinct().sorted().toList();
        long existing = distinct.isEmpty() ? 0
                : Sql.on(db, "SELECT count(*) FROM users WHERE phone = ANY($1)", (Object) distinct.toArray(String[]::new)).query(Long.class).single();
        return Map.of("distinct_phones", (long) distinct.size(), "existing", existing, "new", distinct.size() - existing);
    }

    private static Map<String, Object> aliases(JdbcClient db, List<BookingOp> ops, List<String> blocking) {
        Map<String, String> want = new LinkedHashMap<>();
        long dupes = 0;
        for (BookingOp o : ops) for (String a : o.b().aliases()) if (want.put(a, o.dstId() == null ? "" : o.dstId()) != null) dupes++;
        long conflicts = 0;
        if (!want.isEmpty()) {
            Map<String, String> have = new HashMap<>();
            Sql.on(db, "SELECT alias, booking_id::text FROM booking_aliases WHERE alias = ANY($1)", (Object) want.keySet().toArray(String[]::new))
                    .query((rs, i) -> have.put(rs.getString(1), rs.getString(2))).list();
            for (Map.Entry<String, String> e : have.entrySet()) if (!e.getValue().equals(want.get(e.getKey()))) conflicts++;
        }
        if (dupes + conflicts > 0) blocking.add("alias_conflict");
        return Map.of("wanted", (long) want.size(), "duplicates_in_dump", dupes, "conflicts", conflicts);
    }

    private static Map<String, List<Staged>> staged(JdbcClient db, UUID batch, Source source) {
        Map<String, List<Staged>> out = new HashMap<>();
        Sql.on(db, "SELECT src_table, src_key, data::text, checksum FROM " + source.stageTable() + " WHERE batch_id = $1 ORDER BY src_table, src_key", batch)
                .query((rs, i) -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> data = (Map<String, Object>) SerdeJson.parse(rs.getString(3));
                    return out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(new Staged(rs.getString(2), data, versioned(rs.getString(4))));
                }).list();
        return out;
    }

    /** The source checksum with the mapping version, so a changed mapping re-maps rows whose source data did not change. */
    private static String versioned(String checksum) { return Codec.sha256Hex(Codec.utf8(Transform.VERSION + ":" + checksum)); }

    /**
     * Imported orders a re-diff must not overwrite, with why: the booking is gone, its customer was erased, or the app
     * changed it after the import that last wrote it.
     */
    private static Map<String, String> held(JdbcClient db, Source source) {
        Map<String, String> out = new HashMap<>();
        Sql.on(db, """
                SELECT r.src_key, CASE WHEN b.id IS NULL THEN 'booking_gone' WHEN u.deleted_at IS NOT NULL THEN 'customer_erased' ELSE 'changed_in_app' END
                  FROM import_rows r JOIN import_batches ib ON ib.id = r.batch_id
                  LEFT JOIN bookings b ON b.id::text = r.dst_id LEFT JOIN users u ON u.id = b.user_id
                 WHERE r.source = $1 AND r.entity = $2 AND (b.id IS NULL OR u.deleted_at IS NOT NULL OR b.updated_at > ib.committed_at)""",
                source.wire(), ORDERS).query((rs, i) -> out.put(rs.getString(1), rs.getString(2))).list();
        return out;
    }

    private static Map<String, Map<String, Cur>> current(JdbcClient db, Source source) {
        Map<String, Map<String, Cur>> out = new HashMap<>();
        Sql.on(db, "SELECT entity, src_key, dst_id, checksum, tombstoned_at IS NOT NULL FROM import_rows WHERE source = $1", source.wire())
                .query((rs, i) -> out.computeIfAbsent(rs.getString(1), k -> new HashMap<>())
                        .put(rs.getString(2), new Cur(rs.getString(3), rs.getString(4), rs.getBoolean(5)))).list();
        return out;
    }
}
