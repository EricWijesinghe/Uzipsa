package malkkeum.api.privacy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.SocialUnlink;
import malkkeum.api.jobs.Retention;
import malkkeum.api.routes.Util;
import malkkeum.api.routes.WaitlistOffers;
import malkkeum.api.security.Crypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The customer's consents, the 열람 export and account deletion (PIPA 파기). rust: privacy.rs (latest, effective,
 * consent_state, update_consents, export_doc, delete_account and its steps, revoke_billing_key).
 */
@Component
public class Privacy {
    private static final Logger LOG = LoggerFactory.getLogger(Privacy.class);
    public static final String CONSENT_VERSION = "2026-11-17";
    /** (kind, required). Overseas transfer is required at sign-up for push but withdrawable. */
    static final String[][] CONSENTS = {{"terms", "true"}, {"privacy", "true"}, {"overseas_transfer", "false"}, {"marketing", "false"}, {"location", "false"}};
    public static final String LOCATION = "location";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final SocialUnlink unlink;
    private final WaitlistOffers waitlist;

    private final BillingKeys billingKeys;

    public Privacy(JdbcClient db, TransactionTemplate tx, Config cfg, SocialUnlink unlink, WaitlistOffers waitlist, BillingKeys billingKeys) {
        this.billingKeys = billingKeys;
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.unlink = unlink;
        this.waitlist = waitlist;
    }

    record Latest(String kind, String version, boolean granted, Instant createdAt) {}

    /** Latest row of each consent kind for a customer. */
    static List<Latest> latest(JdbcClient db, UUID user) {
        return Sql.on(db, "SELECT DISTINCT ON (kind) kind, version, granted, created_at FROM user_consents WHERE user_id = $1 ORDER BY kind, created_at DESC, id DESC", user)
                .query((rs, n) -> new Latest(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getObject(4, OffsetDateTime.class).toInstant())).list();
    }

    /** A consent counts only if it was given for the current policy version. */
    static boolean effective(List<Latest> rows, String kind) {
        return rows.stream().anyMatch(r -> r.kind().equals(kind) && r.granted() && r.version().equals(CONSENT_VERSION));
    }

    static Map<String, Object> stateOf(List<Latest> rows) {
        List<Object> items = new ArrayList<>();
        boolean missingRequired = false;
        for (String[] c : CONSENTS) {
            boolean required = Boolean.parseBoolean(c[1]);
            boolean granted = effective(rows, c[0]);
            Instant at = rows.stream().filter(r -> r.kind().equals(c[0])).map(Latest::createdAt).findFirst().orElse(null);
            items.add(Json.obj("kind", c[0], "required", required, "granted", granted, "granted_at", at == null ? null : at.toString()));
            if (required && !granted) missingRequired = true;
        }
        // Overseas transfer granted for an older policy text is asked again rather than lapsing.
        boolean staleOverseas = rows.stream().anyMatch(r -> r.kind().equals("overseas_transfer") && r.granted() && !r.version().equals(CONSENT_VERSION));
        return Json.obj("version", CONSENT_VERSION, "items", items, "reconsent_required", staleOverseas || missingRequired);
    }

    public Map<String, Object> consentState(UUID user) { return stateOf(latest(db, user)); }

    /** One consent answer as the app sends it. */
    public record Change(String kind, boolean granted, String version) {}

