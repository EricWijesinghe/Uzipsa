package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.count;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/me_billing.rs (the register route in dev mode), tests/points.rs (the console adjustment, the customer
 * views and the append-only guarantee) and tests/renewals.rs (admin CRUD, input checks, the derived keys test) over HTTP,
 * plus the saved-card list, delete and setup routes and the points ledger paging.
 */
class MoneyRoutesContractTest extends MoneySuite {
    // ------------------------------------------------------------------ saved cards (me_billing.rs)

    @Test
    void registeredCardIsStoredSealedWithDigest() {
        Customer c = customer(app, "010-7000-0101");
        UUID ticket = UUID.randomUUID();
        Common.exec("INSERT INTO billing_issues (id, user_id, expires_at) VALUES ($1, $2, now() + interval '30 minutes')", ticket, c.user());
        Common.Res r = call(app, "POST", "/v1/me/payment-methods", c.token(), Map.of("provider", "card", "auth_key", "auth-1", "display_name", "new card"));
        assertEquals(200, r.status(), r.toString());
        assertEquals(List.of("card", "new card"), List.of(r.str("provider"), r.str("display_name")));
        List<Object> row = Common.rows("SELECT billing_key, billing_key_digest, gateway, customer_key FROM payment_methods WHERE id = $1::uuid", r.str("id")).get(0);
        assertTrue(((String) row.get(0)).startsWith("v1:"), "stored sealed: " + row);
        assertTrue(((String) row.get(1)).startsWith("hmac:"), "keyed digest: " + row);
        assertEquals(List.of("tosspayments", ticket.toString()), List.of(row.get(2), row.get(3)), "Toss charges the key with the customerKey it was issued for");
        assertNotNull(Common.one("SELECT consumed_at FROM billing_issues WHERE id = $1", ticket), "the ticket is single use");
        Common.Res again = call(app, "POST", "/v1/me/payment-methods", c.token(), Map.of("provider", "card", "auth_key", "auth-2", "display_name", "x"));
        assertEquals(List.of(400, "billing_issue_expired"), List.of(again.status(), String.valueOf(again.code())));
    }

    @Test
    void registerRefusesOtherProvidersAndLongNames() {
        Customer c = customer(app, "010-7000-0104");
        Common.exec("INSERT INTO billing_issues (id, user_id, expires_at) VALUES ($1, $2, now() + interval '30 minutes')", UUID.randomUUID(), c.user());
        Common.Res r = call(app, "POST", "/v1/me/payment-methods", c.token(), Map.of("provider", "kakaopay", "auth_key", "a", "display_name", "x"));
        assertEquals(List.of(400, "invalid_payment_method"), List.of(r.status(), String.valueOf(r.code())));
        r = call(app, "POST", "/v1/me/payment-methods", c.token(), Map.of("provider", "card", "auth_key", "a", "display_name", "가".repeat(41)));
        assertEquals(List.of(400, "invalid_payment_method"), List.of(r.status(), String.valueOf(r.code())));
        assertEquals(422, call(app, "POST", "/v1/me/payment-methods", c.token(), Map.of("provider", "card")).status());
    }

    @Test
    void savedCardsAreListedAndDeletedWithTheKeyErased() {
        Customer c = customer(app, "010-7000-0105");
        Common.Res list = call(app, "GET", "/v1/me/payment-methods", c.token(), null);
        assertEquals(List.of(200, 1), List.of(list.status(), list.body().size()));
        assertEquals(c.card().toString(), list.body().get(0).path("id").asString());
        Common.Res del = call(app, "DELETE", "/v1/me/payment-methods/" + c.card(), c.token(), null);
        assertEquals(List.of(200, true), List.of(del.status(), del.body().path("ok").asBoolean()));
        List<Object> row = Common.rows("SELECT billing_key, billing_key_digest, deleted_at IS NOT NULL FROM payment_methods WHERE id = $1", c.card()).get(0);
        assertEquals(java.util.Arrays.asList("", null, true), row, "dev mode has no gateway key to revoke; the local copy goes");
        assertEquals(0, call(app, "GET", "/v1/me/payment-methods", c.token(), null).body().size());
        assertEquals(200, call(app, "DELETE", "/v1/me/payment-methods/" + UUID.randomUUID(), c.token(), null).status(), "unknown card: nothing to do");
    }

