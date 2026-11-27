package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/subscriptions.rs over HTTP — the route cases (create and its refusals, planning fallbacks and their
 * notices, skip, move, pause, resume, cancel, ownership, owner edits and metrics, the discount policy, slot holds,
 * the partner list) plus the role guards of every subscription route. The engine-driven cases (charges, declines,
 * open charges) need the pass hook and run as SubscriptionDbTest. Visits are kept off tomorrow where a test does not
 * need it, so the servers' own engine pass (every five minutes) never charges a test visit.
 */
class SubscriptionsContractTest extends MoneySuite {
    private Common.Res subscribe(Customer c, long weekday, long cadence, long hour, UUID pro) {
        Map<String, Object> body = new HashMap<>();
        body.put("service_code", "studio");
        body.put("address_id", c.address().toString());
        body.put("payment_method_id", c.card().toString());
        body.put("cadence_weeks", cadence);
        body.put("weekday", weekday);
        body.put("start_hour", hour);
        body.put("preferred_pro_id", pro == null ? null : pro.toString());
        return call(app, "POST", "/v1/subscriptions", c.token(), body);
    }

    private static String subId(Common.Res r) { return r.body().path("subscription").path("id").asString(); }

    private static List<JsonNode> visits(JsonNode body) {
        List<JsonNode> out = new ArrayList<>();
        body.path("visits").forEach(out::add);
        return out;
    }

    private static List<JsonNode> planned(JsonNode body) { return visits(body).stream().filter(v -> v.path("state").asString().equals("planned")).toList(); }

    private static List<Object> subStatus(String id) {
        List<Object> r = Common.rows("SELECT status, paused_reason, consecutive_failures FROM subscriptions WHERE id = $1::uuid", id).get(0);
        return java.util.Arrays.asList(r.get(0), r.get(1), ((Number) r.get(2)).intValue());
    }

    private static void slotCapacity(int hour, int capacity) {
        Common.exec("INSERT INTO slot_capacity (start_hour, capacity) VALUES ($1, $2) ON CONFLICT (start_hour) DO UPDATE SET capacity = EXCLUDED.capacity",
                (short) hour, capacity);
    }

    private static long notices(String kind, UUID owner) {
        return owner == null ? count("SELECT count(*) FROM notifications WHERE kind = $1", kind)
                : count("SELECT count(*) FROM notifications WHERE kind = $1 AND owner_id = $2", kind, owner);
    }

    @Test
    void createPlansVisitsOnTheRequestedWeekday() {
        Customer c = customer(app, "010-7000-0001");
        Common.Res r = subscribe(c, 2, 1, 9, null);
        assertEquals(200, r.status(), r.toString());
        List<JsonNode> planned = planned(r.body());
        assertTrue(planned.size() >= 3, r.toString());
        for (JsonNode v : planned) {
            LocalDate d = LocalDate.parse(v.path("visit_date").asString());
            assertEquals(2, weekdayIndex(d), v.toString());
            assertTrue(d.isAfter(kstToday()) && !d.isAfter(kstToday().plusDays(28)), v.toString());
            assertEquals(9, v.path("start_hour").asInt());
        }
        JsonNode sub = r.body().path("subscription");
        assertEquals(List.of("active", 1, 2, 9, 0, "studio"), List.of(sub.path("status").asString(), sub.path("cadence_weeks").asInt(), sub.path("weekday").asInt(),
                sub.path("start_hour").asInt(), sub.path("discount_percent").asInt(), sub.path("service_code").asString()));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'subscription.create' AND target = $1", subId(r)));
        Common.Res list = call(app, "GET", "/v1/subscriptions", c.token(), null);
        assertEquals(List.of(200, 1), List.of(list.status(), list.body().size()));
    }

    @Test
    void badCadenceAndWeekdayAreRefused() {
        Customer c = customer(app, "010-7000-0002");
        Common.Res r = subscribe(c, 2, 3, 9, null);
        assertEquals(List.of(422, "out_of_range"), List.of(r.status(), String.valueOf(r.code())), "cadence 3 accepted: " + r);
        r = subscribe(c, 7, 1, 9, null);
        assertEquals(List.of(422, "out_of_range"), List.of(r.status(), String.valueOf(r.code())), "weekday 7 accepted: " + r);
        r = subscribe(c, 2, 1, 10, null);
        assertEquals(List.of(422, "invalid_slot"), List.of(r.status(), String.valueOf(r.code())), "slot 10 accepted: " + r);
        assertEquals(422, subscribe(c, 256, 1, 9, null).status(), "weekday is a u8");
        Common.exec("UPDATE payment_methods SET deleted_at = now() WHERE id = $1", c.card());
        r = subscribe(c, 2, 1, 9, null);
        assertEquals(List.of(400, "payment_method_required"), List.of(r.status(), String.valueOf(r.code())));
        assertEquals(0, count("SELECT count(*) FROM subscriptions"));
    }

