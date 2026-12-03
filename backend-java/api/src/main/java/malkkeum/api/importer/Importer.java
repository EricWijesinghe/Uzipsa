package malkkeum.api.importer;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.importer.Planner.BookingOp;
import malkkeum.api.importer.Planner.MessageOp;
import malkkeum.api.importer.Planner.Plan;
import malkkeum.api.importer.Planner.TagOp;
import malkkeum.api.importer.Planner.Tomb;
import malkkeum.api.jobs.Automation;
import malkkeum.api.security.Features;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One import batch through its life: stage a source dump, dry run (report + hash), approve that hash, commit in one
 * transaction (re-planned, refused if the report changed), revert by batch id (latest committed batch first). An
 * import writes bookings, users, aliases, tags, archived messages, (counselor) the call desk and its prices and (brain)
 * prices, add-ons, the wallets' closing statement and the photo index only: never a payment, outbox row, case, points row,
 * settlement or payout. Bookings are {@code channel='import'}, so the
 * automation guard (migration 9030) skips them.
 */
public final class Importer {
    private static final String KST = "'Asia/Seoul'";
    /** Booking columns an import writes; a revert of an update restores exactly these. */
    private static final String BOOKING_COLS = "user_id, address, visit_date, start_hour, status, estimate, final_price, deposit, paid_amount,"
            + " balance_paid, team_memo, cancelled_at, completed_at, extra_amount, time_slot, stage, depositor_name, area_pyeong, legal_dong_code,"
            + " intake_submitted_at, contract_agreed_at, contract_snapshot, balance_requested_at, balance_collect, pro_id, brand_id, contract_id";
    private static final int BOOKING_N = BOOKING_COLS.split(", ").length;
    /** The source's local (KST) times among the booking columns. */
    private static final Set<String> KST_COLS = Set.of("cancelled_at", "completed_at", "intake_submitted_at", "contract_agreed_at", "balance_requested_at");
    /** Booking link columns typed here, so a null binds as the column's type. */
    private static final Map<String, String> CASTS = Map.of("pro_id", "::uuid", "brand_id", "::bigint", "contract_id", "::bigint");
    /** {@code $1..$n} for BOOKING_COLS, local times read as KST. */
    private static final String BOOKING_VALUES = bookingValues();
    private static final String TAG_COLS = "tag_group, name, color, multi, representative, visible_roles, visible_customer, active, sort";
    private static final String MESSAGE_COLS = "booking_id, phone_masked, body, sent_at, account_snapshot";

    private final JdbcClient db;
    private final TransactionTemplate tx;

    private static String bookingValues() {
        String[] cols = BOOKING_COLS.split(", ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cols.length; i++) {
            sb.append(i == 0 ? "" : ", ").append('$').append(i + 1);
            if (KST_COLS.contains(cols[i])) sb.append("::timestamp AT TIME ZONE ").append(KST);
            sb.append(CASTS.getOrDefault(cols[i], ""));
        }
        return sb.toString();
    }

    /** Batch settings a dry run takes (no secrets): the service imported bookings use, DODA's CLEANUS company id. */
    public record Options(String serviceCode, Long cleanusCompanyId) {
        Map<String, Object> json() {
            Map<String, Object> m = new TreeMap<>();
            m.put("service_code", serviceCode);
            m.put("cleanus_company_id", cleanusCompanyId);
            return m;
        }
    }

    public Importer(JdbcClient db, TransactionTemplate tx) {
        this.db = db;
        this.tx = tx;
    }

