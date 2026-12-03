package malkkeum.api.demo;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sample data for demos and training: load fills the app's tables with a coherent Korean dataset, clear removes
 * exactly what load wrote. Every row load writes is listed in {@code demo_rows}; demo people use reserved phone
 * numbers, {@code .invalid} emails, {@code demo_} provider ids and passwords nobody knows; load never calls a provider
 * and refuses over real bookings or payments unless forced. rust: demo/mod.rs.
 */
public final class Demo {
    /** Fixed seed: the same run always produces the same names, amounts and choices. */
    static final long DEMO_SEED = 0x004D_414C_4B45_554DL;
    /** Advisory lock so two loads or a load and a clear never interleave. */
    private static final long DEMO_LOCK = 0x6D61_6C6BL;
    static final String PLACEHOLDER_FILE = "de30de30de30de30de30de30de30de30.png";
    private static final String PLACEHOLDER_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";
    static final ZoneOffset KST = ZoneOffset.ofHours(9);
    /** Every table load can write, with its primary-key column, children before parents. */
    static final List<String[]> CLEAR_ORDER = List.of(
            new String[] {"chat_messages", "id"}, new String[] {"notifications", "id"}, new String[] {"push_tokens", "token"},
            new String[] {"audit_log", "id"}, new String[] {"uploads", "id"}, new String[] {"refresh_tokens", "token_hash"},
            new String[] {"otp_codes", "id"}, new String[] {"user_identities", "id"}, new String[] {"reviews", "booking_id"},
            new String[] {"completion_reports", "booking_id"}, new String[] {"settlements", "id"}, new String[] {"quotes", "id"},
            new String[] {"payments", "id"}, new String[] {"checkouts", "id"}, new String[] {"chat_threads", "id"}, new String[] {"bookings", "id"},
            new String[] {"coupons", "id"}, new String[] {"payment_methods", "id"}, new String[] {"addresses", "id"},
            new String[] {"partner_prefs", "pro_id"}, new String[] {"payout_accounts", "pro_id"}, new String[] {"team_members", "id"},
            new String[] {"pros", "id"}, new String[] {"users", "id"}, new String[] {"staff", "id"}, new String[] {"content_items", "id"});

    private Demo() {}

    /** Why a load or clear did not happen. */
    public static final class DemoError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public enum Kind { ALREADY_LOADED, REAL_DATA, DB, IO, DATA }

        private final Kind kind;

        DemoError(Kind kind, String message, Throwable cause) {
            super(message, cause);
            this.kind = kind;
        }

