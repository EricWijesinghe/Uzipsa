package malkkeum.api.backup;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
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

/** rust: backup.rs tests (stream format), plus the Rust-sealed files and Rust's verdicts on damaged copies (vectors/backup.json). */
class Mkb1Test {
    static final int CHUNK = Mkb1.CHUNK;

    static JsonNode vectors(String name) {
        try (InputStream in = Mkb1Test.class.getResourceAsStream("/vectors/" + name + ".json")) {
            return JsonMapper.builder().build().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static byte[] pattern(int len) {
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) b[i] = (byte) (i % 251);
        return b;
    }

    static byte[] enc(byte[] key, byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Mkb1.encrypt(key, new ByteArrayInputStream(data), out);
        return out.toByteArray();
    }

    static byte[] dec(byte[] key, byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Mkb1.decrypt(key, new ByteArrayInputStream(data), out);
        return out.toByteArray();
    }

    private static byte[] fill(int b) {
        byte[] k = new byte[32];
        Arrays.fill(k, (byte) b);
        return k;
    }

    @Test
    void knownAnswersFromTheFormatSpec() throws IOException {
        assertEquals("e34d640850066291181aea9afabe3e42e817ff3b21cc46cccb88ad15a2793577", Codec.hex(Mkb1.fileKey(fill(7))));
        byte[] key = Mkb1.fileKey(fill(9));
        byte[] prefix = {0, 1, 2, 3, 4, 5, 6, 7};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Mkb1.encrypt(key, prefix, new ByteArrayInputStream(Codec.utf8("hello")), out);
        assertEquals("4d4b423100010203040506070100000015921765aac4d1a0beccf87b1d83904dcd35a8440ef2", Codec.hex(out.toByteArray()));
        out.reset();
        Mkb1.encrypt(key, prefix, new ByteArrayInputStream(new byte[0]), out);
        assertEquals("4d4b4231000102030405060701000000108c70ca4d25558ebe0cd7f71003618da4", Codec.hex(out.toByteArray()));
    }

    @Test
    void fileKeysMatchRust() {
        for (JsonNode v : vectors("backup").get("file_keys")) {
            assertEquals(v.get("file_key").stringValue(), Codec.hex(Mkb1.fileKey(Codec.unhex(v.get("data_key").stringValue()).orElseThrow())));
        }
    }

    @Test
    void encryptedBackupRoundTripsAcrossChunkBoundaries() throws IOException {
        byte[] key = Mkb1.fileKey(fill(9));
        for (int len : new int[] {0, 1, CHUNK - 1, CHUNK, CHUNK + 1, CHUNK * 3 + 17}) {
            byte[] data = pattern(len);
            byte[] sealed = enc(key, data);
            assertArrayEquals(data, dec(key, sealed), "len " + len);
            int frames = Math.max(1, (len + CHUNK - 1) / CHUNK);
            assertEquals(12 + frames * (5 + 16) + len, sealed.length, "one frame per 64 KiB, no trailing empty frame: len " + len);
        }
    }

    @Test
    void wrongKeyTamperingTruncationAndReorderingAreRejected() throws IOException {
        byte[] key = fill(1);
        byte[] data = new byte[CHUNK * 2 + 5];
        Arrays.fill(data, (byte) 7);
        byte[] sealed = enc(key, data);
        assertThrows(IOException.class, () -> dec(fill(2), sealed), "wrong key");
        byte[] flipped = sealed.clone();
        flipped[flipped.length / 2] ^= 1;
        assertThrows(IOException.class, () -> dec(key, flipped), "tampered byte");
        assertThrows(IOException.class, () -> dec(key, Arrays.copyOf(sealed, sealed.length - 40)), "truncated");
        assertThrows(IOException.class, () -> dec(key, Codec.utf8("not a backup at all")), "wrong format");
        byte[] trailing = Arrays.copyOf(sealed, sealed.length + 1);
        assertThrows(IOException.class, () -> dec(key, trailing), "trailing data");
    }

    @Test
    void rustSealedFilesOpenInJava() throws IOException {
        for (JsonNode v : vectors("backup").get("sealed")) {
            byte[] key = Mkb1.fileKey(Codec.unhex(v.get("data_key").stringValue()).orElseThrow());
            byte[] sealed = Base64.getDecoder().decode(v.get("sealed").stringValue());
            int len = v.get("len").intValue();
            assertArrayEquals(pattern(len), dec(key, sealed), "len " + len);
            assertEquals(sealed.length, enc(key, pattern(len)).length, "Java seals to the same size: len " + len);
        }
    }

    /** The same mutations the generator applied; Java must open exactly the copies Rust opens. */
    static byte[] mutate(byte[] base, JsonNode op) {
        byte[] b = base.clone();
        switch (op.get("op").stringValue()) {
            case "flip" -> b[op.get("at").intValue()] ^= 1;
            case "set" -> b[op.get("at").intValue()] = (byte) op.get("byte").intValue();
            case "truncate" -> b = Arrays.copyOf(base, op.get("len").intValue());
            case "append" -> {
                b = Arrays.copyOf(base, base.length + 1);
                b[base.length] = (byte) op.get("byte").intValue();
            }
            case "swap_frames" -> {
                int f0 = 5 + java.nio.ByteBuffer.wrap(base, 13, 4).getInt();
                int f1 = 5 + java.nio.ByteBuffer.wrap(base, 12 + f0 + 1, 4).getInt();
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                o.write(base, 0, 12);
                o.write(base, 12 + f0, f1);
                o.write(base, 12, f0);
                o.write(base, 12 + f0 + f1, base.length - 12 - f0 - f1);
                b = o.toByteArray();
            }
            default -> throw new IllegalArgumentException(op.toString());
        }
        return b;
    }

    @Test
    void damagedCopiesGetRustsVerdict() throws IOException {
        JsonNode v = vectors("backup");
        byte[] key = Mkb1.fileKey(fill(9));
        JsonNode three = null;
        for (JsonNode s : v.get("sealed")) if (s.get("len").intValue() == 2 * CHUNK + 17) three = s;
        byte[] base = Base64.getDecoder().decode(three.get("sealed").stringValue());
        List<String> mismatches = new ArrayList<>();
        int cases = 0;
        for (JsonNode d : v.get("damaged")) {
            boolean opens;
            try {
                dec(key, mutate(base, d.get("mutation")));
                opens = true;
            } catch (IOException e) {
                opens = false;
            }
            cases++;
            if (opens != d.get("opens").booleanValue()) mismatches.add(d.toString());
        }
        assertTrue(cases > 10);
        assertEquals(List.of(), mismatches);
        assertFalse(v.get("damaged_wrong_key_opens").booleanValue());
        assertThrows(IOException.class, () -> dec(Mkb1.fileKey(fill(7)), base));
    }

    @Test
    void fileKeyIsDerivedNotTheDataKey() {
        byte[] k = Mkb1.fileKey(fill(3));
        assertNotEquals(Codec.hex(fill(3)), Codec.hex(k));
        assertArrayEquals(k, Mkb1.fileKey(fill(3)));
    }

    @Test
    void convertRoundTripsAFileAndLeavesNoPartialOutput(@TempDir Path dir) throws Exception {
        byte[] key = Mkb1.fileKey(fill(4));
        byte[] data = new byte[CHUNK * 3 + 5];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i % 253);
        Path plain = dir.resolve("plain.sql.gz");
        Path sealed = dir.resolve("plain.sql.gz.enc");
        Path opened = dir.resolve("opened.sql.gz");
        Path bad = dir.resolve("bad.enc");
        Files.write(plain, data);
        BackupCli.convert(key, plain, sealed, true);
        assertArrayEquals(Mkb1.MAGIC, Arrays.copyOf(Files.readAllBytes(sealed), 4));
        BackupCli.convert(key, sealed, opened, false);
        assertArrayEquals(data, Files.readAllBytes(opened));
        Files.write(bad, Codec.utf8("not a backup at all"));
        Path failed = dir.resolve("failed.sql.gz");
        S3.Fail e = assertThrows(S3.Fail.class, () -> BackupCli.convert(key, bad, failed, false), "damaged input is refused");
        assertEquals("backup file damaged or wrong key", e.getMessage());
        assertFalse(Files.exists(failed) || Files.exists(dir.resolve("failed.sql.gz.part")), "no partial output left behind");
        // An existing output is replaced only by a complete new one.
        Files.write(opened, Codec.utf8("old"));
        assertThrows(S3.Fail.class, () -> BackupCli.convert(key, bad, opened, false));
        assertEquals("old", Files.readString(opened));
    }

