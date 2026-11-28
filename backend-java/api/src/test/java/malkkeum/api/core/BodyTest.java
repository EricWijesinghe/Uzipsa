package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import malkkeum.domain.Req;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;

/** serde-derived struct bodies (no flatten): IgnoredAny for unknown fields, the sequence form, enum variants. */
class BodyTest {
    enum Channel {
        @JsonProperty("sms") SMS,
        @JsonProperty("copy") COPY
    }

    record Item(@Req String kind, @Req boolean on) {}

    @JsonNaming(SnakeCaseStrategy.class)
    record Input(@Req String refreshToken, String note, Channel channel, JsonNode extra, List<Item> items) {}

    record Defaults(@Body.Default Channel channel, @Body.Default String phone) {}

    private static int status(Class<?> type, byte[] body) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/x");
        req.addHeader("content-type", "application/json");
        req.setContent(body);
        try {
            Body.Parsed p = Body.struct(req, type);
            Body.bind(p.node(), type);
            p.end();
            return 200;
        } catch (ResponseStatusException e) {
            return e.getStatusCode().value();
        }
    }

    private static int input(String body) { return status(Input.class, body.getBytes(StandardCharsets.UTF_8)); }

    private static int withUnknown(String value) { return input("{\"refresh_token\":\"t\",\"x\":" + value + "}"); }

    @Test
    void anUnknownFieldIsCheckedForSyntaxOnly() {
        assertEquals(200, withUnknown("\"\\ud800\""), "lone surrogate escape");
        assertEquals(200, withUnknown("1e400"), "number out of range");
        assertEquals(200, withUnknown("-1" + "0".repeat(400)));
        assertEquals(200, withUnknown("[".repeat(200) + "]".repeat(200)), "past the recursion limit");
        assertEquals(200, withUnknown("{\"a\":[1,{\"\\udc00\":true},null,\"s\"],\"a\":{}}"));
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        raw.writeBytes("{\"refresh_token\":\"t\",\"x\":\"".getBytes(StandardCharsets.UTF_8));
        raw.write(0xff);
        raw.writeBytes("\"}".getBytes(StandardCharsets.UTF_8));
        assertEquals(200, status(Input.class, raw.toByteArray()), "invalid UTF-8 inside a skipped string");
        for (String bad : List.of("\"\\x\"", "\"\u0001\"", "\"open", "01", "1.", "1e", "-", "[1,]", "{\"a\":1,}", "{\"a\"1}", "{1:2}", "nul", "[1 2]", "{\"a\":1 \"b\":2}", "[", "\"\\u12\"")) {
            assertEquals(400, withUnknown(bad), bad);
        }
        assertEquals(400, input("{\"refresh_token\":\"t\",\"\\ud800\":1}"), "the key itself is read in full");
    }

    @Test
    void ownAndUntypedFieldsKeepTheFullChecks() {
        assertEquals(400, input("{\"refresh_token\":\"\\ud800\"}"));
        assertEquals(400, input("{\"refresh_token\":\"t\",\"note\":\"\\ud800\"}"));
        assertEquals(400, input("{\"refresh_token\":\"t\",\"extra\":1e400}"), "a Value field");
        assertEquals(400, input("{\"refresh_token\":\"t\",\"extra\":" + "[".repeat(200) + "]".repeat(200) + "}"));
        assertEquals(200, input("{\"refresh_token\":\"t\",\"extra\":" + "[".repeat(126) + "]".repeat(126) + "}"));
        assertEquals(200, input("{\"refresh_token\":\"t\",\"items\":[{\"kind\":\"k\",\"on\":true,\"x\":\"\\ud800\",\"y\":1e999}]}"),
                "an element's unknown fields are skipped too");
        assertEquals(422, input("{\"refresh_token\":\"t\",\"refresh_token\":\"t\"}"), "duplicate field");
        assertEquals(422, input("{\"refresh_token\":[\"\\ud800\"]}"), "a string field refuses an array before reading it");
        assertEquals(422, input("{\"refresh_token\":5}"));
        assertEquals(400, input("{\"refresh_token\":\"t\"} x"));
    }

    @Test
    void anArrayFillsTheFieldsInOrder() {
        assertEquals(422, input("[\"t\"]"), "an Option field is no serde default: visit_seq wants every element");
        assertEquals(200, input("[\"t\",null,\"sms\",null,null]"));
        assertEquals(200, input("[\"t\",\"n\",\"copy\",{\"a\":1},[{\"kind\":\"k\",\"on\":false}]]"));
        assertEquals(200, input("[\"t\",null,\"sms\",null,[[\"k\",true]]]"), "a nested struct as a sequence");
        assertEquals(422, input("[]"), "the required field is missing: invalid length");
        assertEquals(422, input("[5]"));
        assertEquals(400, input("[\"t\",]"), "trailing comma");
        assertEquals(400, input("[\"t\" \"n\"]"));
        assertEquals(400, input("[\"t\""));
        assertEquals(400, input("[\"t\",null,\"sms\",null,null,\"more\"]"), "more elements than fields");
        assertEquals(400, input("[\"t\",null,\"sms\",null,null,{"), "the extra element is never read");
        assertEquals(422, input("[5,null,\"sms\",null,null,\"more\"]"), "a wrong element wins over the extra one");
        assertEquals(200, status(Defaults.class, "[]".getBytes(StandardCharsets.UTF_8)), "every field defaulted");
        assertEquals(422, input("[\"t\",null,\"sms\",null,[[\"k\"]]]"), "a nested sequence too short");
    }

    @Test
    void anEnumIsAVariantNameOrAOneKeyObject() {
        String base = "{\"refresh_token\":\"t\",\"channel\":";
        assertEquals(200, input(base + "\"sms\"}"));
        assertEquals(200, input(base + "{\"copy\":null}}"));
        assertEquals(200, input(base + "{ \"sms\" : null }}"));
        assertEquals(200, input("{\"refresh_token\":\"t\"}"), "absent takes the default");
        for (String v : List.of("null", "5", "true", "[\"sms\"]", "{}", "{\"sms\":null,\"x\":1}", "{\"sms\"}", "{\"sms\":nul}", "{\"sms\":1e400}")) {
            assertEquals(400, input(base + v + "}"), v);
        }
        for (String v : List.of("\"fax\"", "\"SMS\"", "{\"fax\":null}", "{\"sms\":5}", "{\"sms\":{}}", "{\"sms\":\"x\"}", "{5:null}", "{[1]:null}")) {
            assertEquals(422, input(base + v + "}"), v);
        }
    }

    private static int sequence(String body) {
        MockHttpServletRequest req = new MockHttpServletRequest("PUT", "/x");
        req.addHeader("content-type", "application/json");
        req.setContent(body.getBytes(StandardCharsets.UTF_8));
        try {
            Body.sequence(req);
            return 200;
        } catch (ResponseStatusException e) {
            return e.getStatusCode().value();
        }
    }

    /**
     * A Json<Vec<..>> body (PUT /v1/admin/slot-capacity, the welcome pack) follows serde's deserialize_seq: an object is
     * invalid type at once (422, even when it is cut short), a scalar is read first and then refused, anything else is a
     * syntax error. Rust answered 422 for the body `{` where the generic read said 400 (differential replay).
     */
    @Test
    void aSequenceBodyRefusesOtherTypesAsSerdeDoes() {
        assertEquals(422, sequence("{"));
        assertEquals(422, sequence("{\"a\":1}"));
        assertEquals(422, sequence("\"x\""));
        assertEquals(422, sequence("12"));
        assertEquals(422, sequence("null"));
        assertEquals(400, sequence("\"x"));
        assertEquals(400, sequence("nul"));
        assertEquals(400, sequence("x"));
        assertEquals(400, sequence(""));
        assertEquals(400, sequence("["));
        assertEquals(200, sequence("[[9, 3]]"));
    }
}
