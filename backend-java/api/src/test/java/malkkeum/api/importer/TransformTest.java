package malkkeum.api.importer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;

/** The source-to-booking mapping on synthetic rows (no real data). */
class TransformTest {
    /** A synthetic 256-bit key, base64 (tests only). */
    static final String KEY_B64 = Codec.b64(Codec.sha256(Codec.utf8("uzipsa import test key")));

    /** CLEANUS EncryptorImpl's format, for fixtures: v<version>: + base64(IV || ciphertext+tag). */
    static String encryptCleanus(String plain, String keyB64, int version) {
        try {
            byte[] iv = Codec.random(12);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Codec.unb64(keyB64).orElseThrow(), "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            return (version == 1 ? "" : "v" + version + ":") + Codec.b64(all);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void cleanusPhonesDecryptWithTheOperatorKeyOnly() {
        Map<Integer, byte[]> keys = Transform.parseKeys("2=" + KEY_B64);
        assertEquals(Optional.of("010-1234-5678"), Transform.decryptCleanus(encryptCleanus("010-1234-5678", KEY_B64, 2), keys));
        assertEquals(Optional.empty(), Transform.decryptCleanus(encryptCleanus("010-1234-5678", KEY_B64, 1), keys), "no key for version 1");
        assertEquals(Optional.of("01099998888"), Transform.decryptCleanus(encryptCleanus("01099998888", KEY_B64, 1), Transform.parseKeys(KEY_B64)));
        String other = Codec.b64(Codec.sha256(Codec.utf8("another key")));
        assertEquals(Optional.empty(), Transform.decryptCleanus(encryptCleanus("01012345678", other, 2), keys), "wrong key fails the GCM tag");
        assertEquals(Optional.empty(), Transform.decryptCleanus("not-base64!", keys));
        assertEquals(Optional.empty(), Transform.decryptCleanus(encryptCleanus("01012345678", KEY_B64, 2), Map.of()));
        assertTrue(Transform.parseKeys("2=short").isEmpty());
        assertTrue(Transform.parseKeys("").isEmpty());
    }

    @Test
    void cleanusStatusFollowsThePlanTable() {
        String[] names = {"RECEIVED", "DEPOSIT_GUIDED", "DEPOSIT_CONFIRMED", "INTAKE_DONE", "ASSIGNED", "BALANCE_REQUESTED", "CLOSED", "CANCELED"};
        short[] want = {0, 0, 1, 1, 2, 2, 3, -1};
        for (int i = 0; i < names.length; i++) assertEquals(Optional.of(want[i]), Transform.cleanusStatus(names[i]), names[i]);
        assertEquals(Optional.empty(), Transform.cleanusStatus("DONE"));
    }

    private static Map<String, Object> brainRow() {
        Map<String, Object> r = new HashMap<>();
        r.put("phone_number", "+82 10-2222-3333");
        r.put("estimate_amount", 300_000L);
        r.put("reservation_fee", 50_000L);
        r.put("rest_fee", 250_000L);
        r.put("additional_fee", 10_000L);
        r.put("clean_date", "2026-10-05");
        r.put("clean_time", "AFTERNOON");
        r.put("created_at", "2026-09-20T10:00");
        r.put("order_number", "S-OLD1");
        return r;
    }

    @Test
    void brainFlagsMapToStatusAndOnlyPaidMoneyCounts() {
        Map<String, Object> r = brainRow();
        Transform.Booking b = Transform.brain(r).booking();
        assertEquals("01022223333", b.phone(), "+82 numbers become the domestic form the users table stores");
        assertEquals(0, b.status());
        assertEquals(0, b.paidAmount());
        assertEquals(13, b.startHour());
        assertEquals(310_000L, b.finalPrice());
        r.put("reservation_fee_paid", true);
        assertEquals(1, Transform.brain(r).booking().status());
        assertEquals(50_000, Transform.brain(r).booking().paidAmount());
        r.put("assigned_team_leader_id", 7L);
        assertEquals(2, Transform.brain(r).booking().status());
        r.put("rest_fee_paid", true);
        Transform.Booking done = Transform.brain(r).booking();
        assertEquals(3, done.status());
        assertEquals(310_000, done.paidAmount());
        assertTrue(done.balancePaid());
        r.put("deleted_at", "2026-10-01T09:00");
        assertEquals(-1, Transform.brain(r).booking().status());
        r.put("settlement_status", "weird");
        assertEquals("settlement_status:weird", Transform.brain(r).unmapped());
        r.put("settlement_status", "paid");
        r.put("phone_number", "02-123-4567");
        assertEquals("phone_invalid", Transform.brain(r).drop());
    }

    @Test
    void cleanusMoneyAndDatesFollowTheStatus() {
        Map<String, Object> r = new HashMap<>();
        r.put("status", "DEPOSIT_CONFIRMED");
        r.put("quote_amount", 400_000L);
        r.put("deposit_amount", 100_000L);
        r.put("extra_amount", 20_000L);
        r.put("created_at", "2026-11-01T08:30:00");
        r.put("order_no", "11-ABC");
        r.put("uuid", "00000000-0000-0000-0000-000000000001");
        Transform.Booking b = Transform.cleanus(r, "01044445555").booking();
        assertEquals(100_000, b.paidAmount());
        assertTrue(b.dateDefaulted(), "no scheduled date yet: the order date stands in and the report flags it");
        assertEquals(2, b.aliases().size());
        r.put("status", "CLOSED");
        assertEquals(420_000, Transform.cleanus(r, "01044445555").booking().paidAmount());
        assertNull(Transform.cleanus(r, "0212345678").booking());
        assertEquals("scheduled_time:evening", Transform.cleanus(Map.of("status", "CLOSED", "scheduled_time", "EVENING"), "01044445555").unmapped());
    }

    @Test
    void maskKeepsOnlyTheEnds() {
        assertEquals("010****5678", Transform.maskPhone("01012345678"));
        assertEquals("010***5678", Transform.maskPhone("0101235678"));
    }
}
