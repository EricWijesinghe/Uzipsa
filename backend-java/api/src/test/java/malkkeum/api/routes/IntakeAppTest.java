package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import malkkeum.api.security.Codec;
import malkkeum.api.security.Crypto;
import malkkeum.api.security.Features;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M2.2 intake link end to end on a scratch database: off by default, staff issue a link that only its hash opens, the
 * public page reads and saves the booking with no account, the door code is stored sealed, the contract consent is
 * snapshotted, and the gate closes at team assignment, expiry, replacement and revocation.
 */
class IntakeAppTest {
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
            Features.set(app.db, Features.INTAKE_LINK, false);
            app.close();
        }
    }

    @BeforeEach
    void on() {
        Features.set(app.db, Features.INTAKE_LINK, true);
        app.db.sql("UPDATE contracts SET active = false").update();
    }

    private static LocalDate today() { return LocalDate.now(SEOUL); }

    private static UUID booking(UUID user, int status, LocalDate visit) {
        return Sql.on(app.db, """
                INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, visit_notes, stage)
                VALUES ($1, $2, $3, '{"road_address":"서울 강남구","detail":"","kind":"apt"}'::jsonb, '11680', $4, 10, $5, 300000,
                        '{"other":"old"}'::jsonb, 'deposit_confirmed') RETURNING id""",
                "IN" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L), user, MoneyApp.SERVICE, visit, (short) status)
                .query(UUID.class).single();
    }

    /** Issues a link as a consultant and returns its token (the part after #). */
    private static String issue(UUID booking) throws Exception {
        Res r = app.call("POST", "/v1/admin/bookings/" + booking + "/intake-link", app.staffToken("consultant"), null);
        assertEquals(200, r.status(), r.toString());
        String url = (String) r.at("url");
        assertTrue(url.startsWith(app.cfg.publicBaseUrl().replaceAll("/$", "") + "/intake#"), url);
        return url.substring(url.indexOf('#') + 1);
    }

    private static Res view(String token) throws Exception { return app.call("POST", "/v1/public/intake", null, Json.obj("token", token)); }

    private static Map<String, Object> form(String token) {
        Map<String, Object> f = new HashMap<>(Json.obj("token", token, "road_address", "서울특별시 강남구 테헤란로 152", "detail", "101동 1203호",
                "zip_code", "06236", "district_code", "11650", "legal_dong_code", "1168010100", "area_pyeong", 33.25, "house_state", "occupied",
                "time_slot", "afternoon", "preferred_date", today().plusDays(2).toString(), "depositor_name", "김지은", "parking", "지하 2층",
                "request", "", "entry_code", "1234#", "pipa_version", Intake.PIPA_VERSION, "pipa_agreed", true));
        return f;
    }

    private static Res submit(Map<String, Object> f) throws Exception { return app.call("POST", "/v1/public/intake/submit", null, f); }

    private static Object col(UUID id, String sql) { return Sql.on(app.db, "SELECT " + sql + " FROM bookings WHERE id = $1", id).query((rs, n) -> rs.getObject(1)).list().get(0); }

    @Test
    void everyRouteIsClosedWhileTheSwitchIsOff() throws Exception {
        UUID id = booking(app.customer().id(), 1, today().plusDays(3));
        String token = issue(id);
        Features.set(app.db, Features.INTAKE_LINK, false);
        assertEquals(404, view(token).status());
        assertEquals(404, submit(form(token)).status());
        assertEquals(404, app.call("POST", "/v1/public/intake/address-search", null, Json.obj("token", token, "q", "테헤란로")).status());
        assertEquals(404, app.call("POST", "/v1/admin/bookings/" + id + "/intake-link", app.staffToken("admin"), null).status());
        assertEquals(404, app.call("DELETE", "/v1/admin/bookings/" + id + "/intake-link", app.staffToken("admin"), null).status());
        Res staff = app.call("GET", "/v1/admin/bookings/" + id + "/intake", app.staffToken("consultant"), null);
        assertEquals(false, staff.at("enabled"), staff.toString());
        assertEquals(false, app.call("GET", "/v1/admin/intake", app.staffToken("consultant"), null).at("enabled"));
    }

    @Test
    void theLinkOpensItsBookingByHashAndTheSubmitLandsInTheBooking() throws Exception {
        MoneyApp.Customer c = app.customer();
        UUID id = booking(c.id(), 1, today().plusDays(3));
        String token = issue(id);
        assertEquals(Codec.sha256Hex(Codec.utf8(token)), col(id, "intake_token_hash"), "only the hash is kept");
        assertEquals(404, view("B".repeat(43)).status(), "an unknown token");
        assertEquals(404, view("short").status(), "a malformed token never reaches the database");

        Res v = view(token);
        assertEquals(200, v.status(), v.toString());
        assertEquals(true, v.at("editable"));
        assertEquals("서울 강남구", v.at("address", "road_address"));
        assertEquals("old", v.at("request"));
        assertNull(v.at("contract"));

        Res saved = submit(form(token));
        assertEquals(200, saved.status(), saved.toString());
        assertEquals(true, saved.at("entry_code_set"));
        assertFalse(SerdeJson.write(saved.body()).contains("1234#"), "the door code never comes back");
        Object address = SerdeJson.parse((String) col(id, "address::text"));
        assertEquals("서울특별시 강남구 테헤란로 152", Json.str(address, "road_address"));
        assertEquals("101동 1203호", Json.str(address, "detail"));
        assertEquals("06236", Json.str(address, "zip_code"));
        assertEquals("apt", Json.str(address, "kind"), "other address fields stay");
        assertEquals("11680", col(id, "district_code"), "the booking's district stays; the juso one is kept apart");
        Object answers = SerdeJson.parse((String) col(id, "intake_answers::text"));
        assertEquals("11650", Json.str(answers, "juso_district_code"));
        assertEquals(today().plusDays(2).toString(), Json.str(answers, "preferred_date"));
        assertEquals("33.3", col(id, "area_pyeong_customer::text"));
        assertEquals("occupied", col(id, "house_state"));
        assertEquals("afternoon", col(id, "time_slot"));
        assertEquals("김지은", col(id, "depositor_name"));
        assertEquals("1168010100", col(id, "legal_dong_code"));
        assertEquals(Map.of("parking", "지하 2층"), SerdeJson.parse((String) col(id, "visit_notes::text")), "blank request clears the old note");
        String enc = (String) col(id, "access_code_enc");
        assertEquals(Optional.of("1234#"), Crypto.decrypt(app.cfg.dataKey(), Crypto.Aad.ACCESS_CODE, enc));
        assertEquals("intake_done", col(id, "stage"));
        assertNotNull(col(id, "intake_submitted_at"));
        assertEquals(Intake.PIPA_VERSION, Json.str(SerdeJson.parse((String) col(id, "contract_snapshot::text")), "pipa_version"));
        assertEquals(1L, app.count("""
                SELECT count(*) FROM booking_events WHERE booking_id = $1 AND kind = 'stage' AND from_value = 'deposit_confirmed'
                   AND to_value = 'intake_done' AND actor_role = 'customer' AND actor_id = $2""", id, c.id()));

        // A second submit before the gate closes replaces the first; absent door code keeps it, no second stage event.
        Map<String, Object> again = form(token);
        again.remove("entry_code");
        again.put("time_slot", "any");
        assertEquals(200, submit(again).status());
        assertEquals("any", col(id, "time_slot"));
        assertEquals(enc, col(id, "access_code_enc"));
        assertEquals(1L, app.count("SELECT count(*) FROM booking_events WHERE booking_id = $1 AND kind = 'stage'", id));

        // A road typed in by hand (no juso codes) drops the old zip and legal-dong code and is flagged for the office.
        Map<String, Object> typed = form(token);
        typed.put("road_address", "서울특별시 강남구 논현로 1");
        typed.remove("zip_code");
        typed.remove("district_code");
        typed.remove("legal_dong_code");
        assertEquals(200, submit(typed).status());
        assertNull(Json.str(SerdeJson.parse((String) col(id, "address::text")), "zip_code"));
        assertNull(col(id, "legal_dong_code"));
        assertEquals(true, Json.at(SerdeJson.parse((String) col(id, "intake_answers::text")), "address_unverified"));
        assertEquals(200, submit(form(token)).status(), "a juso pick verifies it again");
        assertNull(Json.at(SerdeJson.parse((String) col(id, "intake_answers::text")), "address_unverified"));

        Res staff = app.call("GET", "/v1/admin/bookings/" + id + "/intake", app.staffToken("consultant"), null);
        assertEquals(200, staff.status(), staff.toString());
        assertEquals("김지은", staff.at("depositor_name"));
        assertEquals(true, staff.at("link_active"));
        assertEquals(true, staff.at("entry_code_set"));
        assertFalse(SerdeJson.write(staff.body()).contains("1234#"));
        assertTrue(app.count("SELECT count(*) FROM audit_log WHERE action = 'customer.pii_view' AND target = $1 AND data->>'via' = 'intake'", id.toString()) >= 1);
        @SuppressWarnings("unchecked")
        List<Object> items = (List<Object>) app.call("GET", "/v1/admin/intake?state=submitted", app.staffToken("consultant"), null).at("items");
        assertTrue(items.stream().anyMatch(i -> id.toString().equals(Json.str(i, "id"))));
        assertEquals(400, app.call("GET", "/v1/admin/intake?state=all", app.staffToken("consultant"), null).status());
        assertEquals(403, app.call("GET", "/v1/admin/bookings/" + id + "/intake", c.token(), null).status(), "the customer's own token is not staff");
        String export = SerdeJson.write(app.call("GET", "/v1/me/export", c.token(), null).body());
        assertTrue(export.contains("\"intake_answers\"") && export.contains("\"contract_snapshot\"") && export.contains("김지은"),
                "the 열람 export carries the intake record: " + export);
    }

    @Test
    void theContractShownMustBeAgreedAndIsSnapshotted() throws Exception {
        long contract = Sql.on(app.db, "INSERT INTO contracts (title) VALUES ('표준 청소 계약서') RETURNING id").query(Long.class).single();
        UUID id = booking(app.customer().id(), 0, today().plusDays(5));
        String token = issue(id);
        assertEquals(contract, ((Number) view(token).at("contract", "id")).longValue());
        assertEquals("contract_changed", submit(form(token)).code(), "a page that showed no contract reloads");
        Map<String, Object> f = form(token);
        f.put("contract_id", contract);
        assertEquals("contract_consent_required", submit(f).code());
        f.put("contract_agreed", true);
        assertEquals(200, submit(f).status());
        assertEquals(contract, ((Number) col(id, "contract_id")).longValue());
        assertNotNull(col(id, "contract_agreed_at"));
        Object snap = SerdeJson.parse((String) col(id, "contract_snapshot::text"));
        assertEquals("표준 청소 계약서", Json.str(snap, "contract", "title"));
        assertNotNull(Json.str(snap, "contract_agreed_at"));
    }

    @Test
    void theGateClosesAtTeamAssignmentExpiryReplacementAndRevocation() throws Exception {
        UUID id = booking(app.customer().id(), 1, today().plusDays(3));
        String token = issue(id);
        Sql.on(app.db, "UPDATE bookings SET status = 2 WHERE id = $1", id).update();
        Res closed = view(token);
        assertEquals(false, closed.at("editable"));
        assertNull(closed.at("address"), "no personal details once the visit is confirmed");
        assertEquals("intake_closed", submit(form(token)).code());
        assertEquals("intake_closed", app.call("POST", "/v1/public/intake/address-search", null, Json.obj("token", token, "q", "테헤란로")).code());
        assertEquals("intake_closed", app.call("POST", "/v1/admin/bookings/" + id + "/intake-link", app.staffToken("admin"), null).code());

        Sql.on(app.db, "UPDATE bookings SET status = 1, intake_expires_at = now() - interval '1 minute' WHERE id = $1", id).update();
        assertEquals("intake_expired", view(token).code());
        assertEquals("intake_expired", submit(form(token)).code());

        String fresh = issue(id);
        assertEquals(404, view(token).status(), "a new link replaces the old one");
        assertEquals(200, view(fresh).status());
        // Search passes the gate and reaches the provider check (no juso key in tests).
        assertEquals("provider_not_configured", app.call("POST", "/v1/public/intake/address-search", null, Json.obj("token", fresh, "q", "테헤란로")).code());
        assertEquals(204, app.call("DELETE", "/v1/admin/bookings/" + id + "/intake-link", app.staffToken("consultant"), null).status());
        assertEquals(404, view(fresh).status());
        assertEquals(1L, app.count("SELECT count(*) FROM audit_log WHERE action = 'intake.link_revoked' AND target = $1", id.toString()));

        UUID past = booking(app.customer().id(), 1, today().minusDays(1));
        assertEquals("intake_closed", app.call("POST", "/v1/admin/bookings/" + past + "/intake-link", app.staffToken("admin"), null).code());
    }
}
