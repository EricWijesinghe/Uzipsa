package malkkeum.contract;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;

/**
 * Base of the ported money tests (payouts, finance, tax invoices): the account tables emptied as in {@link AuthSuite},
 * and the money tables too, so each test starts from the server's seeded catalogue only. Field ciphertexts are made with
 * CONTRACT_DATA_KEY (hex; default 07 x 32, the Rust tests' key), which must be the servers' DATA_KEY.
 */
abstract class PayoutSuite {
    protected final Target app = Target.underTest();
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Money tables a test writes, children first. */
    private static final String MONEY_TABLES = "tax_invoice_requests, settlements, payouts, payout_accounts, payments, checkouts, bookings";

    @BeforeEach
    void freshMoneyTables() {
        assumeTrue(Common.enabled(), "CONTRACT_DATABASE_URL and CONTRACT_JWT_SECRET not set");
        try (Statement st = Common.db().createStatement()) {
            st.execute("SET session_replication_role = replica");
            for (String t : MONEY_TABLES.split(",")) st.execute("DELETE FROM " + t.strip());
            st.execute("SET session_replication_role = DEFAULT");
            st.execute("DELETE FROM settings WHERE key = 'business'");
            // The tests' bookings use the Rust tests' catalogue code; a fresh install has no catalogue.
            st.execute("INSERT INTO services (code, pricing) VALUES ('studio', '{\"type\":\"fixed\",\"price\":100000,\"minutes\":120}'::jsonb) ON CONFLICT DO NOTHING");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Common.reset();
    }

    static byte[] dataKey() {
        String hex = System.getenv("CONTRACT_DATA_KEY");
        return HexFormat.of().parseHex(hex == null || hex.isBlank() ? "07".repeat(32) : hex);
    }

    /** crypto::encrypt: "v1:" + base64(nonce12 || AES-256-GCM(plaintext) || tag) with the column label as AAD. */
    static String encrypt(String aad, String plaintext) {
        try {
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(dataKey(), "AES"), new GCMParameterSpec(128, nonce));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[nonce.length + ct.length];
            System.arraycopy(nonce, 0, out, 0, nonce.length);
            System.arraycopy(ct, 0, out, nonce.length, ct.length);
            return "v1:" + Base64.getEncoder().encodeToString(out);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A live admin row and its access token (common::staff_token for StaffAdmin). */
    static String adminToken() { return (String) Common.staffToken("staff_admin")[0]; }

    /** Sends a request and returns status, headers and the raw body (CSV exports are not JSON). */
    static Target.Response raw(Target t, String method, String uri, String token, String stepup, String body) {
        List<String> h = new ArrayList<>();
        if (token != null) h.addAll(List.of("authorization", "Bearer " + token));
        if (stepup != null) h.addAll(List.of("x-step-up", stepup));
        if (body != null) h.addAll(List.of("content-type", "application/json"));
        return t.send(method, uri, body, h.toArray(String[]::new));
    }

    /** A request with the caller's own step-up token, as common::call does for staff. */
    static Target.Response rawStaff(Target t, String method, String uri, String token) {
        return raw(t, method, uri, token, Common.stepupFor(token), null);
    }

    /** A second connection to the servers' database (CONTRACT_DATABASE_URL), for tests that hold a row lock meanwhile. */
    static java.sql.Connection newConnection() throws SQLException {
        java.net.URI u = java.net.URI.create(System.getenv("CONTRACT_DATABASE_URL"));
        String[] user = u.getUserInfo().split(":", 2);
        java.util.Properties p = new java.util.Properties();
        p.setProperty("user", user[0]);
        if (user.length > 1) p.setProperty("password", java.net.URLDecoder.decode(user[1], StandardCharsets.UTF_8));
        return java.sql.DriverManager.getConnection("jdbc:postgresql://" + u.getHost() + ":" + (u.getPort() < 0 ? 5432 : u.getPort()) + u.getPath(), p);
    }

    static UUID uuid(Object o) { return o instanceof UUID u ? u : UUID.fromString(o.toString()); }
}