    /**
     * Registers a dump and stages it; older open batches of the source are superseded. Returns the batch id. CLEANUS
     * needs DODA's company id here, so no other company's row is ever copied; the batch keeps it for the dry run.
     */
    public UUID stage(Source source, Connection src, UUID jobId, String dumpSha256, Long cleanusCompanyId, UUID actor) {
        if (dumpSha256 == null || !dumpSha256.matches("[0-9a-f]{64}")) throw ApiError.badRequest("invalid_dump_sha256");
        Long company = source == Source.CLEANUS ? cleanusCompanyId : null;
        if (source == Source.CLEANUS && company == null) throw ApiError.badRequest("cleanus_company_id_missing");
        UUID batch = UUID.randomUUID();
        return tx.execute(st -> {
            Sql.on(db, "UPDATE import_batches SET state = 'superseded' WHERE source = $1 AND state IN ('staged', 'reported', 'approved')", source.wire()).update();
            Sql.on(db, "DELETE FROM " + source.stageTable() + " s USING import_batches b WHERE b.id = s.batch_id AND b.state = 'superseded'").update();
            Sql.on(db, "INSERT INTO import_batches (id, source, job_id, dump_sha256, options, created_by) VALUES ($1, $2, $3, $4, $5, $6)",
                    batch, source.wire(), jobId, dumpSha256, Sql.jsonb(new Options(null, company).json()), actor).update();
            Map<String, Long> counts;
            try {
                counts = Stager.stage(src, db, batch, source, company);
            } catch (Stager.Drift e) {
                throw ApiError.conflict("import_schema_drift:" + e.getMessage());
            } catch (SQLException e) {
                throw ApiError.internal("source read failed", e);
            }
            Sql.on(db, "UPDATE import_batches SET source_tables = $2 WHERE id = $1", batch, Sql.jsonb(counts)).update();
            audit(actor, "import.stage", batch, Json.obj("source", source.wire(), "dump_sha256", dumpSha256));
            return batch;
        });
    }

    private record Batch(UUID id, Source source, String state, String dumpSha, Map<String, Long> tables, Options options, String reportHash) {}

    @SuppressWarnings("unchecked")
    private Batch load(UUID id, boolean lock) {
        return Sql.on(db, "SELECT source, state, dump_sha256, source_tables::text, options::text, report_hash FROM import_batches WHERE id = $1"
                + (lock ? " FOR UPDATE" : ""), id).query((rs, i) -> {
                    Map<String, Object> o = (Map<String, Object>) SerdeJson.parse(rs.getString(5));
                    Map<String, Long> t = new HashMap<>();
                    ((Map<String, Object>) SerdeJson.parse(rs.getString(4))).forEach((k, v) -> t.put(k, (Long) v));
                    return new Batch(id, Source.parse(rs.getString(1)).orElseThrow(), rs.getString(2), rs.getString(3), t,
                            new Options((String) o.get("service_code"), (Long) o.get("cleanus_company_id")), rs.getString(6));
                }).optional().orElseThrow(ApiError::notFound);
    }

    /** Plans the batch and stores the report; any earlier approval is void. {@code keys}: CLEANUS AES keys, never stored. */
    public Map<String, Object> dryRun(UUID id, String serviceCode, Map<Integer, byte[]> keys, UUID actor) {
        tx.executeWithoutResult(st -> {
            Batch b = load(id, true);
            if (!List.of("staged", "reported", "approved").contains(b.state())) throw ApiError.conflict("import_batch_closed");
            Options opt = new Options(serviceCode, b.options().cleanusCompanyId());
            Plan p = Planner.plan(db, id, b.source(), b.dumpSha(), b.tables(), opt, keys);
            Sql.on(db, "UPDATE import_batches SET state = 'reported', options = $2, report = $3, report_hash = $4, approved_by = NULL, approved_at = NULL WHERE id = $1",
                    id, Sql.jsonb(opt.json()), Sql.jsonb(p.report()), p.hash()).update();
            audit(actor, "import.dry_run", id, Json.obj("report_hash", p.hash()));
        });
        return view(id);
    }

    /** Approves exactly the report the developer read: the hash must match and nothing may block. */
    public void approve(UUID id, String hash, UUID actor) {
        tx.executeWithoutResult(st -> {
            Batch b = load(id, true);
            if (!"reported".equals(b.state())) throw ApiError.conflict("import_not_reported");
            if (hash == null || !hash.equals(b.reportHash())) throw ApiError.conflict("import_report_hash_mismatch");
            boolean blocked = Sql.on(db, "SELECT jsonb_array_length(report->'blocking') > 0 FROM import_batches WHERE id = $1", id).query(Boolean.class).single();
            if (blocked) throw ApiError.conflict("import_report_blocked");
            Sql.on(db, "UPDATE import_batches SET state = 'approved', approved_by = $2, approved_at = now() WHERE id = $1", id, actor).update();
            audit(actor, "import.approve", id, Json.obj("report_hash", hash));
        });
    }

