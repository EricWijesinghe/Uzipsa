package malkkeum.api.routes;

import static malkkeum.api.MoneyDb.kstToday;
import static malkkeum.api.MoneyDb.weekdayIndex;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.MoneyDb;
import malkkeum.api.core.ApiError;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Providers;
import malkkeum.api.jobs.SubscriptionEngine.PassReport;
import malkkeum.api.security.Crypto;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/subscriptions.rs — the engine-driven cases (planning, the day-before charge, declines and pause, partner
 * continuity, slot capacity, open and retired-gateway charges) on a migrated scratch database, in dev mode (the
 * fake_decline billing key is the mock decline). Subscriptions are created through the create handler's body; the
 * HTTP-level cases (skip, move, pause, cancel, policy, partner list, guards) are in the contract suite.
 */
class SubscriptionDbTest {
    private static MoneyDb m;
    private static SubscriptionRoutes routes;

    @BeforeAll
    static void open() throws Exception {
        Optional<MoneyDb> o = MoneyDb.open("j7b_subs");
        assumeTrue(o.isPresent(), "TEST_DATABASE_URL not set");
        m = o.get();
        routes = new SubscriptionRoutes(m.db, m.tx, null, m.engine, null);
    }

    @BeforeEach
    void fresh() {
        m.reset();
        m.seedCatalog();
    }

    private Map<String, Object> subscribe(MoneyDb.Customer c, int weekday, long cadence, int hour, UUID pro) {
        var body = new SubscriptionRoutes.CreateSub("studio", null, c.address(), c.card(), cadence, weekday, hour, pro);
        return routes.create(c.user(), body, weekday, hour, null);
    }

    @SuppressWarnings("unchecked")
    private static UUID subId(Map<String, Object> view) { return UUID.fromString((String) ((Map<String, Object>) view.get("subscription")).get("id")); }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> visits(Map<String, Object> view) { return (List<Map<String, Object>>) view.get("visits"); }

    private static int tomorrowWd() { return weekdayIndex(kstToday().plusDays(1)); }

    private PassReport pass() { return m.engine.pass(); }

    private List<Object> subStatus(UUID id) {
        return Sql.on(m.db, "SELECT status, paused_reason, consecutive_failures FROM subscriptions WHERE id = $1", id)
                .query((rs, n) -> List.<Object>of(rs.getString(1), String.valueOf(rs.getString(2)), rs.getInt(3))).single();
    }

    private long notices(String kind, UUID owner) {
        return m.count("SELECT count(*) FROM notifications WHERE kind = $1 AND ($2::uuid IS NULL OR owner_id = $2)", kind, owner);
    }

    private void useDecliningCard(MoneyDb.Customer c) {
        Crypto.SealedBillingKey k = Crypto.sealBillingKey(MoneyDb.DATA_KEY, Providers.FAKE_DECLINE_KEY);
        Sql.on(m.db, "UPDATE payment_methods SET billing_key = $2, billing_key_digest = $3 WHERE id = $1", c.card(), k.sealed(), k.digest()).update();
    }

    private void openRetryWindow(UUID id) { Sql.on(m.db, "UPDATE subscription_visits SET retry_at = NULL WHERE subscription_id = $1", id).update(); }

    private record Visit(String state, String paymentRef, OffsetDateTime retryAt) {}

    private Visit visitOn(UUID sub, LocalDate date) {
        return Sql.on(m.db, "SELECT state, payment_ref, retry_at FROM subscription_visits WHERE subscription_id = $1 AND visit_date = $2", sub, date)
                .query((rs, n) -> new Visit(rs.getString(1), rs.getString(2), rs.getObject(3, OffsetDateTime.class))).single();
    }

    private long refundsOf(String txId) {
        return m.count("SELECT count(*) FROM refund_queue WHERE provider = 'tosspayments_billing' AND tx_id = $1 AND done_at IS NOT NULL", txId);
    }

    private long[] portoneFlags() {
        return new long[] {m.count("SELECT count(*) FROM cases WHERE kind = 'payment_dispute' AND source = 'provider' AND summary LIKE '%PortOne%'"),
            m.count("SELECT count(*) FROM ops_failures WHERE integration = 'payment_stuck' AND code = 'retired_gateway'")};
    }

