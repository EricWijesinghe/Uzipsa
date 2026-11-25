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
        Map<String, Object> doc = new TreeMap<>(Map.of("jwt_access", access, "jwt_stepup", stepup, "argon2", argon, "field", field, "codes", codes));
        Files.writeString(Path.of(out), SerdeJson.write(doc));
    }
}
