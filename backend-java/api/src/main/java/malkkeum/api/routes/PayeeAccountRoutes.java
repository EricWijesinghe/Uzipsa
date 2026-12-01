package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Config;
import malkkeum.api.core.Http;
import malkkeum.api.core.Json;
import malkkeum.api.core.Ops;
import malkkeum.api.core.Query;
import malkkeum.api.core.Sql;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Guard;
import malkkeum.api.security.Owner;
import malkkeum.api.security.StepUp;
import malkkeum.domain.Req;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Payee bank account changes with maker-checker (M2.4). A change, typed by the payee (partner app) or by an admin for
 * a team leader or worker, leaves the account unverified; an admin who did not type it approves it with a step-up, the
 * other admins get a text, and payout runs use the account only {@link PayoutRoutes#ACCOUNT_COOLDOWN_HOURS} hours later.
 * Account numbers never leave the server here: only the bank, holder and last four digits.
 */
@RestController
public class PayeeAccountRoutes {
    private static final int LIST_LIMIT = 200;

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Config cfg;
    private final Guard guard;
    private final Owner owner;

    public PayeeAccountRoutes(JdbcClient db, TransactionTemplate tx, Config cfg, Guard guard, Owner owner) {
        this.db = db;
        this.tx = tx;
        this.cfg = cfg;
        this.guard = guard;
        this.owner = owner;
    }

    private void stepUp(HttpServletRequest req, Auth.Caller a) {
        Auth.liveAdmin(db, a.id());
        StepUp.requireRecentStepup(db, cfg, a, req.getHeader(StepUp.STEP_UP_HEADER));
    }

    /** {@code ?state=pending} (the default) lists changes waiting for approval; {@code ?state=all} every account. */
    @GetMapping("/v1/admin/payout-accounts")
    public ResponseEntity<byte[]> list(HttpServletRequest req) {
        guard.admin(req);
        String state = Query.parse(req.getQueryString()).opt("state").orElse("pending");
        if (!List.of("pending", "all").contains(state)) throw ApiError.badRequest("invalid_state");
        List<Object> rows = Sql.on(db, """
                SELECT pa.pro_id, p.name, p.kind, pa.bank, pa.account_last4, pa.holder, pa.verified_at, pa.changed_at, pa.changed_by, pa.approved_by, pa.approved_at,
                       pa.approved_at + make_interval(hours => $3) AS usable_from, s.name
                  FROM payout_accounts pa JOIN pros p ON p.id = pa.pro_id LEFT JOIN staff s ON s.id = pa.changed_by
                 WHERE ($1 = 'all' OR pa.verified_at IS NULL) ORDER BY pa.changed_at DESC NULLS LAST LIMIT $2""",
                state, LIST_LIMIT, PayoutRoutes.ACCOUNT_COOLDOWN_HOURS).query((rs, n) -> (Object) Json.obj(
                        "pro_id", rs.getObject(1, UUID.class).toString(), "pro_name", rs.getString(2), "kind", rs.getString(3), "bank", rs.getString(4),
                        "account_last4", rs.getString(5), "holder", rs.getString(6), "verified_at", ts(rs, 7), "changed_at", ts(rs, 8),
                        "changed_by", id(rs, 9), "approved_by", id(rs, 10), "approved_at", ts(rs, 11), "usable_from", ts(rs, 12),
                        "changed_by_name", rs.getString(13)))
                .list();
        return Http.json(200, Json.obj("items", rows));
    }

    private static String ts(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        java.time.OffsetDateTime t = rs.getObject(i, java.time.OffsetDateTime.class);
        return t == null ? null : t.toInstant().toString();
    }

    private static String id(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        UUID v = rs.getObject(i, UUID.class);
        return v == null ? null : v.toString();
    }

    /** {@code #[serde(deny_unknown_fields)]}. */
    @JsonNaming(SnakeCaseStrategy.class)
    record Account(@Req String bank, @Req String accountNumber, @Req String holder) {}

    /** An admin types the account for a payee (team leaders and workers have no partner app); another admin approves it. */
    @PutMapping("/v1/admin/payout-accounts/{proId}")
    public ResponseEntity<byte[]> change(HttpServletRequest req, @PathVariable("proId") String proText) {
        Auth.Caller a = guard.admin(req);
        UUID pro = AuthRoutes.pathUuid(proText);
        Account x = BookingRoutes.strictBody(req, Account.class);
        stepUp(req, a);
        // A team leader's sign-in moved to a new phone less than 72 h ago: no account change yet (plan §7.5).
        if (TeamDevices.newDeviceHold(db, pro)) throw ApiError.conflict("new_device_hold");
        PartnerRoutes.TypedAccount t = PartnerRoutes.typedAccount(x.bank(), x.accountNumber(), x.holder());
        tx.executeWithoutResult(s -> {
            if (Sql.on(db, "SELECT 1 FROM pros WHERE id = $1", pro).query(Integer.class).optional().isEmpty()) throw ApiError.notFound();
            PartnerRoutes.storeAccountChange(db, cfg, pro, t, a.id());
            Ops.audit(db, "staff", a.id(), "payout_account.change", pro.toString(), Json.obj("bank", t.bank(), "account_last4", t.last4()));
        });
        return Http.json(200, Json.obj("pro_id", pro.toString(), "bank", t.bank(), "account_last4", t.last4(), "holder", t.holder(), "verified", cfg.devMode()));
    }

    /** {@code #[serde(deny_unknown_fields)]}: the {@code changed_at} of the change the approver saw in the list. */
    @JsonNaming(SnakeCaseStrategy.class)
    record Approve(@Req String changedAt) {}

    /**
     * Approves the waiting change the approver looked at. 404 without an account, 409 account_not_pending when nothing
     * waits, 409 account_changed when another change replaced the one seen, 403 for the admin who typed it (maker-checker).
     */
    @PostMapping("/v1/admin/payout-accounts/{proId}/approve")
    public ResponseEntity<byte[]> approve(HttpServletRequest req, @PathVariable("proId") String proText) {
        Auth.Caller a = guard.admin(req);
        UUID pro = AuthRoutes.pathUuid(proText);
        Approve body = BookingRoutes.strictBody(req, Approve.class);
        java.time.Instant seen;
        try {
            seen = java.time.Instant.parse(body.changedAt());
        } catch (java.time.format.DateTimeParseException e) {
            throw ApiError.badRequest("invalid_changed_at");
        }
        stepUp(req, a);
        Map<String, Object> done = tx.execute(s -> {
            Object[] row = Sql.on(db, "SELECT verified_at IS NULL, changed_by, changed_at FROM payout_accounts WHERE pro_id = $1 FOR UPDATE", pro)
                    .query((rs, n) -> new Object[] {rs.getBoolean(1), rs.getObject(2, UUID.class), rs.getObject(3, java.time.OffsetDateTime.class)})
                    .optional().orElseThrow(ApiError::notFound);
            if (!(Boolean) row[0]) throw ApiError.conflict("account_not_pending");
            if (row[2] == null || !((java.time.OffsetDateTime) row[2]).toInstant().equals(seen)) throw ApiError.conflict("account_changed");
            if (a.id().equals(row[1])) throw ApiError.forbidden();
            Map<String, Object> r = Sql.on(db, """
                    UPDATE payout_accounts pa SET verified_at = now(), approved_by = $2, approved_at = now() FROM pros p
                     WHERE pa.pro_id = $1 AND p.id = pa.pro_id RETURNING p.name, pa.bank, pa.account_last4""", pro, a.id())
                    .query((rs, n) -> Json.obj("pro_name", rs.getString(1), "bank", rs.getString(2), "account_last4", rs.getString(3))).single();
            Ops.audit(db, "staff", a.id(), "payout_account.approve", pro.toString(), Json.obj("account_last4", r.get("account_last4")));
            return r;
        });
        owner.notifyAdmins(a.id(), "payout_account.approve", done.get("pro_name") + " 지급 계좌(" + done.get("bank") + " ****" + done.get("account_last4") + ") 변경이 승인됐어요");
        return Http.json(200, Json.obj("pro_id", pro.toString(), "verified", true, "usable_in_hours", (long) PayoutRoutes.ACCOUNT_COOLDOWN_HOURS));
    }
}
