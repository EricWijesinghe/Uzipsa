package malkkeum.api.routes;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import malkkeum.api.core.Json;
import malkkeum.domain.finance.Finance.Cell;

/**
 * The call desk numbers (M4.2), no database: which call brought each CLEANUS order, and the counts per desk, inflow
 * source, brand, 050 number and hour. Ported from counselor's InquiryBuilder and CallStatsQuery, simplified:
 * <ul>
 * <li>An order belongs to the customer's calls (matched by CLEANUS's phone HMAC) that came before it and after their
 * previous order; the last one must be at most 30 days before the order, and the chain runs back while two calls are at
 * most 30 days apart. The chain's first call is the one that brought the customer: the order counts on its day, desk,
 * source, brand and 050.</li>
 * <li>A call counts for the staff member who answered it, else the desk it rang last (counselor's rule).</li>
 * <li>문의 고객 (leads) = distinct caller numbers; a withheld number is not counted.</li>
 * </ul>
 */
final class CallStats {
    static final Duration WINDOW = Duration.ofDays(30);
    /** CLEANUS's phone hash: HMAC-SHA256(bridge secret, prefix + customer key), lower hex (counselor CleanusHmac). */
    static final String PHONE_PREFIX = "counselor-phone:v1:";

    private CallStats() {}

    /** One call as the numbers see it; {@code talkSec} only on answered calls. Names are the master's, else the call's copy. */
    record Call(long id, String caller, Instant startedAt, int hour, String status, Integer talkSec, String staffId, String staffName,
                Long brandId, String brandName, Long sourceId, String sourceName, String number) {}

    /** A CLEANUS order; {@code counts} false for a cancelled or deleted one (it still ends the calls before it). */
    record Order(String phoneHash, Instant orderedAt, long quote, boolean counts) {}

    /** counselor PhoneNumbers.customerKey: digits, 00 and 82 prefixes folded to a domestic number. */
    static String customerKey(String number) {
        if (number == null) return null;
        String d = number.replaceAll("\\D", "");
        if (d.startsWith("00")) d = d.substring(2);
        if (d.startsWith("82") && d.length() >= 10) d = "0" + d.substring(2);
        return d.isEmpty() ? null : d;
    }

