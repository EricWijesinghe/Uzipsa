package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/host_jobs.rs — owner step-up and admin role on owner kinds, one job file per accepted request (double
 * clicks included), refused arguments write nothing, status files come back capped and known only, and the key copy.
 * CONTRACT_HOST_JOBS_DIR is the server's HOST_JOBS_DIR; each test empties its inbox, status and out folders.
 */
class HostJobsContractTest extends OpsConsoleSuite {
    private static final String KEY = "0f6c2d9e-7a51-4c3b-9d2e-5b8a1c4e7f10";
    private static final String JOBS = "/v1/admin/host/jobs";
    private Path dir;

    @BeforeEach
    void freshDir() throws IOException {
        String d = env("CONTRACT_HOST_JOBS_DIR");
        assumeTrue(d != null, "CONTRACT_HOST_JOBS_DIR not set");
        dir = Path.of(d);
        for (String sub : List.of("inbox", "status", "out")) {
            Path p = dir.resolve(sub);
            if (Files.isDirectory(p)) try (Stream<Path> s = Files.list(p)) {
                for (Path f : s.toList()) Files.delete(f);
            }
            Files.createDirectories(p);
        }
    }

    private List<Path> jobFiles() {
        try (Stream<Path> s = Files.list(dir.resolve("inbox"))) {
            return s.toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path p) {
        try {
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void write(Path p, String text) {
        try {
            Files.writeString(p, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private JsonNode queue(String token, Map<String, Object> body) {
        Common.Res r = send("POST", JOBS, token, stepupOf(token), UUID.randomUUID().toString(), body);
        assertEquals(202, r.status(), r.toString());
        return r.body();
    }

    @Test
    void ownerKindsNeedAnAdminAndAStepUp() {
        String admin = owner();
        String consultant = staff("staff_consultant");
        Map<String, Object> body = Map.of("kind", "backup-now");
        assertEquals(403, send("POST", JOBS, consultant, stepupOf(consultant), KEY, body).status(), "consultant");
        assertEquals(403, send("POST", JOBS, admin, null, KEY, body).status(), "owner kind without a step-up");
        assertEquals(403, send("POST", JOBS, admin, "000000", KEY, body).status(), "an old-style code is no step-up");
        assertTrue(jobFiles().isEmpty(), "refused requests write nothing");
    }

    @Test
    void acceptedJobWritesOneFileAndADoubleClickQueuesOnce() {
        String admin = owner();
        Map<String, Object> body = Map.of("kind", "channel", "arg", "beta");
        Common.Res first = send("POST", JOBS, admin, stepupOf(admin), KEY, body);
        assertEquals(202, first.status(), first.toString());
        Common.Res second = send("POST", JOBS, admin, stepupOf(admin), KEY, body);
        assertEquals(202, second.status());
        assertEquals(first.str("id"), second.str("id"), "same key replays the same job");
        List<Path> files = jobFiles();
        assertEquals(1, files.size(), "one job file");
        String id = first.str("id");
        assertEquals(id + ".job", files.get(0).getFileName().toString());
        String text = read(files.get(0));
        assertTrue(text.startsWith("id=" + id + "\nkind=channel\narg=beta\ntoken="), text);
        // The whole file, byte for byte as the agent reads it: the progress token is 32 lowercase hex, LF line ends.
        String token = first.str("progress_token");
        assertTrue(token.matches("[0-9a-f]{32}"), token);
        assertEquals("id=" + id + "\nkind=channel\narg=beta\ntoken=" + token + "\n", text);
        assertEquals("queued", first.str("state"));
    }

    @Test
    void refusedArgumentsWriteNothing() {
        String admin = owner();
        for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of("kind", "restart-service"), Map.of("kind", "channel", "arg", "nightly"),
                Map.of("kind", "schedule", "arg", "mon@25:00"), Map.of("kind", "update-skip", "arg", "now"))) {
            assertEquals(400, send("POST", JOBS, admin, stepupOf(admin), UUID.randomUUID().toString(), bad).status(), bad.toString());
        }
        assertTrue(jobFiles().isEmpty());
    }

    @Test
    void requestWithoutIdempotencyKeyIsRefused() {
        String admin = owner();
        Common.Res r = send("POST", JOBS, admin, stepupOf(admin), null, Map.of("kind", "backup-now"));
        assertEquals(400, r.status(), r.toString());
        assertTrue(jobFiles().isEmpty(), "a keyless request writes nothing");
    }

    @Test
    void missingInboxRefusesAndTheStepUpStillWorksAfter() throws IOException {
        String admin = owner();
        String code = stepupOf(admin);
        Map<String, Object> body = Map.of("kind", "channel", "arg", "beta");
        Files.delete(dir.resolve("inbox"));
        assertEquals(503, send("POST", JOBS, admin, code, KEY, body).status(), "no inbox");
        Files.createDirectories(dir.resolve("inbox"));
        assertEquals(202, send("POST", JOBS, admin, code, KEY, body).status(), "the same step-up still works once the inbox is back");
        assertEquals(1, jobFiles().size());
    }

    @Test
    void ownerJobTextsTheOwnerWithTheJobName() {
        String admin = owner();
        Common.exec("UPDATE staff SET phone = '01012345678' WHERE is_owner");
        assertEquals(202, send("POST", JOBS, admin, stepupOf(admin), KEY, Map.of("kind", "restart", "arg", "all")).status());
        List<List<Object>> texts = Common.rows("SELECT body FROM notification_outbox WHERE kind = 'host_job.enqueue' AND phone = '01012345678'");
        assertEquals(1, texts.size(), "one text to the owner");
        assertTrue(((String) texts.get(0).get(0)).contains("서버 재시작"), texts.toString());
    }

    @Test
    void jobWithNoStatusPastTheWindowReadsUnknown() {
        String admin = owner();
        Common.Res created = send("POST", JOBS, admin, stepupOf(admin), KEY, Map.of("kind", "backup-now"));
        assertEquals(202, created.status());
        String id = created.str("id");
        Common.exec("UPDATE host_jobs SET created_at = now() - interval '1 hour' WHERE id = $1::uuid", id);
        assertEquals("unknown", send("GET", JOBS + "/" + id, admin, null, null, null).str("state"));
    }

    @Test
    void statusIsReadBackCappedAndKnownOnly() {
        String admin = owner();
        Common.Res created = send("POST", JOBS, admin, stepupOf(admin), KEY, Map.of("kind", "backup-now"));
        assertEquals(202, created.status());
        String id = created.str("id");
        write(dir.resolve("status").resolve(id + ".json"), "{\"state\":\"running\",\"step\":\"" + "가".repeat(9_000) + "\"}");
        Common.Res detail = send("GET", JOBS + "/" + id, admin, null, null, null);
        assertEquals(200, detail.status());
        assertEquals("running", detail.str("state"));
        assertEquals(4096, detail.str("step").codePointCount(0, detail.str("step").length()));
        write(dir.resolve("status").resolve(id + ".json"), "{\"state\":\"owned\"}");
        assertEquals("unknown", send("GET", JOBS, admin, null, null, null).body().path("jobs").path(0).path("state").asString(null));
    }

    @Test
    void unknownJobIdIsNotFound() {
        assertEquals(404, send("GET", JOBS + "/" + UUID.randomUUID(), owner(), null, null, null).status());
    }

    @Test
    void domainCheckIsTheDevelopersAndCarriesTheDomain() {
        String other = staff("staff_admin");
        assertEquals(403, send("POST", JOBS, other, stepupOf(other), KEY, Map.of("kind", "domain-check", "arg", "new.co.kr")).status(),
                "an admin reads the server status, never queues a server job");
        assertTrue(jobFiles().isEmpty());
        String admin = owner();
        Common.Res job = send("POST", JOBS, admin, stepupOf(admin), KEY, Map.of("kind", "domain-check", "arg", "new.co.kr"));
        assertEquals(202, job.status(), job.toString());
        String text = read(jobFiles().get(0));
        assertTrue(text.contains("\nkind=domain-check\narg=new.co.kr\ntoken="), text);
        assertEquals(400, send("POST", JOBS, admin, null, UUID.randomUUID().toString(), Map.of("kind", "domain-check", "arg", "localhost")).status());
    }

    @Test
    void theServerApprovalCodeJobIsGone() {
        String admin = owner();
        Common.Res b = send("POST", JOBS, admin, stepupOf(admin), KEY, Map.of("kind", "host-approval-enroll"));
        assertEquals("400 unknown_job_kind", b.status() + " " + b.code(), b.toString());
        assertTrue(jobFiles().isEmpty());
    }

    @Test
    void outputIsCappedAndAnyAdminReadsADnsCheck() {
        String admin = owner();
        String other = staff("staff_admin");
        JsonNode check = queue(admin, Map.of("kind", "domain-check", "arg", "new.co.kr"));
        String uri = JOBS + "/" + check.get("id").asString() + "/output";
        assertEquals(404, send("GET", uri, other, null, null, null).status(), "not written yet, or pruned");
        write(dir.resolve("out").resolve(check.get("progress_token").asString()), "x".repeat(70 * 1024));
        Common.Res out = send("GET", uri, other, null, null, null);
        assertEquals(200, out.status(), "any admin reads a DNS check");
        assertEquals(64 * 1024, out.str("text").length());
    }

    @Test
    void rollbackIsAnOwnerJob() {
        String admin = owner();
        String other = staff("staff_admin");
        assertEquals(403, send("POST", JOBS, other, stepupOf(other), KEY, Map.of("kind", "rollback")).status(), "an admin who is not the owner");
        queue(admin, Map.of("kind", "rollback"));
        String text = read(jobFiles().get(0));
        assertTrue(text.contains("\nkind=rollback\ntoken="), text);
    }

    @Test
    void keyCopyPassphraseStaysOutOfTheDatabaseAndTheCopyIsTakenOnceThenKeptOnTheOwnersWord() {
        String admin = owner();
        String other = staff("staff_admin");
        String pass = HexFormat.of().formatHex("correct horse battery".getBytes(StandardCharsets.UTF_8));
        JsonNode job = queue(admin, Map.of("kind", "keys-backup", "arg", pass));
        assertEquals("", job.path("arg").asString(null), "the response does not echo the passphrase");
        String id = job.get("id").asString();
        String file = read(jobFiles().get(0));
        assertTrue(file.contains("\nkind=keys-backup\narg=" + pass + "\ntoken="), file);
        assertEquals("", Common.one("SELECT arg FROM host_jobs WHERE id = $1::uuid", id));
        assertEquals(0L, Common.count("SELECT count(*) FROM audit_log WHERE data::text LIKE '%' || $1 || '%'", pass), "the audit entry has no passphrase");
        // The replay record keeps only a keyed hash of the request: a plain SHA-256 of it could be guessed offline.
        String plain = Common.sha256Hex(Common.json(Map.of("kind", "keys-backup", "arg", pass)));
        assertEquals(1L, Common.count("SELECT count(*) FROM idempotency_keys WHERE scope LIKE '%/host/jobs'"));
        assertEquals(0L, Common.count("SELECT count(*) FROM idempotency_keys WHERE scope LIKE '%/host/jobs' AND request_hash = $1", plain),
                "one replay record, without a plain hash of the passphrase");

        String uri = JOBS + "/" + id + "/output";
        String kept = JOBS + "/" + id + "/kept";
        assertEquals(404, send("GET", uri, admin, null, null, null).status(), "not sealed yet");
        assertEquals(409, send("POST", kept, admin, stepupOf(admin), null, null).status(), "nothing downloaded yet, nothing to keep");
        write(dir.resolve("out").resolve(job.get("progress_token").asString()), "U2FsdGVkX18=");
        assertEquals(403, send("GET", uri, other, null, null, null).status(), "another admin");
        Common.Res noStep = send("GET", uri, admin, null, null, null);
        assertEquals("403 stepup_required", noStep.status() + " " + noStep.code(), "the developer steps up for the key copy");
        Common.Res out = send("GET", uri, admin, stepupOf(admin), null, null);
        assertEquals(200, out.status());
        assertEquals("U2FsdGVkX18=", out.str("text"));
        assertEquals(409, send("GET", uri, admin, stepupOf(admin), null, null).status(), "one download only");

        assertTrue(confirms().isEmpty(), "a download alone records nothing: the browser may not have saved it");
        assertEquals(403, send("POST", kept, other, stepupOf(other), null, null).status(), "another admin cannot say it is kept");
        assertEquals(403, send("POST", kept, admin, null, null, null).status(), "the developer steps up to say it is kept");
        assertEquals(202, send("POST", kept, admin, stepupOf(admin), null, null).status());
        assertEquals(409, send("POST", kept, admin, stepupOf(admin), null, null).status(), "recorded once");
        List<String> c = confirms();
        assertEquals(1, c.size(), "the owner's word queues the confirmation once");
        assertFalse(c.get(0).contains("arg="), c.get(0));
        assertEquals(400, send("POST", JOBS, admin, stepupOf(admin), UUID.randomUUID().toString(), Map.of("kind", "keys-confirm")).status(),
                "a client cannot queue the confirmation");
    }

    private List<String> confirms() {
        return jobFiles().stream().map(HostJobsContractTest::read).filter(t -> t.contains("\nkind=keys-confirm\n")).toList();
    }
}
