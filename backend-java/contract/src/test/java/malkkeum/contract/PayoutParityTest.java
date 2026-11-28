package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static malkkeum.contract.Common.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Money routes on one seeded database: the same request to the server under test and to CONTRACT_REFERENCE_URL gives
 * the same status, contract headers and body bytes (JSON key order, CSV bytes and BOM included). Also the routes the
 * Uzipsa edition does not have (cash receipts, the PortOne hook) are 404 on both, and the dev-mode Toss payout hook.
 */
class PayoutParityTest extends PayoutSuite {
    private static final List<String> HEADERS = List.of("content-type", "content-length", "cache-control", "content-disposition", "x-next-cursor", "allow");

    private static Map<String, List<String>> headers(Target.Response r) {
        Map<String, List<String>> out = new TreeMap<>();
        for (String h : HEADERS) if (r.headers().containsKey(h)) out.put(h, r.headers().get(h));
        return out;
    }

    private static String body(Target.Response r) {
        String id = r.header("x-request-id");
        return id == null ? r.text() : r.text().replace(id, "<request-id>");
    }

    private static void same(String what, Target.Response a, Target.Response b) {
        assertEquals(b.status(), a.status(), what + " status: " + a.text() + " vs " + b.text());
        Map<String, List<String>> ha = headers(a);
        Map<String, List<String>> hb = headers(b);
        if (Target.knownConnectionClose(a, b)) {
            ha.remove("connection");
            hb.remove("connection");
        }
        assertEquals(hb, ha, what + " headers");
        assertEquals(body(b), body(a), what + " body");
    }

    @Test
    void readsAndExportsAnswerByteForByteAlike() {
        Target ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
        UUID pro = FinanceContractTest.seedMarch();
        UUID[] payoutSeed = PayoutsContractTest.seed("01072000001", "01072000101");
        TaxInvoicesContractTest.seedRequests();
        exec("UPDATE pros SET tax_type = 'freelancer' WHERE id = $1", payoutSeed[1]);
        String token = adminToken();
        Common.Res run = call(app, "POST", "/v1/admin/settlements/run-payouts", token, Map.of("date", PayoutsContractTest.DATE));
        assertEquals(200, run.status(), run.toString());
        String payout = run.body().get(0).get("id").asString();
        String proToken = Common.issueAccess(pro, "pro", 0);
        String consultant = Common.issueAccess(UUID.randomUUID(), "staff_consultant", 0);
        String period = "period=custom&from=2026-03-01&to=2026-03-31";
        List<String> reads = new ArrayList<>(List.of("/v1/admin/finance/summary?" + period, "/v1/admin/finance/summary", "/v1/admin/finance/summary?period=week&anchor=2026-03-10",
                "/v1/admin/finance/summary?period=custom&from=2026-03-01", "/v1/admin/finance/summary?period=year", "/v1/admin/finance/summary?anchor=2026-3-x",
                "/v1/admin/finance/summary?period=custom&from=2026-03-31&to=2026-03-01", "/v1/admin/finance/series", "/v1/admin/finance/series?grain=day&days=3",
                "/v1/admin/finance/series?grain=day&days=400", "/v1/admin/finance/series?grain=week", "/v1/admin/finance/series?grain=month",
                "/v1/admin/finance/series?grain=year", "/v1/admin/finance/series?days=-1", "/v1/admin/finance/partners?" + period, "/v1/admin/finance/services?" + period,
                "/v1/admin/finance/tax-invoices?" + period, "/v1/admin/settlements", "/v1/admin/settlements?state=pending", "/v1/admin/settlements/payouts",
                "/v1/admin/settlements/payouts?limit=1", "/v1/admin/settlements/payouts?state=requested", "/v1/admin/settlements/payouts?limit=0",
                "/v1/admin/settlements/payouts?cursor=bad", "/v1/admin/settlements/payouts/" + payout + "/account",
                "/v1/admin/settlements/payouts/" + UUID.randomUUID() + "/account", "/v1/admin/finance/export/ledger?" + period,
                "/v1/admin/finance/export/settlements?" + period, "/v1/admin/finance/export/monthly?" + period, "/v1/admin/finance/export/vat?year=2026&quarter=1",
                "/v1/admin/finance/export/vat?year=2026&quarter=5", "/v1/admin/finance/export/vat?year=2026", "/v1/admin/finance/export/withholding?" + period,
                "/v1/admin/finance/export/payroll?" + period, "/v1/admin/finance/export/withholding?period=month&anchor=2026-03-01"));
        for (String uri : reads) same("GET " + uri, rawStaff(app, "GET", uri, token), rawStaff(ref, "GET", uri, token));
        // Cursor pages: the cursor one server hands out pages the other the same way.
        String cursor = rawStaff(ref, "GET", "/v1/admin/settlements/payouts?limit=1", token).header("x-next-cursor");
        if (cursor != null) {
            String uri = "/v1/admin/settlements/payouts?limit=1&cursor=" + cursor;
            same("GET " + uri, rawStaff(app, "GET", uri, token), rawStaff(ref, "GET", uri, token));
        }
        for (String uri : List.of("/v1/partner/earnings", "/v1/partner/earnings?grain=month", "/v1/partner/earnings?grain=day")) {
            same("GET " + uri, raw(app, "GET", uri, proToken, null, null), raw(ref, "GET", uri, proToken, null, null));
        }
        for (String uri : List.of("/v1/admin/finance/summary", "/v1/admin/finance/export/ledger?" + period, "/v1/admin/settlements/payouts")) {
            same("consultant " + uri, raw(app, "GET", uri, consultant, null, null), raw(ref, "GET", uri, consultant, null, null));
            same("no step-up " + uri, raw(app, "GET", uri, token, null, null), raw(ref, "GET", uri, token, null, null));
            same("anonymous " + uri, raw(app, "GET", uri, null, null, null), raw(ref, "GET", uri, null, null, null));
        }
    }

