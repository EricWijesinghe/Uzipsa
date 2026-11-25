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
    private static final int HTTP_OK_MIN = 200;
    private static final int HTTP_OK_MAX = 299;

    /** rust: providers::ProviderError for a text: not configured, or the provider refused or was unreachable. */
    public static final class SmsError extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final boolean notConfigured;

        SmsError(String message, boolean notConfigured) {
            super(message, null, false, false);
            this.notConfigured = notConfigured;
        }

        /** The ops outcome code (providers.rs::outcome). */
        String outcome() { return notConfigured ? "not_configured" : "provider_error"; }
    }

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
                post(s, SerdeJson.write(Json.obj("message", Json.obj("to", phone, "from", s.sender(), "text", text,
                        "type", text.codePointCount(0, text.length()) <= SMS_MAX_CHARS ? "SMS" : "LMS"))));
                Ops.record(db, "solapi", null);
            } catch (SmsError e) {
                Ops.record(db, "solapi", e.outcome());
                throw e;
            }
            return;
        }
        LOG.info("fake_sms sms sent phone={} text={}", phone, text);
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
        int status;
        try {
            status = http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException e) {
            throw new SmsError("provider request failed: " + e.getMessage(), false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SmsError("provider request failed: interrupted", false);
        }
        if (status < HTTP_OK_MIN || status > HTTP_OK_MAX) throw new SmsError("provider request failed: solapi status " + status, false);
    }
}
