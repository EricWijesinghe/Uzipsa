package malkkeum.api.importer;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.importer.Planner.Cur;
import malkkeum.api.importer.Planner.Staged;
import malkkeum.api.importer.Planner.Stats;
import malkkeum.api.importer.Planner.Tomb;
import malkkeum.api.security.Codec;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The CLEANUS leftovers of M7.3 (schema map cleanus-schema-map.md §2.2, #18, #19, #29): team leaders as crew pros with
 * their member uuid as alias, contracts, the leader and contract on each booking, and inspection signs indexed by their
 * R2 key until the files can be copied (D7). The planner calls {@link #people} before the orders and {@link #signs}
 * after them; {@link Importer.Apply} writes in the same order and {@link #undo} reverts these tables.
 */
final class CleanusImport {
    static final String MEMBERS = "company_members";
    static final String CONTRACTS = "contracts";
    static final String SIGNS = "order_inspection_signs";
    static final String ASSIGNMENTS = "order_leader_assignments";
    private static final String ROLES = "company_member_roles";
    private static final String USERS = "users";
    private static final String FILES = "files";
    private static final String PRO_COLS = "name, status, locale";
    private static final String CONTRACT_COLS = "title, active";
    private static final String FILE_COLS = "kind, storage_key, content_type, bytes, booking_id, contract_id, meta";
    private static final String FILE_VALUES = "$1, $2, $3, $4::bigint, $5::uuid, $6::bigint, $7";
    /** Why a member is no longer a leader in CLEANUS (left, withdrawn, now office only); not a data problem such as a phone. */
    private static final Set<String> NO_LONGER_LEADER = Set.of("member_closed", "user_withdrawn", "user_missing", "office_member_invite_by_hand");

    private CleanusImport() {}

    /** An R2 object of the old system: its key, never its contents. */
    record File(String storageKey, String contentType, Long bytes) {}

    /** {@code join}: a crew pros row Uzipsa already had with the same phone, mapped instead of added. */
    record ProOp(String srcKey, String checksum, Transform.Pro p, String dstId, boolean join) {}

    record ContractOp(String srcKey, String checksum, String title, boolean active, File file, String dstId) {}

    /** {@code leaderKey}: the member who took the sign, resolved to the crew pro at commit (null when not imported). */
    record SignOp(String srcKey, String checksum, String orderKey, File file, Map<String, Object> meta, String leaderKey, String dstId) {}

    /**
     * The members and contracts the orders may point at ({@code leaders}, {@code contracts}: imported source keys);
     * {@code suspend}: pros ids of leaders an earlier batch brought in who are no longer leaders in CLEANUS.
     */
    record People(List<ProOp> pros, List<ContractOp> contracts, Set<String> leaders, Set<String> contractKeys, Map<String, Object> entities,
            Map<String, Long> kept, List<Tomb> tombs, long officeMembers, long contractFiles, List<String> suspend) {
        static final People EMPTY = new People(List.of(), List.of(), Set.of(), Set.of(), Map.of(), Map.of(), List.of(), 0, 0, List.of());
    }

    record Signs(List<SignOp> ops, Map<String, Object> entities, Map<String, Long> kept, List<Tomb> tombs) {
        static final Signs EMPTY = new Signs(List.of(), Map.of(), Map.of(), List.of());
    }

    private static Map<String, Staged> byKey(Map<String, List<Staged>> staged, String table) {
        Map<String, Staged> out = new HashMap<>();
        for (Staged s : staged.getOrDefault(table, List.of())) out.put(s.key(), s);
        return out;
    }

    private static void count(Map<String, Object> m, String key) { m.merge(key, 1L, (a, b) -> (Long) a + (Long) b); }

    static People people(JdbcClient db, Map<String, List<Staged>> staged, Map<String, Map<String, Cur>> current, Map<Integer, byte[]> keys,
            Map<String, Long> tables, Map<String, Object> flagged, Map<String, Object> unmapped) {
        Map<String, Staged> users = byKey(staged, USERS);
        Map<String, List<Staged>> roles = new HashMap<>();
        for (Staged r : staged.getOrDefault(ROLES, List.of())) roles.computeIfAbsent(Transform.text(r.data().get("member_id")), k -> new ArrayList<>()).add(r);
        record Candidate(Staged member, Transform.ProResult r, String checksum) {}
        List<Candidate> candidates = new ArrayList<>();
        for (Staged m : staged.getOrDefault(MEMBERS, List.of())) {
            Staged u = users.get(Transform.text(m.data().get("user_id")));
            List<Staged> rs = roles.getOrDefault(m.key(), List.of());
            List<String> parts = new ArrayList<>(rs.stream().map(Staged::checksum).sorted().toList());
            String checksum = Codec.sha256Hex(Codec.utf8(m.checksum() + "|" + (u == null ? "" : u.checksum()) + "|" + String.join(",", parts)));
            candidates.add(new Candidate(m, Transform.cleanusLeader(m.data(), u == null ? null : u.data(),
                    rs.stream().map(r -> Transform.text(r.data().get("role"))).toList(), keys), checksum));
        }
        List<String> phones = candidates.stream().filter(c -> c.r().pro() != null).map(c -> c.r().pro().phone()).distinct().sorted().toList();
        Map<String, String[]> existing = new HashMap<>();
        if (!phones.isEmpty()) {
            Sql.on(db, "SELECT phone, id::text, kind FROM pros WHERE phone = ANY($1)", (Object) phones.toArray(String[]::new))
                    .query((rs, i) -> existing.put(rs.getString(1), new String[] {rs.getString(2), rs.getString(3)})).list();
        }
        Map<String, Cur> cur = current.getOrDefault(MEMBERS, Map.of());
        Stats ps = new Stats();
        List<ProOp> ops = new ArrayList<>();
        Set<String> leaders = new HashSet<>();
        Set<String> seenPhones = new HashSet<>();
        List<String> suspend = new ArrayList<>();
        long office = 0;
        for (Candidate c : candidates) {
            ps.rows++;
            if (c.r().unmapped() != null) {
                count(unmapped, c.r().unmapped());
                ps.drop("unmapped");
                continue;
            }
            if (c.r().pro() == null) {
                if ("office_member_invite_by_hand".equals(c.r().drop())) office++;
                if ("phone_needs_key".equals(c.r().drop())) count(flagged, "leader_phone_needs_key");
                // A leader who left CLEANUS after an earlier batch must not keep the team app: the commit suspends them.
                Cur gone = cur.get(c.member().key());
                if (gone != null && !gone.tombstoned() && NO_LONGER_LEADER.contains(c.r().drop())) {
                    suspend.add(gone.dstId());
                    count(flagged, "leaders_gone_from_cleanus_suspended");
                }
                ps.drop(c.r().drop());
                continue;
            }
            Transform.Pro p = c.r().pro();
            if (!seenPhones.add(p.phone())) {
                count(flagged, "leaders_with_the_same_phone");
                ps.drop("same_phone");
                continue;
            }
            String key = c.member().key();
            Cur was = cur.get(key);
            String[] have = existing.get(p.phone());
            boolean ours = was != null && have != null && was.dstId().equals(have[0]);
            if (have != null && !ours && !"crew".equals(have[1])) {
                count(flagged, "leader_phone_used_by_another_pro");
                ps.drop("phone_used_by_another_pro");
                continue;
            }
            leaders.add(key);
            if (was != null && !was.tombstoned() && was.checksum().equals(c.checksum())) {
                ps.unchanged++;
                continue;
            }
            boolean join = was == null && have != null;
            if (join) ps.joined++;
            else if (was == null) ps.created++;
            else ps.changed++;
            ops.add(new ProOp(key, c.checksum(), p, join ? have[0] : was == null ? null : was.dstId(), join));
        }
        Stats cs = new Stats();
        List<ContractOp> contracts = new ArrayList<>();
        Set<String> contractKeys = new HashSet<>();
        Map<String, Staged> files = byKey(staged, FILES);
        Map<String, Cur> curContracts = current.getOrDefault(CONTRACTS, Map.of());
        long contractFiles = 0;
        for (Staged s : staged.getOrDefault(CONTRACTS, List.of())) {
            cs.rows++;
            String title = Transform.text(s.data().get("title")).strip();
            if (title.isEmpty()) {
                cs.drop("title_blank");
                continue;
            }
            Staged f = files.get(Transform.text(s.data().get("file_id")));
            File file = file(f);
            if (file == null) count(flagged, "contract_file_missing_or_deleted");
            else contractFiles++;
            String checksum = Codec.sha256Hex(Codec.utf8(s.checksum() + "|" + (f == null ? "" : f.checksum())));
            contractKeys.add(s.key());
            Cur was = curContracts.get(s.key());
            if (was != null && !was.tombstoned() && was.checksum().equals(checksum)) {
                cs.unchanged++;
                continue;
            }
            if (was == null) cs.created++;
            else cs.changed++;
            contracts.add(new ContractOp(s.key(), checksum, title, Transform.bool(s.data().get("is_active")), file, was == null ? null : was.dstId()));
        }
        List<Tomb> tombs = new ArrayList<>();
        long memberTombs = Planner.tombs(cur, leaders, MEMBERS, tombs);
        long contractTombs = Planner.tombs(curContracts, contractKeys, CONTRACTS, tombs);
        Map<String, Object> entities = new TreeMap<>();
        entities.put(MEMBERS, ps.json(memberTombs, tables.getOrDefault(MEMBERS, 0L)));
        entities.put(CONTRACTS, cs.json(contractTombs, tables.getOrDefault(CONTRACTS, 0L)));
        return new People(ops, contracts, leaders, contractKeys, entities, Map.of(MEMBERS, (long) leaders.size(), CONTRACTS, (long) contractKeys.size()),
                tombs, office, contractFiles, List.copyOf(suspend));
    }

    /** A live file row as its R2 key; null when the file is missing or deleted in CLEANUS. */
    private static File file(Staged f) {
        if (f == null || "DELETED".equals(Transform.text(f.data().get("status"))) || f.data().get("deleted_at") != null) return null;
        Object bytes = f.data().get("byte_size");
        return new File(Transform.text(f.data().get("storage_key")), (String) f.data().get("content_type"), bytes == null ? null : Transform.num(bytes));
    }

    /**
     * Inspection signs of the imported orders as import_files rows (R2 key, notice, time, leader): the image is copied
     * once DODA gives R2 read access (D7). A sign on an order the app has changed since the import does not overwrite.
     */
    static Signs signs(Map<String, List<Staged>> staged, Map<String, Map<String, Cur>> current, Set<String> keptOrders, Map<String, String> held,
            Set<String> leaders, Map<String, Long> tables) {
        Set<String> stagedOrders = new HashSet<>();
        for (Staged o : staged.getOrDefault(Planner.ORDERS, List.of())) stagedOrders.add(o.key());
        Map<String, Staged> files = byKey(staged, FILES);
        Map<String, Cur> cur = current.getOrDefault(SIGNS, Map.of());
        Stats ss = new Stats();
        List<SignOp> ops = new ArrayList<>();
        Set<String> kept = new HashSet<>();
        for (Staged s : staged.getOrDefault(SIGNS, List.of())) {
            ss.rows++;
            String order = Transform.text(s.data().get("order_id"));
            Staged f = files.get(Transform.text(s.data().get("file_id")));
            File file = file(f);
            String why = !stagedOrders.contains(order) ? "orphan" : !keptOrders.contains(order) ? "order_not_imported" : file == null ? "file_missing_or_deleted" : null;
            if (why != null) {
                ss.drop(why);
                continue;
            }
            String leader = Transform.text(s.data().get("captured_by"));
            String leaderKey = leaders.contains(leader) ? leader : null;
            String checksum = Codec.sha256Hex(Codec.utf8(s.checksum() + "|" + f.checksum() + "|" + leaderKey));
            Cur c = cur.get(s.key());
            boolean same = c != null && !c.tombstoned() && c.checksum().equals(checksum);
            if (!same && held.containsKey(order)) {
                ss.drop("order_held");
                if (c != null && !c.tombstoned()) kept.add(s.key());
                continue;
            }
            kept.add(s.key());
            if (same) {
                ss.unchanged++;
                continue;
            }
            if (c == null) ss.created++;
            else ss.changed++;
            Map<String, Object> meta = new TreeMap<>();
            meta.put("notice", Transform.signNotice(s.data().get("notice")));
            LocalDateTime at = Transform.time(s.data().get("signed_at"));
            meta.put("signed_at", at == null ? null : at.atOffset(java.time.ZoneOffset.ofHours(9)).toString());
            meta.put("cleanus_sign_uuid", Transform.text(s.data().get("uuid")));
            ops.add(new SignOp(s.key(), checksum, order, file, meta, leaderKey, c == null ? null : c.dstId()));
        }
        List<Tomb> tombs = new ArrayList<>();
        long n = Planner.tombs(cur, kept, SIGNS, tombs);
        return new Signs(ops, Map.of(SIGNS, ss.json(n, tables.getOrDefault(SIGNS, 0L))), Map.of(SIGNS, (long) kept.size()), tombs);
    }

    /** What waits for later: files to copy once R2 can be read, open subcontracts left in CLEANUS, office members to invite. */
    static Map<String, Object> later(People people, Signs signs, long subcontractsInFlight) {
        Map<String, Object> m = new TreeMap<>();
        m.put("inspection_sign_files_waiting_for_r2", signs.kept().getOrDefault(SIGNS, 0L));
        m.put("contract_files_waiting_for_r2", people.contractFiles());
        m.put("subcontracts_in_flight_kept_in_cleanus", subcontractsInFlight);
        m.put("office_members_to_invite", people.officeMembers());
        return m;
    }

    /** The brands the bookings name: how many Uzipsa already has (by name) and how many the commit adds. */
    static Map<String, Object> brands(JdbcClient db, List<Planner.BookingOp> ops) {
        List<String> names = ops.stream().map(Planner.BookingOp::brand).filter(java.util.Objects::nonNull).distinct().sorted().toList();
        long existing = names.isEmpty() ? 0
                : Sql.on(db, "SELECT count(*) FROM brands WHERE name = ANY($1)", (Object) names.toArray(String[]::new)).query(Long.class).single();
        return Map.of("wanted", (long) names.size(), "existing", existing, "new", names.size() - existing);
    }

    // ---- commit ----

    /** Writes the leaders; returns every imported member's pros id (earlier batches included). */
    static Map<String, String> applyPros(JdbcClient db, UUID batch, Source source, List<ProOp> ops, List<String> suspend) {
        Map<String, String> ids = Importer.Apply.mapped(db, source, MEMBERS);
        for (String id : suspend) {
            Importer.Apply.logBefore(db, batch, "pros", PRO_COLS, id);
            Sql.on(db, "UPDATE pros SET status = 'suspended' WHERE id = $1::uuid", id).update();
        }
        for (ProOp op : ops) {
            Transform.Pro p = op.p();
            String id;
            if (op.dstId() == null) {
                id = Sql.on(db, "INSERT INTO pros (phone, name, kind, status, locale) VALUES ($1, $2, 'crew', $3, $4) RETURNING id::text", p.phone(), p.name(),
                        p.status(), p.locale()).query(String.class).single();
                Importer.Apply.log(db, batch, "dst_insert", null, null, "pros", id, null);
            } else {
                id = op.dstId();
                if (!op.join()) {
                    Importer.Apply.logBefore(db, batch, "pros", PRO_COLS, id);
                    // A leader the office suspended in Uzipsa stays suspended; a re-import never lets them back in.
                    if (Sql.on(db, "UPDATE pros SET (" + PRO_COLS + ") = ($1, CASE WHEN status = 'suspended' THEN status ELSE $2 END, $3) WHERE id = $4::uuid",
                            p.name(), p.status(), p.locale(), id).update() != 1) {
                        throw ApiError.conflict("import_target_missing");
                    }
                }
            }
            if (!p.alias().isBlank() && Sql.on(db, "INSERT INTO pro_aliases (alias, source, pro_id) VALUES ($1, $2, $3::uuid) ON CONFLICT (alias) DO NOTHING",
                    p.alias(), source.wire(), id).update() == 1) {
                Importer.Apply.log(db, batch, "dst_insert", null, null, "pro_aliases", p.alias(), null);
            }
            Importer.Apply.map(db, batch, source, MEMBERS, op.srcKey(), "pros", id, op.checksum());
            ids.put(op.srcKey(), id);
        }
        return ids;
    }

    /** Writes the contracts and their file index rows; returns every imported contract's id. */
    static Map<String, String> applyContracts(JdbcClient db, UUID batch, Source source, List<ContractOp> ops) {
        Map<String, String> ids = Importer.Apply.mapped(db, source, CONTRACTS);
        for (ContractOp op : ops) {
            String id;
            if (op.dstId() == null) {
                id = Sql.on(db, "INSERT INTO contracts (title, active) VALUES ($1, $2) RETURNING id::text", op.title(), op.active()).query(String.class).single();
                Importer.Apply.log(db, batch, "dst_insert", null, null, "contracts", id, null);
            } else {
                id = op.dstId();
                Importer.Apply.logBefore(db, batch, "contracts", CONTRACT_COLS, id);
                if (Sql.on(db, "UPDATE contracts SET (" + CONTRACT_COLS + ") = ($1, $2) WHERE id = $3::bigint", op.title(), op.active(), id).update() != 1) {
                    throw ApiError.conflict("import_target_missing");
                }
            }
            // shortcut: a contract whose file was deleted in CLEANUS after an import keeps its old index row; the R2 copy
            // step skips objects that are gone, so upgrade only if DODA deletes contract files before the freeze.
            if (op.file() != null) {
                String fileRow = Sql.on(db, "SELECT id::text FROM import_files WHERE kind = 'contract_doc' AND contract_id = $1::bigint", id)
                        .query(String.class).optional().orElse(null);
                file(db, batch, source, fileRow, "contract_doc", null, Long.valueOf(id), op.file(), Map.of());
            }
            Importer.Apply.map(db, batch, source, CONTRACTS, op.srcKey(), "contracts", id, op.checksum());
            ids.put(op.srcKey(), id);
        }
        return ids;
    }

    static void applySigns(JdbcClient db, UUID batch, Source source, List<SignOp> ops, Map<String, String> bookingByOrder, Map<String, String> pros) {
        for (SignOp op : ops) {
            String booking = bookingByOrder.get(op.orderKey());
            if (booking == null) throw ApiError.internal("sign without imported booking " + op.orderKey(), null);
            Map<String, Object> meta = new TreeMap<>(op.meta());
            meta.put("signed_by", op.leaderKey() == null ? null : pros.get(op.leaderKey()));
            String id = file(db, batch, source, op.dstId(), "inspection_sign", booking, null, op.file(), meta);
            Importer.Apply.map(db, batch, source, SIGNS, op.srcKey(), "import_files", id, op.checksum());
        }
    }

    private static String file(JdbcClient db, UUID batch, Source source, String dstId, String kind, String booking, Long contract, File f,
            Map<String, Object> meta) {
        Object[] v = {kind, f.storageKey(), f.contentType(), f.bytes(), booking, contract, Sql.jsonb(meta)};
        if (dstId == null) {
            String id = Sql.on(db, "INSERT INTO import_files (" + FILE_COLS + ", source) VALUES (" + FILE_VALUES + ", $8) RETURNING id::text",
                    Importer.Apply.concat(v, source.wire())).query(String.class).single();
            Importer.Apply.log(db, batch, "dst_insert", null, null, "import_files", id, null);
            return id;
        }
        Importer.Apply.logBefore(db, batch, "import_files", FILE_COLS, dstId);
        if (Sql.on(db, "UPDATE import_files SET (" + FILE_COLS + ") = (" + FILE_VALUES + ") WHERE id = $8::bigint", Importer.Apply.concat(v, dstId)).update() != 1) {
            throw ApiError.conflict("import_target_missing");
        }
        return dstId;
    }

    /**
     * Reverts one log entry of these tables; false for any other table. A leader the batch created stays when anything
     * now refers to it (a crew, a day, a sign-in): deleting it would cascade into the team's own data.
     */
    static boolean undo(JdbcClient db, String kind, String table, String id, String before) {
        if (table == null) return false;
        String delete = switch (table) {
            case "pros" -> "DELETE FROM pros WHERE id = $1::uuid";
            case "pro_aliases" -> "DELETE FROM pro_aliases WHERE alias = $1";
            case "contracts" -> "DELETE FROM contracts WHERE id = $1::bigint";
            case "import_files" -> "DELETE FROM import_files WHERE id = $1::bigint";
            default -> null;
        };
        if (delete == null) return false;
        if ("dst_insert".equals(kind)) {
            if ("pros".equals(table) && Importer.Apply.inUse(db, "pros", id)) return true;
            Sql.on(db, delete, id).update();
            return true;
        }
        String cols = switch (table) {
            case "pros" -> PRO_COLS;
            case "contracts" -> CONTRACT_COLS;
            case "import_files" -> FILE_COLS;
            default -> throw new IllegalStateException("no update to undo on " + table);
        };
        String key = "pros".equals(table) ? "uuid" : "bigint";
        Sql.on(db, "UPDATE " + table + " t SET (" + cols + ") = (SELECT r." + cols.replace(", ", ", r.") + " FROM jsonb_populate_record(NULL::" + table
                + ", $1) r) WHERE t.id = $2::" + key, Sql.jsonb(SerdeJson.parse(before)), id).update();
        return true;
    }
}