    @Test
    void planningFallsBackWhenTheCustomersWindowIsFull() {
        slotCapacity(9, 0);
        Customer c = customer(app, "010-7000-0006");
        Common.Res r = subscribe(c, 2, 1, 9, null);
        assertEquals(200, r.status(), r.toString());
        assertFalse(visits(r.body()).isEmpty());
        assertTrue(visits(r.body()).stream().allMatch(v -> v.path("start_hour").asInt() == 8), r.toString());
        assertEquals(planned(r.body()).size(), notices("subscription.visit_moved", c.user()), "one notice per moved visit");
    }

    @Test
    void visitWithNoFreeWindowTellsTheCustomerAndStaff() {
        for (int h : new int[] {8, 9, 13, 14}) slotCapacity(h, 0);
        Customer c = customer(app, "010-7000-0011");
        Common.Res r = subscribe(c, 2, 1, 9, null);
        assertEquals(200, r.status(), r.toString());
        long planned = planned(r.body()).size();
        assertTrue(planned >= 3, r.toString());
        assertEquals(planned, notices("subscription.visit_unplaced", c.user()));
        assertEquals(0, notices("subscription.capacity_full", null), "staff alerts have no inbox");
    }

    @Test
    void customerSkipsMovesPausesAndCancels() {
        Customer c = customer(app, "010-7000-0007");
        Common.Res created = subscribe(c, weekdayIndex(kstToday().plusDays(2)), 1, 9, null);
        String id = subId(created);
        List<JsonNode> planned = planned(created.body());
        assertTrue(planned.size() >= 2, created.toString());
        String first = planned.get(0).path("id").asString();
        String second = planned.get(1).path("id").asString();

        Common.Res v = call(app, "POST", "/v1/subscriptions/" + id + "/visits/" + first + "/skip", c.token(), null);
        assertEquals(200, v.status(), v.toString());
        assertTrue(visits(v.body()).stream().anyMatch(x -> x.path("id").asString().equals(first) && x.path("state").asString().equals("skipped")));
        assertEquals(409, call(app, "POST", "/v1/subscriptions/" + id + "/visits/" + first + "/skip", c.token(), null).status(), "a skipped visit");

        String movedTo = kstToday().plusDays(20).toString();
        v = call(app, "POST", "/v1/subscriptions/" + id + "/visits/" + second + "/reschedule", c.token(), Map.of("visit_date", movedTo, "start_hour", 13));
        assertEquals(200, v.status(), v.toString());
        assertTrue(visits(v.body()).stream().anyMatch(x -> x.path("visit_date").asString().equals(movedTo) && x.path("start_hour").asInt() == 13), v.toString());
        Common.Res tooSoon = call(app, "POST", "/v1/subscriptions/" + id + "/visits/" + second + "/reschedule", c.token(),
                Map.of("visit_date", kstToday().plusDays(1).toString(), "start_hour", 13));
        assertEquals(List.of(409, "visit_charge_due"), List.of(tooSoon.status(), String.valueOf(tooSoon.code())));

        assertEquals(200, call(app, "POST", "/v1/subscriptions/" + id + "/pause", c.token(), null).status());
        assertEquals(java.util.Arrays.asList("paused", "customer", 0), subStatus(id));
        Common.Res again = call(app, "POST", "/v1/subscriptions/" + id + "/pause", c.token(), null);
        assertEquals(List.of(409, "invalid_subscription_state"), List.of(again.status(), String.valueOf(again.code())), "pausing twice");

        assertEquals(200, call(app, "POST", "/v1/subscriptions/" + id + "/resume", c.token(), Map.of()).status());
        v = call(app, "POST", "/v1/subscriptions/" + id + "/cancel", c.token(), null);
        assertEquals(200, v.status(), v.toString());
        assertEquals("cancelled", v.body().path("subscription").path("status").asString());
        assertEquals(0, v.body().path("booked_visits").size());
        assertEquals(0, count("SELECT count(*) FROM subscription_visits WHERE subscription_id = $1::uuid AND state = 'planned'", id), "cancel clears planned visits");
        assertEquals(409, call(app, "POST", "/v1/subscriptions/" + id + "/cancel", c.token(), null).status(), "cancelling twice");
    }