    /** Commits an approved batch in one transaction; refused when the re-planned report differs from the approved one. */
    public Map<String, Object> commit(UUID id, Map<Integer, byte[]> keys, UUID actor) {
        tx.executeWithoutResult(st -> {
            Batch b = load(id, true);
            if (!"approved".equals(b.state())) throw ApiError.conflict("import_not_approved");
            // The owner signs off the counselor report before its switch goes on; the switch only guards the writes.
            if (b.source() == Source.COUNSELOR && !Features.on(db, Features.IMPORT_COUNSELOR)) throw ApiError.conflict("import_switched_off");
            if (b.source() == Source.BRAIN && !Features.on(db, Features.IMPORT_BRAIN)) throw ApiError.conflict("import_switched_off");
            if (b.source() == Source.CLEANUS && !Features.on(db, Features.IMPORT_CLEANUS)) throw ApiError.conflict("import_switched_off");
            Plan p = Planner.plan(db, id, b.source(), b.dumpSha(), b.tables(), b.options(), keys);
            if (!p.hash().equals(b.reportHash())) throw ApiError.conflict("import_report_changed");
            Apply.run(db, b.id(), b.source(), b.options().serviceCode(), p);
            Apply.snapshotAfter(db, b.id());
            verify(b.source(), p);
            // Pending-target rows stay staged for Phase 1-3; the mapped ones now live in Uzipsa.
            Sql.on(db, "DELETE FROM " + b.source().stageTable() + " WHERE batch_id = $1 AND src_table = ANY($2)", id,
                    (Object) b.source().tables().stream().filter(Source.Table::mapped).map(Source.Table::name).toArray(String[]::new)).update();
            Sql.on(db, "UPDATE import_batches SET state = 'committed', committed_at = clock_timestamp() WHERE id = $1", id).update();
            // The wallets' closing statement: totals only, nothing paid out (PLAN-final §9).
            if (b.source() == Source.BRAIN) audit(actor, "import.wallet_closeout", id, Json.obj("wallets", p.report().get("wallets")));
            audit(actor, "import.commit", id, Json.obj("tags", (long) p.tags().size(), "bookings", (long) p.bookings().size(), "messages",
                    (long) p.messages().size(), "desk_rows", (long) p.desk().size(), "tombstones", (long) p.tombs().size()));
        });
        return view(id);
    }

    /** Destination counts must equal the report's kept source rows for every mapped entity. */
    private void verify(Source source, Plan p) {
        for (Map.Entry<String, Long> e : p.kept().entrySet()) {
            long live = Sql.on(db, "SELECT count(*) FROM import_rows WHERE source = $1 AND entity = $2 AND tombstoned_at IS NULL", source.wire(), e.getKey())
                    .query(Long.class).single();
            if (live != e.getValue()) throw ApiError.internal("import count mismatch for " + e.getKey() + ": " + live + " != " + e.getValue(), null);
        }
    }

    /** Undoes the latest committed batch: its rows are deleted, updated rows and the import map restored. */
    public Map<String, Object> revert(UUID id, UUID actor) {
        try {
            revertTx(id, actor);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw ApiError.conflict("import_revert_in_use"); // a row the batch created is now used (a sign-in, a new booking)
        }
        return view(id);
    }

    private void revertTx(UUID id, UUID actor) {
        tx.executeWithoutResult(st -> {
            Batch b = load(id, true);
            if (!"committed".equals(b.state())) throw ApiError.conflict("import_not_committed");
            UUID latest = db.sql("SELECT id FROM import_batches WHERE state = 'committed' ORDER BY committed_at DESC, id DESC LIMIT 1").query(UUID.class).single();
            if (!latest.equals(id)) throw ApiError.conflict("import_revert_newer_first");
            // After the switch-over Uzipsa is that system's only live copy; the cutover switch goes off first (the kill switch).
            if (Sql.on(db, "SELECT EXISTS (SELECT 1 FROM settings WHERE key = 'reg.' || $1 AND value = 'true'::jsonb)",
                    Automation.cutoverKey(b.source().wire())).query(Boolean.class).single()) {
                throw ApiError.conflict("import_revert_after_cutover");
            }
            if (Apply.editedSince(db, id) > 0) throw ApiError.conflict("import_revert_edited");
            long kept = Apply.undo(db, id);
            Sql.on(db, "UPDATE import_batches SET state = 'reverted', reverted_at = now() WHERE id = $1", id).update();
            audit(actor, "import.revert", id, Json.obj("users_kept", kept));
        });
    }

