package malkkeum.api.backup;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.integrations.S3Config;
import malkkeum.api.security.Codec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/** rust: backup.rs tests (SigV4, listing, retention, multipart sizing, instance role over a fake IMDS + S3), plus Rust-computed vectors. */
class S3Test {
    private static final long GIB = 1024L * 1024 * 1024;

    @Test
    void sigv4MatchesRustForEveryRequestShape() {
        int n = 0;
        for (JsonNode v : Mkb1Test.vectors("backup").get("sigv4")) {
            List<String[]> headers = new ArrayList<>();
            for (JsonNode h : v.get("headers")) headers.add(new String[] {h.get(0).stringValue(), h.get(1).stringValue()});
            String got = S3.authorization(new S3.Sigv4(v.get("access").stringValue(), v.get("secret").stringValue(), v.get("region").stringValue(),
                    v.get("service").stringValue()), v.get("method").stringValue(), v.get("canonical_uri").stringValue(), v.get("query").stringValue(),
                    headers, v.get("payload_hash").stringValue(), v.get("amz_date").stringValue());
            assertEquals(v.get("authorization").stringValue(), got, v.get("what").stringValue());
            n++;
        }
        assertTrue(n >= 8);
        for (JsonNode v : Mkb1Test.vectors("backup").get("signing_keys")) {
            assertEquals(v.get("key").stringValue(), Codec.hex(S3.signingKey(v.get("secret").stringValue(), v.get("date").stringValue(),
                    v.get("region").stringValue(), v.get("service").stringValue())));
        }
    }

