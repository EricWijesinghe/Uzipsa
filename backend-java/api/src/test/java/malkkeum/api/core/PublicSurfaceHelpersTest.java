package malkkeum.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** Query (serde_urlencoded), chrono/uuid text forms, paging cursors and the Json content-type rule. */
class PublicSurfaceHelpersTest {
    @Test
    void queryDecodesLikeFormUrlencoded() {
        Query q = Query.parse("a=1+2&b=%ED%95%9C&c&&d=%zz&e=%FF");
        assertEquals("1 2", q.req("a"));
        assertEquals("한", q.req("b"));
        assertEquals("", q.req("c"), "a key without = has an empty value");
        assertEquals("%zz", q.req("d"), "an invalid escape stays as typed");
        assertEquals("�", q.req("e"), "bytes that are not UTF-8 decode lossily");
        assertEquals(Optional.empty(), q.opt("missing"));
        assertThrows(ResponseStatusException.class, () -> q.req("missing"));
    }

    @Test
    void knownKeyTwiceIsABadRequest() {
        assertThrows(ResponseStatusException.class, () -> Query.parse("date=1&date=2").opt("date"));
        assertEquals(Optional.of("x"), Query.parse("other=1&other=2&k=x").opt("k"), "unknown duplicates are ignored");
    }

    @Test
    void scalarsParseAsRustFromStr() {
        assertEquals(Optional.of(true), Query.parse("q=true").optBool("q"));
        assertThrows(ResponseStatusException.class, () -> Query.parse("q=1").optBool("q"));
        assertThrows(ResponseStatusException.class, () -> Query.parse("q=").optBool("q"));
        assertEquals(Optional.of(5L), Query.parse("n=%2B5").optI64("n"));
        assertThrows(ResponseStatusException.class, () -> Query.parse("n=+5").optI64("n"), "+ is a space in a query");
        assertEquals(Optional.of(-5L), Query.parse("n=-5").optI64("n"));
        for (String bad : List.of("", "+", "-", " 5", "5a", "99999999999999999999")) {
            assertThrows(ResponseStatusException.class, () -> Query.parse("n=" + bad).optI64("n"), bad);
        }
    }

    @Test
    void naiveDateFollowsChronoFromStr() {
        assertEquals(Optional.of(LocalDate.of(2026, 1, 5)), RustTime.parseNaiveDate("2026-01-05"));
        assertEquals(Optional.of(LocalDate.of(2026, 1, 5)), RustTime.parseNaiveDate("2026-1-5"));
        assertEquals(Optional.of(LocalDate.of(2026, 1, 5)), RustTime.parseNaiveDate(" 2026 - 01 - 05 "));
        assertEquals(Optional.of(LocalDate.of(26, 1, 5)), RustTime.parseNaiveDate("26-01-05"));
        assertEquals(Optional.of(LocalDate.of(12026, 1, 5)), RustTime.parseNaiveDate("+12026-01-05"));
        for (String bad : List.of("", "2026-02-30", "20261-01-05", "2026-001-05", "2026/01/05", "2026-01-05T00:00", "2026-13-01", "x")) {
            assertEquals(Optional.empty(), RustTime.parseNaiveDate(bad), bad);
        }
    }

    @Test
    void timestampsAndUuidsUseRustTextForms() {
        Instant t = Instant.parse("2026-11-03T04:05:06.120Z");
        assertEquals("2026-11-03T04:05:06.120000Z", RustTime.tsKey(t));
        assertEquals("Tue, 3 Nov 2026 04:05:06 +0000", RustTime.rfc2822(t));
        assertEquals(Optional.of(t), RustTime.parseUtc("2026-11-03T04:05:06.12+00:00"));
        assertEquals(Optional.of(t), RustTime.parseUtc("2026-11-03 04:05:06.12Z"));
        UUID id = UUID.fromString("0190a0b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b");
        assertEquals(Optional.of(id), RustTime.parseUuid("0190a0b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b"));
        assertEquals(Optional.of(id), RustTime.parseUuid("0190A0B21C3D7E4F8A9B0C1D2E3F4A5B"));
        assertEquals(Optional.of(id), RustTime.parseUuid("{0190a0b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b}"));
        assertEquals(Optional.of(id), RustTime.parseUuid("urn:uuid:0190a0b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b"));
        assertEquals(Optional.empty(), RustTime.parseUuid("0190a0b2-1c3d-7e4f-8a9b"));
    }

