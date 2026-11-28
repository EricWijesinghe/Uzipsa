package malkkeum.api.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import malkkeum.api.App;
import malkkeum.api.TestDb;
import malkkeum.api.core.Config;
import malkkeum.api.security.Auth;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * /v1/ws on the real Tomcat: an event sent the moment the client sees 101 still arrives (the subscription is taken
 * before the upgrade answer, as ws_handler does), and a drain closes every socket with 1012 "restarting" (realtime.rs::pump).
 */
class WsAppTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static ConfigurableApplicationContext ctx;
    private static JdbcClient db;
    private static Hub hub;
    private static String base;

    @BeforeAll
    static void boot() throws Exception {
        Optional<TestDb> t = TestDb.open("realtime");
        assumeTrue(t.isPresent(), "TEST_DATABASE_URL not set");
        db = t.get().db();
        Map<String, String> env = new HashMap<>(Map.of("JWT_SECRET", "jwt-secret-for-tests-0000000000000000", "DATA_KEY", "07".repeat(32)));
        env.put("DATABASE_URL", t.get().url());
        Config cfg = Config.from(env::get);
        SpringApplication app = new SpringApplication(App.class);
        app.setDefaultProperties(Map.of("server.port", "0", "server.address", "127.0.0.1"));
        app.addInitializers(c -> c.getBeanFactory().registerSingleton("config", cfg));
        ctx = app.run();
        hub = ctx.getBean(Hub.class);
        base = "ws://127.0.0.1:" + ctx.getEnvironment().getProperty("local.server.port");
    }

    @AfterAll
    static void stop() {
        if (ctx != null) ctx.close();
    }

    /** Collects text frames and the close frame. */
    static final class Client implements WebSocket.Listener {
        final BlockingQueue<String> texts = new LinkedBlockingQueue<>();
        final CompletableFuture<String> closed = new CompletableFuture<>();
        private final StringBuilder part = new StringBuilder();

        @Override
        public void onOpen(WebSocket ws) { ws.request(Long.MAX_VALUE); }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            part.append(data);
            if (last) {
                texts.add(part.toString());
                part.setLength(0);
            }
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
            closed.complete(code + " " + reason);
            return null;
        }
    }

    private static WebSocket open(UUID user, Client c) {
        // A live customer session: the socket's session check wants a signed-in device.
        Auth.OpaqueToken refresh = Auth.newRefreshToken();
        db.sql("INSERT INTO refresh_tokens (token_hash, subject, role, expires_at, family_id) VALUES (?, ?, 'customer', now() + interval '1 day', gen_random_uuid())").params(refresh.hash(), user).update();
        String ticket = (String) RealtimeTicket.issueTicket(db, new Auth.CallerEpoch(new Auth.Caller(user, Auth.Role.CUSTOMER), 0)).get("ticket");
        return HTTP.newWebSocketBuilder().buildAsync(URI.create(base + "/v1/ws?ticket=" + ticket), c).join();
    }

    @Test
    void anEventSentRightAfterTheUpgradeArrivesAndADrainClosesWith1012() throws Exception {
        UUID user = UUID.randomUUID();
        Client c = new Client();
        open(user, c);
        hub.send(Recipient.user(user), "chat.message", Map.of("n", 1));
        String got = c.texts.poll(10, TimeUnit.SECONDS);
        assertNotNull(got, "the event sent at once after 101");
        assertEquals("{\"type\":\"chat.message\",\"data\":{\"n\":1}}", got);
        hub.drain();
        assertEquals("1012 restarting", c.closed.get(10, TimeUnit.SECONDS));
    }
}
