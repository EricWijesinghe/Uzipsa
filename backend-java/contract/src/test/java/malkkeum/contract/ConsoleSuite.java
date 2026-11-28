package malkkeum.contract;

import static malkkeum.contract.Common.exec;
import static malkkeum.contract.Common.one;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;

/**
 * Base of the ported console tests (settings, audit, setup, integrations, notify templates, privacy requests,
 * content): on top of the account tables, each test starts without console settings, saved cards, bookings, money
 * rows or content, as on sqlx::test's fresh database.
 */
abstract class ConsoleSuite extends AuthSuite {
    private static final String TABLES = "integration_settings, notify_templates, privacy_requests, refund_queue, payments, checkouts, "
            + "subscription_visits, subscriptions, payment_methods, settlements, payouts, coupons, completion_reports, reviews, bookings, addresses, "
            + "pro_profiles, pro_verifications, partner_quality, demo_rows, uploads, content_items";
    private static final String SETTINGS = "key LIKE 'reg.%' OR key IN ('app_config', 'store_build', 'payout_toss_switch', 'quote_formula', 'peak_pricing', "
            + "'cancel_policy', 'business')";

    @BeforeEach
    void freshConsole() {
        try (Statement st = Common.db().createStatement()) {
            st.execute("SET session_replication_role = replica");
            for (String t : TABLES.split(",")) st.execute("DELETE FROM " + t.strip());
            st.execute("SET session_replication_role = DEFAULT");
            st.execute("DELETE FROM settings WHERE " + SETTINGS);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A staff admin who is the owner. Returns (token, id). */
    static Object[] owner() {
        Object[] t = Common.staffToken("staff_admin");
        Common.makeOwner((UUID) t[1]);
        return t;
    }

    static Object[] admin() { return Common.staffToken("staff_admin"); }

    static Object[] consultant() { return Common.staffToken("staff_consultant"); }

    static String tok(Object[] t) { return (String) t[0]; }

    static UUID id(Object[] t) { return (UUID) t[1]; }

    /** A signed-in customer with a home address and a saved card on an older gateway: (token, user, address, card). */
    record Customer(String token, UUID user, UUID address, UUID card) {}

    Customer customer(String phone) {
        String[] s = Common.login(app, phone, "customer");
        UUID user = UUID.fromString(s[1]);
        UUID address = one("""
                INSERT INTO addresses (user_id, kind, label, road_address, detail, district_code, size_pyeong)
                 VALUES ($1, 'home', '집', '서울특별시 강남구 테헤란로 1', '', '11680', 8) RETURNING id""", user);
        UUID card = one("INSERT INTO payment_methods (user_id, provider, billing_key, billing_key_digest, display_name) VALUES ($1, 'pg', $2, $3, 'test card') RETURNING id",
                user, "v1:sealed-" + user, "hmac:" + user);
        return new Customer(s[0], user, address, card);
    }

    static void sql(String statement, Object... args) { exec(statement, args); }

    static final String INTEGRATION_AAD = "integration_settings.secret";

    private static byte[] dataKey() {
        String hex = System.getenv("CONTRACT_DATA_KEY");
        org.junit.jupiter.api.Assumptions.assumeTrue(hex != null && !hex.isBlank(), "CONTRACT_DATA_KEY not set");
        return java.util.HexFormat.of().parseHex(hex.strip());
    }

    /** crypto::encrypt with the servers' DATA_KEY: v1: + base64(nonce || AES-256-GCM(plaintext, aad)). */
    static String seal(String aad, String plaintext) {
        try {
            byte[] nonce = new byte[12];
            new java.security.SecureRandom().nextBytes(nonce);
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(dataKey(), "AES"), new javax.crypto.spec.GCMParameterSpec(128, nonce));
            c.updateAAD(aad.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] out = java.util.Arrays.copyOf(nonce, 12 + ct.length);
            System.arraycopy(ct, 0, out, 12, ct.length);
            return "v1:" + java.util.Base64.getEncoder().encodeToString(out);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** crypto::decrypt of a v1: value. */
    static String open(String aad, String sealed) {
        try {
            byte[] all = java.util.Base64.getDecoder().decode(sealed.substring(3));
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            c.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(dataKey(), "AES"),
                    new javax.crypto.spec.GCMParameterSpec(128, java.util.Arrays.copyOf(all, 12)));
            c.updateAAD(aad.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return new String(c.doFinal(all, 12, all.length - 12), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A saved card written straight into the table (locked, as the console leaves it after a save). */
    static void saveCardRow(String section, String valuesJson, UUID by) {
        sql("INSERT INTO integration_settings (section, secret, updated_by) VALUES ($1, $2, $3)", section, seal(INTEGRATION_AAD, valuesJson), by);
    }
}
