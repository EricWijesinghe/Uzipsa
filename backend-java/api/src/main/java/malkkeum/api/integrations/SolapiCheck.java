package malkkeum.api.integrations;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.SetupProbe.Reply;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The Solapi connection test: the keys (balance read), the sender number among the account's registered numbers, the
 * server's egress IP for the key's allow-list (Solapi sends only from IPs set on the key), the balance, and the last
 * refused send while no send has worked since. Reads only; nothing is sent.
 */
public final class SolapiCheck {
    /** Below this (won, cash plus points) one LMS may not go out. */
    static final long MIN_BALANCE_WON = 50;
    static final String ACTIVE = "ACTIVE";
    static final String PENDING = "PENDING";
    static final String MISSING = "MISSING";
    private static final int HTTP_BAD_REQUEST = 400;
    private static final int HTTP_UNAUTHORIZED = 401;
    private static final int HTTP_FORBIDDEN = 403;

    private SolapiCheck() {}

    /** Runs the reads and answers the verdict ({@link #verdict}). */
    public static Map<String, Object> run(JdbcClient db, Config.Solapi s) {
        Optional<Reply> balance = SetupProbe.solapiGet(s, SetupProbe.SOLAPI_BALANCE_URL);
        Optional<Reply> senders = balance.isPresent() ? SetupProbe.solapiGet(s, SetupProbe.SOLAPI_SENDERS_URL) : Optional.empty();
        return verdict(balance, senders, s.sender(), SetupProbe.egressIp().orElse(null), lastFailure(db));
    }

    /** The last refused send ({code, message, at}) while no send has worked since, else null. */
    static Object lastFailure(JdbcClient db) {
        boolean failing = Sql.on(db, "SELECT coalesce(last_fail_at > coalesce(last_ok_at, '-infinity'), false) FROM ops_health WHERE integration = 'solapi'")
                .query(Boolean.class).optional().orElse(false);
        return failing ? Json.setting(db, Sms.LAST_FAILURE_KEY) : null;
    }

    /**
     * {@code ok}, {@code code} and what the console shows: {@code egress_ip}, {@code balance}, {@code sender_status},
     * {@code provider_message} (Solapi's words on a refused read), {@code last_send_error} ({code, message, at}) and
     * {@code hint} ({@code ip_not_allowed} when that send was refused for the IP). {@code lastFailure} is the last refused
     * send, passed only while no send has worked since. It informs and never decides: it stays until a send works, so
     * failing on it would block the very resend that proves the cause is fixed.
     */
    static Map<String, Object> verdict(Optional<Reply> balance, Optional<Reply> senders, String sender, String egressIp, Object lastFailure) {
        Map<String, Object> out = new TreeMap<>();
        out.put("egress_ip", egressIp);
        if (lastFailure != null) out.put("last_send_error", lastFailure);
        String code;
        if (balance.isEmpty()) {
            code = "unreachable";
        } else if (balance.get().status() / 100 != 2) {
            code = keyFailure(balance.get(), out);
        } else {
            Object v = parse(balance.get().body());
            long won = won(Json.at(v, "balance")) + won(Json.at(v, "point"));
            out.put("balance", won);
            String status = senders.filter(r -> r.status() / 100 == 2).map(r -> senderStatus(parse(r.body()), sender)).orElse(null);
            out.put("sender_status", status);
            code = status == null ? "sender_check_failed"
                    : MISSING.equals(status) ? "sender_not_registered"
                    : PENDING.equals(status) ? "sender_pending"
                    : !ACTIVE.equals(status) ? "sender_unusable"
                    : won < MIN_BALANCE_WON ? "low_balance"
                    : "connected";
        }
        if (!"ip_not_allowed".equals(code) && mentionsIp(Json.str(lastFailure, "message"))) out.put("hint", "ip_not_allowed");
        out.put("ok", "connected".equals(code));
        out.put("code", code);
        return out;
    }

    /** A refused balance read: an IP refusal, a wrong key or signature (Solapi answers 400 for those), or another error. */
    private static String keyFailure(Reply b, Map<String, Object> out) {
        String message = Sms.clip(Json.str(parse(b.body()), "errorMessage"));
        if (message != null) out.put("provider_message", message);
        if (mentionsIp(message)) return "ip_not_allowed";
        int s = b.status();
        return s == HTTP_BAD_REQUEST || s == HTTP_UNAUTHORIZED || s == HTTP_FORBIDDEN ? "invalid_key" : "provider_error";
    }

    /** Solapi's allow-list refusals name the IP ("발송은 API Key 에 직접 지정한 IP 에서만 할 수 있습니다"). */
    static boolean mentionsIp(String message) { return message != null && message.contains("IP"); }

    /** The sender's status among the registered numbers (ACTIVE, PENDING, BLOCKED, EXPIRED, ...), MISSING when it is not there, null when unreadable. */
    static String senderStatus(Object v, String sender) {
        Object ids = v instanceof List<?> ? v : Json.at(v, "senderIds");
        if (!(ids instanceof List<?> list)) return null;
        String want = digits(sender);
        for (Object o : list) {
            if (want.equals(digits(Json.str(o, "phoneNumber")))) return Optional.ofNullable(Json.str(o, "status")).orElse("UNKNOWN");
        }
        return MISSING;
    }

    private static String digits(String s) { return s == null ? "" : s.replaceAll("\\D", ""); }

    private static long won(Object n) { return n instanceof Number x ? Math.round(x.doubleValue()) : 0; }

    private static Object parse(String body) {
        try {
            return body == null || body.isBlank() ? null : SerdeJson.parse(body);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
