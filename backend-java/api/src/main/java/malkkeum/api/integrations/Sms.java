package malkkeum.api.integrations;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Codec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Text messages: the inline send (OTP codes and staff codes, the user is waiting), the one-retry wrapper for OTP
 * codes, and the outbox row for texts the job delivers later. rust: providers.rs::send_sms, providers/sms.rs (Solapi
 * REST v4, HMAC-SHA256 header auth), sms_outbox.rs::{retry_once, enqueue}. The outbox job lands with the notify outbox.
 */
@Component
public class Sms {
    private static final Logger LOG = LoggerFactory.getLogger(Sms.class);
    static final String SEND_URL = "https://api.solapi.com/messages/v4/send";
    /** Korean text fits 90 bytes (EUC-KR) in 45 characters; longer text goes out as LMS. */
    static final int SMS_MAX_CHARS = 45;
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final long OTP_RETRY_DELAY_MS = 500;
    private static final int SALT_BYTES = 16;
    public static final String CHANNEL_SMS = "sms";
    public static final String CHANNEL_ALIMTALK = "alimtalk";
    private static final int HTTP_OK_MIN = 200;
    private static final int HTTP_OK_MAX = 299;

    /**
     * rust: providers::ProviderError for a text: not configured, or the provider refused or was unreachable. A refusal
     * keeps Solapi's own {@code errorCode} (or {@code status_<statusCode>} for a 2xx answer that did not accept the
     * message, {@code unreachable} when no answer came) and its message, so the console can show the real cause.
     */
    public static final class SmsError extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final boolean notConfigured;
        private final String providerCode;
        private final String detail;

        SmsError(String message, boolean notConfigured) { this(message, notConfigured, null, null); }

        SmsError(String message, boolean notConfigured, String providerCode, String detail) {
            super(message, null, false, false);
            this.notConfigured = notConfigured;
            this.providerCode = providerCode;
            this.detail = detail;
        }

        /** The ops outcome code (providers.rs::outcome), with the provider's code when it gave one. */
        String outcome() { return notConfigured ? "not_configured" : providerCode == null ? "provider_error" : "provider_error:" + providerCode; }

        /** Solapi's error code, or null. */
        public String providerCode() { return providerCode; }

