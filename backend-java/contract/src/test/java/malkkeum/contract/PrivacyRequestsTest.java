package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/privacy_requests.rs — lookup by phone, export of one customer's rows (JSON and CSV), deletion by an admin
 * with the phone typed back, and the outcome log. The in-process concurrent delete_account case is covered here by
 * two concurrent HTTP deletions.
 */
class PrivacyRequestsTest extends ConsoleSuite {
    static String staff(String email, String role) {
        UUID id = Common.one("INSERT INTO staff (email, name, password_hash, role) VALUES ($1, '처리 직원', 'x', $2) RETURNING id", email, role);
        return Common.issueAccess(id, role.equals("admin") ? "staff_admin" : "staff_consultant", 0);
    }

    @Test
    void lookupFindsTheLiveCustomerByPhoneAndRejectsABadNumber() {
        Customer c = customer("010-8200-0001");
        String admin = staff("lookup@test.local", "admin");
        Common.Res found = call(app, "GET", "/v1/admin/privacy/customers?phone=010-8200-0001", admin, null);
        assertEquals(200, found.status(), found.toString());
        assertEquals(c.user().toString(), found.body().get(0).get("id").asString());
        assertEquals(400, call(app, "GET", "/v1/admin/privacy/customers?phone=12", admin, null).status());
        assertEquals(403, call(app, "GET", "/v1/admin/privacy/customers?phone=010-8200-0001", c.token(), null).status(), "customers cannot use staff lookup");
    }

    @Test
    void exportHoldsOnlyTheRequestedCustomersRowsInJsonAndCsv() {
        Customer first = customer("010-8200-0002");
        Customer second = customer("010-8200-0003");
        String admin = staff("export@test.local", "admin");
        Common.Res doc = call(app, "GET", "/v1/admin/privacy/customers/" + first.user() + "/export", admin, null);
        assertEquals(200, doc.status(), doc.toString());
        assertEquals("01082000002", doc.body().get("profile").get("phone").asString());
        assertEquals(1, doc.body().get("addresses").size());
        assertFalse(doc.body().toString().contains(second.user().toString()), "other customers never appear");
        assertFalse(doc.body().toString().contains("sealed-"), "billing keys never leave the server");
        Target.Response csv = app.get("/v1/admin/privacy/customers/" + first.user() + "/export?format=csv", "authorization", "Bearer " + admin,
                "x-step-up", Common.stepupFor(admin));
        assertEquals(200, csv.status(), csv.text());
        assertTrue(csv.header("content-type").startsWith("text/csv"), csv.header("content-type"));
        assertTrue(csv.text().startsWith("﻿") && csv.text().contains("section,detail"), "BOM and header row");
        assertTrue(csv.text().contains("profile,") && csv.text().contains("addresses,"), "sections present");
        assertFalse(csv.text().contains(second.user().toString()));
        assertEquals("no-store", csv.header("cache-control"));
        assertEquals(400, call(app, "GET", "/v1/admin/privacy/customers/" + first.user() + "/export?format=xml", admin, null).status());
    }

    @Test
    void onlyAnAdminDeletesAndThePhoneMustBeTypedBack() {
        Customer c = customer("010-8200-0004");
        String consultant = staff("scope@test.local", "consultant");
        String admin = staff("boss@test.local", "admin");
        String path = "/v1/admin/privacy/customers/" + c.user() + "/delete";
        assertEquals(403, call(app, "POST", path, consultant, Map.of("phone", "01082000004")).status(), "consultant scope");
        assertEquals(400, call(app, "POST", path, admin, Map.of("phone", "01082000099")).status(), "wrong phone refused");
        assertEquals(1, Common.count("SELECT count(*) FROM users WHERE id = $1 AND deleted_at IS NULL", c.user()), "nothing deleted on a mismatch");
        Common.Res r = call(app, "POST", path, admin, Map.of("phone", "010-8200-0004"));
        assertEquals(200, r.status(), r.toString());
        String phone = Common.one("SELECT phone FROM users WHERE id = $1", c.user());
        assertTrue(phone.startsWith("deleted:"), "contact data removed");
        assertEquals(404, call(app, "POST", path, admin, Map.of("phone", "010-8200-0004")).status(), "a deleted customer is not deleted twice");
        assertEquals(1, Common.count("SELECT count(*) FROM audit_log WHERE action = 'customer.delete' AND target = $1", c.user().toString()));
    }

    @Test
    void eachRequestIsRecordedAndListedWithoutPersonalDetails() {
        Customer c = customer("010-8200-0005");
        String admin = staff("log@test.local", "admin");
        assertEquals(200, call(app, "GET", "/v1/admin/privacy/customers/" + c.user() + "/export", admin, null).status());
        assertEquals(200, call(app, "POST", "/v1/admin/privacy/customers/" + c.user() + "/delete", admin, Map.of("phone", "01082000005")).status());
        Common.Res list = call(app, "GET", "/v1/admin/privacy/requests", admin, null);
        assertEquals(200, list.status(), list.toString());
        assertEquals(2, list.body().size());
        assertEquals("delete", list.body().get(0).get("kind").asString());
        assertEquals("export", list.body().get(1).get("kind").asString());
        for (JsonNode r : list.body()) {
            assertEquals("done", r.get("status").asString());
            assertEquals("처리 직원", r.get("staff_name").asString());
        }
        assertFalse(list.body().toString().contains("01082000005"), "no phone number in the request log");
    }

    @Test
    void twoConcurrentDeletionsLeaveTheAccountAnonymisedOnce() throws Exception {
        Customer c = customer("010-8200-0006");
        String admin = staff("twice@test.local", "admin");
        String path = "/v1/admin/privacy/customers/" + c.user() + "/delete";
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var a = pool.submit(() -> call(app, "POST", path, admin, Map.of("phone", "010-8200-0006")).status());
        var b = pool.submit(() -> call(app, "POST", path, admin, Map.of("phone", "010-8200-0006")).status());
        int sa = a.get();
        int sb = b.get();
        pool.shutdown();
        assertTrue((sa == 200 || sa == 404) && (sb == 200 || sb == 404) && (sa == 200 || sb == 200), sa + " " + sb);
        assertEquals("deleted:" + c.user(), Common.one("SELECT phone FROM users WHERE id = $1", c.user()), "anonymised exactly as a single deletion would");
    }
}