    @Test
    void createPlansVisitsOnTheRequestedWeekday() {
        var c = m.customer("010-7000-0001");
        var body = subscribe(c, 2, 1, 9, null);
        List<Map<String, Object>> planned = visits(body).stream().filter(v -> v.get("state").equals("planned")).toList();
        assertTrue(planned.size() >= 3, body.toString());
        for (var v : planned) {
            LocalDate d = LocalDate.parse((String) v.get("visit_date"));
            assertEquals(2, weekdayIndex(d), v.toString());
            assertTrue(d.isAfter(kstToday()) && !d.isAfter(kstToday().plusDays(28)), v.toString());
            assertEquals(9L, v.get("start_hour"));
        }
    }

    @Test
    void dueVisitIsBookedAndChargedAtThePolicyDiscount() {
        m.setPolicy(10);
        var c = m.customer("010-7000-0003");
        var body = subscribe(c, tomorrowWd(), 1, 9, null);
        @SuppressWarnings("unchecked")
        var sub = (Map<String, Object>) body.get("subscription");
        assertEquals(10L, sub.get("discount_percent"));
        assertEquals(1, pass().booked());
        UUID id = subId(body);
        List<Object> b = Sql.on(m.db, "SELECT list_price, discount, paid_amount, subscription_id FROM bookings WHERE subscription_id = $1", id)
                .query((rs, n) -> List.<Object>of(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getObject(4, UUID.class))).single();
        long list = (Long) b.get(0);
        assertEquals(id, b.get(3));
        assertEquals(list / 10, b.get(1), "10% of the list price");
        assertEquals(list - list / 10, b.get(2));
        String provider = Sql.on(m.db, "SELECT provider FROM payments WHERE booking_id = (SELECT id FROM bookings WHERE subscription_id = $1)", id)
                .query(String.class).single();
        assertEquals("tosspayments_billing", provider, "a saved-card charge is made on the Toss 자동결제 MID");
        assertTrue(visits(SubscriptionRoutes.view(m.db, id)).stream().anyMatch(v -> v.get("state").equals("booked")));
    }

    @Test
    void declinedCardRetriesThenPausesUntilANewCard() {
        var c = m.customer("010-7000-0004");
        useDecliningCard(c);
        UUID id = subId(subscribe(c, tomorrowWd(), 1, 9, null));
        PassReport first = pass();
        assertEquals(List.of(0L, 1L), List.of(first.booked(), first.failed()), first.toString());
        assertEquals(0, m.count("SELECT count(*) FROM bookings WHERE subscription_id = $1", id), "a declined charge leaves no booking");
        assertEquals(1, subStatus(id).get(2));
        for (int i = 0; i < 2; i++) {
            openRetryWindow(id);
            pass();
        }
        assertEquals(List.of("paused", "payment", 3), subStatus(id));
        openRetryWindow(id);
        assertEquals(0, pass().booked(), "paused: no charge, even with the window open");
        Crypto.SealedBillingKey k = Crypto.sealBillingKey(MoneyDb.DATA_KEY, "bk_test_second_" + c.user());
        UUID second = Sql.on(m.db, "INSERT INTO payment_methods (user_id, provider, billing_key, billing_key_digest, display_name) VALUES ($1, 'pg', $2, $3, 'card 2') RETURNING id",
                c.user(), k.sealed(), k.digest()).query(UUID.class).single();
        // The resume route's update (POST /v1/subscriptions/{id}/resume with the new card; the route is covered over HTTP).
        Sql.on(m.db, """
                UPDATE subscriptions SET status = 'active', paused_reason = NULL, consecutive_failures = 0,
                           payment_method_id = COALESCE($2, payment_method_id), updated_at = now()
                         WHERE id = $1 AND status = 'paused'""", id, second).update();
        assertEquals("active", subStatus(id).get(0));
        assertEquals(1, pass().booked());
    }

    @Test
    void preferredPartnerGetsTheVisit() {
        var c = m.customer("010-7000-0005");
        UUID pro = m.verifiedPro("010-7000-0900");
        m.verifiedPro("010-7000-0901");
        UUID id = subId(subscribe(c, tomorrowWd(), 1, 9, pro));
        assertEquals(1, pass().booked());
        List<Object> b = Sql.on(m.db, "SELECT pro_id, status, assignee_id IS NOT NULL FROM bookings WHERE subscription_id = $1", id)
                .query((rs, n) -> List.<Object>of(rs.getObject(1, UUID.class), (int) rs.getShort(2), rs.getBoolean(3))).single();
        assertEquals(List.of(pro, 2, true), b);
    }

