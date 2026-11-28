package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.TestDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.integrations.PayoutProvider;
import malkkeum.api.jobs.PayoutSync;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Crypto;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * rust: tests/payout_flow.rs — the cases that drive the payout sync pass or a production-mode server against a Toss
 * fake (the dev-mode HTTP-only cases run in the contract suite against both servers), plus detach_booking (called by the
 * booking cancel of another module), the Toss payout webhook (tests/webhooks.rs, tests/setup.rs) and the tax-invoice
 * settle and refund hooks (tests/tax_invoices.rs).
 */
class PayoutFlowDbTest {
    static final String DATE = "2026-03-12";
    private static TestDb t;
    private static JdbcClient db;
    private static TransactionTemplate tx;
    private static PayoutApp dev;
    private static PayoutApp prod;

    @BeforeAll
    static void boot() throws Exception {
        Optional<TestDb> o = TestDb.open("j7c_money");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        t = o.get();
        db = t.db();
        tx = t.tx();
        dev = PayoutApp.boot(t, true);
        prod = PayoutApp.boot(t, false);
    }

    @AfterAll
    static void stop() {
        if (dev != null) dev.close();
        if (prod != null) prod.close();
    }

    @BeforeEach
    void fresh() {
        // Replica role lets the append-only tables (audit_log) be emptied between tests, as sqlx::test's fresh database would be.
        tx.executeWithoutResult(s -> {
            db.sql("SET LOCAL session_replication_role = replica").update();
            db.sql("""
                    TRUNCATE tax_invoice_requests, settlements, payouts, payout_accounts, payments, checkouts, bookings, pro_profiles, pros, users, staff,
                             audit_log, notification_outbox, notifications, idempotency_keys, ops_health, ops_failures CASCADE""").update();
        });
        db.sql("DELETE FROM settings WHERE key = 'business'").update();
        db.sql("INSERT INTO services (code, pricing) VALUES ('studio', '{}'::jsonb) ON CONFLICT DO NOTHING").update();
        dev.resetProviders();
        prod.resetProviders();
    }

    // ---- fixtures (payout_flow.rs) ----

    static UUID one(String sql, Object... args) { return db.sql(sql).params(args).query(UUID.class).single(); }