    @Test
    void refusalsAnswerAlike() {
        Target ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
        PayoutsContractTest.seed("01072000001", "01072000101");
        String token = adminToken();
        String stepup = Common.stepupFor(token);
        String id = UUID.randomUUID().toString();
        String[][] cases = {
            {"POST", "/v1/admin/settlements/run-payouts", "{\"date\":\"2999-01-01\"}"},
            {"POST", "/v1/admin/settlements/run-payouts", "{\"date\":\"2026-03-12\",\"x\":1}"},
            {"POST", "/v1/admin/settlements/run-payouts", "{\"date\":\"12-03-2026\"}"},
            {"POST", "/v1/admin/settlements/run-payouts", "{"},
            {"POST", "/v1/admin/settlements/payouts/" + id + "/confirm", "{}"},
            {"POST", "/v1/admin/settlements/payouts/" + id + "/explode", "{}"},
            {"POST", "/v1/admin/settlements/payouts/" + id + "/fail", "{\"reason\":\" \"}"},
            {"POST", "/v1/admin/settlements/payouts/not-a-uuid/confirm", "{}"},
            {"POST", "/v1/admin/settlements/payouts/" + id + "/account", "{}"},
            {"GET", "/v1/admin/settlements/payouts/" + id + "/send", null},
            {"POST", "/v1/admin/settlements/payouts/" + id + "/not-sent", "{}"},
            {"POST", "/v1/admin/settlements/partners/" + id + "/tax-type", "{\"tax_type\":\"other\"}"},
            {"POST", "/v1/admin/settlements/partners/" + id + "/tax-type", "{\"tax_type\":\"business\"}"},
            {"POST", "/v1/admin/settlements/toss-sellers/" + id, "{\"business_type\":\"individual\",\"email\":\"a@b\",\"phone\":\"01012345678\"}"},
            {"POST", "/v1/admin/settlements/" + id + "/hold", "{\"hold\":true}"},
            {"POST", "/v1/admin/finance/export/tax-invoices/re-export?period=custom&from=2026-03-01&to=2026-03-31", null},
            {"POST", "/v1/admin/finance/tax-invoices/" + id + "/issued", "{\"approval_number\":\"A-1\",\"issued_on\":\"2026-03-20\"}"},
            {"PUT", "/v1/checkouts/" + id + "/tax-invoice", "{}"},
            {"GET", "/v1/receipt-options", null},
            {"PUT", "/v1/checkouts/" + id + "/cash-receipt", "{}"},
            {"GET", "/v1/admin/finance/cash-receipts", null},
            {"POST", "/v1/admin/finance/cash-receipts/" + id + "/reissue", "{}"},
            {"GET", "/v1/admin/finance/export/cash-receipts", null},
            {"POST", "/v1/webhooks/portone", "{\"type\":\"Transaction.Paid\"}"},
            {"GET", "/v1/webhooks/toss", null},
        };
        for (String[] c : cases) {
            same(c[0] + " " + c[1], raw(app, c[0], c[1], token, stepup, c[2]), raw(ref, c[0], c[1], token, stepup, c[2]));
        }
    }

    @Test
    void cashReceiptAndPortOneRoutesAreGone() {
        String token = adminToken();
        String id = UUID.randomUUID().toString();
        for (String[] c : new String[][] {{"GET", "/v1/receipt-options"}, {"PUT", "/v1/checkouts/" + id + "/cash-receipt"},
            {"GET", "/v1/admin/finance/cash-receipts"}, {"POST", "/v1/admin/finance/cash-receipts/" + id + "/reissue"}, {"POST", "/v1/webhooks/portone"}}) {
            assertEquals(404, raw(app, c[0], c[1], token, Common.stepupFor(token), c[0].equals("GET") ? null : "{}").status(), c[1]);
        }
    }

    @Test
    void devModeTossPayoutHookIgnoresTheBody() {
        Target.Response r = app.send("POST", "/v1/webhooks/toss", "not even json", "content-type", "application/json");
        assertEquals(200, r.status(), r.text());
        assertTrue(r.body().length == 0, "empty body");
    }
}