    /** The batch with its report and the Korean summary. */
    public Map<String, Object> view(UUID id) {
        return Sql.on(db, "SELECT source, state, dump_sha256, report::text, report_hash, created_at, approved_at, committed_at, reverted_at FROM import_batches WHERE id = $1", id)
                .query((rs, i) -> {
                    Object report = rs.getString(4) == null ? null : SerdeJson.parse(rs.getString(4));
                    Map<String, Object> m = Json.obj("id", id.toString(), "source", rs.getString(1), "state", rs.getString(2), "dump_sha256", rs.getString(3),
                            "report", report, "report_hash", rs.getString(5), "created_at", ts(rs, 6), "approved_at", ts(rs, 7), "committed_at", ts(rs, 8),
                            "reverted_at", ts(rs, 9));
                    m.put("summary_ko", report == null ? null : Summary.korean(report));
                    return m;
                }).optional().orElseThrow(ApiError::notFound);
    }

    public List<Map<String, Object>> list() {
        return db.sql("SELECT id, source, state, report_hash, created_at, committed_at FROM import_batches ORDER BY created_at DESC LIMIT 50")
                .query((rs, i) -> Json.obj("id", rs.getString(1), "source", rs.getString(2), "state", rs.getString(3), "report_hash", rs.getString(4),
                        "created_at", ts(rs, 5), "committed_at", ts(rs, 6))).list();
    }

    private static String ts(java.sql.ResultSet rs, int col) throws SQLException {
        java.time.OffsetDateTime t = rs.getObject(col, java.time.OffsetDateTime.class);
        return t == null ? null : t.toInstant().toString();
    }

    private void audit(UUID actor, String action, UUID batch, Map<String, Object> data) {
        Sql.on(db, "INSERT INTO audit_log (actor_role, actor_id, action, target, data) VALUES ('staff', $1, $2, $3, $4)", actor, action, batch.toString(),
                Sql.jsonb(data)).update();
    }

    /** The writes of one commit and their undo. */
    static final class Apply {
        private Apply() {}

        static void run(JdbcClient db, UUID batch, Source source, String service, Plan p) {
            Journal.run(db, batch, source, () -> write(db, batch, source, service, p));
        }

        private static void write(JdbcClient db, UUID batch, Source source, String service, Plan p) {
            Map<String, UUID> users = known(db, p.bookings());
            Map<String, String> pros = CleanusImport.applyPros(db, batch, source, p.people().pros(), p.people().suspend());
            Map<String, String> contracts = CleanusImport.applyContracts(db, batch, source, p.people().contracts());
            Map<String, Long> brands = new HashMap<>();
            Map<String, String> tagIds = mapped(db, source, Planner.TAGS);
            for (TagOp op : p.tags()) tagIds.put(op.srcKey(), tag(db, batch, source, op));
            Map<String, String> bookingByOrder = mapped(db, source, Planner.ORDERS);
            for (BookingOp op : p.bookings()) {
                Object[] links = {op.leaderKey() == null ? null : UUID.fromString(pros.get(op.leaderKey())),
                        op.brand() == null ? null : brand(db, batch, brands, op.brand()), op.contractKey() == null ? null : Long.valueOf(contracts.get(op.contractKey()))};
                String id = booking(db, batch, source, service, op, user(db, batch, users, op.b()), links);
                bookingTags(db, batch, id, op.tagKeys().stream().map(k -> Long.valueOf(tagIds.get(k))).toArray(Long[]::new), op.dstId() == null);
                bookingByOrder.put(op.srcKey(), id);
            }
            for (MessageOp op : p.messages()) message(db, batch, source, op, bookingByOrder.get(op.orderKey()));
            CleanusImport.applySigns(db, batch, source, p.signs().ops(), bookingByOrder, pros);
            CounselorImport.apply(db, batch, source, p.desk());
            for (Tomb t : p.tombs()) {
                logMap(db, batch, source, t.entity(), t.srcKey());
                Sql.on(db, "UPDATE import_rows SET tombstoned_at = now(), batch_id = $4 WHERE source = $1 AND entity = $2 AND src_key = $3",
                        source.wire(), t.entity(), t.srcKey(), batch).update();
            }
        }

        /** Source key to destination id of an entity's imported rows. */
        static Map<String, String> mapped(JdbcClient db, Source source, String entity) {
            Journal.flush(db);
            Map<String, String> out = new HashMap<>();
            Sql.on(db, "SELECT src_key, dst_id FROM import_rows WHERE source = $1 AND entity = $2", source.wire(), entity)
                    .query((rs, i) -> out.put(rs.getString(1), rs.getString(2))).list();
            return out;
        }

