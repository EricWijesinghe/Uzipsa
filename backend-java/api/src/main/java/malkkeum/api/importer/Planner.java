package malkkeum.api.importer;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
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
    static final String TAGS = "company_tag_values";
    /** Blocking: a CLEANUS run without its AES key, or with keys that open no customer phone. */
    static final String CLEANUS_KEY_BLOCK = "cleanus_key_missing_or_wrong";
    private static final String TAG_GROUPS = "company_tags";
    private static final String ORDER_TAGS = "order_tag_values";
    /** Mapped tables a company may have no rows in; missing from the dump they still block (the dump is incomplete). */
    private static final Set<String> MAY_BE_EMPTY = Set.of("order_intakes", "balance_requests", TAG_GROUPS, TAGS, ORDER_TAGS, CleanusImport.ASSIGNMENTS,
            CleanusImport.CONTRACTS, CleanusImport.SIGNS, "files");
    /** brain's Drive listing is not part of its dump: missing, the import goes on without photos and the report says so. */
    private static final String DRIVE_LISTING = "drive_files";

    private Planner() {}

    /**
     * {@code tagKeys}: the tags entity keys the booking carries. CLEANUS only: {@code leaderKey} the assigned leader's
     * member key, {@code brand} the brand name, {@code contractKey} the contract's key (each null when none was imported).
     */
    record BookingOp(String srcKey, String checksum, Transform.Booking b, List<String> tagKeys, String dstId, String leaderKey, String brand,
            String contractKey) {}

    /** {@code srcKey} is the tag's group and name, so a value deleted and made again in CLEANUS stays one tags row. */
    record TagOp(String srcKey, String checksum, Transform.Tag t, String dstId) {}

    record MessageOp(String srcKey, String checksum, String orderKey, String body, LocalDateTime sentAt, Map<String, Object> account,
            String phoneMasked, String dstId) {}

    record Tomb(String entity, String srcKey) {}

    /** {@code desk}: the counselor rows (M7.2). */
    record Plan(List<TagOp> tags, List<BookingOp> bookings, List<MessageOp> messages, List<CounselorImport.Op> desk, CleanusImport.People people,
            CleanusImport.Signs signs, List<Tomb> tombs, Map<String, Long> kept, Map<String, Object> report, String hash) {}

    record Staged(String key, Map<String, Object> data, String checksum) {}

    private static final int STAGE_PAGE = 5000;

    record Cur(String dstId, String checksum, boolean tombstoned) {}

    /** What an order's child rows add to its booking: fields read onto the row, tag keys, and checksum parts for the re-diff. */
    private record Children(Map<String, Map<String, Object>> fields, Map<String, Set<String>> tags, Map<String, List<String>> sums) {
        Children() { this(new HashMap<>(), new HashMap<>(), new HashMap<>()); }

        void sum(String order, String part) { sums.computeIfAbsent(order, k -> new ArrayList<>()).add(part); }

        /** Keeps the latest {@code from} of the order's rows as {@code to}. */
        void latest(Staged s, String from, String to) {
            String order = Transform.text(s.data().get("order_id"));
            sum(order, s.checksum());
            LocalDateTime v = Transform.time(s.data().get(from));
            Map<String, Object> f = fields.computeIfAbsent(order, k -> new HashMap<>());
            if (v != null && (f.get(to) == null || v.isAfter(Transform.time(f.get(to))))) f.put(to, s.data().get(from));
        }

        String checksum(Staged order) {
            List<String> parts = sums.get(order.key());
            if (parts == null) return order.checksum();
            return Codec.sha256Hex(Codec.utf8(order.checksum() + "|" + String.join(",", parts.stream().sorted().toList())));
        }
    }

    /** Per-entity reconciliation counters. */
    static final class Stats {
        long rows;
        long created;
        /** New in the source, matched to a row Uzipsa already had (counselor masters), so updated instead of added. */
        long joined;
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
            m.put("joined", joined);
            m.put("changed", changed);
            m.put("unchanged", unchanged);
            m.put("dropped", dropped);
            m.put("tombstoned", tombstoned);
            m.put("balanced", sourceRows == rows && rows == created + joined + changed + unchanged + droppedSum);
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
        Map<String, Transform.Booking> keptBookings = new HashMap<>();
        List<BookingOp> bookings = new ArrayList<>();
        Stats os = new Stats();
        if (source == Source.CLEANUS && opt.cleanusCompanyId() == null) blocking.add("cleanus_company_id_missing");
        boolean service = opt.serviceCode() != null
                && Sql.on(db, "SELECT EXISTS (SELECT 1 FROM services WHERE code = $1)", opt.serviceCode()).query(Boolean.class).single();
        if (!service && source != Source.COUNSELOR) blocking.add("service_code_unknown");
        for (Source.Table t : source.tables()) {
            if (!t.mapped()) continue;
            Long n = tables.get(t.name());
            // A counselor office may have no recordings, prices or rings yet; a dump without calls is not the desk's. A brain
            // dump without orders is not brain's; its prices, wallets and options may be empty.
            boolean mayBeEmpty = source == Source.COUNSELOR ? !t.name().equals("calls") : source == Source.BRAIN ? !t.name().equals(ORDERS)
                    : MAY_BE_EMPTY.contains(t.name());
            if (n == null && source == Source.BRAIN && t.name().equals(DRIVE_LISTING)) flagged.put("drive_listing_missing", 1L);
            else if (n == null) blocking.add("mapped_table_missing:" + t.name());
            else if (n == 0 && !mayBeEmpty) blocking.add("mapped_table_empty:" + t.name());
        }
        if (tables.isEmpty()) blocking.add("dump_empty");
        Map<String, Cur> curOrders = current.getOrDefault(ORDERS, Map.of());
        Map<String, String> held = held(db, source);
        Stats ts = new Stats();
        List<TagOp> tagOps = new ArrayList<>();
        Set<String> keptTags = new HashSet<>();
        Map<String, String> tagOfValue = tags(staged, current.getOrDefault(TAGS, Map.of()), ts, tagOps, keptTags, unmapped);
        CleanusImport.People people = source == Source.CLEANUS ? CleanusImport.people(db, staged, current, keys, tables, flagged, unmapped)
                : CleanusImport.People.EMPTY;
        Children children = children(staged, tagOfValue, people.leaders(), flagged);
        long inFlight = 0;
        long undecryptable = 0;
        long readable = 0;
        signs(staged, flagged);
        for (Staged s : staged.getOrDefault(ORDERS, List.of())) {
            os.rows++;
            Map<String, Object> row = new HashMap<>(s.data());
            row.putAll(children.fields().getOrDefault(s.key(), Map.of()));
            Transform.Result r = transform(source, row, opt, keys, flagged);
            if ("subcontract_in_flight".equals(r.drop())) inFlight++;
            if ("phone_undecryptable".equals(r.drop())) undecryptable++;
            else if (r.booking() != null) readable++;
            if (r.unmapped() != null) unmapped.merge(r.unmapped(), 1L, (a, b) -> (Long) a + (Long) b);
            if (r.booking() == null) {
                os.drop(r.drop() != null ? r.drop() : "unmapped");
                continue;
            }
            Transform.Booking b = r.booking();
            String contract = Transform.text(row.get("contract_id"));
            String contractKey = people.contractKeys().contains(contract) ? contract : null;
            if (!contract.isEmpty() && contractKey == null) flagged.merge("order_contract_not_imported", 1L, (x, y) -> (Long) x + (Long) y);
            String checksum = children.checksum(s);
            if (contractKey != null) checksum = Codec.sha256Hex(Codec.utf8(checksum + "|contract:" + contractKey));
            Cur c = curOrders.get(s.key());
            boolean same = c != null && !c.tombstoned() && c.checksum().equals(checksum);
            if (!same && c != null && held.containsKey(s.key())) {
                // The app changed the booking or erased its customer since the import: the old system does not win.
                os.drop(held.get(s.key()));
                if (!c.tombstoned()) {
                    keptOrders.add(s.key());
                    keptBookings.put(s.key(), b);
                }
                continue;
            }
            keptOrders.add(s.key());
            keptBookings.put(s.key(), b);
            orderPhone.put(s.key(), b.phone());
            phones.merge(b.phone(), 1L, Long::sum);
            if (b.dateDefaulted()) flagged.merge("visit_date_defaulted_to_order_date", 1L, (x, y) -> (Long) x + (Long) y);
            addMoney(money, b);
            if (same) os.unchanged++;
            else {
                if (c == null) os.created++;
                else os.changed++;
                List<String> tagKeys = children.tags().getOrDefault(s.key(), Set.of()).stream().sorted().toList();
                @SuppressWarnings("unchecked")
                String brand = Transform.brand(tagKeys.stream().map(k -> (List<String>) SerdeJson.parse(k)).toList());
                bookings.add(new BookingOp(s.key(), checksum, b, tagKeys, c == null ? null : c.dstId(), (String) row.get("leader_member_id"), brand, contractKey));
            }
        }
        // No CLEANUS key, or one that opens no phone, drops every DODA order as if it had gone: such a run would import
        // nothing and mark the orders an earlier run imported as gone, so it is never approvable.
        if (source == Source.CLEANUS && (flagged.containsKey("phone_needs_key") || (undecryptable > 0 && readable == 0))) {
            blocking.add(CLEANUS_KEY_BLOCK);
        }
        Stats ms = new Stats();
        List<MessageOp> messages = new ArrayList<>();
        Set<String> keptMessages = new HashSet<>();
        long orphans = messages(staged, current, source, orderPhone, keptOrders, held, ms, messages, keptMessages, unmapped);
        List<Tomb> tombs = new ArrayList<>();
        // Photos only go on a booking that still exists and whose customer was not erased (unchanged orders included).
        keptBookings.keySet().removeIf(k -> held.containsKey(k) && !"changed_in_app".equals(held.get(k)));
        long orderTombs = tombs(curOrders, keptOrders, ORDERS, tombs);
        long msgTombs = tombs(current.getOrDefault(MESSAGES, Map.of()), keptMessages, MESSAGES, tombs);
        long tagTombs = tombs(current.getOrDefault(TAGS, Map.of()), keptTags, TAGS, tombs);
        CleanusImport.Signs signs = source == Source.CLEANUS ? CleanusImport.signs(staged, current, keptOrders, held, people.leaders(), tables)
                : CleanusImport.Signs.EMPTY;
        tombs.addAll(people.tombs());
        tombs.addAll(signs.tombs());
        CounselorImport.Result desk = switch (source) {
            case COUNSELOR -> CounselorImport.plan(db, staged, current, tables, flagged, unmapped);
            case BRAIN -> BrainImport.plan(db, staged, current, tables, flagged, unmapped, keptBookings);
            case CLEANUS -> new CounselorImport.Result(List.of(), Map.of(), Map.of(), List.of(), null);
        };
        tombs.addAll(desk.tombs());
        if (!unmapped.isEmpty()) blocking.add("unmapped_values");

        Map<String, Object> entities = new TreeMap<>();
        if (source.table(ORDERS).filter(Source.Table::mapped).isPresent()) entities.put(ORDERS, os.json(orderTombs, tables.getOrDefault(ORDERS, 0L)));
        if (source.table(MESSAGES).filter(Source.Table::mapped).isPresent()) entities.put(MESSAGES, ms.json(msgTombs, tables.getOrDefault(MESSAGES, 0L)));
        if (source.table(TAGS).filter(Source.Table::mapped).isPresent()) entities.put(TAGS, ts.json(tagTombs, tables.getOrDefault(TAGS, 0L)));
        entities.putAll(desk.entities());
        entities.putAll(people.entities());
        entities.putAll(signs.entities());
        entities.forEach((name, e) -> {
            if (!Boolean.TRUE.equals(((Map<?, ?>) e).get("balanced"))) blocking.add("unbalanced:" + name);
        });
        Map<String, Object> report = new TreeMap<>();
        report.put("source", source.wire());
        report.put("dump_sha256", dumpSha);
        report.put("options", opt.json());
        if (source == Source.CLEANUS) {
            report.put("decisions", Decisions.json());
            report.put("brands", CleanusImport.brands(db, bookings));
            report.put("later", CleanusImport.later(people, signs, inFlight));
        }
        if (source == Source.COUNSELOR) {
            report.put("decisions", Decisions.Counselor.json());
            report.put("staff", desk.extra());
        }
        if (source == Source.BRAIN) {
            report.put("decisions", Decisions.Brain.json());
            report.putAll(desk.extra());
        }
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
        Map<String, Long> kept = new HashMap<>(desk.kept());
        kept.putAll(people.kept());
        kept.putAll(signs.kept());
        kept.putAll(Map.of(ORDERS, (long) keptOrders.size(), MESSAGES, (long) keptMessages.size(), TAGS, (long) keptTags.size()));
        return new Plan(tagOps, bookings, messages, desk.ops(), people, signs, tombs, kept, report, Codec.sha256Hex(Codec.utf8(SerdeJson.write(report))));
    }

    private static Transform.Result transform(Source source, Map<String, Object> d, Options opt, Map<Integer, byte[]> keys, Map<String, Object> flagged) {
        if (source == Source.BRAIN) {
            // The flag table's note on an imported row (never_filled, completed_without_leader, ...), counted for the owner.
            Transform.Result r = Transform.brain(d);
            if (r.booking() != null) {
                Transform.brainRule(d).map(Transform.BrainRule::flag).ifPresent(f -> flagged.merge("brain_" + f, 1L, (a, b) -> (Long) a + (Long) b));
            }
            return r;
        }
        Long doda = opt.cleanusCompanyId();
        long owner = Transform.num(d.get("owner_company_id"));
        long executor = Transform.num(d.get("executor_company_id"));
        if (doda == null || (owner != doda && executor != doda)) return Transform.Result.dropped("other_company");
        // D8: an open subcontract finishes in CLEANUS; a finished one is out of scope (Q3). Both are counted apart.
        if (owner != executor) return Transform.Result.dropped(Transform.open(d.get("status")) ? "subcontract_in_flight" : "subcontract_q3");
        if (d.get("deleted_at") != null && !Decisions.IMPORT_SOFT_DELETED_ORDERS) return Transform.Result.dropped("deleted_in_source");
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
            Set<String> keptOrders, Map<String, String> held, Stats ms, List<MessageOp> out, Set<String> kept, Map<String, Object> unmapped) {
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
            String kind = Transform.messageKind(s.data().get("kind")).orElse(null);
            if (kind == null) {
                unmapped.merge("message_kind:" + Transform.text(s.data().get("kind")), 1L, (a, b) -> (Long) a + (Long) b);
                ms.drop("unmapped");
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
            Map<String, Object> account = Transform.accountSnapshot(kind, s.data().get("bank_code"), s.data().get("account_number"), s.data().get("holder_name"));
            String body = Transform.text(s.data().get("rendered_body"));
            out.add(new MessageOp(s.key(), s.checksum(), order, Decisions.REDACT_ACCOUNT_DIGITS_IN_SMS ? Transform.maskAccounts(body) : body,
                    Transform.time(s.data().get("created_at")), account, Transform.maskPhone(orderPhone.get(order)), c == null ? null : c.dstId()));
        }
        return orphans;
    }

    /**
     * CLEANUS tag values as tags rows, one per group and name: a live value wins over a deleted one of the same name,
     * then the oldest. Returns each staged value's tags key, for the orders' tags.
     */
    private static Map<String, String> tags(Map<String, List<Staged>> staged, Map<String, Cur> cur, Stats ts, List<TagOp> out, Set<String> kept,
            Map<String, Object> unmapped) {
        Map<String, Staged> groups = new HashMap<>();
        for (Staged g : staged.getOrDefault(TAG_GROUPS, List.of())) groups.put(g.key(), g);
        List<Staged> values = new ArrayList<>(staged.getOrDefault(TAGS, List.of()));
        values.sort(Comparator.comparing((Staged v) -> v.data().get("deleted_at") != null).thenComparingLong(v -> Transform.num(v.data().get("id"))));
        Map<String, String> keyOf = new HashMap<>();
        for (Staged v : values) {
            ts.rows++;
            Staged g = groups.get(Transform.text(v.data().get("tag_id")));
            if (g == null) {
                ts.drop("tag_group_missing");
                continue;
            }
            Transform.Tag t = Transform.cleanusTag(g.data(), v.data()).orElse(null);
            if (t == null) {
                unmapped.merge("tag_color:" + Transform.text(g.data().get("color")), 1L, (a, b) -> (Long) a + (Long) b);
                ts.drop("unmapped");
                continue;
            }
            String key = SerdeJson.write(List.of(t.group(), t.name()));
            keyOf.put(v.key(), key);
            if (!kept.add(key)) {
                ts.drop("same_name_in_group");
                continue;
            }
            String checksum = Codec.sha256Hex(Codec.utf8(v.checksum() + "|" + g.checksum()));
            Cur c = cur.get(key);
            if (c != null && !c.tombstoned() && c.checksum().equals(checksum)) ts.unchanged++;
            else {
                if (c == null) ts.created++;
                else ts.changed++;
                out.add(new TagOp(key, checksum, t, c == null ? null : c.dstId()));
            }
        }
        return keyOf;
    }

    /**
     * The order_intakes, balance_requests, order_tag_values and order_leader_assignments rows of each order; the leader
     * is named only when imported, and whether it is goes into the checksum, so a leader imported later fills it in.
     */
    private static Children children(Map<String, List<Staged>> staged, Map<String, String> tagOfValue, Set<String> leaders, Map<String, Object> flagged) {
        Children ch = new Children();
        for (Staged s : staged.getOrDefault(CleanusImport.ASSIGNMENTS, List.of())) {
            String order = Transform.text(s.data().get("order_id"));
            String member = Transform.text(s.data().get("member_id"));
            boolean imported = leaders.contains(member);
            if (imported) ch.fields().computeIfAbsent(order, k -> new HashMap<>()).put("leader_member_id", member);
            else flagged.merge("assigned_leader_not_imported", 1L, (a, b) -> (Long) a + (Long) b);
            ch.sum(order, s.checksum() + (imported ? "" : ":none"));
        }
        for (Staged s : staged.getOrDefault("order_intakes", List.of())) ch.latest(s, "submitted_at", "intake_submitted_at");
        for (Staged s : staged.getOrDefault("balance_requests", List.of())) ch.latest(s, "requested_at", "balance_requested_at");
        for (Staged s : staged.getOrDefault(ORDER_TAGS, List.of())) {
            String order = Transform.text(s.data().get("order_id"));
            String tag = tagOfValue.get(Transform.text(s.data().get("tag_value_id")));
            if (tag == null) {
                flagged.merge("order_tag_value_not_imported", 1L, (a, b) -> (Long) a + (Long) b);
                continue;
            }
            if (ch.tags().computeIfAbsent(order, k -> new HashSet<>()).add(tag)) ch.sum(order, tag);
        }
        return ch;
    }

    /** Signs wait for their images and leaders (pending); the report counts those that will get the fixed notice. */
    private static void signs(Map<String, List<Staged>> staged, Map<String, Object> flagged) {
        long missing = staged.getOrDefault("order_inspection_signs", List.of()).stream()
                .filter(s -> Transform.SIGN_NOTICE_MISSING.equals(Transform.signNotice(s.data().get("notice")))).count();
        if (missing > 0) flagged.put("inspection_sign_notice_missing", missing);
    }

    static long tombs(Map<String, Cur> cur, Set<String> kept, String entity, List<Tomb> out) {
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
            String status = t == null || t.dropped() ? "dropped" : t.mapped() ? "mapped" : "pending_target";
            rows.put(name, row(name, n, status, t == null ? null : t.target(), staged.getOrDefault(name, List.of()).size()));
        });
        for (Source.Table t : source.tables()) if (!tables.containsKey(t.name()) && !t.dropped()) rows.put(t.name(), row(t.name(), 0L, "missing_in_dump", t.target(), 0));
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

    /**
     * The batch's staged rows, read a page at a time along the primary key: the driver holds one page of raw rows
     * instead of the whole stage next to the parsed copy.
     */
    private static Map<String, List<Staged>> staged(JdbcClient db, UUID batch, Source source) {
        Map<String, List<Staged>> out = new HashMap<>();
        String[] last = {"", ""}; // sorts before every (src_table, src_key)
        int[] got = {STAGE_PAGE};
        while (got[0] == STAGE_PAGE) {
            got[0] = 0;
            Sql.on(db, "SELECT src_table, src_key, data::text, checksum FROM " + source.stageTable()
                    + " WHERE batch_id = $1 AND (src_table, src_key) > ($2, $3) ORDER BY src_table, src_key LIMIT $4", batch, last[0], last[1], STAGE_PAGE)
                    .query(rs -> {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> data = (Map<String, Object>) SerdeJson.parse(rs.getString(3));
                        last[0] = rs.getString(1);
                        last[1] = rs.getString(2);
                        out.computeIfAbsent(last[0], k -> new ArrayList<>()).add(new Staged(last[1], data, versioned(rs.getString(4))));
                        got[0]++;
                    });
        }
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