    /** Records the customer's choices; the required consents must still be granted afterwards (unless only location changes). */
    public Map<String, Object> updateConsents(UUID user, List<Change> consents) {
        if (consents.isEmpty() || consents.size() > CONSENTS.length) throw ApiError.badRequest("invalid_consents");
        List<String> kinds = java.util.Arrays.stream(CONSENTS).map(c -> c[0]).toList();
        for (int i = 0; i < consents.size(); i++) {
            Change c = consents.get(i);
            if (!kinds.contains(c.kind())) throw ApiError.badRequest("invalid_consent_kind");
            if (!c.version().equals(CONSENT_VERSION)) throw ApiError.badRequest("stale_consent_version");
            for (int j = 0; j < i; j++) if (consents.get(j).kind().equals(c.kind())) throw ApiError.badRequest("duplicate_consent_kind");
        }
        List<Latest> rows = new ArrayList<>(latest(db, user));
        for (Change c : consents) {
            rows.removeIf(r -> r.kind().equals(c.kind()));
            rows.add(new Latest(c.kind(), c.version(), c.granted(), Instant.now()));
        }
        boolean locationOnly = consents.stream().allMatch(c -> c.kind().equals(LOCATION));
        boolean missing = java.util.Arrays.stream(CONSENTS).anyMatch(c -> Boolean.parseBoolean(c[1]) && !effective(rows, c[0]));
        if (!locationOnly && missing) throw ApiError.badRequest("required_consent");
        tx.executeWithoutResult(s -> {
            for (Change c : consents) {
                Sql.on(db, "INSERT INTO user_consents (user_id, kind, version, granted) VALUES ($1,$2,$3,$4)", user, c.kind(), c.version(), c.granted()).update();
            }
        });
        return consentState(user);
    }

    /** 열람 요구: everything the service holds about the customer, without credentials, gateway keys or other customers' data. */
    public Object exportDoc(UUID user) {
        return SerdeJson.parse(Sql.on(db, EXPORT_SQL, user).query(String.class).single());
    }