    /** Crew and pool rows are never a customer's preferred partner, and a partner turned crew stops taking the visits. */
    @Test
    void crewRowsAreNeitherPreferredNorAssigned() {
        var c = m.customer("010-7000-0006");
        UUID crew = m.verifiedPro("010-7000-0902");
        Sql.on(m.db, "UPDATE pros SET kind = 'crew' WHERE id = $1", crew).update();
        assertEquals("pro_not_found", assertThrows(ApiError.class, () -> subscribe(c, tomorrowWd(), 1, 9, crew)).code());
        UUID pro = m.verifiedPro("010-7000-0903");
        UUID id = subId(subscribe(c, tomorrowWd(), 1, 9, pro));
        Sql.on(m.db, "UPDATE pros SET kind = 'crew' WHERE id = $1", pro).update();
        assertEquals(1, pass().booked());
        assertNull(Sql.on(m.db, "SELECT pro_id FROM bookings WHERE subscription_id = $1", id).query((rs, n) -> rs.getObject(1, UUID.class)).single());
    }

    @Test
    void planningFallsBackWhenTheCustomersWindowIsFull() {
        Sql.on(m.db, "INSERT INTO slot_capacity (start_hour, capacity) VALUES (9, 0) ON CONFLICT (start_hour) DO UPDATE SET capacity = 0").update();
        var body = subscribe(m.customer("010-7000-0006"), 2, 1, 9, null);
        assertFalse(visits(body).isEmpty());
        assertTrue(visits(body).stream().allMatch(v -> v.get("start_hour").equals(8L)), body.toString());
    }

    @Test
    void visitMovedToAnotherWindowTellsTheCustomer() {
        var c = m.customer("010-7000-0010");
        m.closeSlot(9);
        var body = subscribe(c, 2, 1, 9, null);
        long planned = visits(body).stream().filter(v -> v.get("state").equals("planned")).count();
        assertTrue(planned >= 3, body.toString());
        assertEquals(planned, notices("subscription.visit_moved", c.user()), "one notice per moved visit");
        assertEquals(0, m.count("SELECT count(*) FROM notification_outbox"), "delivered rows leave the outbox");
    }

    @Test
    void visitWithNoFreeWindowTellsTheCustomerAndStaff() {
        for (int h : new int[] {8, 9, 13, 14}) m.closeSlot(h);
        var c = m.customer("010-7000-0011");
        var body = subscribe(c, 2, 1, 9, null);
        long planned = visits(body).stream().filter(v -> v.get("state").equals("planned")).count();
        assertTrue(planned >= 3, body.toString());
        assertEquals(planned, notices("subscription.visit_unplaced", c.user()));
        assertEquals(0, notices("subscription.capacity_full", null), "staff alerts have no inbox");
    }

    @Test
    void bookingThatFailsAfterTheChargeIsRefunded() {
        var c = m.customer("010-7000-0012");
        var body = subscribe(c, tomorrowWd(), 1, 9, null);
        assertFalse(visits(body).isEmpty());
        // The window fills between the seat check and the booking: the charge goes through, then the booking is refused.
        m.db.sql("""
                CREATE OR REPLACE FUNCTION close_slot_on_charge() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
                  INSERT INTO slot_capacity (start_hour, capacity) VALUES (9, 0) ON CONFLICT (start_hour) DO UPDATE SET capacity = 0;
                  RETURN NEW; END $$""").update();
        m.db.sql("""
                CREATE TRIGGER close_slot_on_charge AFTER UPDATE OF payment_ref ON subscription_visits
                  FOR EACH ROW WHEN (NEW.payment_ref IS NOT NULL) EXECUTE FUNCTION close_slot_on_charge()""").update();
        try {
            PassReport r = pass();
            assertEquals(List.of(0L, 1L), List.of(r.booked(), r.failed()), r.toString());
            assertEquals(1, m.count("SELECT count(*) FROM refund_queue"));
            assertEquals(1, m.count("SELECT count(*) FROM refund_queue WHERE done_at IS NOT NULL"), "the charge is refunded and the refund is recorded");
            assertEquals(1, notices("subscription.slot_full_refunded", c.user()));
            assertEquals(0, notices("subscription.slot_full", c.user()));
        } finally {
            m.db.sql("DROP TRIGGER close_slot_on_charge ON subscription_visits").update();
            m.db.sql("DROP FUNCTION close_slot_on_charge()").update();
        }
    }

