package malkkeum.contract;

import static malkkeum.contract.PartnerWorld.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * Differential check of the partner, partner jobs, site, member, growth, review-report and tip routes: one scripted
 * session (reads, every validation branch, then the writes) runs against the reference on a fresh seed of
 * {@link PartnerWorld}, then against the server under test on an identical seed. Each answer must match (status,
 * content type, allow, next cursor and body, with server-made timestamps and new ids normalised), and so must the rows
 * the session leaves behind in the tables these routes write.
 */
class PartnerParityTest {
    private static final Pattern TS = Pattern.compile("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(\\.\\d+)?(Z|[+-]\\d\\d:\\d\\d)");
    private static final Pattern UUID_RE = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final String JSON = "application/json";
    private static final String NL = System.lineSeparator();
    private final Target app = Target.underTest();
    private Target ref;

    record Step(String token, String method, String path, String body) {
        @Override public String toString() { return method + " " + path + (body == null ? "" : " " + body); }
    }

    @BeforeEach
    void needsTwoServers() {
        assumeTrue(Common.enabled(), "CONTRACT_DATABASE_URL and CONTRACT_JWT_SECRET not set");
        ref = Target.reference().orElse(null);
        assumeTrue(ref != null, "CONTRACT_REFERENCE_URL not set");
    }

    private static Step s(String token, String method, String path, String body) { return new Step(token, method, path, body); }

    private static Step get(String token, String path) { return s(token, "GET", path, null); }