        private static String tag(JdbcClient db, UUID batch, Source source, TagOp op) {
            Transform.Tag t = op.t();
            Object[] v = {t.group(), t.name(), t.color(), t.multi(), t.representative(), t.visibleRoles().toArray(String[]::new), t.visibleCustomer(),
                    t.active(), t.sort()};
            String id;
            if (op.dstId() == null) {
                id = Sql.on(db, "INSERT INTO tags (" + TAG_COLS + ") VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9) RETURNING id::text", v).query(String.class).single();
                log(db, batch, "dst_insert", null, null, "tags", id, null);
            } else {
                id = op.dstId();
                logBefore(db, batch, "tags", TAG_COLS, id);
                if (Sql.on(db, "UPDATE tags SET (" + TAG_COLS + ") = ($1, $2, $3, $4, $5, $6, $7, $8, $9) WHERE id = $10::bigint", concat(v, id)).update() != 1) {
                    throw ApiError.conflict("import_target_missing");
                }
            }
            map(db, batch, source, Planner.TAGS, op.srcKey(), "tags", id, op.checksum());
            return id;
        }

        /**
         * Puts the source's tags on the booking. On an update the booking's tag set is logged whole first (the revert puts
         * it back), imported tags the source no longer has come off, and tags the office added in the app stay.
         */
        private static void bookingTags(JdbcClient db, UUID batch, String booking, Long[] tags, boolean fresh) {
            if (!fresh) {
                Journal.flush(db);
                Sql.on(db, "INSERT INTO import_log (batch_id, kind, dst_table, dst_id, before) SELECT $1, 'dst_update', 'booking_tags', $2,"
                        + " COALESCE(jsonb_agg(to_jsonb(bt)), '[]'::jsonb) FROM booking_tags bt WHERE bt.booking_id::text = $2", batch, booking).update();
                Sql.on(db, "DELETE FROM booking_tags bt USING tags t WHERE bt.booking_id = $1::uuid AND t.id = bt.tag_id AND t.tag_group IS NOT NULL"
                        + " AND t.id <> ALL($2::bigint[])", booking, tags).update();
            }
            if (tags.length > 0) {
                Sql.on(db, "INSERT INTO booking_tags (booking_id, tag_id) SELECT $1::uuid, t FROM unnest($2::bigint[]) t ON CONFLICT DO NOTHING", booking, tags)
                        .update();
            }
        }

        /** Finds the brand by name (the counselor import or the office may have made it) or creates one. */
        private static Long brand(JdbcClient db, UUID batch, Map<String, Long> cache, String name) {
            Long known = cache.get(name);
            if (known != null) return known;
            Long id = Sql.on(db, "SELECT id FROM brands WHERE name = $1", name).query(Long.class).optional().orElse(null);
            if (id == null) {
                id = Sql.on(db, "INSERT INTO brands (name) VALUES ($1) RETURNING id", name).query(Long.class).single();
                log(db, batch, "dst_insert", null, null, "brands", id.toString(), null);
            }
            cache.put(name, id);
            return id;
        }

        /** The customers that already exist for the bookings' phones, in one query instead of one per booking. */
        private static Map<String, UUID> known(JdbcClient db, List<BookingOp> ops) {
            Map<String, UUID> out = new HashMap<>();
            String[] phones = ops.stream().map(op -> op.b().phone()).distinct().toArray(String[]::new);
            for (String phone : phones) out.put(phone, null); // looked up: a null means none yet, so user() creates without asking again
            if (phones.length > 0) {
                Sql.on(db, "SELECT phone, id FROM users WHERE phone = ANY($1)", (Object) phones).query((rs, i) -> out.put(rs.getString(1), rs.getObject(2, UUID.class)))
                        .list();
            }
            return out;
        }

        /** Finds the customer by phone (across every source and the app) or creates one. */
        private static UUID user(JdbcClient db, UUID batch, Map<String, UUID> cache, Transform.Booking b) {
            UUID known = cache.get(b.phone());
            if (known != null) return known;
            UUID id = cache.containsKey(b.phone()) ? null : Sql.on(db, "SELECT id FROM users WHERE phone = $1", b.phone()).query(UUID.class).optional().orElse(null);
            if (id == null) {
                id = Sql.on(db, "INSERT INTO users (phone, name) VALUES ($1, $2) RETURNING id", b.phone(), b.name()).query(UUID.class).single();
                log(db, batch, "dst_insert", null, null, "users", id.toString(), null);
            }
            cache.put(b.phone(), id);
            return id;
        }