    @Test
    void visitThatPassedUnpaidBecomesMissed() {
        UUID id = subId(subscribe(m.customer("010-7000-0013"), tomorrowWd(), 1, 9, null));
        Sql.on(m.db, "UPDATE subscription_visits SET visit_date = $2 WHERE subscription_id = $1 AND visit_date = $3", id, kstToday().minusDays(1),
                kstToday().plusDays(1)).update();
        assertTrue(pass().missed() >= 1);
        assertEquals(1, m.count("SELECT count(*) FROM subscription_visits WHERE subscription_id = $1 AND state = 'missed'", id));
    }

    @Test
    void plannedVisitsHoldTheSlotSoALaterSubscriptionIsPlacedElsewhere() {
        Sql.on(m.db, "INSERT INTO slot_capacity (start_hour, capacity) VALUES (9, 1) ON CONFLICT (start_hour) DO UPDATE SET capacity = 1").update();
        subscribe(m.customer("010-7000-0030"), tomorrowWd(), 1, 9, null);
        var body = subscribe(m.customer("010-7000-0031"), tomorrowWd(), 1, 9, null);
        assertFalse(visits(body).isEmpty());
        assertTrue(visits(body).stream().noneMatch(v -> v.get("start_hour").equals(9L)), body.toString());
    }

    @Test
    void aPausedSubscriptionReleasesItsPlannedSeats() {
        Sql.on(m.db, "INSERT INTO slot_capacity (start_hour, capacity) VALUES (9, 1) ON CONFLICT (start_hour) DO UPDATE SET capacity = 1").update();
        UUID id = subId(subscribe(m.customer("010-7000-0034"), tomorrowWd(), 1, 9, null));
        SubscriptionRoutes.transition(m.db, id, "active", "paused", "customer");
        var body = subscribe(m.customer("010-7000-0035"), tomorrowWd(), 1, 9, null);
        assertTrue(visits(body).stream().allMatch(v -> v.get("start_hour").equals(9L)), body.toString());
    }

    @Test
    void aFullSlotAtChargeTimeIsRetriedWithoutPausingForPayment() {
        var c = m.customer("010-7000-0032");
        UUID id = subId(subscribe(c, tomorrowWd(), 1, 9, null));
        m.closeSlot(9);
        for (int i = 0; i < 3; i++) {
            openRetryWindow(id);
            assertEquals(1, pass().failed());
        }
        assertEquals(List.of("active", "null", 0), subStatus(id));
        assertEquals(0, m.count("SELECT count(*) FROM refund_queue"), "a full slot never charges the card");
        assertEquals(0, notices("subscription.payment_failed", c.user()));
        assertEquals(1, notices("subscription.slot_full", c.user()));
    }

    @Test
    void aChargeStillOpenAtDayEndIsSettledBeforeTheVisitIsMissed() {
        UUID id = subId(subscribe(m.customer("010-7000-0033"), tomorrowWd(), 1, 9, null));
        Sql.on(m.db, "UPDATE subscription_visits SET visit_date = $2, payment_ref = 'subvisit-open-1', payment_provider = 'tosspayments_billing' WHERE subscription_id = $1 AND visit_date = $3",
                id, kstToday(), kstToday().plusDays(1)).update();
        pass();
        Visit v = visitOn(id, kstToday());
        assertEquals("missed", v.state());
        assertNull(v.paymentRef());
    }

    @Test
    void aChargeLeftOpenWhenTheVisitIsSkippedIsStillSettled() {
        LocalDate day = kstToday().plusDays(2);
        UUID id = subId(subscribe(m.customer("010-7000-0036"), weekdayIndex(day), 1, 9, null));
        Sql.on(m.db, "UPDATE subscription_visits SET state = 'skipped', payment_ref = 'subvisit-skipped-1', payment_provider = 'tosspayments_billing' WHERE subscription_id = $1 AND visit_date = $2",
                id, day).update();
        pass();
        assertNull(visitOn(id, day).paymentRef());
        assertEquals("skipped", visitOn(id, day).state());
    }