    static final String EXPORT_SQL = """
            SELECT jsonb_build_object(
                      'exported_at', now(),
                      'profile', (SELECT jsonb_build_object('phone', phone, 'name', name, 'email', email, 'locale', locale, 'created_at', created_at, 'identity_verified_at', identity_verified_at) FROM users WHERE id = $1),
                      'consents', (SELECT COALESCE(jsonb_agg(jsonb_build_object('kind', kind, 'version', version, 'granted', granted, 'at', created_at) ORDER BY created_at), '[]'::jsonb) FROM user_consents WHERE user_id = $1),
                      'addresses', (SELECT COALESCE(jsonb_agg(jsonb_build_object('kind', kind, 'label', label, 'road_address', road_address, 'detail', detail, 'district_code', district_code, 'size_pyeong', size_pyeong, 'household', household, 'created_at', created_at) ORDER BY created_at), '[]'::jsonb) FROM addresses WHERE user_id = $1 AND deleted_at IS NULL),
                      'payment_methods', (SELECT COALESCE(jsonb_agg(jsonb_build_object('provider', provider, 'display_name', display_name, 'created_at', created_at) ORDER BY created_at), '[]'::jsonb) FROM payment_methods WHERE user_id = $1 AND deleted_at IS NULL),
                      'coupons', (SELECT COALESCE(jsonb_agg(jsonb_build_object('name', name, 'amount', amount, 'service_code', service_code, 'issued_at', issued_at, 'expires_at', expires_at, 'used', used_booking_id IS NOT NULL) ORDER BY issued_at), '[]'::jsonb) FROM coupons WHERE user_id = $1),
                      'bookings', (SELECT COALESCE(jsonb_agg(jsonb_build_object('number', number, 'service_code', service_code, 'visit_date', visit_date, 'start_hour', start_hour, 'status', status, 'address', address, 'answers', answers, 'final_price', final_price, 'paid_amount', paid_amount, 'created_at', created_at, 'depositor_name', depositor_name, 'visit_notes', visit_notes, 'contract_snapshot', contract_snapshot, 'intake_answers', intake_answers) ORDER BY created_at), '[]'::jsonb) FROM bookings WHERE user_id = $1),
                      'notifications', (SELECT COALESCE(jsonb_agg(jsonb_build_object('kind', kind, 'data', data, 'created_at', created_at) ORDER BY created_at DESC), '[]'::jsonb) FROM (SELECT kind, data, created_at FROM notifications WHERE owner_role = 'customer' AND owner_id = $1 ORDER BY created_at DESC LIMIT 500) n),
                      'subscriptions', (SELECT COALESCE(jsonb_agg(jsonb_build_object('service_code', s.service_code, 'unit_index', s.unit_index, 'address', (SELECT a.road_address FROM addresses a WHERE a.id = s.address_id), 'cadence_weeks', s.cadence_weeks, 'weekday', s.weekday, 'start_hour', s.start_hour, 'status', s.status, 'paused_reason', s.paused_reason, 'created_at', s.created_at, 'cancelled_at', s.cancelled_at) ORDER BY s.created_at), '[]'::jsonb) FROM subscriptions s WHERE s.user_id = $1),
                      'waitlist', (SELECT COALESCE(jsonb_agg(jsonb_build_object('service_code', w.service_code, 'visit_date', w.visit_date, 'start_hour', w.start_hour, 'end_hour', w.end_hour, 'status', w.status, 'body', w.body, 'joined_at', w.joined_at) ORDER BY w.joined_at), '[]'::jsonb) FROM waitlist_entries w WHERE w.user_id = $1),
                      'reviews', (SELECT COALESCE(jsonb_agg(jsonb_build_object('booking_id', r.booking_id, 'rating', r.rating, 'body', r.body, 'photos', r.photos, 'created_at', r.created_at) ORDER BY r.created_at), '[]'::jsonb) FROM reviews r WHERE r.user_id = $1),
                      'chat_messages', (SELECT COALESCE(jsonb_agg(jsonb_build_object('thread_id', m.thread_id, 'kind', m.kind, 'body', m.body, 'created_at', m.created_at) ORDER BY m.created_at), '[]'::jsonb) FROM chat_messages m WHERE m.sender = 'customer' AND m.sender_id = $1),
                      'uploads', (SELECT COALESCE(jsonb_agg(jsonb_build_object('bytes', u.bytes, 'created_at', u.created_at) ORDER BY u.created_at), '[]'::jsonb) FROM uploads u WHERE u.owner_role = 'customer' AND u.owner_id = $1),
                      'points', (SELECT COALESCE(jsonb_agg(jsonb_build_object('kind', p.kind, 'amount', p.amount, 'expires_at', p.expires_at, 'booking_id', p.booking_id, 'reason', p.reason, 'created_at', p.created_at) ORDER BY p.created_at), '[]'::jsonb) FROM points_ledger p WHERE p.user_id = $1),
                      'tips', (SELECT COALESCE(jsonb_agg(jsonb_build_object('booking_id', t.booking_id, 'amount', t.amount, 'created_at', t.created_at) ORDER BY t.created_at), '[]'::jsonb) FROM booking_tips t WHERE t.user_id = $1),
                      'cash_receipts', (SELECT COALESCE(jsonb_agg(jsonb_build_object('purpose', c.purpose, 'identity_type', c.identity_type, 'identity_last4', c.identity_last4, 'state', c.state, 'issue_number', c.issue_number, 'receipt_url', c.receipt_url, 'created_at', c.created_at) ORDER BY c.created_at), '[]'::jsonb) FROM cash_receipts c JOIN checkouts k ON k.id = c.checkout_id WHERE k.user_id = $1),
                      'tax_invoice_requests', (SELECT COALESCE(jsonb_agg(jsonb_build_object('business_number', t.business_number, 'company_name', t.company_name, 'representative', t.representative, 'business_type', t.business_type, 'business_item', t.business_item, 'address', t.address, 'email', t.email, 'state', t.state, 'issued_on', t.issued_on, 'created_at', t.created_at) ORDER BY t.created_at), '[]'::jsonb) FROM tax_invoice_requests t JOIN checkouts k ON k.id = t.checkout_id WHERE k.user_id = $1),
                      'referrals', (SELECT COALESCE(jsonb_agg(jsonb_build_object('role', r.role, 'state', r.state, 'created_at', r.created_at, 'rewarded_at', r.rewarded_at) ORDER BY r.created_at), '[]'::jsonb) FROM (SELECT 'referrer' AS role, state, created_at, rewarded_at FROM referrals WHERE referrer_id = $1 UNION ALL SELECT 'referred', state, created_at, rewarded_at FROM referrals WHERE referred_user_id = $1) r),
                      'checkouts', (SELECT COALESCE(jsonb_agg(jsonb_build_object('kind', k.kind, 'booking', (SELECT b.number FROM bookings b WHERE b.id = k.booking_id), 'method', k.method, 'amount', k.amount, 'points', k.points, 'status', k.status, 'refund_reason', k.refund_reason, 'created_at', k.created_at) ORDER BY k.created_at), '[]'::jsonb) FROM checkouts k WHERE k.user_id = $1),
                      'payments', (SELECT COALESCE(jsonb_agg(jsonb_build_object('booking', b.number, 'kind', p.kind, 'amount', p.amount, 'status', p.status, 'refunded_amount', p.refunded_amount, 'provider', p.provider, 'created_at', p.created_at) ORDER BY p.created_at), '[]'::jsonb) FROM payments p JOIN bookings b ON b.id = p.booking_id WHERE b.user_id = $1),
                      'refunds', (SELECT COALESCE(jsonb_agg(jsonb_build_object('amount', r.amount, 'requested_at', r.created_at, 'done_at', r.done_at) ORDER BY r.created_at), '[]'::jsonb) FROM refund_queue r JOIN checkouts k ON k.id = r.checkout_id WHERE k.user_id = $1),
                      'reports', (SELECT COALESCE(jsonb_agg(jsonb_build_object('kind', c.kind, 'booking', (SELECT b.number FROM bookings b WHERE b.id = c.booking_id), 'summary', c.summary, 'photos', c.photos, 'status', c.status, 'created_at', c.created_at, 'resolved_at', c.resolved_at) ORDER BY c.created_at), '[]'::jsonb) FROM cases c WHERE c.reporter_role = 'customer' AND c.reporter_id = $1),
                      'marketing_sends', (SELECT COALESCE(jsonb_agg(jsonb_build_object('campaign', (SELECT g.name FROM campaigns g WHERE g.id = m.campaign_id), 'channel', m.channel, 'status', m.status, 'created_at', m.created_at) ORDER BY m.created_at), '[]'::jsonb) FROM marketing_sends m WHERE m.user_id = $1),
                      'leads', (SELECT COALESCE(jsonb_agg(jsonb_build_object('kind', l.kind, 'name', l.name, 'payload', l.payload, 'status', l.status, 'created_at', l.created_at) ORDER BY l.created_at), '[]'::jsonb) FROM leads l WHERE l.phone = (SELECT phone FROM users WHERE id = $1)),
                      'chat_replies', (SELECT COALESCE(jsonb_agg(jsonb_build_object('thread_id', m.thread_id, 'sender', m.sender, 'kind', m.kind, 'body', m.body, 'created_at', m.created_at) ORDER BY m.created_at), '[]'::jsonb) FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id WHERE t.audience = 'customer' AND t.user_id = $1 AND m.sender <> 'customer')
                    )""";