    @Test
    void resumeTakesANewCardOnlyWhenItIsTheCustomers() {
        Customer c = customer(app, "010-7000-0020");
        Customer other = customer(app, "010-7000-0021");
        String id = subId(subscribe(c, 3, 2, 13, null));
        assertEquals(200, call(app, "POST", "/v1/subscriptions/" + id + "/pause", c.token(), null).status());
        Common.Res r = call(app, "POST", "/v1/subscriptions/" + id + "/resume", c.token(), Map.of("payment_method_id", other.card().toString()));
        assertEquals(List.of(400, "payment_method_required"), List.of(r.status(), String.valueOf(r.code())));
        assertEquals(200, call(app, "POST", "/v1/subscriptions/" + id + "/resume", c.token(), null).status(), "no body keeps the card");
        assertEquals(c.card(), Common.one("SELECT payment_method_id FROM subscriptions WHERE id = $1::uuid", id));
    }

    @Test
    void anotherCustomersSubscriptionIsNotFound() {
        Customer owner = customer(app, "010-7000-0008");
        Customer other = customer(app, "010-7000-0009");
        String id = subId(subscribe(owner, 2, 1, 9, null));
        assertEquals(404, call(app, "GET", "/v1/subscriptions/" + id, other.token(), null).status());
        assertEquals(404, call(app, "POST", "/v1/subscriptions/" + id + "/cancel", other.token(), null).status());
        assertEquals(404, call(app, "POST", "/v1/subscriptions/" + UUID.randomUUID() + "/pause", owner.token(), null).status());
        assertEquals(400, call(app, "GET", "/v1/subscriptions/not-a-uuid", owner.token(), null).status());
    }

    @Test
    void ownerEditsPausesAndReadsMetrics() {
        Common.exec("INSERT INTO settings (key, value) VALUES ('subscription_policy', '{\"discount_percent\":0}'::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value");
        Customer c = customer(app, "010-7000-0011");
        String id = subId(subscribe(c, 2, 1, 9, null));
        String token = admin();

        Common.Res edited = call(app, "PUT", "/v1/admin/subscriptions/" + id, token, Map.of("weekday", 4, "cadence_weeks", 2));
        assertEquals(200, edited.status(), edited.toString());
        assertEquals(2, edited.body().path("subscription").path("cadence_weeks").asInt());
        // Tomorrow's visit keeps its charge and its old date; everything after it moves to the new weekday.
        assertTrue(planned(edited.body()).stream().allMatch(v -> {
            LocalDate d = LocalDate.parse(v.path("visit_date").asString());
            return !d.isAfter(kstToday().plusDays(1)) || weekdayIndex(d) == 4;
        }), edited.toString());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'subscription.edit' AND target = $1", id));

        Common.Res metrics = call(app, "GET", "/v1/admin/subscriptions/metrics", token, null);
        assertEquals(200, metrics.status(), metrics.toString());
        assertEquals(1, metrics.body().path("active").asInt());
        assertTrue(metrics.body().path("mrr").asLong() > 0, metrics.toString());

        assertEquals(200, call(app, "POST", "/v1/admin/subscriptions/" + id + "/pause", token, null).status());
        metrics = call(app, "GET", "/v1/admin/subscriptions/metrics", token, null);
        assertEquals(List.of(0L, 0L), List.of(metrics.body().path("active").asLong(), metrics.body().path("mrr").asLong()), metrics.toString());
        assertEquals(200, call(app, "POST", "/v1/subscriptions/" + id + "/cancel", c.token(), null).status());
        metrics = call(app, "GET", "/v1/admin/subscriptions/metrics", token, null);
        assertEquals(1, metrics.body().path("cancelled").asInt(), metrics.toString());
        Common.Res bad = call(app, "GET", "/v1/admin/subscriptions/metrics?from=2026-03-02&to=2026-03-01", token, null);
        assertEquals(List.of(400, "invalid_period"), List.of(bad.status(), String.valueOf(bad.code())));
        assertEquals(1, call(app, "GET", "/v1/admin/subscriptions?status=cancelled", token, null).body().size());
        assertEquals(0, call(app, "GET", "/v1/admin/subscriptions?status=active", token, null).body().size());
        assertEquals(id, call(app, "GET", "/v1/admin/subscriptions/" + id, token, null).body().path("subscription").path("id").asString());
        assertEquals(409, call(app, "PUT", "/v1/admin/subscriptions/" + id, token, Map.of("weekday", 1)).status(), "a cancelled subscription is not edited");
    }

