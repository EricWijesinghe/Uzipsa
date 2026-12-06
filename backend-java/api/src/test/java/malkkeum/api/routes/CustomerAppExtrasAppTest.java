package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import malkkeum.api.core.Json;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.routes.MoneyApp.Res;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * M6.2 customer app 3.1 on a scratch database: the in-app intake form, the progress timeline and the old order number
 * lookup are each closed while their switch is off, open only the caller's own booking, and answer another customer
 * with the same 404 as an unknown booking.
 */
class CustomerAppExtrasAppTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final List<String> SWITCHES = List.of(Features.INTAKE_LINK, Features.APP_INTAKE, Features.BOOKING_TIMELINE, Features.ALIAS_LOOKUP);
    private static MoneyApp app;

    @BeforeAll
    static void boot() throws Exception {
        Optional<MoneyApp> m = MoneyApp.boot(false);
        assumeTrue(m.isPresent(), "TEST_DATABASE_URL not set");
        app = m.get();
        app.db.sql("UPDATE contracts SET active = false").update();
    }

    @AfterAll
    static void stop() {
        if (app != null) {
            for (String s : SWITCHES) Features.set(app.db, s, false);
            app.close();
        }
    }

    private static void switches(boolean on) { for (String s : SWITCHES) Features.set(app.db, s, on); }

    private static UUID booking(UUID user, int status) {
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, stage)
                VALUES ($1, $2, $3, '{"road_address":"서울 강남구","detail":"101호","kind":"apt"}'::jsonb, '11680', $4, 10, $5, 300000, 'deposit_confirmed')
                RETURNING id""", "AX" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE,
                LocalDate.now(SEOUL).plusDays(3), (short) status).query(UUID.class).single();
    }

    private static String issue(UUID booking) throws Exception {
        Res r = app.call("POST", "/v1/admin/bookings/" + booking + "/intake-link", app.staffToken("consultant"), null);
        assertEquals(200, r.status(), r.toString());
        return ((String) r.at("url")).replaceAll(".*#", "");
    }

    private static Map<String, Object> form() {
        return new HashMap<>(Json.obj("road_address", "서울특별시 강남구 테헤란로 152", "detail", "101동 1203호", "zip_code", "06236",
                "house_state", "occupied", "time_slot", "afternoon", "depositor_name", "김지은", "entry_code", "1234#",
                "pipa_version", Intake.PIPA_VERSION, "pipa_agreed", true));
    }

    private static String phoneOf(UUID user) { return Sql.on(app.db, "SELECT phone FROM users WHERE id = $1", user).query(String.class).single(); }

    @Test
    void everyRouteIsClosedWhileItsSwitchIsOff() throws Exception {
        switches(true);
        MoneyApp.Customer c = app.customer();
        UUID id = booking(c.id(), 1);
        issue(id);
        switches(false);
        Features.set(app.db, Features.INTAKE_LINK, true);
        assertEquals(404, app.call("GET", "/v1/bookings/" + id + "/intake", c.token(), null).status());
        assertEquals(404, app.call("POST", "/v1/bookings/" + id + "/intake", c.token(), form()).status());
        assertEquals(404, app.call("GET", "/v1/bookings/" + id + "/timeline", c.token(), null).status());
        assertEquals(404, app.call("POST", "/v1/bookings/alias-lookup", c.token(), Json.obj("number", "X", "phone", phoneOf(c.id()))).status());
        Res f = app.call("GET", "/v1/features", null, null);
        assertEquals(false, f.at("app_intake"));
        assertEquals(false, f.at("booking_timeline"));
        assertEquals(false, f.at("alias_lookup"));
        assertEquals(true, f.at("customer_glass"));
        Features.set(app.db, Features.CUSTOMER_GLASS, false);
        assertEquals(false, app.call("GET", "/v1/features", null, null).at("customer_glass"));
    }

    @Test
    void theAppFormSavesOnlyTheCallersOwnLinkedBooking() throws Exception {
        switches(true);
        MoneyApp.Customer c = app.customer();
        MoneyApp.Customer other = app.customer();
        UUID id = booking(c.id(), 1);
        assertEquals(404, app.call("GET", "/v1/bookings/" + id + "/intake", c.token(), null).status(), "no link sent: no form");
        issue(id);
        Res v = app.call("GET", "/v1/bookings/" + id + "/intake", c.token(), null);
        assertEquals(200, v.status(), v.toString());
        assertEquals(true, v.at("editable"));
        assertEquals("서울 강남구", v.at("address", "road_address"));

        assertEquals(404, app.call("GET", "/v1/bookings/" + id + "/intake", other.token(), null).status(), "another customer");
        assertEquals(404, app.call("POST", "/v1/bookings/" + id + "/intake", other.token(), form()).status(), "another customer");
        assertEquals(403, app.call("GET", "/v1/bookings/" + id + "/intake", app.staffToken("consultant"), null).status(), "customers only");

        Map<String, Object> noConsent = form();
        noConsent.put("pipa_agreed", false);
        assertEquals("pipa_consent_required", app.call("POST", "/v1/bookings/" + id + "/intake", c.token(), noConsent).code());

        Res saved = app.call("POST", "/v1/bookings/" + id + "/intake", c.token(), form());
        assertEquals(200, saved.status(), saved.toString());
        assertFalse(SerdeJson.write(saved.body()).contains("1234#"), "the door code never comes back");
        assertEquals("김지은", Sql.on(app.db, "SELECT depositor_name FROM bookings WHERE id = $1", id).query(String.class).single());
        assertEquals("app", Json.str(SerdeJson.parse(Sql.on(app.db, "SELECT contract_snapshot::text FROM bookings WHERE id = $1", id)
                .query(String.class).single()), "via"));
        assertEquals(1L, app.count("SELECT count(*) FROM booking_events WHERE booking_id = $1 AND kind = 'stage' AND data->>'via' = 'app'", id));

        // Team assigned: the form reads only and refuses a save; a revoked link shows nothing.
        Sql.on(app.db, "UPDATE bookings SET status = 2 WHERE id = $1", id).update();
        assertEquals(false, app.call("GET", "/v1/bookings/" + id + "/intake", c.token(), null).at("editable"));
        assertEquals("intake_closed", app.call("POST", "/v1/bookings/" + id + "/intake", c.token(), form()).code());
        assertEquals(204, app.call("DELETE", "/v1/admin/bookings/" + id + "/intake-link", app.staffToken("admin"), null).status());
        assertEquals(404, app.call("GET", "/v1/bookings/" + id + "/intake", c.token(), null).status());
    }

    @Test
    void theTimelineShowsTheCustomerStepsAndSharedPhotosOfTheirOwnBooking() throws Exception {
        switches(true);
        MoneyApp.Customer c = app.customer();
        MoneyApp.Customer other = app.customer();
        UUID id = booking(c.id(), 2);
        UUID crew = UUID.randomUUID();
        BookingEvents.append(app.db, id, "assign", null, crew.toString(), "staff", null, null, Json.obj());
        BookingEvents.append(app.db, id, "money", null, "deposit_confirmed", "staff", null, null, Json.obj("amount", 50000));
        BookingEvents.append(app.db, id, "message", null, "visit_guide", "pro", crew, null, Json.obj());
        BookingEvents.append(app.db, id, "progress", null, "arrived", "pro", crew, null, Json.obj());
        BookingEvents.append(app.db, id, "progress", "arrived", "started", "pro", crew, null, Json.obj());
        BookingEvents.append(app.db, id, "progress", null, "inspection_signed", "pro", crew, null, Json.obj());
        BookingEvents.append(app.db, id, "progress", "started", "done", "pro", crew, null, Json.obj());
        Sql.on(app.db, """
                INSERT INTO completion_reports (booking_id, before_photos, after_photos, checklist, submitted_by)
                VALUES ($1, ARRAY['/files/0123456789abcdef0123456789abcdef.jpg'], ARRAY['/files/fedcba9876543210fedcba9876543210.jpg'], '{}'::jsonb, $2)""",
                id, crew).update();

        Res t = app.call("GET", "/v1/bookings/" + id + "/timeline", c.token(), null);
        assertEquals(200, t.status(), t.toString());
        List<?> steps = (List<?>) t.at("steps");
        assertEquals(List.of("assigned", "on_the_way", "arrived", "started", "inspection", "done"), steps.stream().map(s -> Json.str(s, "step")).toList());
        String body = SerdeJson.write(t.body());
        assertFalse(body.contains("50000") || body.contains(crew.toString()), "no money, no team ids");
        String before = (String) ((List<?>) t.at("photos", "before")).get(0);
        assertTrue(before.contains("/v1/files/") && before.contains("sig="), before);
        assertNotNull(t.at("photos", "after"));

        assertEquals(404, app.call("GET", "/v1/bookings/" + id + "/timeline", other.token(), null).status(), "another customer");
        assertEquals(404, app.call("GET", "/v1/bookings/" + UUID.randomUUID() + "/timeline", c.token(), null).status());
    }

    @Test
    void theOldNumberFindsOnlyTheCallersOwnBookingWithTheirPhone() throws Exception {
        switches(true);
        MoneyApp.Customer c = app.customer();
        MoneyApp.Customer other = app.customer();
        UUID id = booking(c.id(), 3);
        String alias = "BR" + ThreadLocalRandom.current().nextLong(1_000_000L, 9_999_999L);
        Sql.on(app.db, "INSERT INTO booking_aliases (alias, source, booking_id) VALUES ($1, 'brain', $2)", alias, id).update();
        String phone = phoneOf(c.id());
        String dashed = phone.substring(0, 3) + "-" + phone.substring(3, 7) + "-" + phone.substring(7);

        Res ok = app.call("POST", "/v1/bookings/alias-lookup", c.token(), Json.obj("number", " " + alias + " ", "phone", dashed));
        assertEquals(200, ok.status(), ok.toString());
        assertEquals(alias, ok.at("old_number"));
        assertEquals("brain", ok.at("source"));
        assertEquals(3L, ok.at("status"));
        assertFalse(SerdeJson.write(ok.body()).contains("101호"), "the road only, never the unit");

        // Wrong pairs all look the same: another customer with the right number and phone, a wrong phone, an unknown number.
        Res theirs = app.call("POST", "/v1/bookings/alias-lookup", other.token(), Json.obj("number", alias, "phone", phone));
        Res wrongPhone = app.call("POST", "/v1/bookings/alias-lookup", c.token(), Json.obj("number", alias, "phone", phoneOf(other.id())));
        Res unknown = app.call("POST", "/v1/bookings/alias-lookup", c.token(), Json.obj("number", "NOPE-1", "phone", phone));
        for (Res r : List.of(theirs, wrongPhone, unknown)) {
            assertEquals(404, r.status(), r.toString());
            assertEquals(SerdeJson.write(unknown.body()).replaceAll("\"request_id\":\"[^\"]*\"", ""),
                    SerdeJson.write(r.body()).replaceAll("\"request_id\":\"[^\"]*\"", ""));
        }

        // Five tries a minute per account: the caller above used three, the sixth is refused before any lookup.
        for (int i = 0; i < 2; i++) assertEquals(200, app.call("POST", "/v1/bookings/alias-lookup", c.token(), Json.obj("number", alias, "phone", phone)).status());
        assertEquals(429, app.call("POST", "/v1/bookings/alias-lookup", c.token(), Json.obj("number", alias, "phone", phone)).status());
    }
}
