package malkkeum.api.routes;

import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import malkkeum.api.core.RustTime;
import malkkeum.api.core.SerdeJson;
import malkkeum.api.core.Sql;
import malkkeum.api.integrations.Integrations;
import malkkeum.api.integrations.Integrations.Section;
import malkkeum.api.integrations.Providers;
import malkkeum.api.security.Auth;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The console home (GET /v1/admin/dashboard?view=home): the action queue, the figures of today, this week and this month
 * against the period before, 14 days of daily figures, the next 7 days of visits, the latest reviews and, for admins, the
 * system health strip. Money (매출, 환불) and health are null below admin rank. Days are Asia/Seoul days. One statement,
 * kept for 30 seconds per rank: the sidebar badge reads the plain dashboard, never this. rust: routes/dashboard_home.rs.
 */
@Component
public class DashboardHome {
    static final long CACHE_NANOS = TimeUnit.SECONDS.toNanos(30);

    /**
     * Periods (today, week from Monday, month from the 1st) and the same days of the period before; a month-to-date that
     * runs past the end of a shorter previous month stops at its last day. $1 today (KST), $2 whether money is shown,
     * $3 / $4 the mode of the Toss keys saved now (payments without a mode were made with them). 결제 and 환불 leave out
     * tips (all to the partner) and payments made with Toss test keys, which move no money.
     */
    static final String SQL = """
            WITH p AS (
              SELECT t, t - 1 AS yday, w, m, w - 7 AS pw, t - 7 AS pw_end, pm, LEAST(pm + (t - m), m - 1) AS pm_end,
                     LEAST(pm, w - 7, t - 13) AS start
                FROM (SELECT $1::date AS t, date_trunc('week', $1::date)::date AS w, date_trunc('month', $1::date)::date AS m,
                             (date_trunc('month', $1::date) - interval '1 month')::date AS pm) x),
            lo AS (SELECT (p.start::timestamp AT TIME ZONE 'Asia/Seoul') AS a, ((p.t + 1)::timestamp AT TIME ZONE 'Asia/Seoul') AS b FROM p),
            days AS (SELECT g::date AS d FROM p CROSS JOIN generate_series(p.start::timestamp, p.t::timestamp, interval '1 day') g),
            bk AS (SELECT (b.created_at AT TIME ZONE 'Asia/Seoul')::date AS d, count(*) AS consults,
                          count(*) FILTER (WHERE b.status BETWEEN 1 AND 3 OR b.paid_amount > 0) AS converted
                     FROM bookings b CROSS JOIN lo WHERE b.created_at >= lo.a AND b.created_at < lo.b GROUP BY 1),
            pay AS (SELECT (py.created_at AT TIME ZONE 'Asia/Seoul')::date AS d, count(*) AS paid, sum(py.amount) AS revenue,
                           count(DISTINCT py.booking_id) FILTER (WHERE b.coupon_id IS NOT NULL) AS coupons
                      FROM payments py JOIN bookings b ON b.id = py.booking_id CROSS JOIN lo
                     WHERE py.status IN ('paid', 'partially_refunded', 'refunded') AND py.kind <> 'tip'
                       AND COALESCE(py.provider_mode, CASE py.provider WHEN 'tosspayments' THEN $3::text WHEN 'tosspayments_billing' THEN $4::text END, 'live') <> 'test'
                       AND py.created_at >= lo.a AND py.created_at < lo.b GROUP BY 1),
            rf AS (SELECT (COALESCE(b.cancelled_at, py.created_at) AT TIME ZONE 'Asia/Seoul')::date AS d, sum(py.refunded_amount) AS refunds
                     FROM payments py JOIN bookings b ON b.id = py.booking_id CROSS JOIN lo
                    WHERE py.refunded_amount > 0 AND py.kind <> 'tip'
                      AND COALESCE(py.provider_mode, CASE py.provider WHEN 'tosspayments' THEN $3::text WHEN 'tosspayments_billing' THEN $4::text END, 'live') <> 'test'
                      AND COALESCE(b.cancelled_at, py.created_at) >= lo.a AND COALESCE(b.cancelled_at, py.created_at) < lo.b
                    GROUP BY 1),
            cu AS (SELECT (u.created_at AT TIME ZONE 'Asia/Seoul')::date AS d, count(*) AS customers
                     FROM users u CROSS JOIN lo WHERE u.created_at >= lo.a AND u.created_at < lo.b GROUP BY 1),
            daily AS (SELECT days.d, COALESCE(bk.consults, 0) AS consults, COALESCE(bk.converted, 0) AS converted, COALESCE(pay.paid, 0) AS paid,
                             COALESCE(pay.revenue, 0) AS revenue, COALESCE(pay.coupons, 0) AS coupons, COALESCE(rf.refunds, 0) AS refunds,
                             COALESCE(cu.customers, 0) AS customers
                        FROM days LEFT JOIN bk USING (d) LEFT JOIN pay USING (d) LEFT JOIN rf USING (d) LEFT JOIN cu USING (d)),
            per AS (SELECT v.k, v.f, v.e FROM p CROSS JOIN LATERAL (VALUES ('today', p.t, p.t), ('yesterday', p.yday, p.yday), ('week', p.w, p.t),
                           ('prev_week', p.pw, p.pw_end), ('month', p.m, p.t), ('prev_month', p.pm, p.pm_end)) AS v(k, f, e)),
            sums AS (SELECT per.k, jsonb_build_object('from', per.f, 'to', per.e,
                            'consults', COALESCE(sum(daily.consults), 0)::bigint, 'converted', COALESCE(sum(daily.converted), 0)::bigint,
                            'paid', COALESCE(sum(daily.paid), 0)::bigint, 'coupons', COALESCE(sum(daily.coupons), 0)::bigint,
                            'customers', COALESCE(sum(daily.customers), 0)::bigint,
                            'revenue', CASE WHEN $2::boolean THEN COALESCE(sum(daily.revenue), 0)::bigint END,
                            'refunds', CASE WHEN $2::boolean THEN COALESCE(sum(daily.refunds), 0)::bigint END) AS j
                       FROM per LEFT JOIN daily ON daily.d BETWEEN per.f AND per.e GROUP BY per.k, per.f, per.e)
            SELECT jsonb_build_object(
              'today', (SELECT t FROM p),
              'periods', (SELECT jsonb_object_agg(k, j) FROM sums),
              'daily', (SELECT jsonb_agg(jsonb_build_object('date', daily.d, 'consults', daily.consults, 'paid', daily.paid,
                                'revenue', CASE WHEN $2::boolean THEN daily.revenue::bigint END) ORDER BY daily.d)
                          FROM daily CROSS JOIN p WHERE daily.d > p.t - 14),
              'queue', jsonb_build_object(
                'requested', (SELECT count(*) FROM bookings WHERE status = 0 AND final_price IS NOT NULL),
                'requested_due_soon', (SELECT count(*) FROM bookings WHERE status = 0 AND final_price IS NOT NULL AND pay_due_at < now() + interval '24 hours'),
                'refund_requests', (SELECT count(*) FROM refund_requests WHERE state = 'pending'),
                'refund_request_booking', (SELECT booking_id FROM refund_requests WHERE state = 'pending' ORDER BY created_at LIMIT 1),
                'dead_letters', (SELECT count(*) FROM notification_outbox WHERE dead_at IS NOT NULL)),
              'upcoming', COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY x.visit_date, x.start_hour, x.number) FROM (
                  SELECT b.id, b.number, b.visit_date, b.start_hour, b.service_code, b.status, b.team_name
                    FROM bookings b CROSS JOIN p WHERE b.visit_date BETWEEN p.t AND p.t + 6 AND b.status BETWEEN 1 AND 3
                   ORDER BY b.visit_date, b.start_hour, b.number LIMIT 100) x), '[]'::jsonb),
              'reviews', COALESCE((SELECT jsonb_agg(to_jsonb(r) ORDER BY r.created_at DESC, r.booking_id) FROM (
                  SELECT rv.booking_id, rv.rating, left(rv.body, 140) AS body, b.service_code,
                         to_char(rv.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') AS created_at
                    FROM reviews rv JOIN bookings b ON b.id = rv.booking_id WHERE NOT rv.hidden
                   ORDER BY rv.created_at DESC, rv.booking_id LIMIT 3) r), '[]'::jsonb),
              'review_count', (SELECT count(*) FROM reviews WHERE NOT hidden),
              'health', CASE WHEN $2::boolean THEN jsonb_build_object(
                'sms_last_ok_at', (SELECT to_char(h.last_ok_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') FROM ops_health h WHERE h.integration = 'solapi'),
                'sms_last_fail_at', (SELECT to_char(h.last_fail_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') FROM ops_health h WHERE h.integration = 'solapi'),
                'sms_balance', (SELECT i.last_check -> 'balance' FROM integration_settings i WHERE i.section = 'solapi'),
                'sms_checked_at', (SELECT i.last_check ->> 'at' FROM integration_settings i WHERE i.section = 'solapi'),
                'backup_at', (SELECT s.value ->> 'at' FROM settings s WHERE s.key = 'backup_status'),
                'backup_ok', (SELECT s.value -> 'ok' FROM settings s WHERE s.key = 'backup_status')) END
            )::text""";