    /** The scripted session. Order matters: reads and refusals first, then writes that later steps see. */
    static List<Step> session() {
        String pro = token(P1, "pro");
        String noPhone = token(P2, "pro");
        String paused = token(P3, "pro");
        String member = token(M1, "member");
        String pending = token(M2, "member");
        String c1 = token(U1, "customer");
        String c2 = token(U2, "customer");
        String c3 = token(U3, "customer");
        String admin = token(ADMIN, "staff_admin");
        String consultant = token(CONSULTANT, "staff_consultant");
        LocalDate today = today();
        String photo = "\"/files/" + PHOTO + "\"";
        String photoM = "\"/files/" + PHOTO_M + "\"";
        String report = "{\"before_photos\":[" + photo + "],\"after_photos\":[" + photo + "],\"checklist\":[true,true,true,true]}";
        List<Step> l = new ArrayList<>();
        // ---- guards
        for (String p : List.of("/v1/partner/me", "/v1/partner/jobs?kind=direct", "/v1/partner/quality", "/v1/member/me", "/v1/admin/growth",
                "/v1/me/referral", "/v1/admin/reviews", "/v1/admin/reviews/reports")) {
            l.add(get(null, p));
            l.add(get(c1, p));
        }
        l.add(get(member, "/v1/partner/me"));
        l.add(get(pro, "/v1/member/me"));
        l.add(s(consultant, "PUT", "/v1/admin/growth/welcome", "{\"enabled\":true,\"kind\":\"amount\",\"value\":3000}"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/reports", "{\"hidden\":true}"));
        l.add(get(admin, "/v1/admin/reviews/" + B_DONE));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_OPEN, null));
        // ---- partner reads
        for (String p : List.of("/v1/partner/me", "/v1/partner/prefs", "/v1/partner/team", "/v1/partner/payout-account", "/v1/partner/settlements",
                "/v1/partner/settlements?limit=1", "/v1/partner/settlements?limit=0", "/v1/partner/settlements?limit=x", "/v1/partner/settlements?cursor=bad",
                "/v1/partner/reviews", "/v1/partner/reviews?limit=1", "/v1/partner/quality", "/v1/partner/threads", "/v1/partner/export",
                "/v1/partner/quotes", "/v1/partner/jobs?kind=direct", "/v1/partner/jobs?kind=quote", "/v1/partner/jobs?kind=bad", "/v1/partner/jobs",
                "/v1/partner/jobs?kind=direct&include_closed=true&sort=visit", "/v1/partner/jobs?kind=direct&sort=amount",
                "/v1/partner/jobs?kind=quote&include_closed=yes", "/v1/partner/jobs?kind=direct&kind=quote",
                "/v1/partner/jobs/" + B_OPEN, "/v1/partner/jobs/" + B_COUNTS, "/v1/partner/jobs/" + B_TODAY, "/v1/partner/jobs/" + B_P3,
                "/v1/partner/jobs/" + B_DONE, "/v1/partner/jobs/not-a-uuid", "/v1/partner/jobs/" + id(999),
                "/v1/partner/schedule?from=" + today.minusDays(3) + "&to=" + today.plusDays(10), "/v1/partner/schedule?from=" + today + "&to=" + today.plusDays(63),
                "/v1/partner/schedule?from=2026-13-01&to=2026-12-01", "/v1/partner/schedule?from=" + today,
                "/v1/partner/jobs/" + B_TODAY + "/entry-code", "/v1/partner/jobs/" + B_FUTURE + "/entry-code", "/v1/partner/jobs/" + B_P3 + "/entry-code")) {
            l.add(get(pro, p));
        }
        l.add(get(paused, "/v1/partner/quality"));
        l.add(get(noPhone, "/v1/partner/me"));
        // ---- member reads
        for (String p : List.of("/v1/member/me", "/v1/member/jobs?from=" + today + "&to=" + today.plusDays(5), "/v1/member/jobs?from=" + today,
                "/v1/member/jobs/" + B_TODAY, "/v1/member/jobs/" + B_TODAY2, "/v1/member/jobs/" + id(999))) {
            l.add(get(member, p));
            l.add(get(pending, p));
        }
        // ---- profile, prefs, team, account
        l.add(s(pro, "PATCH", "/v1/partner/me", "{\"name\":\"최새이름\",\"locale\":\"en\"}"));
        l.add(s(pro, "PATCH", "/v1/partner/me", "{\"name\":\"" + "가".repeat(41) + "\"}"));
        l.add(s(pro, "PATCH", "/v1/partner/me", "{\"locale\":\"fr\"}"));
        l.add(s(pro, "PATCH", "/v1/partner/me", "{\"name\":5}"));
        l.add(s(pro, "PATCH", "/v1/partner/me", "{"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[\"studio\"],\"districts\":[\"11680\"],\"weekdays\":[0,6],\"day_parts\":[\"morning\"],\"days_off\":[\"" + today.plusDays(20) + "\"],\"notify\":{\"chat\":false}}"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[],\"districts\":[],\"weekdays\":[7],\"day_parts\":[],\"days_off\":[],\"notify\":{}}"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[],\"districts\":[\"1168\"],\"weekdays\":[],\"day_parts\":[],\"days_off\":[],\"notify\":{}}"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[],\"districts\":[],\"weekdays\":[],\"day_parts\":[\"night\"],\"days_off\":[],\"notify\":{}}"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[],\"districts\":[],\"weekdays\":[],\"day_parts\":[],\"days_off\":[],\"notify\":null}"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[],\"districts\":[],\"weekdays\":[],\"day_parts\":[],\"days_off\":[]}"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[],\"districts\":[],\"weekdays\":[40000],\"day_parts\":[],\"days_off\":[],\"notify\":{}}"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[null],\"districts\":[],\"weekdays\":[],\"day_parts\":[],\"days_off\":[],\"notify\":{}}"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[],\"districts\":[],\"weekdays\":[],\"day_parts\":[],\"days_off\":[\"2026-02-30\"],\"notify\":{}}"));
        l.add(s(pro, "PUT", "/v1/partner/prefs", "{\"services\":[\"studio\",\"window\"],\"districts\":[\"11680\"],\"weekdays\":[0,1,2,3,4,5,6],\"day_parts\":[\"morning\",\"afternoon\"],\"days_off\":[],\"notify\":{\"chat\":true}}"));
        l.add(s(pro, "POST", "/v1/partner/team", "{\"name\":\" 새팀원 \",\"phone\":\"010-4444-0001\"}"));
        l.add(s(pro, "POST", "/v1/partner/team", "{\"name\":\"재초대\",\"phone\":\"01033330001\"}"));
        l.add(s(pro, "POST", "/v1/partner/team", "{\"name\":\"x\",\"phone\":\"123\"}"));
        l.add(s(pro, "POST", "/v1/partner/team", "{\"name\":\"  \",\"phone\":\"01044440002\"}"));
        // ---- member approval (routes/member_approval.rs)
        for (String who : new String[] {null, pro, member, c1, consultant, admin}) l.add(get(who, "/v1/admin/team-members/pending"));
        for (String who : new String[] {null, pro, consultant}) l.add(s(who, "POST", "/v1/admin/team-members/" + M2 + "/approve", null));
        l.add(s(admin, "POST", "/v1/admin/team-members/not-a-uuid/approve", null));
        l.add(s(admin, "POST", "/v1/admin/team-members/" + M1 + "/approve", null));
        l.add(s(admin, "POST", "/v1/admin/team-members/" + T1 + "/approve", null));
        l.add(s(admin, "POST", "/v1/admin/team-members/" + M2 + "/approve", null));
        l.add(s(admin, "POST", "/v1/admin/team-members/" + M2 + "/approve", null));
        l.add(s(admin, "GET", "/v1/admin/team-members/" + M2 + "/approve", null));
        l.add(get(admin, "/v1/admin/team-members/pending"));
        l.add(s(pro, "POST", "/v1/partner/team", "{\"name\":\"x\"}"));
        l.add(get(pro, "/v1/partner/team"));
        l.add(s(pro, "DELETE", "/v1/partner/team/" + M2, null));
        l.add(s(pro, "DELETE", "/v1/partner/team/" + M2, null));
        l.add(s(pro, "DELETE", "/v1/partner/team/" + T1, null));
        l.add(s(pro, "DELETE", "/v1/partner/team/zz", null));
        l.add(s(pro, "PUT", "/v1/partner/payout-account", "{\"bank\":\" 국민 \",\"account_number\":\"123-456-789012\",\"holder\":\" 최파트너 \"}"));
        l.add(s(pro, "PUT", "/v1/partner/payout-account", "{\"bank\":\"국민\",\"account_number\":\"1234567\",\"holder\":\"최\"}"));
        l.add(s(pro, "PUT", "/v1/partner/payout-account", "{\"bank\":\" \",\"account_number\":\"12345678\",\"holder\":\"최\"}"));
        l.add(s(pro, "PUT", "/v1/partner/payout-account", "{\"bank\":\"국민\",\"account_number\":\"12345678\"}"));
        l.add(get(pro, "/v1/partner/me/phone"));
        l.add(s(pro, "POST", "/v1/partner/me/phone", "{\"phone\":\"123\",\"code\":\"000000\"}"));
        l.add(s(pro, "POST", "/v1/partner/me/phone", "{\"phone\":\"01055550001\",\"code\":\"000000\"}"));
        // ---- jobs: accept, quotes, assign, memo
        l.add(s(noPhone, "POST", "/v1/partner/jobs/" + B_OPEN + "/accept", null));
        l.add(s(paused, "POST", "/v1/partner/jobs/" + B_OPEN + "/accept", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_QUOTE + "/accept", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + id(999) + "/accept", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_OPEN + "/accept", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_OPEN + "/accept", null));
        l.add(get(pro, "/v1/partner/jobs/" + B_OPEN));
        l.add(s(noPhone, "POST", "/v1/partner/jobs/" + B_QUOTE + "/quote", "{\"amount\":100000}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_QUOTE + "/quote", "{\"amount\":0}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_QUOTE + "/quote", "{\"amount\":100000,\"note\":null}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_QUOTE + "/quote", "{\"amount\":100.5}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_QUOTE + "/quote", "{\"amount\":123456,\"note\":\" 깨끗하게 \"}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_OPEN + "/quote", "{\"amount\":100000}"));
        l.add(s(pro, "PUT", "/v1/partner/jobs/" + B_QUOTE + "/quote", "{\"amount\":99999,\"note\":\"수정\"}"));
        l.add(s(pro, "PUT", "/v1/partner/jobs/" + B_OPEN + "/quote", "{\"amount\":99999}"));
        l.add(get(pro, "/v1/partner/quotes"));
        l.add(get(pro, "/v1/partner/jobs?kind=quote&include_closed=true"));
        l.add(s(pro, "DELETE", "/v1/partner/jobs/" + B_QUOTE + "/quote", null));
        l.add(s(pro, "DELETE", "/v1/partner/jobs/" + B_QUOTE + "/quote", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_QUOTE + "/quote", "{\"amount\":110000}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/assign", "{\"member_id\":\"" + M1 + "\"}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_FUTURE + "/assign", "{\"member_id\":\"" + M2 + "\"}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_FUTURE + "/assign", "{\"member_id\":\"nope\"}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_FUTURE + "/assign", "{\"member_id\":\"" + M1.toString().replace("-", "") + "\"}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_P3 + "/assign", "{\"member_id\":\"" + M1 + "\"}"));
        l.add(s(pro, "PUT", "/v1/partner/jobs/" + B_TODAY + "/memo", "{\"memo\":\"현관 비번은 문자로\"}"));
        l.add(s(pro, "PUT", "/v1/partner/jobs/" + B_TODAY + "/memo", "{\"memo\":\"" + "a".repeat(1001) + "\"}"));
        l.add(s(pro, "PUT", "/v1/partner/jobs/" + B_P3 + "/memo", "{\"memo\":\"x\"}"));
        // ---- site: check-in, check-out, entry code
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY + "/check-out", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_FUTURE + "/check-in", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_DONE + "/check-in", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_P3 + "/check-in", null));
        l.add(s(member, "POST", "/v1/member/jobs/" + B_TODAY + "/check-in", null));
        l.add(s(member, "POST", "/v1/member/jobs/" + B_TODAY + "/check-out", null));
        l.add(s(pending, "POST", "/v1/member/jobs/" + B_TODAY + "/check-in", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY + "/check-in", null));
        // ---- completion
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", report));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", report.replace("}", ",\"check_in_override\":\"" + "가".repeat(201) + "\"}")));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_FUTURE + "/complete", report));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", report.replace("true,true,true,true", "true,true,true,false")));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", report.replace(photo, "\"https://evil.example/x.jpg\"")));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", report.replace(photo, "\"/files/" + PHOTO_U + "\"")));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", "{\"before_photos\":[],\"after_photos\":[],\"checklist\":[]}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", "{\"before_photos\":[]}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", report.replace("}", ",\"check_in_override\":\" 고객 부재로 앱 기록 누락 \"}")));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY2 + "/complete", report.replace("}", ",\"check_in_override\":\"again\"}")));
        l.add(s(member, "POST", "/v1/member/jobs/" + B_TODAY + "/complete", report.replace(photo, photoM)));
        l.add(s(member, "POST", "/v1/member/jobs/" + B_TODAY + "/complete", report.replace(photo, photoM)));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY + "/complete", report));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_P3 + "/complete", report));
        l.add(get(pro, "/v1/partner/settlements"));
        l.add(get(member, "/v1/member/jobs/" + B_TODAY));
        l.add(get(pro, "/v1/partner/jobs/" + B_TODAY + "/entry-code"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_TODAY + "/check-in", null));
        // ---- reschedule replies
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_RESCHED + "/reschedule", "{\"accept\":true}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_RESCHED + "/reschedule", "{\"accept\":true,\"requested_at\":\"2026-01-01T00:00:00Z\"}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_FUTURE + "/reschedule", "{\"accept\":true}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_RESCHED + "/reschedule", "{\"accept\":true,\"requested_at\":\"" + REQUESTED_AT + "\"}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_RESCHED2 + "/reschedule", "{\"accept\":false,\"requested_at\":\"" + REQUESTED_AT + "\"}"));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_RESCHED2 + "/reschedule", "{\"accept\":false,\"requested_at\":\"" + REQUESTED_AT + "\"}"));
        l.add(get(pro, "/v1/partner/threads"));
        l.add(get(pro, "/v1/partner/schedule?from=" + today + "&to=" + today.plusDays(10)));
        // ---- growth: referrals
        l.add(get(c1, "/v1/me/referral"));
        l.add(s(c3, "POST", "/v1/me/referral/claim", "{\"code\":\"abcdef\"}"));
        l.add(s(admin, "PUT", "/v1/admin/growth/referral", "{\"enabled\":true,\"amount\":7000}"));
        l.add(s(admin, "PUT", "/v1/admin/growth/referral", "{\"enabled\":true,\"amount\":0}"));
        l.add(s(c1, "POST", "/v1/me/referral/claim", "{\"code\":\"ABCDEF\"}"));
        l.add(s(c3, "POST", "/v1/me/referral/claim", "{\"code\":\"ZZZZZZ\"}"));
        l.add(s(c2, "POST", "/v1/me/referral/claim", "{\"code\":\" abcdef \"}"));
        l.add(s(c3, "POST", "/v1/me/referral/claim", "{\"code\":\" abcdef \"}"));
        l.add(s(c3, "POST", "/v1/me/referral/claim", "{\"code\":\"ABCDEF\"}"));
        l.add(s(c3, "POST", "/v1/me/referral/claim", "{}"));
        l.add(get(c1, "/v1/me/referral"));
        // ---- growth: console
        l.add(get(consultant, "/v1/admin/growth"));
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome", "{\"enabled\":true,\"kind\":\"percent\",\"value\":10}"));
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome", "{\"enabled\":true,\"kind\":\"percent\",\"value\":0}"));
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome", "{\"enabled\":true,\"kind\":\"bogus\",\"value\":10}"));
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome-pack", "[{\"amount\":10000},{\"amount\":5000,\"service_code\":\"studio\"}]"));
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome-pack", "[{\"amount\":10000,\"service_code\":\"nope\"}]"));
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome-pack", "[{\"amount\":10050}]"));
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome-pack", "[{\"amount\":1000},{\"amount\":1000},{\"amount\":1000},{\"amount\":1000}]"));
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome-pack", "{\"amount\":1000}"));
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome-pack", "[]"));
        l.add(get(admin, "/v1/admin/growth"));
        // ---- reviews and reports
        l.add(get(consultant, "/v1/admin/reviews"));
        l.add(s(c2, "POST", "/v1/reviews/" + B_DONE + "/report", "{\"reason\":\"bogus\"}"));
        l.add(s(c2, "POST", "/v1/reviews/" + B_DONE + "/report", "{\"reason\":\"spam\",\"note\":null}"));
        l.add(s(c2, "POST", "/v1/reviews/" + B_DONE + "/report", "{\"reason\":\"spam\",\"note\":\"" + "x".repeat(301) + "\"}"));
        l.add(s(c1, "POST", "/v1/reviews/" + B_DONE + "/report", "{\"reason\":\"spam\"}"));
        l.add(s(c2, "POST", "/v1/reviews/" + id(999) + "/report", "{\"reason\":\"spam\"}"));
        l.add(s(c2, "POST", "/v1/reviews/" + B_DONE + "/report", "{\"reason\":\"personal_info\",\"note\":\" 번호가 있어요 \"}"));
        l.add(s(c2, "POST", "/v1/reviews/" + B_DONE + "/report", "{\"reason\":\"spam\"}"));
        l.add(s(c3, "POST", "/v1/reviews/" + B_DONE + "/report", "{\"reason\":\"offensive\"}"));
        l.add(s(pro, "POST", "/v1/reviews/" + B_DONE + "/report", "{\"reason\":\"spam\"}"));
        l.add(get(admin, "/v1/admin/reviews/reports"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/" + B_U2, "{\"hidden\":true}"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/" + B_U2, "{\"hidden\":true,\"extra\":1}"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/" + id(999), "{\"hidden\":true}"));
        l.add(get(pro, "/v1/partner/reviews"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/" + B_DONE + "/decision", "{\"action\":\"bogus\"}"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/" + B_DONE + "/decision", "{\"action\":\"keep\"}"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/" + B_DONE + "/author", "{\"blocked\":true}"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/" + id(999) + "/author", "{\"blocked\":true}"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/" + B_U2 + "/decision", "{\"action\":\"delete\"}"));
        l.add(s(admin, "PUT", "/v1/admin/reviews/" + B_U2 + "/decision", "{\"action\":\"hide\"}"));
        l.add(get(admin, "/v1/admin/reviews"));
        // ---- tips
        l.add(s(c1, "POST", "/v1/bookings/" + B_OPEN + "/tip", "{\"amount\":5000,\"payment_method_id\":\"" + CARD_OK + "\"}"));
        l.add(s(c1, "POST", "/v1/bookings/" + B_DONE + "/tip", "{\"amount\":0,\"payment_method_id\":\"" + CARD_OK + "\"}"));
        l.add(s(c1, "POST", "/v1/bookings/" + B_DONE + "/tip", "{\"amount\":5000,\"payment_method_id\":\"bad\"}"));
        l.add(s(c1, "POST", "/v1/bookings/" + B_PAIDOUT + "/tip", "{\"amount\":5000,\"payment_method_id\":\"" + CARD_OK + "\"}"));
        l.add(s(c2, "POST", "/v1/bookings/" + B_DONE + "/tip", "{\"amount\":5000,\"payment_method_id\":\"" + CARD_OK + "\"}"));
        l.add(s(c1, "POST", "/v1/bookings/" + B_DONE + "/tip", "{\"amount\":5000,\"payment_method_id\":\"" + id(998) + "\"}"));
        l.add(s(c1, "POST", "/v1/bookings/" + B_DONE + "/tip", "{\"amount\":5000,\"payment_method_id\":\"" + CARD_BAD + "\"}"));
        l.add(s(c1, "POST", "/v1/bookings/" + B_DONE + "/tip", "{\"amount\":5000,\"payment_method_id\":\"" + CARD_DECLINE + "\"}"));
        l.add(s(c1, "POST", "/v1/bookings/" + B_DONE + "/tip", "{\"amount\":5000,\"payment_method_id\":\"" + CARD_OK + "\"}"));
        l.add(s(c1, "POST", "/v1/bookings/" + B_DONE + "/tip", "{\"amount\":5000,\"payment_method_id\":\"" + CARD_OK + "\"}"));
        l.add(get(pro, "/v1/partner/settlements"));
        // ---- consult-first: no job is open to partners
        l.add(s(admin, "PUT", "/v1/admin/growth/welcome", "{\"enabled\":false,\"kind\":\"amount\",\"value\":5000}"));
        l.add(new Step("SQL", "SQL", "INSERT INTO settings (key, value) VALUES ('reg.consult_first', 'true') ON CONFLICT (key) DO UPDATE SET value = 'true'", null));
        l.add(get(pro, "/v1/partner/jobs?kind=direct"));
        l.add(get(pro, "/v1/partner/jobs?kind=bad"));
        l.add(get(pro, "/v1/partner/jobs/" + B_COUNTS));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_COUNTS + "/accept", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_QUOTE + "/quote", "{\"amount\":100000}"));
        l.add(get(pro, "/v1/partner/jobs/" + B_FUTURE));
        // ---- training gate
        l.add(new Step("SQL", "SQL", "INSERT INTO settings (key, value) VALUES ('reg.consult_first', 'false') ON CONFLICT (key) DO UPDATE SET value = 'false'", null));
        l.add(new Step("SQL", "SQL", "INSERT INTO settings (key, value) VALUES ('reg.training_gate_enabled', 'true') ON CONFLICT (key) DO UPDATE SET value = 'true'", null));
        l.add(new Step("SQL", "SQL", "INSERT INTO training_modules (title, body, checklist, quiz, required, published) VALUES ('{\"ko\": \"안전 교육\"}', '{}', '[]', '{}', TRUE, TRUE)", null));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_COUNTS + "/accept", null));
        l.add(new Step("SQL", "SQL", "INSERT INTO settings (key, value) VALUES ('reg.training_gate_enabled', '\"yes\"') ON CONFLICT (key) DO UPDATE SET value = '\"yes\"'", null));
        l.add(get(pro, "/v1/partner/jobs/" + B_COUNTS));
        l.add(s(pro, "POST", "/v1/partner/jobs/" + B_COUNTS + "/accept", null));
        // ---- account deletion
        l.add(s(pro, "DELETE", "/v1/partner/me", null));
        l.add(s(noPhone, "DELETE", "/v1/partner/me", null));
        l.add(get(noPhone, "/v1/partner/me"));
        return l;
    }

    /** One run of the session against {@code t} on a fresh seed: the normalised answers, then the table snapshot. */
    private List<String> run(Target t) {
        PartnerWorld.reset();
        PartnerWorld.seed();
        List<String> out = new ArrayList<>();
        Map<String, String> fresh = new HashMap<>();
        for (Step st : session()) {
            if (st.method().equals("SQL")) {
                Common.exec(st.path());
                continue;
            }
            List<String> h = new ArrayList<>();
            if (st.token() != null) h.addAll(List.of("authorization", "Bearer " + st.token()));
            if (st.body() != null) h.addAll(List.of("content-type", JSON));
            Target.Response r = t.send(st.method(), st.path(), st.body(), h.toArray(String[]::new));
            out.add(st + " -> " + r.status() + " ct=" + r.header("content-type") + " allow=" + r.header("allow") + " cursor="
                    + (r.header("x-next-cursor") == null ? "-" : cursor(r.header("x-next-cursor"))) + " " + normalised(r, fresh));
        }
        out.add("DB " + snapshot(fresh));
        return out;
    }

    private static String cursor(String c) {
        String text = new String(java.util.Base64.getUrlDecoder().decode(c), java.nio.charset.StandardCharsets.UTF_8);
        return TS.matcher(text).replaceAll("<ts>");
    }

    private static String normalised(Target.Response r, Map<String, String> fresh) {
        String text = r.text();
        String rid = r.header("x-request-id");
        if (rid != null) text = text.replace(rid, "<request-id>");
        if (text.isEmpty()) return "";
        JsonNode n;
        try {
            n = Common.JSON.readTree(text);
        } catch (RuntimeException e) {
            return text;
        }
        return scrub(n, fresh).toString();
    }

    /** Server-made timestamps become {@code <ts>}; ids that are not fixture ids become {@code <new-n>} in order of appearance. */
    static JsonNode scrub(JsonNode n, Map<String, String> fresh) {
        if (n instanceof ObjectNode o) {
            ObjectNode out = Common.JSON.createObjectNode();
            new java.util.TreeSet<>(o.propertyNames()).forEach(k -> out.set(k, scrub(o.get(k), fresh)));
            return out;
        }
        if (n instanceof ArrayNode a) {
            ArrayNode out = Common.JSON.createArrayNode();
            a.forEach(x -> out.add(scrub(x, fresh)));
            return out;
        }
        if (n.isString()) return StringNode.valueOf(scrubText(n.asString(), fresh));
        return n;
    }

    static String scrubText(String s, Map<String, String> fresh) {
        if (s.equals(REQUESTED_AT)) return s;
        String t = TS.matcher(s).replaceAll("<ts>");
        java.util.regex.Matcher m = UUID_RE.matcher(t);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String id = m.group();
            String rep = id.startsWith("00000000-0000-4000-8000-") ? id : fresh.computeIfAbsent(id, k -> "<new-" + fresh.size() + ">");
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** The rows these routes write, without the columns only the clock or a random source fills. */
    private static String snapshot(Map<String, String> fresh) {
        String[] queries = {
                "SELECT id, status, pro_id, assignee_id, team_memo, visit_date, start_hour, reschedule, checked_in_at IS NOT NULL, checked_out_at IS NOT NULL, completed_at IS NOT NULL, accepted_at IS NOT NULL FROM bookings ORDER BY id",
                "SELECT booking_id, pro_id, gross, fee, net, tip, payout_date, state FROM settlements ORDER BY booking_id",
                "SELECT booking_id, pro_id, amount, note, state, seen_by_pro FROM quotes ORDER BY booking_id, pro_id",
                "SELECT pro_id, name, phone, role, invite_status FROM team_members ORDER BY pro_id, phone, role",
                "SELECT pro_id, services, districts, weekdays, day_parts, days_off, notify FROM partner_prefs ORDER BY pro_id",
                "SELECT id, phone, name, team_name, status, locale, deleted_at IS NOT NULL FROM pros ORDER BY id",
                "SELECT pro_id, bank, account_last4, holder, verified_at IS NOT NULL FROM payout_accounts ORDER BY pro_id",
                "SELECT booking_id, before_photos, after_photos, checklist, submitted_by FROM completion_reports ORDER BY booking_id",
                // pii.reveal is Java-only (plan M0.2: every reveal gets a uniform row); the reference Rust never writes it
                "SELECT actor_role, actor_id, action, target, data FROM audit_log WHERE action <> 'pii.reveal' ORDER BY action, target, data::text",
                "SELECT t.audience, t.user_id, t.pro_id, t.booking_id, t.topic, t.unread_member, t.unread_staff, m.sender, m.kind, m.body FROM chat_threads t LEFT JOIN chat_messages m ON m.thread_id = t.id ORDER BY t.audience, t.booking_id, m.body::text",
                "SELECT referred_user_id, referrer_id, referred_phone, state FROM referrals ORDER BY referred_user_id",
                "SELECT user_id, name, amount, campaign FROM coupons ORDER BY user_id, name",
                "SELECT booking_id, user_id, rating, hidden, report_pending FROM reviews ORDER BY booking_id",
                "SELECT booking_id, reporter_id, reason, note FROM review_reports ORDER BY booking_id, reporter_id",
                "SELECT id, referral_code, review_blocked FROM users ORDER BY id",
                "SELECT booking_id, user_id, pro_id, amount, payment_key IS NOT NULL FROM booking_tips ORDER BY booking_id",
                "SELECT booking_id, amount, kind, status, provider, idempotency_key FROM payments ORDER BY booking_id, kind",
                "SELECT key, value FROM settings WHERE key IN ('welcome_offer', 'welcome_pack', 'referral_offer') ORDER BY key",
                "SELECT user_id, kind, amount, idempotency_key FROM points_ledger ORDER BY idempotency_key",
                "SELECT subject, revoked_at IS NOT NULL FROM refresh_tokens ORDER BY subject",
        };
        StringBuilder sb = new StringBuilder();
        for (String q : queries) {
            sb.append('\n').append(q.substring(0, Math.min(60, q.length()))).append(":");
            for (List<Object> row : Common.rows(q)) {
                List<String> cells = new ArrayList<>();
                for (Object c : row) cells.add(c == null ? "null" : scrubText(c instanceof java.sql.Array a ? arrayText(a) : c.toString(), fresh));
                sb.append("\n  ").append(String.join(" | ", cells));
            }
        }
        return sb.toString();
    }

    private static String arrayText(java.sql.Array a) {
        try {
            return java.util.Arrays.toString((Object[]) a.getArray());
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The two lines from a little before their first difference, so a long body stays readable. */
    static String diff(String w, String g) {
        int i = 0;
        while (i < w.length() && i < g.length() && w.charAt(i) == g.charAt(i)) i++;
        int from = Math.max(0, i - 160);
        String head = w.substring(0, Math.min(w.length(), Math.min(i, 200)));
        return NL + "  at: " + head + NL + "  reference: ..." + w.substring(from, Math.min(w.length(), i + 300)) + NL + "  under test: ..."
                + g.substring(Math.min(from, g.length()), Math.min(g.length(), i + 300));
    }

    @Test
    void partnerMemberGrowthAndTipRoutesMatchTheReference() {
        List<String> want = run(ref);
        List<String> got = run(app);
        String dump = System.getenv("CONTRACT_PARITY_DUMP");
        if (dump != null && !dump.isBlank()) {
            try {
                java.nio.file.Files.write(java.nio.file.Path.of(dump + ".reference.txt"), want);
                java.nio.file.Files.write(java.nio.file.Path.of(dump + ".under-test.txt"), got);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        List<String> diffs = new ArrayList<>();
        for (int i = 0; i < Math.max(want.size(), got.size()); i++) {
            String w = i < want.size() ? want.get(i) : "<missing>";
            String g = i < got.size() ? got.get(i) : "<missing>";
            if (!w.equals(g)) diffs.add(diff(w, g));
        }
        assertEquals(List.of(), diffs, "differences against the reference");
    }
}