        /** {@code links}: the booking's pros id, brand id and contract id (CLEANUS; null otherwise). */
        private static String booking(JdbcClient db, UUID batch, Source source, String service, BookingOp op, UUID user, Object[] links) {
            Transform.Booking b = op.b();
            Object address = Sql.jsonb(Json.obj("kind", "home", "label", "", "road_address", b.road(), "detail", b.detail(), "size_pyeong", b.sizePyeong()));
            // area_pyeong must be above 0 (9073); an unknown size stays in the address only.
            Long area = b.sizePyeong() != null && b.sizePyeong() > 0 ? b.sizePyeong() : null;
            Object[] v = {user, address, b.visitDate(), b.startHour(), b.status(), b.estimate(), b.finalPrice(), b.deposit(), b.paidAmount(), b.balancePaid(),
                    b.memo(), b.cancelledAt(), b.completedAt(), b.extra() == null ? 0L : b.extra(), b.timeSlot(), b.stage(), b.depositorName(), area,
                    b.legalDongCode(), b.intakeSubmittedAt(), b.contractAgreedAt(), Sql.jsonb(b.contractSnapshot()), b.balanceRequestedAt(), b.balanceCollect(),
                    links[0], links[1], links[2]};
            String id;
            int n = BOOKING_N;
            if (op.dstId() == null) {
                id = Sql.on(db, "INSERT INTO bookings (number, service_code, district_code, created_at, pre_v1, channel, source_system, payment_mode, " + BOOKING_COLS
                        + ") VALUES ($" + (n + 1) + ", $" + (n + 2) + ", '', COALESCE($" + (n + 3) + "::timestamp AT TIME ZONE " + KST + ", now()), TRUE, 'import', $"
                        + (n + 4) + ", 'offline', " + BOOKING_VALUES + ") RETURNING id::text",
                        concat(v, source.numberPrefix() + "-" + op.srcKey(), service, b.createdAt(), source.wire())).query(String.class).single();
                log(db, batch, "dst_insert", null, null, "bookings", id, null);
                if (!b.aliases().isEmpty()) {
                    Sql.on(db, "INSERT INTO booking_aliases (alias, source, booking_id) SELECT a, $2, $3::uuid FROM unnest($1::text[]) a",
                            b.aliases().toArray(String[]::new), source.wire(), id).update();
                    for (String alias : b.aliases()) log(db, batch, "dst_insert", null, null, "booking_aliases", alias, null);
                }
            } else {
                id = op.dstId();
                logBefore(db, batch, "bookings", BOOKING_COLS, id);
                int updated = Sql.on(db, "UPDATE bookings SET (" + BOOKING_COLS + ", updated_at) = (" + BOOKING_VALUES + ", now()) WHERE id = $" + (n + 1) + "::uuid",
                        concat(v, id)).update();
                if (updated != 1) throw ApiError.conflict("import_target_missing");
            }
            map(db, batch, source, Planner.ORDERS, op.srcKey(), "bookings", id, op.checksum());
            return id;
        }

        private static void message(JdbcClient db, UUID batch, Source source, MessageOp op, String booking) {
            if (booking == null) throw ApiError.internal("message without imported booking " + op.orderKey(), null);
            Object[] v = {booking, op.phoneMasked(), op.body(), op.sentAt(), Sql.jsonb(op.account())};
            String id;
            if (op.dstId() == null) {
                id = Sql.on(db, "INSERT INTO message_archive (source, " + MESSAGE_COLS + ") VALUES ($6, $1::uuid, $2, $3, $4::timestamp AT TIME ZONE " + KST
                        + ", $5) RETURNING id::text", concat(v, source.wire())).query(String.class).single();
                log(db, batch, "dst_insert", null, null, "message_archive", id, null);
            } else {
                id = op.dstId();
                logBefore(db, batch, "message_archive", MESSAGE_COLS, id);
                Sql.on(db, "UPDATE message_archive SET (" + MESSAGE_COLS + ") = ($1::uuid, $2, $3, $4::timestamp AT TIME ZONE " + KST + ", $5) WHERE id = $6::bigint",
                        concat(v, id)).update();
            }
            map(db, batch, source, Planner.MESSAGES, op.srcKey(), "message_archive", id, op.checksum());
        }