    @Test
    void sigv4MatchesAwsDocumentedExamples() {
        String auth = S3.authorization(new S3.Sigv4("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "us-east-1", "service"), "GET", "/", "",
                List.of(new String[] {"host", "example.amazonaws.com"}, new String[] {"x-amz-date", "20150830T123600Z"}), S3.EMPTY_SHA256, "20150830T123600Z");
        assertEquals("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, SignedHeaders=host;x-amz-date, "
                + "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31", auth);
        assertEquals("f4780e2d9f65fa895f9c67b32ce1baf0b0d8a43505a000a1a9e090d414db404d",
                Codec.hex(S3.signingKey("wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "20120215", "us-east-1", "iam")));
    }

    @Test
    void encodingKeepsSlashesAndEscapesTheRest() {
        assertEquals("/bucket/malkkeum/db%201.enc", S3.encodePath("/bucket/malkkeum/db 1.enc"));
        assertEquals("/b/%ED%95%9C~-_.", S3.encodePath("/b/한~-_."));
        assertEquals("VXBs.a_1-2%2Fx%2B", S3.encodeQuery("VXBs.a_1-2/x+"));
        assertEquals("acc.r2.cloudflarestorage.com", S3.hostOf("https://acc.r2.cloudflarestorage.com/"));
        assertEquals("s3.ap-northeast-2.amazonaws.com", S3.hostOf("https://s3.ap-northeast-2.amazonaws.com"));
    }

    @Test
    void listingsParseAsRustParsesThem() {
        for (JsonNode v : Mkb1Test.vectors("backup").get("listings")) {
            List<S3.Listed> got = S3.parseListing(v.get("xml").stringValue());
            JsonNode want = v.get("parsed");
            if (want.isNull()) {
                assertNull(got, v.get("xml").stringValue());
                continue;
            }
            assertEquals(want.size(), got.size(), v.get("xml").stringValue());
            for (int i = 0; i < got.size(); i++) {
                assertEquals(want.get(i).get(0).stringValue(), got.get(i).key());
                assertEquals(want.get(i).get(1).longValue(), got.get(i).at().getEpochSecond());
                assertEquals(want.get(i).get(2).longValue(), got.get(i).at().getNano());
            }
        }
    }

    @Test
    void retentionSelectsOnlyOldMalkkeumBackups() {
        Instant now = Instant.parse("2026-11-11T00:00:00Z");
        Instant old = Instant.parse("2026-09-01T00:00:00Z");
        Instant fresh = Instant.parse("2026-11-10T00:00:00Z");
        List<S3.Listed> objects = List.of(new S3.Listed("malkkeum/db-old.sql.gz.enc", old), new S3.Listed("malkkeum/db-new.sql.gz.enc", fresh),
                new S3.Listed("malkkeum/connection-test.txt", old), new S3.Listed("other/db-old.sql.gz.enc", old));
        assertEquals(List.of("malkkeum/db-old.sql.gz.enc"), S3.expired(objects, now, 30));
    }

    @Test
    void auditCopiesAreNamedInIdOrderAndNeverPruned() {
        String name = AuditExport.objectName(1, 10_000);
        assertEquals("malkkeum/audit/0000000000000000001-0000000000000010000.jsonl.mkb", name);
        assertTrue(name.compareTo(AuditExport.objectName(10_001, 20_000)) < 0);
        Instant now = Instant.parse("2026-11-11T00:00:00Z");
        assertEquals(List.of(), S3.expired(List.of(new S3.Listed(name, Instant.parse("2025-01-01T00:00:00Z"))), now, 30));
    }

    @Test
    void photoArchivesOverFiveGibGoUpAsPartsWithinThePartLimits() {
        assertFalse(S3.needsMultipart(4 * GIB));
        assertTrue(S3.needsMultipart(5 * GIB + 1), "a single PUT stops at 5 GiB");
        long len = 40 * GIB + 7;
        long size = S3.partSize(len);
        assertTrue(size >= S3.MIN_PART && size <= 5 * GIB, "part size " + size);
        assertTrue(Math.ceilDiv(len, size) <= S3.MAX_PARTS, "too many parts");
        assertTrue(S3.partSize(10 * 1024 * GIB) <= 5 * GIB, "huge archives still fit the part size cap");
    }

    @Test
    void multipartUploadXmlIsReadAndWritten() {
        String init = "<InitiateMultipartUploadResult><Bucket>b</Bucket><Key>k</Key><UploadId>VXBs.a_1-2</UploadId></InitiateMultipartUploadResult>";
        assertEquals("VXBs.a_1-2", S3.tag(init, "UploadId"));
        assertEquals("<CompleteMultipartUpload><Part><PartNumber>1</PartNumber><ETag>\"aa\"</ETag></Part><Part><PartNumber>2</PartNumber>"
                + "<ETag>\"bb\"</ETag></Part></CompleteMultipartUpload>", S3.completeXml(List.of(Map.entry(1, "\"aa\""), Map.entry(2, "\"bb\""))));
    }

    @Test
    void photoAndDatabaseOffsiteOutcomesAreKeptApart() {
        assertEquals("backup-uploads", BackupCli.offsiteIntegration("uploads-20261116-031500.tar.gz"));
        assertEquals("backup", BackupCli.offsiteIntegration("db-20261116-031500.sql.gz"));
    }

    @Test
    void instanceRoleBucketIsAwsS3InItsRegionWithNoKeys() {
        S3Config cfg = S3Config.instanceRole("dahae-main-backupbucket-1a2b", "ap-northeast-2").orElseThrow();
        assertEquals("https://s3.ap-northeast-2.amazonaws.com", cfg.endpoint());
        assertEquals(Optional.of(S3Config.IMDS_BASE), cfg.instanceRole());
        assertTrue(cfg.accessKey().isEmpty() && cfg.secretKey().isEmpty());
        for (String[] bad : new String[][] {{"Dahae", "ap-northeast-2"}, {"ab", "ap-northeast-2"}, {"a/b", "ap-northeast-2"}, {"dahae-b", ""},
                {"dahae-b", "ap northeast"}}) {
            assertTrue(S3Config.instanceRole(bad[0], bad[1]).isEmpty(), bad[0] + " " + bad[1]);
        }
    }

    @Test
    void roleCredentialsNeedSuccessAndAllFourFields() throws Exception {
        try (FakeAws f = new FakeAws(Instant.now())) {
            String doc = f.roleDoc();
            assertEquals("fake-session", S3.parseRoleCreds(doc).token());
            assertNull(S3.parseRoleCreds(doc.replace("\"Success\"", "\"Failure\"")));
            assertNull(S3.parseRoleCreds(doc.replace("\"fake-session\"", "\"\"")));
            assertNull(S3.parseRoleCreds("not json"));
        }
        assertEquals("role", S3.firstLine("role\r\nsecond"));
        assertNull(S3.firstLine(""));
    }

    private static S3Config roleBucket(FakeAws f, String bucket) {
        return new S3Config(f.base, "ap-northeast-2", bucket, "", "", S3Config.RETENTION_DEFAULT, Optional.of(f.base));
    }

    @Test
    void roleRequestsCarryTheSignedSessionTokenAndReuseFreshCredentials() throws Exception {
        try (FakeAws f = new FakeAws(Instant.now().plus(Duration.ofHours(6)))) {
            S3Config cfg = roleBucket(f, "dahae-bkt");
            S3.listObjects(cfg);
            S3.listObjects(cfg);
            assertEquals(1, f.count("put /latest/api/token"), "fresh credentials are reused");
            String listing = f.first("get /dahae-bkt?");
            assertTrue(listing.contains("x-amz-security-token: fake-session"), listing);
            assertTrue(listing.contains("credential=asiafake/"), listing);
            assertTrue(listing.contains("signedheaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token"), listing);
        }
    }

    @Test
    void roleCredentialsCloseToExpiryAreFetchedAgain() throws Exception {
        try (FakeAws f = new FakeAws(Instant.now().plusSeconds(60))) {
            S3Config cfg = roleBucket(f, "dahae-bkt");
            S3.listObjects(cfg);
            S3.listObjects(cfg);
            assertEquals(2, f.count("put /latest/api/token"), "inside the refresh margin");
        }
    }

    @Test
    void roleBackupsUploadAndCheckWithoutEverDeleting(@TempDir Path dir) throws Exception {
        try (FakeAws f = new FakeAws(Instant.now().plus(Duration.ofHours(6)))) {
            S3Config cfg = roleBucket(f, "dahae-bkt");
            Path file = dir.resolve("db-20261123-033000.sql.gz");
            Files.write(file, Codec.utf8("dump"));
            byte[] three = new byte[32];
            java.util.Arrays.fill(three, (byte) 3);
            BackupCli.offsite(cfg, three, file);
            S3.check(cfg);
            assertEquals(1, f.count("put /dahae-bkt/malkkeum/db-20261123-033000.sql.gz.enc"));
            String put = f.first("put /dahae-bkt/");
            assertTrue(put.contains("if-none-match: *"), "a role upload never overwrites: " + put);
            assertTrue(put.contains(";if-none-match;"), "and the header is signed: " + put);
            assertEquals(0, f.count("delete "), "the role has no delete; lifecycle expires old copies");
            assertEquals(1, f.count("get /dahae-bkt?"), "the check lists instead of writing a test object");
        }
    }

    @Test
    void aRoleTheBucketRefusesIsNoInstanceRoleNotAWrongKey() throws Exception {
        try (FakeAws f = new FakeAws(Instant.now().plus(Duration.ofHours(6)))) {
            S3.Fail e = assertThrows(S3.Fail.class, () -> S3.listObjects(roleBucket(f, "dahae-denied")));
            assertEquals("no_instance_role", e.code());
        }
    }

    @Test
    void keyedTargetsKeepTheirOwnRefusalCode() {
        assertEquals("invalid_key", S3.Fail.rejected(403).code());
        assertEquals("invalid_key", S3.Fail.rejected(401).code());
        assertEquals("provider_error", S3.Fail.rejected(500).code());
        assertEquals("backup target answered 500", S3.Fail.rejected(500).getMessage());
    }

    @Test
    void noMetadataServiceIsReportedAsNoInstanceRole() throws Exception {
        try (FakeAws f = new FakeAws(Instant.now().plus(Duration.ofHours(6)))) {
            S3Config cfg = new S3Config(f.base, "ap-northeast-2", "dahae-bkt", "", "", 30, Optional.of(f.base + "/missing"));
            assertEquals("no_instance_role", assertThrows(S3.Fail.class, () -> S3.listObjects(cfg)).code());
        }
    }

    @Test
    void unreachableTargetIsUnreachable() {
        S3Config cfg = new S3Config("http://127.0.0.1:1", "us-east-1", "bkt", "AK", "SK", 30, Optional.empty());
        assertEquals("unreachable", assertThrows(S3.Fail.class, () -> S3.listObjects(cfg)).code());
    }

    /** Static keys: upload seals and applies retention, the copy downloads and opens, the listing shows it, the connection test cleans up. */
    @Test
    void keyedBucketUploadRetentionFetchAndList(@TempDir Path dir) throws Exception {
        try (FakeAws f = new FakeAws(Instant.now())) {
            S3Config cfg = new S3Config(f.base, "us-east-1", "bkt", "AKIAKEYS", "secret", 30, Optional.empty());
            f.objects.put("malkkeum/db-old.sql.gz.enc", new FakeAws.Obj(new byte[1], Instant.now().minus(Duration.ofDays(60))));
            f.objects.put("malkkeum/notes.txt", new FakeAws.Obj(new byte[1], Instant.now().minus(Duration.ofDays(60))));
            Path file = dir.resolve("db-20261126-033000.sql.gz");
            byte[] data = Mkb1Test.pattern(150_000);
            Files.write(file, data);
            byte[] dataKey = new byte[32];
            java.util.Arrays.fill(dataKey, (byte) 9);
            BackupCli.offsite(cfg, dataKey, file);

            assertEquals(List.of("malkkeum/db-20261126-033000.sql.gz.enc", "malkkeum/notes.txt"), f.objects.keySet().stream().sorted().toList(),
                    "the old backup is pruned, the foreign file kept");
            String put = f.first("put /bkt/malkkeum/db-20261126-033000.sql.gz.enc");
            assertTrue(put.contains("signedheaders=content-length;host;x-amz-content-sha256;x-amz-date,"), put);
            assertFalse(put.contains("if-none-match"), put);
            assertTrue(put.contains("x-amz-content-sha256: " + Codec.sha256Hex(f.objects.get("malkkeum/db-20261126-033000.sql.gz.enc").body())), put);

            Path got = dir.resolve("got.enc");
            S3.getFile(cfg, "malkkeum/db-20261126-033000.sql.gz.enc", got);
            ByteArrayOutputStream plain = new ByteArrayOutputStream();
            Mkb1.decrypt(Mkb1.fileKey(dataKey), new ByteArrayInputStream(Files.readAllBytes(got)), plain);
            assertArrayEquals(data, plain.toByteArray());
            assertEquals("provider_error", assertThrows(S3.Fail.class, () -> S3.getFile(cfg, "malkkeum/missing.enc", dir.resolve("m"))).code());

            assertEquals(2, S3.listObjects(cfg).size());
            S3.check(cfg);
            assertEquals(1, f.count("put /bkt/malkkeum/connection-test.txt"));
            assertEquals(1, f.count("delete /bkt/malkkeum/connection-test.txt"));
            assertFalse(f.objects.containsKey("malkkeum/connection-test.txt"));
            assertFalse(Files.exists(BackupCli.tempDir().resolve("malkkeum-" + ProcessHandle.current().pid() + ".enc")), "the sealed temp file is removed");
        }
    }
}
