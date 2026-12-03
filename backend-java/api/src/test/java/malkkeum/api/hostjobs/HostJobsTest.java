package malkkeum.api.hostjobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.UUID;
import malkkeum.api.core.RequestId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Ports of the host_jobs.rs and host_status.rs unit tests. */
class HostJobsTest {
    private static String err(String kind, String arg) {
        try {
            HostJobs.validate(kind, arg);
            return "ok";
        } catch (HostJobs.Invalid e) {
            return e.code();
        }
    }

    @Test
    void acceptsOnlyTheKindsAndArgsTheAgentRuns() {
        assertEquals("ok", err("backup-now", ""));
        assertEquals("ok", err("channel", "beta"));
        assertEquals("ok", err("restart", "all"));
        assertEquals("ok", err("schedule", "sun@23:59"));
        assertEquals("ok", err("schedule", "off"));
        assertEquals("ok", err("schedule", "daily@04:00"));
        assertEquals("unknown_job_kind", err("restart-service", ""));
        assertEquals("invalid_job_arg", err("channel", "nightly"));
        assertEquals("invalid_job_arg", err("update-skip", "x"));
    }

    @Test
    void scheduleRejectsBadDaysAndTimes() {
        for (String bad : new String[] {"mon@24:00", "mon@12:60", "mon@1:00", "mon@+1:00", "funday@04:00", "mon@04-00", "mon04:00", "daily@4:00", "daily@24:00", "daily", "everyday@04:00"}) {
            assertEquals("invalid_job_arg", err("schedule", bad), bad);
        }
    }

    @Test
    void domainKindsTakeADomainLikeTheAgent() {
        for (String good : new String[] {"myshop.co.kr", "a-b.example.com", "shop.xn--3e0b707e", "x1.io"}) {
            assertEquals("ok", err("domain-check", good), good);
            assertEquals("ok", err("domain-set", good), good);
        }
        String longLabel = "a".repeat(64) + ".co.kr";
        for (String bad : new String[] {"", "localhost", "1.2.3.4", "a..b", "x.local", "MyShop.co.kr", "-a.com", "a-.com", "a.com;id", "a.c", longLabel}) {
            assertEquals("invalid_job_arg", err("domain-set", bad), bad);
        }
    }

    @Test
    void workHostAndSplitKindsTakeTheAgentsArgs() {
        assertEquals("ok", err("workhost-set", "work.myshop.co.kr"));
        assertEquals("ok", err("workhost-set", "off"));
        for (String bad : new String[] {"", "localhost", "Work.shop.kr", "a.com;id", "on"}) assertEquals("invalid_job_arg", err("workhost-set", bad), bad);
        for (String good : new String[] {"off", "console", "all"}) assertEquals("ok", err("edge-split", good), good);
        for (String bad : new String[] {"", "on", "ALL", "console all"}) assertEquals("invalid_job_arg", err("edge-split", bad), bad);
        assertTrue(HostJobs.Kind.WORKHOST_SET.needsOwner() && HostJobs.Kind.EDGE_SPLIT.needsOwner(), "owner with step-up");
        assertEquals("ok", err("devhost-set", "dev.myshop.co.kr"));
        assertEquals("ok", err("devhost-set", "off"));
        for (String bad : new String[] {"", "localhost", "Dev.shop.kr", "a.com;id", "dev.shop.kr 100.64.0.0/10"}) assertEquals("invalid_job_arg", err("devhost-set", bad), bad);
        assertTrue(HostJobs.Kind.DEVHOST_SET.needsOwner(), "developer with step-up");
    }

    @Test
    void heartbeatTakesOffOrAnHttpsUrl() {
        assertEquals("ok", err("heartbeat", "off"));
        assertEquals("ok", err("heartbeat", "https://hc-ping.com/1f2e-aaaa"));
        assertEquals("ok", err("heartbeat", "https://x.io:8443/a?b"));
        for (String bad : new String[] {"", "https://x.io:8443/a?b=1", "http://hc-ping.com/x", "https://x.io/a?b=1&c=2", "https://x.io/$(id)", "https://",
            "https://x.io:123456/", "https://x .io"}) {
            assertEquals("invalid_job_arg", err("heartbeat", bad), bad);
        }
    }

