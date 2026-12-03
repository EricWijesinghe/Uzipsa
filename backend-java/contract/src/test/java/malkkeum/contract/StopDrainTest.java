package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Stop/drain (03 §2.3, 00-plan.md §12.5): `docker stop` on a server with an open WebSocket, an HTTP request in flight
 * and a job pass in flight. Each image runs in its own network with its own Postgres. The request and the notification
 * outbox pass are held by table locks, released 2 s and 4 s after the stop. Expected on both, and compared Rust vs Java:
 * the socket closes 1012 before the held request is released (the hub drains first), the held request finishes 200, a
 * new request made during the drain (from inside the network, no Docker port proxy in between) is refused, the process
 * waits for the job pass, exits 0, and the stop takes < 10 s.
 *
 * <p>Env: STOP_IMAGES=rust=&lt;image&gt;,java=&lt;image&gt; (the only gate: skipped without it), CONTRACT_JWT_SECRET.
 */
class StopDrainTest {
    private static final Duration READY = Duration.ofSeconds(180);
    private static final long RELEASE_REQUEST_MS = 2_000;
    private static final long RELEASE_JOB_MS = 4_000;
    private static final long DOCKER_GRACE_MS = 10_000;
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();

    record Drain(int exit, long stopMs, int wsClose, int inflightStatus, String newRequest, boolean jobHeld, String logTail) {}

    @Test
    void sigtermDrainsAsRustDoes() throws Exception {
        String images = System.getenv("STOP_IMAGES");
        assumeTrue(images != null && !images.isBlank(), "set STOP_IMAGES=rust=<image>,java=<image>");
        Map<String, Drain> got = new LinkedHashMap<>();
        for (String pair : images.split(",")) {
            String[] kv = pair.split("=", 2);
            got.put(kv[0].strip(), run(kv[0].strip(), kv[1].strip()));
        }
        got.forEach((k, v) -> System.out.println("stop/drain " + k + ": " + v));
        for (var e : got.entrySet()) {
            Drain d = e.getValue();
            String who = e.getKey() + ": ";
            assertEquals(0, d.exit(), who + "exit code\n" + d.logTail());
            assertTrue(d.stopMs() < DOCKER_GRACE_MS, who + "docker stop took " + d.stopMs() + " ms");
            assertEquals(1012, d.wsClose(), who + "WebSocket close code before the held request was released (-1: still open)");
            assertEquals(200, d.inflightStatus(), who + "in-flight request");
            assertTrue(d.jobHeld(), who + "the outbox job pass never waited on its lock (no job in flight to test)");
            assertTrue(d.stopMs() >= RELEASE_JOB_MS, who + "exited " + d.stopMs() + " ms after the stop, before the job pass was released");
            assertEquals("refused", d.newRequest(), who + "new request during the drain");
        }
        if (got.containsKey("rust") && got.containsKey("java")) {
            Drain r = got.get("rust");
            Drain j = got.get("java");
            assertEquals(r.newRequest(), j.newRequest(), "new request during the drain");
            assertEquals(r.inflightStatus(), j.inflightStatus(), "in-flight request");
            assertEquals(r.exit(), j.exit(), "exit code");
        }
    }

