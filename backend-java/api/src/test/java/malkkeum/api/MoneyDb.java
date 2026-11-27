package malkkeum.api;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.jobs.SubscriptionEngine;
import malkkeum.api.core.Refunds;
import malkkeum.api.security.Crypto;
import malkkeum.domain.Serde;
import malkkeum.domain.catalog.Catalog;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The money slice's DB-test world on a migrated scratch database (TEST_DATABASE_URL): the Rust tests' common helpers
 * (test_config, seed_catalog, customer, verified_pro, DISTRICT) as SQL fixtures, plus the engine wired as build_state
 * wires it. {@link #reset()} stands in for sqlx::test's fresh database.
 */
public final class MoneyDb {
    public static final String DISTRICT = "11680";
    public static final byte[] DATA_KEY = new byte[32];
    private static final String TABLES = "refund_queue, cases, ops_failures, ops_health, notifications, notification_outbox, push_tokens, audit_log, payments, "
            + "points_ledger, subscription_visits, bookings, subscriptions, payment_methods, billing_issues, addresses, team_members, partner_prefs, pros, "
            + "renewal_reminders, renewals, key_bundle_checks, slot_capacity, staff, users, integration_settings";

    static {
        java.util.Arrays.fill(DATA_KEY, (byte) 7);
    }

    public final JdbcClient db;
    public final TransactionTemplate tx;
    public final Config cfg;
    public final Providers providers;
    public final Providers payments;
    public final Refunds refunds;
    public final malkkeum.api.realtime.Notify notify;
    public final SubscriptionEngine engine;

    private MoneyDb(TestDb t, Config cfg, String tossApi) {
        this.db = t.db();
        this.tx = t.tx();
        this.cfg = cfg;
        this.providers = new Providers(db, cfg);
        if (tossApi != null) providers.withTossApi(tossApi);
        this.payments = providers;
        this.refunds = new Refunds(db, providers, tx);
        malkkeum.api.integrations.Sms sms = new malkkeum.api.integrations.Sms(providers, cfg, db);
        this.notify = new malkkeum.api.realtime.Notify(db, new malkkeum.api.realtime.Hub(db, cfg), new malkkeum.api.integrations.Push(providers, db),
                new malkkeum.api.integrations.SmsOutbox(providers, cfg, db, sms), providers);
        this.engine = new SubscriptionEngine(db, tx, providers, refunds, notify);
    }

    public static Map<String, String> env(boolean dev) {
        Map<String, String> env = new HashMap<>();
        env.put("DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x");
        env.put("JWT_SECRET", "flow-test-secret-flow-test-secret-0000");
        env.put("DATA_KEY", "07".repeat(32));
        env.put("PUBLIC_BASE_URL", "http://127.0.0.1:8080");
        if (dev) env.put("DEV_MODE", "1");
        return env;
    }

    /** Dev mode (fake gateway), as test_config(). */
    public static Optional<MoneyDb> open(String suffix) throws Exception { return open(suffix, true, null); }

    /** {@code dev} false with {@code tossApi}: production mode with the Toss calls sent to a stand-in (prod_app_toss). */
    public static Optional<MoneyDb> open(String suffix, boolean dev, String tossApi) throws Exception {
        Optional<TestDb> t = TestDb.open(suffix);
        if (t.isEmpty()) return Optional.empty();
        return Optional.of(new MoneyDb(t.get(), Config.from(env(dev)::get), tossApi));
    }

    public void reset() {
        tx.executeWithoutResult(s -> {
            db.sql("SET LOCAL session_replication_role = replica").update();
            for (String table : TABLES.split(",")) db.sql("DELETE FROM " + table.strip()).update();
            db.sql("DELETE FROM settings WHERE key IN ('subscription_policy', 'points_policy', 'ops_alerts', 'business', 'peak_pricing', 'reg.points_adjust_max')")
                    .update();
            db.sql("DELETE FROM services").update();
        });
        providers.reload();
    }

    /** rust: seed::run (the catalogue part). */
    public void seedCatalog() {
        for (Catalog.Service s : Catalog.defaultCatalog()) {
            Sql.on(db, "INSERT INTO services (code, pricing, needs_preparation, max_pyeong) VALUES ($1, $2, $3, $4) ON CONFLICT (code) DO NOTHING", s.code(),
                    Sql.jsonb(SerdeJson.parse(Serde.MAPPER.writeValueAsString(s.pricing()))), s.needsPreparation(),
                    s.maxPyeong() == null ? null : s.maxPyeong().shortValue()).update();
        }
    }

    public record Customer(UUID user, UUID address, UUID card) {}

    /** A customer with an address in the test district (8 pyeong) and a saved card whose dev billing key is bk_test_{user}. */
    public Customer customer(String phone) {
        UUID user = Sql.on(db, "INSERT INTO users (phone) VALUES ($1) RETURNING id", phone.replace("-", "")).query(UUID.class).single();
        UUID address = Sql.on(db, """
                INSERT INTO addresses (user_id, kind, label, road_address, detail, district_code, size_pyeong)
                         VALUES ($1, 'home', '집', '서울특별시 강남구 테헤란로 1', '', $2, 8) RETURNING id""", user, DISTRICT).query(UUID.class).single();
        Crypto.SealedBillingKey k = Crypto.sealBillingKey(DATA_KEY, "bk_test_" + user);
        UUID card = Sql.on(db, "INSERT INTO payment_methods (user_id, provider, billing_key, billing_key_digest, display_name) VALUES ($1, 'pg', $2, $3, 'test card') RETURNING id",
                user, k.sealed(), k.digest()).query(UUID.class).single();
        return new Customer(user, address, card);
    }

    /** A verified pro taking studio jobs in the test district every day, with its owner team row (as partner sign-in makes it). */
    public UUID verifiedPro(String phone) {
        String digits = phone.replace("-", "");
        UUID pro = Sql.on(db, "INSERT INTO pros (phone, status) VALUES ($1, 'verified') RETURNING id", digits).query(UUID.class).single();
        Sql.on(db, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '', $2, 'owner', 'active')", pro, digits).update();
        Sql.on(db, """
                INSERT INTO partner_prefs (pro_id, services, districts, weekdays, day_parts)
                         VALUES ($1, ARRAY['studio'], ARRAY[$2::text], ARRAY[0,1,2,3,4,5,6]::smallint[], ARRAY['morning','afternoon'])""", pro, DISTRICT).update();
        return pro;
    }

    public void setPolicy(long discount) {
        Sql.on(db, "INSERT INTO settings (key, value) VALUES ('subscription_policy', $1) ON CONFLICT (key) DO UPDATE SET value = $1",
                Sql.jsonb(Json.obj("discount_percent", discount))).update();
    }

    public void closeSlot(int hour) {
        Sql.on(db, "INSERT INTO slot_capacity (start_hour, capacity) VALUES ($1, 0) ON CONFLICT (start_hour) DO UPDATE SET capacity = 0", (short) hour).update();
    }

    public long count(String sql, Object... args) { return Sql.on(db, sql, args).query(Long.class).single(); }

    public static LocalDate kstToday() { return RustTime.todayKst(); }

    /** Monday = 0. */
    public static int weekdayIndex(LocalDate d) { return d.getDayOfWeek().getValue() - 1; }

    public static List<String> tables() { return List.of(TABLES.split(",\\s*")); }
}