    @Test
    void ownerKindsAndTheRemovedApprovalEnrolment() {
        assertEquals("unknown_job_kind", err("host-approval-enroll", ""));
        assertFalse(HostJobs.Kind.DOMAIN_CHECK.needsOwner());
        assertTrue(HostJobs.Kind.DOMAIN_SET.needsOwner() && HostJobs.Kind.HEARTBEAT.needsOwner() && HostJobs.Kind.ROLLBACK.needsOwner());
    }

    @Test
    void rollbackTakesNoArgAndTheKeyCopyTakesAHexPassphraseKeptOutOfTheDatabase() {
        assertEquals("ok", err("rollback", ""));
        assertEquals("invalid_job_arg", err("rollback", "v1.5.0"));
        String pass = HexFormat.of().formatHex("correct horse battery".getBytes(StandardCharsets.UTF_8));
        assertEquals("ok", err("keys-backup", pass));
        assertTrue(HostJobs.Kind.KEYS_BACKUP.needsOwner() && HostJobs.Kind.KEYS_BACKUP.secretArg());
        for (String bad : new String[] {"", HexFormat.of().formatHex("elevenchars".getBytes(StandardCharsets.UTF_8)), pass.toUpperCase(), pass + "a",
            "zz".repeat(12), "ab".repeat(257)}) {
            assertEquals("invalid_job_arg", err("keys-backup", bad), bad);
        }
        assertEquals("unknown_job_kind", err("keys-confirm", ""), "only the server queues the confirmation");
        assertEquals("keys-confirm", HostJobs.Kind.KEYS_CONFIRM.wire());
    }

    @Test
    void importTakesASourceOrStopAndNeedsTheOwner() {
        for (String ok : new String[] {"brain", "cleanus", "counselor", "stop"}) assertEquals("ok", err("import", ok), ok);
        for (String bad : new String[] {"", "erp", "brain;rm", "BRAIN"}) assertEquals("invalid_job_arg", err("import", bad), bad);
        assertTrue(HostJobs.Kind.IMPORT.needsOwner());
    }

    @Test
    void jobFileHasTheAgentFormat() {
        UUID id = RequestId.uuidV7();
        String body = HostJobs.jobFile(id, new HostJobs.JobSpec(HostJobs.Kind.CHANNEL, "stable"), "0123456789abcdef0123456789abcdef");
        assertEquals("id=" + id + "\nkind=channel\narg=stable\ntoken=0123456789abcdef0123456789abcdef\n", body);
        assertFalse(HostJobs.jobFile(id, new HostJobs.JobSpec(HostJobs.Kind.BACKUP_NOW, ""), "0123456789abcdef0123456789abcdef").contains("arg="));
    }

    @Test
    void progressTokenIs32LowercaseHex() {
        String t = HostJobs.newProgressToken();
        assertEquals(32, t.length());
        assertTrue(t.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')));
    }

    @Test
    void knownStateAndStepPassThrough() {
        assertEquals(new HostJobs.HostStatus("running", "백업 중"), HostJobs.parseStatus("{\"id\":\"x\",\"state\":\"running\",\"step\":\"백업 중\"}"));
    }

    @Test
    void unknownOrBrokenStateIsUnknown() {
        assertEquals("unknown", HostJobs.parseStatus("{\"state\":\"hacked\"}").state());
        assertEquals("unknown", HostJobs.parseStatus("not json").state());
        assertEquals("unknown", HostJobs.parseStatus("{\"step\":\"no state\"}").state());
    }

    @Test
    void oversizedStepIsCapped() {
        String step = HostJobs.parseStatus("{\"state\":\"ok\",\"step\":\"" + "가".repeat(10_000) + "\"}").step();
        assertEquals(4096, step.codePointCount(0, step.length()));
    }

    @Test
    void statusFilesReadAsUtf8OrUnknown(@TempDir Path dir) throws Exception {
        UUID id = RequestId.uuidV7();
        assertEquals(null, HostJobs.readStatus(dir, id), "no file");
        Files.createDirectories(dir.resolve("status"));
        Files.write(dir.resolve("status").resolve(id + ".json"), new byte[] {'{', (byte) 0xff, '}'});
        assertEquals("unknown", HostJobs.readStatus(dir, id).state(), "not UTF-8");
        Files.writeString(dir.resolve("status").resolve(id + ".json"), "{\"state\":\"failed\"}");
        assertEquals(new HostJobs.HostStatus("failed", null), HostJobs.readStatus(dir, id));
    }
}