    private record Cached(long until, Map<String, Object> home) {}

    private final JdbcClient db;
    private final Providers providers;
    private final Map<Boolean, Cached> cache = new ConcurrentHashMap<>();

    public DashboardHome(JdbcClient db, Providers providers) {
        this.db = db;
        this.providers = providers;
    }

    /**
     * The figures as of {@code today}; money and the database half of health only when {@code money}. {@code tossMode}
     * and {@code billingMode}: "test", "live" or null, the mode of the Toss window and billing keys saved now.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> figures(JdbcClient db, LocalDate today, boolean money, String tossMode, String billingMode) {
        return (Map<String, Object>) SerdeJson.parse(Sql.on(db, SQL, today, money, tossMode, billingMode).query(String.class).single());
    }

    /** The home block for this caller: money and health for a live admin only (rust: live_staff_role). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> view(Auth.Caller caller) {
        boolean money = Auth.liveStaffRole(db, caller.id()) == Auth.Role.STAFF_ADMIN;
        long now = System.nanoTime();
        Cached hit = cache.get(money);
        if (hit != null && now - hit.until() < 0) return hit.home();
        Integrations integ = providers.integ();
        String toss = integ.tossPayments().map(t -> Integrations.tossKeyMode(t.secretKey())).orElse(null);
        String billing = integ.tossPayments().filter(t -> t.billing()).map(t -> Integrations.tossKeyMode(t.billingSecretKey())).orElse(null);
        Map<String, Object> home = figures(db, RustTime.todayKst(), money, toss, billing);
        if (money) {
            Map<String, Object> health = (Map<String, Object>) home.get("health");
            health.put("toss", toss);
            health.put("sms_configured", integ.has(Section.SOLAPI));
            // The running release, the same value /health reports (PKG_VERSION is the Rust workspace version).
            health.put("version", Lifecycle.APP_VERSION);
        }
        cache.put(money, new Cached(now + CACHE_NANOS, home));
        return home;
    }

    /** Drops the kept answers (tests that change rows between two reads). */
    void forget() { cache.clear(); }

}
