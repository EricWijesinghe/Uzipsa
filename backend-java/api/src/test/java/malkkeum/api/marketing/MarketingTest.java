package malkkeum.api.marketing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.marketing.Marketing.Gate;
import malkkeum.api.marketing.Marketing.Segment;
import malkkeum.api.routes.Consents;
import org.junit.jupiter.api.Test;

/** Ports of the marketing.rs unit tests, plus the segment wire form and the audience SQL. */
class MarketingTest {
    /** 2026-11-11 HH:MM KST. */
    private static Instant kstAt(int h, int m) { return Instant.parse(String.format("2026-11-11T%02d:%02d:00Z", h, m)).minus(9, ChronoUnit.HOURS); }

    @Test
    void quietHoursAre21To08KstAndNothingElse() {
        assertFalse(Marketing.quietHours(kstAt(20, 59)));
        assertTrue(Marketing.quietHours(kstAt(21, 0)));
        assertTrue(Marketing.quietHours(kstAt(23, 30)));
        assertTrue(Marketing.quietHours(kstAt(0, 0)));
        assertTrue(Marketing.quietHours(kstAt(7, 59)));
        assertFalse(Marketing.quietHours(kstAt(8, 0)));
        assertFalse(Marketing.quietHours(kstAt(12, 0)));
    }

    @Test
    void marketingIsSuppressedInQuietHoursAndTransactionalIsNot() {
        assertTrue(Consents.isMarketing("marketing.campaign") && Marketing.quietHours(kstAt(22, 0)));
        assertFalse(Consents.isMarketing("booking.confirmed"));
        assertTrue(Consents.isMarketing("marketing"));
        assertFalse(Consents.isMarketing("marketingx"));
    }

    @Test
    void deferredSendsWaitFor0800KstTheSameOrNextMorning() {
        assertEquals(kstAt(12, 0), Marketing.nextSendTime(kstAt(12, 0)));
        assertEquals(Instant.parse("2026-11-12T08:00:00Z").minus(9, ChronoUnit.HOURS), Marketing.nextSendTime(kstAt(23, 0)));
        assertEquals(kstAt(8, 0), Marketing.nextSendTime(kstAt(3, 0)));
    }

    @Test
    void gateChecksConsentThenQuietHoursThenFrequencyCap() {
        Instant day = kstAt(12, 0);
        assertEquals(new Gate.NoConsent(), Marketing.gate(false, 0, day, 2));
        assertEquals(new Gate.NoConsent(), Marketing.gate(false, 99, kstAt(23, 0), 2), "consent is checked before quiet hours");
        assertEquals(new Gate.Defer(Marketing.nextSendTime(kstAt(23, 0))), Marketing.gate(true, 0, kstAt(23, 0), 2));
        assertEquals(new Gate.Send(), Marketing.gate(true, 1, day, 2));
        assertEquals(new Gate.Capped(), Marketing.gate(true, 2, day, 2));
        assertEquals(new Gate.Send(), Marketing.gate(true, 2, day, 3), "the cap is a parameter from the registry");
    }

    @Test
    void smsAdTextHasPrefixAndOptOutLine() {
        assertEquals("(광고)[다해] 이번 주 할인\n무료수신거부 080-123-4567", Marketing.smsAdText("다해", "이번 주 할인", "080-123-4567"));
    }

    @Test
    void optOutNumberMustBeDigitsWithOptionalHyphens() {
        assertTrue(Marketing.validOptout("080-123-4567"));
        assertTrue(Marketing.validOptout("0801234567"));
        assertFalse(Marketing.validOptout("080-abc-4567"));
        assertFalse(Marketing.validOptout("123"));
    }

    @Test
    void segmentValidationRejectsBadCodesAndLocales() {
        assertTrue(Marketing.segmentOk(new Segment.LastBookingOlderThan(30)));
        assertFalse(Marketing.segmentOk(new Segment.LastBookingOlderThan(0)));
        assertTrue(Marketing.segmentOk(new Segment.District("11680")));
        assertFalse(Marketing.segmentOk(new Segment.District("1 OR 1=1")));
        assertTrue(Marketing.segmentOk(new Segment.Language("en")));
        assertFalse(Marketing.segmentOk(new Segment.Language("vi")), "archived language");
        assertFalse(Marketing.segmentOk(new Segment.Language("xx")));
    }

    @Test
    void segmentsReadAsSerdeReadsTheTaggedEnum() {
        String json = "[{\"days\":30,\"type\":\"last_booking_older_than\"},{\"type\":\"never_booked\",\"extra\":1},{\"type\":\"district\",\"code\":\"11680\"},"
                + "{\"type\":\"service\",\"code\":\"studio\"},{\"type\":\"language\",\"locale\":\"en\"}]";
        List<Segment> segs = Marketing.segments(SerdeJson.parse(json));
        assertEquals(List.of(new Segment.LastBookingOlderThan(30), new Segment.NeverBooked(), new Segment.District("11680"), new Segment.Service("studio"),
                new Segment.Language("en")), segs);
        assertEquals("[{\"days\":30,\"type\":\"last_booking_older_than\"},{\"type\":\"never_booked\"},{\"code\":\"11680\",\"type\":\"district\"},"
                + "{\"code\":\"studio\",\"type\":\"service\"},{\"locale\":\"en\",\"type\":\"language\"}]", SerdeJson.write(Marketing.segmentsJson(segs)));
        for (String bad : new String[] {"{}", "[{\"type\":\"unknown\"}]", "[{\"days\":30}]", "[{\"type\":\"last_booking_older_than\",\"days\":1.5}]",
            "[{\"type\":\"district\"}]", "[{\"type\":1}]", "[\"x\"]"}) {
            assertThrows(IllegalArgumentException.class, () -> Marketing.segments(SerdeJson.parse(bad)), bad);
        }
    }

    @Test
    void audienceSqlBindsInOrder() {
        Marketing.Built qb = new Marketing.Built();
        Marketing.pushAudience(qb, List.of(new Segment.LastBookingOlderThan(30), new Segment.District("11680"), new Segment.Language("en"),
                new Segment.Language("ko")));
        assertTrue(qb.sql().contains("::date - $1 AND EXISTS (SELECT 1 FROM addresses a WHERE a.user_id = u.id AND a.deleted_at IS NULL AND a.district_code = $2)"
                + " AND u.locale <> 'ko' AND u.locale = $3"), qb.sql());
        assertEquals(List.of(30, "11680", "ko"), List.of(qb.args()));
    }
}
