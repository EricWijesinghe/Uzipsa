package malkkeum.api.realtime;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.websocket.Extension;
import jakarta.websocket.server.ServerContainer;
import jakarta.websocket.server.ServerEndpointConfig;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Query;
import malkkeum.api.security.Auth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@code GET /v1/ws?ticket=<t>} (or the deprecated {@code ?token=<access jwt>}): the live-event socket. The checks run in
 * the order of the axum handler: the query, then the WebSocketUpgrade extractor's header checks (each a plain-text
 * rejection the envelope turns into its framework code), then the credential (401 envelope). rust: realtime.rs::ws_handler,
 * realtime_ticket.rs::authenticate_socket, axum 0.8.9 extract/ws.rs.
 */
@RestController
public class WsRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(WsRoutes.class);
    private static final String CONTAINER_ATTR = "jakarta.websocket.server.ServerContainer";
    private static final int UPGRADE_REQUIRED = 426;

    private final JdbcClient db;
    private final Config cfg;
    private final Hub hub;

    public WsRoutes(JdbcClient db, Config cfg, Hub hub) {
        this.db = db;
        this.cfg = cfg;
        this.hub = hub;
    }

    @GetMapping("/v1/ws")
    public void ws(HttpServletRequest req, HttpServletResponse res) throws Exception {
        Query q = Query.parse(req.getQueryString());
        Optional<String> ticket = q.opt("ticket");
        Optional<String> token = q.opt("token");
        checkUpgrade(req);
        Auth.CallerEpoch who = authenticate(ticket, token);
        ServerContainer container = (ServerContainer) req.getServletContext().getAttribute(CONTAINER_ATTR);
        if (container == null) throw new ResponseStatusException(org.springframework.http.HttpStatusCode.valueOf(UPGRADE_REQUIRED));
        Socket socket = new Socket(new Socket.Live(who, db, hub));
        ServerEndpointConfig sec = ServerEndpointConfig.Builder.create(Socket.class, "/v1/ws").configurator(new ServerEndpointConfig.Configurator() {
            // tungstenite has no permessage-deflate: no extension is ever negotiated.
            @Override
            public List<Extension> getNegotiatedExtensions(List<Extension> installed, List<Extension> requested) { return List.of(); }

            @Override
            public <T> T getEndpointInstance(Class<T> clazz) { return clazz.cast(socket); }
        }).build();
        try {
            container.upgradeHttpToWebSocket(req, res, sec, Map.of());
        } catch (Exception | Error e) {
            socket.release();
            throw e;
        }
    }

    /** axum's WebSocketUpgrade checks for HTTP/1.x, in its order. */
    static void checkUpgrade(HttpServletRequest req) {
        if (!req.getMethod().equals("GET")) throw new ResponseStatusException(org.springframework.http.HttpStatus.METHOD_NOT_ALLOWED);
        String connection = req.getHeader("connection");
        if (connection == null || !connection.toLowerCase(Locale.ROOT).contains("upgrade")) throw bad();
        if (!"websocket".equalsIgnoreCase(req.getHeader("upgrade"))) throw bad();
        if (req.getHeader("sec-websocket-key") == null) throw bad();
        if (!"13".equalsIgnoreCase(req.getHeader("sec-websocket-version"))) throw bad();
    }

    private static ResponseStatusException bad() { return new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST); }

    /** Identity of a socket opening and its session epoch, from its ticket (or, deprecated, its access token). */
    Auth.CallerEpoch authenticate(Optional<String> ticket, Optional<String> token) {
        if (ticket.isPresent()) return RealtimeTicket.redeem(db, ticket.get());
        String t = token.orElseThrow(ApiError::unauthorized);
        LOG.warn("realtime socket opened with the deprecated ?token= form; clients should send ?ticket=");
        // The epoch the token was checked at, not a second read: a sign-out landing in between must still end it.
        return Auth.verifyAccessLiveEpoch(db, Auth.jwtKeys(cfg), t);
    }
}
