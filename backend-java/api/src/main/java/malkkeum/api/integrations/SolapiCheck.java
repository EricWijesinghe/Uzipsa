package malkkeum.api.integrations;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.SetupProbe.Reply;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The Solapi connection test: the keys (balance read), the sender number among the account's registered numbers, the
 * server's egress IP for the key's allow-list (Solapi sends only from IPs set on the key), the balance, and the last
 * refused send while no send has worked since. Reads only; nothing is sent. The balance is informational: a key without
 * the balance permission still passes, with a warning naming the permission to add.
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
    static final String MISSING_PERMISSION = "missing_permission";
    /** The permissions each read needs, named as Solapi's console lists them; used when the refusal does not name one. */
    static final String BALANCE_SCOPE = "cash:read";
    static final String SENDER_SCOPE = "senderid:read";
    static final String SEND_SCOPE = "message:write";
    private static final Pattern SCOPE = Pattern.compile("[a-z]+:(?:read|write)");

    private SolapiCheck() {}

    /** Runs the reads and answers the verdict ({@link #verdict}). */
    public static Map<String, Object> run(JdbcClient db, Config.Solapi s) {
        Optional<Reply> balance = SetupProbe.solapiGet(s, SetupProbe.SOLAPI_BALANCE_URL);
        // Read even when the balance was refused: a key without the balance permission can still send.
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
     * {@code provider_message} (Solapi's words on a refused read), {@code scope} (the permission to add, with
     * {@code missing_permission}), {@code warnings} ([{code: missing_permission, scope}] for a permission the check can
     * pass without), {@code last_send_error} ({code, message, at}) and {@code hint} ({@code ip_not_allowed} when that
     * send was refused for the IP). {@code lastFailure} is the last refused send, passed only while no send has worked
     * since. It informs and never decides: it stays until a send works, so failing on it would block the very resend
     * that proves the cause is fixed.
     */
    static Map<String, Object> verdict(Optional<Reply> balance, Optional<Reply> senders, String sender, String egressIp, Object lastFailure) {
        Map<String, Object> out = new TreeMap<>();
        List<Map<String, Object>> warnings = new ArrayList<>();
        out.put("egress_ip", egressIp);
        if (lastFailure != null) out.put("last_send_error", lastFailure);
        String code;
        if (balance.isEmpty()) {
            code = "unreachable";
        } else {
            Long won = null;
            Refusal refused = null;
            if (ok(balance.get())) {
                Object v = parse(balance.get().body());
                won = won(Json.at(v, "balance")) + won(Json.at(v, "point"));
                out.put("balance", won);
            } else {
                refused = refusal(balance.get(), BALANCE_SCOPE);
                if (refused.missing(BALANCE_SCOPE)) {
                    warn(warnings, BALANCE_SCOPE);
                    refused = null;
                }
            }
            if (refused != null) {
                code = refused.code();
                if (refused.message() != null) out.put("provider_message", refused.message());
                if (refused.scope() != null) out.put("scope", refused.scope());
            } else {
                code = senderCode(senders, sender, won, out, warnings);
            }
        }
        String lastMessage = Json.str(lastFailure, "message");
        if (!"ip_not_allowed".equals(code) && mentionsIp(lastMessage)) out.put("hint", "ip_not_allowed");
        else if (mentionsPermission(lastMessage)) warn(warnings, scope(lastMessage, SEND_SCOPE));
        if (!warnings.isEmpty()) out.put("warnings", warnings);
        out.put("ok", "connected".equals(code));
        out.put("code", code);
        return out;
    }

    /**
     * The sender number among the registered ones, then the balance. A listing refused only for its permission is a
     * warning: the number cannot be shown unregistered, and sending does not need the listing.
     */
    private static String senderCode(Optional<Reply> senders, String sender, Long won, Map<String, Object> out, List<Map<String, Object>> warnings) {
        String status = senders.filter(SolapiCheck::ok).map(r -> senderStatus(parse(r.body()), sender)).orElse(null);
        out.put("sender_status", status);
        if (status == null) {
            Refusal r = senders.filter(x -> !ok(x)).map(x -> refusal(x, SENDER_SCOPE)).orElse(null);
            if (r == null || !MISSING_PERMISSION.equals(r.code())) return "sender_check_failed";
            warn(warnings, r.scope());
            status = ACTIVE;
        }
        return MISSING.equals(status) ? "sender_not_registered"
                : PENDING.equals(status) ? "sender_pending"
                : !ACTIVE.equals(status) ? "sender_unusable"
                : won != null && won < MIN_BALANCE_WON ? "low_balance"
                : "connected";
    }

    /** A refused read: its code, Solapi's words and, for a permission refusal, the permission to add. */
    record Refusal(String code, String message, String scope) {
        boolean missing(String want) { return MISSING_PERMISSION.equals(code) && want.equals(scope); }
    }

    /**
     * Classifies a refused read: an IP refusal, a permission the key lacks (Forbidden, "권한이 없습니다": the key and
     * signature were accepted), a wrong key or signature (Solapi answers 400 or 401 for those), or another error.
     */
    static Refusal refusal(Reply r, String defaultScope) {
        Object body = parse(r.body());
        String raw = Json.str(body, "errorMessage");
        String message = Sms.clip(raw);
        if (mentionsIp(message)) return new Refusal("ip_not_allowed", message, null);
        if ("Forbidden".equals(Json.str(body, "errorCode")) || mentionsPermission(raw)) {
            return new Refusal(MISSING_PERMISSION, message, scope(raw, defaultScope));
        }
        int s = r.status();
        return new Refusal(s == HTTP_BAD_REQUEST || s == HTTP_UNAUTHORIZED || s == HTTP_FORBIDDEN ? "invalid_key" : "provider_error", message, null);
    }

    /** Solapi's permission refusals ("이 API Key 에는 cash:read 권한이 없습니다"). */
    static boolean mentionsPermission(String message) {
        return message != null && (message.contains("권한") || message.toLowerCase(Locale.ROOT).contains("permission"));
    }

    /** The permission a refusal names (cash:read, senderid:read, message:write), else the read's own. */
    static String scope(String message, String fallback) {
        Matcher m = SCOPE.matcher(message == null ? "" : message);
        return m.find() ? m.group() : fallback;
    }

    private static void warn(List<Map<String, Object>> warnings, String scope) {
        Map<String, Object> w = Map.of("code", MISSING_PERMISSION, "scope", scope);
        if (!warnings.contains(w)) warnings.add(w);
    }

    private static boolean ok(Reply r) { return r.status() / 100 == 2; }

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