    private static Drain run(String name, String image) throws Exception {
        String tag = "p9b-stop-" + name + "-" + Long.toHexString(System.nanoTime());
        String pg = tag + "-pg";
        String srv = tag + "-api";
        try {
            docker("network", "create", tag);
            docker("run", "-d", "--network", tag, "--name", pg, "-e", "POSTGRES_HOST_AUTH_METHOD=trust", "-p", "127.0.0.1::5432", "postgres:16-alpine");
            await(() -> dockerOk("exec", pg, "pg_isready", "-U", "postgres", "-h", "127.0.0.1"), "postgres ready");
            docker("exec", pg, "psql", "-U", "postgres", "-qc", "CREATE DATABASE api");
            String secret = System.getenv("CONTRACT_JWT_SECRET");
            // The production memory limit: the Java image sizes its heap from it (docker/Dockerfile).
            docker("run", "-d", "--network", tag, "--name", srv, "--memory", "512m", "-p", "127.0.0.1::8080",
                    "-e", "DATABASE_URL=postgres://postgres@" + pg + ":5432/api", "-e", "JWT_SECRET=" + secret,
                    "-e", "DATA_KEY=00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff", "-e", "RUST_LOG=info", "-e", "SETUP_CODE=STOPDRAIN1", image);
            String base = "http://" + docker("port", srv, "8080").lines().findFirst().orElseThrow().strip();
            await(() -> status(base + "/ready") == 200, name + " ready");
            String pgAddr = docker("port", pg, "5432").lines().findFirst().orElseThrow().strip();
            try (Connection setup = DriverManager.getConnection("jdbc:postgresql://" + pgAddr + "/api", "postgres", "");
                 Connection holdUsers = DriverManager.getConnection("jdbc:postgresql://" + pgAddr + "/api", "postgres", "");
                 Connection holdJob = DriverManager.getConnection("jdbc:postgresql://" + pgAddr + "/api", "postgres", "")) {
                UUID user = UUID.randomUUID();
                exec(setup, "INSERT INTO users (id, phone) VALUES ('" + user + "', '010" + (10_000_000 + (int) (Math.random() * 89_999_999)) + "')");
                // A socket opens only while its owner has a signed-in device (a live refresh token).
                exec(setup, "INSERT INTO refresh_tokens (token_hash, subject, role, expires_at, family_id) VALUES ('" + UUID.randomUUID()
                        + "', '" + user + "', 'customer', now() + interval '1 day', gen_random_uuid())");
                String token = Common.issueAccess(user, "customer", 0);
                Target t = Target.at(base);
                Ws ws = Ws.openAs(t, token);
                // The notification outbox job (a pass every 30 s on both servers) reads its table: its next pass waits here.
                holdJob.setAutoCommit(false);
                exec(holdJob, "LOCK TABLE notification_outbox IN ACCESS EXCLUSIVE MODE");
                boolean jobHeld = awaitQuiet(() -> waiting(setup, "notification_outbox") > 0, Duration.ofSeconds(40));
                holdUsers.setAutoCommit(false);
                exec(holdUsers, "LOCK TABLE users IN ACCESS EXCLUSIVE MODE");
                CompletableFuture<HttpResponse<String>> inflight = HTTP.sendAsync(HttpRequest.newBuilder(URI.create(base + "/v1/me"))
                        .header("authorization", "Bearer " + token).timeout(Duration.ofSeconds(40)).build(), HttpResponse.BodyHandlers.ofString());
                await(() -> waiting(setup, "users") > 0, "request waiting on the users lock");

                long t0 = System.nanoTime();
                Process stop = new ProcessBuilder("docker", "stop", "-t", "10", srv).redirectErrorStream(true).start();
                Thread.sleep(1_000);
                String fresh = newRequest(pg, srv);
                // The hub drains first: the socket must be closed before the held request is let go.
                int close;
                try {
                    close = ws.closed(Duration.ofMillis(Math.max(50, RELEASE_REQUEST_MS - (System.nanoTime() - t0) / 1_000_000 - 100))).code();
                } catch (RuntimeException e) {
                    close = -1;
                }
                sleepUntil(t0, RELEASE_REQUEST_MS);
                holdUsers.commit();
                int inflightStatus = inflight.get(30, TimeUnit.SECONDS).statusCode();
                sleepUntil(t0, RELEASE_JOB_MS);
                holdJob.commit();
                stop.waitFor(30, TimeUnit.SECONDS);
                long stopMs = (System.nanoTime() - t0) / 1_000_000;
                int exit = Integer.parseInt(docker("inspect", "-f", "{{.State.ExitCode}}", srv).strip());
                String logs = docker("logs", "--tail", "15", srv);
                return new Drain(exit, stopMs, close, inflightStatus, fresh, jobHeld, logs);
            }
        } finally {
            dockerOk("rm", "-f", srv, pg);
            dockerOk("network", "rm", tag);
        }
    }

    /** A new connection made from inside the network during the drain: "refused", "timeout", or the HTTP status line. */
    private static String newRequest(String from, String srv) throws IOException, InterruptedException {
        Process p = new ProcessBuilder("docker", "exec", from, "wget", "-S", "-q", "-O", "-", "-T", "3", "http://" + srv + ":8080/health")
                .redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor(10, TimeUnit.SECONDS);
        if (out.contains("refused")) return "refused";
        if (out.contains("timed out")) return "timeout";
        return out.lines().filter(l -> l.contains("HTTP/")).findFirst().orElse(out.strip()).strip();
    }

    private static long waiting(Connection c, String table) {
        try (Statement s = c.createStatement();
             var rs = s.executeQuery("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%" + table + "%'"
                     + " AND pid <> pg_backend_pid()")) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void exec(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static int status(String url) {
        try {
            return HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException e) {
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    private static void sleepUntil(long t0, long ms) throws InterruptedException {
        long left = ms - (System.nanoTime() - t0) / 1_000_000;
        if (left > 0) Thread.sleep(left);
    }

    interface Check { boolean ok() throws Exception; }

    private static void await(Check c, String what) throws Exception {
        if (!awaitQuiet(c, READY)) throw new IllegalStateException("timed out waiting for " + what);
    }

    private static boolean awaitQuiet(Check c, Duration wait) throws Exception {
        long until = System.nanoTime() + wait.toNanos();
        while (System.nanoTime() < until) {
            if (c.ok()) return true;
            Thread.sleep(250);
        }
        return false;
    }

    private static String docker(String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of("docker"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(120, TimeUnit.SECONDS) || p.exitValue() != 0) throw new IllegalStateException(String.join(" ", cmd) + ": " + out);
        return out;
    }

    private static boolean dockerOk(String... args) {
        try {
            docker(args);
            return true;
        } catch (IOException | IllegalStateException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