        /** Solapi's own message (Korean), or null. */
        public String detail() { return detail; }
    }

    /** settings key of the last refused send: {code, message, at}. The setup check shows it while it is the latest outcome. */
    public static final String LAST_FAILURE_KEY = "solapi_last_failure";
    /** Statuses of an accepted message (접수, 이통사 접수, 수신 완료); any other statusCode on a 2xx answer is a refusal. */
    static final java.util.Set<String> ACCEPTED = java.util.Set.of("2000", "3000", "4000");
    private static final int CODE_MAX = 40;
    private static final int DETAIL_MAX = 200;

    private final Providers providers;
    private final Config cfg;
    private final JdbcClient db;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();

    public Sms(Providers providers, Config cfg, JdbcClient db) {
        this.providers = providers;
        this.cfg = cfg;
        this.db = db;
    }

    /** Sends one text now. Dev mode only logs it. Live mode needs Solapi and records the outcome for the status page. */
    public void send(String phone, String text) {
        if (!providers.dev()) {
            Config.Solapi s = providers.integ().solapi().orElseThrow(() -> new SmsError("provider not configured: sms", true));
            try {
                post(s, SerdeJson.write(Json.obj("message", smsMessage(s, phone, text))));
                Ops.record(db, "solapi", null);
            } catch (SmsError e) {
                failed(db, e);
                throw e;
            }
            return;
        }
        LOG.info("fake_sms sms sent phone={} text={}", phone, text);
    }

    /**
     * Transactional message for an alert kind ({@link #alertKey}), in Korean. AlimTalk when a template and channel id
     * are configured; SMS with the same text when there is no template, or when the AlimTalk call fails. Without Solapi
     * nothing is sent (and nothing fails). Dev mode only logs. rust: providers.rs::send_customer_message.
     */
    public void sendCustomerMessage(String phone, String kind, String brand, String title, String body) {
        Optional<Config.Solapi> solapi = providers.integ().solapi();
        if (solapi.isEmpty()) return;
        Config.Solapi s = solapi.get();
        String text = title + "\n" + body;
        Object templateId = s.templates().get(kind);
        boolean hasTemplate = templateId instanceof String && s.pfId().isPresent();
        if (providers.dev()) {
            LOG.info("fake_alimtalk customer message sent phone={} kind={} text={} has_template={}", phone, kind, text, hasTemplate);
            return;
        }
        try {
            if (!hasTemplate) {
                post(s, SerdeJson.write(Json.obj("message", smsMessage(s, phone, text))));
            } else {
                Map<String, Object> variables = Json.obj("#{brand}", brand, "#{title}", title, "#{body}", body);
                try {
                    post(s, SerdeJson.write(Json.obj("message", alimtalkMessage(s.pfId().get(), (String) templateId, phone, s.sender(), text, variables))));
                } catch (SmsError e) {
                    LOG.warn("alimtalk failed; sending sms kind={} error={}", kind, e.getMessage());
                    post(s, SerdeJson.write(Json.obj("message", smsMessage(s, phone, text))));
                }
            }
            Ops.record(db, "solapi", null);
        } catch (SmsError e) {
            failed(db, e);
            throw e;
        }
    }

    /** Records a failed send for the status page, and the provider's answer for the setup check. Best effort. */
    static void failed(JdbcClient db, SmsError e) {
        Ops.record(db, "solapi", e.outcome());
        if (e.notConfigured) return;
        try {
            Sql.on(db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = $2, updated_at = now()", LAST_FAILURE_KEY,
                    Sql.jsonb(Json.obj("code", e.providerCode, "message", e.detail, "at", Instant.now().toString()))).update();
        } catch (RuntimeException x) {
            LOG.warn("solapi failure not stored error={}", x.toString());
        }
    }

    private static Map<String, Object> smsMessage(Config.Solapi s, String to, String text) {
        return Json.obj("to", to, "from", s.sender(), "text", text, "type", text.codePointCount(0, text.length()) <= SMS_MAX_CHARS ? "SMS" : "LMS");
    }

    /**
     * AlimTalk body. {@code disableSms: false} lets Solapi send {@code text} as an SMS when KakaoTalk can't deliver.
     * {@code variables} keys carry the {@code #{..}} wrapper and must match the approved template exactly.
     */
    static Map<String, Object> alimtalkMessage(String pfId, String templateId, String to, String from, String fallbackText, Map<String, Object> variables) {
        return Json.obj("to", to, "from", from, "text", fallbackText, "type", "ATA",
                "kakaoOptions", Json.obj("pfId", pfId, "templateId", templateId, "variables", variables, "disableSms", false));
    }

    public static final String TPL_CONFIRMED = "booking.confirmed";
    public static final String TPL_ASSIGNED = "partner.assigned";
    public static final String TPL_ARRIVAL = "booking.arrival";
    public static final String TPL_COMPLETED = "booking.completed";
    public static final String TPL_RECEIPT = "payment.receipt";
    public static final String TPL_CANCELLED = "booking.cancelled";
    /** The 잔금 request after the work on a booking sent with deposit_mode percent. */
    public static final String TPL_BALANCE_DUE = "booking.balance_due";

    /**
     * Notify kind + data -> transactional alert template key; empty means in-app and push only. Status codes follow
     * domain BookingStatus (1 confirmed, 2 team assigned). rust: providers/sms.rs::alert_key.
     */
    public static Optional<String> alertKey(String kind, Object data) {
        return switch (kind) {
            case "booking.status" -> {
                long n = Json.at(data, "status") instanceof Long l ? l : 0; // as_i64: other numbers are None
                yield n == 1 ? Optional.of(TPL_CONFIRMED) : n == 2 ? Optional.of(TPL_ASSIGNED) : Optional.empty();
            }
            case "booking.completed" -> Optional.of(TPL_COMPLETED);
            case "booking.arrival" -> Optional.of(TPL_ARRIVAL);
            case "payment.receipt" -> Optional.of(TPL_RECEIPT);
            case "booking.cancelled" -> Optional.of(TPL_CANCELLED);
            case "booking.balance_due" -> Optional.of(TPL_BALANCE_DUE);
            default -> Optional.empty();
        };
    }

    /** Runs {@code attempt} and, on failure, once more after a short pause. For OTP codes only: the user is waiting on the code. */
    public static void retryOnce(Runnable attempt) {
        try {
            attempt.run();
        } catch (SmsError first) {
            LOG.warn("sms failed; one retry: {}", first.getMessage());
            try {
                Thread.sleep(OTP_RETRY_DELAY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw first;
            }
            attempt.run();
        }
    }

    /**
     * Stores one plain text as a due outbox row and returns its id. Nothing is sent here. Without Solapi a live server
     * refuses the text, so nothing is queued or counted as sent. Dev mode queues it: the attempt logs it.
     */
    public long enqueue(Optional<UUID> owner, String phone, String kind, String text) {
        if (providers.integ().solapi().isEmpty() && !cfg.devMode()) throw new SmsError("provider not configured: sms", true);
        return Sql.on(db, """
                INSERT INTO notification_outbox (owner_role, owner_id, kind, title, body, data, channel, phone, next_attempt_at)
                         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, now()) RETURNING id""",
                owner.map(o -> "customer").orElse(null), owner.orElse(null), kind, "", text, Sql.jsonb(Map.of()), CHANNEL_SMS, phone)
                .query(Long.class).single();
    }

    /**
     * An AlimTalk message as a due outbox row: kept as AlimTalk when the template and sender profile are set up, else as
     * the SMS fallback text. rust: sms_outbox.rs::{enqueue, stored} with Message::Alimtalk.
     */
    public long enqueueAlimtalk(Optional<UUID> owner, String phone, String kind, String template, String brand, String title, String body) {
        Optional<Config.Solapi> solapi = providers.integ().solapi();
        if (solapi.isEmpty() && !cfg.devMode()) throw new SmsError("provider not configured: sms", true);
        boolean ready = solapi.isPresent() && solapi.get().templates().containsKey(template) && solapi.get().pfId().isPresent();
        String sql = """
                INSERT INTO notification_outbox (owner_role, owner_id, kind, title, body, data, channel, phone, next_attempt_at)
                         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, now()) RETURNING id""";
        String role = owner.map(o -> "customer").orElse(null);
        if (ready) {
            return Sql.on(db, sql, role, owner.orElse(null), kind, title, body, Sql.jsonb(Map.of("template", template, "brand", brand)), CHANNEL_ALIMTALK, phone)
                    .query(Long.class).single();
        }
        return Sql.on(db, sql, role, owner.orElse(null), kind, "", title + "\n" + body, Sql.jsonb(Map.of()), CHANNEL_SMS, phone).query(Long.class).single();
    }

    /** {@code HMAC-SHA256(apiSecret, date + salt)} as lowercase hex. */
    static String signature(String apiSecret, String date, String salt) {
        return Codec.hex(Codec.hmac("HmacSHA256", Codec.utf8(apiSecret), Codec.utf8(date + salt)));
    }

    /** Value of the Authorization header. */
    static String authHeader(String apiKey, String apiSecret, String date, String salt) {
        return "HMAC-SHA256 apiKey=" + apiKey + ", date=" + date + ", salt=" + salt + ", signature=" + signature(apiSecret, date, salt);
    }

    private void post(Config.Solapi s, String body) {
        String date = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(); // RFC 3339, seconds, Z
        HttpRequest req = HttpRequest.newBuilder(URI.create(SEND_URL)).timeout(HTTP_TIMEOUT)
                .header("authorization", authHeader(s.apiKey(), s.apiSecret(), date, Codec.hex(Codec.random(SALT_BYTES))))
                .header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> r;
        try {
            r = http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new SmsError("provider request failed: " + e.getMessage(), false, "unreachable", null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SmsError("provider request failed: interrupted", false, "unreachable", null);
        }
        SmsError refused = refusal(r.statusCode(), r.body());
        if (refused != null) throw refused;
    }

    /**
     * The refusal in one Solapi answer, or null when the message was accepted. Not 2xx: its {@code errorCode} and
     * {@code errorMessage}. 2xx: the message's {@code statusCode} when it is not an accepted one; a 2xx without one is accepted.
     */
    static SmsError refusal(int status, String body) {
        Object v;
        try {
            v = body == null || body.isBlank() ? null : SerdeJson.parse(body);
        } catch (RuntimeException e) {
            v = null;
        }
        if (status < HTTP_OK_MIN || status > HTTP_OK_MAX) {
            String code = Json.str(v, "errorCode");
            String detail = clip(Json.str(v, "errorMessage"));
            return new SmsError("provider request failed: solapi status " + status + " " + code + ": " + detail, false, safeCode(code == null ? "http_" + status : code), detail);
        }
        String statusCode = Json.str(v, "statusCode");
        if (statusCode == null || ACCEPTED.contains(statusCode)) return null;
        String detail = clip(Json.str(v, "statusMessage"));
        return new SmsError("provider refused the message: solapi statusCode " + statusCode + ": " + detail, false, safeCode("status_" + statusCode), detail);
    }

    private static String safeCode(String code) {
        String c = code.replaceAll("[^A-Za-z0-9_.-]", "");
        return c.length() > CODE_MAX ? c.substring(0, CODE_MAX) : c;
    }

    /** The provider's message, bounded, with phone numbers masked (7+ digits, spaces or dashes allowed between). */
    static String clip(String message) {
        if (message == null) return null;
        String m = message.strip().replaceAll("\\d[\\d\\s-]{6,}\\d", "***");
        return m.length() > DETAIL_MAX ? m.substring(0, DETAIL_MAX) : m;
    }
}