    @Test
    void discountPolicyIsBoundedAndPublic() {
        String token = admin();
        Common.Res r = call(app, "PUT", "/v1/admin/subscriptions/policy", token, Map.of("discount_percent", 31));
        assertEquals(List.of(422, "out_of_range"), List.of(r.status(), String.valueOf(r.code())), "31% accepted: " + r);
        Common.Res got = call(app, "GET", "/v1/admin/subscriptions/policy", token, null);
        assertEquals(List.of(0, true), List.of(got.body().path("policy").path("discount_percent").asInt(), got.body().path("is_default").asBoolean()));
        assertEquals(200, call(app, "PUT", "/v1/admin/subscriptions/policy", token, Map.of("discount_percent", 15)).status());
        Common.Res pub = call(app, "GET", "/v1/policy/subscription", null, null);
        assertEquals(List.of(200, 15, false), List.of(pub.status(), pub.body().path("discount_percent").asInt(), pub.body().path("is_default").asBoolean()));
        assertEquals(200, call(app, "PUT", "/v1/admin/subscriptions/policy", token, Map.of()).status(), "a missing percent is the serde default");
        assertEquals(0, call(app, "GET", "/v1/policy/subscription", null, null).body().path("discount_percent").asInt());
    }

    @Test
    void plannedVisitsHoldTheSlotSoALaterSubscriptionIsPlacedElsewhere() {
        slotCapacity(9, 1);
        int weekday = weekdayIndex(kstToday().plusDays(2));
        Common.Res first = subscribe(customer(app, "010-7000-0030"), weekday, 1, 9, null);
        assertEquals(200, first.status(), first.toString());
        Common.Res second = subscribe(customer(app, "010-7000-0031"), weekday, 1, 9, null);
        assertEquals(200, second.status(), second.toString());
        assertFalse(visits(second.body()).isEmpty());
        assertTrue(visits(second.body()).stream().noneMatch(v -> v.path("start_hour").asInt() == 9), second.toString());
    }

    @Test
    void aPausedSubscriptionReleasesItsPlannedSeats() {
        slotCapacity(9, 1);
        int weekday = weekdayIndex(kstToday().plusDays(2));
        Customer first = customer(app, "010-7000-0034");
        String id = subId(subscribe(first, weekday, 1, 9, null));
        assertEquals(200, call(app, "POST", "/v1/subscriptions/" + id + "/pause", first.token(), null).status());
        Common.Res second = subscribe(customer(app, "010-7000-0035"), weekday, 1, 9, null);
        assertEquals(200, second.status(), second.toString());
        assertTrue(visits(second.body()).stream().allMatch(v -> v.path("start_hour").asInt() == 9), second.toString());
    }

    @Test
    void preferredPartnerIsTheOnlyOneWhoSeesTheSubscription() {
        Customer c = customer(app, "010-7000-0005");
        Object[] pro = verifiedPro(app, "010-7000-0900");
        Object[] other = verifiedPro(app, "010-7000-0901");
        Common.Res r = subscribe(c, weekdayIndex(kstToday().plusDays(2)), 1, 9, (UUID) pro[1]);
        assertEquals(200, r.status(), r.toString());
        Common.Res mine = call(app, "GET", "/v1/partner/subscriptions", (String) pro[0], null);
        assertEquals(List.of(200, 1), List.of(mine.status(), mine.body().size()), mine.toString());
        assertEquals(DISTRICT, mine.body().get(0).path("district_code").asString());
        assertTrue(mine.body().get(0).get("user_id") == null && mine.body().get(0).get("address") == null, "partner sees contact-free rows only");
        assertEquals(kstToday().plusDays(2).toString(), mine.body().get(0).path("next_visit_date").asString());
        assertEquals(0, call(app, "GET", "/v1/partner/subscriptions", (String) other[0], null).body().size());
        Common.Res unknown = subscribe(c, 2, 1, 9, UUID.randomUUID());
        assertEquals(List.of(400, "pro_not_found"), List.of(unknown.status(), String.valueOf(unknown.code())));
    }

    @Test
    void everySubscriptionRouteChecksTheCallerRole() {
        Customer c = customer(app, "010-7000-0040");
        String consultant = (String) Common.staffToken("staff_consultant")[0];
        String id = UUID.randomUUID().toString();
        for (String[] r : List.of(new String[] {"GET", "/v1/subscriptions"}, new String[] {"POST", "/v1/subscriptions/" + id + "/pause"},
                new String[] {"GET", "/v1/partner/subscriptions"}, new String[] {"GET", "/v1/admin/subscriptions"},
                new String[] {"GET", "/v1/admin/subscriptions/metrics"}, new String[] {"PUT", "/v1/admin/subscriptions/policy"})) {
            assertEquals(401, call(app, r[0], r[1], null, null).status(), r[1]);
        }
        assertEquals(403, call(app, "GET", "/v1/partner/subscriptions", c.token(), null).status());
        assertEquals(403, call(app, "GET", "/v1/admin/subscriptions", c.token(), null).status());
        assertEquals(403, call(app, "GET", "/v1/admin/subscriptions", consultant, null).status());
        assertEquals(403, call(app, "GET", "/v1/subscriptions", consultant, null).status());
    }
}
