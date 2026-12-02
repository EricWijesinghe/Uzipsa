package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * M10.4 vault envelope encryption: known answers made by an independent implementation (Node's crypto, vectors/vault.json),
 * the AAD binding to item and field, and the key rotation that moves a DEK to a new key version without touching the
 * item's ciphertext.
 */
class VaultCryptoTest {
    private static final JsonNode V = Vectors.load("vault");
    private static final byte[] DATA_KEY = Vectors.hex(V.get("data_key"));
    private static final UUID ITEM = UUID.fromString(Vectors.str(V, "item"));

    @Test
    void keyEncryptionKeysMatchTheVectors() {
        for (JsonNode k : Vectors.list(V.get("kek"))) {
            assertArrayEquals(Vectors.hex(k.get("kek")), Crypto.vaultKek(DATA_KEY, k.get("version").intValue()), k.toString());
        }
        assertThrows(IllegalArgumentException.class, () -> Crypto.vaultKek(DATA_KEY, 0));
    }

    @Test
    void wrappedDekIsByteForByteTheVector() {
        JsonNode w = V.get("wrap");
        byte[] kek = Crypto.vaultKek(DATA_KEY, w.get("version").intValue());
        byte[] dek = Vectors.hex(w.get("dek"));
        assertEquals(Vectors.str(w, "aad"), Crypto.vaultAad(ITEM, "dek"));
        assertEquals(Vectors.str(w, "wrapped"), Crypto.encryptWithNonce(kek, Crypto.vaultAad(ITEM, "dek"), Codec.b64(dek), Vectors.hex(w.get("nonce"))));
        assertArrayEquals(dek, Crypto.unwrapDek(kek, ITEM, Vectors.str(w, "wrapped")).orElseThrow());
        assertArrayEquals(dek, Vault.dek(DATA_KEY, ITEM, Vectors.str(w, "wrapped"), 1));
    }

    @Test
    void fieldAndFileCiphertextsAreTheVectors() {
        JsonNode f = V.get("field");
        byte[] dek = Vectors.hex(f.get("dek"));
        assertEquals(Vectors.str(f, "sealed"), Crypto.encryptWithNonce(dek, Crypto.vaultAad(ITEM, "secret"), Vectors.str(f, "plaintext"), Vectors.hex(f.get("nonce"))));
        assertEquals(Optional.of(Vectors.str(f, "plaintext")), Vault.openField(dek, ITEM, "secret", Vectors.str(f, "sealed")));
        JsonNode d = V.get("file");
        assertArrayEquals(Vectors.hex(d.get("sealed")), Crypto.sealWithNonce(dek, Crypto.vaultAad(ITEM, "file"), Vectors.hex(d.get("plain")), Vectors.hex(d.get("nonce"))));
        assertArrayEquals(Vectors.hex(d.get("plain")), Crypto.open(dek, Crypto.vaultAad(ITEM, "file"), Vectors.hex(d.get("sealed"))).orElseThrow());
    }

    @Test
    void aValueMovedToAnotherItemOrFieldOrKeyDoesNotOpen() {
        JsonNode f = V.get("field");
        byte[] dek = Vectors.hex(f.get("dek"));
        String sealed = Vectors.str(f, "sealed");
        UUID other = UUID.fromString("00000000-0000-4000-8000-000000000002");
        assertEquals(Optional.empty(), Vault.openField(dek, other, "secret", sealed));
        assertEquals(Optional.empty(), Vault.openField(dek, ITEM, "username", sealed));
        assertEquals(Optional.empty(), Vault.openField(Crypto.newDek(), ITEM, "secret", sealed));
        assertEquals(Optional.empty(), Vault.openField(dek, ITEM, "secret", sealed.substring(3)), "only the AAD-bound v1 format opens");
        byte[] file = Vectors.hex(V.get("file").get("sealed"));
        file[file.length - 1] ^= 1;
        assertEquals(Optional.empty(), Crypto.open(dek, Crypto.vaultAad(ITEM, "file"), file));
        String wrapped = Vectors.str(V.get("wrap"), "wrapped");
        assertEquals(Optional.empty(), Crypto.unwrapDek(Crypto.vaultKek(DATA_KEY, 2), ITEM, wrapped), "another key version");
        assertEquals(Optional.empty(), Crypto.unwrapDek(Crypto.vaultKek(DATA_KEY, 1), other, wrapped), "another item");
        assertThrows(IllegalStateException.class, () -> Vault.dek(DATA_KEY, ITEM, wrapped, 2));
    }

    @Test
    void rotationRewrapsTheDekAndTheSecretStillOpens() {
        UUID id = UUID.randomUUID();
        byte[] dek = Crypto.newDek();
        String secret = Vault.sealField(dek, id, "secret", "company wifi 1234");
        String v1 = Crypto.wrapDek(Crypto.vaultKek(DATA_KEY, 1), id, dek);
        String v2 = Vault.rewrap(DATA_KEY, id, v1, 1, 2);
        assertNotEquals(v1, v2);
        assertEquals(Optional.empty(), Crypto.unwrapDek(Crypto.vaultKek(DATA_KEY, 1), id, v2), "the new wrap is not under the old key");
        byte[] after = Vault.dek(DATA_KEY, id, v2, 2);
        assertArrayEquals(dek, after);
        assertEquals(Optional.of("company wifi 1234"), Vault.openField(after, id, "secret", secret), "the item ciphertext is untouched");
        assertThrows(IllegalStateException.class, () -> Vault.rewrap(DATA_KEY, id, v1, 2, 3), "a wrong source version fails the rotation, never loses the key");
        assertTrue(Vault.sealField(dek, id, "secret", "x").startsWith("v1:"));
        assertNotEquals(Vault.sealField(dek, id, "secret", "x"), Vault.sealField(dek, id, "secret", "x"), "fresh nonce per write");
    }
}
