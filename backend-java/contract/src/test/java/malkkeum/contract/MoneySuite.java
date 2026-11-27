package malkkeum.contract;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;

/**
 * Base of the ported money-slice Rust tests (subscriptions, points, renewals, saved cards): each test starts on emptied
 * account and money tables. The servers seed the catalogue at startup (the studio service is there). Customers sign in
 * through the OTP flow, as common::customer does; the address and the saved card are written with SQL (the address
 * route belongs to another slice, and the card is a dev billing key as in the Rust helper).
 */
abstract class MoneySuite {
    static final String DISTRICT = "11680";
    private static final String MONEY_TABLES = "refund_queue, cases, payments, points_ledger, subscription_visits, bookings, subscriptions, payment_methods, "
            + "billing_issues, addresses, renewal_reminders, renewals, slot_capacity, push_tokens";
    protected final Target app = Target.underTest();

    record Customer(String token, UUID user, UUID address, UUID card) {}

    @BeforeEach
    void freshDatabase() {
        assumeTrue(Common.enabled(), "CONTRACT_DATABASE_URL and CONTRACT_JWT_SECRET not set");
        reset();
    }

    static void reset() {
        Common.exec("SET session_replication_role = replica");
        for (String t : MONEY_TABLES.split(",")) Common.exec("DELETE FROM " + t.strip());
        Common.exec("SET session_replication_role = DEFAULT");
        Common.exec("DELETE FROM settings WHERE key IN ('subscription_policy', 'points_policy', 'reg.points_adjust_max')");
        Common.reset();
    }

    static LocalDate kstToday() { return LocalDate.now(ZoneId.of("Asia/Seoul")); }

    /** Monday = 0, the convention the apps and partner prefs use. */
    static int weekdayIndex(LocalDate d) { return d.getDayOfWeek().getValue() - 1; }

    /** common::customer: signed in by OTP, an 8-pyeong address in the test district, a saved card (dev billing key). */
    static Customer customer(Target t, String phone) {
        String[] login = Common.login(t, phone, "customer");
        UUID user = UUID.fromString(login[1]);
        UUID address = (UUID) Common.one("""
                INSERT INTO addresses (user_id, kind, label, road_address, detail, district_code, size_pyeong)
                         VALUES ($1, 'home', '집', '서울특별시 강남구 테헤란로 1', '', $2, 8) RETURNING id""", user, DISTRICT);
        UUID card = (UUID) Common.one("INSERT INTO payment_methods (user_id, provider, billing_key, display_name) VALUES ($1, 'pg', $2, 'test card') RETURNING id",
                user, "bk_test_" + user);
        return new Customer(login[0], user, address, card);
    }

    /** common::verified_pro: partner sign-in, then verified with studio jobs in the test district every day. Returns (token, pro id). */
    static Object[] verifiedPro(Target t, String phone) {
        String[] login = Common.login(t, phone, "partner");
        UUID id = UUID.fromString(login[1]);
        Common.exec("UPDATE pros SET status = 'verified' WHERE id = $1", id);
        Common.exec("""
                UPDATE partner_prefs SET services = ARRAY['studio'], districts = ARRAY[$1::text],
                           weekdays = ARRAY[0,1,2,3,4,5,6]::smallint[], day_parts = ARRAY['morning','afternoon'] WHERE pro_id = $2""", DISTRICT, id);
        return new Object[] {login[0], id};
    }

    static String admin() { return (String) Common.staffToken("staff_admin")[0]; }
}
