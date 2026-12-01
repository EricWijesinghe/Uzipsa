package malkkeum.api.integrations;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Crypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Durable texts (SMS and AlimTalk) in `notification_outbox`: a text is stored first and attempted at once on a
 * background thread; the `notify_outbox` job retries failures with the push backoff, and after 8 attempts the row is
 * dead-lettered (kept 30 days, counted on the status page, one ops alert). OTP codes bypass this (the user is waiting).
 * rust: sms_outbox.rs.
 */
@Component
public class SmsOutbox {
    private static final Logger LOG = LoggerFactory.getLogger(SmsOutbox.class);
    public static final String CHANNEL_ALIMTALK = "alimtalk";
    static final int MAX_ATTEMPTS = 8;
    static final int DEAD_KEEP_DAYS = 30;
    /** rust: realtime.rs OUTBOX_BACKOFF_SECS, OUTBOX_BATCH, OUTBOX_MAX_BATCHES (shared with the push retries). */
    public static final double OUTBOX_BACKOFF_SECS = 60.0;
    public static final int OUTBOX_BATCH = 10;
    public static final int OUTBOX_MAX_BATCHES = 100;

    /** A plain text, or an AlimTalk alert (template key, brand, Korean title and body). */
    public sealed interface Message permits Message.Text, Message.Alimtalk {
        /** {@code data} is stored with the row; {@link #ACCOUNT_ENC} there puts an account number back at delivery. */
        record Text(String text, Map<String, Object> data) implements Message {
            public Text(String text) { this(text, Map.of()); }
        }

        record Alimtalk(String template, String brand, String title, String body) implements Message {}
    }

    /** Stored form: [channel, title, body, data]. AlimTalk without its template downgrades to an SMS of both lines. */
    static Object[] stored(Message msg, boolean templateReady) {
        return switch (msg) {
            case Message.Text t -> new Object[] {Sms.CHANNEL_SMS, "", t.text(), t.data()};
            case Message.Alimtalk a when templateReady -> new Object[] {CHANNEL_ALIMTALK, a.title(), a.body(), Json.obj("template", a.template(), "brand", a.brand())};
            case Message.Alimtalk a -> new Object[] {Sms.CHANNEL_SMS, "", a.title() + "\n" + a.body(), Map.of()};
        };
    }

    /**
     * Office texts (M2.3) queue the account number masked as {@link #ACCOUNT_MASK} with its ciphertext as
     * {@link #ACCOUNT_ENC}, so neither the row nor a backup of it holds the number; delivery fills it in.
     */
    public static final String ACCOUNT_ENC = "account_enc";
    public static final String ACCOUNT_MASK = "account_mask";

    /** The body as it goes out: the stored body, with the masked account number replaced by the decrypted one. */
    static String outgoing(byte[] dataKey, String body, Object data) {
        String enc = Json.str(data, ACCOUNT_ENC);
        String masked = Json.str(data, ACCOUNT_MASK);
        if (enc == null || masked == null) return body;
        String number = Crypto.decrypt(dataKey, Crypto.Aad.PAYOUT_ACCOUNT, enc).orElseThrow(() -> new Sms.SmsError("payout account unreadable", false));
        return body.replace(masked, number);
    }

    /** True once a failed text has used its attempts. */
    static boolean deadLetters(int attempts) { return attempts >= MAX_ATTEMPTS; }

    private final Providers providers;
    private final Config cfg;
    private final JdbcClient db;
    private final Sms sms;

    public SmsOutbox(Providers providers, Config cfg, JdbcClient db, Sms sms) {
        this.providers = providers;
        this.cfg = cfg;
        this.db = db;
        this.sms = sms;
    }

    /** Stores the text and attempts it once on a background thread. Fails only when it cannot be stored (or Solapi is missing live). */
    public void send(Optional<UUID> owner, String phone, String kind, Message msg) {
        attempt(enqueue(owner, phone, kind, msg));
    }

    /** Attempts one stored row once on a background thread (call after its transaction commits); the job retries a failure. */
    public void attempt(long id) {
        Thread.ofVirtual().start(() -> {
            try {
                run(id);
            } catch (RuntimeException e) {
                LOG.warn("text attempt not run; the job retries it outbox={} error={}", id, e.toString());
            }
        });
    }

    /** Stores one text as a due outbox row and returns its id. Nothing is sent here. */
    public long enqueue(Optional<UUID> owner, String phone, String kind, Message msg) {
        Optional<Config.Solapi> s = providers.integ().solapi();
        if (s.isEmpty() && !cfg.devMode()) throw new Sms.SmsError("provider not configured: sms", true);
        boolean templateReady = s.isPresent() && msg instanceof Message.Alimtalk a && s.get().templates().containsKey(a.template()) && s.get().pfId().isPresent();
        Object[] row = stored(msg, templateReady);
        return Sql.on(db, """
                INSERT INTO notification_outbox (owner_role, owner_id, kind, title, body, data, channel, phone, next_attempt_at)
                         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, now()) RETURNING id""",
                owner.map(o -> "customer").orElse(null), owner.orElse(null), kind, row[1], row[2], Sql.jsonb(row[3]), row[0], phone)
                .query(Long.class).single();
    }

