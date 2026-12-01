package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.OffsetDateTime;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M2.1 phone orders over HTTP: the feature switch, find-or-create of the customer by phone (a guest when new), the
 * booking's office fields, notes and tags, the admin lists, the first sign-in of a guest, and team assigned needing a
 * crew leader once feature.team_app is on.
 */
class PhoneOrderAppTest {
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
            Features.set(app.db, Features.PHONE_ORDERS, false);
            Features.set(app.db, Features.TEAM_APP, false);
            app.close();
        }
    }

    @BeforeEach
    void on() { Features.set(app.db, Features.PHONE_ORDERS, true); }

    @AfterEach
    void teamOff() { Features.set(app.db, Features.TEAM_APP, false); }

    private static String digits() { return Long.toString(ThreadLocalRandom.current().nextLong(10_000_000L, 99_999_999L)); }

    private static LocalDate tomorrow() { return LocalDate.now(SEOUL).plusDays(1); }

    private static Map<String, Object> order(String phone) {
        return Json.obj("phone", phone, "name", "김지은", "service_code", MoneyApp.SERVICE, "visit_date", tomorrow().toString(), "start_hour", 10L,
                "road_address", "서울 강남구 테헤란로 1", "detail", "101동 101호", "area_pyeong", 32.5, "house_state", "new", "time_slot", "morning");
    }

    private static long listItem(String kind, String name) {
        String table = PhoneOrderRoutes.LISTS.get(kind);
        return Sql.on(app.db, "INSERT INTO " + table + " (name) VALUES ($1) RETURNING id", name + "-" + digits()).query(Long.class).single();
    }

    private static Map<?, ?> firstNote(Res office) { return (Map<?, ?>) ((List<?>) office.at("notes")).get(0); }

    private static String str(String sql, Object... args) { return Sql.on(app.db, sql, args).query(String.class).single(); }

    private static long count(String sql, Object... args) { return Sql.on(app.db, sql, args).query(Long.class).single(); }

    @Test
    void everyRouteIsHiddenWhileTheSwitchIsOff() throws Exception {
        Features.set(app.db, Features.PHONE_ORDERS, false);
        String staff = app.staffToken("consultant");
        assertEquals(404, app.call("POST", "/v1/admin/phone-orders", staff, order("010" + digits())).status());
        assertEquals(404, app.call("GET", "/v1/admin/office/lists", staff, null).status());
        assertEquals(404, app.call("GET", "/v1/admin/bookings/" + UUID.randomUUID() + "/office", staff, null).status());
        assertEquals(404, app.call("POST", "/v1/admin/office/lists/brands", app.staffToken("admin"), Json.obj("name", "x")).status());
        // and a customer never reaches them, switch or not
        Features.set(app.db, Features.PHONE_ORDERS, true);
        assertEquals(403, app.call("POST", "/v1/admin/phone-orders", app.customer().token(), order("010" + digits())).status());
    }

    @Test
    void aNewNumberBecomesAGuestAndTheBookingCarriesTheOfficeFields() throws Exception {
        MoneyApp.Staff staff = app.staff("consultant");
        long brand = listItem("brands", "우집사");
        long source = listItem("sources", "네이버");
        long tag = listItem("tags", "VIP");
        String d = digits();
        Map<String, Object> body = order("+82 10-" + d.substring(0, 4) + "-" + d.substring(4));
        body.putAll(Json.obj("brand_id", brand, "inflow_source_id", source, "tag_ids", List.of(tag, tag), "note", "오후 통화 원함", "estimate", 250_000L));
        Res r = app.call("POST", "/v1/admin/phone-orders", staff.token(), body);
        assertEquals(201, r.status(), r.toString());
        assertEquals(true, r.at("customer", "new"));
        assertEquals(true, r.at("customer", "guest"));
        String id = (String) r.at("booking", "id");
        UUID booking = UUID.fromString(id);
        assertEquals("010" + d + "|true|김지은", str("SELECT phone || '|' || guest || '|' || name FROM users WHERE id = $1::uuid", r.at("customer", "id")),
                "the number is stored as sign-in normalizes it, so the customer's own sign-in finds this account");
        assertEquals("0|phone|received||32.5|new|morning|250000", str("""
                SELECT status || '|' || channel || '|' || stage || '|' || district_code || '|' || area_pyeong || '|' || house_state || '|' || time_slot
                       || '|' || estimate FROM bookings WHERE id = $1""", booking));
        assertEquals(staff.id().toString(), str("SELECT created_by_staff::text FROM bookings WHERE id = $1", booking));
        assertEquals(1, count("SELECT count(*) FROM booking_tags WHERE booking_id = $1", booking), "a repeated tag lands once");
        assertEquals("오후 통화 원함", str("SELECT body FROM booking_notes WHERE booking_id = $1", booking));
        assertEquals("received", str("SELECT to_value FROM booking_events WHERE booking_id = $1 AND kind = 'stage'", booking));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'booking.phone_order' AND target = $1", id));

        Res office = app.call("GET", "/v1/admin/bookings/" + id + "/office", staff.token(), null);
        assertEquals(200, office.status(), office.toString());
        assertEquals(brand, office.at("brand_id"));
        assertEquals(List.of(tag), office.at("tag_ids"));
        assertEquals("j7a", firstNote(office).get("staff_name"));
    }

    @Test
    void aKnownCustomerIsFoundByPhoneAndKeepsTheirName() throws Exception {
        MoneyApp.Customer c = app.customer();
        Sql.on(app.db, "UPDATE users SET name = '박서준' WHERE id = $1", c.id()).update();
        String phone = str("SELECT phone FROM users WHERE id = $1", c.id());
        Res r = app.call("POST", "/v1/admin/phone-orders", app.staffToken("consultant"), order(phone.substring(0, 3) + "-" + phone.substring(3, 7) + "-" + phone.substring(7)));
        assertEquals(201, r.status(), r.toString());
        assertEquals(c.id().toString(), r.at("customer", "id"));
        assertEquals(false, r.at("customer", "new"));
        assertEquals(false, r.at("customer", "guest"));
        assertEquals("박서준|false", str("SELECT name || '|' || guest FROM users WHERE id = $1", c.id()));
    }

    @Test
    void badInputIsRefusedBeforeAnythingIsWritten() throws Exception {
        String staff = app.staffToken("consultant");
        long off = listItem("tags", "old");
        Sql.on(app.db, "UPDATE tags SET active = false WHERE id = $1", off).update();
        String phone = "010" + digits();
        Map<String, Map<String, Object>> cases = Map.of(
                "invalid_phone", Json.obj("phone", "02-123-4567"),
                "date_out_of_range", Json.obj("visit_date", LocalDate.now(SEOUL).minusDays(1).toString()),
                "invalid_slot", Json.obj("start_hour", 24L),
                "invalid_service", Json.obj("service_code", "no_such_service"),
                "invalid_house_state", Json.obj("house_state", "castle"),
                "invalid_area", Json.obj("area_pyeong", 0),
                "address_required", Json.obj("road_address", "  "),
                "invalid_tags", Json.obj("tag_ids", List.of(off)),
                "invalid_brand", Json.obj("brand_id", 9_999_999L));
        for (var e : cases.entrySet()) {
            Map<String, Object> body = order(phone);
            body.putAll(e.getValue());
            Res r = app.call("POST", "/v1/admin/phone-orders", staff, body);
            assertEquals(400, r.status(), e.getKey() + " -> " + r);
            assertEquals(e.getKey(), r.code());
        }
        assertEquals(0, count("SELECT count(*) FROM users WHERE phone = $1", phone), "no guest left behind");
        assertEquals(201, app.call("POST", "/v1/admin/phone-orders", staff, Json.obj("phone", phone, "service_code", MoneyApp.SERVICE,
                "visit_date", LocalDate.now(SEOUL).toString(), "start_hour", 18L, "road_address", "부산 해운대구 1")).status(), "same-day, bare minimum");
    }

    @Test
    void adminsKeepTheListsAndASwitchedOffRowStaysOnItsBookings() throws Exception {
        String admin = app.staffToken("admin");
        String staff = app.staffToken("consultant");
        String name = "블라인드-" + digits();
        assertEquals(403, app.call("POST", "/v1/admin/office/lists/brands", staff, Json.obj("name", name)).status());
        Res made = app.call("POST", "/v1/admin/office/lists/tags", admin, Json.obj("name", name, "color", "#FF3B30"));
        assertEquals(201, made.status(), made.toString());
        long tag = (Long) made.at("id");
        assertEquals("duplicate", app.call("POST", "/v1/admin/office/lists/tags", admin, Json.obj("name", name)).code());
        assertEquals("invalid_color", app.call("POST", "/v1/admin/office/lists/brands", admin, Json.obj("name", name, "color", "#FF3B30")).code());
        assertEquals(404, app.call("POST", "/v1/admin/office/lists/regions", admin, Json.obj("name", name)).status());

        Map<String, Object> body = order("010" + digits());
        body.put("tag_ids", List.of(tag));
        String id = (String) app.call("POST", "/v1/admin/phone-orders", staff, body).at("booking", "id");
        assertEquals(200, app.call("PUT", "/v1/admin/office/lists/tags/" + tag, admin, Json.obj("active", false)).status());
        Res lists = app.call("GET", "/v1/admin/office/lists", staff, null);
        assertEquals(200, lists.status());
        assertTrue(((List<?>) lists.at("tags")).stream().anyMatch(t -> Long.valueOf(tag).equals(((Map<?, ?>) t).get("id")) && Boolean.FALSE.equals(((Map<?, ?>) t).get("active"))));

        // The booking keeps the switched-off tag through an edit; a new booking cannot take it.
        long version = (Long) app.call("GET", "/v1/admin/bookings/" + id + "/office", staff, null).at("version");
        Res kept = app.call("PUT", "/v1/admin/bookings/" + id + "/office", staff, Json.obj("tag_ids", List.of(tag), "version", version));
        assertEquals(200, kept.status(), kept.toString());
        assertEquals("invalid_tags", app.call("POST", "/v1/admin/phone-orders", staff, body).code());
    }

    @Test
    void officeEditsAreWholeAndRefuseAStaleVersion() throws Exception {
        String staff = app.staffToken("consultant");
        long a = listItem("tags", "a");
        long b = listItem("tags", "b");
        long brand = listItem("brands", "br");
        Map<String, Object> body = order("010" + digits());
        body.put("tag_ids", List.of(a));
        String id = (String) app.call("POST", "/v1/admin/phone-orders", staff, body).at("booking", "id");
        Res set = app.call("PUT", "/v1/admin/bookings/" + id + "/office", staff, Json.obj("brand_id", brand, "tag_ids", List.of(b), "version", 0L));
        assertEquals(200, set.status(), set.toString());
        assertEquals(List.of(b), set.at("tag_ids"), "the tag set is replaced, not merged");
        assertEquals(brand, set.at("brand_id"));
        assertEquals(1L, set.at("version"));
        Res stale = app.call("PUT", "/v1/admin/bookings/" + id + "/office", staff, Json.obj("tag_ids", List.of(), "version", 0L));
        assertEquals(409, stale.status());
        assertEquals("booking_changed", stale.code());
        assertEquals(404, app.call("PUT", "/v1/admin/bookings/" + UUID.randomUUID() + "/office", staff, Json.obj("version", 0L)).status());

        assertEquals("invalid_note", app.call("POST", "/v1/admin/bookings/" + id + "/notes", staff, Json.obj("body", " ")).code());
        assertEquals("invalid_note", app.call("POST", "/v1/admin/bookings/" + id + "/notes", staff, Json.obj("body", "가".repeat(2001))).code());
        app.call("POST", "/v1/admin/bookings/" + id + "/notes", staff, Json.obj("body", "first"));
        Res notes = app.call("POST", "/v1/admin/bookings/" + id + "/notes", staff, Json.obj("body", "second"));
        assertEquals(201, notes.status());
        assertEquals("second", firstNote(notes).get("body"), "newest first");
        // Notes work on any booking, an app one too.
        String appBooking = Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status)
                VALUES ($1, $2, $3, '{}'::jsonb, '11680', $4, 9, 1) RETURNING id::text""", "PO" + digits(), app.customer().id(), MoneyApp.SERVICE, tomorrow())
                .query(String.class).single();
        Res appNote = app.call("POST", "/v1/admin/bookings/" + appBooking + "/notes", staff, Json.obj("body", "앱 예약 메모"));
        assertEquals(201, appNote.status(), appNote.toString());
        assertEquals("app", appNote.at("channel"));
    }

    @Test
    void aGuestsFirstSignInOpensTheAccountAsANewSignUp() throws Exception {
        String phone = "010" + digits();
        assertEquals(201, app.call("POST", "/v1/admin/phone-orders", app.staffToken("consultant"), order(phone)).status());
        Res first = verify(phone);
        assertEquals(200, first.status(), first.toString());
        assertEquals(true, first.at("is_new"), "the app asks for consents and a name, as for a new account");
        assertEquals("false", str("SELECT guest::text FROM users WHERE phone = $1", phone));
        assertEquals("naver", str("SELECT acquisition->>'utm_source' FROM users WHERE phone = $1", phone), "the first sign-in records where the customer came from");
        assertEquals(2, count("SELECT count(*) FROM user_consents c JOIN users u ON u.id = c.user_id WHERE u.phone = $1 AND c.granted", phone));
        assertEquals(false, verify(phone).at("is_new"), "only the first sign-in");
        // A guest's sign-in without the required consents is refused and stays a guest.
        String other = "010" + digits();
        app.call("POST", "/v1/admin/phone-orders", app.staffToken("consultant"), order(other));
        assertEquals("required_consent", verify(other, List.of()).code());
        assertEquals("true", str("SELECT guest::text FROM users WHERE phone = $1", other));
    }

    private static Res verify(String phone) throws Exception {
        return verify(phone, List.of(Json.obj("kind", "terms", "granted", true, "version", Consents.CONSENT_VERSION),
                Json.obj("kind", "privacy", "granted", true, "version", Consents.CONSENT_VERSION)));
    }

    private static Res verify(String phone, List<Object> consents) throws Exception {
        String code = "123456";
        Sql.on(app.db, "INSERT INTO otp_codes (phone, code_hash, expires_at) VALUES ($1, $2, $3)", phone, Auth.otpHash(app.cfg.otpKey(), phone, code),
                OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(3)).update();
        return app.call("POST", "/v1/auth/verify", null, Json.obj("phone", phone, "code", code, "audience", "customer", "consents", consents,
                "attribution", Json.obj("utm_source", "naver")));
    }

    // ------------------------------------------------------------------ team assigned needs a crew leader

    private static UUID confirmed() {
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, paid_amount)
                VALUES ($1, $2, $3, '{}'::jsonb, '', $4, 9, 1, 100000, 100000) RETURNING id""", "PO" + digits(), app.customer().id(), MoneyApp.SERVICE, tomorrow())
                .query(UUID.class).single();
    }

    private static UUID pro(String kind) {
        return Sql.on(app.db, "INSERT INTO pros (phone, kind, status) VALUES ($1, $2, 'verified') RETURNING id", "010" + digits(), kind).query(UUID.class).single();
    }

    private static Res status(UUID booking, Map<String, Object> body) throws Exception {
        return app.call("POST", "/v1/admin/bookings/" + booking + "/status", app.staffToken("consultant"), body);
    }

    @Test
    void withTheTeamAppTeamAssignedNeedsACrewLeader() throws Exception {
        Features.set(app.db, Features.TEAM_APP, true);
        UUID b = confirmed();
        Res nameOnly = status(b, Json.obj("status", 2L, "team_name", "1팀"));
        assertEquals(400, nameOnly.status());
        assertEquals("pro_required", nameOnly.code());
        assertEquals("invalid_pro", status(b, Json.obj("status", 2L, "pro_id", pro("partner").toString())).code(), "a marketplace partner is not a crew");
        assertEquals("invalid_pro", status(b, Json.obj("status", 2L, "pro_id", UUID.randomUUID().toString())).code());
        UUID leader = pro("crew");
        UUID owner = Sql.on(app.db, "INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, '', $2, 'owner', 'active') RETURNING id",
                leader, "010" + digits()).query(UUID.class).single();
        Res ok = status(b, Json.obj("status", 2L, "pro_id", leader.toString(), "team_name", "1팀"));
        assertEquals(200, ok.status(), ok.toString());
        assertEquals(leader + "|" + owner + "|true|true", str("""
                SELECT pro_id::text || '|' || assignee_id::text || '|' || (accepted_at IS NOT NULL) || '|' || (team_name IS NULL) FROM bookings WHERE id = $1""", b),
                "assigned as every other path assigns a pro: owner member, accepted, and no free-text team name");
        assertEquals(leader.toString(), str("SELECT to_value FROM booking_events WHERE booking_id = $1 AND kind = 'assign'", b));
        // The same leader cannot be booked into an overlapping slot.
        UUID clash = confirmed();
        Res overlap = status(clash, Json.obj("status", 2L, "pro_id", leader.toString()));
        assertEquals(409, overlap.status(), overlap.toString());
        assertEquals("schedule_overlap", overlap.code());
        assertEquals(1, count("SELECT count(*) FROM bookings WHERE id = $1 AND status = 1 AND pro_id IS NULL", clash));
    }

    @Test
    void staffTypingAPlus82InFrontOfTheLeadingZeroIsTheSameNumber() {
        assertEquals(Optional.of("01012345678"), PhoneOrderRoutes.typedPhone("+82 010 1234 5678"));
        assertEquals(Optional.of("01012345678"), PhoneOrderRoutes.typedPhone("+82 10-1234-5678"));
        assertEquals(Optional.of("01012345678"), PhoneOrderRoutes.typedPhone("010-1234-5678"));
        assertEquals(Optional.empty(), PhoneOrderRoutes.typedPhone("+82 02 123 4567"));
    }

    @Test
    void withoutTheTeamAppTheTeamNameRuleStandsAndNoLeaderCanBeNamed() throws Exception {
        UUID b = confirmed();
        assertEquals("invalid_pro", status(b, Json.obj("status", 2L, "pro_id", pro("crew").toString())).code());
        assertEquals("team_required", status(b, Json.obj("status", 2L)).code());
        Res ok = status(b, Json.obj("status", 2L, "team_name", "1팀"));
        assertEquals(200, ok.status(), ok.toString());
        assertEquals(1, count("SELECT count(*) FROM bookings WHERE id = $1 AND pro_id IS NULL", b), "no crew leader is stored");
        assertFalse(count("SELECT count(*) FROM booking_events WHERE booking_id = $1", b) > 0);
    }
}
