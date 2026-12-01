package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Integrations.Section;
import malkkeum.api.integrations.Telephony;
import malkkeum.api.routes.CallSignals.Source;
import malkkeum.api.security.Codec;
import malkkeum.api.security.Features;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Ip;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The call desk webhooks (M4.1, behind feature.call_desk): Delphicom 050 CDRs, LG U+ Centrex ring callbacks and CLEANUS
 * order events. Fail-closed, in this order: switch off 404; the vendor card not saved (or unreadable) 503; a sender
 * not on the card's list, a wrong token or signature, or a stale CLEANUS time 401. A refused request stores nothing.
 * The vendors' specs name no method, so Delphicom and Centrex are taken as GET or POST, query or form or JSON.
 */
@RestController
public class CallWebhookRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(CallWebhookRoutes.class);
    /** The Delphicom CDR URL and each keyphone's Centrex callback carry their token as this parameter. */
    static final String TOKEN_PARAM = "t";
    private static final int PARAM_MAX = 200;

    private final JdbcClient db;
    private final Config cfg;
    private final Guard guard;
    private final CallSignals signals;

    public CallWebhookRoutes(JdbcClient db, Config cfg, Guard guard, CallSignals signals) {
        this.db = db;
        this.cfg = cfg;
        this.guard = guard;
        this.signals = signals;
    }

    @GetMapping("/v1/webhooks/delphicom/call-start")
    public ResponseEntity<byte[]> callStartGet(HttpServletRequest req) { return delphicom(req, Source.DELPHICOM_START); }

    @PostMapping("/v1/webhooks/delphicom/call-start")
    public ResponseEntity<byte[]> callStartPost(HttpServletRequest req) { return delphicom(req, Source.DELPHICOM_START); }

    @GetMapping("/v1/webhooks/delphicom/call-end")
    public ResponseEntity<byte[]> callEndGet(HttpServletRequest req) { return delphicom(req, Source.DELPHICOM_END); }

    @PostMapping("/v1/webhooks/delphicom/call-end")
    public ResponseEntity<byte[]> callEndPost(HttpServletRequest req) { return delphicom(req, Source.DELPHICOM_END); }

    /** Centrex registers a callback path only when it ends in a file extension (spec 13.3). */
    @GetMapping("/v1/webhooks/centrex/ring.html")
    public ResponseEntity<byte[]> ringGet(HttpServletRequest req) { return centrex(req); }

    @PostMapping("/v1/webhooks/centrex/ring.html")
    public ResponseEntity<byte[]> ringPost(HttpServletRequest req) { return centrex(req); }

    private void requireOn() {
        if (!Features.on(db, Features.CALL_DESK)) throw ApiError.notFound();
    }

    /** The card's keys and the sender check; 503 without a usable card, 401 for a sender not on its list. */
    private Integrations.CallDeskKeys admit(Section section, Ip from) {
        Map<String, Object> saved = Integrations.loadSection(db, cfg.dataKey(), section);
        Integrations.CallDeskKeys keys;
        try {
            if (saved.isEmpty()) throw new IllegalStateException();
            keys = Integrations.callDeskKeys(section, saved);
        } catch (IllegalStateException | Integrations.Invalid e) {
            LOG.warn("call desk webhook refused: no usable {} card", section.code());
            throw ApiError.unavailable("provider_not_configured");
        }
        if (!keys.allowedIps().isEmpty() && !keys.allowedIps().contains(from)) {
            LOG.warn("call desk webhook refused: sender not allowed card={}", section.code());
            throw ApiError.unauthorized();
        }
        return keys;
    }

    private ResponseEntity<byte[]> delphicom(HttpServletRequest req, Source source) {
        requireOn();
        Ip from = guard.ip(req).toCanonical();
        Integrations.CallDeskKeys keys = admit(Section.DELPHICOM, from);
        Map<String, String> p = params(req);
        String token = p.remove(TOKEN_PARAM);
        if (token == null || !Codec.ctEq(Codec.utf8(token), Codec.utf8(keys.secret()))) {
            LOG.warn("delphicom webhook refused: bad token");
            throw ApiError.unauthorized();
        }
        boolean start = source == Source.DELPHICOM_START;
        Optional<?> signal = start ? Telephony.callStart(p) : Telephony.callEnd(p);
        if (signal.isEmpty()) {
            signals.rejected(source, p, from.toString(), null, start ? "missing callid or vn" : "missing seq or vn");
            return ack(1, "잘못된 파라미터");
        }
        String caller = signal.get() instanceof Telephony.CallStart s ? s.caller() : ((Telephony.CallEnd) signal.get()).caller();
        signals.apply(source, p, from.toString(), caller, null, signal.get());
        return ack(0, "OK");
    }

    /** Delphicom's answer format (spec): rt 0 ok, 1 bad parameter. */
    private static ResponseEntity<byte[]> ack(int rt, String rs) { return Http.json(200, Json.obj("rt", rt, "rs", rs)); }

    private ResponseEntity<byte[]> centrex(HttpServletRequest req) {
        requireOn();
        Ip from = guard.ip(req).toCanonical();
        admit(Section.CENTREX, from);
        Map<String, String> p = params(req);
        String token = p.remove(TOKEN_PARAM);
        // The token travels over plain HTTP (Centrex has no HTTPS callbacks); only its hash is stored.
        Object[] phone = token == null ? null : Sql.on(db, "SELECT id, active FROM desk_phones WHERE callback_token_hash = $1",
                Codec.sha256Hex(Codec.utf8(token))).query((rs, n) -> new Object[] {rs.getLong(1), rs.getBoolean(2)}).optional().orElse(null);
        if (phone == null) {
            LOG.warn("centrex ring refused: unknown keyphone token");
            throw ApiError.unauthorized();
        }
        long phoneId = (Long) phone[0];
        if (!(Boolean) phone[1]) {
            signals.rejected(Source.CENTREX_RING, p, from.toString(), phoneId, "keyphone switched off");
        } else if (!Telephony.CENTREX_KIND_CALL.equals(p.get("kind"))) {
            signals.rejected(Source.CENTREX_RING, p, from.toString(), phoneId, "not a call (kind)");
        } else {
            String caller = Telephony.normalizeCaller(p.get("sender"));
            signals.apply(Source.CENTREX_RING, p, from.toString(), caller, phoneId, new CallSignals.Ring(phoneId, caller));
        }
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(Codec.utf8("OK"));
    }

    /**
     * CLEANUS order events (contract v1): attribution only into cleanus_order_links, last writer by order version. The
     * sender resends on 401/403/404/5xx and stops on other 4xx, so a setup mismatch answers a resend code and a body that
     * can never be read answers 400.
     */
    @PostMapping("/v1/webhooks/cleanus/orders")
    public ResponseEntity<byte[]> cleanus(HttpServletRequest req) {
        requireOn();
        Integrations.CallDeskKeys keys = admit(Section.CLEANUS_BRIDGE, guard.ip(req).toCanonical());
        byte[] body = Body.bytes(req, Body.JSON_BODY_LIMIT);
        String ts = req.getHeader(Telephony.CLEANUS_TIMESTAMP_HEADER);
        if (!Telephony.cleanusFresh(ts, Instant.now().getEpochSecond())
                || !Telephony.cleanusSigned(keys.secret(), ts, body, req.getHeader(Telephony.CLEANUS_SIGNATURE_HEADER))) {
            LOG.warn("cleanus webhook refused: stale time or bad signature");
            throw ApiError.unauthorized();
        }
        Telephony.CleanusOrder o = Telephony.cleanusOrder(body).orElse(null);
        String eventHeader = req.getHeader(Telephony.CLEANUS_EVENT_ID_HEADER);
        if (o == null || (eventHeader != null && !eventHeader.equals(o.eventId()))) {
            LOG.error("cleanus webhook: signed body not readable (contract changed?)");
            throw ApiError.badRequest("invalid_input");
        }
        Sql.on(db, """
                INSERT INTO cleanus_order_links (uuid, version, event_id, event_type, phone_hash, status, ordered_at, scheduled_date, canceled_at,
                                                 deleted_at, quote_amount, creator_uuid, creator_name)
                VALUES ($1, $2, $3, $4, $5::text, $6, $7, $8::date, $9::timestamptz, $10::timestamptz, $11::bigint, $12::text, $13::text)
                ON CONFLICT (uuid) DO UPDATE SET version = EXCLUDED.version, event_id = EXCLUDED.event_id, event_type = EXCLUDED.event_type,
                       phone_hash = EXCLUDED.phone_hash, status = EXCLUDED.status, ordered_at = EXCLUDED.ordered_at,
                       scheduled_date = EXCLUDED.scheduled_date, canceled_at = EXCLUDED.canceled_at, deleted_at = EXCLUDED.deleted_at,
                       quote_amount = EXCLUDED.quote_amount, creator_uuid = EXCLUDED.creator_uuid, creator_name = EXCLUDED.creator_name, updated_at = now()
                 WHERE cleanus_order_links.version < EXCLUDED.version""",
                o.uuid(), o.version(), o.eventId(), o.type(), o.phoneHash(), o.status(), o.createdAt(), o.scheduledDate(), o.canceledAt(),
                o.deletedAt(), o.quoteAmount(), o.creatorUuid(), o.creatorName()).update();
        return Http.json(200, Json.obj("ok", true));
    }

    /**
     * Query and form values, or a JSON object's scalar fields, as one name-value table; each value cut at 200 chars.
     * shortcut: a body with no content type is not read (counselor sniffed it); add that if a vendor sends one.
     */
    static Map<String, String> params(HttpServletRequest req) {
        Map<String, String> out = new TreeMap<>();
        req.getParameterMap().forEach((k, v) -> {
            if (v.length > 0 && k.length() <= PARAM_MAX) out.put(k, cap(v[0]));
        });
        if (req.getContentType() != null && req.getContentType().toLowerCase(java.util.Locale.ROOT).contains("json")) {
            try {
                if (SerdeJson.parse(new String(Body.bytes(req, Body.JSON_BODY_LIMIT), java.nio.charset.StandardCharsets.UTF_8)) instanceof Map<?, ?> m) {
                    m.forEach((k, v) -> {
                        if (v instanceof String || v instanceof Number) out.put((String) k, cap(String.valueOf(v)));
                    });
                }
            } catch (IllegalArgumentException e) {
                // A broken body leaves the required fields missing: refused as a bad parameter.
            }
        }
        return out;
    }

    private static String cap(String v) { return v.length() > PARAM_MAX ? v.substring(0, PARAM_MAX) : v; }
}
