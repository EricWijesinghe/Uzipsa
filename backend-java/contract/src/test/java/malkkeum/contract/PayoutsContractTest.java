package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.count;
import static malkkeum.contract.Common.exec;
import static malkkeum.contract.Common.one;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/payouts.rs (request, reveal, confirm exactly once; fail needs a reason and retries without a second row;
 * no account without its audit row) and the dev-mode, HTTP-only cases of tests/payout_flow.rs (amount check, future
 * dates, never-cached reveal, the owner's fail on Toss rows).
 */
class PayoutsContractTest extends PayoutSuite {
    static final String DATE = "2026-03-12";

    /** One verified pro with a verified bank account and one pending settlement due by DATE: (settlement, pro). */
    static UUID[] seed(String userPhone, String proPhone) {
        UUID user = one("INSERT INTO users (phone, name) VALUES ($1, 'pay') RETURNING id", userPhone);
        UUID pro = one("INSERT INTO pros (phone, name, team_name, status) VALUES ($1, 'pro', 'team', 'verified') RETURNING id", proPhone);
        exec("INSERT INTO payout_accounts (pro_id, bank, account_enc, account_last4, holder, verified_at) VALUES ($1, '국민은행', $2, '6789', '홍길동', now())",
                pro, encrypt("payout_accounts.account_enc", "110-123-456789"));
        UUID booking = insertBooking(user, "BKP-1", "2026-03-05");
        UUID settlement = one("""
                INSERT INTO settlements (pro_id, booking_id, gross, fee, net, payout_date, state)
                VALUES ($1, $2, 100000, 20000, 80000, '2026-03-10', 'pending') RETURNING id""", pro, booking);
        return new UUID[] {settlement, pro};
    }

    static UUID insertBooking(UUID user, String number, String visit) {
        return one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount)
                VALUES ($1, $2, 'studio', '{}'::jsonb, '11680', $3::date, 10, 3, 100000, 100000, 0) RETURNING id""", number, user, visit);
    }

    static UUID secondSettlement(UUID pro, String userPhone) {
        UUID user = one("SELECT id FROM users WHERE phone = $1", userPhone);
        UUID booking = insertBooking(user, "BKP-2", "2026-03-06");
        return one("""
                INSERT INTO settlements (pro_id, booking_id, gross, fee, net, payout_date, state)
                VALUES ($1, $2, 100000, 20000, 80000, '2026-03-10', 'pending') RETURNING id""", pro, booking);
    }

    static String settlementState(UUID id) { return one("SELECT state FROM settlements WHERE id = $1", id); }

    private Common.Res requestPayouts(String token) {
        return call(app, "POST", "/v1/admin/settlements/run-payouts", token, Map.of("date", DATE));
    }

    private String firstPayoutId(String token) { return requestPayouts(token).body().get(0).get("id").asString(); }

    private Common.Res act(String token, String id, String action, Object body) {
        return call(app, "POST", "/v1/admin/settlements/payouts/" + id + "/" + action, token, body);
    }

    /** Turns a requested payout into a Toss transfer in the given state, {@code days} old. */
    static void makeToss(String id, String state, String transfer, String failure, int days) {
        exec("""
                UPDATE payouts SET provider = 'toss', state = $1, provider_transfer_id = $2, failure_reason = $3, attempts = 1,
                  updated_at = now() - make_interval(days => $4) WHERE id = $5::uuid""", state, transfer, failure, days, id);
    }

    @Test
    void manualPayoutIsRequestedThenConfirmedExactlyOnce() {
        UUID settlement = seed("01071000001", "01071000101")[0];
        String token = adminToken();
        Common.Res rows = requestPayouts(token);
        assertEquals(200, rows.status(), rows.toString());
        var p = rows.body().get(0);
        assertEquals("requested/manual/80000", p.get("state").asString() + "/" + p.get("provider").asString() + "/" + p.get("amount").asLong());
        String id = p.get("id").asString();
        assertEquals("pending", settlementState(settlement), "money has not moved yet");
        assertEquals(0, requestPayouts(token).body().size(), "asking again must not create a second payout for the same settlement");
        assertEquals(409, act(token, id, "send", Map.of()).status(), "manual payouts never go to the provider");
        Common.Res revealed = call(app, "GET", "/v1/admin/settlements/payouts/" + id + "/account", token, null);
        assertEquals(200, revealed.status(), revealed.toString());
        assertEquals("110-123-456789", revealed.str("account"));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'payout.reveal' AND target = $1", id), "every reveal is audit-logged");
        Common.Res done = act(token, id, "confirm", Map.of());
        assertEquals("200 paid", done.status() + " " + done.str("state"));
        assertEquals("paid", settlementState(settlement));
        assertEquals(409, act(token, id, "confirm", Map.of()).status());
        assertEquals(409, act(token, id, "fail", Map.of("reason", "late")).status());
        assertEquals(409, call(app, "POST", "/v1/admin/settlements/" + settlement + "/hold", token, Map.of("hold", true)).status(),
                "a settlement inside a payout cannot be held");
    }

    @Test
    void failedPayoutNeedsAReasonAndRetriesWithoutASecondRow() {
        UUID settlement = seed("01071000001", "01071000101")[0];
        String token = adminToken();
        String id = firstPayoutId(token);
        assertEquals(400, act(token, id, "fail", Map.of("reason", "  ")).status());
        Common.Res failed = act(token, id, "fail", Map.of("reason", "계좌 오류"));
        assertEquals("200 failed", failed.status() + " " + failed.str("state"));
        assertEquals("pending", settlementState(settlement), "a failed payout leaves the settlement unpaid");
        assertEquals(409, act(token, id, "confirm", Map.of()).status(), "failed cannot be confirmed without a retry");
        assertEquals(200, act(token, id, "retry", Map.of()).status());
        Common.Res done = act(token, id, "confirm", Map.of());
        assertEquals("200 paid", done.status() + " " + done.str("state"));
        assertEquals(1, count("SELECT count(*) FROM payouts WHERE id IN (SELECT payout_id FROM settlements WHERE id = $1)", settlement));
    }

    @Test
    void payoutAccountIsNotReleasedWhenItsAuditRowFails() {
        seed("01071000001", "01071000101");
        String token = adminToken();
        String id = firstPayoutId(token);
        exec("CREATE OR REPLACE FUNCTION refuse_reveal_audit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'audit unavailable'; END $$");
        exec("CREATE TRIGGER refuse_reveal_audit BEFORE INSERT ON audit_log FOR EACH ROW WHEN (NEW.action = 'payout.reveal') EXECUTE FUNCTION refuse_reveal_audit()");
        try {
            Common.Res body = call(app, "GET", "/v1/admin/settlements/payouts/" + id + "/account", token, null);
            assertNotEquals(200, body.status(), body.toString());
            assertTrue(body.body().get("account") == null, "no account is released: " + body);
        } finally {
            exec("DROP TRIGGER refuse_reveal_audit ON audit_log");
            exec("DROP FUNCTION refuse_reveal_audit()");
        }
    }

    @Test
    void amountThatNoLongerMatchesItsSettlementsIsNotPaid() {
        UUID settlement = seed("01072000001", "01072000101")[0];
        String token = adminToken();
        String id = firstPayoutId(token);
        exec("UPDATE settlements SET fee = fee + 1000, net = net - 1000 WHERE id = $1", settlement);
        Common.Res body = act(token, id, "confirm", Map.of());
        assertEquals("409 payout_amount_changed", body.status() + " " + body.code(), body.toString());
        assertEquals("pending", settlementState(settlement));
    }

    @Test
    void runRefusesFutureDatesAndSkipsProsAlreadyInABatch() {
        UUID pro = seed("01072000001", "01072000101")[1];
        String token = adminToken();
        String future = LocalDate.now(ZoneOffset.ofHours(9)).plusDays(2).toString();
        assertEquals(400, call(app, "POST", "/v1/admin/settlements/run-payouts", token, Map.of("date", future)).status(), "future payout dates are refused");
        requestPayouts(token);
        secondSettlement(pro, "01072000001");
        Common.Res rows = requestPayouts(token);
        assertEquals(200, rows.status(), rows.toString());
        assertEquals(0, rows.body().size(), "the pro already has a batch for that date");
        assertEquals(1, count("SELECT count(*) FROM payouts WHERE pro_id = $1", pro));
    }

    @Test
    void revealedAccountIsNeverCached() {
        seed("01072000001", "01072000101");
        String token = adminToken();
        String id = firstPayoutId(token);
        Target.Response res = rawStaff(app, "GET", "/v1/admin/settlements/payouts/" + id + "/account", token);
        assertEquals(200, res.status());
        assertEquals("no-store", res.header("cache-control"));
    }

    @Test
    void ownerCannotMarkAnAmbiguousTossSendFailed() {
        seed("01072000001", "01072000101");
        String token = adminToken();
        String id = firstPayoutId(token);
        // A send that timed out may already exist at Toss: only a sync can settle it, never a manual fail.
        makeToss(id, "requested", null, "timeout", 0);
        Common.Res body = act(token, id, "fail", Map.of("reason", "직접 확인"));
        assertEquals("409 payout_in_transfer", body.status() + " " + body.code(), body.toString());
        assertEquals("requested", one("SELECT state FROM payouts WHERE id = $1::uuid", id));
    }

    @Test
    void ownerCanFailATossPayoutThatWasDeclinedAndRetried() {
        seed("01072000001", "01072000101");
        String token = adminToken();
        String id = firstPayoutId(token);
        // Declined once (no money moved), then retried: attempts is 1 but nothing may exist at Toss.
        makeToss(id, "requested", null, null, 0);
        Common.Res body = act(token, id, "fail", Map.of("reason", "직접 확인"));
        assertEquals(200, body.status(), body.toString());
        assertEquals("failed", one("SELECT state FROM payouts WHERE id = $1::uuid", id));
    }

    @Test
    void unknownActionsAndBadInputAreRefused() {
        seed("01072000001", "01072000101");
        String token = adminToken();
        String id = firstPayoutId(token);
        assertEquals(404, act(token, id, "explode", Map.of()).status());
        assertEquals(400, act(token, "not-a-uuid", "confirm", Map.of()).status());
        assertEquals(405, call(app, "POST", "/v1/admin/settlements/payouts/" + id + "/account", token, Map.of()).status());
        assertEquals(422, call(app, "POST", "/v1/admin/settlements/run-payouts", token, Map.of("date", DATE, "extra", 1)).status(), "deny_unknown_fields");
        Common.Res noStep = Common.callOwner(app, "POST", "/v1/admin/settlements/payouts/" + id + "/confirm", token, null, Map.of());
        assertEquals("403 stepup_required", noStep.status() + " " + noStep.code());
        String consultant = (String) Common.staffToken("staff_consultant")[0];
        assertEquals(403, call(app, "GET", "/v1/admin/settlements/payouts", consultant, null).status());
        Common.Res list = call(app, "GET", "/v1/admin/settlements/payouts?limit=1", token, null);
        assertEquals(200, list.status());
        var row = list.body().get(0);
        assertEquals(row.get("amount").asLong() - row.get("income_tax").asLong() - row.get("local_tax").asLong(), row.get("net").asLong(), row.toString());
    }
}