        public Kind kind() { return kind; }
    }

    /** Rows written (load) or removed (clear), per table: load in table-name order, clear in clear order. */
    public record Report(List<Map.Entry<String, Long>> tables) {
        /** serde's Vec<(String, u64)>: an array of [table, rows] pairs. */
        public List<Object> json() { return tables.stream().map(e -> (Object) List.of(e.getKey(), e.getValue())).toList(); }
    }

    /** Working state for one load: the open transaction, seeded RNG and the clock. */
    static final class Ctx {
        final JdbcClient tx;
        final DemoRng rng;
        final Instant now;
        final byte[] dataKey;
        final TreeMap<String, Long> counts = new TreeMap<>();

        Ctx(JdbcClient tx, DemoRng rng, Instant now, byte[] dataKey) {
            this.tx = tx;
            this.rng = rng;
            this.now = now;
            this.dataKey = dataKey;
        }

        /** Ids come from OS randomness: the seeded RNG is public, so its ids would be guessable. */
        UUID id() { return UUID.randomUUID(); }

        String hex(int bytes) { return rng.hex(bytes); }

        <T> T pick(List<T> items) { return rng.pick(items); }

        <T> T pick(T[] items) { return rng.pick(items); }

        long range(long lo, long hi) { return rng.range(lo, hi); }

        boolean chance(double p) { return rng.chance(p); }

        /** {@code now} minus a random number of days in lo..=hi and a random hour. */
        Instant agoDays(long lo, long hi) {
            long days = range(lo, hi);
            long hours = range(0, 23);
            return now.minus(days, ChronoUnit.DAYS).minus(hours, ChronoUnit.HOURS);
        }

        LocalDate today() { return LocalDate.ofInstant(now, KST); }

        /** Records one row written by load, so clear can find it again. */
        void reg(String tbl, Object key) {
            Sql.on(tx, "INSERT INTO demo_rows (tbl, row_key) VALUES ($1, $2)", tbl, key.toString()).update();
            counts.merge(tbl, 1L, Long::sum);
        }
    }

    /** A timestamptz bind. */
    static OffsetDateTime ts(Instant t) { return t == null ? null : t.atOffset(ZoneOffset.UTC); }

    static void lock(JdbcClient tx) { Sql.on(tx, "SELECT pg_advisory_xact_lock($1)", DEMO_LOCK).query((rs, n) -> 0).single(); }

    /** Demo clear deletes demo audit rows and demo users: the append-only guards stand down only inside the clear transaction. */
    private static void setAppendOnlyGuards(JdbcClient tx, boolean on) {
        String verb = on ? "ENABLE" : "DISABLE";
        for (String table : List.of("audit_log", "user_consents")) tx.sql("ALTER TABLE " + table + " " + verb + " TRIGGER USER").update();
    }

    /** Writes the demo dataset in one transaction. Refuses over real bookings or payments unless forced, and never twice. */
    public static Report load(JdbcClient db, TransactionTemplate txt, Config cfg, boolean force) {
        try {
            return txt.execute(st -> {
                lock(db);
                if (db.sql("SELECT EXISTS (SELECT 1 FROM demo_rows)").query(Boolean.class).single()) {
                    throw new DemoError(DemoError.Kind.ALREADY_LOADED, "demo data is already loaded; run `demo clear` first", null);
                }
                long[] real = db.sql("SELECT (SELECT count(*) FROM bookings), (SELECT count(*) FROM payments)")
                        .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
                if ((real[0] > 0 || real[1] > 0) && !force) {
                    throw new DemoError(DemoError.Kind.REAL_DATA, "database has real data (" + real[0] + " bookings, " + real[1]
                            + " payments); demo load refused (use --force to add anyway)", null);
                }
                Ctx c = new Ctx(db, DemoRng.seedFromU64(DEMO_SEED), Instant.now(), cfg.dataKey());
                DemoPeople.World world = DemoPeople.run(c);
                List<DemoBookings.BookingRec> booked = DemoBookings.run(c, world);
                DemoSocial.run(c, world, booked);
                // Never replaces a profile the owner saved. Not in demo_rows: clear finds it by its `demo` flag.
                Sql.on(db, "INSERT INTO settings (key, value) VALUES ('business', $1) ON CONFLICT (key) DO NOTHING", Sql.jsonb(demoBusiness())).update();
                // Written before commit: a failed commit leaves a file that clear removes.
                try {
                    Files.createDirectories(cfg.uploadDir());
                    Files.write(placeholderPath(cfg), placeholderBytes());
                } catch (IOException e) {
                    throw new DemoError(DemoError.Kind.IO, "upload dir: " + e.getMessage(), e);
                }
                return new Report(new ArrayList<>(c.counts.entrySet().stream().map(e -> Map.entry(e.getKey(), e.getValue())).toList()));
            });
        } catch (DemoError e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DemoError(DemoError.Kind.DB, "database: " + e.getMessage(), e);
        }
    }

    /** Deletes every registered demo row (children first), then the registry, then the placeholder file. */
    public static Report clear(JdbcClient db, TransactionTemplate txt, Config cfg) {
        Report report;
        try {
            report = txt.execute(st -> {
                lock(db);
                List<String> known = db.sql("SELECT DISTINCT tbl FROM demo_rows").query(String.class).list();
                for (String t : known) {
                    if (CLEAR_ORDER.stream().noneMatch(o -> o[0].equals(t))) {
                        throw new DemoError(DemoError.Kind.DATA, "demo_rows lists table `" + t + "` that clear does not know; add it to CLEAR_ORDER", null);
                    }
                }
                setAppendOnlyGuards(db, false);
                List<Map.Entry<String, Long>> out = new ArrayList<>();
                for (String[] o : CLEAR_ORDER) {
                    // Table and column names come from the constant list above, never from input.
                    long n = Sql.on(db, "DELETE FROM " + o[0] + " WHERE " + o[1] + "::text IN (SELECT row_key FROM demo_rows WHERE tbl = $1)", o[0]).update();
                    if (n > 0) out.add(Map.entry(o[0], n));
                }
                db.sql("DELETE FROM demo_rows").update();
                db.sql("UPDATE content_items SET active = TRUE, body = body - 'demo_hidden' WHERE kind = 'banner' AND jsonb_exists(body, 'demo_hidden')").update();
                // Saving the profile in the console drops the `demo` flag, so an edited profile stays.
                db.sql("DELETE FROM settings WHERE key = 'business' AND value->>'demo' = 'true'").update();
                // The store-review login `demo review-accounts` made (its reserved number only; a developer-set one stays).
                db.sql("DELETE FROM settings WHERE key = 'team_review_account' AND value->>'phone' = '01000099002'").update();
                db.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE revoked_at IS NULL AND subject IN (SELECT id FROM pros WHERE demo AND phone = '01000099002')").update();
                setAppendOnlyGuards(db, true);
                return new Report(out);
            });
        } catch (DemoError e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DemoError(DemoError.Kind.DB, "database: " + e.getMessage(), e);
        }
        try {
            Files.delete(placeholderPath(cfg));
        } catch (NoSuchFileException e) {
            // already gone
        } catch (IOException e) {
            throw new DemoError(DemoError.Kind.IO, "upload dir: " + e.getMessage(), e);
        }
        return report;
    }

    /** Business profile for the demo kit; every value is obviously fake. */
    static Map<String, Object> demoBusiness() {
        return Json.obj("demo", true, "name", "다해", "primary_color", "#187A8F", "support_phone", "010-0000-0000", "support_email", "help@dahae.invalid",
                "support_hours", "평일 09:00~18:00 (예시)",
                "company", Json.obj("legal_name", "(예시) 다해 주식회사", "ceo", "홍길동 (예시)", "registration_no", "000-00-00000",
                        "mail_order_no", "제0000-서울예시-0000호", "address", "서울특별시 예시구 예시로 1 (예시 주소)", "privacy_officer", "홍길동 (예시)",
                        "privacy_email", "privacy@dahae.invalid", "hosting_provider", "(예시) 예시호스팅 주식회사"));
    }

    private static Path placeholderPath(Config cfg) { return cfg.uploadDir().resolve(PLACEHOLDER_FILE); }

    static byte[] placeholderBytes() { return Base64.getDecoder().decode(PLACEHOLDER_PNG); }

    /** The demo placeholder photo URL. */
    static String photoUrl() { return "/files/" + PLACEHOLDER_FILE; }

    /** Prints a report as the CLI does and returns 0. LF, not println: Rust's println! ends lines with LF on every OS. */
    public static int print(Report r, PrintStream out) {
        long total = 0;
        for (Map.Entry<String, Long> e : r.tables()) {
            out.print(e.getKey() + ": " + e.getValue() + "\n");
            total += e.getValue();
        }
        out.print("ok: " + total + " rows in " + r.tables().size() + " tables\n");
        out.flush();
        return 0;
    }
}
