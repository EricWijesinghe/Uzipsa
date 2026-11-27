package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Differential check of the money-slice routes on one database: each case builds the same fixture, sends the same
 * request to the reference server and then (on a rebuilt fixture) to the server under test, and the status, content
 * type and body must match once ids, timestamps and booking numbers are normalised. Covers the success shapes and the
 * refusals (validation, state conflicts, guards, extractor errors) of subscriptions, saved cards, points and renewals.
 */
class SubscriptionParityTest extends MoneySuite {
    private Target ref;

    @BeforeEach
    void needsTwoServers() {
        ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
    }

    /** What a case sends: built from the fixture, so tokens and ids belong to the server's own run. */
    record Req(String method, String path, String token, String body, String contentType) {}

    record Fixture(Customer c, String admin, String consultant, String sub, String visit) {}

    private static final String JSON = "application/json";

    /** The same world for every case: one customer with a weekly subscription (Wednesday, 13:00) and two staff tokens. */
    private Fixture fixture(Target t) {
        reset();
        Customer c = customer(t, "010-7300-0001");
        String admin = admin();
        String consultant = (String) Common.staffToken("staff_consultant")[0];
        Map<String, Object> body = new HashMap<>(Map.of("service_code", "studio", "address_id", c.address().toString(), "payment_method_id", c.card().toString(),
                "cadence_weeks", 1, "weekday", 2, "start_hour", 13));
        Common.Res r = Common.call(t, "POST", "/v1/subscriptions", c.token(), body);
        assertEquals(200, r.status(), r.toString());
        String sub = r.body().path("subscription").path("id").asString();
        String visit = r.body().path("visits").get(r.body().path("visits").size() - 1).path("id").asString();
        return new Fixture(c, admin, consultant, sub, visit);
    }

    private static String normalise(String text) {
        return text.replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<uuid>")
                .replaceAll("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z", "<ts>")
                .replaceAll("BK\\d{4}-\\d{5}", "<number>");
    }

    private String run(Target t, Function<Fixture, Req> build) {
        Fixture f = fixture(t);
        Req q = build.apply(f);
        List<String> h = new ArrayList<>();
        if (q.token() != null) {
            h.addAll(List.of("authorization", "Bearer " + q.token()));
            String stepup = Common.stepupFor(q.token());
            if (stepup != null) h.addAll(List.of("x-step-up", stepup));
        }
        if (q.contentType() != null) h.addAll(List.of("content-type", q.contentType()));
        Target.Response r = t.send(q.method(), q.path(), q.body(), h.toArray(String[]::new));
        String body = r.text();
        try {
            body = Common.JSON.writeValueAsString(sorted(Common.JSON.readValue(r.body(), Object.class)));
        } catch (RuntimeException e) {
            // not JSON: compared as text
        }
        return r.status() + " " + r.header("content-type") + " " + normalise(body);
    }