    @Test
    void cliSealAndOpenPrintTheRustLines(@TempDir Path dir) throws Exception {
        Path plain = dir.resolve("db.sql.gz");
        Files.write(plain, pattern(70_000));
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        var cfg = malkkeum.api.core.Config.from(java.util.Map.of("DATABASE_URL", "postgres://u:p@127.0.0.1:5432/x",
                "JWT_SECRET", "jwt-secret-for-tests-0000000000000000", "DATA_KEY", "09".repeat(32))::get);
        BackupCli c = new BackupCli(cfg, new java.io.PrintStream(out, true, "UTF-8"), new java.io.PrintStream(err, true, "UTF-8"));
        assertEquals(0, c.convertCmd(plain.toString(), dir.resolve("db.enc").toString(), true));
        assertEquals(0, c.convertCmd(dir.resolve("db.enc").toString(), dir.resolve("back.sql.gz").toString(), false));
        assertEquals(1, c.convertCmd(plain.toString(), dir.resolve("x").toString(), false));
        String sep = System.lineSeparator();
        assertEquals("sealed: " + dir.resolve("db.enc") + sep + "opened: " + dir.resolve("back.sql.gz") + sep, out.toString("UTF-8"));
        assertEquals("open failed: backup file damaged or wrong key" + sep, err.toString("UTF-8"));
        assertArrayEquals(pattern(70_000), Files.readAllBytes(dir.resolve("back.sql.gz")));
    }

    @Test
    void withExtensionIsRustsPathWithExtension() {
        assertEquals(Path.of("dir", "restored.sql.enc.part"), BackupCli.withExtension(Path.of("dir", "restored.sql.gz"), "enc.part"));
        assertEquals(Path.of("x.enc.part"), BackupCli.withExtension(Path.of("x"), "enc.part"));
        assertEquals(Path.of(".hidden.enc.part"), BackupCli.withExtension(Path.of(".hidden"), "enc.part"));
        assertEquals("x", BackupCli.trimPrefix("malkkeum/malkkeum/x", "malkkeum/"));
    }
}
