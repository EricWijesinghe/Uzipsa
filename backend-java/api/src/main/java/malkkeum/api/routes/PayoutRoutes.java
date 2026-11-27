package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Body;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Paging;
import malkkeum.api.core.Query;
import malkkeum.api.core.RustStr;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.PayoutProvider;
import malkkeum.api.integrations.ProviderError;
import malkkeum.api.routes.Payout.Action;
import malkkeum.api.routes.Payout.State;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.Replayable;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import malkkeum.domain.Won;
import malkkeum.domain.tax.Tax;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Console: partner payouts. requested to sent to paid, or failed (retryable). Transitions live in {@link Payout}; every
 * change runs in one transaction on a locked row, so a payout can be paid at most once and a settlement is marked paid
 * only together with its payout. rust: routes/payouts.rs (mounted from admin_content.rs under /v1/admin/settlements).
 */
@RestController
public class PayoutRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(PayoutRoutes.class);
    static final int REASON_MAX = 200;
    /** Failure reason the console shows as it is. */
    static final String OWNER_NOT_SENT = "소유자 확인: 송금되지 않음";
    /** Rows for a run of payouts picked by id: all of them, however many. */
    static final long BY_IDS_LIMIT = 1000;
    private static final int REGISTRATION_DIGITS = 10;
    private static final int PHONE_MIN = 10;
    private static final int PHONE_MAX = 11;
    private static final int ACCOUNT_MAX_BYTES = 14;
    private static final int HOLDER_MAX_CHARS = 50;
    private static final int SIMPLE_ID_PREFIX = 12;
    /** rust: realtime.rs::OUTBOX_GRACE_SECS. */
    private static final double OUTBOX_GRACE_SECS = 60.0;

    /**
     * Settlements due by the date that no payout covers yet, grouped per verified pro. Runs under an advisory lock, so
     * two clicks cannot create two payouts for the same settlements. A pro who already has a requested or sent payout
     * for the date is skipped (the partial unique index), not an error.
     */
    static final String CREATE_SQL = """

            WITH due AS (
              SELECT st.id AS settlement_id, st.pro_id, st.net FROM settlements st
              WHERE st.state = 'pending' AND st.payout_date <= $1 AND st.payout_id IS NULL
                AND st.pro_id IN (SELECT pro_id FROM payout_accounts WHERE verified_at IS NOT NULL)
            ),
            sums AS (
              SELECT d.pro_id, pr.tax_type, sum(d.net)::bigint AS amount, count(*)::int AS items
              FROM due d JOIN pros pr ON pr.id = d.pro_id GROUP BY d.pro_id, pr.tax_type
            ),
            ins AS (
              INSERT INTO payouts (pro_id, payout_date, amount, items, provider, state, bank, holder, account_enc, account_last4, tax_type)
              SELECT s.pro_id, $1, s.amount, s.items, $2, 'requested', pa.bank, pa.holder, pa.account_enc, pa.account_last4, s.tax_type
              FROM sums s JOIN payout_accounts pa ON pa.pro_id = s.pro_id
              ON CONFLICT (pro_id, payout_date) WHERE state IN ('requested', 'sent') DO NOTHING
              RETURNING id, pro_id
            ),
            linked AS (
              UPDATE settlements st SET payout_id = ins.id FROM due d JOIN ins ON ins.pro_id = d.pro_id
              WHERE st.id = d.settlement_id AND st.payout_id IS NULL
              RETURNING st.id
            )
            SELECT id FROM ins""";

    /** Payout rows for the console. Account numbers are never included here (see revealAccount). */
    static final String LIST_SQL = """
            SELECT COALESCE(jsonb_agg(x ORDER BY x.created_at DESC, x.id DESC), '[]') FROM (
              SELECT p.id, p.pro_id, pr.name AS pro_name, pr.team_name, p.payout_date, p.amount, p.items, p.provider, p.state,
                     p.bank, p.account_last4, p.attempts, p.failure_reason, p.provider_transfer_id, p.created_at, p.paid_at, p.tax_type
              FROM payouts p JOIN pros pr ON pr.id = p.pro_id
              WHERE ($1::text IS NULL OR p.state = $1) AND ($2::uuid[] IS NULL OR p.id = ANY($2))
                AND ($3::timestamptz IS NULL OR (p.created_at, p.id) < ($3, $4))
              ORDER BY p.created_at DESC, p.id DESC LIMIT $5) x""";

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;
    private final PayoutProvider provider;

    public PayoutRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Owner owner, PayoutProvider provider) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
        this.provider = provider;
    }

    /** {@code #[serde(deny_unknown_fields)]}. */
    record RunPayouts(@Req LocalDate date) {}

    record ActionBody(String reason) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record TaxTypeBody(@Req String taxType) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record SellerInput(@Req String businessType, String name, String representative, String registrationNo, @Req String email, @Req String phone) {}

    /** A locked payout row. */
    record Row(UUID proId, LocalDate payoutDate, long amount, String taxType, String provider, String state, String bank, String holder,
            String accountEnc, String idempotencyKey, String providerTransferId, String failureReason, String tossRef, Instant ownerNotSentAt,
            String tossMemo) {
        /**
         * The refPayoutId Toss knows this payout by: the payout id until Toss definitively failed a transfer, then
         * {@code <id>-<sends so far>} (Toss never accepts a refPayoutId twice).
         */
        String tossRef(UUID id) { return tossRef != null ? tossRef : id.toString(); }

        State st() { return State.parse(state).orElse(State.FAILED); }

        /** A Toss transfer that may already exist at the provider: sent, or requested after an ambiguous send error. */
        boolean awaitingProvider() { return atProvider(state, failureReason); }

        /** Toss may hold an earlier send under the current key and reference. */
        boolean earlierSendUnsettled() { return failureReason != null || ownerNotSentAt != null; }
    }

    /** True when a batch may already exist at Toss. A declined or failed batch never moved money. */
    static boolean atProvider(String state, String failure) {
        return state.equals("sent") || (state.equals("requested") && failure != null);
    }

    private static <T> T body(HttpServletRequest req, Class<T> type, boolean strict) {
        Body.Parsed p = Body.struct(req, type);
        if (strict) Body.denyUnknown(p, type);
        T v = Body.bind(p.node(), type);
        p.end();
        return v;
    }

    private void stepUp(HttpServletRequest req, Auth.Caller a) {
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
    }

    static OffsetDateTime utc(Instant t) { return t == null ? null : t.atOffset(ZoneOffset.UTC); }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> rows(String state, UUID[] ids, Paging.TsId after, long limit) {
        String v = Sql.on(db, LIST_SQL, state, ids, utc(after.ts()), after.id(), limit).query(String.class).single();
        return (List<Map<String, Object>>) SerdeJson.parse(v);
    }

    /** Newest first; keyset cursor over (created_at, id). */
    @GetMapping("/v1/admin/settlements/payouts")
    public ResponseEntity<byte[]> listPayouts(HttpServletRequest req) {
        guard.admin(req);
        Query q = Query.parse(req.getQueryString());
        String state = q.opt("state").orElse(null);
        long limit = Paging.pageLimit(q);
        Paging.TsId after = Paging.tsIdCursor(q.opt("cursor").orElse(null));
        List<Map<String, Object>> items = rows(state, null, after, limit);
        items.forEach(PayoutRoutes::addSplit);
        return Paging.paged(items, limit, r -> r,
                r -> Paging.encodeCursor(r.get("created_at") instanceof String s ? s : "", r.get("id") instanceof String s ? s : ""));
    }

    /** Adds gross / withholding / net to a payout row; {@code amount} is the gross settlement total. */
    static void addSplit(Map<String, Object> p) {
        String taxType = p.get("tax_type") instanceof String s ? s : "untracked";
        long amount = p.get("amount") instanceof Long n ? n : 0;
        Tax.Withholding split = Tax.payoutWithholding(taxType, new Won(amount));
        p.put("income_tax", split.incomeTax().value());
        p.put("local_tax", split.localTax().value());
        p.put("net", split.net().value());
    }

    /** The owner classifies a partner for withholding. Affects payouts created after this, never ones already made. */
    @PostMapping("/v1/admin/settlements/partners/{proId}/tax-type")
    public ResponseEntity<byte[]> setTaxType(HttpServletRequest req, @PathVariable("proId") String proText) {
        Auth.Caller a = guard.admin(req);
        UUID pro = AuthRoutes.pathUuid(proText);
        TaxTypeBody b = body(req, TaxTypeBody.class, false);
        stepUp(req, a);
        if (!b.taxType().equals("freelancer") && !b.taxType().equals("business")) throw ApiError.badRequest("tax_type");
        if (Sql.on(db, "UPDATE pros SET tax_type = $2 WHERE id = $1", pro, b.taxType()).update() == 0) throw ApiError.notFound();
        Ops.audit(db, "staff", a.id(), "pro.tax_type", pro.toString(), Json.obj("tax_type", b.taxType()));
        return Http.json(200, Json.obj("tax_type", b.taxType()));
    }

    /** Creates one requested payout per pro for everything due by the date. Future dates are refused. */
    @PostMapping("/v1/admin/settlements/run-payouts")
    public ResponseEntity<byte[]> runPayouts(HttpServletRequest req) {
        Auth.Caller a = guard.admin(req);
        RunPayouts r = body(req, RunPayouts.class, true);
        stepUp(req, a);
        if (r.date().isAfter(RustTime.todayKst())) throw ApiError.badRequest("future_date");
        String mode = provider.payoutMode();
        List<UUID> ids = tx.execute(s -> {
            db.sql("SELECT pg_advisory_xact_lock(hashtext('payout_run'))").query().singleColumn();
            return Sql.on(db, CREATE_SQL, r.date(), mode).query(UUID.class).list();
        });
        Ops.audit(db, "staff", a.id(), "payout.request", r.date().toString(), Json.obj("payouts", (long) ids.size()));
        return Http.json(200, rows(null, ids.toArray(UUID[]::new), new Paging.TsId(null, null), BY_IDS_LIMIT));
    }

    /** Bank details for a manual transfer. Every reveal is audit-logged and never cached. */
    @GetMapping("/v1/admin/settlements/payouts/{id}/account")
    public ResponseEntity<byte[]> revealAccount(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        stepUp(req, a);
        // The read and its audit row share one transaction: no row is released unless the reveal is recorded.
        Map<String, Object> body = tx.execute(s -> {
            Object[] r = Sql.on(db, "SELECT bank, holder, account_enc, amount, tax_type FROM payouts WHERE id = $1", id)
                    .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5)}).single();
            String account = Crypto.decrypt(cfg.dataKey(), Crypto.Aad.PAYOUT_ACCOUNT, (String) r[2])
                    .orElseThrow(() -> ApiError.internal("cannot decrypt payout account", null));
            Ops.audit(db, "staff", a.id(), "payout.reveal", id.toString(), Json.obj());
            long gross = (Long) r[3];
            // `amount` is what to transfer (net of withholding); `gross` and the taxes are shown for the record.
            Tax.Withholding split = Tax.payoutWithholding((String) r[4], new Won(gross));
            return Json.obj("bank", r[0], "holder", r[1], "account", account, "amount", split.net().value(), "gross", gross,
                    "income_tax", split.incomeTax().value(), "local_tax", split.localTax().value());
        });
        return ResponseEntity.ok().header("cache-control", "no-store").contentType(MediaType.APPLICATION_JSON).body(SerdeJson.bytes(body));
    }

    /** POST /settlements/payouts/{id}/{action}: send | confirm | fail | retry | sync. */
    @Replayable(nest = "/v1/admin")
    @PostMapping("/v1/admin/settlements/payouts/{id}/{action}")
    public ResponseEntity<byte[]> act(HttpServletRequest req, @PathVariable("id") String idText, @PathVariable("action") String action)
            throws HttpRequestMethodNotSupportedException {
        // The router matches the literal route first: POST .../account is that GET route's 405.
        if (action.equals("account")) throw new HttpRequestMethodNotSupportedException("POST", List.of("GET"));
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        ActionBody b = body(req, ActionBody.class, false);
        stepUp(req, a);
        State outcome = switch (action) {
            case "send" -> send(id);
            case "confirm" -> step(id, Action.CONFIRM, null);
            case "fail" -> step(id, Action.REJECT, requireReason(b.reason()));
            case "retry" -> step(id, Action.RETRY, null);
            case "sync" -> sync(id);
            default -> throw ApiError.notFound();
        };
        Ops.audit(db, "staff", a.id(), "payout." + action, id.toString(), Json.obj("state", outcome.asStr()));
        if (outcome == State.PAID) notifyPaid(id);
        return Http.json(200, Json.obj("id", id.toString(), "state", outcome.asStr()));
    }

    static String requireReason(String r) {
        String t = RustStr.trim(r == null ? "" : r);
        if (t.isEmpty() || t.codePointCount(0, t.length()) > REASON_MAX) throw ApiError.badRequest("reason_required");
        return t;
    }

    /**
     * Builds the Toss seller draft. The bank account is the pro's verified payout account, not typed again. The seller id
     * is per revision, so a re-registration after an account change gets a new refSellerId.
     */
    static PayoutProvider.SellerDraft sellerDraft(UUID pro, int rev, SellerInput b, String bankCode, String account, String holder) {
        String email = RustStr.trim(b.email());
        String phone = asciiDigits(b.phone());
        if (!email.contains("@") || phone.length() < PHONE_MIN || phone.length() > PHONE_MAX) throw ApiError.badRequest("invalid_contact");
        PayoutProvider.Business business = switch (b.businessType()) {
            case "individual" -> {
                String name = RustStr.trim(b.name() == null ? "" : b.name());
                if (name.isEmpty()) throw ApiError.badRequest("invalid_name");
                yield new PayoutProvider.Individual(name, email, phone);
            }
            case "company" -> {
                String representative = RustStr.trim(b.representative() == null ? "" : b.representative());
                String registrationNo = asciiDigits(b.registrationNo() == null ? "" : b.registrationNo());
                if (representative.isEmpty() || registrationNo.length() != REGISTRATION_DIGITS) throw ApiError.badRequest("invalid_business");
                Optional<String> name = Optional.ofNullable(b.name()).map(RustStr::trim).filter(n -> !n.isEmpty());
                yield new PayoutProvider.Company(name, representative, registrationNo, email, phone);
            }
            default -> throw ApiError.badRequest("invalid_business_type");
        };
        String refId = "mk" + pro.toString().replace("-", "").substring(0, SIMPLE_ID_PREFIX) + "r" + rev;
        if (refId.length() < PayoutProvider.REF_SELLER_ID_MIN || refId.length() > PayoutProvider.REF_SELLER_ID_MAX
                || account.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > ACCOUNT_MAX_BYTES
                || holder.codePointCount(0, holder.length()) > HOLDER_MAX_CHARS) {
            throw ApiError.badRequest("invalid_account");
        }
        return new PayoutProvider.SellerDraft(refId, business, bankCode, account, holder);
    }

    private static String asciiDigits(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) if (RustStr.isAsciiDigit(s.charAt(i))) out.append(s.charAt(i));
        return out.toString();
    }

    /** Registers a pro as a Toss seller, or re-registers after the payout account changed. */
    @PostMapping("/v1/admin/settlements/toss-sellers/{proId}")
    public ResponseEntity<byte[]> registerSeller(HttpServletRequest req, @PathVariable("proId") String proText) {
        Auth.Caller a = guard.admin(req);
        UUID pro = AuthRoutes.pathUuid(proText);
        SellerInput b = body(req, SellerInput.class, false);
        stepUp(req, a);
        if (!provider.payoutMode().equals("toss")) throw ApiError.conflict("payout_provider");
        String[] acct = Sql.on(db, "SELECT bank, account_enc, holder FROM payout_accounts WHERE pro_id = $1 AND verified_at IS NOT NULL", pro)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).optional()
                .orElseThrow(() -> ApiError.conflict("payout_account_unverified"));
        String account = decryptAccount(acct[1]);
        String bankCode = PayoutProvider.bankCode(acct[0]).orElseThrow(() -> ApiError.conflict("unsupported_bank"));
        int rev = Sql.on(db, "UPDATE pros SET toss_seller_rev = toss_seller_rev + 1 WHERE id = $1 RETURNING toss_seller_rev", pro)
                .query(Integer.class).optional().orElseThrow(ApiError::notFound);
        PayoutProvider.SellerDraft draft = sellerDraft(pro, rev, b, bankCode, account, acct[2]);
        String[] seller;
        try {
            seller = provider.registerSeller(draft);
        } catch (ProviderError e) {
            throw e.kind() == ProviderError.Kind.DECLINED ? ApiError.conflict("seller_declined") : ApiError.unavailable("provider_unreachable");
        }
        String fp = PayoutProvider.accountFingerprint(bankCode, account, acct[2]);
        Sql.on(db, "UPDATE pros SET toss_seller_id = $2, toss_seller_status = $3, toss_seller_fp = $4 WHERE id = $1", pro, seller[0], seller[1], fp).update();
        Ops.audit(db, a.role().asStr(), a.id(), "payout.seller", pro.toString(), Json.obj("status", seller[1], "rev", (long) rev));
        return Http.json(200, Json.obj("seller_status", seller[1], "rev", (long) rev));
    }

    private String decryptAccount(String enc) {
        return Crypto.decrypt(cfg.dataKey(), Crypto.Aad.PAYOUT_ACCOUNT, enc).orElseThrow(() -> ApiError.internal("cannot decrypt payout account", null));
    }

    /** What actually moves: the gross settlement total less the withholding snapshotted on the payout. */
    static long transferAmount(Row row) { return Tax.payoutWithholding(row.taxType(), new Won(row.amount())).net().value(); }

    /** Locks the payout row for this transaction (404 when there is none). */
    Row lock(UUID id) {
        return Sql.on(db, """
                SELECT pro_id, payout_date, amount, tax_type, provider, state, bank, holder, account_enc, idempotency_key, provider_transfer_id, failure_reason, toss_ref,
                                owner_not_sent_at, toss_memo
                         FROM payouts WHERE id = $1 FOR UPDATE""", id)
                .query((rs, n) -> {
                    OffsetDateTime notSent = rs.getObject("owner_not_sent_at", OffsetDateTime.class);
                    return new Row(rs.getObject("pro_id", UUID.class), rs.getObject("payout_date", LocalDate.class), rs.getLong("amount"),
                            rs.getString("tax_type"), rs.getString("provider"), rs.getString("state"), rs.getString("bank"), rs.getString("holder"),
                            rs.getString("account_enc"), rs.getString("idempotency_key"), rs.getString("provider_transfer_id"),
                            rs.getString("failure_reason"), rs.getString("toss_ref"), notSent == null ? null : notSent.toInstant(), rs.getString("toss_memo"));
                }).single();
    }

    /** Money may only move for the amount the settlements still add up to. */
    void checkAmount(UUID id, long amount) {
        long sum = Sql.on(db, "SELECT COALESCE(sum(net), 0)::bigint FROM settlements WHERE payout_id = $1 AND state = 'pending'", id).query(Long.class).single();
        if (sum != amount) throw ApiError.conflict("payout_amount_changed");
    }

    /** Writes a transition. The state guard in each statement is a second check behind the row lock. */
    void write(UUID id, State to, String failure) {
        int r = switch (to) {
            case PAID -> {
                Sql.on(db, "UPDATE settlements SET state = 'paid', paid_at = now() WHERE payout_id = $1 AND state = 'pending'", id).update();
                yield Sql.on(db, "UPDATE payouts SET state = 'paid', paid_at = now(), updated_at = now(), failure_reason = NULL WHERE id = $1 AND state IN ('requested', 'sent')", id).update();
            }
            case FAILED -> Sql.on(db, "UPDATE payouts SET state = 'failed', failure_reason = $2, updated_at = now() WHERE id = $1 AND state IN ('requested', 'sent')", id, failure).update();
            case REQUESTED -> Sql.on(db, "UPDATE payouts SET state = 'requested', failure_reason = NULL, updated_at = now() WHERE id = $1 AND state = 'failed'", id).update();
            case SENT -> throw ApiError.internal("sent is written by send()", null);
        };
        if (r != 1) throw ApiError.conflict("payout_state");
    }

    /** Owner-driven steps: confirm (manual transfer done), fail (never sent) and retry; each valid from one state and mode. */
    State step(UUID id, Action action, String reason) {
        return tx.execute(s -> {
            Row row = lock(id);
            State to;
            switch (action) {
                case CONFIRM -> {
                    if (!row.provider().equals("manual")) throw ApiError.conflict("payout_provider");
                    to = State.PAID;
                }
                case REJECT -> {
                    if (row.st() != State.REQUESTED) throw ApiError.conflict("payout_state");
                    // An ambiguous Toss send may already exist at Toss: only a sync, a re-send or the owner's not-sent check settles it.
                    if (row.provider().equals("toss") && row.awaitingProvider()) throw ApiError.conflict("payout_in_transfer");
                    to = State.FAILED;
                }
                default -> to = State.REQUESTED;
            }
            Payout.next(row.st(), action).orElseThrow(() -> ApiError.conflict("payout_state"));
            if (to == State.PAID) checkAmount(id, row.amount());
            write(id, to, action == Action.REJECT ? reason : null);
            return to;
        });
    }

    /** A State, or an ApiError to raise once the transaction has committed. */
    private record Outcome(State state, ApiError after) {}

    /**
     * Sends a Toss transfer. The idempotency key is the payout's own key, so a retry after a timeout cannot create a
     * second transfer. A decline rotates the key only when no earlier send may be at Toss.
     */
    State send(UUID id) {
        Outcome o = tx.execute(s -> {
            Row row = lock(id);
            if (!row.provider().equals("toss")) throw ApiError.conflict("payout_provider");
            Payout.next(row.st(), Action.ACCEPT).orElseThrow(() -> ApiError.conflict("payout_state"));
            checkAmount(id, row.amount());
            String bankCode = PayoutProvider.bankCode(row.bank()).orElseThrow(() -> ApiError.conflict("unsupported_bank"));
            String account = decryptAccount(row.accountEnc());
            // Toss pays the seller's registered account. Refuse when that is not the account this payout was approved for.
            String[] seller = Sql.on(db, "SELECT toss_seller_id, toss_seller_fp FROM pros WHERE id = $1", row.proId())
                    .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).single();
            if (seller[0] == null) throw ApiError.conflict("seller_required");
            if (!PayoutProvider.accountFingerprint(bankCode, account, row.holder()).equals(seller[1])) throw ApiError.conflict("seller_account_changed");
            // The memo of the first send is kept, so a re-send under the same key carries the same body after a rename.
            String memo = row.tossMemo() != null ? row.tossMemo() : payoutMemo(Brand.brandName(db), row.payoutDate());
            Sql.on(db, "UPDATE payouts SET toss_memo = $2 WHERE id = $1 AND toss_memo IS NULL", id, memo).update();
            PayoutProvider.Transfer transfer = new PayoutProvider.Transfer(transferAmount(row), bankCode, account, row.holder(), memo);
            String transferId;
            try {
                transferId = provider.sendTransfer(row.idempotencyKey(), row.tossRef(id), seller[0], transfer);
            } catch (ProviderError e) {
                return failedSend(id, row, e);
            }
            int r = Sql.on(db, """
                    UPDATE payouts SET state = 'sent', provider_transfer_id = $2, attempts = attempts + 1, failure_reason = NULL, updated_at = now()
                                     WHERE id = $1 AND state = 'requested'""", id, transferId).update();
            if (r != 1) throw ApiError.conflict("payout_state");
            return new Outcome(State.SENT, null);
        });
        if (o.after() != null) throw o.after();
        return o.state();
    }

    private Outcome failedSend(UUID id, Row row, ProviderError e) {
        if (e.kind() == ProviderError.Kind.DECLINED && row.earlierSendUnsettled()) {
            // A refusal of this re-send does not prove the earlier send failed: key and reference stay, the batch stays open.
            Sql.on(db, "UPDATE payouts SET failure_reason = $2, attempts = attempts + 1, updated_at = now() WHERE id = $1 AND state = 'requested'",
                    id, truncate(e.detail())).update();
            return new Outcome(null, ApiError.conflict("payout_in_transfer"));
        }
        if (e.kind() == ProviderError.Kind.DECLINED) {
            // Definitely not transferred: a fresh key and reference make the next retry a new transfer.
            Sql.on(db, """
                    UPDATE payouts SET state = 'failed', failure_reason = $2, attempts = attempts + 1, idempotency_key = gen_random_uuid()::text,
                                       toss_ref = id::text || '-' || (attempts + 1), updated_at = now()
                                     WHERE id = $1 AND state = 'requested'""", id, truncate(e.detail())).update();
            return new Outcome(State.FAILED, null);
        }
        // Refused before any request left (no key, or Toss refused it): nothing was sent, so the row stays as it was.
        if (e.kind() == ProviderError.Kind.NOT_CONFIGURED) throw e.toApi();
        // Ambiguous (timeout, 5xx): the transfer may exist. Stay requested with the same key.
        Sql.on(db, "UPDATE payouts SET failure_reason = $2, attempts = attempts + 1, updated_at = now() WHERE id = $1 AND state = 'requested'",
                id, truncate(e.getMessage())).update();
        return new Outcome(null, ApiError.unavailable("provider_unreachable"));
    }

    /**
     * Asks the provider about a Toss transfer that may already exist and records paid or failed; pending leaves it open.
     * Never sends money. Shared by the owner's button and the background pass. rust: payouts.rs::sync.
     */
    public State sync(UUID id) {
        return tx.execute(s -> {
            Row row = lock(id);
            if (!row.provider().equals("toss")) throw ApiError.conflict("payout_provider");
            if (!row.awaitingProvider()) throw ApiError.conflict("payout_state");
            return askProvider(id, row);
        });
    }

    /** Writes what Toss says about an open transfer in the current transaction. Every provider error comes before any write. */
    State askProvider(UUID id, Row row) {
        PayoutProvider.TransferStatus status;
        try {
            if (row.st() == State.SENT && row.providerTransferId() != null) {
                status = provider.transferStatus(row.providerTransferId());
            } else {
                Optional<PayoutProvider.TransferStatus> found = findAmbiguous(id, row);
                if (found.isEmpty()) return row.st();
                status = found.get();
            }
        } catch (ProviderError e) {
            throw e.toApi();
        }
        if (status.kind().equals("pending")) return State.SENT;
        if (status.kind().equals("paid")) {
            checkAmount(id, row.amount());
            write(id, State.PAID, null);
            return State.PAID;
        }
        // The provider confirms no money moved: rotate the key and reference so the retry is a new transfer.
        int r = Sql.on(db, """
                UPDATE payouts SET state = 'failed', failure_reason = $2, idempotency_key = gen_random_uuid()::text,
                                   toss_ref = id::text || '-' || attempts, owner_not_sent_at = NULL, updated_at = now()
                                 WHERE id = $1 AND state IN ('requested', 'sent')""", id, truncate(status.reason())).update();
        if (r != 1) throw ApiError.conflict("payout_state");
        return State.FAILED;
    }

    /**
     * A send that ended ambiguously never got Toss's id back, so it is looked up by our refPayoutId in Toss's payout list.
     * Found: recorded as sent with its id, and its status returned. Absent: empty, row unchanged (absence is never
     * taken as "not sent").
     */
    Optional<PayoutProvider.TransferStatus> findAmbiguous(UUID id, Row row) throws ProviderError {
        // From the day before creation in KST, so a send near midnight is still in the list.
        LocalDate since = Sql.on(db, "SELECT (created_at AT TIME ZONE 'Asia/Seoul')::date - 1 FROM payouts WHERE id = $1", id)
                .query(LocalDate.class).single();
        List<PayoutProvider.Found> found = new ArrayList<>(provider.findTransfers(row.tossRef(id), since));
        // An id already on the row is an earlier attempt Toss failed (then retried): it says nothing about this send.
        found.removeIf(f -> f.id().equals(row.providerTransferId()));
        found.sort(Comparator.comparing(f -> f.status().isFailed()));
        if (found.isEmpty()) return Optional.empty();
        PayoutProvider.Found first = found.get(0);
        int r = Sql.on(db, "UPDATE payouts SET state = 'sent', provider_transfer_id = $2, failure_reason = NULL, updated_at = now() WHERE id = $1 AND state = 'requested'",
                id, first.id()).update();
        if (r != 1) throw ApiError.conflict("payout_state");
        return Optional.of(first.status());
    }

    /**
     * POST /settlements/payouts/{id}/not-sent: the owner checked the Toss dashboard and states that an ambiguous send
     * never left. Refused when Toss knows the transfer (its answer settles the batch). The key and reference are kept.
     */
    @PostMapping("/v1/admin/settlements/payouts/{id}/not-sent")
    public ResponseEntity<byte[]> confirmNotSent(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Auth.liveAdmin(db, a.id());
        owner.requireOwner(a, req.getHeader(StepUp.STEP_UP_HEADER));
        State checked = tx.execute(s -> {
            Row row = lock(id);
            if (!row.provider().equals("toss")) throw ApiError.conflict("payout_provider");
            if (!(row.st() == State.REQUESTED && row.awaitingProvider())) throw ApiError.conflict("payout_state");
            State asked;
            try {
                asked = askProvider(id, row);
            } catch (ApiError e) {
                // Toss cannot be reached: the owner's check of the dashboard decides.
                if (e.status() != 503) throw e;
                asked = State.REQUESTED;
            }
            if (asked != State.REQUESTED) return asked;
            write(id, State.FAILED, OWNER_NOT_SENT);
            Sql.on(db, "UPDATE payouts SET owner_not_sent_at = now() WHERE id = $1", id).update();
            Ops.audit(db, "staff", a.id(), "payout.not_sent", id.toString(),
                    Json.obj("send_error", row.failureReason(), "amount", row.amount(), "payout_date", row.payoutDate().toString()));
            return null;
        });
        if (checked != null) {
            Ops.audit(db, "staff", a.id(), "payout.sync", id.toString(), Json.obj("state", checked.asStr()));
            if (checked == State.PAID) notifyPaid(id);
            throw ApiError.conflict("payout_checked");
        }
        owner.notify(a.id(), "owner.notice", "지급 건을 송금 안 됨으로 처리했어요");
        return Http.json(200, Json.obj("id", id.toString(), "state", State.FAILED.asStr()));
    }

    /**
     * Takes a cancelled booking's pending settlements out of their batch. A batch nobody has sent is shrunk to what
     * remains (deleted when nothing does). Refuses while such a batch may be at Toss, or after the owner's not-sent until
     * Toss settles it. Call inside the cancel transaction before any refund: the batch row lock waits out a send in
     * flight. rust: payouts.rs::detach_booking.
     */
    public static void detachBooking(JdbcClient db, UUID booking) {
        List<Object[]> batches = Sql.on(db, """
                SELECT p.id, p.state, p.failure_reason, p.owner_not_sent_at IS NOT NULL FROM payouts p
                         WHERE p.id IN (SELECT payout_id FROM settlements WHERE booking_id = $1 AND state = 'pending' AND payout_id IS NOT NULL)
                         ORDER BY p.id FOR UPDATE""", booking)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4)}).list();
        if (batches.stream().anyMatch(b -> (Boolean) b[3] || atProvider((String) b[1], (String) b[2]))) throw ApiError.conflict("settlement_in_transfer");
        Sql.on(db, "UPDATE settlements SET payout_id = NULL WHERE booking_id = $1 AND state = 'pending' AND payout_id IS NOT NULL", booking).update();
        UUID[] ids = batches.stream().map(b -> (UUID) b[0]).toArray(UUID[]::new);
        Sql.on(db, "DELETE FROM payouts WHERE id = ANY($1) AND NOT EXISTS (SELECT 1 FROM settlements WHERE payout_id = payouts.id)", (Object) ids).update();
        Sql.on(db, """
                UPDATE payouts p SET amount = t.amount, items = t.items, updated_at = now()
                         FROM (SELECT payout_id, sum(net)::bigint AS amount, count(*)::int AS items FROM settlements
                               WHERE payout_id = ANY($1) AND state = 'pending' GROUP BY payout_id) t
                         WHERE p.id = t.payout_id""", (Object) ids).update();
    }

    static String truncate(String s) { return PayoutProvider.firstChars(s, REASON_MAX); }

    /**
     * Tells the pro the payout is paid. shortcut: queued in notification_outbox only (realtime.rs::insert_outbox); the
     * inbox row, live event and push come from the notify_outbox job and realtime hub of phase 5 — switch to that
     * module's notify once it lands.
     */
    public void notifyPaid(UUID id) {
        try {
            Optional<Object[]> row = Sql.on(db, "SELECT pro_id, amount FROM payouts WHERE id = $1", id)
                    .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2)}).optional();
            if (row.isEmpty()) return;
            long amount = (Long) row.get()[1];
            Sql.on(db, """
                    INSERT INTO notification_outbox (owner_role, owner_id, kind, title, body, data, next_attempt_at)
                             VALUES ($1, $2, $3, $4, $5, $6, now() + make_interval(secs => $7)) RETURNING id""",
                    "pro", row.get()[0], "settlement.paid", "정산 완료", amount + "원", Sql.jsonb(Json.obj("total", amount)), OUTBOX_GRACE_SECS)
                    .query(Long.class).single();
        } catch (RuntimeException e) {
            LOG.warn("post-commit side effect failed what=notify error={}", e.toString());
        }
    }

    /** Text on the partner's bank statement. Toss keeps the first 7 characters, so the shop name leads. */
    static String payoutMemo(String brand, LocalDate payoutDate) { return brand + " 정산 " + payoutDate; }

    /** Pending and held settlements for the console. rust: admin_content.rs::list_settlements. */
    @GetMapping("/v1/admin/settlements")
    public ResponseEntity<byte[]> listSettlements(HttpServletRequest req) {
        guard.admin(req);
        String state = Query.parse(req.getQueryString()).opt("state").orElse(null);
        String v = Sql.on(db, """
                SELECT COALESCE(jsonb_agg(x), '[]') FROM (SELECT st.*, p.name AS pro_name, p.team_name, b.number FROM settlements st JOIN pros p ON p.id = st.pro_id JOIN bookings b ON b.id = st.booking_id
                         WHERE $1::text IS NULL OR st.state = $1 ORDER BY st.payout_date NULLS LAST, st.created_at LIMIT $2) x""", state, SETTLEMENT_LIST_LIMIT)
                .query(String.class).single();
        return Http.json(200, SerdeJson.parse(v));
    }

    /** rust: admin_content.rs::LIST_LIMIT. */
    static final long SETTLEMENT_LIST_LIMIT = 200;

    /** {@code #[serde(deny_unknown_fields)]}. */
    record Hold(@Req boolean hold) {}

    /** Holds or releases a settlement that no payout covers. rust: admin_content.rs::hold_settlement. */
    @PostMapping("/v1/admin/settlements/{id}/hold")
    public ResponseEntity<byte[]> holdSettlement(HttpServletRequest req, @PathVariable("id") String idText) {
        Auth.Caller a = guard.admin(req);
        UUID id = AuthRoutes.pathUuid(idText);
        Hold h = body(req, Hold.class, true);
        String from = h.hold() ? "pending" : "held";
        String to = h.hold() ? "held" : "pending";
        if (Sql.on(db, "UPDATE settlements SET state = $3 WHERE id = $1 AND state = $2 AND payout_id IS NULL", id, from, to).update() == 0) {
            throw ApiError.conflict("settlement_state");
        }
        Ops.audit(db, "staff", a.id(), "settlement.hold", id.toString(), Json.obj("hold", h.hold()));
        return Http.json(200, Json.obj("ok", true));
    }
}
