package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.count;
import static malkkeum.contract.Common.exec;
import static malkkeum.contract.Common.one;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * rust: tests/tax_invoices.rs — the 홈택스 export is idempotent, a confirmed re-export repeats exported rows only, and a
 * request waits for a checkout that is settling. Plus the customer request and the owner's issued mark.
 */
class TaxInvoicesContractTest extends PayoutSuite {
    static final String EXPORT = "/v1/admin/finance/export/tax-invoices?period=custom&from=2026-03-01&to=2026-03-31";
    static final String RE_EXPORT = "/v1/admin/finance/export/tax-invoices/re-export?period=custom&from=2026-03-01&to=2026-03-31";
    static final UUID EXPORTER = UUID.fromString("7a110000-0000-0000-0000-000000000001");

    private Target.Response send(String method, String uri) {
        String token = Common.issueAccess(EXPORTER, "staff_admin", 0);
        return raw(app, method, uri, token, Common.stepupFor(token), null);
    }

    /** Two queued (requested) invoices in March, each with a paid payment. */
    static void seedRequests() {
        exec("INSERT INTO staff (id, email, name, password_hash, role) VALUES ($1, 'exporter@test.local', 'tester', 'x', 'admin') ON CONFLICT DO NOTHING", EXPORTER);
        UUID user = one("INSERT INTO users (phone, name) VALUES ('01070000201', 'tax') RETURNING id");
        String[] companies = {"ACME-ONE", "ACME-TWO"};
        for (int i = 0; i < companies.length; i++) {
            UUID booking = one("""
                    INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount, created_at)
                    VALUES ($1, $2, 'studio', '{}'::jsonb, '11680', '2026-03-15', 10, 3, 110000, 110000, 0, '2026-03-05T10:00:00+09'::timestamptz) RETURNING id""",
                    "BKT-" + i, user);
            UUID payment = one("""
                    INSERT INTO payments (booking_id, amount, kind, status, provider, idempotency_key, created_at)
                    VALUES ($1, 110000, 'full', 'paid', 'fake', $2, '2026-03-05T10:00:00+09'::timestamptz) RETURNING id""", booking, "tax-" + i);
            UUID checkout = one("""
                    INSERT INTO checkouts (user_id, kind, booking_id, method, amount, status, expires_at, created_at)
                    VALUES ($1, 'booking', $2, 'card', 110000, 'paid', now() + interval '1 day', '2026-03-05T10:00:00+09'::timestamptz) RETURNING id""", user, booking);
            exec("""
                    INSERT INTO tax_invoice_requests (checkout_id, payment_id, business_number, company_name, email, state, created_at)
                    VALUES ($1, $2, '2208162517', $3, 'tax@example.test', 'requested', '2026-03-05T10:00:00+09'::timestamptz)""", checkout, payment, companies[i]);
        }
    }

    @Test
    void secondExportReturnsNoRows() {
        seedRequests();
        Target.Response first = send("GET", EXPORT);
        assertEquals(200, first.status(), first.text());
        assertTrue(first.text().contains("ACME-ONE") && first.text().contains("ACME-TWO"), "first export: " + first.text());
        Target.Response second = send("GET", EXPORT);
        assertEquals(200, second.status(), second.text());
        assertFalse(second.text().contains("ACME-"), "second export must be empty: " + second.text());
    }

    @Test
    void reExportRequiresConfirmAndReturnsTheSameRows() {
        seedRequests();
        assertEquals(200, send("GET", EXPORT).status());
        Target.Response body = send("POST", RE_EXPORT);
        assertEquals(400, body.status(), "without confirm: " + body.text());
        body = send("POST", RE_EXPORT + "&confirm=true");
        assertEquals(200, body.status(), body.text());
        assertTrue(body.text().contains("ACME-ONE") && body.text().contains("ACME-TWO"), "re-export: " + body.text());
        assertEquals(2, count("SELECT count(*) FROM tax_invoice_requests WHERE exported_at IS NOT NULL"), "re-export must not clear or change exported_at");
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'tax_invoice.re_export'"));
    }

    @Test
    void reExportSkipsRowsNeverExported() {
        seedRequests();
        Target.Response body = send("POST", RE_EXPORT + "&confirm=true");
        assertEquals(200, body.status(), body.text());
        assertFalse(body.text().contains("ACME-"), "re-export before any export must hand out nothing: " + body.text());
        assertEquals(0, count("SELECT count(*) FROM tax_invoice_requests WHERE exported_at IS NOT NULL"), "re-export must not mark rows exported");
    }

    static Map<String, Object> requestBody() {
        return Map.of("business_number", "1234567891", "company_name", "ACME", "representative", "홍길동", "business_type", "서비스",
                "business_item", "청소", "address", "서울시 강남구", "email", "tax@example.com");
    }

