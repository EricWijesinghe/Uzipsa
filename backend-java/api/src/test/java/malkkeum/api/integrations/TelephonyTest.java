package malkkeum.api.integrations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import malkkeum.api.integrations.Integrations.Section;
import malkkeum.api.security.Ip;
import org.junit.jupiter.api.Test;

/** M4.1 vendor logic without a database: CDR fields, caller numbers, the CLEANUS contract and HMAC, the call desk cards. */
class TelephonyTest {
    private static final String SECRET = "cleanus-secret-for-tests-000000000000";

    @Test
    void callerNumbersBecomeComparableDigits() {
        assertEquals("01012345678", Telephony.normalizeCaller("010-1234-5678"));
        assertEquals("01012345678", Telephony.normalizeCaller("+82 10 1234 5678"));
        assertNull(Telephony.normalizeCaller("anonymous"), "withheld");
        assertNull(Telephony.normalizeCaller(""));
        assertNull(Telephony.normalizeCaller("1234567890123456"), "longer than a number can be");
        assertEquals("05012345678", Telephony.digitsOnly("050-1234-5678"));
        assertNull(Telephony.digitsOnly("050;drop"));
    }

    @Test
    void startCdrNeedsCallidAndNumberAndReadsKoreanTime() {
        var s = Telephony.callStart(Map.of("callid", "C1", "vn", "050-1111-2222", "fromn", "010-1234-5678", "sdt", "20261201103000")).orElseThrow();
        assertEquals("05011112222", s.virtualNumber());
        assertEquals("01012345678", s.caller());
        assertEquals(OffsetDateTime.parse("2026-12-01T10:30:00+09:00").toInstant(), s.startedAt().toInstant());
        assertTrue(Telephony.callStart(Map.of("vn", "05011112222")).isEmpty(), "no callid");
        assertTrue(Telephony.callStart(Map.of("callid", "C1")).isEmpty(), "no vn");
        assertNull(Telephony.callStart(Map.of("callid", "C1", "vn", "05011112222", "sdt", "not a time")).orElseThrow().startedAt(), "a bad time is unknown, not a refusal");
    }

    @Test
    void endCdrConnectTimeDecidesAnsweredAndBadNumbersAreDropped() {
        var e = Telephony.callEnd(Map.of("seq", "S1", "vn", "05011112222", "swidt", "20261201103010", "edt", "20261201103200", "indur", "120",
                "outdur", "-3", "closed_from", "CALLER-LONG", "cause", "16")).orElseThrow();
        assertEquals(120, e.inDurationSec());
        assertNull(e.outDurationSec(), "negative is not a duration");
        assertEquals("CALL", e.closedFrom(), "cut to the column");
        assertTrue(e.connectedAt() != null && e.endedAt() != null);
        assertNull(Telephony.callEnd(Map.of("seq", "S2", "vn", "05011112222")).orElseThrow().connectedAt(), "no swidt = missed");
        assertTrue(Telephony.callEnd(Map.of("seq", "x".repeat(39), "vn", "05011112222")).isEmpty(), "an id longer than the column");
    }

