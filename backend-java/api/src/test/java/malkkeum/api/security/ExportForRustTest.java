package malkkeum.api.security;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.SerdeJson;
import org.junit.jupiter.api.Test;

/**
 * Writes Java-made tokens, hashes and ciphertexts for the Rust side to check ({@code uzipsa-vectors check <file>}).
 * Runs only with VECTORS_EXPORT=<path>; the proof that Rust accepts them is that command's exit status.
 */
class ExportForRustTest {
    @Test
    void export() throws Exception {
        String out = System.getenv("VECTORS_EXPORT");
        assumeTrue(out != null && !out.isBlank(), "VECTORS_EXPORT not set");
        byte[] cur = Codec.utf8("new-key-new-key-new-key-new-key-11");
        byte[] prev = Codec.utf8("old-key-old-key-old-key-old-key-00");
        List<Object> access = new ArrayList<>();
        int ep = -1;
        for (Auth.Role role : Auth.Role.values()) {
            for (byte[] signer : List.of(cur, prev)) {
                UUID id = UUID.randomUUID();
                access.add(Map.of("keys", List.of(Codec.hex(cur), Codec.hex(prev)), "token", Auth.issueAccessEpoch(signer, id, role, ++ep),
                        "sub", id.toString(), "role", role.asStr(), "ep", (long) ep));
            }
        }
        List<Object> stepup = new ArrayList<>();
        for (int epoch : new int[] {0, 7, -2, Integer.MAX_VALUE}) {
            UUID staff = UUID.randomUUID();
            for (byte[] signer : List.of(cur, prev)) {
                stepup.add(Map.of("keys", List.of(Codec.hex(cur), Codec.hex(prev)), "token", Auth.issueStepup(signer, staff, epoch),
                        "sub", staff.toString(), "ep", (long) epoch));
            }
        }
        List<Object> argon = new ArrayList<>();
        for (String pw : List.of("correct horse battery", "", "한글 비밀번호입니다 1234")) argon.add(Map.of("password", pw, "phc", Passwords.hashPassword(pw)));
        List<Object> field = new ArrayList<>();
        byte[] key = Codec.random(32);
        for (String aad : List.of(Crypto.Aad.PAYOUT_ACCOUNT, Crypto.Aad.SOCIAL_TOKEN, Crypto.Aad.BILLING_KEY)) {
            for (String pt : List.of("", "110-123-456789", "한글 출입번호 #1234 🔑")) {
                field.add(Map.of("key", Codec.hex(key), "aad", aad, "plaintext", pt, "encoded", Crypto.encrypt(key, aad, pt)));
            }
        }
        List<Object> codes = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String c = Owner.newCode();
            codes.add(Map.of("code", c, "hash", Owner.codeHash(c)));
        }
        // Java-sealed backups (the drill pattern i % 251) and keys bundles for the Rust reader.
        List<Object> mkb1 = new ArrayList<>();
        byte[] backupKey = new byte[32];
        java.util.Arrays.fill(backupKey, (byte) 9);
        for (int len : new int[] {0, 1, 65_535, 65_536, 65_537, 2 * 65_536 + 17}) {
            byte[] plain = new byte[len];
            for (int i = 0; i < len; i++) plain[i] = (byte) (i % 251);
            var sealedOut = new java.io.ByteArrayOutputStream();
            malkkeum.api.backup.Mkb1.encrypt(malkkeum.api.backup.Mkb1.fileKey(backupKey), new java.io.ByteArrayInputStream(plain), sealedOut);
            mkb1.add(Map.of("data_key", Codec.hex(backupKey), "len", (long) len, "sealed", Codec.b64(sealedOut.toByteArray())));
        }
        List<Object> mkk1 = new ArrayList<>();
        for (String secret : List.of("jwt-secret-for-tests-0000000000000000", "한글 비밀 🔑 with spaces ", "x")) {
            var keys = malkkeum.api.keys.KeysBundle.Keys.fromParts(Codec.random(32), Codec.utf8(secret));
            String pass = malkkeum.api.keys.KeysBundle.newPassphrase();
            mkk1.add(Map.of("passphrase", pass, "bundle", Codec.b64(malkkeum.api.keys.KeysBundle.seal(keys, pass)), "lines", keys.lines()));
        }
        List<Object> tossJwe = new ArrayList<>();
        String security = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        byte[] payoutKey = malkkeum.api.integrations.TossJwe.keyBytes(security).orElseThrow();
        for (Object body : List.<Object>of(Map.of("refPayoutId", "p-1", "amount", Map.of("currency", "KRW", "value", 120_000L)), List.of("한글 정산", 1L),
                "\u0001 \"quoted\" 🔑")) {
            tossJwe.add(Map.of("key", security, "plaintext", SerdeJson.write(body), "jwe", malkkeum.api.integrations.TossJwe.seal(payoutKey, body)));
        }
        Map<String, Object> doc = new TreeMap<>(Map.of("jwt_access", access, "jwt_stepup", stepup, "argon2", argon, "field", field, "codes", codes,
                "mkb1", mkb1, "mkk1", mkk1, "toss_jwe", tossJwe));
        Files.writeString(Path.of(out), SerdeJson.write(doc));
    }
}