    @Test
    void cursorsRoundTripAndRejectAnythingElse() {
        Instant t = Instant.parse("2026-11-03T04:05:06.123456Z");
        UUID id = UUID.randomUUID();
        String c = Paging.encodeCursor(RustTime.tsKey(t), id.toString());
        assertFalse(c.contains("="), "no padding");
        Paging.TsId back = Paging.tsIdCursor(c);
        assertEquals(t, back.ts());
        assertEquals(id, back.id());
        assertNull(Paging.tsIdCursor(null).ts());
        for (String bad : List.of("!!", Paging.encodeCursor("a"), Paging.encodeCursor("x", id.toString()), Paging.encodeCursor(RustTime.tsKey(t), "nope"), c + "=")) {
            ApiError e = assertThrows(ApiError.class, () -> Paging.tsIdCursor(bad), bad);
            assertEquals("invalid_cursor", e.code());
        }
        assertEquals("invalid_limit", assertThrows(ApiError.class, () -> Paging.pageLimit(Query.parse("limit=0"))).code());
        assertEquals("invalid_limit", assertThrows(ApiError.class, () -> Paging.pageLimit(Query.parse("limit=101"))).code());
        assertEquals(50, Paging.pageLimit(Query.parse("")));
    }

    @Test
    void jsonContentTypeAsAxumChecksIt() {
        assertTrue(Body.jsonContentType("application/json"));
        assertTrue(Body.jsonContentType("Application/JSON; charset=utf-8"));
        assertTrue(Body.jsonContentType("application/merge-patch+json"));
        assertFalse(Body.jsonContentType(null));
        assertFalse(Body.jsonContentType("text/json"));
        assertFalse(Body.jsonContentType("application/jsonx"));
    }

    private static final String ANSWERS = "\"cleaning_type\":\"standard\",\"luggage\":\"empty\",\"building\":\"apartment\","
            + "\"layout\":\"two_rooms\",\"duplex\":false,\"bathrooms\":2,\"balconies\":1,\"elevator\":false,\"floor_3_or_higher\":true";

    /** As the estimate handler reads its body: parse, bind the flattened answers, then the trailing check. */
    private static int status(String contentType, String body) {
        org.springframework.mock.web.MockHttpServletRequest req = new org.springframework.mock.web.MockHttpServletRequest("POST", "/x");
        if (contentType != null) req.addHeader("content-type", contentType);
        req.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try {
            Body.Parsed p = Body.struct(req, malkkeum.domain.quote.Quote.QuoteAnswers.class, "visit_date", "start_hour", "service_code");
            Body.bind(p.node(), malkkeum.domain.quote.Quote.QuoteAnswers.class);
            p.end();
            return 200;
        } catch (ResponseStatusException e) {
            return e.getStatusCode().value();
        }
    }

    private static int answers(String more) { return status("application/json", "{" + ANSWERS + more + "}"); }

    @Test
    void jsonBodyRejectionsUseAxumStatuses() {
        assertEquals(200, answers(""));
        assertEquals(415, status(null, "{}"));
        assertEquals(415, status("text/plain", "{}"));
        assertEquals(400, status("application/json", "{"));
        assertEquals(400, status("application/json", ""));
        assertEquals(400, status("application/json", " \n"));
        assertEquals(422, status("application/json", "[]"), "serde: a struct is not a sequence");
        assertEquals(422, status("application/json", "["), "serde names the type before it reads the sequence");
        assertEquals(422, status("application/json", "1"));
        assertEquals(400, status("application/json", "\uFEFF{" + ANSWERS + "}"), "no byte order mark");
        assertEquals(413, status("application/json", "1".repeat(Body.JSON_BODY_LIMIT + 1)));
    }

