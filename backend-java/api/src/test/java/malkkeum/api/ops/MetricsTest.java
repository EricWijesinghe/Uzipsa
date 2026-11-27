package malkkeum.api.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import malkkeum.api.jobs.JobMetrics;
import org.junit.jupiter.api.Test;

/** rust: metrics.rs tests, plus the number format and the build's release version. */
class MetricsTest {
    private static final String TOKEN = "s3cret-token-0123456789-0123456789";

    @Test
    void tokenOrLoopbackGuardsTheScrape() {
        assertTrue(Metrics.allowed(Optional.empty(), "127.0.0.1", null));
        assertTrue(Metrics.allowed(Optional.empty(), "0:0:0:0:0:0:0:1", null));
        assertFalse(Metrics.allowed(Optional.empty(), "10.0.0.5", null), "no token: remote peers refused");
        assertFalse(Metrics.allowed(Optional.empty(), "localhost", null), "a name is not a loopback peer");
        assertFalse(Metrics.allowed(Optional.of(TOKEN), "127.0.0.1", null), "token wins over loopback");
        assertTrue(Metrics.allowed(Optional.of(TOKEN), "10.0.0.5", "Bearer " + TOKEN));
        assertFalse(Metrics.allowed(Optional.of(TOKEN), "10.0.0.5", "Bearer wrong"));
    }

    @Test
    void histogramIsCumulativeAndLabelsAreEscaped() {
        JobMetrics.jobPass("unit_test_job", false);
        Metrics.record("GET", "/v1/unit/{id}", 200, 0.003);
        Metrics.record("GET", "/v1/unit/{id}", 200, 0.02);
        Metrics.record("GET", "/v1/unit/{id}", 200, 60);
        String text = Metrics.render(new Metrics.Snapshot(2, 1, 3L, true, "t", 9));
        assertTrue(text.contains("malkkeum_payouts_pending 3\n"), text);
        assertTrue(text.contains("malkkeum_job_errors_total{job=\"unit_test_job\"} 1\n"));
        String labels = "method=\"GET\",route=\"/v1/unit/{id}\",status=\"200\"";
        assertTrue(text.contains("malkkeum_http_request_duration_seconds_bucket{" + labels + ",le=\"0.005\"} 1\n"));
        assertTrue(text.contains("malkkeum_http_request_duration_seconds_bucket{" + labels + ",le=\"0.025\"} 2\n"));
        assertTrue(text.contains("malkkeum_http_request_duration_seconds_bucket{" + labels + ",le=\"10\"} 2\n"), "le=10, not 10.0");
        assertTrue(text.contains("malkkeum_http_request_duration_seconds_bucket{" + labels + ",le=\"+Inf\"} 3\n"));
        assertTrue(text.contains("malkkeum_http_requests_total{" + labels + "} 3\n"));
        assertFalse(Metrics.render(new Metrics.Snapshot(0, 0, null, false, "t", 0)).contains("malkkeum_payouts_pending"), "unreadable: gauge left out");
        assertEquals("a\\\"b\\\\c", Metrics.escape("a\"b\\c"));
    }

    @Test
    void numbersPrintAsRustDisplaysAnF64() {
        assertEquals("0", Metrics.num(0.0));
        assertEquals("1", Metrics.num(1.0));
        assertEquals("2.5", Metrics.num(2.5));
        assertEquals("0.005", Metrics.num(0.005));
        assertEquals("0.0001", Metrics.num(0.0001));
        assertEquals("1764300000.123", Metrics.num(1764300000.123));
    }

    /** rust: ops.rs reports env!("CARGO_PKG_VERSION"); the build stamps the Rust workspace version it was made from. */
    @Test
    void opsStatusReportsTheRustWorkspaceVersion() throws Exception {
        String cargo = System.getProperty("cargo.toml");
        Matcher m = Pattern.compile("(?ms)\\[workspace\\.package\\].*?^version\\s*=\\s*\"([^\"]+)\"").matcher(Files.readString(Path.of(cargo)));
        assertTrue(m.find(), "no workspace version in " + cargo);
        assertEquals(m.group(1), OpsStatus.PKG_VERSION);
        assertFalse(OpsStatus.PKG_VERSION.equals("dev"));
    }
}