    @Test
    void aDeclineTooLateForARetryMarksTheVisitMissedAndSaysSo() {
        var c = m.customer("010-7000-0037");
        useDecliningCard(c);
        LocalDate tomorrow = kstToday().plusDays(1);
        UUID id = subId(subscribe(c, weekdayIndex(tomorrow), 1, 9, null));
        Instant windowClose = tomorrow.atStartOfDay().toInstant(ZoneOffset.UTC).minus(Duration.ofHours(9));
        assertEquals(1, m.engine.passAt(windowClose.minus(Duration.ofMinutes(2))).failed());
        Visit v = visitOn(id, tomorrow);
        assertEquals(List.of("missed", "null", "null"), List.of(v.state(), String.valueOf(v.paymentRef()), String.valueOf(v.retryAt())));
        assertEquals(1, notices("subscription.payment_failed", c.user()));
        assertEquals(1, notices("subscription.visit_missed", c.user()));
    }

    @Test
    void aVisitBlockedByARemovedCardSaysWhy() {
        var c = m.customer("010-7000-0038");
        subscribe(c, tomorrowWd(), 1, 9, null);
        Sql.on(m.db, "UPDATE payment_methods SET deleted_at = now() WHERE id = $1", c.card()).update();
        assertEquals(1, pass().failed());
        assertEquals(0, notices("subscription.payment_failed", c.user()));
        assertEquals(1, notices("subscription.visit_blocked", c.user()));
    }

    @Test
    void aChargeCapturedForAVisitWhoseDayCameIsRefunded() {
        var c = m.customer("010-7000-0039");
        UUID id = subId(subscribe(c, tomorrowWd(), 1, 9, null));
        Sql.on(m.db, "UPDATE subscription_visits SET visit_date = $2, payment_ref = 'dev:paid', payment_provider = 'tosspayments_billing' WHERE subscription_id = $1 AND visit_date = $3",
                id, kstToday(), kstToday().plusDays(1)).update();
        pass();
        Visit v = visitOn(id, kstToday());
        assertEquals(List.of("missed", "null"), List.of(v.state(), String.valueOf(v.paymentRef())));
        assertEquals(1, refundsOf("dev:paid"), "the captured money goes back");
        assertEquals(1, notices("subscription.visit_missed", c.user()));
    }

    @Test
    void aChargeStillOpenAtTheGatewayWaitsBeforeTheVisitIsMissed() {
        var c = m.customer("010-7000-0040");
        UUID id = subId(subscribe(c, tomorrowWd(), 1, 9, null));
        Sql.on(m.db, "UPDATE subscription_visits SET visit_date = $2, payment_ref = 'dev:virtual_account', payment_provider = 'tosspayments_billing' WHERE subscription_id = $1 AND visit_date = $3",
                id, kstToday(), kstToday().plusDays(1)).update();
        assertEquals(0, pass().missed());
        Visit v = visitOn(id, kstToday());
        assertEquals(List.of("planned", "dev:virtual_account"), List.of(v.state(), v.paymentRef()));
        assertEquals(0, refundsOf("dev:virtual_account"));
        assertEquals(0, notices("subscription.visit_missed", c.user()));
    }

    @Test
    void aChargeTheEngineRefundedItselfIsNotACardDecline() {
        var c = m.customer("010-7000-0041");
        LocalDate tomorrow = kstToday().plusDays(1);
        UUID id = subId(subscribe(c, weekdayIndex(tomorrow), 1, 9, null));
        Sql.on(m.db, "UPDATE subscription_visits SET payment_ref = 'dev:cancelled', payment_provider = 'tosspayments_billing' WHERE subscription_id = $1 AND visit_date = $2",
                id, tomorrow).update();
        m.db.sql("INSERT INTO refund_queue (provider, tx_id, amount, cancellable, next_at, done_at) VALUES ('tosspayments_billing', 'dev:cancelled', 1, 1, now(), now())").update();
        assertEquals(1, pass().failed());
        assertEquals(List.of("active", "null", 0), subStatus(id), "the engine's own refund is not a card decline");
        assertEquals(0, notices("subscription.payment_failed", c.user()));
        Visit v = visitOn(id, tomorrow);
        assertEquals(List.of("planned", "null"), List.of(v.state(), String.valueOf(v.paymentRef())), "retried under a new charge id");
        assertNotNull(v.retryAt());
    }

