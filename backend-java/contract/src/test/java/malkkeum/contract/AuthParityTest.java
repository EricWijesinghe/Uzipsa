package malkkeum.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Differential check of the auth routes on one database: each request goes to the reference server, then to the server
 * under test, and the status, the contract headers and the body must match (request ids, and in the success shapes the
 * random tokens, codes and new ids, normalised). Cases that count toward a lockout use their own account or number, so
 * the two sends see the same state.
 */
class AuthParityTest extends AuthSuite {
    private static final List<String> HEADERS = List.of("content-type", "cache-control", "vary", "allow", "x-brand-version",
            "access-control-allow-origin", "access-control-expose-headers");
    /** Values that differ on every issue: tokens, codes, new ids. */
    private static final Set<String> RANDOM = Set.of("access_token", "refresh_token", "stepup_token", "ticket", "dev_code", "subject", "code", "id");
    private static final String JSON = "application/json";
    private static final String ID = "0190f3a2-7b1c-7cde-8f00-112233445566";
    private Target ref;

    record Case(String method, String path, String body, String[] headers) {
        @Override public String toString() { return method + " " + path + (body == null ? "" : " " + (body.length() > 80 ? body.substring(0, 80) + "…" : body)); }
    }

    @BeforeEach
    void needsTwoServers() {
        ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
    }

    private static Case post(String path, String body) { return new Case("POST", path, body, new String[] {"content-type", JSON}); }

    private static Case as(String token, String method, String path, String body, String... more) {
        List<String> h = new ArrayList<>(List.of("authorization", "Bearer " + token));
        if (body != null) h.addAll(List.of("content-type", JSON));
        h.addAll(List.of(more));
        return new Case(method, path, body, h.toArray(String[]::new));
    }

    private String diff(Case c, boolean normaliseRandom) {
        Target.Response b = ref.send(c.method(), c.path(), c.body(), c.headers());
        Target.Response a = app.send(c.method(), c.path(), c.body(), c.headers());
        if (a.status() != b.status()) return c + ": status " + a.status() + " vs reference " + b.status() + " (" + a.text() + " | " + b.text() + ")";
        if (!headers(a).equals(headers(b))) return c + ": headers " + headers(a) + " vs " + headers(b);
        if (!normaliseRandom && !a.header("content-length").equals(b.header("content-length"))) return c + ": content-length";
        String na = normalised(a, normaliseRandom);
        String nb = normalised(b, normaliseRandom);
        return na.equals(nb) ? null : c + ": body " + na + " vs " + nb;
    }

    private static Map<String, List<String>> headers(Target.Response r) {
        Map<String, List<String>> out = new TreeMap<>();
        for (String h : HEADERS) if (r.headers().containsKey(h)) out.put(h, r.headers().get(h));
        return out;
    }

    private static String normalised(Target.Response r, boolean normaliseRandom) {
        String id = r.header("x-request-id");
        String text = id == null ? r.text() : r.text().replace(id, "<request-id>");
        if (!normaliseRandom || text.isEmpty()) return text;
        JsonNode n = Common.JSON.readTree(text);
        if (n instanceof ObjectNode o) for (String k : RANDOM) if (o.has(k) && !o.get(k).isNull()) o.put(k, "<" + k + ">");
        return n.toString();
    }

    private void same(List<Case> cases, boolean normaliseRandom) {
        List<String> diffs = new ArrayList<>();
        for (Case c : cases) {
            String d = diff(c, normaliseRandom);
            if (d != null) diffs.add(d);
        }
        assertEquals(List.of(), diffs);
    }