    static UUID insertBooking(UUID user, String number, String visit) {
        return one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount)
                VALUES (?, ?, 'studio', '{}'::jsonb, '11680', ?::date, 10, 3, 100000, 100000, 0) RETURNING id""", number, user, visit);
    }

    /** Verified pro with a bank account and one pending settlement due by DATE: (settlement, pro). */
    static UUID[] seed() {
        UUID user = one("INSERT INTO users (phone, name) VALUES ('01072000001', 'pay') RETURNING id");
        UUID pro = one("INSERT INTO pros (phone, name, team_name, status) VALUES ('01072000101', 'pro', 'team', 'verified') RETURNING id");
        db.sql("INSERT INTO payout_accounts (pro_id, bank, account_enc, account_last4, holder, verified_at) VALUES (?, '국민은행', ?, '6789', '홍길동', now())")
                .params(pro, Crypto.encrypt(dev.cfg.dataKey(), Crypto.Aad.PAYOUT_ACCOUNT, "110-123-456789")).update();
        UUID booking = insertBooking(user, "BKP-1", "2026-03-05");
        UUID settlement = one("""
                INSERT INTO settlements (pro_id, booking_id, gross, fee, net, payout_date, state)
                VALUES (?, ?, 100000, 20000, 80000, '2026-03-10', 'pending') RETURNING id""", pro, booking);
        return new UUID[] {settlement, pro};
    }

    static UUID secondSettlement(UUID pro) {
        UUID user = one("SELECT id FROM users WHERE phone = '01072000001'");
        UUID booking = insertBooking(user, "BKP-2", "2026-03-06");
        return one("""
                INSERT INTO settlements (pro_id, booking_id, gross, fee, net, payout_date, state)
                VALUES (?, ?, 100000, 20000, 80000, '2026-03-10', 'pending') RETURNING id""", pro, booking);
    }

    static String settlementState(UUID id) { return db.sql("SELECT state FROM settlements WHERE id = ?").params(id).query(String.class).single(); }

    static String admin() { return PayoutApp.staffToken(db, Auth.Role.STAFF_ADMIN); }

    static String firstPayoutId(String token) {
        PayoutApp.Res r = dev.staff("POST", "/v1/admin/settlements/run-payouts", token, "{\"date\":\"" + DATE + "\"}");
        assertEquals(200, r.status(), r.toString());
        return (String) Json.at(((List<?>) r.body()).get(0), "id");
    }

    static void makeToss(String id, String state, String transfer, String failure, int days) {
        db.sql("""
                UPDATE payouts SET provider = 'toss', state = ?, provider_transfer_id = ?, failure_reason = ?, attempts = 1,
                  updated_at = now() - make_interval(days => ?) WHERE id = ?::uuid""").params(state, transfer, failure, days, id).update();
    }

    record PayoutRow(String state, String transfer, String key) {}

    static PayoutRow payoutRow(String id) {
        return db.sql("SELECT state, provider_transfer_id, idempotency_key FROM payouts WHERE id = ?::uuid").params(id)
                .query((rs, n) -> new PayoutRow(rs.getString(1), rs.getString(2), rs.getString(3))).single();
    }

    static String[] tossMeta(String id) {
        return db.sql("SELECT failure_reason, toss_ref FROM payouts WHERE id = ?::uuid").params(id)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).single();
    }

    /** A requested batch whose Toss send ended ambiguously {@code days} ago: (payout id, settlement). */
    static Object[] ambiguousBatch(int days) {
        UUID settlement = seed()[0];
        String id = firstPayoutId(admin());
        makeToss(id, "requested", null, "status 502 Bad Gateway", days);
        return new Object[] {id, settlement};
    }

    /** An owner-admin token and its step-up token. */
    static String[] owner() {
        String token = admin();
        // Owner-power changes need an SMS route on file (owner_phone_required).
        db.sql("UPDATE staff SET is_owner = true, phone = '01066660001' WHERE id = ?").params(PayoutApp.staffId(token)).update();
        return new String[] {token, PayoutApp.stepup(PayoutApp.staffId(token))};
    }

    static PayoutApp.Res notSent(PayoutApp app, String id, String token, String stepup) {
        return app.call("POST", "/v1/admin/settlements/payouts/" + id + "/not-sent", token, stepup, "{}");
    }

    static void tossSeller() {
        String fp = PayoutProvider.accountFingerprint(PayoutProvider.bankCode("국민은행").orElseThrow(), "110-123-456789", "홍길동");
        db.sql("UPDATE pros SET toss_seller_id = 'seller-1', toss_seller_fp = ?").params(fp).update();
    }

    static String payoutAction(PayoutApp app, String token, String id, String action) {
        PayoutApp.Res r = app.staff("POST", "/v1/admin/settlements/payouts/" + id + "/" + action, token, "{}");
        assertEquals(200, r.status(), action + ": " + r);
        return r.str("state");
    }

    static String sentRef(String id) {
        String transfer = payoutRow(id).transfer();
        assertTrue(transfer != null && transfer.startsWith("dev_"), "dev transfer id: " + transfer);
        return transfer.substring("dev_".length());
    }

    static Map<String, Object> list(boolean more, Object... items) {
        return Json.obj("entityType", "payout-list", "entityBody", Json.obj("hasMore", more, "items", List.of(items)));
    }

    static PayoutApp.TossFake toss(List<PayoutApp.Answer> sends, PayoutApp.Answer get) throws Exception {
        return new PayoutApp.TossFake(sends, x -> get);
    }

    static PayoutApp.Answer ok(Object body) { return new PayoutApp.Answer(200, body); }

    static Object transferIn(Object body) { return body instanceof List<?> l ? l.get(0) : body; }

    /** The staff booking cancel (rust: routes/admin.rs::cancel). */
    static PayoutApp.Res cancel(PayoutApp app, UUID booking, String token) {
        return app.staff("POST", "/v1/admin/bookings/" + booking + "/cancel", token, "{}");
    }

    static UUID bookingOf(UUID settlement) { return one("SELECT booking_id FROM settlements WHERE id = ?", settlement); }

    static void setActive(UUID booking) { db.sql("UPDATE bookings SET status = 1 WHERE id = ?").params(booking).update(); }

    // ---- background sync ----

    @Test
    void backgroundSyncSettlesOpenTransfersAndNeverResends() {
        UUID settlement = seed()[0];
        String id = firstPayoutId(admin());
        makeToss(id, "sent", "tp_1", null, 2);
        assertEquals(1, dev.bean(PayoutSync.class).syncPass());
        Object[] row = db.sql("SELECT state, attempts, provider_transfer_id FROM payouts WHERE id = ?::uuid").params(id)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getInt(2), rs.getString(3)}).single();
        assertEquals(List.of("paid", 1, "tp_1"), List.of(row), "paid by status only, no second send");
        assertEquals("paid", settlementState(settlement));
        assertEquals(1L, db.sql("SELECT count(*) FROM audit_log WHERE action = 'payout.sync' AND actor_role = 'system'").query(Long.class).single());
        assertEquals(1L, db.sql("SELECT count(*) FROM notifications WHERE kind = 'settlement.paid' AND owner_role = 'pro' AND data->>'body' = '80000원'")
                .query(Long.class).single(), "the pro is told");
    }

    @Test
    void backgroundSyncLeavesAnAmbiguousSendForASameKeyResend() {
        seed();
        String id = firstPayoutId(admin());
        makeToss(id, "requested", null, "timeout", 0);
        String keyBefore = payoutRow(id).key();
        dev.bean(PayoutSync.class).syncPass();
        PayoutRow after = payoutRow(id);
        assertEquals("requested", after.state(), "never marked paid without the provider confirming");
        assertEquals(keyBefore, after.key(), "the resend reuses the key, so it cannot pay twice");
    }

    @Test
    void backgroundSyncIgnoresManualRequestedPayouts() {
        seed();
        firstPayoutId(admin());
        assertEquals(0, dev.bean(PayoutSync.class).syncPass());
    }

    @Test
    void ownerAlertsCountStuckAndFailedTransfers() {
        seed();
        String id = firstPayoutId(admin());
        assertEquals(List.of(0L, 0L), List.of(PayoutSync.alertCounts(db)[0], PayoutSync.alertCounts(db)[1]));
        makeToss(id, "sent", "tp_2", null, 1);
        assertEquals(List.of(1L, 0L), List.of(PayoutSync.alertCounts(db)[0], PayoutSync.alertCounts(db)[1]), "open for over 24 h");
        makeToss(id, "failed", null, "잔액 부족", 0);
        assertEquals(List.of(0L, 1L), List.of(PayoutSync.alertCounts(db)[0], PayoutSync.alertCounts(db)[1]), "failed today");
        makeToss(id, "requested", null, "timeout", 0);
        db.sql("UPDATE payouts SET updated_at = now() - interval '31 minutes'").update();
        assertEquals(1L, PayoutSync.unconfirmedCount(db));
    }

    @Test
    void anOpenTossTransferBlocksClearingTheTossCard() {
        seed();
        String id = firstPayoutId(admin());
        makeToss(id, "sent", "tp_open", null, 0);
        assertTrue(PayoutSync.tossTransfersOpen(db), "a sent transfer needs the Toss keys to settle");
        makeToss(id, "paid", "tp_open", null, 0);
        assertFalse(PayoutSync.tossTransfersOpen(db), "settled transfers do not block");
    }

    @Test
    void aSendRefusedForMissingKeysLeavesTheBatchAsItWas() {
        seed();
        String token = admin();
        String id = firstPayoutId(token);
        db.sql("UPDATE payouts SET provider = 'toss', attempts = 0 WHERE id = ?::uuid").params(id).update();
        tossSeller();
        prod.providers().withTossApi("http://127.0.0.1:9");
        PayoutApp.Res r = prod.staff("POST", "/v1/admin/settlements/payouts/" + id + "/send", token, "{}");
        assertEquals("provider_not_configured", r.code(), r.toString());
        Object[] row = db.sql("SELECT state, attempts, failure_reason FROM payouts WHERE id = ?::uuid").params(id)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getInt(2), rs.getString(3)}).single();
        assertEquals(java.util.Arrays.asList("requested", 0, null), java.util.Arrays.asList(row), "no ambiguous-send mark, so the booking is not blocked");
        assertNull(tossMeta(id)[1]);
        assertNull(db.sql("SELECT toss_memo FROM payouts WHERE id = ?::uuid").params(id).query(String.class).list().get(0), "nothing written");
    }

    @Test
    void statusCheckFindsAnAmbiguousSendAtTossByItsRefId() throws Exception {
        String id = (String) ambiguousBatch(0)[0];
        Object other = Json.obj("id", "FPA_other", "refPayoutId", new UUID(0, 0).toString(), "status", "COMPLETED");
        Object ours = Json.obj("id", "FPA_ours", "refPayoutId", id, "status", "IN_PROGRESS");
        try (PayoutApp.TossFake fake = toss(List.of(new PayoutApp.Answer(502, Json.obj())), ok(list(false, other, ours)))) {
            prod.tossPayouts(fake.base);
            prod.bean(PayoutSync.class).syncPass();
        }
        PayoutRow r = payoutRow(id);
        assertEquals(List.of("sent", "FPA_ours"), List.of(r.state(), r.transfer()), "Toss has it: sent, with its id kept");
    }

    @Test
    void statusCheckLeavesASendTossDoesNotListForTheOwner() throws Exception {
        String id = (String) ambiguousBatch(1)[0];
        PayoutRow before = payoutRow(id);
        try (PayoutApp.TossFake fake = toss(List.of(new PayoutApp.Answer(502, Json.obj())), ok(list(false)))) {
            prod.tossPayouts(fake.base);
            assertEquals(0, prod.bean(PayoutSync.class).syncPass());
        }
        assertEquals(before, payoutRow(id), "still ambiguous, same key, for the owner to settle");
        assertEquals("status 502 Bad Gateway", tossMeta(id)[0]);
    }

    @Test
    void ownerNotSentWhenTossListsNothingFailsTheBatchAndKeepsTheKey() throws Exception {
        String id = (String) ambiguousBatch(0)[0];
        String keyBefore = payoutRow(id).key();
        String[] o = owner();
        try (PayoutApp.TossFake fake = toss(List.of(new PayoutApp.Answer(502, Json.obj())), ok(list(false)))) {
            prod.tossPayouts(fake.base);
            PayoutApp.Res r = notSent(prod, id, o[0], o[1]);
            assertEquals("200 failed", r.status() + " " + r.str("state"), r.toString());
        }
        PayoutRow after = payoutRow(id);
        assertEquals(List.of("failed", keyBefore), List.of(after.state(), after.key()), "the owner's word never rotates the key");
        assertEquals(PayoutRoutes.OWNER_NOT_SENT, tossMeta(id)[0]);
    }

    @Test
    void ownerNotSentNeedsTheOwnerAndAStepUp() {
        String id = (String) ambiguousBatch(0)[0];
        prod.tossPayouts("http://127.0.0.1:9");
        String[] o = owner();
        PayoutApp.Res r = notSent(prod, id, o[0], null);
        assertEquals("403 stepup_required", r.status() + " " + r.code(), r.toString());
        String adminToken = admin();
        r = notSent(prod, id, adminToken, PayoutApp.stepup(PayoutApp.staffId(adminToken)));
        assertEquals(403, r.status(), "an admin who is not the owner: " + r);
        db.sql("UPDATE staff SET phone = NULL, alert_phone = NULL WHERE id = ?").params(PayoutApp.staffId(o[0])).update();
        r = notSent(prod, id, o[0], o[1]);
        assertEquals("409 owner_phone_required", r.status() + " " + r.code(), "no SMS route to the owner: " + r);
        assertEquals("requested", payoutRow(id).state());
    }

    @Test
    void ownerNotSentIsRefusedWhenTossShowsTheTransfer() throws Exception {
        String id = (String) ambiguousBatch(0)[0];
        Object ours = Json.obj("id", "FPA_ours", "refPayoutId", id, "status", "IN_PROGRESS");
        String[] o = owner();
        try (PayoutApp.TossFake fake = toss(List.of(new PayoutApp.Answer(502, Json.obj())), ok(list(false, ours)))) {
            prod.tossPayouts(fake.base);
            PayoutApp.Res r = notSent(prod, id, o[0], o[1]);
            assertEquals("409 payout_checked", r.status() + " " + r.code(), r.toString());
        }
        assertEquals("sent", payoutRow(id).state(), "the answer from Toss wins over the owner");
        assertEquals(1L, db.sql("SELECT count(*) FROM audit_log WHERE action = 'payout.sync' AND target = ?").params(id).query(Long.class).single());
    }

    @Test
    void ownerNotSentWhileTossIsUnreachableFailsTheBatchAndKeepsItFixed() {
        Object[] b = ambiguousBatch(0);
        String id = (String) b[0];
        String keyBefore = payoutRow(id).key();
        prod.tossPayouts("http://127.0.0.1:9");
        String[] o = owner();
        UUID booking = bookingOf((UUID) b[1]);
        setActive(booking);
        PayoutApp.Res c = cancel(prod, booking, o[0]);
        assertEquals("settlement_in_transfer", c.code(), "blocked first: " + c);
        PayoutApp.Res r = notSent(prod, id, o[0], o[1]);
        assertEquals("200 failed", r.status() + " " + r.str("state"), r.toString());
        PayoutRow after = payoutRow(id);
        assertEquals("failed", after.state());
        assertEquals(keyBefore, after.key(), "a resend keeps the key, so a send Toss did take is answered, not repeated");
        Object[] audit = db.sql("SELECT actor_id, data::text FROM audit_log WHERE action = 'payout.not_sent' AND target = ?").params(id)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).single();
        assertNotNull(audit[0], "who confirmed it");
        Object detail = SerdeJson.parse((String) audit[1]);
        assertEquals("status 502 Bad Gateway", Json.at(detail, "send_error"), audit[1].toString());
        assertEquals(80_000L, Json.at(detail, "amount"));
        assertEquals("2026-03-12", Json.at(detail, "payout_date"));
        // The first not-sent spent the step-up, so the second needs a fresh one to reach the only-once rule.
        assertEquals(403, notSent(prod, id, o[0], o[1]).status(), "a spent step-up");
        assertEquals(409, notSent(prod, id, o[0], PayoutApp.stepup(PayoutApp.staffId(o[0]))).status(), "only once");
        // Toss may still hold the send under the kept key, so the batch keeps its amount until Toss settles it.
        assertThrows(ApiError.class, () -> tx.executeWithoutResult(s -> PayoutRoutes.detachBooking(db, booking)));
        c = cancel(prod, booking, o[0]);
        assertEquals("settlement_in_transfer", c.code(), c.toString());
    }

    // ---- sends against a Toss fake ----

    @Test
    void aRetryAfterTossFailedTheTransferSendsANewRefPayoutId() throws Exception {
        seed();
        String token = admin();
        String id = firstPayoutId(token);
        tossSeller();
        db.sql("UPDATE payouts SET provider = 'toss' WHERE id = ?::uuid").params(id).update();
        assertEquals("sent", payoutAction(dev, token, id, "send"));
        String first = sentRef(id);
        // Toss's own answer: the transfer FAILED, no money moved.
        try (PayoutApp.TossFake fake = new PayoutApp.TossFake(List.of(new PayoutApp.Answer(502, Json.obj())),
                pid -> ok(Json.obj("id", pid, "status", "FAILED")))) {
            prod.tossPayouts(fake.base);
            prod.bean(PayoutSync.class).syncPass();
        }
        assertEquals("failed", payoutRow(id).state());
        assertEquals("requested", payoutAction(dev, token, id, "retry"));
        assertEquals("sent", payoutAction(dev, token, id, "send"));
        String second = sentRef(id);
        assertNotEquals(first, second, "Toss refuses a refPayoutId it has seen, so the retry needs a new one");
        assertTrue(second.startsWith(id) && second.length() <= 50, "still traceable to the batch, within Toss's 50 chars: " + second);
    }

    @Test
    void anAmbiguousSendKeepsItsRefPayoutIdThroughTheOwnersNotSent() throws Exception {
        String id = (String) ambiguousBatch(0)[0];
        tossSeller();
        String[] o = owner();
        try (PayoutApp.TossFake fake = toss(List.of(new PayoutApp.Answer(502, Json.obj())), ok(list(false)))) {
            prod.tossPayouts(fake.base);
            PayoutApp.Res r = notSent(prod, id, o[0], o[1]);
            assertEquals("200 failed", r.status() + " " + r.str("state"), r.toString());
        }
        assertEquals("requested", payoutAction(dev, o[0], id, "retry"));
        assertEquals("sent", payoutAction(dev, o[0], id, "send"));
        assertEquals(id, sentRef(id), "no Toss answer: the reference stays, so a send Toss did take is never repeated");
    }

    @Test
    void aRefusedResendOfAnAmbiguousSendKeepsItsKeyAndRef() throws Exception {
        String id = (String) ambiguousBatch(0)[0];
        tossSeller();
        String keyBefore = payoutRow(id).key();
        String token = admin();
        PayoutApp.Answer refused = new PayoutApp.Answer(400, Json.obj("code", "INVALID_REQUEST", "message", "이미 사용된 refPayoutId"));
        try (PayoutApp.TossFake fake = toss(List.of(refused), ok(list(false)))) {
            prod.tossPayouts(fake.base);
            for (int i = 0; i < 2; i++) {
                PayoutApp.Res r = prod.staff("POST", "/v1/admin/settlements/payouts/" + id + "/send", token, "{}");
                assertEquals("409 payout_in_transfer", r.status() + " " + r.code(), r.toString());
            }
            PayoutRow after = payoutRow(id);
            assertEquals(List.of("requested", keyBefore), List.of(after.state(), after.key()), "still open for the sync or the owner, same key");
            String[] meta = tossMeta(id);
            assertEquals("이미 사용된 refPayoutId", meta[0]);
            assertNull(meta[1], "the reference is never rotated without an answer from Toss");
            assertEquals(List.of(id, id), fake.sent.stream().map(b -> Json.at(transferIn(b), "refPayoutId")).toList(),
                    "the same refPayoutId every time, so Toss can never take it twice");
        }
    }

    @Test
    void aRefusedFirstSendFailsTheBatchWithANewKeyAndRef() throws Exception {
        seed();
        String token = admin();
        String id = firstPayoutId(token);
        db.sql("UPDATE payouts SET provider = 'toss' WHERE id = ?::uuid").params(id).update();
        tossSeller();
        String keyBefore = payoutRow(id).key();
        try (PayoutApp.TossFake fake = toss(List.of(new PayoutApp.Answer(400, Json.obj("message", "계좌 오류"))), ok(list(false)))) {
            prod.tossPayouts(fake.base);
            PayoutApp.Res r = prod.staff("POST", "/v1/admin/settlements/payouts/" + id + "/send", token, "{}");
            assertEquals("200 failed", r.status() + " " + r.str("state"), r.toString());
            Object sent = transferIn(fake.sent.get(0));
            long net = malkkeum.domain.tax.Tax.payoutWithholding("unset", new malkkeum.domain.Won(80_000)).net().value();
            assertEquals(net, Json.at(sent, "amount", "value"), "the transfer is net of the withholding snapshot");
        }
        assertNotEquals(keyBefore, payoutRow(id).key(), "every earlier send had an answer, so this refusal is definite");
        assertEquals(id + "-1", tossMeta(id)[1]);
        assertEquals("계좌 오류", tossMeta(id)[0]);
    }

    @Test
    void afterTheOwnersNotSentTheBatchBodyStaysFixedUntilASendSettlesIt() throws Exception {
        UUID settlement = seed()[0];
        String token = admin();
        String id = firstPayoutId(token);
        db.sql("UPDATE payouts SET provider = 'toss' WHERE id = ?::uuid").params(id).update();
        tossSeller();
        db.sql("INSERT INTO settings (key, value) VALUES ('business', ?::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value")
                .params("{\"name\":\"가나청소\"}").update();
        PayoutApp.Answer noAnswer = new PayoutApp.Answer(502, Json.obj());
        PayoutApp.Answer mismatch = new PayoutApp.Answer(400, Json.obj("message", "멱등키 요청 내용 불일치"));
        String[] o = owner();
        UUID booking = bookingOf(settlement);
        try (PayoutApp.TossFake fake = toss(List.of(noAnswer, mismatch), ok(list(false)))) {
            prod.tossPayouts(fake.base);
            PayoutApp.Res r = prod.staff("POST", "/v1/admin/settlements/payouts/" + id + "/send", token, "{}");
            assertEquals(503, r.status(), r.toString());
            assertTrue(tossMeta(id)[0].startsWith("provider request failed: status 502 Bad Gateway"), tossMeta(id)[0]);
            String keyBefore = payoutRow(id).key();
            r = notSent(prod, id, o[0], o[1]);
            assertEquals("200 failed", r.status() + " " + r.str("state"), r.toString());
            // The owner may be wrong and Toss may hold the first send under the kept key: the batch must not shrink.
            setActive(booking);
            PayoutApp.Res c = cancel(prod, booking, o[0]);
            assertEquals("409 settlement_in_transfer", c.status() + " " + c.code(), c.toString());
            assertThrows(ApiError.class, () -> tx.executeWithoutResult(s -> PayoutRoutes.detachBooking(db, booking)));
            db.sql("UPDATE settings SET value = '{\"name\":\"다른이름\"}'::jsonb WHERE key = 'business'").update();
            assertEquals("requested", payoutAction(prod, token, id, "retry"));
            r = prod.staff("POST", "/v1/admin/settlements/payouts/" + id + "/send", token, "{}");
            assertEquals("409 payout_in_transfer", r.status() + " " + r.code(), "a refused re-send after the owner's not-sent proves nothing: " + r);
            PayoutRow after = payoutRow(id);
            assertEquals(List.of("requested", keyBefore), List.of(after.state(), after.key()));
            assertNull(tossMeta(id)[1]);
            assertEquals(2, fake.sent.size());
            assertEquals(SerdeJson.write(transferIn(fake.sent.get(0))), SerdeJson.write(transferIn(fake.sent.get(1))), "the same body under the same key");
            assertEquals("가나청소 정산", Json.at(transferIn(fake.sent.get(0)), "transactionDescription"));
        }
        // Toss reports that exact transfer FAILED: settled, so the batch may change again.
        Object failed = Json.obj("entityBody", Json.obj("hasMore", false, "items", List.of(Json.obj("id", "FPA_1", "refPayoutId", id, "status", "FAILED"))));
        try (PayoutApp.TossFake later = toss(List.of(new PayoutApp.Answer(502, Json.obj())), ok(failed))) {
            prod.tossPayouts(later.base);
            prod.bean(PayoutSync.class).syncPass();
        }
        assertEquals("failed", payoutRow(id).state());
        PayoutApp.Res c = cancel(prod, booking, o[0]);
        assertEquals(200, c.status(), c.toString());
        tx.executeWithoutResult(s -> PayoutRoutes.detachBooking(db, booking));
        assertNull(db.sql("SELECT payout_id::text FROM settlements WHERE id = ?").params(settlement).query(String.class).list().get(0), "detached once Toss settled it");
    }

    @Test
    void aRefusedListLookupIsUnreachableSoTheOwnersNotSentStaysOpen() throws Exception {
        String id = (String) ambiguousBatch(0)[0];
        String[] o = owner();
        PayoutApp.Answer refused = new PayoutApp.Answer(400, Json.obj("code", "INVALID_REQUEST", "message", "잘못된 요청"));
        try (PayoutApp.TossFake fake = toss(List.of(new PayoutApp.Answer(502, Json.obj())), refused)) {
            prod.tossPayouts(fake.base);
            PayoutApp.Res r = prod.staff("POST", "/v1/admin/settlements/payouts/" + id + "/sync", o[0], "{}");
            assertEquals("503 provider_unreachable", r.status() + " " + r.code(), r.toString());
            r = notSent(prod, id, o[0], o[1]);
            assertEquals("200 failed", r.status() + " " + r.str("state"), r.toString());
        }
    }

    @Test
    void aRefusedStatusLookupLeavesASentTransferOpen() throws Exception {
        seed();
        String token = admin();
        String id = firstPayoutId(token);
        makeToss(id, "sent", "FPA_1", null, 0);
        try (PayoutApp.TossFake fake = toss(List.of(new PayoutApp.Answer(502, Json.obj())), new PayoutApp.Answer(404, Json.obj("code", "PAYOUT_NOT_FOUND")))) {
            prod.tossPayouts(fake.base);
            PayoutApp.Res r = prod.staff("POST", "/v1/admin/settlements/payouts/" + id + "/sync", token, "{}");
            assertEquals(503, r.status(), r.toString());
        }
        assertEquals("sent", payoutRow(id).state());
    }

    @Test
    void sellerRegistrationNeedsTossModeAVerifiedAccountAndKeepsTheFingerprint() {
        UUID pro = seed()[1];
        String token = admin();
        String body = "{\"business_type\":\"individual\",\"name\":\"홍길동\",\"email\":\"a@b.kr\",\"phone\":\"010-1234-5678\"}";
        PayoutApp.Res r = dev.staff("POST", "/v1/admin/settlements/toss-sellers/" + pro, token, body);
        assertEquals("409 payout_provider", r.status() + " " + r.code(), "manual mode: " + r);
        dev.tossPayouts("http://127.0.0.1:9");
        r = dev.staff("POST", "/v1/admin/settlements/toss-sellers/" + pro, token, body);
        assertEquals(200, r.status(), r.toString());
        assertEquals("APPROVED", r.str("seller_status"));
        assertEquals(1L, Json.at(r.body(), "rev"));
        String[] seller = db.sql("SELECT toss_seller_id, toss_seller_fp FROM pros WHERE id = ?").params(pro)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).single();
        assertEquals("dev_seller_mk" + pro.toString().replace("-", "").substring(0, 12) + "r1", seller[0]);
        assertEquals(PayoutProvider.accountFingerprint("004", "110-123-456789", "홍길동"), seller[1]);
        r = dev.staff("POST", "/v1/admin/settlements/toss-sellers/" + pro, token, "{\"business_type\":\"company\",\"email\":\"a@b.kr\",\"phone\":\"01012345678\"}");
        assertEquals("400 invalid_business", r.status() + " " + r.code());
        assertEquals(2, db.sql("SELECT toss_seller_rev FROM pros WHERE id = ?").params(pro).query(Integer.class).single(), "the refused draft still took revision 2 (it moves before validation, as in Rust)");
        db.sql("UPDATE payout_accounts SET verified_at = NULL").update();
        assertEquals("409 payout_account_unverified", dev.staff("POST", "/v1/admin/settlements/toss-sellers/" + pro, token, body).status() + " "
                + dev.staff("POST", "/v1/admin/settlements/toss-sellers/" + pro, token, body).code());
    }

    @Test
    void taxTypeSnapshotsOntoNewPayoutsAndSplitsTheTransfer() {
        UUID pro = seed()[1];
        String token = admin();
        PayoutApp.Res r = dev.staff("POST", "/v1/admin/settlements/partners/" + pro + "/tax-type", token, "{\"tax_type\":\"business\"}");
        assertEquals(200, r.status(), r.toString());
        assertEquals("business", r.str("tax_type"));
        PayoutApp.Res bad = dev.staff("POST", "/v1/admin/settlements/partners/" + pro + "/tax-type", token, "{\"tax_type\":\"x\"}");
        assertEquals("400 tax_type", bad.status() + " " + bad.code());
        assertEquals(404, dev.staff("POST", "/v1/admin/settlements/partners/" + UUID.randomUUID() + "/tax-type", token, "{\"tax_type\":\"business\"}").status());
        String id = firstPayoutId(token);
        PayoutApp.Res reveal = dev.staff("GET", "/v1/admin/settlements/payouts/" + id + "/account", token, null);
        assertEquals(80_000L, Json.at(reveal.body(), "gross"));
        assertEquals(80_000L, Json.at(reveal.body(), "amount"), "a business partner has nothing withheld");
        db.sql("UPDATE pros SET tax_type = 'freelancer'").update();
        assertEquals("business", db.sql("SELECT tax_type FROM payouts WHERE id = ?::uuid").params(id).query(String.class).single(), "made payouts keep their snapshot");
    }

    // ---- detach_booking (called by the booking cancel) ----

    @Test
    void detachingACancelledBookingShrinksAnUnsentBatch() {
        UUID[] s = seed();
        String id = firstPayoutId(admin());
        UUID other = secondSettlement(s[1]);
        UUID batch = UUID.fromString(id);
        db.sql("UPDATE settlements SET payout_id = ? WHERE id = ?").params(batch, other).update();
        db.sql("UPDATE payouts SET amount = 160000, items = 2 WHERE id = ?").params(batch).update();
        tx.executeWithoutResult(x -> PayoutRoutes.detachBooking(db, bookingOf(s[0])));
        Object[] row = db.sql("SELECT amount, items FROM payouts WHERE id = ?").params(batch).query((rs, n) -> new Object[] {rs.getLong(1), rs.getInt(2)}).single();
        assertEquals(List.of(80_000L, 1), List.of(row), "batch shrinks to the remaining job");
        assertNull(db.sql("SELECT payout_id::text FROM settlements WHERE id = ?").params(s[0]).query(String.class).list().get(0), "cancelled job is detached");
        tx.executeWithoutResult(x -> PayoutRoutes.detachBooking(db, bookingOf(other)));
        assertEquals(0L, db.sql("SELECT count(*) FROM payouts WHERE id = ?").params(batch).query(Long.class).single(), "an emptied batch is deleted");
    }

    /** rust: payout_flow.rs::cancelling_a_booking_takes_it_out_of_an_unsent_batch, through the staff cancel route. */
    @Test
    void cancellingABookingTakesItOutOfAnUnsentBatch() {
        UUID[] s = seed();
        String id = firstPayoutId(admin());
        UUID other = secondSettlement(s[1]);
        UUID batch = UUID.fromString(id);
        db.sql("UPDATE settlements SET payout_id = ? WHERE id = ?").params(batch, other).update();
        db.sql("UPDATE payouts SET amount = 160000, items = 2 WHERE id = ?").params(batch).update();
        setActive(bookingOf(s[0]));
        PayoutApp.Res c = cancel(dev, bookingOf(s[0]), admin());
        assertEquals(200, c.status(), c.toString());
        assertEquals("held", db.sql("SELECT state FROM settlements WHERE id = ?").params(s[0]).query(String.class).single());
        Object[] row = db.sql("SELECT amount, items FROM payouts WHERE id = ?").params(batch).query((rs, n) -> new Object[] {rs.getLong(1), rs.getInt(2)}).single();
        assertEquals(List.of(80_000L, 1), List.of(row), "batch shrinks to the remaining job");
        assertNull(db.sql("SELECT payout_id::text FROM settlements WHERE id = ?").params(s[0]).query(String.class).list().get(0), "cancelled job is detached");
    }

    /** rust: payout_flow.rs::cancel_is_refused_while_the_transfer_is_at_the_provider. */
    @Test
    void cancelIsRefusedWhileTheTransferIsAtTheProvider() {
        UUID settlement = seed()[0];
        String id = firstPayoutId(admin());
        makeToss(id, "sent", "tp_3", null, 0);
        setActive(bookingOf(settlement));
        PayoutApp.Res c = cancel(dev, bookingOf(settlement), admin());
        assertEquals("409 settlement_in_transfer", c.status() + " " + c.code(), c.toString());
    }

    /** rust: payout_flow.rs::refund_waits_for_a_send_in_flight_and_refuses_without_moving_money. */
    @Test
    void refundWaitsForASendInFlightAndRefusesWithoutMovingMoney() throws Exception {
        UUID settlement = seed()[0];
        String token = admin();
        UUID batch = UUID.fromString(firstPayoutId(token));
        UUID booking = bookingOf(settlement);
        setActive(booking);
        UUID payment = db.sql("""
                INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key)
                 VALUES (?, 100000, 'full', 'paid', 'fake', 'tx-race', 'pay-race') RETURNING id""").params(booking).query(UUID.class).single();
        // A send holds the batch row while it calls Toss; the cancel must wait for it before any refund.
        PayoutApp.Res c;
        try (java.sql.Connection sending = malkkeum.api.core.Db.connect(malkkeum.api.core.Db.target(t.url(),
                new malkkeum.api.core.Config.DbSettings(1, 30_000, 60_000, 500)))) {
            sending.setAutoCommit(false);
            try (java.sql.PreparedStatement ps = sending.prepareStatement("SELECT id FROM payouts WHERE id = ? FOR UPDATE")) {
                ps.setObject(1, batch);
                ps.executeQuery().close();
            }
            java.util.concurrent.CompletableFuture<PayoutApp.Res> cancel = java.util.concurrent.CompletableFuture.supplyAsync(() -> cancel(dev, booking, token));
            Thread.sleep(300);
            try (java.sql.PreparedStatement ps = sending.prepareStatement("UPDATE payouts SET state = 'sent', attempts = 1, provider_transfer_id = 'tp_race' WHERE id = ?")) {
                ps.setObject(1, batch);
                ps.executeUpdate();
            }
            sending.commit();
            c = cancel.get();
        }
        assertEquals("409 settlement_in_transfer", c.status() + " " + c.code(), c.toString());
        Object[] pay = db.sql("SELECT refunded_amount, status FROM payments WHERE id = ?").params(payment).query((rs, n) -> new Object[] {rs.getLong(1), rs.getString(2)})
                .single();
        assertEquals(List.of(0L, "paid"), List.of(pay), "nothing refunded for a job that stays active");
        assertEquals(1, db.sql("SELECT status FROM bookings WHERE id = ?").params(booking).query(Integer.class).single());
    }

    @Test
    void detachIsRefusedWhileTheTransferIsAtTheProviderButNotAfterAFailure() {
        UUID settlement = seed()[0];
        String id = firstPayoutId(admin());
        makeToss(id, "sent", "tp_3", null, 0);
        ApiError e = assertThrows(ApiError.class, () -> tx.executeWithoutResult(x -> PayoutRoutes.detachBooking(db, bookingOf(settlement))));
        assertEquals("settlement_in_transfer", e.code());
        assertEquals(id, db.sql("SELECT payout_id::text FROM settlements WHERE id = ?").params(settlement).query(String.class).single(), "nothing changed");
        // Toss declined the transfer: no money moved, so the job can still be cancelled.
        makeToss(id, "failed", null, "계좌 오류", 0);
        tx.executeWithoutResult(x -> PayoutRoutes.detachBooking(db, bookingOf(settlement)));
        assertNull(db.sql("SELECT payout_id::text FROM settlements WHERE id = ?").params(settlement).query(String.class).list().get(0));
        setActive(bookingOf(settlement));
        PayoutApp.Res c = cancel(dev, bookingOf(settlement), admin());
        assertEquals(200, c.status(), "rust: failed_toss_transfer_does_not_block_a_cancel: " + c);
    }

    // ---- webhooks (tests/webhooks.rs, tests/setup.rs) ----

    static final String TOSS_BODY = "{\"eventType\":\"payout.changed\",\"entityBody\":{\"id\":\"p1\"}}";

    static int hook(PayoutApp app, String time, String signature, String body) {
        try {
            java.net.http.HttpRequest.Builder b = java.net.http.HttpRequest.newBuilder(java.net.URI.create(app.base + "/v1/webhooks/toss"))
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).header("content-type", "application/json")
                    .header("tosspayments-webhook-transmission-time", time);
            if (!signature.isEmpty()) b.header("tosspayments-webhook-signature", signature);
            return java.net.http.HttpClient.newHttpClient().send(b.build(), java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String sign(String key, String time, String body) {
        return "v1:" + malkkeum.api.security.Codec.b64(malkkeum.api.security.Codec.hmacSha256(malkkeum.api.security.Codec.utf8(key),
                malkkeum.api.security.Codec.utf8(body + ":" + time)));
    }

    @Test
    void tossWebhookIgnoresTheBodyAndKicksOnePass() {
        int before = PayoutSync.KICK_CALLS.get();
        assertEquals(200, hook(dev, "", "", "not even json"));
        assertEquals(1, PayoutSync.KICK_CALLS.get() - before);
    }

    @Test
    void tossWebhookChecksTheSignatureOnceASecurityKeyIsSaved() {
        String time = "1800000000";
        assertEquals(200, hook(dev, time, "", TOSS_BODY), "dev mode without a key accepts unsigned smoke events");
        dev.tossPayouts("http://127.0.0.1:9");
        assertEquals(401, hook(dev, time, "", TOSS_BODY), "unsigned event refused once a key exists");
        assertEquals(401, hook(dev, time, "v1:AAAA", TOSS_BODY), "made-up signature");
        assertEquals(401, hook(dev, time, sign("not-the-security-key", time, TOSS_BODY), TOSS_BODY), "signed with another key");
        String signed = sign(PayoutApp.SECURITY_HEX, time, TOSS_BODY);
        assertEquals(401, hook(dev, time, signed, "{\"eventType\":\"payout.changed\"}"), "body changed after signing");
        assertEquals(401, hook(dev, "1800000001", signed, TOSS_BODY), "transmission time changed");
        assertEquals(200, hook(dev, time, signed, TOSS_BODY), "a correct signature is accepted");
    }

    @Test
    void tossWebhookIsUnavailableOutsideDevModeWithoutAKey() {
        assertEquals(503, hook(prod, "1800000000", sign(PayoutApp.SECURITY_HEX, "1800000000", TOSS_BODY), TOSS_BODY));
        prod.tossPayouts("http://127.0.0.1:9");
        assertEquals(401, hook(prod, "1800000000", "v1:AAAA", TOSS_BODY));
        assertEquals(200, hook(prod, "1800000000", sign(PayoutApp.SECURITY_HEX, "1800000000", TOSS_BODY), TOSS_BODY));
        assertEquals(1L, db.sql("SELECT count(*) FROM ops_failures WHERE integration = 'toss_webhook' AND code = 'bad_signature'").query(Long.class).single(),
                "production records the bad signature for the alert rules");
    }

    // ---- tax invoices: settle link and full refund (tests/tax_invoices.rs) ----

    /** A paid booking with its checkout and one Toss payment: (booking, payment, checkout). */
    static UUID[] paidBooking(String phone) {
        UUID user = one("INSERT INTO users (phone, name) VALUES (?, 'refund') RETURNING id", phone);
        UUID booking = one("""
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount, created_at)
                VALUES (?, ?, 'studio', '{}'::jsonb, '11680', '2026-03-15', 10, 1, 110000, 110000, 0, now()) RETURNING id""", "BKR-" + phone, user);
        UUID checkout = one("""
                INSERT INTO checkouts (user_id, kind, booking_id, method, amount, status, expires_at)
                VALUES (?, 'booking', ?, 'card', 110000, 'paid', now() + interval '1 day') RETURNING id""", user, booking);
        UUID payment = one("""
                INSERT INTO payments (booking_id, amount, kind, status, refunded_amount, provider, provider_tx_id, idempotency_key)
                VALUES (?, 110000, 'full', 'paid', 0, 'tosspayments', ?, ?) RETURNING id""", booking, "tx-" + phone, "tx-" + phone);
        return new UUID[] {booking, payment, checkout};
    }

    static UUID queuedRequest(UUID checkout, UUID payment, boolean exported) {
        return one("""
                INSERT INTO tax_invoice_requests (checkout_id, payment_id, business_number, company_name, email, state, exported_at)
                VALUES (?, ?, '2208162517', 'REFUND-CO', 'tax@example.test', 'requested', CASE WHEN ? THEN now() END) RETURNING id""", checkout, payment, exported);
    }

    static String requestState(UUID id) { return db.sql("SELECT state FROM tax_invoice_requests WHERE id = ?").params(id).query(String.class).single(); }

    static long refundNotes(UUID payment) {
        return db.sql("SELECT count(*) FROM audit_log WHERE action = 'tax_invoice.refund_needs_cancel' AND data->>'payment' = ?").params(payment.toString())
                .query(Long.class).single();
    }

    /** What the full refund of the booking cancel runs inside its transaction. */
    static void fullRefund(UUID payment) {
        tx.executeWithoutResult(s -> TaxInvoiceRoutes.cancelForRefundedPayment(db, payment, new BookingMoney.Actor("staff", UUID.randomUUID())));
    }

    @Test
    void fullRefundCancelsTheQueuedTaxInvoiceRequest() {
        UUID[] p = paidBooking("01070000301");
        UUID request = queuedRequest(p[2], p[1], false);
        fullRefund(p[1]);
        assertEquals("cancelled", requestState(request));
    }

    @Test
    void exportedRequestIsNotCancelledAndRaisesAnOpsNote() {
        UUID[] p = paidBooking("01070000302");
        UUID request = queuedRequest(p[2], p[1], true);
        fullRefund(p[1]);
        assertEquals("requested", requestState(request), "the owner already has this one");
        assertEquals(1, refundNotes(p[1]));
    }

    @Test
    void issuedRequestStaysIssuedAndRaisesAnOpsNoteOnFullRefund() {
        UUID[] p = paidBooking("01070000303");
        UUID request = queuedRequest(p[2], p[1], false);
        db.sql("UPDATE tax_invoice_requests SET state = 'issued', approval_number = 'APR-1', issued_on = now()::date WHERE id = ?").params(request).update();
        fullRefund(p[1]);
        assertEquals("issued", requestState(request), "an issued invoice is only cancelled by the owner on 홈택스");
        assertEquals(1, refundNotes(p[1]));
    }

    @Test
    void fullRefundBeforeSettlementLinkCancelsThePendingRequest() {
        UUID[] p = paidBooking("01070000304");
        db.sql("UPDATE checkouts SET provider_payment_id = 'tx-01070000304' WHERE id = ?").params(p[2]).update();
        UUID request = one("""
                INSERT INTO tax_invoice_requests (checkout_id, business_number, company_name, email, state)
                VALUES (?, '2208162517', 'LATE-CO', 'tax@example.test', 'pending') RETURNING id""", p[2]);
        fullRefund(p[1]);
        TaxInvoiceRoutes.onSettled(db, p[2], "tosspayments", "tx-01070000304");
        assertEquals("cancelled", requestState(request), "the refund ran before the link");
    }

    @Test
    void settlementLinkDoesNotQueueAPaymentAlreadyRefunded() {
        UUID[] p = paidBooking("01070000305");
        db.sql("UPDATE payments SET status = 'refunded', refunded_amount = amount WHERE id = ?").params(p[1]).update();
        UUID request = one("""
                INSERT INTO tax_invoice_requests (checkout_id, business_number, company_name, email, state)
                VALUES (?, '2208162517', 'LINK-CO', 'tax@example.test', 'pending') RETURNING id""", p[2]);
        TaxInvoiceRoutes.onSettled(db, p[2], "tosspayments", "tx-01070000305");
        assertEquals("cancelled", requestState(request), "never queued for the owner");
    }

    @Test
    void settlementLinkQueuesAPaidPaymentForTheOwner() {
        UUID[] p = paidBooking("01070000306");
        UUID request = one("""
                INSERT INTO tax_invoice_requests (checkout_id, business_number, company_name, email, state)
                VALUES (?, '2208162517', 'PAID-CO', 'tax@example.test', 'pending') RETURNING id""", p[2]);
        TaxInvoiceRoutes.onSettled(db, p[2], "tosspayments", "tx-01070000306");
        assertEquals("requested", requestState(request));
        assertEquals(p[1], db.sql("SELECT payment_id FROM tax_invoice_requests WHERE id = ?").params(request).query(UUID.class).single());
    }
}
