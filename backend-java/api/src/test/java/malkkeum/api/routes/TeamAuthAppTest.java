package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.security.Auth;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M3.1 team app sign-in: only live crew leaders and pool workers sign in, the first device binds, another device waits
 * for the bound device or an admin (step-up), approval ends the old device's refresh family, the partner sign-in is
 * closed to team phones while the switch is on, the store-review demo crew signs in with its fixed code and sees demo
 * jobs only, and a payee account cannot change within 72 h of a new device.
 */
class TeamAuthAppTest {
    private static final String CODE = "246810";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            Features.set(app.db, Features.TEAM_APP, false);
            app.close();
        }
    }

    @BeforeEach
    void on() { Features.set(app.db, Features.TEAM_APP, true); }

    private static String phone() { return "010" + ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L); }

    private static String device() { return "dev-" + UUID.randomUUID().toString().replace("-", ""); }

    /** A sign-in code on file for {@code phone}, as the SMS would have carried. */
    private static void code(String phone) {
        Sql.on(app.db, "INSERT INTO otp_codes (phone, code_hash, expires_at) VALUES ($1, $2, now() + interval '5 minutes')", phone,
                Auth.otpHash(app.cfg.otpKey(), phone, CODE)).update();
    }

    private static UUID leader(String phone) {
        return Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, 'crew', 'verified') RETURNING id", phone).query(UUID.class).single();
    }

    private static UUID worker(String phone) {
        UUID pool = Sql.on(app.db, "SELECT id FROM pros WHERE kind = 'pool'").query(UUID.class).optional()
                .orElseGet(() -> Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, 'pool', 'verified') RETURNING id", phone()).query(UUID.class).single());
        return Sql.on(app.db, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '박작업', $2, 'member', 'active') RETURNING id", pool, phone)
                .query(UUID.class).single();
    }

    private static Res verify(String phone, String device) throws Exception {
        code(phone);
        return app.call("POST", "/v1/team/auth/verify", null, Json.obj("phone", phone, "code", CODE, "device_id", device, "device_label", "Galaxy A35"));
    }

    private static Res refresh(Object token) throws Exception { return app.call("POST", "/v1/auth/refresh", null, Json.obj("refresh_token", token)); }

    @Test
    void theSwitchOffHidesEverySignInRoute() throws Exception {
        Features.set(app.db, Features.TEAM_APP, false);
        String p = phone();
        leader(p);
        assertEquals(404, verify(p, device()).status());
        assertEquals(404, app.call("POST", "/v1/team/auth/claim", null, Json.obj("claim_token", "x")).status());
        assertEquals(404, app.call("GET", "/v1/admin/team/devices", app.staffToken("admin"), null).status());
    }

    @Test
    void firstDeviceBindsAndKeepsRefreshing() throws Exception {
        String p = phone();
        UUID id = leader(p);
        String d = device();
        Res first = verify(p, d);
        assertEquals(200, first.status(), first.toString());
        assertEquals("pro", first.at("role"));
        assertEquals(id.toString(), first.at("subject"));
        assertEquals("signed_in", first.at("status"));
        assertEquals(d, Sql.on(app.db, "SELECT device_id FROM device_bindings WHERE actor_id = $1 AND status = 'active'", id).query(String.class).single());
        Res again = verify(p, d);
        assertEquals(200, again.status(), "the bound device signs in again");
        Res r = refresh(again.at("refresh_token"));
        assertEquals(200, r.status(), r.toString());
        assertEquals(d, Sql.on(app.db, "SELECT device_id FROM refresh_tokens WHERE subject = $1 AND revoked_at IS NULL ORDER BY created_at DESC LIMIT 1", id)
                .query(String.class).single(), "the rotated token keeps its device");
        Res jobs = app.call("GET", "/v1/team/jobs?from=" + LocalDate.now(SEOUL) + "&to=" + LocalDate.now(SEOUL), (String) r.at("access_token"), null);
        assertEquals(200, jobs.status());
    }

    @Test
    void aSecondDeviceWaitsUntilTheBoundDeviceApproves() throws Exception {
        String p = phone();
        UUID id = leader(p);
        Res a = verify(p, device());
        Res b = verify(p, device());
        assertEquals(202, b.status(), b.toString());
        assertEquals("pending", b.at("status"));
        String claim = (String) b.at("claim_token");
        assertNotNull(claim);
        assertEquals(202, app.call("POST", "/v1/team/auth/claim", null, Json.obj("claim_token", claim)).status());

        String oldAccess = (String) a.at("access_token");
        Res list = app.call("GET", "/v1/team/devices", oldAccess, null);
        assertEquals(2, ((List<?>) list.body()).size(), list.toString());
        // Another leader cannot approve it.
        String otherPhone = phone();
        leader(otherPhone);
        Res other = verify(otherPhone, device());
        assertEquals(404, app.call("POST", "/v1/team/devices/" + b.at("request_id") + "/approve", (String) leaderToken(other), "{}").status());

        assertEquals(200, app.call("POST", "/v1/team/devices/" + b.at("request_id") + "/approve", oldAccess, "{}").status());
        Res claimed = app.call("POST", "/v1/team/auth/claim", null, Json.obj("claim_token", claim));
        assertEquals(200, claimed.status(), claimed.toString());
        assertEquals(id.toString(), claimed.at("subject"));
        assertEquals(404, app.call("POST", "/v1/team/auth/claim", null, Json.obj("claim_token", claim)).status(), "a claim token works once");
        assertEquals(401, refresh(a.at("refresh_token")).status(), "the old device's session ends");
        assertEquals(200, refresh(claimed.at("refresh_token")).status());
        assertEquals(1, app.count("SELECT count(*) FROM audit_log WHERE action = 'team.device_approved' AND target = $1", b.at("request_id")));
    }

    private static Object leaderToken(Res signedIn) { return signedIn.at("access_token"); }

    @Test
    void theOfficeApprovesAndRevokesWithAStepUp() throws Exception {
        String p = phone();
        leader(p);
        verify(p, device());
        Res b = verify(p, device());
        String path = "/v1/admin/team/devices/" + b.at("request_id");
        MoneyApp.Staff admin = app.staff("admin");
        Res pending = app.call("GET", "/v1/admin/team/devices", admin.token(), null);
        assertTrue(pending.toString().contains((String) b.at("request_id")), pending.toString());
        assertEquals(403, app.call("GET", "/v1/admin/team/devices", app.staffToken("consultant"), null).status());
        Res noStep = app.call("POST", path + "/approve", admin.token(), "{}");
        assertEquals("stepup_required", noStep.code(), noStep.toString());
        assertEquals(200, app.call("POST", path + "/approve", admin.token(), "{}", "x-step-up", admin.stepup()).status());
        Res claimed = app.call("POST", "/v1/team/auth/claim", null, Json.obj("claim_token", b.at("claim_token")));
        assertEquals(200, claimed.status());
        assertEquals(200, app.call("POST", path + "/revoke", admin.token(), "{}", "x-step-up", admin.stepup()).status());
        assertEquals(401, refresh(claimed.at("refresh_token")).status(), "a revoked device signs in again from scratch");
        assertEquals(404, app.call("POST", path + "/revoke", admin.token(), "{}", "x-step-up", admin.stepup()).status());
    }

    @Test
    void workersSignInAndOtherPhonesAreRefused() throws Exception {
        String w = phone();
        UUID id = worker(w);
        Res r = verify(w, device());
        assertEquals(200, r.status(), r.toString());
        assertEquals("member", r.at("role"));
        assertEquals(id.toString(), r.at("subject"));
        Res stranger = verify(phone(), device());
        assertEquals(409, stranger.status());
        assertEquals("not_team_member", stranger.code());
        String partner = phone();
        Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, 'partner', 'verified')", partner).update();
        assertEquals("not_team_member", verify(partner, device()).code());
        String pending = phone();
        Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, 'crew', 'pending')", pending).update();
        assertEquals("not_team_member", verify(pending, device()).code(), "an unapproved leader cannot sign in");
        assertEquals("invalid_device", verify(phone(), "short").code());
        code(w);
        Res wrong = app.call("POST", "/v1/team/auth/verify", null, Json.obj("phone", w, "code", "000000", "device_id", device()));
        assertEquals("otp_invalid", wrong.code());
    }

    @Test
    void thePartnerSignInIsClosedToTeamPhonesWhileTheSwitchIsOn() throws Exception {
        String p = phone();
        leader(p);
        code(p);
        Res r = app.call("POST", "/v1/auth/verify", null, Json.obj("phone", p, "code", CODE, "audience", "partner"));
        assertEquals("use_team_app", r.code(), r.toString());
        // An unbound partner-app family of a leader stops refreshing once the switch is on.
        Features.set(app.db, Features.TEAM_APP, false);
        code(p);
        Res old = app.call("POST", "/v1/auth/verify", null, Json.obj("phone", p, "code", CODE, "audience", "partner"));
        assertEquals(200, old.status(), old.toString());
        Features.set(app.db, Features.TEAM_APP, true);
        assertEquals(401, refresh(old.at("refresh_token")).status());
    }

    @Test
    void theDemoCrewSignsInWithTheFixedCodeAndSeesDemoJobsOnly() throws Exception {
        String demoPhone = phone();
        UUID demo = Sql.on(app.db, "INSERT INTO pros (phone, kind, status, demo) VALUES ($1, 'crew', 'verified', true) RETURNING id", demoPhone).query(UUID.class).single();
        Sql.on(app.db, "INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value", Review.TEAM_KEY,
                Sql.jsonb(Json.obj("phone", demoPhone, "code_hash", Auth.otpHash(app.cfg.otpKey(), demoPhone, "135790"),
                        "expires_at", java.time.Instant.now().plusSeconds(3600).toString()))).update();
        assertEquals(200, app.call("POST", "/v1/auth/otp", null, Json.obj("phone", demoPhone)).status());
        Res customer = app.call("POST", "/v1/auth/verify", null, Json.obj("phone", demoPhone, "code", "135790", "audience", "customer"));
        assertEquals("otp_invalid", customer.code(), "the team code never signs in a customer");
        Sql.on(app.db, "DELETE FROM otp_codes WHERE phone = $1", demoPhone).update();
        Sql.on(app.db, "INSERT INTO otp_codes (phone, code_hash, expires_at) VALUES ($1, $2, now() + interval '5 minutes')", demoPhone,
                Auth.otpHash(app.cfg.otpKey(), demoPhone, "135790")).update();
        Res in = app.call("POST", "/v1/team/auth/verify", null, Json.obj("phone", demoPhone, "code", "135790", "device_id", device()));
        assertEquals(200, in.status(), in.toString());
        assertEquals(0, app.count("SELECT count(*) FROM device_bindings WHERE actor_id = $1", demo), "reviewers share the demo crew, unbound");
        assertEquals(200, refresh(in.at("refresh_token")).status());

        UUID user = app.customer().id();
        UUID demoJob = job(user, demo, true);
        UUID realJob = job(user, demo, false);
        String t = (String) in.at("access_token");
        Res list = app.call("GET", "/v1/team/jobs?from=" + LocalDate.now(SEOUL) + "&to=" + LocalDate.now(SEOUL), t, null);
        assertEquals(List.of(demoJob.toString()), ((List<?>) list.body()).stream().map(r -> Json.at(r, "id")).toList());
        assertEquals(404, app.call("GET", "/v1/team/jobs/" + realJob, t, null).status(), "a real booking never reaches the demo crew");
        String realPhone = phone();
        UUID real = leader(realPhone);
        UUID leaked = job(user, real, true);
        String realToken = Auth.issueAccess(MoneyApp.JWT_SECRET.getBytes(StandardCharsets.UTF_8), real, Auth.Role.PRO);
        assertEquals(404, app.call("GET", "/v1/team/jobs/" + leaked, realToken, null).status(), "a real crew never sees a demo booking");
    }

    private static UUID job(UUID user, UUID pro, boolean demo) {
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, list_price, final_price, pro_id, demo)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, 2, 100000, 100000, $5, $6) RETURNING id""",
                "TA" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE, LocalDate.now(SEOUL), pro, demo)
                .query(UUID.class).single();
    }

    @Test
    void aPayeeAccountWaitsSeventyTwoHoursAfterANewDevice() throws Exception {
        String p = phone();
        UUID id = leader(p);
        verify(p, device());
        Res b = verify(p, device());
        MoneyApp.Staff admin = app.staff("admin");
        app.call("POST", "/v1/admin/team/devices/" + b.at("request_id") + "/approve", admin.token(), "{}", "x-step-up", admin.stepup());
        Map<String, Object> account = Json.obj("bank", "국민은행", "account_number", "110-123-456789", "holder", "홍길동");
        Res held = app.call("PUT", "/v1/admin/payout-accounts/" + id, admin.token(), account, "x-step-up", admin.stepup());
        assertEquals("new_device_hold", held.code(), held.toString());
        Sql.on(app.db, "UPDATE device_bindings SET approved_at = now() - interval '73 hours' WHERE actor_id = $1 AND status = 'active'", id).update();
        assertFalse("new_device_hold".equals(app.call("PUT", "/v1/admin/payout-accounts/" + id, admin.token(), account, "x-step-up", admin.stepup()).code()));
    }
}
