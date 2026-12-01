package malkkeum.api.realtime;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.i18n.I18n;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.Push;
import malkkeum.api.integrations.Sms;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.jobs.Automation;
import malkkeum.api.marketing.Marketing;
import malkkeum.api.routes.Brand;
import malkkeum.api.routes.Consents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Durable notifications with push fallback. {@link #notify} writes an outbox row, stores the inbox copy, emits the live
 * event and pushes on a background thread; a step that fails stays in `notification_outbox` and the `notify_outbox`
 * job retries it (60 s grace, backoff doubling from 60 s on the old attempt count, dropped after 6 retries). rust:
 * realtime.rs (Queued, enqueue, notify, notify_at, deliver, store, hold, try_store, push, try_push, settle, outbox_pass,
 * push_pass, retry, prune_push_tokens, kakao_to_customer).
 */
@Component
public class Notify {
    private static final Logger LOG = LoggerFactory.getLogger(Notify.class);
    /** How long the job leaves a new row to the attempt its own request makes. */
    static final double OUTBOX_GRACE_SECS = 60.0;
    /** Six retries span about an hour. After that a push is no longer worth sending. */
    static final int OUTBOX_MAX_ATTEMPTS = 6;
    public static final long OUTBOX_EVERY_SECS = 30;
    /** Pushes started straight from requests. A bulk send past this is drained by the job in batches. */
    public static final Semaphore PUSH_SLOTS = new Semaphore(32);

    /** A notification on its way out. {@code id} is its outbox row: null for staff and when the row could not be written. */
    public static final class Queued {
        Long id;
        final Recipient to;
        final String kind;
        /** Korean source text; each delivery translates it for the recipient. */
        final String title;
        final String body;
        final Object data;
        /** The inbox row is written and the live event is out. */
        boolean stored;
        /** A customer notice about a booking automation may not touch: nothing is queued, stored or sent. */
        boolean held;

        Queued(Long id, Recipient to, String kind, String title, String body, Object data, boolean stored) {
            this.id = id;
            this.to = to;
            this.kind = kind;
            this.title = title;
            this.body = body;
            this.data = data;
            this.stored = stored;
        }
    }

    private final JdbcClient db;
    private final Hub hub;
    private final Push push;
    private final SmsOutbox texts;
    private final Providers providers;

    public Notify(JdbcClient db, Hub hub, Push push, SmsOutbox texts, Providers providers) {
        this.db = db;
        this.hub = hub;
        this.push = push;
        this.texts = texts;
        this.providers = providers;
    }

    private Long insertOutbox(Queued q) {
        Optional<String> role = q.to.ownerRole();
        if (role.isEmpty()) return null;
        return Sql.on(db, """
                INSERT INTO notification_outbox (owner_role, owner_id, kind, title, body, data, next_attempt_at)
                         VALUES ($1, $2, $3, $4, $5, $6, now() + make_interval(secs => $7)) RETURNING id""",
                role.get(), q.to.id(), q.kind, q.title, q.body, Sql.jsonb(q.data), OUTBOX_GRACE_SECS).query(Long.class).single();
    }

    /**
     * Queues a notification. Call inside the business transaction, so the notification commits with the change it
     * reports. Hand the result to {@link #deliver} once the transaction is committed.
     */
    public Queued enqueue(Recipient to, String kind, String title, String body, Object data) {
        Queued q = new Queued(null, to, kind, title, body, data, false);
        q.held = held(to, data);
        if (!q.held) q.id = insertOutbox(q);
        return q;
    }

    /** A customer notice whose booking_id names a booking {@link Automation#allowed} refuses (imported, not cut over). */
    boolean held(Recipient to, Object data) {
        if (to.kind() != Recipient.Kind.USER || !(data instanceof Map<?, ?> m) || !(m.get("booking_id") instanceof String id)) return false;
        UUID booking;
        try {
            booking = UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return false;
        }
        try {
            return !Automation.allowed(db, booking);
        } catch (RuntimeException e) {
            // Inside a transaction the failed statement has aborted it: rethrow so the caller's work rolls back visibly.
            if (TransactionSynchronizationManager.isActualTransactionActive()) throw e;
            // Fail closed: a notice that cannot be checked could reach the customer of an imported booking.
            LOG.warn("customer notice held: the booking check failed error={}", e.toString());
            return true;
        }
    }

    /** A live event only (Hub::send), as the booking routes send staff and partner refreshes. */
    public void send(Recipient to, String kind, Object data) { hub.send(to, kind, data); }

    /**
     * The live event alone while the recipient has a socket open on this node (the app refreshes from it), else the full
     * notice with inbox row and push. Team app pushes go out only when the socket is closed.
     */
    public void liveOrPush(Recipient to, String kind, String title, String body, Object data) {
        if (hub.online(to)) hub.send(to, kind, data);
        else notify(to, kind, title, body, data);
    }

    /** Stores, emits and pushes. Never fails the caller: what could not be done stays in the outbox. */
    public void notify(Recipient to, String kind, String title, String body, Object data) { notifyAt(to, kind, title, body, data, Instant.now()); }

    /** {@link #notify} with the clock passed in, so quiet hours can be tested at a fixed instant. */
    public void notifyAt(Recipient to, String kind, String title, String body, Object data, Instant now) {
        Queued q = new Queued(null, to, kind, title, body, data, false);
        if (held(to, data)) return;
        try {
            q.id = insertOutbox(q);
        } catch (RuntimeException e) {
            LOG.warn("notification not queued: one delivery attempt, no retry kind={} error={}", kind, e.toString());
        }
        deliver(q, now);
    }

    /** Inbox row and live event now, the push on a background thread, so a slow push service never holds the request. */
    public void deliver(Queued q, Instant now) {
        if (q.held || !store(q, now)) return;
        // No free slot (bulk send): the row waits for the job, which pushes in bounded batches.
        if (!PUSH_SLOTS.tryAcquire()) {
            if (q.id == null) LOG.warn("push skipped: not queued and no push slot free kind={}", q.kind);
            return;
        }
        Thread.ofVirtual().start(() -> {
            try {
                push(q);
            } finally {
                PUSH_SLOTS.release();
            }
        });
    }

    /** Stage one: inbox row, live event and the customer's AlimTalk or SMS. True when the push may follow. */
    boolean store(Queued q, Instant now) {
        Optional<String> role = q.to.ownerRole();
        if (role.isEmpty()) {
            hub.send(q.to, q.kind, q.data);
            return false;
        }
        if (q.stored) return true;
        // 정보통신망법 제50조: advertising waits in the outbox until 08:00 KST.
        if (Marketing.adSuppressed(q.kind, now)) return hold(q, Marketing.nextSendTime(now));
        boolean go;
        try {
            go = tryStore(q, role.get());
        } catch (RuntimeException e) {
            LOG.warn("notification not stored kind={} error={}", q.kind, e.toString());
            settle(q, "store_failed");
            // A queued row is retried whole. Without a row the push is the only trace left, so it still goes out.
            return q.id == null;
        }
        if (!go) {
            settle(q, null);
            return false;
        }
        q.stored = true;
        return true;
    }

    /** Parks an advertising notice until {@code until}; nothing goes out now. Without an outbox row it is dropped. */
    private boolean hold(Queued q, Instant until) {
        if (q.id == null) {
            LOG.warn("advertising notice dropped in quiet hours: not queued kind={}", q.kind);
            return false;
        }
        try {
            Sql.on(db, "UPDATE notification_outbox SET next_attempt_at = $2, last_error = 'quiet_hours' WHERE id = $1", q.id,
                    java.time.OffsetDateTime.ofInstant(until, java.time.ZoneOffset.UTC)).update();
        } catch (RuntimeException e) {
            LOG.warn("quiet-hours hold not recorded; it will be tried again outbox={} error={}", q.id, e.toString());
        }
        return false;
    }

    /** False when the notification must not go out at all (marketing consent withdrawn). */
    private boolean tryStore(Queued q, String role) {
        // 정보통신망법: advertising goes out only while the customer's marketing consent stands.
        if (q.to.kind() == Recipient.Kind.USER && Consents.isMarketing(q.kind) && !Consents.marketingAllowed(db, q.to.id())) return false;
        // Inbox and push in the recipient's language; AlimTalk below keeps the approved Korean text.
        String locale = I18n.localeOf(db, q.to);
        String title = I18n.tr(locale, q.title);
        String body = I18n.tr(locale, q.body);
        String[] inbox = I18n.notice(db, locale, q.kind, q.title, q.body, q.data);
        // One statement: the inbox row and the outbox flag commit together, so a retry never stores twice.
        Sql.on(db, """
                WITH flagged AS (UPDATE notification_outbox SET stored = true WHERE id = $5)
                         INSERT INTO notifications (owner_role, owner_id, kind, data) VALUES ($1, $2, $3, $4)""",
                role, q.to.id(), q.kind, Sql.jsonb(Json.obj("title", inbox[0], "body", inbox[1], "data", q.data)), q.id).update();
        if (q.to.kind() == Recipient.Kind.USER) kakaoToCustomer(q.to.id(), q.kind, locale, q.title, q.body, title, body, q.data);
        hub.send(q.to, q.kind, q.data);
        return true;
    }

    /** Stage two: pushes to the owner's devices, then settles the outbox row. */
    void push(Queued q) {
        String code = tryPush(q);
        if (q.id == null && code != null) LOG.error("push lost: the notification was not queued kind={} code={}", q.kind, code);
        settle(q, code);
    }

    /** Null when done (or nothing to do), else the short failure code kept on the row. */
    private String tryPush(Queued q) {
        Optional<String> role = q.to.ownerRole();
        if (role.isEmpty()) return null;
        // FCM is a transfer abroad: a customer who withdrew overseas transfer gets no push (the inbox still has it).
        if (q.to.kind() == Recipient.Kind.USER) {
            try {
                if (!Consents.overseasAllowed(db, q.to.id())) return null;
            } catch (RuntimeException e) {
                LOG.warn("overseas consent lookup failed kind={} error={}", q.kind, e.toString());
                return "consent_lookup_failed";
            }
        }
        List<String> tokens;
        try {
            tokens = Sql.on(db, "SELECT token FROM push_tokens WHERE owner_role = $1 AND owner_id = $2", role.get(), q.to.id()).query(String.class).list();
        } catch (RuntimeException e) {
            LOG.warn("push token lookup failed kind={} error={}", q.kind, e.toString());
            return "token_lookup_failed";
        }
        if (tokens.isEmpty()) return null;
        String locale = I18n.localeOf(db, q.to);
        String[] text = I18n.notice(db, locale, q.kind, q.title, q.body, q.data);
        try {
            List<String> dead = push.pushCollect(tokens, text[0], text[1], q.data);
            prunePushTokens(role.get(), q.to.id(), dead);
            return null;
        } catch (Push.PushError e) {
            LOG.warn("push failed kind={} error={}", q.kind, e.getMessage());
            return "push_failed";
        }
    }

    /** Closes an attempt on the outbox row: deleted when delivered ({@code code} null), kept with the code for the retry. */
    private void settle(Queued q, String code) {
        if (q.id == null) return;
        try {
            if (code == null) Sql.on(db, "DELETE FROM notification_outbox WHERE id = $1", q.id).update();
            else Sql.on(db, "UPDATE notification_outbox SET last_error = $2 WHERE id = $1", q.id, code).update();
        } catch (RuntimeException e) {
            LOG.warn("outbox row not settled; it will be tried again outbox={} error={}", q.id, e.toString());
        }
    }

    /**
     * One pass of the `notify_outbox` job: retries what a request could not deliver, pushes and texts alike. Rows are
     * claimed with FOR UPDATE SKIP LOCKED and the next-attempt stamp is the lease, so the job runs on every replica and
     * no two work the same row. Returns how many rows were tried.
     */
    public int outboxPass() { return pushPass() + texts.pass(); }

    private record OutboxRow(long id, String role, UUID owner, String kind, String title, String body, Object data, boolean stored, int attempts) {}

    private int pushPass() {
        int tried = 0;
        for (int b = 0; b < SmsOutbox.OUTBOX_MAX_BATCHES; b++) {
            List<OutboxRow> rows = Sql.on(db, """
                    UPDATE notification_outbox SET attempts = attempts + 1, next_attempt_at = now() + make_interval(secs => $1 * power(2, attempts))
                             WHERE id IN (SELECT id FROM notification_outbox WHERE channel = 'push' AND next_attempt_at <= now() ORDER BY next_attempt_at LIMIT $2 FOR UPDATE SKIP LOCKED)
                             RETURNING id, owner_role, owner_id, kind, title, body, data, stored, attempts""",
                    SmsOutbox.OUTBOX_BACKOFF_SECS, (long) SmsOutbox.OUTBOX_BATCH)
                    .query((rs, n) -> new OutboxRow(rs.getLong(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5),
                            rs.getString(6), SerdeJson.parse(rs.getString(7)), rs.getBoolean(8), rs.getInt(9))).list();
            CompletableFuture.allOf(rows.stream().map(r -> CompletableFuture.runAsync(() -> retry(r), Thread::startVirtualThread))
                    .toArray(CompletableFuture[]::new)).join();
            tried += rows.size();
            if (rows.size() < SmsOutbox.OUTBOX_BATCH) break;
        }
        return tried;
    }

    private void retry(OutboxRow r) {
        Recipient to = switch (r.role()) {
            case "customer" -> Recipient.user(r.owner());
            case "pro" -> Recipient.pro(r.owner());
            default -> Recipient.member(r.owner());
        };
        Queued q = new Queued(r.id(), to, r.kind(), r.title(), r.body(), r.data(), r.stored());
        if (r.attempts() > OUTBOX_MAX_ATTEMPTS) {
            LOG.error("notification dropped: retries used up kind={} stored={} retries={}", q.kind, q.stored, OUTBOX_MAX_ATTEMPTS);
            settle(q, null);
            return;
        }
        if (store(q, Instant.now())) push(q);
    }

    /** Drops device tokens the push service no longer accepts (app removed, token rotated). */
    private void prunePushTokens(String role, UUID owner, List<String> dead) {
        if (dead.isEmpty()) return;
        try {
            Sql.on(db, "DELETE FROM push_tokens WHERE token = ANY($1) AND owner_role = $2 AND owner_id = $3", new org.springframework.jdbc.support.SqlArrayValue("text", dead.toArray()), role, owner).update();
        } catch (RuntimeException e) {
            LOG.warn("failed to prune dead push tokens error={}", e.toString());
        }
    }

    /**
     * Transactional alert to a customer by phone. Korean customers get AlimTalk (SMS fallback); other languages get SMS
     * in their own language, because the approved AlimTalk templates are Korean only. Runs off the request path; failures
     * only log.
     */
    private void kakaoToCustomer(UUID user, String kind, String locale, String koTitle, String koBody, String title, String body, Object data) {
        Optional<String> key = Sms.alertKey(kind, data);
        if (key.isEmpty() || providers.integ().solapi().isEmpty()) return;
        Thread.ofVirtual().start(() -> {
            Optional<String> phone;
            try {
                phone = Sql.on(db, "SELECT phone FROM users WHERE id = $1", user).query((rs, n) -> Optional.ofNullable(rs.getString(1))).optional().flatMap(p -> p);
            } catch (RuntimeException e) {
                LOG.warn("customer phone lookup failed kind={} error={}", kind, e.toString());
                return;
            }
            if (phone.isEmpty()) return;
            try {
                SmsOutbox.Message msg = locale.equals("ko")
                        ? new SmsOutbox.Message.Alimtalk(key.get(), Brand.brandNameFor(db, "ko"), koTitle, koBody)
                        : new SmsOutbox.Message.Text(title + "\n" + body);
                texts.send(Optional.of(user), phone.get(), kind, msg);
            } catch (RuntimeException e) {
                LOG.warn("customer message not queued kind={} error={}", kind, e.toString());
            }
        });
    }
}