    /** The job's text pass: drops old dead letters, then retries what is due. Returns how many rows were tried. */
    public int pass() {
        Sql.on(db, "DELETE FROM notification_outbox WHERE dead_at < now() - make_interval(days => $1)", DEAD_KEEP_DAYS).update();
        return run(null);
    }

    /** Dead texts older than this are not sent again: a days-old booking text would confuse more than help. */
    static final int REVIVE_MAX_AGE_HOURS = 72;

    /** Dead texts a resend would pick up: texts only, under {@link #REVIVE_MAX_AGE_HOURS} old. Binds the age as $1. */
    private static final String REVIVABLE = "dead_at IS NOT NULL AND channel <> 'push' AND created_at > now() - make_interval(hours => $1)";

    /** How many dead texts {@link #revive} would send again. */
    public static long revivableCount(JdbcClient db) {
        return Sql.on(db, "SELECT count(*) FROM notification_outbox WHERE " + REVIVABLE, REVIVE_MAX_AGE_HOURS).query(Long.class).single();
    }

    /**
     * Makes the recent dead-lettered texts due again with fresh attempts, once the cause is fixed; the outbox job sends
     * them within its next pass. Returns how many were revived.
     */
    public static int revive(JdbcClient db) {
        return Sql.on(db, "UPDATE notification_outbox SET dead_at = NULL, attempts = 0, last_error = NULL, next_attempt_at = now() WHERE " + REVIVABLE,
                REVIVE_MAX_AGE_HOURS).update();
    }

    private record Due(long id, String channel, String phone, String kind, String title, String body, Object data, int attempts) {}

    /** Claims due rows in batches (one row when {@code only} is set) and delivers each batch concurrently. */
    int run(Long only) {
        int tried = 0;
        for (int b = 0; b < OUTBOX_MAX_BATCHES; b++) {
            List<Due> rows = claim(only);
            CompletableFuture.allOf(rows.stream().map(r -> CompletableFuture.runAsync(() -> deliver(r), Thread::startVirtualThread))
                    .toArray(CompletableFuture[]::new)).join();
            tried += rows.size();
            if (rows.size() < OUTBOX_BATCH || only != null) break;
        }
        return tried;
    }

    private List<Due> claim(Long only) {
        return Sql.on(db, """
                UPDATE notification_outbox SET attempts = attempts + 1, next_attempt_at = now() + make_interval(secs => $1 * power(2, attempts))
                         WHERE id IN (SELECT id FROM notification_outbox
                                      WHERE channel <> 'push' AND dead_at IS NULL AND next_attempt_at <= now() AND ($2::BIGINT IS NULL OR id = $2)
                                      ORDER BY next_attempt_at LIMIT $3 FOR UPDATE SKIP LOCKED)
                         RETURNING id, channel, phone, kind, title, body, data, attempts""", OUTBOX_BACKOFF_SECS, only, (long) OUTBOX_BATCH)
                .query((rs, n) -> new Due(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        SerdeJson.parse(rs.getString(7)), rs.getInt(8))).list();
    }

    private void deliver(Due r) {
        boolean alimtalk = r.channel().equals(CHANNEL_ALIMTALK);
        try {
            try {
                if (alimtalk) {
                    sms.sendCustomerMessage(r.phone(), textOr(Json.str(r.data(), "template")), textOr(Json.str(r.data(), "brand")), r.title(), r.body());
                } else {
                    sms.send(r.phone(), outgoing(cfg.dataKey(), r.body(), r.data()));
                }
            } catch (Sms.SmsError e) {
                LOG.warn("text message failed kind={} attempts={} outbox={} error={}", r.kind(), r.attempts(), r.id(), e.getMessage());
                String code = alimtalk ? "alimtalk_failed" : "sms_failed";
                if (deadLetters(r.attempts())) {
                    deadLetter(r.id(), code);
                    return;
                }
                Sql.on(db, "UPDATE notification_outbox SET last_error = $2 WHERE id = $1", r.id(), code).update();
                return;
            }
            // An office text's log row records the delivery, since the outbox row goes now (and dead ones go after 30 days).
            Sql.on(db, r.kind().startsWith(SmsTemplates.OUTBOX_PREFIX)
                    ? "WITH d AS (DELETE FROM notification_outbox WHERE id = $1) UPDATE sms_sends SET delivered_at = now() WHERE outbox_id = $1"
                    : "DELETE FROM notification_outbox WHERE id = $1", r.id()).update();
        } catch (RuntimeException e) {
            LOG.warn("text outbox row not settled; it will be tried again outbox={} error={}", r.id(), e.toString());
        }
    }

    private static String textOr(String s) { return s == null ? "" : s; }

    private void deadLetter(long id, String code) {
        LOG.error("text message dead-lettered: attempts used up outbox={} code={} attempts={}", id, code, MAX_ATTEMPTS);
        try {
            Sql.on(db, "UPDATE notification_outbox SET dead_at = now(), last_error = $2 WHERE id = $1", id, code).update();
        } catch (RuntimeException e) {
            LOG.warn("dead-letter not recorded; it will be tried again outbox={} error={}", id, e.toString());
            return;
        }
        Ops.record(db, "sms_dead_letter", "dead_letter");
    }
}
