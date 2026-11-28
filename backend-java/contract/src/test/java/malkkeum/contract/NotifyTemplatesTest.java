package malkkeum.contract;

import static malkkeum.contract.Common.call;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * rust: tests/notify_templates.rs (the HTTP cases). The third Rust case calls i18n::notice in-process; its fill and
 * fallback rules are covered by the api unit tests (I18nTest) and the delivery path belongs with the notification code.
 */
class NotifyTemplatesTest extends ConsoleSuite {
    static final String CANCELLED = "booking.cancelled";
    static final String URI = "/v1/admin/notify-templates/" + CANCELLED + "/ko";

    private static JsonNode listed(JsonNode list, String kind) {
        for (JsonNode i : list.get("items")) if (i.get("kind").asString().equals(kind)) return i;
        throw new AssertionError(kind + " not listed");
    }

    @Test
    void onlyAdminsEditAndUnknownPlaceholdersAreRefused() {
        String admin = tok(admin());
        String consultant = tok(consultant());
        assertEquals(403, call(app, "PUT", URI, consultant, Map.of("title", "안내", "body", "안내")).status());
        Common.Res r = call(app, "PUT", URI, admin, Map.of("title", "안내", "body", "{이름}님 취소"));
        assertEquals("400 unknown_variable", r.status() + " " + r.code(), r.toString());
        r = call(app, "PUT", URI, admin, Map.of("title", "안내", "body", "{예약번호"));
        assertEquals("400 unbalanced_braces", r.status() + " " + r.code(), r.toString());
        r = call(app, "PUT", "/v1/admin/notify-templates/no.such.event/ko", admin, Map.of("title", "a", "body", "b"));
        assertEquals("400 unknown_kind", r.status() + " " + r.code(), r.toString());
    }

    @Test
    void ownerTextSavesPreviewsListsAndResets() {
        String admin = tok(admin());
        Common.Res r = call(app, "PUT", URI, admin, Map.of("title", " 취소 안내 ", "body", "{예약번호} 예약이 취소됐어요"));
        assertEquals(200, r.status(), r.toString());
        Common.Res list = call(app, "GET", "/v1/admin/notify-templates", admin, null);
        assertEquals(200, list.status(), list.toString());
        JsonNode item = listed(list.body(), CANCELLED);
        assertEquals("취소 안내", item.get("ko").get("custom").get("title").asString(), item.toString());
        assertEquals("예약이 취소됐어요", item.get("ko").get("default").get("title").asString());
        assertTrue(item.get("en").get("custom").isNull());
        Common.Res preview = call(app, "POST", "/v1/admin/notify-templates/preview", admin,
                Map.of("kind", CANCELLED, "locale", "ko", "title", "취소", "body", "{예약번호} 취소"));
        assertEquals(200, preview.status(), preview.toString());
        assertEquals("B-20261111-0042 취소", preview.str("body"));
        assertEquals(200, call(app, "DELETE", URI, admin, null).status());
        assertTrue(listed(call(app, "GET", "/v1/admin/notify-templates", admin, null).body(), CANCELLED).get("ko").get("custom").isNull());
    }
}