    @Test
    void aCancelledChargeTheEngineNeverRefundedStillCountsAsADecline() {
        var c = m.customer("010-7000-0042");
        LocalDate tomorrow = kstToday().plusDays(1);
        UUID id = subId(subscribe(c, weekdayIndex(tomorrow), 1, 9, null));
        Sql.on(m.db, "UPDATE subscription_visits SET payment_ref = 'dev:cancelled', payment_provider = 'tosspayments_billing' WHERE subscription_id = $1 AND visit_date = $2",
                id, tomorrow).update();
        assertEquals(1, pass().failed());
        assertEquals(1, subStatus(id).get(2));
        assertEquals(1, notices("subscription.payment_failed", c.user()));
    }

    @Test
    void aPortoneChargeLeftOpenAtDayEndGoesToStaffAndIsCleared() {
        UUID id = subId(subscribe(m.customer("010-7000-0050"), tomorrowWd(), 1, 9, null));
        Sql.on(m.db, "UPDATE subscription_visits SET visit_date = $2, payment_ref = 'dev:paid', payment_provider = NULL WHERE subscription_id = $1 AND visit_date = $3",
                id, kstToday(), kstToday().plusDays(1)).update();
        pass();
        Visit v = visitOn(id, kstToday());
        assertEquals(List.of("missed", "null"), List.of(v.state(), String.valueOf(v.paymentRef())), "no longer checked every pass");
        assertEquals(0, m.count("SELECT count(*) FROM refund_queue WHERE tx_id = 'dev:paid'"), "nothing is sent to a gateway this server no longer reaches");
        assertEquals(List.of(1L, 1L), List.of(portoneFlags()[0], portoneFlags()[1]), "staff check it in the PortOne console");
    }

    @Test
    void aDueVisitWithAPortoneChargeIdIsChargedAfreshOnToss() {
        LocalDate tomorrow = kstToday().plusDays(1);
        UUID id = subId(subscribe(m.customer("010-7000-0051"), weekdayIndex(tomorrow), 1, 9, null));
        Sql.on(m.db, "UPDATE subscription_visits SET payment_ref = 'dev:paid', payment_provider = NULL WHERE subscription_id = $1 AND visit_date = $2", id, tomorrow)
                .update();
        assertEquals(0, pass().booked());
        Visit v = visitOn(id, tomorrow);
        assertEquals(List.of("planned", "null"), List.of(v.state(), String.valueOf(v.paymentRef())));
        assertEquals(List.of(1L, 1L), List.of(portoneFlags()[0], portoneFlags()[1]));
        assertEquals(1, pass().booked());
        assertEquals("tosspayments_billing",
                Sql.on(m.db, "SELECT provider FROM payments WHERE booking_id = (SELECT id FROM bookings WHERE subscription_id = $1)", id).query(String.class).single());
    }

    @Test
    void recurringMetricsCountActiveMrrAndCancellations() {
        m.setPolicy(0);
        UUID id = subId(subscribe(m.customer("010-7000-0060"), 2, 1, 9, null));
        Map<String, Object> mt = SubscriptionRoutes.recurringMetrics(m.db, kstToday().minusDays(29), kstToday());
        assertEquals(1L, mt.get("active"));
        assertTrue((Long) mt.get("mrr") > 0, mt.toString());
        assertEquals(1L, mt.get("started"));
        SubscriptionRoutes.transition(m.db, id, "active", "paused", "staff");
        mt = SubscriptionRoutes.recurringMetrics(m.db, kstToday().minusDays(29), kstToday());
        assertEquals(List.of(0L, 0L), List.of(mt.get("active"), mt.get("mrr")));
        Sql.on(m.db, "UPDATE subscriptions SET status = 'cancelled', cancelled_at = now() WHERE id = $1", id).update();
        mt = SubscriptionRoutes.recurringMetrics(m.db, kstToday().minusDays(29), kstToday());
        assertEquals(1L, mt.get("cancelled"));
        assertNull(mt.get("churn_bps"), "no subscription was live before the period");
    }
}
