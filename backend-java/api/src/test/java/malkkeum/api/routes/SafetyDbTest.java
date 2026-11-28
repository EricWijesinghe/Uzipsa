package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** The startup move of plaintext entry codes (rust: safety.rs::encrypt_legacy_codes), on a scratch database (TEST_DATABASE_URL). */
class SafetyDbTest {
    private static final byte[] KEY = Codec.unhex("07".repeat(32)).orElseThrow();
    private static JdbcClient db;
    private static TransactionTemplate tx;

    @BeforeAll
    static void open() throws Exception {
        Optional<TestDb> o = TestDb.open("safety");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        db = o.get().db();
        tx = o.get().tx();
    }

    private static UUID booking(UUID user, String number, String notes) {
        return Sql.on(db, "INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, visit_notes) "
                + "VALUES ($1, $2, 'studio', '{}'::jsonb, '11680', current_date, 10, 1, $3::jsonb) RETURNING id", number, user, notes).query(UUID.class).single();
    }

    private static String notes(UUID id) { return Sql.on(db, "SELECT visit_notes::text FROM bookings WHERE id = $1", id).query(String.class).single(); }

    private static String enc(UUID id) { return Sql.on(db, "SELECT access_code_enc FROM bookings WHERE id = $1", id).query(String.class).optional().orElse(null); }

    @Test
    void legacyEntryCodesMoveIntoEncryptedStorageOnce() {
        TestDb.truncate(db, tx, "bookings, users, services");
        db.sql("INSERT INTO services (code, pricing) VALUES ('studio', '{}'::jsonb)").update();
        UUID user = Sql.on(db, "INSERT INTO users (phone) VALUES ('01054000009') RETURNING id").query(UUID.class).single();
        UUID coded = booking(user, "BK-S1", "{\"entry\": \" 1234# \", \"parking\": \"B1\"}");
        UUID blank = booking(user, "BK-S2", "{\"entry\": \"  \"}");
        UUID none = booking(user, "BK-S3", "{\"parking\": \"B2\"}");

        assertEquals(2, Safety.encryptLegacyCodes(db, KEY));
        assertEquals("{\"parking\": \"B1\"}", notes(coded));
        assertEquals(Optional.of("1234#"), Crypto.decrypt(KEY, Crypto.Aad.ACCESS_CODE, enc(coded)));
        assertEquals("{}", notes(blank));
        assertNull(enc(blank));
        assertEquals("{\"parking\": \"B2\"}", notes(none));
        assertEquals(0, Safety.encryptLegacyCodes(db, KEY), "a rerun changes nothing");
    }
}
