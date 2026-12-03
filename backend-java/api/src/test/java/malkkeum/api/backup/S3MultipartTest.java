package malkkeum.api.backup;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import malkkeum.api.integrations.S3Config;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Multipart uploads under the image's memory caps, transport failures that must stay S3 failures, and a fetch that keeps the old file. */
class S3MultipartTest {
    private static final int MIB = 1024 * 1024;
    private static final String NAME = "malkkeum/uploads-probe.tar.enc";

    private static S3Config keyed(FakeAws f, String access) {
        return new S3Config(f.base, "us-east-1", "bkt", access, "secret", 30, Optional.empty());
    }

    /** A file whose every MiB differs, so a part sent from the wrong offset changes its hash. */
    private static Path bigFile(Path dir, long size) throws IOException {
        Path file = dir.resolve("uploads-20261126.tar");
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            byte[] block = new byte[MIB];
            for (long off = 0, i = 0; off < size; off += MIB, i++) {
                Arrays.fill(block, (byte) i);
                block[0] = (byte) (i >> 8);
                ch.write(ByteBuffer.wrap(block, 0, (int) Math.min(MIB, size - off)));
            }
        }
        return file;
    }

    /**
     * The JVM_OPTS the image passes to every api subcommand, read from docker/Dockerfile, plus the compose memory limit
     * (512 MB) as MaxRAM: the heap is a percentage of it, so the probe gets the image's 208 MiB, not a share of the host.
     */
    private static List<String> imageJvmOpts() throws IOException {
        String line = Files.readAllLines(Path.of("..", "docker", "Dockerfile")).stream().filter(l -> l.contains("JVM_OPTS=\"")).findFirst().orElseThrow();
        String opts = line.substring(line.indexOf('"') + 1, line.lastIndexOf('"'));
        assertTrue(opts.contains("-XX:MaxDirectMemorySize=32m") && opts.contains("-XX:MaxRAMPercentage=40.625"), opts);
        List<String> out = new ArrayList<>(List.of(opts.trim().split("\\s+")));
        out.add("-XX:MaxRAM=512m");
        return out;
    }

    @Test
    void partsStreamUnderTheImageJvmFlags(@TempDir Path dir) throws Exception {
        long size = 2L * 64 * MIB + 12_345;
        Path file = bigFile(dir, size);
        Path args = dir.resolve("java.args");
        Files.writeString(args, "-cp \"" + System.getProperty("java.class.path").replace('\\', '/') + "\"\n");
        try (FakeAws f = new FakeAws(Instant.now())) {
            List<String> cmd = new ArrayList<>();
            cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            cmd.addAll(imageJvmOpts());
            cmd.add("@" + args);
            cmd.addAll(List.of(MultipartProbe.class.getName(), f.base, file.toString()));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(p.waitFor(5, TimeUnit.MINUTES), output);
            assertEquals(0, p.exitValue(), output);

            List<FakeAws.Part> want = new ArrayList<>();
            try (FileChannel ch = FileChannel.open(file)) {
                want.add(new FakeAws.Part(1, 64L * MIB, S3.hashRange(ch, 0, 64L * MIB)));
                want.add(new FakeAws.Part(2, 64L * MIB, S3.hashRange(ch, 64L * MIB, 64L * MIB)));
                want.add(new FakeAws.Part(3, 12_345, S3.hashRange(ch, 128L * MIB, 12_345)));
            }
            assertEquals(want, f.parts.stream().sorted((a, b) -> a.number() - b.number()).toList());
            for (FakeAws.Part part : want) {
                String head = f.first("put /bkt/" + NAME + "?partnumber=" + part.number() + "&uploadid=up%2f1%2bx");
                assertTrue(head.contains("x-amz-content-sha256: " + part.sha256()), head);
                assertTrue(head.contains("content-length: " + part.size()), head);
            }
            assertEquals(List.of("<CompleteMultipartUpload><Part><PartNumber>1</PartNumber><ETag>\"p1\"</ETag></Part><Part><PartNumber>2</PartNumber>"
                    + "<ETag>\"p2\"</ETag></Part><Part><PartNumber>3</PartNumber><ETag>\"p3\"</ETag></Part></CompleteMultipartUpload>"), f.completed);
            assertEquals(0, f.count("delete "), "a finished upload is not aborted");
        }
    }

    @Test
    void aFailedPartAbortsTheUpload(@TempDir Path dir) throws Exception {
        Path file = bigFile(dir, 64L * MIB + 10);
        try (FakeAws f = new FakeAws(Instant.now())) {
            f.failPart = 2;
            S3.Fail e = assertThrows(S3.Fail.class, () -> S3.putFile(keyed(f, "AKIAKEYS"), NAME, file, 0));
            assertEquals("provider_error", e.code());
            assertEquals(1, f.parts.size());
            assertEquals(1, f.count("delete /bkt/" + NAME + "?uploadid=up%2f1%2bx"), "the started upload is aborted");
            assertEquals(List.of(), f.completed);
        }
    }

    @Test
    void aKeyTheHttpClientRefusesIsUnreachableNotACrash(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("db.sql.gz");
        Files.write(file, Codec.utf8("dump"));
        try (FakeAws f = new FakeAws(Instant.now())) {
            for (String access : List.of("AKIA키XAMPLE", "AKIA​XAMPLE", "AKIA\u0001XAMPLE")) {
                assertEquals("unreachable", assertThrows(S3.Fail.class, () -> S3.putFile(keyed(f, access), NAME, file)).code(), access);
                assertEquals("unreachable", assertThrows(S3.Fail.class, () -> S3.listObjects(keyed(f, access))).code(), access);
            }
            assertEquals(0, f.heads.size(), "nothing was sent");
        }
    }

    @Test
    void requestsHaveConnectAndResponseTimeouts() {
        assertEquals(Optional.of(Duration.ofSeconds(30)), S3.HTTP.connectTimeout());
        assertEquals(Duration.ofMinutes(2), S3.requestTimeout(-1));
        assertEquals(Duration.ofMinutes(2).plusSeconds(512), S3.requestTimeout(64L * MIB));
    }

    @Test
    void aFailedFetchKeepsTheFileAlreadyAtTheOutputPath(@TempDir Path dir) throws Exception {
        byte[] dataKey = new byte[32];
        Arrays.fill(dataKey, (byte) 9);
        Path target = dir.resolve("db-20261110-033000.sql.gz");
        byte[] local = Codec.utf8("LOCAL GOOD BACKUP");
        try (FakeAws f = new FakeAws(Instant.now())) {
            S3Config cfg = keyed(f, "AKIAKEYS");
            f.objects.put("malkkeum/db-20261110-033000.sql.gz.enc", new FakeAws.Obj(Mkb1Test.pattern(1000), Instant.now()));
            S3Config down = new S3Config("http://127.0.0.1:1", "us-east-1", "bkt", "AKIAKEYS", "secret", 30, Optional.empty());
            for (S3Config c : List.of(cfg, down)) {
                for (String name : List.of("db-missing.sql.gz.enc", "db-20261110-033000.sql.gz.enc")) {
                    Files.write(target, local);
                    ByteArrayOutputStream err = new ByteArrayOutputStream();
                    assertEquals(1, BackupCli.fetchFrom(c, dataKey, name, target.toString(), new PrintStream(new ByteArrayOutputStream()), new PrintStream(err)));
                    assertTrue(err.toString(StandardCharsets.UTF_8).startsWith("fetch failed: "), err.toString(StandardCharsets.UTF_8));
                    assertArrayEquals(local, Files.readAllBytes(target), "missing, damaged or unreachable: the local copy stays");
                    try (Stream<Path> left = Files.list(dir)) {
                        assertEquals(List.of(target), left.toList(), "no .part files are left");
                    }
                }
            }

            byte[] plain = Mkb1Test.pattern(70_000);
            ByteArrayOutputStream sealed = new ByteArrayOutputStream();
            Mkb1.encrypt(Mkb1.fileKey(dataKey), new java.io.ByteArrayInputStream(plain), sealed);
            f.objects.put("malkkeum/db-20261110-033000.sql.gz.enc", new FakeAws.Obj(sealed.toByteArray(), Instant.now()));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            assertEquals(0, BackupCli.fetchFrom(cfg, dataKey, "db-20261110-033000.sql.gz.enc", target.toString(), new PrintStream(out), System.err));
            assertEquals("restored file written: " + target + System.lineSeparator(), out.toString(StandardCharsets.UTF_8));
            assertArrayEquals(plain, Files.readAllBytes(target));
            try (Stream<Path> left = Files.list(dir)) {
                assertFalse(left.anyMatch(p -> p.toString().endsWith(".part")));
            }
        }
    }
}
