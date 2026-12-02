package malkkeum.api.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import malkkeum.domain.finance.Finance.Cell;
import org.junit.jupiter.api.Test;

/** M4.2: which call brought an order, and the counts per group. */
class CallStatsTest {
    private static final Instant T0 = Instant.parse("2026-11-01T00:00:00Z");
    /** The test's "HMAC": the caller itself, so hashes read plainly. */
    private static final Function<String, String> HASH = c -> "h" + c;

    private static Instant day(int d) { return T0.plus(Duration.ofDays(d)); }

    private static CallStats.Call call(long id, String caller, Instant at, String status) {
        return new CallStats.Call(id, caller, at, 10, status, "answered".equals(status) ? 60 : null, "s1", "김상담", 1L, "도다", 2L, "네이버", "05011112222");
    }

    private static CallStats.Order order(String caller, Instant at, long quote) { return new CallStats.Order("h" + caller, at, quote, true); }

    @Test
    void customerKeyFoldsInternationalPrefixes() {
        assertEquals("01012345678", CallStats.customerKey("010-1234-5678"));
        assertEquals("01012345678", CallStats.customerKey("+82 10 1234 5678"));
        assertEquals("01012345678", CallStats.customerKey("0082 10 1234 5678"));
        assertEquals("821", CallStats.customerKey("821"));
        assertNull(CallStats.customerKey("--"));
        assertNull(CallStats.customerKey(null));
    }

    @Test
    void phoneHashIsCleanusHmacOfTheCustomerKey() {
        // HMAC-SHA256("secret", "counselor-phone:v1:01012345678"): the same value for every spelling of the number.
        String h = CallStats.phoneHash("secret", "01012345678");
        assertEquals(64, h.length());
        assertEquals(h, CallStats.phoneHash("secret", "+82-10-1234-5678"));
        assertEquals(false, h.equals(CallStats.phoneHash("other", "01012345678")));
        assertNull(CallStats.phoneHash("secret", null));
    }

    @Test
    void orderGoesBackToTheFirstCallOfTheChain() {
        CallStats.Call first = call(1, "010", day(0), "missed");
        CallStats.Call second = call(2, "010", day(20), "answered");
        CallStats.Call third = call(3, "010", day(45), "answered");
        List<CallStats.Call> calls = List.of(third, first, second);
        // gaps 20 and 25 days: one chain from day 0
        assertEquals(List.of(first), CallStats.firstCalls(calls, List.of(order("010", day(50), 0)), HASH));
        // the last call more than 30 days before the order: nothing brought it
        assertEquals(java.util.Collections.singletonList(null), CallStats.firstCalls(calls, List.of(order("010", day(76), 0)), HASH));
        // a gap over 30 days cuts the chain
        CallStats.Call late = call(4, "010", day(90), "answered");
        assertEquals(List.of(late), CallStats.firstCalls(List.of(first, late), List.of(order("010", day(91), 0)), HASH));
        // a call after the order does not count; another customer's calls never match
        assertEquals(java.util.Collections.singletonList(null),
                CallStats.firstCalls(List.of(call(5, "010", day(3), "answered"), call(6, "011", day(1), "answered")), List.of(order("010", day(2), 0)), HASH));
    }

    @Test
    void anEarlierOrderEndsTheCallsBeforeIt() {
        CallStats.Call a = call(1, "010", day(0), "answered");
        CallStats.Call b = call(2, "010", day(10), "answered");
        List<CallStats.Order> orders = List.of(order("010", day(5), 100), order("010", day(12), 200));
        assertEquals(List.of(a, b), CallStats.firstCalls(List.of(a, b), orders, HASH));
        // the second order without a call of its own after the first: unmatched
        assertEquals(java.util.Arrays.asList(a, null), CallStats.firstCalls(List.of(a), orders, HASH));
        // withheld numbers and orders without a hash never match
        assertEquals(java.util.Collections.singletonList(null),
                CallStats.firstCalls(List.of(call(3, null, day(0), "answered")), List.of(new CallStats.Order(null, day(1), 0, true)), HASH));
    }

    @Test
    void bookedSumsCountingOrdersOnTheirCall() {
        CallStats.Call a = call(1, "010", day(0), "answered");
        List<CallStats.Order> orders = List.of(order("010", day(1), 100), new CallStats.Order("h010", day(2), 999, false), order("011", day(3), 50));
        Map<Long, long[]> b = CallStats.booked(java.util.Arrays.asList(a, a, null), orders);
        assertEquals(1, b.size());
        assertArrayEquals(new long[] {1, 100}, b.get(1L));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aggregateCountsEveryGroup() {
        List<CallStats.Call> calls = new ArrayList<>(List.of(call(1, "010", day(0), "answered"), call(2, "010", day(0), "missed"),
                call(3, null, day(0), "ringing")));
        calls.add(new CallStats.Call(4, "012", day(0), 23, "answered", 30, null, null, null, "옛 브랜드", null, null, null));
        Map<String, Object> s = CallStats.aggregate(calls, Map.of(1L, new long[] {2, 300}));
        Map<String, Object> total = (Map<String, Object>) s.get("total");
        assertEquals(4L, total.get("received"));
        assertEquals(2L, total.get("answered"));
        assertEquals(1L, total.get("missed"));
        assertEquals(0.5, total.get("answer_rate"));
        assertEquals(45L, total.get("avg_talk_sec"));
        assertEquals(2L, total.get("leads"));
        assertEquals(2L, total.get("booked"));
        assertEquals(300L, total.get("revenue"));
        List<Map<String, Object>> staff = (List<Map<String, Object>>) s.get("by_staff");
        assertEquals("김상담", staff.get(0).get("name"));
        assertEquals(3L, staff.get(0).get("received"));
        assertNull(staff.get(1).get("id"));
        // a deleted master keeps the call's copy of the name; no brand at all would be the unnamed group
        List<Map<String, Object>> brands = (List<Map<String, Object>>) s.get("by_brand");
        assertEquals("옛 브랜드", brands.get(1).get("name"));
        assertNull(brands.get(1).get("id"));
        List<Map<String, Object>> hours = (List<Map<String, Object>>) s.get("by_hour");
        assertEquals(24, hours.size());
        assertEquals(3L, hours.get(10).get("received"));
        assertEquals(1L, hours.get(23).get("received"));
        assertEquals(0L, hours.get(0).get("received"));
    }

    @Test
    void csvHasTotalsAndGroupsButNoCallerNumber() {
        Map<String, Object> s = CallStats.aggregate(List.of(call(1, "01099998888", day(0), "answered")), Map.of());
        List<List<Cell>> rows = CallStats.csv(s, Map.of("by_staff", "미확인"));
        assertEquals(CallStats.CSV_HEADER.size(), rows.get(0).size());
        assertEquals(new Cell.Text("전체"), rows.get(1).get(0));
        assertEquals(new Cell.Text("100.0"), rows.get(1).get(5));
        assertEquals(2 + 1 + 1 + 1 + 1 + 24, rows.size());
        rows.forEach(r -> r.forEach(c -> assertEquals(false, c.toString().contains("01099998888"))));
    }
}
