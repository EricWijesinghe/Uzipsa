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
    private static final List<String> HEADERS = List.of("content-type", "cache-control", "vary", "allow", "x-brand-version", "connection",
            "access-control-allow-origin", "access-control-allow-methods", "access-control-allow-headers", "access-control-expose-headers");
    /** Values that differ on every issue: tokens, codes, new ids. */
    private static final Set<String> RANDOM = Set.of("access_token", "refresh_token", "stepup_token", "ticket", "dev_code", "subject", "code", "id",
            "bundle", "passphrase", "verified_at");
    private static final String JSON = "application/json";
    private static final String ID = "0190f3a2-7b1c-7cde-8f00-112233445566";
    private Target ref;

    /** {@code raw}: the body as bytes when it is not valid UTF-8 ({@code body} then only names it). */
    record Case(String method, String path, String body, String[] headers, byte[] raw) {
        Case(String method, String path, String body, String[] headers) { this(method, path, body, headers, null); }

        byte[] bytes() { return raw != null ? raw : body == null ? null : body.getBytes(java.nio.charset.StandardCharsets.UTF_8); }

        @Override public String toString() { return method + " " + path + (body == null ? "" : " " + (body.length() > 80 ? body.substring(0, 80) + "…" : body)); }
    }

    @BeforeEach
    void needsTwoServers() {
        ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
        Target.awaitSameBrand(app, ref);
    }

    private static Case post(String path, String body) { return new Case("POST", path, body, new String[] {"content-type", JSON}); }

    private static Case as(String token, String method, String path, String body, String... more) {
        List<String> h = new ArrayList<>(List.of("authorization", "Bearer " + token));
        if (body != null) h.addAll(List.of("content-type", JSON));
        h.addAll(List.of(more));
        return new Case(method, path, body, h.toArray(String[]::new));
    }

    private String diff(Case c, boolean normaliseRandom) {
        Target.Response b = ref.sendBytes(c.method(), c.path(), c.bytes(), Common.freshStepups(c.headers()));
        Target.Response a = app.sendBytes(c.method(), c.path(), c.bytes(), Common.freshStepups(c.headers()));
        if (a.status() != b.status()) return c + ": status " + a.status() + " vs reference " + b.status() + " (" + a.text() + " | " + b.text() + ")";
        Map<String, List<String>> ha = headers(a);
        Map<String, List<String>> hb = headers(b);
        if (Target.knownConnectionClose(a, b)) {
            ha.remove("connection");
            hb.remove("connection");
        }
        if (!ha.equals(hb)) return c + ": headers " + ha + " vs " + hb;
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
        UUID arrayId = Common.one("INSERT INTO staff (email, name, password_hash, role, phone) VALUES ('parity-arr@test.local', 'R', $1, 'admin', '01033330002') RETURNING id",
                Common.hashPassword("staff-password-123"));
        UUID bigNumberId = Common.one("INSERT INTO staff (email, name, password_hash, role, phone) VALUES ('parity-num@test.local', 'N', $1, 'admin', '01033330003') RETURNING id",
                Common.hashPassword("staff-password-123"));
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
        cases.addAll(unknownFieldCases(Common.issueAccess(bigNumberId, "staff_admin", 0)));
        cases.addAll(arrayCases(admin, Common.issueAccess(arrayId, "staff_admin", 0)));
        cases.addAll(enumCases(admin));
        // A browser console on another origin could not send X-Step-Up: the console is served from the API's own origin.
        cases.add(new Case("OPTIONS", "/v1/admin/owner/claim", null, new String[] {"origin", "http://127.0.0.1:8080",
                "access-control-request-method", "POST", "access-control-request-headers", "authorization, x-step-up"}));
        same(cases, false);
    }

    /**
     * serde skips a field the struct does not have as IgnoredAny: syntax only, so a lone surrogate, invalid UTF-8, a
     * number out of range or nesting past 128 there leaves the request valid (each body is otherwise complete).
     */
    private static List<Case> unknownFieldCases(String admin) {
        List<Case> out = new ArrayList<>();
        for (String x : List.of("\"\\ud800\"", "1e400", "[".repeat(200) + "]".repeat(200), "{\"a\":-1" + "0".repeat(400) + "}")) {
            out.add(post("/v1/auth/logout", "{\"refresh_token\":\"nope\",\"x\":" + x + "}"));
            out.add(post("/v1/auth/refresh", "{\"refresh_token\":\"nope\",\"x\":" + x + "}"));
            out.add(post("/v1/auth/staff/owner-reset", "{\"email\":\"reset-9@test.local\",\"code\":\"AAAA\",\"new_password\":\"short\",\"x\":" + x + "}"));
            out.add(as(admin, "PUT", "/v1/admin/me/alert-phone", "{\"phone\":\"01012345678\",\"x\":" + x + "}"));
            out.add(as(admin, "POST", "/v1/admin/staff/" + ID + "/password-reset", "{\"x\":" + x + "}"));
        }
        out.add(as(admin, "POST", "/v1/auth/staff/step-up", "{\"password\":\"wrong-password\",\"n\":1e400}"));
        byte[] invalid = "{\"refresh_token\":\"nope\",\"x\":\"?\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        invalid[invalid.length - 3] = (byte) 0xff;
        out.add(new Case("POST", "/v1/auth/logout", "{\"refresh_token\":\"nope\",\"x\":\"<0xff byte>\"}", new String[] {"content-type", JSON}, invalid));
        // The struct's own fields and keys keep the full checks; a skipped value still needs valid syntax.
        out.add(post("/v1/auth/logout", "{\"refresh_token\":\"\\ud800\"}"));
        out.add(post("/v1/auth/logout", "{\"refresh_token\":\"nope\",\"\\ud800\":1}"));
        out.add(post("/v1/auth/logout", "{\"refresh_token\":\"nope\",\"x\":01}"));
        out.add(post("/v1/auth/logout", "{\"refresh_token\":\"nope\",\"x\":[1,]}"));
        out.add(post("/v1/auth/logout", "{\"refresh_token\":\"nope\",\"x\":\"\\q\"}"));
        out.add(post("/v1/auth/verify", "{\"phone\":\"010-7900-0012\",\"code\":\"1\",\"audience\":\"customer\",\"attribution\":1e400}"));
        return out;
    }

    /** A serde-derived struct also reads a JSON array, field by field in declaration order. */
    private static List<Case> arrayCases(String admin, String arrayAdmin) {
        return List.of(
                post("/v1/auth/logout", "[\"nope\"]"), post("/v1/auth/logout", "[]"), post("/v1/auth/logout", "[\"nope\",\"x\"]"),
                post("/v1/auth/logout", "[\"nope\",]"), post("/v1/auth/logout", "[5]"), post("/v1/auth/logout", "[\"nope\",{"),
                post("/v1/auth/refresh", "[\"nope\"]"),
                post("/v1/auth/staff/login", "[\"nobody-4@test.local\",\"pw\"]"), post("/v1/auth/staff/login", "[\"nobody-5@test.local\"]"),
                post("/v1/auth/otp", "[\"010-1234\"]"), post("/v1/auth/otp", "[\"010-1234\",5]"),
                post("/v1/auth/verify", "[\"010-7900-0013\",\"1\",\"customer\"]"), post("/v1/auth/verify", "[\"010-7900-0013\",\"1\"]"),
                as(arrayAdmin, "POST", "/v1/auth/staff/step-up", "[\"wrong\"]"),
                post("/v1/auth/staff/owner-reset", "[\"a@b\",\"AAAA\",\"short\"]"),
                post("/v1/auth/staff/code/redeem", "[\"01012345678\",\"1\",\"short\"]"),
                as(admin, "POST", "/v1/admin/staff/" + ID + "/password-reset", "[]"),
                as(admin, "POST", "/v1/admin/staff/" + ID + "/password-reset", "[\"copy\",null]"),
                as(admin, "POST", "/v1/admin/staff/" + ID + "/active", "[false]"),
                as(admin, "POST", "/v1/admin/staff", "[\"bad\",\"n\",\"consultant\",\"long-enough-pw\"]"),
                as(admin, "POST", "/v1/admin/staff/invite", "[\"a@b\",\"n\",\"0101\",\"consultant\"]"),
                as(admin, "POST", "/v1/admin/owner/transfer", "[\"nope\"]"),
                as(admin, "POST", "/v1/admin/me/password", "[\"x\",\"short\"]"),
                post("/v1/setup/admin", "[\"x\",\"bad\",\"n\",\"a-long-enough-password\"]"));
    }

    /** serde_json enums: a variant name or a one-key object; null, numbers, bools and arrays are syntax errors. */
    private static List<Case> enumCases(String admin) {
        List<Case> out = new ArrayList<>();
        String invite = "{\"email\":\"enum@test.local\",\"name\":\"n\",\"phone\":\"01012345678\",\"role\":\"consultant\",\"channel\":";
        for (String v : List.of("null", "5", "true", "{}", "[\"sms\"]", "\"SMS\"", "{\"fax\":null}", "{\"sms\":5}", "{\"sms\":null,\"x\":1}", "{\"sms\"}")) {
            out.add(as(admin, "POST", "/v1/admin/staff/invite", invite + v + "}"));
            out.add(as(admin, "POST", "/v1/admin/staff/" + ID + "/password-reset", "{\"channel\":" + v + "}"));
        }
        String verify = "{\"phone\":\"010-7900-0011\",\"code\":\"1\",\"audience\":";
        for (String v : List.of("null", "5", "[\"customer\"]", "{}", "{\"customer\":null}", "{\"partner\":{}}", "{\"admin\":null}")) {
            out.add(post("/v1/auth/verify", verify + v + "}"));
            out.add(post("/v1/auth/social", "{\"provider\":\"kakao\",\"token\":\"t\",\"audience\":" + v + "}"));
        }
        return out;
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
                as(admin, "POST", "/v1/auth/staff/step-up", "{\"password\":\"staff-password-123\",\"n\":1e400}"),
                as(admin, "POST", "/v1/auth/staff/step-up", "[\"staff-password-123\"]"),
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
        // An invite on each server's own address: the one-key object form of the channel is accepted.
        List<String> invites = new ArrayList<>();
        for (String channel : List.of("{\"sms\":null}", "{\"copy\":null}")) {
            String body = "{\"email\":\"inv-%s-" + channel.charAt(2) + "@test.local\",\"name\":\"n\",\"phone\":\"0104444%s\",\"role\":\"consultant\",\"channel\":" + channel + "}";
            String n = channel.charAt(2) == 's' ? "1" : "2";
            Target.Response rb = ref.send("POST", "/v1/admin/staff/invite", String.format(body, "b", "000" + n), "authorization", "Bearer " + admin, "content-type", JSON);
            Target.Response ra = app.send("POST", "/v1/admin/staff/invite", String.format(body, "a", "100" + n), "authorization", "Bearer " + admin, "content-type", JSON);
            if (ra.status() != rb.status() || !normalised(ra, true).equals(normalised(rb, true))) invites.add(channel + ": " + ra.text() + " vs " + rb.text());
        }
        assertEquals(List.of(), invites);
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

    /** The keys bundle routes (rust: routes/keys.rs): guards in extractor order, body rules under the 8 KiB limit, success shapes. */
    @Test
    void keysAnswersMatch() {
        Common.exec("DELETE FROM key_bundle_checks");
        Object[] o = Common.staffToken("staff_admin");
        Common.makeOwner((UUID) o[1]);
        String owner = (String) o[0];
        String step = Common.stepupFor(owner);
        String plain = (String) Common.staffToken("staff_admin")[0];
        String consultant = (String) Common.staffToken("staff_consultant")[0];
        String big = "{\"bundle\":\"" + "A".repeat(9000) + "\",\"passphrase\":\"x\"}";
        List<Case> errors = new ArrayList<>(List.of(
                new Case("GET", "/v1/admin/keys/status", null, new String[0]),
                as(consultant, "GET", "/v1/admin/keys/status", null),
                as(owner, "GET", "/v1/admin/keys/status", null),
                as(owner, "POST", "/v1/admin/keys/status", null),
                as(owner, "GET", "/v1/admin/keys/bundle", null),
                as(owner, "DELETE", "/v1/admin/keys/verify", null),
                new Case("POST", "/v1/admin/keys/bundle", null, new String[0]),
                as(plain, "POST", "/v1/admin/keys/bundle", null, "x-step-up", Common.stepupFor(plain)),
                as(consultant, "POST", "/v1/admin/keys/bundle", null, "x-step-up", Common.stepupFor(consultant)),
                as(owner, "POST", "/v1/admin/keys/bundle", null),
                as(owner, "POST", "/v1/admin/keys/bundle", null, "x-step-up", "not-a-code"),
                as(owner, "POST", "/v1/admin/keys/bundle", null, "x-step-up", step.substring(0, step.length() - 2) + "xx"),
                as(owner, "POST", "/v1/admin/keys/verify", "{", "x-step-up", "bad"),
                as(owner, "POST", "/v1/admin/keys/verify", big),
                new Case("POST", "/v1/admin/keys/verify", "{}", new String[] {"authorization", "Bearer " + owner, "x-step-up", step}),
                as(owner, "POST", "/v1/admin/keys/verify", "{", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "{}", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "null", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "{\"bundle\":1,\"passphrase\":\"x\"}", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "{\"bundle\":\"x\"}", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "{\"bundle\":\"!!\",\"passphrase\":\"x\"}", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "{\"bundle\":\"TUtLMQ==\",\"passphrase\":\"x\",\"extra\":[1]}", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "[\"TUtLMQ==\",\"x\"]", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "[\"TUtLMQ==\",\"x\",3]", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "{\"bundle\":\"TUtLMQ==\",\"passphrase\":\"x\"} x", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", "{\"bundle\":\"TUtLMQ==\",\"bundle\":\"TUtLMQ==\",\"passphrase\":\"x\"}", "x-step-up", step),
                as(owner, "POST", "/v1/admin/keys/verify", big, "x-step-up", step)));
        same(errors, false);
        // A bundle each, then each server's bundle verified on the other: the same live keys, so both match.
        Target.Response mb = ref.send("POST", "/v1/admin/keys/bundle", null, Common.freshStepups("authorization", "Bearer " + owner, "x-step-up", step));
        Target.Response ma = app.send("POST", "/v1/admin/keys/bundle", null, Common.freshStepups("authorization", "Bearer " + owner, "x-step-up", step));
        assertEquals(normalised(mb, true), normalised(ma, true));
        assertEquals(mb.header("cache-control"), ma.header("cache-control"));
        JsonNode jb = Common.JSON.readTree(mb.body());
        JsonNode ja = Common.JSON.readTree(ma.body());
        String crossA = "{\"bundle\":\"" + jb.get("bundle").asString() + "\",\"passphrase\":\"" + jb.get("passphrase").asString() + "\"}";
        String crossB = "{\"bundle\":\"" + ja.get("bundle").asString() + "\",\"passphrase\":\"" + ja.get("passphrase").asString() + "\"}";
        Target.Response va = app.send("POST", "/v1/admin/keys/verify", crossA, Common.freshStepups("authorization", "Bearer " + owner, "x-step-up", step, "content-type", JSON));
        Target.Response vb = ref.send("POST", "/v1/admin/keys/verify", crossB, Common.freshStepups("authorization", "Bearer " + owner, "x-step-up", step, "content-type", JSON));
        assertEquals(200, va.status(), "a Rust-made bundle verifies on Java: " + va.text());
        assertEquals(200, vb.status(), "a Java-made bundle verifies on Rust: " + vb.text());
        assertEquals(normalised(vb, true), normalised(va, true));
        same(List.of(as(owner, "GET", "/v1/admin/keys/status", null)), true);
    }
}