    @SuppressWarnings("unchecked")
    private static Object sorted(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new java.util.TreeMap<>();
            ((Map<String, Object>) m).forEach((k, x) -> out.put(k, sorted(x)));
            return out;
        }
        if (v instanceof List<?> l) return l.stream().map(SubscriptionParityTest::sorted).toList();
        return v;
    }

    private void same(String name, Function<Fixture, Req> build) {
        String expected = run(ref, build);
        String actual = run(app, build);
        assertEquals(expected, actual, name);
    }

    private static Req get(String token, String path) { return new Req("GET", path, token, null, null); }

    private static Req send(String method, String token, String path, String body) { return new Req(method, path, token, body, body == null ? null : JSON); }

    @Test
    void customerSubscriptionRoutesMatch() {
        same("list", f -> get(f.c().token(), "/v1/subscriptions"));
        same("detail", f -> get(f.c().token(), "/v1/subscriptions/" + f.sub()));
        same("detail other id", f -> get(f.c().token(), "/v1/subscriptions/00000000-0000-0000-0000-000000000001"));
        same("detail bad id", f -> get(f.c().token(), "/v1/subscriptions/nope"));
        same("pause", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/pause", null));
        same("resume active", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/resume", "{}"));
        same("resume text body", f -> new Req("POST", "/v1/subscriptions/" + f.sub() + "/resume", f.c().token(), "x", "text/plain"));
        same("resume broken json", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/resume", "{"));
        same("cancel", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/cancel", null));
        same("skip last visit", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/visits/" + f.visit() + "/skip", null));
        same("skip unknown visit", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/visits/" + f.sub() + "/skip", null));
        same("move to a full day", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/visits/" + f.visit() + "/reschedule",
                "{\"visit_date\":\"" + kstToday().plusDays(1) + "\",\"start_hour\":9}"));
        same("move bad hour", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/visits/" + f.visit() + "/reschedule",
                "{\"visit_date\":\"" + kstToday().plusDays(20) + "\",\"start_hour\":10}"));
        same("move far", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/visits/" + f.visit() + "/reschedule",
                "{\"visit_date\":\"" + kstToday().plusDays(90) + "\",\"start_hour\":9}"));
        same("move missing field", f -> send("POST", f.c().token(), "/v1/subscriptions/" + f.sub() + "/visits/" + f.visit() + "/reschedule", "{\"start_hour\":9}"));
    }

    private static String create(Fixture f, String override) {
        return ("{\"service_code\":\"studio\",\"address_id\":\"" + f.c().address() + "\",\"payment_method_id\":\"" + f.c().card()
                + "\",\"cadence_weeks\":2,\"weekday\":4,\"start_hour\":14" + override + "}");
    }

    @Test
    void createMatchesOnSuccessAndEveryRefusal() {
        same("create", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, "")));
        same("create cadence 3", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, ",\"cadence_weeks\":3")));
        same("create weekday 9", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, ",\"weekday\":9")));
        same("create hour 300", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, ",\"start_hour\":300")));
        same("create quote service", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, ",\"service_code\":\"move_in\"")));
        same("create unknown service", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, ",\"service_code\":\"nope\"")));
        same("create unit index", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, ",\"unit_index\":5")));
        same("create no address", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, ",\"address_id\":\"00000000-0000-0000-0000-000000000001\"")));
        same("create unknown pro", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, ",\"preferred_pro_id\":\"00000000-0000-0000-0000-000000000001\"")));
        same("create missing card", f -> send("POST", f.c().token(), "/v1/subscriptions", "{\"service_code\":\"studio\"}"));
        same("create trailing", f -> send("POST", f.c().token(), "/v1/subscriptions", create(f, "") + "x"));
        same("create no content type", f -> new Req("POST", "/v1/subscriptions", f.c().token(), create(f, ""), null));
        same("create as staff", f -> send("POST", f.admin(), "/v1/subscriptions", create(f, "")));
        same("create anonymous", f -> send("POST", null, "/v1/subscriptions", create(f, "")));
    }

    @Test
    void adminAndPartnerSubscriptionRoutesMatch() {
        same("admin list", f -> get(f.admin(), "/v1/admin/subscriptions"));
        same("admin list status", f -> get(f.admin(), "/v1/admin/subscriptions?status=paused"));
        same("admin list consultant", f -> get(f.consultant(), "/v1/admin/subscriptions"));
        same("admin detail", f -> get(f.admin(), "/v1/admin/subscriptions/" + f.sub()));
        same("admin pause", f -> send("POST", f.admin(), "/v1/admin/subscriptions/" + f.sub() + "/pause", null));
        same("admin resume active", f -> send("POST", f.admin(), "/v1/admin/subscriptions/" + f.sub() + "/resume", null));
        same("admin edit", f -> send("PUT", f.admin(), "/v1/admin/subscriptions/" + f.sub(), "{\"start_hour\":8,\"cadence_weeks\":4}"));
        same("admin edit bad hour", f -> send("PUT", f.admin(), "/v1/admin/subscriptions/" + f.sub(), "{\"start_hour\":12}"));
        same("admin edit unknown", f -> send("PUT", f.admin(), "/v1/admin/subscriptions/00000000-0000-0000-0000-000000000001", "{}"));
        same("policy", f -> get(f.admin(), "/v1/admin/subscriptions/policy"));
        same("policy put", f -> send("PUT", f.admin(), "/v1/admin/subscriptions/policy", "{\"discount_percent\":12}"));
        same("policy put 31", f -> send("PUT", f.admin(), "/v1/admin/subscriptions/policy", "{\"discount_percent\":31}"));
        same("policy put null", f -> send("PUT", f.admin(), "/v1/admin/subscriptions/policy", "{\"discount_percent\":null}"));
        same("policy put negative", f -> send("PUT", f.admin(), "/v1/admin/subscriptions/policy", "{\"discount_percent\":-1}"));
        same("metrics", f -> get(f.admin(), "/v1/admin/subscriptions/metrics"));
        same("metrics month", f -> get(f.admin(), "/v1/admin/subscriptions/metrics?from=2026-11-01&to=2026-11-30"));
        same("metrics reversed", f -> get(f.admin(), "/v1/admin/subscriptions/metrics?from=2026-11-30&to=2026-11-01"));
        same("metrics bad date", f -> get(f.admin(), "/v1/admin/subscriptions/metrics?from=yesterday"));
        same("public policy", f -> get(null, "/v1/policy/subscription"));
        same("partner as customer", f -> get(f.c().token(), "/v1/partner/subscriptions"));
    }

    @Test
    void cardPointsAndRenewalRoutesMatch() {
        same("cards", f -> get(f.c().token(), "/v1/me/payment-methods"));
        same("card setup", f -> get(f.c().token(), "/v1/me/payment-methods/setup?gateways=tosspayments"));
        same("card register no ticket", f -> send("POST", f.c().token(), "/v1/me/payment-methods", "{\"provider\":\"card\",\"auth_key\":\"a\",\"display_name\":\"x\"}"));
        same("card register bad provider", f -> send("POST", f.c().token(), "/v1/me/payment-methods", "{\"provider\":\"pg\",\"auth_key\":\"a\",\"display_name\":\"x\"}"));
        same("card delete", f -> send("DELETE", f.c().token(), "/v1/me/payment-methods/" + f.c().card(), null));
        same("points", f -> get(f.c().token(), "/v1/me/points"));
        same("points ledger", f -> get(f.c().token(), "/v1/me/points/ledger"));
        same("points ledger limit", f -> get(f.c().token(), "/v1/me/points/ledger?limit=101"));
        same("points admin view", f -> get(f.admin(), "/v1/admin/growth/points/" + f.c().user()));
        same("points adjust", f -> send("POST", f.admin(), "/v1/admin/growth/points/adjust", "{\"user_id\":\"" + f.c().user() + "\",\"amount\":500,\"reason\":\"r\"}"));
        same("points deduct too much", f -> send("POST", f.admin(), "/v1/admin/growth/points/adjust", "{\"user_id\":\"" + f.c().user() + "\",\"amount\":-5,\"reason\":\"r\"}"));
        same("points adjust zero", f -> send("POST", f.admin(), "/v1/admin/growth/points/adjust", "{\"user_id\":\"" + f.c().user() + "\",\"amount\":0,\"reason\":\"r\"}"));
        same("points adjust consultant", f -> send("POST", f.consultant(), "/v1/admin/growth/points/adjust", "{\"user_id\":\"" + f.c().user() + "\",\"amount\":5,\"reason\":\"r\"}"));
        same("points policy bad", f -> send("PUT", f.admin(), "/v1/admin/growth/points", "{\"enabled\":true,\"earn_bps\":2000,\"welcome_points\":0,\"referral_points\":0,\"expiry_days\":365,\"notify_days\":30,\"max_use_bps\":10000}"));
        same("renewals", f -> get(f.admin(), "/v1/admin/renewals"));
        same("renewal create", f -> send("POST", f.admin(), "/v1/admin/renewals", "{\"kind\":\"storage\",\"name\":\" 백업 \",\"due_on\":\"2027-01-31\"}"));
        same("renewal bad date", f -> send("POST", f.admin(), "/v1/admin/renewals", "{\"kind\":\"storage\",\"name\":\"x\",\"due_on\":\"2101-01-01\"}"));
        same("renewal array", f -> send("POST", f.admin(), "/v1/admin/renewals", "[]"));
        same("renewal broken", f -> send("POST", f.admin(), "/v1/admin/renewals", "{\"kind\":"));
        same("renewal update unknown", f -> send("PUT", f.admin(), "/v1/admin/renewals/00000000-0000-0000-0000-000000000001", "{\"kind\":\"other\",\"name\":\"x\",\"due_on\":\"2027-01-31\"}"));
        same("renewal delete unknown", f -> send("DELETE", f.admin(), "/v1/admin/renewals/00000000-0000-0000-0000-000000000001", null));
        same("renewals consultant", f -> get(f.consultant(), "/v1/admin/renewals"));
    }
}