    @Test
    void errorAnswersMatch() {
        UUID adminId = Common.one("INSERT INTO staff (email, name, password_hash, role, phone) VALUES ('parity-admin@test.local', 'A', $1, 'admin', '01033330000') RETURNING id",
                Common.hashPassword("staff-password-123"));
        UUID consultantId = Common.one("INSERT INTO staff (email, name, password_hash, role, phone) VALUES ('parity-c@test.local', 'C', 'x', 'consultant', '01033330001') RETURNING id");
        String admin = Common.issueAccess(adminId, "staff_admin", 0);
        String consultant = Common.issueAccess(consultantId, "staff_consultant", 0);
        String step = Common.stepupToken(adminId);
        String big = "{\"phone\":\"" + "1".repeat(16 * 1024) + "\"}";
        List<Case> cases = new ArrayList<>(List.of(
                post("/v1/auth/otp", "{}"), post("/v1/auth/otp", "{\"phone\":5}"), post("/v1/auth/otp", "{\"phone\":\"123\"}"),
                post("/v1/auth/otp", "{"), post("/v1/auth/otp", ""), post("/v1/auth/otp", "[]"), post("/v1/auth/otp", big),
                post("/v1/auth/otp", "{\"phone\":\"01012345678\",\"locale\":5}"), post("/v1/auth/otp", "{\"phone\":null}"),
                new Case("POST", "/v1/auth/otp", "{\"phone\":\"x\"}", new String[] {}), new Case("POST", "/v1/auth/otp", "{\"phone\":\"x\"}", new String[] {"content-type", "text/plain"}),
                new Case("GET", "/v1/auth/otp", null, new String[] {}),
                post("/v1/auth/verify", "{\"phone\":\"123\",\"code\":\"1\",\"audience\":\"customer\"}"),
                post("/v1/auth/verify", "{\"phone\":\"010-7900-0001\",\"code\":\"1\"}"),
                post("/v1/auth/verify", "{\"phone\":\"010-7900-0001\",\"code\":\"1\",\"audience\":\"admin\"}"),
                post("/v1/auth/verify", "{\"phone\":\"010-7900-0001\",\"code\":\"1\",\"audience\":\"customer\",\"consents\":null}"),
                post("/v1/auth/verify", "{\"phone\":\"010-7900-0002\",\"code\":\"111111\",\"audience\":\"partner\"}"),
                post("/v1/auth/verify", "{\"phone\":\"010-7900-0003\",\"code\":\"111111\",\"audience\":\"customer\",\"consents\":[{\"kind\":\"terms\"}]}"),
                post("/v1/auth/refresh", "{}"), post("/v1/auth/refresh", "{\"refresh_token\":\"nope\"}"), post("/v1/auth/refresh", "{\"refresh_token\":1}"),
                post("/v1/auth/logout", "{\"refresh_token\":\"nope\"}"), post("/v1/auth/logout", "{}"),
                post("/v1/auth/staff/login", "{\"email\":\"nobody-1@test.local\",\"password\":\"x\"}"),
                post("/v1/auth/staff/login", "{\"email\":\"nobody-2@test.local\",\"password\":\"" + "p".repeat(257) + "\"}"),
                post("/v1/auth/staff/login", "{\"email\":\"nobody-3@test.local\"}"),
                post("/v1/auth/social", "{\"provider\":\"line\",\"token\":\"t\",\"audience\":\"customer\"}"),
                post("/v1/auth/social", "{\"provider\":\"kakao\",\"token\":\"\",\"audience\":\"customer\"}"),
                post("/v1/auth/social", "{\"provider\":\"kakao\",\"token\":\"" + "t".repeat(4097) + "\",\"audience\":\"customer\"}"),
                post("/v1/auth/social", "{\"provider\":\"apple\",\"token\":\"dev:\",\"audience\":\"customer\"}"),
                post("/v1/auth/social", "{\"provider\":\"apple\",\"token\":\"dev:" + "x".repeat(129) + "\",\"audience\":\"customer\"}"),
                post("/v1/auth/social", "{\"provider\":\"kakao\",\"token\":\"real-token\",\"audience\":\"customer\"}"),
                post("/v1/auth/social", "{\"provider\":\"google\",\"token\":\"a.b.c\",\"audience\":\"customer\"}"),
                post("/v1/auth/social", "{\"provider\":\"apple\",\"token\":\"a.b.c\",\"audience\":\"partner\"}"),
                post("/v1/auth/social", "{\"provider\":\"naver\",\"token\":\"no-colon\",\"audience\":\"customer\"}"),
                post("/v1/auth/social", "{\"provider\":\"naver\",\"token\":\"code:state\",\"audience\":\"customer\"}"),
                post("/v1/auth/social", "{\"provider\":\"kakao\",\"token\":\"t\"}"),
                post("/v1/auth/apple/notifications", ""), post("/v1/auth/apple/notifications", "{\"payload\":5}"),
                post("/v1/auth/apple/notifications", "{\"payload\":\"a.b.c\"}"),
                post("/v1/auth/apple/notifications", "{\"payload\":\"eyJhbGciOiJSUzI1NiIsImtpZCI6ImsifQ.e30.c2ln\"}"),
                new Case("POST", "/v1/auth/apple/notifications", "payload=eyJhbGciOiJSUzI1NiIsImtpZCI6ImsifQ.e30.c2ln", new String[] {"content-type", "application/x-www-form-urlencoded"}),
                post("/v1/auth/apple/notifications", "{\"payload\":\"" + "a".repeat(16 * 1024) + "\"}"),
                post("/v1/auth/staff/code/redeem", "{\"phone\":\"01012345678\",\"code\":\"1\",\"password\":\"short\"}"),
                post("/v1/auth/staff/code/redeem", "{\"phone\":\"01012345678\",\"code\":\"1\",\"password\":\"password1234\"}"),
                post("/v1/auth/staff/code/redeem", "{\"phone\":\"123\",\"code\":\"1\",\"password\":\"a-long-enough-password\"}"),
                post("/v1/auth/staff/code/redeem", "{\"phone\":\"010-7900-0009\",\"code\":\"1\",\"password\":\"a-long-enough-password\"}"),
                post("/v1/auth/staff/owner-reset", "{\"email\":\"x@test.local\",\"code\":\"" + "A".repeat(65) + "\",\"new_password\":\"a-long-enough-password\"}"),
                post("/v1/auth/staff/owner-reset", "{\"email\":\"reset-1@test.local\",\"code\":\"AAAA\",\"new_password\":\"short\"}"),
                post("/v1/auth/staff/owner-reset", "{\"email\":\"reset-2@test.local\",\"code\":\"AAAA-AAAA-AAAA-AAAA\",\"new_password\":\"a-long-enough-password\"}"),
                post("/v1/auth/staff/owner-reset", "{\"email\":\"reset-3@test.local\"}"),
                post("/v1/auth/staff/step-up", "{\"password\":\"x\"}"), as("garbage", "POST", "/v1/auth/staff/step-up", "{\"password\":\"x\"}"),
                as(step, "POST", "/v1/auth/staff/step-up", "{\"password\":\"x\"}"), as(admin, "POST", "/v1/auth/staff/step-up", "{}"),
                // Two-factor routes are gone on both servers.
                post("/v1/auth/staff/mfa/enrol", "{\"mfa_token\":\"x\"}"), post("/v1/auth/staff/mfa/enrol/confirm", "{\"code\":\"123456\"}"),
                post("/v1/auth/staff/mfa/verify", "{\"code\":\"123456\"}"), as(admin, "POST", "/v1/auth/staff/mfa/step-up", "{\"code\":\"123456\"}"),
                as(admin, "POST", "/v1/admin/me/recovery-codes", "{}"), as(admin, "POST", "/v1/admin/me/recovery-codes/confirm", "{}"),
                as(admin, "POST", "/v1/admin/host/jobs/" + ID + "/approve", "{\"code\":\"123456\"}"),
                as(admin, "PUT", "/v1/admin/me/alert-phone", "{\"phone\":\"01012345678\"}", "x-owner-totp", "123456"),
                // Signed-in routes.
                as(admin, "GET", "/v1/admin/me/account", null), as(consultant, "GET", "/v1/admin/me/account", null), as(step, "GET", "/v1/admin/me/account", null),
                as(admin, "GET", "/v1/admin/staff", null), as(admin, "GET", "/v1/auth/sessions", null),
                as(admin, "DELETE", "/v1/auth/sessions/" + ID, null), as(admin, "DELETE", "/v1/auth/sessions/nope", null),
                as(admin, "POST", "/v1/admin/owner/claim", null), as(admin, "POST", "/v1/admin/owner/claim", null, "x-step-up", "nope"),
                as(consultant, "POST", "/v1/admin/owner/claim", null, "x-step-up", Common.stepupToken(consultantId)),
                as(admin, "POST", "/v1/admin/owner/transfer", "{\"to\":\"" + adminId + "\"}"), as(admin, "POST", "/v1/admin/owner/transfer", "{\"to\":\"nope\"}"),
                as(admin, "POST", "/v1/admin/owner/transfer", "{\"to\":\"" + ID + "\"}", "x-step-up", step),
                as(admin, "PUT", "/v1/admin/me/alert-phone", "{\"phone\":\"01012345678\"}", "x-step-up", step),
                as(admin, "POST", "/v1/admin/me/sign-out-all", null),
                as(admin, "POST", "/v1/admin/me/password", "{\"current_password\":\"x\",\"new_password\":\"short\"}"),
                as(admin, "POST", "/v1/admin/me/password", "{\"current_password\":\"x\",\"new_password\":\"a-long-enough-password\"}"),
                as(admin, "POST", "/v1/admin/staff", "{\"email\":\"bad\",\"name\":\"n\",\"role\":\"consultant\",\"password\":\"long-enough-pw\"}"),
                as(admin, "POST", "/v1/admin/staff", "{\"email\":\"a@b\",\"name\":\"n\",\"role\":\"consultant\",\"password\":\"long-enough-pw\",\"x\":1}"),
                as(admin, "POST", "/v1/admin/staff", "{\"email\":\"a@b\",\"name\":\"n\",\"role\":\"admin\",\"password\":\"long-enough-pw\"}"),
                as(admin, "POST", "/v1/admin/staff/" + adminId + "/active", "{\"active\":false}"),
                as(admin, "POST", "/v1/admin/staff/" + ID + "/active", "{\"active\":false}"), as(admin, "POST", "/v1/admin/staff/nope/active", "{\"active\":true}"),
                as(admin, "POST", "/v1/admin/staff/" + ID + "/active", "{\"active\":\"yes\"}"),
                as(admin, "POST", "/v1/admin/staff/invite", "{\"email\":\"a@b\",\"name\":\"n\",\"phone\":\"0101\",\"role\":\"consultant\"}"),
                as(admin, "POST", "/v1/admin/staff/invite", "{\"email\":\"a@b\",\"name\":\"n\",\"phone\":\"01012345678\",\"role\":\"owner\"}"),
                as(admin, "POST", "/v1/admin/staff/invite", "{\"email\":\"a@b\",\"name\":\"n\",\"phone\":\"01012345678\",\"role\":\"admin\"}"),
                as(admin, "POST", "/v1/admin/staff/invite", "{\"email\":\"a@b\",\"name\":\"n\",\"phone\":\"01012345678\",\"role\":\"consultant\",\"channel\":\"fax\"}"),
                as(admin, "POST", "/v1/admin/staff/" + ID + "/password-reset", "{}"), as(admin, "POST", "/v1/admin/staff/nope/password-reset", "{}"),
                as(admin, "POST", "/v1/admin/staff/" + consultantId + "/password-reset", "{\"channel\":\"copy\"}"),
                as(admin, "POST", "/v1/admin/staff/" + adminId + "/password-reset", "{}"),
                as(step, "POST", "/v1/realtime/ticket", null),
                post("/v1/setup/admin", "{\"code\":\"x\",\"email\":\"bad\",\"name\":\"n\",\"password\":\"a-long-enough-password\"}"),
                post("/v1/setup/admin", "{\"code\":\"WRONGCODE234\",\"email\":\"a@b.c\",\"name\":\"n\",\"password\":\"a-long-enough-password\"}"),
                post("/v1/setup/admin", "{\"code\":\"x\",\"email\":\"a@b.c\",\"name\":\"n\",\"password\":\"short\"}")));
        same(cases, false);
    }