        static void map(JdbcClient db, UUID batch, Source source, String entity, String key, String table, String id, String checksum) {
            if (Journal.map(db, batch, source, entity, key, table, id, checksum)) return;
            logMap(db, batch, source, entity, key);
            Sql.on(db, """
                    INSERT INTO import_rows (source, entity, src_key, dst_table, dst_id, checksum, batch_id) VALUES ($1, $2, $3, $4, $5, $6, $7)
                    ON CONFLICT (source, entity, src_key) DO UPDATE SET dst_table = EXCLUDED.dst_table, dst_id = EXCLUDED.dst_id,
                        checksum = EXCLUDED.checksum, batch_id = EXCLUDED.batch_id, tombstoned_at = NULL""",
                    source.wire(), entity, key, table, id, checksum, batch).update();
        }

        private static void logMap(JdbcClient db, UUID batch, Source source, String entity, String key) {
            Journal.flush(db);
            Sql.on(db, """
                    INSERT INTO import_log (batch_id, kind, entity, src_key, before)
                    VALUES ($1, 'map', $2, $3, (SELECT to_jsonb(r) FROM import_rows r WHERE r.source = $4 AND r.entity = $2 AND r.src_key = $3))""",
                    batch, entity, key, source.wire()).update();
        }

        /** Keeps only the columns the import writes (never an access code). Names are this class's constants, never input. */
        static void logBefore(JdbcClient db, UUID batch, String table, String cols, String id) {
            Journal.flush(db);
            Sql.on(db, "INSERT INTO import_log (batch_id, kind, dst_table, dst_id, before) SELECT $1, 'dst_update', $2, $3, to_jsonb(t) FROM (SELECT " + cols
                    + " FROM " + table + " WHERE id::text = $3) t", batch, table, id).update();
        }

        static void log(JdbcClient db, UUID batch, String kind, String entity, String key, String table, String id, Object before) {
            if (Journal.log(db, batch, kind, entity, key, table, id, before)) return;
            Sql.on(db, "INSERT INTO import_log (batch_id, kind, entity, src_key, dst_table, dst_id, before) VALUES ($1, $2, $3, $4, $5, $6, $7)",
                    batch, kind, entity, key, table, id, Sql.jsonb(before)).update();
        }