    @Test
    void requestWaitsForACheckoutThatIsSettling() throws Exception {
        String[] cust = Common.login(app, "010-7000-0301", "customer");
        UUID user = UUID.fromString(cust[1]);
        UUID checkout = one("""
                INSERT INTO checkouts (user_id, kind, method, amount, status, expires_at)
                VALUES ($1, 'booking', 'card', 110000, 'pending', now() + interval '1 day') RETURNING id""", user);
        // The settle path holds the checkout row and marks it paid; the request must wait and then refuse.
        try (Connection settling = newConnection()) {
            settling.setAutoCommit(false);
            try (PreparedStatement lock = settling.prepareStatement("SELECT id FROM checkouts WHERE id = ? FOR UPDATE");
                    PreparedStatement paid = settling.prepareStatement("UPDATE checkouts SET status = 'paid' WHERE id = ?")) {
                lock.setObject(1, checkout);
                lock.execute();
                paid.setObject(1, checkout);
                paid.execute();
                CompletableFuture<Common.Res> put = CompletableFuture.supplyAsync(() ->
                        call(app, "PUT", "/v1/checkouts/" + checkout + "/tax-invoice", cust[0], requestBody()));
                Thread.sleep(300);
                settling.commit();
                Common.Res body = put.get();
                assertEquals("409 checkout_not_open", body.status() + " " + body.code(), body.toString());
            }
        }
        assertEquals(0, count("SELECT count(*) FROM tax_invoice_requests WHERE checkout_id = $1", checkout), "no request is left pending on a paid checkout");
    }

    @Test
    void customerRequestReplacesThePendingOneAndValidates() {
        String[] cust = Common.login(app, "010-7000-0302", "customer");
        UUID user = UUID.fromString(cust[1]);
        UUID checkout = one("""
                INSERT INTO checkouts (user_id, kind, method, amount, status, expires_at)
                VALUES ($1, 'booking', 'card', 110000, 'pending', now() + interval '1 day') RETURNING id""", user);
        String uri = "/v1/checkouts/" + checkout + "/tax-invoice";
        Common.Res first = call(app, "PUT", uri, cust[0], requestBody());
        assertEquals(200, first.status(), first.toString());
        assertEquals("pending", first.str("state"));
        assertEquals("1234567891", first.str("business_number"));
        Common.Res second = call(app, "PUT", uri, cust[0], requestBody());
        assertEquals(200, second.status());
        assertEquals(1, count("SELECT count(*) FROM tax_invoice_requests WHERE checkout_id = $1", checkout), "replaced, not added");
        Map<String, Object> bad = new java.util.HashMap<>(requestBody());
        bad.put("email", "no-at");
        assertEquals("400 email", call(app, "PUT", uri, cust[0], bad).status() + " " + call(app, "PUT", uri, cust[0], bad).code());
        bad.put("email", "tax@example.com");
        bad.put("company_name", "  ");
        assertEquals("400 company_name", call(app, "PUT", uri, cust[0], bad).status() + " " + call(app, "PUT", uri, cust[0], bad).code());
        bad.put("company_name", "가".repeat(101));
        assertEquals("400 text_too_long", call(app, "PUT", uri, cust[0], bad).status() + " " + call(app, "PUT", uri, cust[0], bad).code());
        bad.put("company_name", "ACME");
        bad.put("business_number", "1234567890");
        assertEquals(422, call(app, "PUT", uri, cust[0], bad).status(), "check digit (a domain error, 422 as in Rust)");
        String[] other = Common.login(app, "010-7000-0303", "customer");
        assertEquals(404, call(app, "PUT", uri, other[0], requestBody()).status(), "another customer's checkout");
        exec("UPDATE checkouts SET status = 'paid' WHERE id = $1", checkout);
        assertEquals("409 checkout_not_open", call(app, "PUT", uri, cust[0], requestBody()).status() + " " + call(app, "PUT", uri, cust[0], requestBody()).code());
    }

    @Test
    void ownerMarksAQueuedRequestIssuedOnce() {
        seedRequests();
        String token = adminToken();
        Common.Res list = call(app, "GET", "/v1/admin/finance/tax-invoices?period=custom&from=2026-03-01&to=2026-03-31", token, null);
        assertEquals(200, list.status(), list.toString());
        assertEquals(2, list.body().size());
        String id = list.body().get(0).get("id").asString();
        String uri = "/v1/admin/finance/tax-invoices/" + id + "/issued";
        assertEquals("400 approval_number", call(app, "POST", uri, token, Map.of("approval_number", "bad number!", "issued_on", "2026-03-20")).status() + " "
                + call(app, "POST", uri, token, Map.of("approval_number", "bad number!", "issued_on", "2026-03-20")).code());
        Common.Res done = call(app, "POST", uri, token, Map.of("approval_number", " 20260320-41000000-1234 ", "issued_on", "2026-03-20"));
        assertEquals(200, done.status(), done.toString());
        assertEquals("issued", done.str("state"));
        assertEquals("20260320-41000000-1234", done.str("approval_number"));
        assertEquals("2026-03-20", done.str("issued_on"));
        assertEquals("409 not_requested", call(app, "POST", uri, token, Map.of("approval_number", "X", "issued_on", "2026-03-20")).status() + " "
                + call(app, "POST", uri, token, Map.of("approval_number", "X", "issued_on", "2026-03-20")).code());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'tax_invoice.issued'"));
    }
}
