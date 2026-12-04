package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Integrations.LockState;
import malkkeum.api.integrations.Integrations.Section;
import malkkeum.api.integrations.Providers;
import malkkeum.api.integrations.SetupProbe;
import malkkeum.api.integrations.SmsOutbox;
import malkkeum.api.integrations.SolapiCheck;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The setup wizard's integration cards: save (merged over the saved values, validated, encrypted), clear, owner
 * unlock and lock, and the connection test. A saved card is locked; an owner unlock lets one save or clear through.
 * rust: routes/setup.rs::{card, put_section, clear_section, unlock_section, lock_section, test_section, probe,
 * gateway_in_use, account_changed, payout_toss_ready, payout_test, may_test, payment_gateways}.
 */
@RestController
public class SetupCards {
    private static final Logger LOG = LoggerFactory.getLogger(SetupCards.class);
    /** An owner unlock lets one save or clear through, then the card locks again. */
    static final double UNLOCK_TTL_SECS = 5 * 60;
    /** How long a finished payment can still be refunded through its gateway (Toss card cancels work for a year). */
    static final int REFUND_WINDOW_DAYS = 365;
    /** rust: checkout_recon.rs::RECON_MAX_AGE_HOURS. */
    static final int RECON_MAX_AGE_HOURS = 24;
    static final String TOSS_BILLING = "tosspayments_billing";
    /** The payment card's secret fields and the payments.provider each one charges and refunds. */
    private static final String[][] TOSS_KEYS = {{"secret_key", Integrations.TOSS}, {"billing_secret_key", TOSS_BILLING}};
    private static final int HTTP_OK = 200;
    private static final int HTTP_BAD_REQUEST = 400;
    private static final int HTTP_UNAUTHORIZED = 401;
    private static final int HTTP_FORBIDDEN = 403;
    private static final int HTTP_NOT_FOUND = 404;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;
    private final Providers providers;

