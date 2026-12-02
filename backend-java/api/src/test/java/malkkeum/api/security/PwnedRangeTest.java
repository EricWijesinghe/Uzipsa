package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** M10.3 range lookup against a local stand-in: hit, miss, padding rows, errors and a slow answer (fail-open). */
class PwnedRangeTest {
    /** The SHA-1 of the probe word, split after five characters (the part that leaves). */
    private static final String PREFIX = "5BAA6";
    private static final String SUFFIX = "1E4C9B93F3F0682250B6CF8331B7EE68FD8";
    private HttpServer server;
    private final List<String> seen = new ArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    /** A range stand-in answering (status, body, delay ms) per request path; records the path and the padding header. */
    private PwnedRange fake(Function<String, Object[]> answer) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String path = ex.getRequestURI().getRawPath();
            synchronized (seen) {
                seen.add(path + " padding=" + ex.getRequestHeaders().getFirst("Add-Padding") + " body=" + ex.getRequestBody().readAllBytes().length);
            }
            Object[] a = answer.apply(path);
            try {
                Thread.sleep((Integer) a[2]);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] out = ((String) a[1]).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders((Integer) a[0], out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
        return new PwnedRange().withBase("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    private static Object[] ok(String body) { return new Object[] {200, body, 0}; }

    @Test
    void hashIsUpperHexSha1() {
        assertEquals(PREFIX + SUFFIX, PwnedRange.sha1Hex("password"));
    }

    @Test
    void aListedSuffixIsAHitAndOnlyThePrefixLeaves() throws Exception {
        PwnedRange r = fake(p -> ok("0018A45C4D1DEF81644B54AB7F969B88D65:1\r\n" + SUFFIX + ":10434004\r\n"));
        assertEquals(PwnedRange.Result.HIT, r.check("password"));
        assertEquals(List.of("/range/" + PREFIX + " padding=true body=0"), seen);
    }

    @Test
    void anUnlistedSuffixIsAMiss() throws Exception {
        PwnedRange r = fake(p -> ok("0018A45C4D1DEF81644B54AB7F969B88D65:1\r\n"));
        assertEquals(PwnedRange.Result.MISS, r.check("password"));
    }

    @Test
    void aPaddingRowWithCountZeroIsNotAHit() throws Exception {
        PwnedRange r = fake(p -> ok(SUFFIX + ":0\r\nFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF:0\r\n"));
        assertEquals(PwnedRange.Result.MISS, r.check("password"));
    }

    @Test
    void anErrorStatusIsUnknown() throws Exception {
        PwnedRange r = fake(p -> new Object[] {503, "busy", 0});
        assertEquals(PwnedRange.Result.UNKNOWN, r.check("password"));
    }

    @Test
    void aSlowServiceFailsOpenWithinTheTimeout() throws Exception {
        PwnedRange r = fake(p -> new Object[] {200, SUFFIX + ":5\r\n", 5_000});
        long t0 = System.nanoTime();
        assertEquals(PwnedRange.Result.UNKNOWN, r.check("password"));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 3_000, "took " + ms + " ms");
    }

    @Test
    void anUnreachableServiceIsUnknown() {
        assertEquals(PwnedRange.Result.UNKNOWN, new PwnedRange().withBase("http://127.0.0.1:9").check("password"));
    }

    @Test
    void listedParsesLeniently() {
        assertTrue(PwnedRange.listed("abc:3\n", "ABC"), "case-insensitive suffix");
        assertFalse(PwnedRange.listed("ABC:x\n", "ABC"), "unreadable count");
        assertFalse(PwnedRange.listed("garbage\n", "ABC"));
    }
}