    @Test
    void successShapesMatch() {
        UUID adminId = Common.one("INSERT INTO staff (email, name, password_hash, role, phone) VALUES ('shape-admin@test.local', 'A', $1, 'admin', '01044440000') RETURNING id",
                Common.hashPassword("staff-password-123"));
        String admin = Common.issueAccess(adminId, "staff_admin", 0);
        List<Case> cases = List.of(
                post("/v1/auth/staff/login", "{\"email\":\"shape-admin@test.local\",\"password\":\"staff-password-123\"}"),
                post("/v1/auth/staff/login", "{\"email\":\" SHAPE-admin@test.local \",\"password\":\"staff-password-123\"}"),
                as(admin, "POST", "/v1/auth/staff/step-up", "{\"password\":\"staff-password-123\"}"),
                as(admin, "POST", "/v1/realtime/ticket", null));
        same(cases, true);
        // First social sign-ins, with an identity of each server's own (the second send would find the first's account).
        List<String> social = new ArrayList<>();
        String grants = "\"consents\":[{\"kind\":\"terms\",\"granted\":true,\"version\":\"" + Common.CONSENT_VERSION + "\"},"
                + "{\"kind\":\"privacy\",\"granted\":true,\"version\":\"" + Common.CONSENT_VERSION + "\"}]";
        for (String body : List.of("{\"provider\":\"kakao\",\"token\":\"dev:shape-%s-1\",\"audience\":\"partner\"}",
                "{\"provider\":\"apple\",\"token\":\"dev:shape-%s-2\",\"audience\":\"customer\",\"authorization_code\":\"c\"," + grants + "}",
                "{\"provider\":\"google\",\"token\":\"dev:shape-%s-3\",\"audience\":\"customer\",\"nonce\":\"\",\"attribution\":{\"utm_source\":\" ad \"}," + grants + "}")) {
            Target.Response rb = ref.send("POST", "/v1/auth/social", String.format(body, "b"), "content-type", JSON);
            Target.Response ra = app.send("POST", "/v1/auth/social", String.format(body, "a"), "content-type", JSON);
            if (ra.status() != rb.status() || !normalised(ra, true).equals(normalised(rb, true))) social.add(body + ": " + ra.text() + " vs " + rb.text());
        }
        assertEquals(List.of(), social);
        assertEquals(List.of(List.of("ad")), Common.rows("SELECT acquisition->>'utm_source' FROM users u JOIN user_identities i ON i.subject_id = u.id WHERE i.provider_user_id IN ('shape-a-3', 'shape-b-3') GROUP BY 1"));
        // A code request and its verify, on a number of each server's own (the cooldown would refuse the second send).
        List<String> diffs = new ArrayList<>();
        for (String audience : List.of("customer", "partner")) {
            String[] phones = audience.equals("customer") ? new String[] {"010-7910-0001", "010-7910-0002"} : new String[] {"010-7910-0003", "010-7910-0004"};
            Target.Response rb = ref.send("POST", "/v1/auth/otp", "{\"phone\":\"" + phones[0] + "\"}", "content-type", JSON);
            Target.Response ra = app.send("POST", "/v1/auth/otp", "{\"phone\":\"" + phones[1] + "\"}", "content-type", JSON);
            if (!normalised(ra, true).equals(normalised(rb, true)) || ra.status() != rb.status()) diffs.add("otp " + ra.text() + " vs " + rb.text());
            String consents = audience.equals("customer") ? ",\"consents\":[{\"kind\":\"terms\",\"granted\":true,\"version\":\"" + Common.CONSENT_VERSION
                    + "\"},{\"kind\":\"privacy\",\"granted\":true,\"version\":\"" + Common.CONSENT_VERSION + "\"}]" : "";
            Target.Response vb = ref.send("POST", "/v1/auth/verify", "{\"phone\":\"" + phones[0] + "\",\"code\":\"" + Common.JSON.readTree(rb.body()).get("dev_code").asString()
                    + "\",\"audience\":\"" + audience + "\"" + consents + "}", "content-type", JSON);
            Target.Response va = app.send("POST", "/v1/auth/verify", "{\"phone\":\"" + phones[1] + "\",\"code\":\"" + Common.JSON.readTree(ra.body()).get("dev_code").asString()
                    + "\",\"audience\":\"" + audience + "\"" + consents + "}", "content-type", JSON);
            if (!normalised(va, true).equals(normalised(vb, true)) || va.status() != vb.status()) diffs.add("verify " + va.text() + " vs " + vb.text());
        }
        assertEquals(List.of(), diffs);
    }
}