        /**
         * Replays the batch's log backwards. A customer the batch created stays when anything now refers to it (a sign-in,
         * address, coupon, consent): deleting it would cascade into the customer's own data. Returns how many stayed.
         */
        static long undo(JdbcClient db, UUID batch) {
            long kept = 0;
            record Entry(String kind, String entity, String srcKey, String table, String id, String before) {}
            List<Entry> log = Sql.on(db, "SELECT kind, entity, src_key, dst_table, dst_id, before::text FROM import_log WHERE batch_id = $1 ORDER BY id DESC", batch)
                    .query((rs, i) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6))).list();
            String source = Sql.on(db, "SELECT source FROM import_batches WHERE id = $1", batch).query(String.class).single();
            for (Entry e : log) {
                if (!"map".equals(e.kind()) && CounselorImport.undo(db, e.kind(), e.table(), e.id(), e.before())) continue;
                if (!"map".equals(e.kind()) && CleanusImport.undo(db, e.kind(), e.table(), e.id(), e.before())) continue;
                if ("dst_insert".equals(e.kind()) && "users".equals(e.table()) && inUse(db, "users", e.id())) {
                    kept++;
                    continue;
                }
                // The batch's own rows on the booking are gone by now (logged after it); anything left is the office's
                // (a note, a deposit link, a refund, field photos) and would go with it by cascade.
                if ("dst_insert".equals(e.kind()) && "bookings".equals(e.table()) && inUse(db, "bookings", e.id())) {
                    throw ApiError.conflict("import_revert_in_use");
                }
                switch (e.kind()) {
                    case "dst_insert" -> Sql.on(db, switch (e.table()) {
                        case "users" -> "DELETE FROM users WHERE id = $1::uuid";
                        case "bookings" -> "DELETE FROM bookings WHERE id = $1::uuid";
                        case "booking_aliases" -> "DELETE FROM booking_aliases WHERE alias = $1";
                        case "tags" -> "DELETE FROM tags WHERE id = $1::bigint";
                        case "message_archive" -> "DELETE FROM message_archive WHERE id = $1::bigint";
                        default -> throw new IllegalStateException("unknown import table " + e.table());
                    }, e.id()).update();
                    case "dst_update" -> {
                        if ("booking_tags".equals(e.table())) Sql.on(db, "DELETE FROM booking_tags WHERE booking_id = $1::uuid", e.id()).update();
                        Sql.on(db, switch (e.table()) {
                            case "bookings" -> "UPDATE bookings b SET (" + BOOKING_COLS + ") = (SELECT " + prefixed(BOOKING_COLS)
                                    + " FROM jsonb_populate_record(NULL::bookings, $1) r) WHERE b.id = $2::uuid";
                            case "message_archive" -> "UPDATE message_archive m SET (" + MESSAGE_COLS + ") = (SELECT " + prefixed(MESSAGE_COLS)
                                    + " FROM jsonb_populate_record(NULL::message_archive, $1) r) WHERE m.id = $2::bigint";
                            case "tags" -> "UPDATE tags t SET (" + TAG_COLS + ") = (SELECT " + prefixed(TAG_COLS)
                                    + " FROM jsonb_populate_record(NULL::tags, $1) r) WHERE t.id = $2::bigint";
                            case "booking_tags" -> "INSERT INTO booking_tags SELECT * FROM jsonb_populate_recordset(NULL::booking_tags, $1)";
                            default -> throw new IllegalStateException("unknown import table " + e.table());
                        }, Sql.jsonb(SerdeJson.parse(e.before())), e.id()).update();
                    }
                    default -> {
                        if (e.before() == null) Sql.on(db, "DELETE FROM import_rows WHERE source = $1 AND entity = $2 AND src_key = $3", source, e.entity(), e.srcKey()).update();
                        else Sql.on(db, """
                                UPDATE import_rows t SET dst_table = r.dst_table, dst_id = r.dst_id, checksum = r.checksum, batch_id = r.batch_id,
                                    tombstoned_at = r.tombstoned_at
                                FROM jsonb_populate_record(NULL::import_rows, $1) r WHERE t.source = r.source AND t.entity = r.entity AND t.src_key = r.src_key""",
                                Sql.jsonb(SerdeJson.parse(e.before()))).update();
                    }
                }
            }
            return kept;
        }

        /**
         * Whether any row refers to the {@code users} or {@code pros} row, over every single-column foreign key to that
         * table. {@code table} is one of this package's constants, never input.
         */
        static boolean inUse(JdbcClient db, String table, String id) {
            if (!List.of("users", "pros", "bookings").contains(table)) throw new IllegalArgumentException(table);
            List<String> refs = db.sql("SELECT format('SELECT 1 FROM %s WHERE %I = $1::uuid', c.conrelid::regclass, a.attname)"
                    + " FROM pg_constraint c JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]"
                    + " WHERE c.contype = 'f' AND c.confrelid = '" + table + "'::regclass AND cardinality(c.conkey) = 1"
                    // A fresh booking's imported tags are not logged and go with it.
                    + " AND c.conrelid <> 'booking_tags'::regclass ORDER BY 1").query(String.class).list();
            return !refs.isEmpty() && Sql.on(db, "SELECT EXISTS (" + String.join(" UNION ALL ", refs) + ")", id).query(Boolean.class).single();
        }

        /** The booking row as compared; a revert of a newer batch moves updated_at and version without an office edit. */
        private static final String ROW_NOW = "(to_jsonb(b) - 'updated_at' - 'version')";

        /**
         * Keeps each booking the batch inserted or updated as it stood right after the commit (the whole row), so a revert
         * can tell whether the office has changed it since.
         */
        static void snapshotAfter(JdbcClient db, UUID batch) {
            Sql.on(db, "UPDATE import_log l SET after = (SELECT " + ROW_NOW + " FROM bookings b WHERE b.id::text = l.dst_id)"
                    + " WHERE l.batch_id = $1 AND l.dst_table = 'bookings' AND l.kind IN ('dst_insert', 'dst_update')", batch).update();
        }

        /**
         * Bookings of the batch changed in Uzipsa since its commit: a revert would delete them or put the old values
         * back over the office's edits. A batch committed before the snapshot existed has none to compare.
         */
        static long editedSince(JdbcClient db, UUID batch) {
            return Sql.on(db, "SELECT count(*) FROM import_log l JOIN bookings b ON b.id::text = l.dst_id WHERE l.batch_id = $1"
                    + " AND l.dst_table = 'bookings' AND l.after IS NOT NULL AND l.after IS DISTINCT FROM " + ROW_NOW, batch).query(Long.class).single();
        }

        private static String prefixed(String cols) { return "r." + cols.replace(", ", ", r."); }

        static Object[] concat(Object[] a, Object... b) {
            Object[] out = java.util.Arrays.copyOf(a, a.length + b.length);
            System.arraycopy(b, 0, out, a.length, b.length);
            return out;
        }
    }
}
