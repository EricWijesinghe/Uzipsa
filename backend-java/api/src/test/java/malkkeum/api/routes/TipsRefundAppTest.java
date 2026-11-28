package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Customer;
import malkkeum.api.routes.MoneyApp.Res;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A tip whose card charge went through but whose record could not be saved is refunded, as a deposit is. */
class TipsRefundAppTest {
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(true);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            app.db.sql("DROP TRIGGER IF EXISTS tips_refuse ON booking_tips").update();
            app.close();
        }
    }

    /** A completed job with a partner and an open settlement, owned by {@code user}. */
    private static UUID completedJob(UUID user) {
        UUID pro = Sql.on(app.db, "INSERT INTO pros (phone, name, status) VALUES ($1, 'tip pro', 'verified') RETURNING id",
                "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L)).query(UUID.class).single();
        UUID id = app.request(user, 100_000, 0, 48, 1);
        Sql.on(app.db, "UPDATE bookings SET status = 3, pro_id = $2, paid_amount = 100000, completed_at = now() WHERE id = $1", id, pro).update();
        Sql.on(app.db, "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, state) VALUES ($1, $2, 100000, 20000, 80000, 'pending')", pro, id).update();
        return id;
    }

    @Test
    void aTipChargedButNotSavedIsRefunded() throws Exception {
        Customer c = app.customer();
        Sql.on(app.db, "INSERT INTO billing_issues (id, user_id, expires_at) VALUES ($1, $2, now() + interval '30 minutes')", UUID.randomUUID(), c.id()).update();
        Res card = app.call("POST", "/v1/me/payment-methods", c.token(), Map.of("provider", "card", "auth_key", "tip-auth", "display_name", "tip card"));
        assertEquals(200, card.status(), card.toString());
        UUID booking = completedJob(c.id());
        long queuedBefore = app.count("SELECT count(*) FROM refund_queue WHERE tx_id LIKE 'tip-%' AND amount = 5000");
        // The record fails after the charge: a trigger refuses the tip row.
        app.db.sql("""
                CREATE OR REPLACE FUNCTION tips_refuse() RETURNS trigger AS $$ BEGIN RAISE EXCEPTION 'tip row refused'; END $$ LANGUAGE plpgsql""").update();
        app.db.sql("DROP TRIGGER IF EXISTS tips_refuse ON booking_tips").update();
        app.db.sql("CREATE TRIGGER tips_refuse BEFORE INSERT ON booking_tips FOR EACH ROW EXECUTE FUNCTION tips_refuse()").update();
        try {
            Res r = app.call("POST", "/v1/bookings/" + booking + "/tip", c.token(), Map.of("amount", 5_000, "payment_method_id", card.at("id")));
            assertEquals(500, r.status(), r.toString());
        } finally {
            app.db.sql("DROP TRIGGER IF EXISTS tips_refuse ON booking_tips").update();
        }
        assertEquals(0L, app.count("SELECT count(*) FROM payments WHERE booking_id = $1 AND kind = 'tip'", booking), "the payment row rolled back");
        assertEquals(queuedBefore + 1, app.count("SELECT count(*) FROM refund_queue WHERE tx_id LIKE 'tip-%' AND amount = 5000"), "the charge is refunded");
    }
}
