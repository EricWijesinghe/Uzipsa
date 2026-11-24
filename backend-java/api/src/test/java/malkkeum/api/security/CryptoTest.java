package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** rust: crypto.rs tests and known_answers, plus the Rust-made vectors in vectors/crypto.json. */
class CryptoTest {
    private static final byte[] K7 = filled(7);
    private static final JsonNode V = Vectors.load("crypto");

    private static byte[] filled(int b) {
        byte[] k = new byte[32];
        Arrays.fill(k, (byte) b);
        return k;
    }

    @Test
    void fixedNonceCiphertextsAreByteForByteRusts() {
        for (JsonNode v : Vectors.list(V.get("fixed"))) {
            Optional<String> aad = Vectors.opt(v.get("aad"));
            String enc = Crypto.encryptWithNonce(Vectors.hex(v.get("key")), aad.orElse(""), Vectors.str(v, "plaintext"), Vectors.hex(v.get("nonce")));
            String expected = Vectors.str(v, "encoded");
            // legacy values carry no prefix and no AAD; ours always write v1, so compare the body for those
            assertEquals(expected, aad.isPresent() ? enc : enc.substring(3), v.toString());
            assertEquals(Vectors.str(v, "plaintext"), Crypto.decrypt(Vectors.hex(v.get("key")), aad.orElse("any.label"), expected).orElseThrow(), v.toString());
        }
    }

    @Test
    void rustEncryptedValuesDecrypt() {
        for (JsonNode v : Vectors.list(V.get("rust_encrypt"))) {
            assertEquals(Optional.of(Vectors.str(v, "plaintext")), Crypto.decrypt(Vectors.hex(v.get("key")), Vectors.str(v, "aad"), Vectors.str(v, "encoded")), v.toString());
        }
    }

    @Test
    void decryptAcceptsAndRefusesExactlyWhatRustDoes() {
        for (JsonNode v : Vectors.list(V.get("decrypt"))) {
            assertEquals(Vectors.opt(v.get("result")), Crypto.decrypt(Vectors.hex(v.get("key")), Vectors.str(v, "aad"), Vectors.str(v, "encoded")), Vectors.str(v, "name"));
        }
    }

    @Test
    void billingKeysOpenOnlyInV1() {
        JsonNode seal = V.get("billing_seal");
        assertEquals(Optional.of("bk_live_1"), Crypto.openBillingKey(K7, Vectors.str(seal, "sealed")));
        assertEquals(Vectors.str(seal, "digest"), Crypto.billingKeyDigest(K7, "bk_live_1"));
        for (JsonNode v : Vectors.list(V.get("billing_open"))) {
            assertEquals(Vectors.opt(v.get("result")), Crypto.openBillingKey(Vectors.hex(v.get("key")), Vectors.str(v, "stored")), Vectors.str(v, "name"));
        }
        Crypto.SealedBillingKey s = Crypto.sealBillingKey(K7, "bk_live_1");
        assertEquals(Optional.of("bk_live_1"), Crypto.openBillingKey(K7, s.sealed()));
        assertNotEquals(s.sealed(), Crypto.sealBillingKey(K7, "bk_live_1").sealed(), "random nonce per write");
    }

    @Test
    void digestsMatchRust() {
        for (JsonNode v : Vectors.list(V.get("digests"))) {
            byte[] key = Vectors.hex(v.get("key"));
            String msg = Vectors.str(v, "msg");
            assertEquals(Vectors.str(v, "secret_digest"), Crypto.secretDigest(key, msg));
            assertEquals(Vectors.str(v, "phone_digest"), Crypto.phoneDigest(key, msg));
            assertEquals(Vectors.str(v, "billing_key_digest"), Crypto.billingKeyDigest(key, msg));
        }
    }

    @Test
    void pinnedKnownAnswers() {
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
                Codec.hex(Codec.hmacSha256(Codec.utf8("Jefe"), Codec.utf8("what do ya want for nothing?"))));
        assertEquals("d2a1bf30338821262d45d52e364c7f76", Crypto.secretDigest(K7, "pay_key_test_123"));
        assertEquals("hmac:e07a48f2eb29265caab22ef7d97889c69da6103a2b4d73c557b4595a2748688a", Crypto.phoneDigest(K7, "01012345678"));
        assertEquals("hmac:dde70c934a43f2f4045a6bca77b45e4d3c2719953a4f017c1fe494bf591cccdc", Crypto.billingKeyDigest(K7, "billing_key_abc"));
        byte[] nonce = new byte[12];
        for (int i = 0; i < 12; i++) nonce[i] = (byte) i;
        assertEquals("v1:AAECAwQFBgcICQoLKbDZXSw76mRDh9Or2mEFUPzTi1/8O8v77YmN90pj",
                Crypto.encryptWithNonce(K7, Crypto.Aad.PAYOUT_ACCOUNT, "110-123-456789", nonce));
        assertEquals(Optional.of("old-value"), Crypto.decrypt(K7, Crypto.Aad.ACCESS_CODE, "AAECAwQFBgcICQoLd+2NXWtotTwSf6wcnQ152u/H/s1E89mjuA=="));
    }

    @Test
    void roundTripIsBoundToKeyAndColumn() {
        String enc = Crypto.encrypt(K7, Crypto.Aad.PAYOUT_ACCOUNT, "110-123-456789");
        assertTrue(enc.startsWith("v1:"));
        assertEquals(Optional.of("110-123-456789"), Crypto.decrypt(K7, Crypto.Aad.PAYOUT_ACCOUNT, enc));
        assertEquals(Optional.empty(), Crypto.decrypt(filled(8), Crypto.Aad.PAYOUT_ACCOUNT, enc));
        assertEquals(Optional.empty(), Crypto.decrypt(K7, Crypto.Aad.ACCESS_CODE, enc), "moved to another column must not decrypt");
        assertEquals(Optional.empty(), Crypto.decrypt(K7, Crypto.Aad.PAYOUT_ACCOUNT, enc + "A"), "trailing garbage is rejected");
        assertFalse(Crypto.phoneDigest(K7, "01012345678").contains(Codec.sha256Hex(Codec.utf8("01012345678"))), "not a plain hash");
    }
}