    private static byte[] order(String extra) {
        return ("{\"version\":1,\"eventId\":\"e-1\",\"type\":\"ORDER_UPDATED\",\"order\":{\"uuid\":\"o-1\",\"version\":3,\"phoneHash\":\"" + "a".repeat(64)
                + "\",\"status\":\"CONFIRMED\",\"createdAt\":\"2026-12-01T10:00:00+09:00\",\"scheduledDate\":\"2026-12-05\",\"quoteAmount\":350000"
                + extra + "}}").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void cleanusContractV1IsReadStrictlyButACreatorNeverLosesTheOrder() {
        var o = Telephony.cleanusOrder(order(",\"createdBy\":{\"uuid\":\"m-1\",\"name\":\"  김상담  \"},\"newField\":1")).orElseThrow();
        assertEquals("o-1", o.uuid());
        assertEquals(3, o.version());
        assertEquals(350000L, o.quoteAmount());
        assertEquals("김상담", o.creatorName());
        assertNull(Telephony.cleanusOrder(order(",\"createdBy\":{\"name\":\"x\"}")).orElseThrow().creatorUuid(), "creator without uuid dropped");
        assertTrue(Telephony.cleanusOrder(new String(order(""), StandardCharsets.UTF_8).replace("\"version\":1", "\"version\":2")
                .getBytes(StandardCharsets.UTF_8)).isEmpty(), "another contract version");
        assertTrue(Telephony.cleanusOrder(new String(order(""), StandardCharsets.UTF_8).replace("a".repeat(64), "A".repeat(64))
                .getBytes(StandardCharsets.UTF_8)).isEmpty(), "phone hash not lower hex");
        assertTrue(Telephony.cleanusOrder("not json".getBytes(StandardCharsets.UTF_8)).isEmpty());
        assertEquals(350000L, Telephony.cleanusOrder(withQuote("350000.0")).orElseThrow().quoteAmount(), "a whole float is the same amount");
        assertNull(Telephony.cleanusOrder(withQuote("350000.5")).orElseThrow().quoteAmount(), "an unreadable quote is dropped, not the order");
        assertNull(Telephony.cleanusOrder(withQuote("\"35만\"")).orElseThrow().quoteAmount());
    }

    private static byte[] withQuote(String amount) {
        return new String(order(""), StandardCharsets.UTF_8).replace("350000", amount).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void cleanusSignatureIsOverTheRawBytesAndTheTime() {
        byte[] body = order("");
        String sig = "v1=" + Telephony.cleanusSignature(SECRET, "1764550800", body);
        assertTrue(Telephony.cleanusSigned(SECRET, "1764550800", body, sig));
        assertFalse(Telephony.cleanusSigned(SECRET, "1764550801", body, sig), "another time");
        assertFalse(Telephony.cleanusSigned(SECRET + "x", "1764550800", body, sig), "another secret");
        assertFalse(Telephony.cleanusSigned(SECRET, "1764550800", body, sig.substring(3)), "no scheme");
        assertFalse(Telephony.cleanusSigned(SECRET, "1764550800", body, null));
        assertTrue(Telephony.cleanusFresh("1000", 1000 + Telephony.CLEANUS_CLOCK_SKEW_SECS));
        assertFalse(Telephony.cleanusFresh("1000", 1001 + Telephony.CLEANUS_CLOCK_SKEW_SECS));
        assertFalse(Telephony.cleanusFresh("soon", 1000));
        assertFalse(Telephony.cleanusFresh(null, 1000));
    }

    @Test
    void callDeskCardsFailClosed() throws Exception {
        String token = "t".repeat(Integrations.CALL_DESK_SECRET_MIN);
        var d = Integrations.callDeskKeys(Section.DELPHICOM, Map.of("webhook_token", token, "allowed_ips", List.of("203.0.113.7", " 2001:db8::1 ")));
        assertEquals(Set.of(Ip.parse("203.0.113.7").orElseThrow(), Ip.parse("2001:db8::1").orElseThrow()), d.allowedIps());
        assertThrows(Integrations.Invalid.class, () -> Integrations.callDeskKeys(Section.DELPHICOM, Map.of("webhook_token", token)), "no sender list");
        assertThrows(Integrations.Invalid.class, () -> Integrations.callDeskKeys(Section.DELPHICOM,
                Map.of("webhook_token", "short", "allowed_ips", "203.0.113.7")), "short token");
        assertThrows(Integrations.Invalid.class, () -> Integrations.callDeskKeys(Section.CENTREX, Map.of("allowed_ips", "203.0.113.300")), "not an address");
        assertNull(Integrations.callDeskKeys(Section.CENTREX, Map.of("allowed_ips", "203.0.113.7")).secret());
        assertTrue(Integrations.callDeskKeys(Section.CLEANUS_BRIDGE, Map.of("webhook_secret", SECRET)).allowedIps().isEmpty(), "HMAC alone is enough");
        Integrations none = new Integrations(java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(),
                List.of(), List.of(), java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(),
                java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(), false);
        assertFalse(none.apply(Section.DELPHICOM, Map.of("webhook_token", token, "allowed_ips", "203.0.113.7")).has(Section.DELPHICOM),
                "validated, never part of the snapshot");
        assertThrows(Integrations.Invalid.class, () -> none.apply(Section.CENTREX, Map.of()), "the wizard refuses an empty card");
        assertTrue(d.toString().indexOf(token) < 0, "the token never reaches a log line");
        assertEquals(Section.CLEANUS_BRIDGE, Integrations.card("cleanus_bridge").orElseThrow(), "reachable by the card routes");
        assertFalse(Integrations.ALL.contains(Section.CENTREX), "not in the setup overview");
    }
}
