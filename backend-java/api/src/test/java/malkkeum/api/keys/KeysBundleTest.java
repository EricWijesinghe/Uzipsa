package malkkeum.api.keys;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** rust: keys_bundle.rs tests, plus Rust-sealed bundles and Rust's open verdicts on crafted plaintexts (vectors/keys.json). */
class KeysBundleTest {
    static final String PASS = "ABCD-EFGH-JKLM-NPQR-STUV";
    static final byte[] JWT = Codec.utf8("jwt-secret-for-tests-0000000000000000");

    static JsonNode vectors() {
        try (InputStream in = KeysBundleTest.class.getResourceAsStream("/vectors/keys.json")) {
            return JsonMapper.builder().build().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static byte[] fill(int b) {
        byte[] k = new byte[32];
        Arrays.fill(k, (byte) b);
        return k;
    }

    static KeysBundle.Keys sample() throws Exception { return KeysBundle.Keys.fromParts(fill(7), JWT); }

    @Test
    void derivationMatchesTheKnownAnswer() {
        byte[] salt = new byte[16];
        for (int i = 0; i < 16; i++) salt[i] = (byte) i;
        assertEquals("f3c22da16e80335a339f771950bd615e30c50cde6d37c472f8c1ddc0c27e72fe", Codec.hex(KeysBundle.derive(PASS, salt)));
        JsonNode kat = vectors().get("kat");
        assertEquals(kat.get("key").stringValue(), Codec.hex(KeysBundle.derive(kat.get("passphrase").stringValue(),
                Codec.unhex(kat.get("salt").stringValue()).orElseThrow())));
    }

    @Test
    void roundTripRestoresBothKeys() throws Exception {
        byte[] sealed = KeysBundle.seal(sample(), PASS);
        assertTrue(KeysBundle.open(sealed, PASS).matches(fill(7), JWT));
        assertFalse(KeysBundle.open(sealed, PASS).matches(fill(8), JWT));
    }

    @Test
    void wrongPassphraseAndFlippedByteFail() throws Exception {
        byte[] sealed = KeysBundle.seal(sample(), PASS);
        assertFalse(assertThrows(KeysBundle.BundleError.class, () -> KeysBundle.open(sealed, "ABCD-EFGH-JKLM-NPQR-STUW")).isUnusable());
        byte[] tampered = sealed.clone();
        tampered[tampered.length - 1] ^= 1;
        assertThrows(KeysBundle.BundleError.class, () -> KeysBundle.open(tampered, PASS));
    }

    @Test
    void passphraseTypedLooselyStillOpens() throws Exception {
        assertTrue(KeysBundle.open(KeysBundle.seal(sample(), PASS), "abcd efgh-jklm-npqr-stuv").matches(fill(7), JWT));
    }

    @Test
    void outputHoldsExactlyTwoKeys() throws Exception {
        String[] parts = sample().lines().split("\n", -1);
        assertEquals(3, parts.length, "two lines, each ending in a newline");
        assertEquals("DATA_KEY=" + "07".repeat(32), parts[0]);
        assertEquals("JWT_SECRET=" + new String(JWT, StandardCharsets.UTF_8), parts[1]);
        assertEquals("Keys[redacted]", sample().toString());
    }

    @Test
    void lineBreaksAndEmptySecretsAreRefused() {
        assertThrows(KeysBundle.BundleError.class, () -> KeysBundle.Keys.fromParts(new byte[32], Codec.utf8("a\nB=c")));
        assertThrows(KeysBundle.BundleError.class, () -> KeysBundle.Keys.fromParts(new byte[32], new byte[0]));
        assertThrows(KeysBundle.BundleError.class, () -> KeysBundle.Keys.fromParts(new byte[32], new byte[] {(byte) 0xff, (byte) 0xfe}));
    }

    @Test
    void generatedPassphrasesHaveTheShape() {
        String p = KeysBundle.newPassphrase();
        assertEquals(KeysBundle.PASS_GROUPS * KeysBundle.PASS_GROUP_LEN + KeysBundle.PASS_GROUPS - 1, p.length());
        assertTrue(p.chars().filter(c -> c != '-').allMatch(c -> KeysBundle.PASS_ALPHABET.indexOf(c) >= 0), p);
    }

    @Test
    void rustSealedBundlesOpenInJava() throws Exception {
        for (JsonNode v : vectors().get("sealed")) {
            KeysBundle.Keys k = KeysBundle.open(Base64.getDecoder().decode(v.get("bundle").stringValue()), v.get("passphrase").stringValue());
            assertEquals(v.get("lines").stringValue(), k.lines());
        }
    }

    @Test
    void craftedPlaintextsGetRustsVerdict() {
        List<String> mismatches = new ArrayList<>();
        for (JsonNode v : vectors().get("crafted")) {
            String got;
            try {
                got = KeysBundle.open(Base64.getDecoder().decode(v.get("bundle").stringValue()), PASS).lines();
            } catch (KeysBundle.BundleError e) {
                got = null;
            }
            String want = v.get("lines").isNull() ? null : v.get("lines").stringValue();
            if (!java.util.Objects.equals(want, got)) mismatches.add(v.get("plaintext").stringValue() + " want " + want + " got " + got);
        }
        // The same plaintext in other byte encodings (byte order marks, UTF-16/32, malformed UTF-8): only plain UTF-8 opens.
        assertTrue(vectors().get("crafted_bytes").size() >= 8);
        for (JsonNode v : vectors().get("crafted_bytes")) {
            String got;
            try {
                got = KeysBundle.open(Base64.getDecoder().decode(v.get("bundle").stringValue()), PASS).lines();
            } catch (KeysBundle.BundleError e) {
                got = null;
            }
            String want = v.get("lines").isNull() ? null : v.get("lines").stringValue();
            if (!java.util.Objects.equals(want, got)) mismatches.add(v.get("what").stringValue() + " want " + want + " got " + got);
        }
        assertEquals(List.of(), mismatches);
        for (JsonNode v : vectors().get("verdicts")) {
            boolean opens;
            try {
                KeysBundle.open(Base64.getDecoder().decode(v.get("bundle").stringValue()), v.get("passphrase").stringValue());
                opens = true;
            } catch (KeysBundle.BundleError e) {
                opens = false;
            }
            assertEquals(v.get("opens").booleanValue(), opens, v.get("what").stringValue());
        }
    }

    @Test
    void sealWithFixedSaltAndNonceIsTheRustLayout() throws Exception {
        byte[] salt = new byte[16];
        byte[] nonce = new byte[12];
        byte[] b = KeysBundle.seal(sample(), PASS, salt, nonce);
        assertArrayEquals(Codec.utf8("MKK1"), Arrays.copyOf(b, 4));
        int plainLen = ("{\"DATA_KEY\":\"" + "07".repeat(32) + "\",\"JWT_SECRET\":\"" + new String(JWT, StandardCharsets.UTF_8) + "\"}").length();
        assertEquals(4 + 16 + 12 + plainLen + 16, b.length);
    }

    @Test
    void cliPrintsTheTwoLinesOnly(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("keys.mkk");
        Files.write(file, KeysBundle.seal(sample(), PASS));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
        PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8);
        assertEquals(2, KeysBundle.cli(new String[] {"keys-open"}, o, e));
        assertEquals(2, KeysBundle.cli(new String[] {"keys-open", "a", "b"}, o, e));
        assertEquals("usage: api keys-open <bundle file>" + System.lineSeparator() + "usage: api keys-open <bundle file>" + System.lineSeparator(),
                err.toString(StandardCharsets.UTF_8));
        assertEquals("", out.toString(StandardCharsets.UTF_8));
        // KEYS_PASSPHRASE comes from the environment of the test JVM; without it the command refuses with 2.
        int code = KeysBundle.cli(new String[] {"keys-open", file.toString()}, o, e);
        if (System.getenv("KEYS_PASSPHRASE") == null) assertEquals(2, code);
    }
}