    @Test
    void onlyAStructsOwnFieldMayNotRepeat() {
        assertEquals(422, answers(",\"bathrooms\":2"), "serde: duplicate field");
        assertEquals(422, answers(",\"service_code\":\"a\",\"service_code\":\"a\""), "an outer field too");
        assertEquals(422, answers(",\"ac_addons\":[{\"unit\":\"wall\",\"unit\":\"wall\",\"count\":1}]"), "a field of each element");
        assertEquals(200, answers(",\"zz\":1,\"zz\":2"), "flatten keeps unknown keys, last wins");
        assertEquals(200, answers(",\"zz\":{\"a\":1,\"a\":2}"));
        assertEquals(200, answers(",\"ac_addons\":[{\"unit\":\"wall\",\"count\":1,\"x\":1,\"x\":2}]"));
    }

    @Test
    void textAfterTheValueIsASyntaxErrorOnceTheValueIsBuilt() {
        for (String tail : List.of(" x", " {}", " 1", " []", "{}", "}")) assertEquals(400, status("application/json", "{" + ANSWERS + "}" + tail), tail);
        assertEquals(200, status("application/json", "{" + ANSWERS + "} \r\n\t"));
        assertEquals(422, status("application/json", "{\"bathrooms\":1} {}"), "the missing fields are found first");
    }

    @Test
    void serdeJsonLimitsAreSyntaxErrorsEvenInIgnoredFields() {
        String deep127 = "[".repeat(126) + "]".repeat(126);
        assertEquals(200, answers(",\"zz\":" + deep127), "127 levels with the body itself");
        assertEquals(400, answers(",\"zz\":[" + deep127 + "]"), "the 128th level");
        assertEquals(400, answers(",\"zz\":1e400"));
        assertEquals(400, answers(",\"zz\":-1e400"));
        assertEquals(400, answers(",\"zz\":1" + "0".repeat(400)), "an integer past f64");
        assertEquals(200, answers(",\"zz\":1e-400"), "underflow is zero");
        assertEquals(400, answers(",\"zz\":\"\\ud800\""), "lone surrogate escape");
        assertEquals(400, answers(",\"zz\":\"\\udc00\\ud800\""));
        assertEquals(200, answers(",\"zz\":\"\\ud83d\\ude00\""), "a pair is fine");
        assertEquals(400, answers(",\"\\ud800\":1"), "in a key too");
        assertEquals(400, status("application/json", "{" + ANSWERS + ",\"zz\":\"\u0001\"}"), "raw control character");
        org.springframework.mock.web.MockHttpServletRequest req = new org.springframework.mock.web.MockHttpServletRequest("POST", "/x");
        req.addHeader("content-type", "application/json");
        req.setContent(new byte[] {'{', '"', 'a', '"', ':', '"', (byte) 0xED, (byte) 0xA0, (byte) 0x80, '"', '}'});
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> Body.struct(req, Object.class)).getStatusCode().value(),
                "an encoded surrogate is not UTF-8");
    }

    @Test
    void negativeZeroIsAFloatAndNullIsNoList() {
        assertEquals(422, status("application/json", "{" + ANSWERS.replace("\"bathrooms\":2", "\"bathrooms\":-0") + "}"));
        assertTrue(Body.integer("-0", java.math.BigInteger.ZERO).isDouble());
        assertTrue(Body.integer("0", java.math.BigInteger.ZERO).isIntegralNumber());
        assertTrue(Body.integer("18446744073709551615", new java.math.BigInteger("18446744073709551615")).isIntegralNumber(), "u64::MAX");
        assertTrue(Body.integer("-9223372036854775809", new java.math.BigInteger("-9223372036854775809")).isDouble(), "below i64 is f64");
        assertEquals(422, answers(",\"ac_addons\":null"));
        assertEquals(200, answers(",\"home_type\":null"));
    }
}