    /** Revokes one saved card's key at its gateway; fails closed. rust: privacy.rs::revoke_billing_key. */
    public void revokeBillingKey(UUID method, String gateway, String stored) { billingKeys.revoke(method, gateway, stored); }

    /**
     * Account deletion: anonymises the user row and removes contact data, sign-in identities, addresses, devices,
     * notifications, uploads, gateway keys, review text and photos, waitlist places; ends subscriptions. Safe to run twice.
     */
    public void deleteAccount(UUID user) {
        record Key(UUID id, String stored, String gateway) {}
        for (Key k : Sql.on(db, "SELECT id, billing_key, gateway FROM payment_methods WHERE user_id = $1 AND billing_key <> ''", user)
                .query((rs, n) -> new Key(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))).list()) {
            revokeBillingKey(k.id(), k.gateway(), k.stored());
        }
        record Done(List<SocialUnlink.Link> links, List<Object[]> offered) {}
        Optional<Done> done = tx.execute(s -> {
            List<SocialUnlink.Link> links = SocialUnlink.links(db, cfg.dataKey(), "customer", user);
            // Already anonymised (a replayed Apple notification, or a concurrent deletion): nothing left to do.
            if (!anonymiseUserRow(user)) {
                s.setRollbackOnly();
                return Optional.<Done>empty();
            }
            pseudonymiseReferralPhone(user);
            removeSignInAndDevices(user);
            List<Object[]> offered = endCommitments(user);
            clearCustomerContent(user);
            Retention.pseudonymiseClosedBookings(db, user);
            return Optional.of(new Done(links, offered));
        });
        if (done.isEmpty()) return;
        // Network and disk work after commit: no row lock is held across it.
        unlink.unlink("customer", user, done.get().links());
        deleteUploads(user);
        for (Object[] o : done.get().offered()) {
            Util.bestEffort("waitlist offer on account deletion", () -> waitlist.offerForSlot((LocalDate) o[0], (Short) o[1]));
        }
    }

    /** Clears the login codes and the contact data on the user row. False when the row was already anonymised. */
    boolean anonymiseUserRow(UUID user) {
        Sql.on(db, "DELETE FROM otp_codes WHERE phone = (SELECT phone FROM users WHERE id = $1)", user).update();
        // Lead forms left with the same number (migration 9151) go with the account.
        Sql.on(db, "DELETE FROM leads WHERE phone = (SELECT phone FROM users WHERE id = $1)", user).update();
        // Their calls (migration 9301) stay counted as withheld calls but lose the number, the memos, the raw signals and the
        // desk's recording names (9330, they can carry the number).
        Sql.on(db, """
                WITH c AS (SELECT id FROM calls WHERE caller = (SELECT phone FROM users WHERE id = $1)),
                     e AS (DELETE FROM call_events WHERE call_id IN (SELECT id FROM c)),
                     r AS (DELETE FROM call_memo_revisions WHERE call_id IN (SELECT id FROM c)),
                     m AS (DELETE FROM call_memos WHERE call_id IN (SELECT id FROM c)),
                     g AS (DELETE FROM call_recordings WHERE call_id IN (SELECT id FROM c))
                UPDATE calls SET caller = NULL WHERE id IN (SELECT id FROM c)""", user).update();
        return Sql.on(db, """
                UPDATE users SET deleted_at = now(), name = '', email = NULL, phone = 'deleted:' || id::text, ci_hash = NULL,
                         identity_verified_at = NULL, referral_code = NULL, acquisition = NULL WHERE id = $1 AND deleted_at IS NULL""", user).update() > 0;
    }

    void pseudonymiseReferralPhone(UUID user) {
        Optional<String> phone = Sql.on(db, "SELECT referred_phone FROM referrals WHERE referred_user_id = $1 AND referred_phone NOT LIKE 'hmac:%' FOR UPDATE", user)
                .query(String.class).optional();
        phone.ifPresent(p -> Sql.on(db, "UPDATE referrals SET referred_phone = $2 WHERE referred_user_id = $1", user, Crypto.phoneDigest(cfg.dataKey(), p)).update());
    }

    void removeSignInAndDevices(UUID user) {
        Sql.on(db, "DELETE FROM user_identities WHERE role = 'customer' AND subject_id = $1", user).update();
        Sql.on(db, "DELETE FROM identity_sessions WHERE user_id = $1", user).update();
        Sql.on(db, "DELETE FROM billing_issues WHERE user_id = $1", user).update();
        Sql.on(db, "DELETE FROM push_tokens WHERE owner_role = 'customer' AND owner_id = $1", user).update();
        Sql.on(db, "DELETE FROM notifications WHERE owner_role = 'customer' AND owner_id = $1", user).update();
        Sql.on(db, "DELETE FROM notification_outbox WHERE owner_role = 'customer' AND owner_id = $1", user).update();
        Sql.on(db, "UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND revoked_at IS NULL", user).update();
    }

    /** Ends subscriptions, planned visits and waitlist places. Returns the offered seats (date, hour) to re-offer after commit. */
    List<Object[]> endCommitments(UUID user) {
        Sql.on(db, """
                UPDATE subscriptions SET status = 'cancelled', paused_reason = NULL, cancelled_at = now(), updated_at = now()
                         WHERE user_id = $1 AND status <> 'cancelled'""", user).update();
        Sql.on(db, """
                UPDATE subscription_visits SET state = 'cancelled', updated_at = now()
                         WHERE state = 'planned' AND subscription_id IN (SELECT id FROM subscriptions WHERE user_id = $1)""", user).update();
        List<Object[]> offered = Sql.on(db, "UPDATE waitlist_entries SET status = 'cancelled' WHERE user_id = $1 AND status = 'offered' RETURNING visit_date, start_hour", user)
                .query((rs, n) -> new Object[] {rs.getObject(1, LocalDate.class), rs.getShort(2)}).list();
        Sql.on(db, "UPDATE waitlist_entries SET status = 'cancelled' WHERE user_id = $1 AND status = 'waiting'", user).update();
        // The booking request snapshot holds the address and notes.
        Sql.on(db, "UPDATE waitlist_entries SET body = '{}'::jsonb WHERE user_id = $1", user).update();
        return offered;
    }

    void clearCustomerContent(UUID user) {
        // Unsettled checkouts may still be paid (late deposit), so their draft stays until retention clears it.
        Sql.on(db, """
                UPDATE checkouts SET draft = NULL, virtual_account = NULL
                         WHERE user_id = $1 AND status IN ('failed','cancelled','refunded') AND (draft IS NOT NULL OR virtual_account IS NOT NULL)""", user).update();
        Sql.on(db, "UPDATE reviews SET body = '', photos = '[]'::jsonb WHERE user_id = $1", user).update();
        Sql.on(db, "UPDATE addresses SET label = '', road_address = '', detail = '', deleted_at = COALESCE(deleted_at, now()) WHERE user_id = $1", user).update();
        Sql.on(db, "DELETE FROM addresses a WHERE a.user_id = $1 AND NOT EXISTS (SELECT 1 FROM subscriptions s WHERE s.address_id = a.id)", user).update();
        Sql.on(db, "UPDATE payment_methods SET deleted_at = COALESCE(deleted_at, now()), billing_key = '', billing_key_digest = NULL, display_name = '' WHERE user_id = $1", user).update();
        Sql.on(db, "UPDATE chat_messages SET sender_id = NULL WHERE sender = 'customer' AND sender_id = $1", user).update();
    }

    /** The customer's uploaded photos: file first, then its row, so a failed removal is retried by a second run. */
    void deleteUploads(UUID user) {
        record F(UUID id, String file) {}
        for (F f : Sql.on(db, "SELECT id, file FROM uploads WHERE owner_role = 'customer' AND owner_id = $1", user)
                .query((rs, n) -> new F(rs.getObject(1, UUID.class), rs.getString(2))).list()) {
            try {
                Files.delete(cfg.uploadDir().resolve(f.file()));
            } catch (NoSuchFileException gone) {
                // already removed
            } catch (IOException e) {
                LOG.warn("upload not removed on account deletion user={} error={}", user, e.toString());
                continue;
            }
            Sql.on(db, "DELETE FROM uploads WHERE id = $1", f.id()).update();
        }
    }
}
