package malkkeum.api.routes;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import malkkeum.api.core.Json;
import malkkeum.api.core.Sql;
import malkkeum.domain.catalog.Catalog;
import malkkeum.domain.pricing.Pricing;
import malkkeum.domain.subscription.Subscription;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * MRR, churn and prorated recurring revenue for a period, as the finance summary shows it. rust:
 * routes/subscriptions.rs::recurring_metrics (with booking_core.rs::counts_from_row). Ported here for the finance
 * summary; the subscriptions module owns it once it lands.
 */
public final class RecurringMetrics {
    private static final int U8_MAX = 255;

    private RecurringMetrics() {}

    private record Row(String status, String serviceCode, Integer unitIndex, List<Integer> unitCounts, int cadenceWeeks, int discountPercent,
            LocalDate started, LocalDate ended) {}

    /** Stored per-option counts (smallint[]) as u8s; an out-of-range value becomes 255. rust: booking_core.rs::counts_from_row. */
    static List<Integer> countsFromRow(Object[] stored) {
        List<Integer> out = new ArrayList<>();
        if (stored != null) {
            for (Object c : stored) {
                long v = c instanceof Number n ? n.longValue() : -1;
                out.add(v < 0 || v > U8_MAX ? U8_MAX : (int) v);
            }
        }
        return out;
    }

    public static Map<String, Object> recurringMetrics(JdbcClient db, LocalDate from, LocalDate to) {
        List<Row> rows = Sql.on(db, """
                SELECT s.status, s.service_code, s.unit_index, s.unit_counts, s.cadence_weeks, s.discount_percent,
                           (s.created_at AT TIME ZONE 'Asia/Seoul')::date AS started,
                           (s.cancelled_at AT TIME ZONE 'Asia/Seoul')::date AS ended
                         FROM subscriptions s
                         WHERE s.status <> 'cancelled' OR (s.cancelled_at AT TIME ZONE 'Asia/Seoul')::date >= $1""", from)
                .query((rs, n) -> {
                    short unit = rs.getShort(3);
                    Integer unitIndex = rs.wasNull() ? null : (int) unit;
                    java.sql.Array counts = rs.getArray(4);
                    List<Integer> c = counts == null ? null : countsFromRow((Object[]) counts.getArray());
                    return new Row(rs.getString(1), rs.getString(2), unitIndex, c, rs.getShort(5), rs.getShort(6),
                            rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class));
                }).list();
        long periodDays = Math.max(ChronoUnit.DAYS.between(from, to) + 1, 0);
        long mrr = 0;
        long recognized = 0;
        long active = 0;
        long atStart = 0;
        long startedIn = 0;
        long cancelledIn = 0;
        for (Row r : rows) {
            Catalog.Service service = CatalogRoutes.loadService(db, r.serviceCode());
            List<Integer> counts = r.unitCounts() == null ? List.of() : r.unitCounts();
            // A negative stored index is no valid usize: Rust's `as usize` wraps it far out of range, which the pricing refuses alike.
            Integer unit = r.unitIndex() == null ? null : r.unitIndex() < 0 ? Integer.MAX_VALUE : r.unitIndex();
            long base = Pricing.priceBookingWith(service, unit, counts, null, 0, Instant.now()).total().value();
            long total = Subscription.visitPrice(base, r.discountPercent() >= 0 && r.discountPercent() <= U8_MAX ? r.discountPercent() : 0).total();
            long monthly = Subscription.monthlyEquivalent(total, Subscription.Cadence.fromWeeks(r.cadenceWeeks()));
            recognized += Subscription.prorate(monthly, Subscription.activeDays(r.started(), r.ended(), from, to), periodDays);
            if (r.status().equals("active")) {
                active++;
                mrr += monthly;
            }
            if (r.started().isBefore(from) && (r.ended() == null || !r.ended().isBefore(from))) atStart++;
            if (!r.started().isBefore(from) && !r.started().isAfter(to)) startedIn++;
            if (r.ended() != null && !r.ended().isBefore(from) && !r.ended().isAfter(to)) cancelledIn++;
        }
        return Json.obj("from", from.toString(), "to", to.toString(), "active", active, "mrr", mrr, "recognized", recognized, "started", startedIn,
                "cancelled", cancelledIn, "active_at_start", atStart, "churn_bps", Subscription.churnBps(atStart, cancelledIn).orElse(null));
    }
}