    public SetupCards(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Owner owner, Providers providers) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
        this.providers = providers;
    }

    static Section section(String code) { return Integrations.card(code).orElseThrow(ApiError::notFound); }

    /** Rust's {@code to_rfc3339}: RFC 3339 with a {@code +00:00} offset. */
    static String rfc3339(Instant t) {
        String s = t.toString();
        return s.substring(0, s.length() - 1) + "+00:00";
    }

    /** One card as the wizard shows it. */
    Map<String, Object> card(Section sec, Object lastTest) {
        Map<String, Object> saved = Integrations.loadSection(db, cfg.dataKey(), sec);
        Integrations base = Integrations.fromConfig(cfg);
        List<Object> fields = new ArrayList<>();
        for (Integrations.Field f : Integrations.fields(sec)) {
            Object v = saved.get(f.name());
            Object preview;
            if (f.kind() == Integrations.Kind.TOGGLE) {
                // An unsaved switch shows what it does today (the env default), not "off".
                preview = v instanceof Boolean b ? b : Integrations.toggleDefault(sec, f.name());
            } else {
                preview = v != null ? Integrations.preview(f.kind(), v) : null;
            }
            fields.add(Json.obj("name", f.name(), "kind", f.kind().wire(), "required", f.required(), "set", saved.containsKey(f.name()), "preview", preview));
        }
        boolean env = base.has(sec);
        LockState lock = Integrations.lockState(db, sec);
        String source;
        if (!saved.isEmpty()) source = "console";
        else if (sec == Section.BACKUP && base.backup().isPresent() && base.backup().get().instanceRole().isPresent()) source = "aws_role";
        else if (env) source = "env";
        else source = "none";
        // Toss cards only: the key prefix says whether the saved key moves test or real money.
        String mode = (sec == Section.PAYOUT || sec == Section.TOSS_PAYMENTS) && saved.get("secret_key") instanceof String sk ? Integrations.tossKeyMode(sk) : null;
        return Json.obj("code", sec.code(), "source", source, "configured", !source.equals("none"), "mode", mode, "fields", fields, "last_test", lastTest,
                "locked", lock instanceof LockState.Locked, "unlock_expires_at", lock instanceof LockState.Unlocked u ? rfc3339(u.until()) : null);
    }

    /** {@code payment_gateways} of the overview: {@code [{code, mode}]}, mode "test" while Toss takes payments on test keys. */
    List<Object> paymentGateways() {
        Integrations integ = providers.integ();
        List<Object> out = new ArrayList<>();
        for (String g : integ.paymentGateways(PaymentRoutes.enabledCodes(db), PaymentRoutes.METHODS)) {
            String mode = integ.tossPayments().map(t -> Integrations.tossKeyMode(t.secretKey())).orElse(null);
            out.add(Json.obj("code", g, "mode", mode));
        }
        return out;
    }

    /**
     * Who may run a card's connection test: anyone on a card never saved, the owner on a locked card, and on an open
     * card only the owner who opened it.
     */
    static boolean mayTest(LockState lock, UUID viewer, boolean viewerIsOwner) {
        return switch (lock) {
            case LockState.Unsaved u -> true;
            case LockState.Locked l -> viewerIsOwner;
            case LockState.Unlocked u -> viewerIsOwner && u.by().equals(viewer);
        };
    }

    private static boolean isToss(Map<String, Object> values) { return "toss".equals(values.get("mode")); }

    /** While a card is open only the owner who opened it may change it. */
    private void requireUnlocker(Auth.Caller a, LockState lock) {
        if (!(lock instanceof LockState.Unlocked u)) return;
        if (!u.by().equals(a.id()) || !owner.isOwner(a.id())) throw ApiError.forbidden();
    }

    @PutMapping("/v1/admin/setup/{section}")
    @SuppressWarnings("unchecked")
    public ResponseEntity<byte[]> putSection(HttpServletRequest req, @PathVariable("section") String code) {
        Auth.Caller a = guard.developerRank(req);
        Object input = Body.value(req);
        Section sec = section(code);
        LockState lock = Integrations.lockState(db, sec);
        if (lock instanceof LockState.Locked) throw ApiError.conflict("card_locked");
        requireUnlocker(a, lock);
        if (!(input instanceof Map<?, ?> incoming)) throw ApiError.badRequest("invalid_input");
        Map<String, Object> current = Integrations.loadSection(db, cfg.dataKey(), sec);
        Map<String, Object> merged = Integrations.merge(sec, current, (Map<String, Object>) incoming);
        // Every integration key is the developer's with a password step-up. Refused before the input checks; the
        // single-use token is spent only after them, so a typo does not cost the password.
        boolean moneyCard = sec == Section.TOSS_PAYMENTS || (sec == Section.PAYOUT && isToss(merged));
        guard.checkDeveloper(req, a);
        // Validate against env-only keys so this section stands on its own.
        Integrations base = Integrations.fromConfig(cfg);
        if (sec == Section.PAYOUT) base = base.withPayoutTossReady(payoutTossReady(merged));
        try {
            base.apply(sec, merged);
        } catch (Integrations.Invalid e) {
            throw ApiError.badRequest(e.getMessage());
        }
        guard.developer(req, a);
        // Leaving Toss strands transfers still open at Toss: their sync needs these keys.
        if (sec == Section.PAYOUT && !isToss(merged) && malkkeum.api.jobs.PayoutSync.tossTransfersOpen(db)) throw ApiError.conflict("payout_in_transfer");
        if (accountChanged(sec, current, merged)) throw ApiError.conflict("gateway_account_changed");
        if (sec == Section.TOSS_PAYMENTS) stampPaymentModes(current, merged);
        if (!Integrations.saveSection(db, cfg.dataKey(), sec, merged, a.id())) throw ApiError.conflict("card_locked");
        providers.reload();
        List<Object> gateways = paymentGateways().stream().map(g -> Json.at(g, "code")).toList();
        Ops.audit(db, a.role().asStr(), a.id(), "setup.integration", sec.code(), Json.obj("fields", new ArrayList<>(merged.keySet()), "gateways", gateways));
        // Only the owner reaches a money card save (first save or an unlock), so the owner hears of it.
        if (moneyCard) owner.notify(a.id(), "owner.notice", "돈이 오가는 연동 설정을 저장했어요");
        return Http.json(200, card(sec, null));
    }

    @DeleteMapping("/v1/admin/setup/{section}")
    public ResponseEntity<byte[]> clearSection(HttpServletRequest req, @PathVariable("section") String code) {
        Auth.Caller a = guard.developer(req);
        Section sec = section(code);
        LockState lock = Integrations.lockState(db, sec);
        if (lock instanceof LockState.Locked) throw ApiError.conflict("card_locked");
        if (lock instanceof LockState.Unsaved) return Http.json(200, card(sec, null));
        requireUnlocker(a, lock);
        if (sec == Section.PAYOUT && malkkeum.api.jobs.PayoutSync.tossTransfersOpen(db)) throw ApiError.conflict("payout_in_transfer");
        // The payment card can be cleared, but its keys still serve the rows on it.
        if (sec == Section.TOSS_PAYMENTS) {
            String why = gatewayInUse(Integrations.TOSS, new String[] {Integrations.TOSS, TOSS_BILLING});
            if (why != null) throw ApiError.conflict(why);
        }
        if (sec == Section.TOSS_PAYMENTS) stampPaymentModes(Integrations.loadSection(db, cfg.dataKey(), sec), Map.of());
        // The row stays, locked and empty: a non-owner admin cannot re-save the card without an unlock.
        if (!Integrations.saveSection(db, cfg.dataKey(), sec, Map.of(), a.id())) throw ApiError.conflict("card_locked");
        providers.reload();
        Ops.audit(db, a.role().asStr(), a.id(), "setup.integration_cleared", sec.code(), Map.of());
        return Http.json(200, card(sec, null));
    }

    /**
     * Why clearing the gateway's card would strand money, if it would: checkouts that can still be paid, live saved
     * cards and queued refunds ({@code gateway_in_use}), or refundable payments on its providers.
     */
    String gatewayInUse(String gw, String[] providerCodes) {
        Object[] r = Sql.on(db, """
                SELECT EXISTS (SELECT 1 FROM checkouts WHERE gateway = $1
                                AND (status IN ('pending', 'awaiting_deposit')
                                     OR (status = 'expired' AND created_at > now() - make_interval(hours => $3::int))))
                     OR EXISTS (SELECT 1 FROM payment_methods WHERE gateway = $1 AND deleted_at IS NULL AND billing_key <> '')
                     OR EXISTS (SELECT 1 FROM refund_queue WHERE done_at IS NULL AND provider = ANY($2))
                     -- A subscription charge still open after its card was deleted: reconcile settles it on this gateway.
                     OR EXISTS (SELECT 1 FROM subscription_visits WHERE payment_ref IS NOT NULL AND COALESCE(payment_provider, 'portone') = ANY($2)),
                        EXISTS (SELECT 1 FROM payments WHERE provider = ANY($2) AND status IN ('paid', 'partially_refunded')
                                AND refunded_amount < amount AND created_at > now() - make_interval(days => $4)
                                AND NOT EXISTS (SELECT 1 FROM demo_rows d WHERE d.tbl = 'payments' AND d.row_key = payments.id::text))""",
                gw, providerCodes, RECON_MAX_AGE_HOURS, REFUND_WINDOW_DAYS)
                .query((rs, n) -> new Object[] {rs.getBoolean(1), rs.getBoolean(2)}).single();
        if ((Boolean) r[0]) return "gateway_in_use";
        return (Boolean) r[1] ? "gateway_has_refundable_payments" : null;
    }

    /**
     * Whether re-saving the payment card would send the rows on its gateway to another account: a Toss secret that
     * cannot read its MID's newest payment. A new key of the same account passes. Like is compared with like: a live
     * key cannot read test payments, so only payments made in the new key's mode count, and a move from test to live
     * keys with no live payment yet is allowed. A move from live back to test keys needs a gateway with nothing on it,
     * so real money is never left without the key that refunds it.
     */
    private boolean accountChanged(Section sec, Map<String, Object> current, Map<String, Object> merged) {
        if (sec != Section.TOSS_PAYMENTS) return false;
        for (String[] k : TOSS_KEYS) {
            if (!(current.get(k[0]) instanceof String old)) continue;
            String fresh = merged.get(k[0]) instanceof String s ? s : null;
            if (old.equals(fresh)) continue;
            String oldMode = Integrations.tossKeyMode(old);
            // Billing keys dropped by a mode move (Integrations.merge) go where the card goes.
            String newMode = Integrations.tossKeyMode(fresh != null ? fresh : merged.get("secret_key") instanceof String sk ? sk : "");
            boolean toLive = "test".equals(oldMode) && "live".equals(newMode);
            boolean toTest = "live".equals(oldMode) && "test".equals(newMode);
            // Rows without a mode were made with the key being replaced (stampPaymentModes).
            var newest = Sql.on(db, """
                    SELECT provider_tx_id FROM payments WHERE provider = $1 AND provider_tx_id IS NOT NULL
                       AND COALESCE(provider_mode, $2::text) IS NOT DISTINCT FROM $3::text
                       AND NOT EXISTS (SELECT 1 FROM demo_rows d WHERE d.tbl = 'payments' AND d.row_key = payments.id::text)
                     ORDER BY created_at DESC LIMIT 1""", k[1], oldMode, newMode).query(String.class).optional();
            boolean sameMid;
            if (!toTest && fresh != null && newest.isPresent() && !cfg.devMode()) {
                sameMid = SetupProbe.tossReadsOrder(fresh, newest.get()).orElseThrow(() -> ApiError.unavailable("provider_unreachable"));
            } else if (toLive && newest.isEmpty()) {
                // A first move to live keys: nothing a live key could read yet, and test payments move no real money.
                sameMid = true;
            } else {
                // Nothing to read with the new key: only a gateway with nothing on it may change.
                sameMid = gatewayInUse(Integrations.TOSS, new String[] {Integrations.TOSS, TOSS_BILLING}) == null;
            }
            if (!sameMid) return true;
        }
        return false;
    }

    /**
     * Before a Toss key is replaced or cleared, the payments still without a mode get the mode of the key that made
     * them, so the account check and refunds tell test payments from live ones after a move between test and live keys.
     */
    private void stampPaymentModes(Map<String, Object> current, Map<String, Object> merged) {
        for (String[] k : TOSS_KEYS) {
            if (!(current.get(k[0]) instanceof String old) || old.equals(merged.get(k[0]))) continue;
            String oldMode = Integrations.tossKeyMode(old);
            if (oldMode != null) Sql.on(db, "UPDATE payments SET provider_mode = $2 WHERE provider = $1 AND provider_mode IS NULL", k[1], oldMode).update();
        }
    }

    /** Whether the Toss gate is open for these payout values: switch on and the saved test passed for this key. */
    private boolean payoutTossReady(Map<String, Object> values) {
        Object last = Sql.on(db, "SELECT last_test::text FROM integration_settings WHERE section = $1", Section.PAYOUT.code())
                .query(String.class).optional().map(SerdeJson::parse).orElse(null);
        String secret = values.get("secret_key") instanceof String s ? s : "";
        return Integrations.tossReady(Integrations.tossSwitchOn(db), last, cfg.dataKey(), secret);
    }

    @PostMapping("/v1/admin/setup/{section}/unlock")
    public ResponseEntity<byte[]> unlockSection(HttpServletRequest req, @PathVariable("section") String code) {
        Auth.Caller a = guard.developerRank(req);
        Section sec = section(code);
        try {
            Instant until = tryUnlock(req, a, sec);
            return Http.json(200, Json.obj("unlocked_until", rfc3339(until)));
        } catch (ApiError e) {
            // The caller gets the real reason even when this record cannot be written.
            try {
                Ops.audit(db, a.role().asStr(), a.id(), "setup.unlock_failed", sec.code(), Json.obj("reason", unlockFailureReason(e)));
            } catch (RuntimeException auditError) {
                LOG.error("unlock failure not recorded: {}", auditError.toString());
            }
            throw e;
        }
    }

    private Instant tryUnlock(HttpServletRequest req, Auth.Caller a, Section sec) {
        guard.developer(req, a);
        if (Integrations.lockState(db, sec) instanceof LockState.Unsaved) throw ApiError.conflict("nothing_saved");
        // The window and its audit record commit together: an open window always has a record.
        return tx.execute(s -> {
            java.sql.Timestamp until = Sql.on(db,
                    "UPDATE integration_settings SET unlocked_until = now() + make_interval(secs => $2), unlocked_by = $3 WHERE section = $1 RETURNING unlocked_until",
                    sec.code(), UNLOCK_TTL_SECS, a.id()).query(java.sql.Timestamp.class).optional().orElse(null);
            if (until == null) throw ApiError.conflict("nothing_saved");
            Instant at = until.toInstant();
            Ops.audit(db, a.role().asStr(), a.id(), "setup.unlock", sec.code(), Json.obj("expires_at", rfc3339(at)));
            return at;
        });
    }

    static String unlockFailureReason(ApiError e) {
        return switch (e.status()) {
            case HTTP_FORBIDDEN -> e.code().equals("stepup_required") ? "stepup_required" : "not_owner";
            case HTTP_BAD_REQUEST, 409 -> e.code();
            case 429 -> e.code().equals("rate_limited") ? "rate_limited" : "error";
            case HTTP_UNAUTHORIZED -> "unauthorized";
            default -> "error";
        };
    }

    @PostMapping("/v1/admin/setup/{section}/lock")
    public ResponseEntity<byte[]> lockSection(HttpServletRequest req, @PathVariable("section") String code) {
        Auth.Caller a = guard.admin(req);
        Section sec = section(code);
        Sql.on(db, "UPDATE integration_settings SET unlocked_until = NULL WHERE section = $1", sec.code()).update();
        Ops.audit(db, a.role().asStr(), a.id(), "setup.lock", sec.code(), Map.of());
        return Http.json(200, card(sec, null));
    }

    /** Maps an HTTP status from a provider's check call to the wizard's result code. */
    static Object[] checkResult(int status, int... ok) {
        for (int s : ok) if (s == status) return new Object[] {true, "connected"};
        if (status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN) return new Object[] {false, "invalid_key"};
        return new Object[] {false, "provider_error"};
    }

    private Object[] probe(Section sec) {
        Integrations integ = providers.integ();
        return switch (sec) {
            case TOSS_PAYMENTS -> integ.tossPayments().map(this::tossPaymentsProbe).orElse(new Object[] {false, "not_configured"});
            case PUSH -> {
                if (integ.fcm().isEmpty()) yield new Object[] {false, "not_configured"};
                yield SetupProbe.fcmExchange(pushAccount(), Instant.now().getEpochSecond()) ? new Object[] {true, "connected"} : new Object[] {false, "invalid_key"};
            }
            case BACKUP -> integ.backup().map(c -> {
                try {
                    malkkeum.api.backup.S3.check(c);
                    return new Object[] {true, "connected"};
                } catch (malkkeum.api.backup.S3.Fail e) {
                    return new Object[] {false, e.code()};
                }
            }).orElse(new Object[] {false, "not_configured"});
            case JUSO -> integ.jusoConfmKey().map(k -> switch (SetupProbe.jusoCheck(k)) {
                case CONNECTED -> new Object[] {true, "connected"};
                case INVALID_KEY -> new Object[] {false, "invalid_key"};
                case PROVIDER_ERROR -> new Object[] {false, "provider_error"};
            }).orElse(new Object[] {false, "not_configured"});
            // The vendors call us: a saved card is proven by the first signal it lets in.
            case DELPHICOM, CENTREX, CLEANUS_BRIDGE -> Integrations.loadSection(db, cfg.dataKey(), sec).isEmpty()
                    ? new Object[] {false, "not_configured"} : new Object[] {true, "saved_check_on_first_call"};
            // Login keys can only be proven by a real sign-in from the app.
            default -> integ.has(sec) ? new Object[] {true, "saved_check_in_app"} : new Object[] {false, "not_configured"};
        };
    }

    /** The push service account in use: the saved card's, else the env one. */
    private Object pushAccount() {
        Object saved = Integrations.loadSection(db, cfg.dataKey(), Section.PUSH).get("service_account");
        if (saved instanceof String s) {
            try {
                return SerdeJson.parse(s.strip());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return saved != null ? saved : cfg.fcm().orElse(null);
    }

    /** Checks the window MID's secret, then the billing MID's when one is set. 404 on an order that cannot exist = accepted. */
    private Object[] tossPaymentsProbe(Integrations.TossPayments t) {
        Object[] window = tossProbe(t.secretKey());
        if (!t.billing() || !(Boolean) window[0]) return window;
        String billingSecret = Integrations.loadSection(db, cfg.dataKey(), Section.TOSS_PAYMENTS).get("billing_secret_key") instanceof String s ? malkkeum.api.core.RustStr.trim(s) : "";
        Object[] billing = tossProbe(billingSecret);
        return !(Boolean) billing[0] && "invalid_key".equals(billing[1]) ? new Object[] {false, "billing_invalid_key"} : billing;
    }

    private static Object[] tossProbe(String secret) {
        OptionalInt st = SetupProbe.tossCheck(secret);
        if (st.isEmpty()) return new Object[] {false, "unreachable"};
        // Toss also answers a bad secret with 400 INVALID_API_KEY.
        return st.getAsInt() == HTTP_BAD_REQUEST ? new Object[] {false, "invalid_key"} : checkResult(st.getAsInt(), HTTP_NOT_FOUND);
    }

    /** Toss payouts: GET /v2/balances with the saved secret. The record keeps a key fingerprint, so a new key means a new test. */
    private Map<String, Object> payoutTest() {
        Map<String, Object> saved = Integrations.loadSection(db, cfg.dataKey(), Section.PAYOUT);
        String secret = saved.get("secret_key") instanceof String s ? s : "";
        String modeCode = Integrations.connectedCode(secret);
        Object[] r;
        if (secret.isEmpty()) {
            r = new Object[] {false, "not_configured"};
        } else if (modeCode == null) {
            r = new Object[] {false, "invalid_secret_key"};
        } else {
            OptionalInt st = SetupProbe.payoutBalanceCheck(secret);
            r = st.isPresent() ? checkResult(st.getAsInt(), HTTP_OK) : new Object[] {false, "unreachable"};
        }
        boolean ok = (Boolean) r[0];
        String code = ok && modeCode != null ? modeCode : (String) r[1];
        return Json.obj("ok", ok, "code", code, "key_fp", Integrations.keyFingerprint(cfg.dataKey(), secret), "at", Instant.now().toString());
    }

    /** Optional test body: {@code retry_dead_letters} sends the recent dead-lettered texts again when the Solapi check passes. */
    @JsonNaming(SnakeCaseStrategy.class)
    record TestBody(Boolean retryDeadLetters) {}

    /**
     * Failed texts go out again only when the owner asks and only after the check passed: never into a cause that is
     * still there, and never by any admin on a card that was never saved (Solapi set from the environment).
     */
    static boolean mayRetry(TestBody input, Map<String, Object> record, boolean viewerIsOwner) {
        return viewerIsOwner && input != null && Boolean.TRUE.equals(input.retryDeadLetters()) && Boolean.TRUE.equals(record.get("ok"));
    }

    @PostMapping("/v1/admin/setup/{section}/test")
    public ResponseEntity<byte[]> testSection(HttpServletRequest req, @PathVariable("section") String code) {
        Auth.Caller a = guard.developer(req);
        Section sec = section(code);
        LockState lock = Integrations.lockState(db, sec);
        boolean isOwner = owner.isOwner(a.id());
        if (!mayTest(lock, a.id(), isOwner)) throw ApiError.forbidden();
        TestBody input = Body.optional(req, TestBody.class);
        Map<String, Object> record;
        if (sec == Section.PAYOUT) {
            record = payoutTest();
        } else if (sec == Section.SOLAPI) {
            record = providers.integ().solapi().map(s -> SolapiCheck.run(db, s))
                    .orElseGet(() -> Json.obj("ok", false, "code", "not_configured"));
            if (mayRetry(input, record, isOwner)) record.put("retried", SmsOutbox.revive(db));
            record.put("dead_letters", SmsOutbox.revivableCount(db));
            record.put("at", Instant.now().toString());
        } else {
            Object[] r = probe(sec);
            record = Json.obj("ok", r[0], "code", r[1], "at", Instant.now().toString());
        }
        // The saved payout pass is what opens Toss: a failed check must not replace it. The failure is still answered,
        // audited and kept as last_check, so the card shows it.
        boolean keepsPass = sec == Section.PAYOUT && !Boolean.TRUE.equals(record.get("ok"));
        Object stored = Sql.on(db, """
                UPDATE integration_settings SET last_check = $2, last_test = CASE WHEN $3 THEN last_test ELSE $2 END
                 WHERE section = $1 RETURNING last_test::text""", sec.code(), Sql.jsonb(record), keepsPass)
                .query((rs, n) -> rs.getString(1)).optional().map(t -> t == null ? null : SerdeJson.parse(t)).orElse(null);
        Ops.audit(db, a.role().asStr(), a.id(), "setup.test", sec.code(), record);
        Map<String, Object> body = new TreeMap<>(record);
        body.put("last_test", stored);
        return Http.json(200, body);
    }
}