    @Test
    void cardSetupIsHiddenWhileNoGatewaySavesCards() {
        Customer c = customer(app, "010-7000-0106");
        Common.Res r = call(app, "GET", "/v1/me/payment-methods/setup?gateways=tosspayments", c.token(), null);
        assertEquals(List.of(200, "{\"enabled\":false}"), List.of(r.status(), r.body().toString()));
        assertEquals(0, count("SELECT count(*) FROM billing_issues"), "no ticket without a gateway");
        assertEquals(401, call(app, "GET", "/v1/me/payment-methods/setup", null, null).status());
    }

    // ------------------------------------------------------------------ points (points.rs)

    private static void enablePoints() {
        Common.exec("INSERT INTO settings (key, value) VALUES ('points_policy', $1::jsonb) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                "{\"enabled\":true,\"earn_bps\":1000,\"welcome_points\":0,\"referral_points\":0,\"expiry_days\":365,\"notify_days\":30,\"max_use_bps\":10000}");
    }

    @Test
    void adminAdjustsPointsWithAReasonAndItIsAudited() {
        enablePoints();
        Customer c = customer(app, "010-6100-0015");
        Object[] adminRow = Common.staffToken("staff_admin");
        String admin = (String) adminRow[0];
        String consultant = (String) Common.staffToken("staff_consultant")[0];
        java.util.function.BiFunction<Long, String, Map<String, Object>> adjust = (amount, reason) -> Map.of("user_id", c.user().toString(), "amount", amount,
                "reason", reason);

        assertEquals(403, call(app, "POST", "/v1/admin/growth/points/adjust", consultant, adjust.apply(1_000L, "nope")).status(), "consultants cannot move points");
        assertEquals(403, call(app, "GET", "/v1/admin/growth/points/" + c.user(), consultant, null).status());
        Common.Res r = call(app, "POST", "/v1/admin/growth/points/adjust", admin, adjust.apply(3_000L, "  "));
        assertEquals(List.of(400, "points_adjust_reason"), List.of(r.status(), String.valueOf(r.code())));
        r = call(app, "POST", "/v1/admin/growth/points/adjust", admin, adjust.apply(100_001L, "too big"));
        assertEquals(List.of(400, "points_adjust_amount"), List.of(r.status(), String.valueOf(r.code())));
        assertEquals(200, call(app, "POST", "/v1/admin/growth/points/adjust", admin, adjust.apply(3_000L, "service recovery")).status());
        assertEquals(200, call(app, "POST", "/v1/admin/growth/points/adjust", admin, adjust.apply(-1_000L, "granted twice")).status());
        r = call(app, "POST", "/v1/admin/growth/points/adjust", admin, adjust.apply(-2_001L, "too much"));
        assertEquals(List.of(409, "points_insufficient"), List.of(r.status(), String.valueOf(r.code())));

        Common.Res ledger = call(app, "GET", "/v1/admin/growth/points/" + c.user(), admin, null);
        assertEquals(List.of(200, 2_000L), List.of(ledger.status(), ledger.body().path("balance").asLong()), ledger.toString());
        JsonNode rows = ledger.body().path("entries");
        assertEquals(2, rows.size());
        assertEquals(List.of("deduct", -1_000L, "granted twice"), List.of(rows.get(0).path("kind").asString(), rows.get(0).path("amount").asLong(),
                rows.get(0).path("reason").asString()));
        assertEquals(adminRow[1].toString(), rows.get(1).path("actor_id").asString());
        Common.Res mine = call(app, "GET", "/v1/me/points", c.token(), null);
        assertNull(mine.body().path("entries").get(0).get("reason"), "staff notes stay in the console: " + mine);
        List<List<Object>> audited = Common.rows("SELECT actor_id, data->>'amount', data->>'reason' FROM audit_log WHERE action = 'points.adjust' AND target = $1 ORDER BY created_at, id",
                c.user().toString());
        assertEquals(2, audited.size(), "one audit row per applied adjustment, none for the refused ones");
        assertEquals(List.of(adminRow[1], "3000", "service recovery"), audited.get(0));
    }

    @Test
    void ledgerPagesNewestFirstWithACursor() {
        enablePoints();
        Customer c = customer(app, "010-6100-0020");
        String admin = admin();
        for (long n : new long[] {100, 200, 300}) {
            assertEquals(200, call(app, "POST", "/v1/admin/growth/points/adjust", admin, Map.of("user_id", c.user().toString(), "amount", n, "reason", "r")).status());
        }
        Target.Response page = app.get("/v1/me/points/ledger?limit=2", "authorization", "Bearer " + c.token());
        assertEquals(200, page.status());
        List<?> rows = (List<?>) page.json();
        assertEquals(2, rows.size());
        assertEquals(300, ((Map<?, ?>) rows.get(0)).get("amount"));
        String cursor = page.header("x-next-cursor");
        assertNotNull(cursor, "a full page carries the next cursor");
        Target.Response next = app.get("/v1/me/points/ledger?limit=2&cursor=" + cursor, "authorization", "Bearer " + c.token());
        List<?> rest = (List<?>) next.json();
        assertEquals(List.of(1, 100), List.of(rest.size(), ((Map<?, ?>) rest.get(0)).get("amount")));
        assertNull(next.header("x-next-cursor"));
        assertEquals(400, call(app, "GET", "/v1/me/points/ledger?limit=0", c.token(), null).status());
        assertEquals(400, call(app, "GET", "/v1/me/points/ledger?cursor=bad", c.token(), null).status());
        Common.Res mine = call(app, "GET", "/v1/me/points", c.token(), null);
        assertEquals(List.of(600L, true, 30L, 10_000L), List.of(mine.body().path("balance").asLong(), mine.body().path("enabled").asBoolean(),
                mine.body().path("notify_days").asLong(), mine.body().path("max_use_bps").asLong()));
    }

    @Test
    void ledgerRowsAreAppendOnly() {
        Customer c = customer(app, "010-6100-0004");
        Common.exec("INSERT INTO points_ledger (id, user_id, kind, amount, lot_id, expires_at, idempotency_key) VALUES ($1, $2, 'grant', 500, $3, now() + interval '1 day', 'test:immutable')",
                UUID.randomUUID(), c.user(), UUID.randomUUID());
        assertThrowsSql("UPDATE points_ledger SET amount = 999999");
        assertThrowsSql("DELETE FROM points_ledger");
        Common.Res r = call(app, "GET", "/v1/me/points", c.token(), null);
        assertEquals(List.of(200, 500L), List.of(r.status(), r.body().path("balance").asLong()));
    }

    private static void assertThrowsSql(String sql) {
        try {
            Common.exec(sql);
        } catch (IllegalStateException e) {
            return;
        }
        throw new AssertionError(sql + " must be refused");
    }

    @Test
    void pointsPolicyIsValidatedSavedAndAudited() {
        String admin = admin();
        Map<String, Object> policy = Map.of("enabled", true, "earn_bps", 100, "welcome_points", 3000, "referral_points", 3000, "expiry_days", 365, "notify_days", 30,
                "max_use_bps", 10000);
        Common.Res r = call(app, "PUT", "/v1/admin/growth/points", admin, policy);
        assertEquals(200, r.status(), r.toString());
        assertEquals(365, r.body().path("expiry_days").asInt());
        java.util.HashMap<String, Object> bad = new java.util.HashMap<>(policy);
        bad.put("notify_days", 400);
        r = call(app, "PUT", "/v1/admin/growth/points", admin, bad);
        assertEquals(List.of(422, "out_of_range"), List.of(r.status(), String.valueOf(r.code())));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'points.policy'"));
        assertEquals(422, call(app, "PUT", "/v1/admin/growth/points", admin, Map.of("enabled", true)).status());
    }

    // ------------------------------------------------------------------ renewals (renewals.rs)

    private static String inDays(long n) { return kstToday().plusDays(n).toString(); }

    @Test
    void adminManagesItemsAndConsultantIsRefused() {
        String admin = admin();
        String consultant = (String) Common.staffToken("staff_consultant")[0];
        Map<String, Object> body = Map.of("kind", "domain", "name", "malkkeum.kr", "due_on", inDays(90));
        assertEquals(403, call(app, "POST", "/v1/admin/renewals", consultant, body).status());
        Common.Res created = call(app, "POST", "/v1/admin/renewals", admin, body);
        assertEquals(200, created.status(), created.toString());
        String id = created.str("id");
        Common.Res listed = call(app, "GET", "/v1/admin/renewals", admin, null);
        assertEquals(200, listed.status());
        assertEquals("malkkeum.kr", listed.body().path("items").get(0).path("name").asString());
        assertEquals(90, listed.body().path("items").get(0).path("days_left").asInt());
        assertEquals(kstToday().toString(), listed.body().path("today").asString());
        assertEquals(7, listed.body().path("kinds").size());
        assertEquals(200, call(app, "PUT", "/v1/admin/renewals/" + id, admin, Map.of("kind", "domain_alias", "name", "old.kr", "due_on", inDays(10))).status());
        assertEquals(200, call(app, "DELETE", "/v1/admin/renewals/" + id, admin, null).status());
        assertEquals(404, call(app, "DELETE", "/v1/admin/renewals/" + id, admin, null).status());
        for (String action : List.of("renewal.create", "renewal.update", "renewal.delete")) {
            assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = $1", action), action);
        }
    }

    @Test
    void badInputIsRefusedBeforeWriting() {
        String admin = admin();
        Common.Res r = call(app, "POST", "/v1/admin/renewals", admin, Map.of("kind", "hosting", "name", "", "due_on", inDays(5)));
        assertEquals(List.of(400, "invalid_name"), List.of(r.status(), String.valueOf(r.code())));
        r = call(app, "POST", "/v1/admin/renewals", admin, Map.of("kind", "nope", "name", "x", "due_on", inDays(5)));
        assertEquals("invalid_kind", r.code());
        r = call(app, "POST", "/v1/admin/renewals", admin, Map.of("kind", "other", "name", "x", "due_on", "2027-02-30"));
        assertEquals("invalid_due_on", r.code());
        assertEquals(400, call(app, "POST", "/v1/admin/renewals", admin, "[1,2]").status(), "any JSON value reaches the check");
        assertEquals(404, call(app, "PUT", "/v1/admin/renewals/00000000-0000-0000-0000-000000000000", admin,
                Map.of("kind", "hosting", "name", "x", "due_on", inDays(5))).status());
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action = 'renewal.create'"));
    }

    @Test
    void keysTestIsListedOnlyAfterAPassingUpload() {
        String admin = admin();
        assertEquals(0, call(app, "GET", "/v1/admin/renewals", admin, null).body().path("items").size());
        Common.exec("INSERT INTO key_bundle_checks (id, verified_at) VALUES (1, $1)", OffsetDateTime.ofInstant(Instant.now().minus(335, ChronoUnit.DAYS), ZoneOffset.UTC));
        JsonNode item = call(app, "GET", "/v1/admin/renewals", admin, null).body().path("items").get(0);
        assertEquals(List.of("keys_test", "keys_test", 30), List.of(item.path("id").asString(), item.path("kind").asString(), item.path("days_left").asInt()));
    }
}