    /** The hash CLEANUS sends for this caller, or null for a withheld number. */
    static String phoneHash(String secret, String caller) {
        String key = customerKey(caller);
        if (key == null) return null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal((PHONE_PREFIX + key).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** For each order (same index), the first call of the chain that led to it, or null when no call did. */
    static List<Call> firstCalls(List<Call> calls, List<Order> orders, Function<String, String> hashOf) {
        Map<String, List<Call>> byHash = new HashMap<>();
        Map<String, String> hashes = new HashMap<>();
        for (Call c : calls) {
            if (c.caller() == null) continue;
            String h = hashes.computeIfAbsent(c.caller(), hashOf);
            if (h != null) byHash.computeIfAbsent(h, k -> new ArrayList<>()).add(c);
        }
        byHash.values().forEach(l -> l.sort(Comparator.comparing(Call::startedAt)));
        Map<String, java.util.TreeSet<Instant>> orderTimes = new HashMap<>();
        for (Order o : orders) {
            if (o.phoneHash() != null) orderTimes.computeIfAbsent(o.phoneHash(), k -> new java.util.TreeSet<>()).add(o.orderedAt());
        }
        List<Call> out = new ArrayList<>();
        for (Order o : orders) {
            if (o.phoneHash() == null) {
                out.add(null);
                continue;
            }
            Instant previous = orderTimes.get(o.phoneHash()).lower(o.orderedAt());
            out.add(chainStart(byHash.getOrDefault(o.phoneHash(), List.of()), o.orderedAt(), previous));
        }
        return out;
    }

    private static Call chainStart(List<Call> sorted, Instant orderedAt, Instant previous) {
        int last = -1;
        for (int i = 0; i < sorted.size(); i++) {
            Instant at = sorted.get(i).startedAt();
            if (!at.isAfter(orderedAt) && (previous == null || at.isAfter(previous))) last = i;
        }
        if (last < 0 || sorted.get(last).startedAt().isBefore(orderedAt.minus(WINDOW))) return null;
        int first = last;
        while (first > 0) {
            Call before = sorted.get(first - 1);
            if (previous != null && !before.startedAt().isAfter(previous)) break;
            if (Duration.between(before.startedAt(), sorted.get(first).startedAt()).compareTo(WINDOW) > 0) break;
            first--;
        }
        return sorted.get(first);
    }

    /** Orders that count, summed on the call that brought them: call id -> {orders, quote total}. */
    static Map<Long, long[]> booked(List<Call> firsts, List<Order> orders) {
        Map<Long, long[]> out = new HashMap<>();
        for (int i = 0; i < orders.size(); i++) {
            Call c = firsts.get(i);
            if (c == null || !orders.get(i).counts()) continue;
            long[] v = out.computeIfAbsent(c.id(), k -> new long[2]);
            v[0]++;
            v[1] += orders.get(i).quote();
        }
        return out;
    }

    /** Running counts of one group. */
    static final class Acc {
        final Object id;
        final String name;
        long received;
        long answered;
        long missed;
        long talkSec;
        long booked;
        long revenue;
        final Set<String> callers = new HashSet<>();

        Acc(Object id, String name) {
            this.id = id;
            this.name = name;
        }

        void add(Call c, long[] b) {
            received++;
            if ("answered".equals(c.status())) {
                answered++;
                if (c.talkSec() != null) talkSec += c.talkSec();
            }
            if ("missed".equals(c.status())) missed++;
            if (c.caller() != null) callers.add(c.caller());
            if (b != null) {
                booked += b[0];
                revenue += b[1];
            }
        }

        double answerRate() { return received == 0 ? 0 : Math.round(answered * 1000.0 / received) / 1000.0; }

        long avgTalkSec() { return answered == 0 ? 0 : talkSec / answered; }

        Map<String, Object> json() {
            return Json.obj("id", id, "name", name, "received", received, "answered", answered, "missed", missed, "answer_rate", answerRate(),
                    "avg_talk_sec", avgTalkSec(), "total_talk_sec", talkSec, "leads", (long) callers.size(), "booked", booked, "revenue", revenue);
        }
    }

    /** Counts of the calls in the range; {@code booked} from {@link #booked}. Groups in order of calls received. */
    static Map<String, Object> aggregate(List<Call> calls, Map<Long, long[]> booked) {
        Acc total = new Acc(null, null);
        Map<String, Acc> staff = new LinkedHashMap<>();
        Map<String, Acc> sources = new LinkedHashMap<>();
        Map<String, Acc> brands = new LinkedHashMap<>();
        Map<String, Acc> numbers = new LinkedHashMap<>();
        Acc[] hours = new Acc[24];
        for (int h = 0; h < 24; h++) hours[h] = new Acc(h, null);
        for (Call c : calls) {
            long[] b = booked.get(c.id());
            total.add(c, b);
            group(staff, c.staffId(), c.staffId(), c.staffName()).add(c, b);
            group(sources, c.sourceId() != null ? "i" + c.sourceId() : c.sourceName() == null ? null : "n" + c.sourceName(), c.sourceId(),
                    c.sourceName()).add(c, b);
            group(brands, c.brandId() != null ? "i" + c.brandId() : c.brandName() == null ? null : "n" + c.brandName(), c.brandId(), c.brandName())
                    .add(c, b);
            group(numbers, c.number(), c.number(), c.number()).add(c, b);
            hours[Math.floorMod(c.hour(), 24)].add(c, b);
        }
        return Json.obj("total", total.json(), "by_staff", list(staff), "by_source", list(sources), "by_brand", list(brands),
                "by_number", list(numbers), "by_hour", java.util.Arrays.stream(hours).map(Acc::json).toList());
    }

    private static Acc group(Map<String, Acc> m, String key, Object id, String name) {
        return m.computeIfAbsent(key == null ? "" : key, k -> new Acc(key == null ? null : id, key == null ? null : name));
    }

    private static List<Object> list(Map<String, Acc> m) {
        return m.values().stream().sorted(Comparator.comparingLong((Acc a) -> a.received).reversed()).map(a -> (Object) a.json()).toList();
    }

    static final List<String> CSV_HEADER = List.of("구분", "이름", "수신", "응답", "부재", "응답률(%)", "평균 통화(초)", "문의 고객", "예약", "매출");

    /** The stats as CSV rows: the total, then each group; no caller number is in the file. */
    @SuppressWarnings("unchecked")
    static List<List<Cell>> csv(Map<String, Object> stats, Map<String, String> unnamed) {
        List<List<Cell>> rows = new ArrayList<>();
        rows.add(CSV_HEADER.stream().map(h -> (Cell) new Cell.Text(h)).toList());
        rows.add(csvRow("전체", "", (Map<String, Object>) stats.get("total")));
        String[][] groups = {{"by_staff", "상담사"}, {"by_source", "유입 경로"}, {"by_brand", "브랜드"}, {"by_number", "050 번호"}, {"by_hour", "시간대"}};
        for (String[] g : groups) {
            for (Object o : (List<Object>) stats.get(g[0])) {
                Map<String, Object> m = (Map<String, Object>) o;
                String name = g[0].equals("by_hour") ? m.get("id") + "시" : m.get("name") == null ? unnamed.get(g[0]) : (String) m.get("name");
                rows.add(csvRow(g[1], name, m));
            }
        }
        return rows;
    }

    private static List<Cell> csvRow(String kind, String name, Map<String, Object> m) {
        List<Cell> r = new ArrayList<>(List.of(new Cell.Text(kind), new Cell.Text(name == null ? "" : name)));
        for (String k : List.of("received", "answered", "missed")) r.add(new Cell.Number((Long) m.get(k)));
        r.add(new Cell.Text(String.format(java.util.Locale.ROOT, "%.1f", (Double) m.get("answer_rate") * 100)));
        for (String k : List.of("avg_talk_sec", "leads", "booked", "revenue")) r.add(new Cell.Number((Long) m.get(k)));
        return r;
    }
}
